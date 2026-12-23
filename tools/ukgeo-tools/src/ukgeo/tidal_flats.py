"""Mark the flat tidal strip in the height layer as open sea.

OS Terrain 50 gives the sea a constant height just below 0 m (for example -2.4 m) from the shore out to where its
coverage ends. The mod turns 0 to -5 m ground more than 32 blocks from open sea into shallow fen marsh, so wide
strips became knee-deep shelves along the coast. Setting them deeper than any fen makes them count as open sea, and
the mod then keeps marsh clear of the real shoreline as well.

Real fenland (the Fens, the Broads) also lies below 0 m, but it is not a flat patch that reaches the sea.
"""
from __future__ import annotations

from pathlib import Path
import math

import numpy as np
from rich.console import Console
from scipy import ndimage
from tqdm import tqdm

from .manifest import read_manifest, write_manifest
from .tiles import (
    DEFAULT_REGION_TILES,
    HEIGHT_NODATA,
    layer_uses_regions,
    pack_layer_regions,
    r16_extension,
    read_layer_tile,
    tile_path,
    write_r16_tile,
)

console = Console()

SAMPLE_BLOCKS = 8
# Same limit as Fenland.MIN_FEN_DM in the mod: anything deeper is open sea there.
MIN_FEN_DM = -50
TIDAL_SEA_DM = -60
# A flat patch that does not touch the sea is still tidal if it is this big and this close to it.
NEAR_SEA_CELLS = 5
MIN_NEAR_SEA_PATCH_CELLS = 12


def tidal_strip_mask(heights: np.ndarray) -> np.ndarray:
    """True for cells of ``heights`` (decimetres, one per SAMPLE_BLOCKS) that are flat tidal water."""
    sea = (heights == HEIGHT_NODATA) | (heights < MIN_FEN_DM)
    below_zero = (heights < 0) & ~sea
    patches = np.zeros(heights.shape, dtype=np.int32)
    count = 0
    for value in np.unique(heights[below_zero]):
        labels, found = ndimage.label(heights == value)
        inside = labels > 0
        patches[inside] = labels[inside] + count
        count += found
    sizes = np.bincount(patches.ravel(), minlength=count + 1)

    strip = np.isin(patches, _patch_ids(patches, ndimage.binary_dilation(sea)))
    while True:
        near = ndimage.binary_dilation(sea | strip, iterations=NEAR_SEA_CELLS) & ~strip
        ids = _patch_ids(patches, near)
        ids = ids[sizes[ids] >= MIN_NEAR_SEA_PATCH_CELLS]
        if not len(ids):
            return strip
        strip |= np.isin(patches, ids)


def _patch_ids(patches: np.ndarray, where: np.ndarray) -> np.ndarray:
    ids = np.unique(patches[where])
    return ids[ids > 0]


def mark_tidal_strip_as_sea(*, manifest_path: Path, out: Path) -> None:
    manifest = read_manifest(manifest_path)
    cleanup = manifest.setdefault("height_cleanup", {})
    if "tidal_strip" in cleanup:
        # Not repeatable: marked water would count as sea and pull in the shallows next to it.
        console.print("Tidal strip is already marked as sea; nothing to do.")
        return
    layer = manifest["height"]
    tile_size = int(manifest["tile_size"])
    tiles_x = math.ceil(int(manifest["world"]["width"]) / tile_size)
    tiles_z = math.ceil(int(manifest["world"]["depth"]) / tile_size)
    cells = tile_size // SAMPLE_BLOCKS
    heights = np.full((tiles_z * cells, tiles_x * cells), HEIGHT_NODATA, dtype=np.int16)
    offset = SAMPLE_BLOCKS // 2
    for tile_z in tqdm(range(tiles_z), desc="sampling height tile rows"):
        for tile_x in range(tiles_x):
            tile = read_layer_tile(out, layer, tile_x, tile_z, tile_size)
            heights[_window(tile_x, tile_z, cells)] = tile[offset::SAMPLE_BLOCKS, offset::SAMPLE_BLOCKS]

    strip = tidal_strip_mask(heights)
    changed = 0
    for tile_z in tqdm(range(tiles_z), desc="marking tidal strip tile rows"):
        for tile_x in range(tiles_x):
            window = _window(tile_x, tile_z, cells)
            if not strip[window].any():
                continue
            tile = read_layer_tile(out, layer, tile_x, tile_z, tile_size)
            # Only blocks at the patch's own height: the beach in the same sample cell keeps its shape.
            tidal = _to_blocks(strip[window]) & (tile == _to_blocks(heights[window]))
            tile = tile.copy()
            tile[tidal] = TIDAL_SEA_DM
            write_r16_tile(tile_path(out / layer["path"], tile_x, tile_z, layer.get("extension", r16_extension())), tile, tile_size)
            changed += int(tidal.sum())
    if layer_uses_regions(layer) and changed:
        region_tiles = int(layer.get("region_tiles", DEFAULT_REGION_TILES))
        pack_layer_regions(out, layer, manifest, region_tiles=region_tiles, delete_raw=True)

    cleanup["tidal_strip"] = {
        "changed_cells": changed,
        "height_metres": TIDAL_SEA_DM / 10.0,
        "note": "Flat tidal water along the coast was lowered below fen depth so it counts as open sea.",
    }
    write_manifest(manifest_path, manifest)
    console.print(f"Marked {changed:,} tidal height cells as open sea.")


def _window(tile_x: int, tile_z: int, cells: int) -> tuple[slice, slice]:
    return slice(tile_z * cells, (tile_z + 1) * cells), slice(tile_x * cells, (tile_x + 1) * cells)


def _to_blocks(samples: np.ndarray) -> np.ndarray:
    return samples.repeat(SAMPLE_BLOCKS, axis=0).repeat(SAMPLE_BLOCKS, axis=1)
