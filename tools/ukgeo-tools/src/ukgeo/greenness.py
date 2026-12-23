"""Greenness layer: how green the ground really is, from Sentinel-2, so the mod can tell grassy slopes from bare rock.

Source: ESA WorldCover 2021 v200 NDVI composite (10 m, CC BY 4.0). Its first band is the greenest value each
pixel reached in the year, so winter-brown fells still count as vegetated and only real rock stays low.
"""

from __future__ import annotations

import math
import multiprocessing as mp
import os
from pathlib import Path
from typing import Any

import numpy as np
import rasterio
from rasterio.transform import from_bounds
from rasterio.warp import Resampling, reproject, transform_bounds
from tqdm import tqdm

from .manifest import read_manifest, write_manifest
from .tiles import read_layer_tile, u8_extension, write_u8_tile
from .vegetation import _window_transform

NDVI_URL = (
    "https://esa-worldcover-s2.s3.eu-central-1.amazonaws.com/ndvi/2021/"
    "N{lat:02d}/ESA_WorldCover_10m_2021_v200_N{lat:02d}{ew}{lon:03d}_NDVI.tif"
)
# Stored exactly as in the source: 0 = no data (sea, cloud, deep shadow), otherwise NDVI = value * SCALE + OFFSET.
SCALE = 0.008
OFFSET = -1.0
CELL_BLOCKS = 2

_WORK: dict[str, Any] = {}


def source_names(west: float, south: float, east: float, north: float) -> list[str]:
    """The one-degree NDVI files covering a lon/lat box."""
    return [
        NDVI_URL.format(lat=lat, ew="W" if lon < 0 else "E", lon=abs(lon))
        for lat in range(math.floor(south), math.floor(north) + 1)
        for lon in range(math.floor(west), math.floor(east) + 1)
    ]


def _tile_task(args: tuple[int, int]) -> tuple[int, int, int]:
    tile_x, tile_z = args
    w = _WORK
    ts, cb = w["tile_size"], CELL_BLOCKS
    cell_x0, cell_z0 = tile_x * ts, tile_z * ts
    valid_w = max(0, min(ts, w["width_cells"] - cell_x0))
    valid_h = max(0, min(ts, w["depth_cells"] - cell_z0))
    if valid_w == 0 or valid_h == 0:
        return tile_x, tile_z, 0
    bw, bh = valid_w * cb, valid_h * cb
    blocks = _window_transform(w["geo"], w["width"], w["depth"], cell_x0 * cb, cell_z0 * cb, bw, bh)
    west, north = blocks * (0, 0)
    east, south = blocks * (bw, bh)
    cells = from_bounds(west, south, east, north, valid_w, valid_h)
    out = np.zeros((valid_h, valid_w), np.float32)
    for url in source_names(*transform_bounds("EPSG:27700", "EPSG:4326", west, south, east, north, densify_pts=21)):
        try:
            src = rasterio.open("/vsicurl/" + url)
        except rasterio.errors.RasterioIOError as exc:
            if "404" in str(exc) or "does not exist" in str(exc) or "403" in str(exc):
                continue  # all-sea squares have no file
            raise
        with src:
            part = np.zeros_like(out)
            reproject(rasterio.band(src, 1), part, dst_transform=cells, dst_crs="EPSG:27700",
                      src_nodata=0, dst_nodata=0, resampling=Resampling.average)
        out = np.where(out == 0, part, out)
    tile = np.zeros((ts, ts), np.uint8)
    tile[:valid_h, :valid_w] = np.clip(np.rint(out), 0, 255)
    write_u8_tile(w["out"] / f"{tile_x:03d}_{tile_z:03d}{u8_extension()}", tile, ts)
    return tile_x, tile_z, int(np.count_nonzero(tile))


def _land_tiles(root: Path, manifest: dict[str, Any], width_cells: int, depth_cells: int, ts: int) -> list[tuple[int, int]]:
    """Tiles with any land in them, going by the vegetation layer (class 0 is sea)."""
    veg = manifest["vegetation"]
    step = int(veg.get("cell_blocks", 4)) // CELL_BLOCKS
    part = ts // step
    tiles = []
    for vz in range(math.ceil(depth_cells / ts / step)):
        for vx in range(math.ceil(width_cells / ts / step)):
            land = read_layer_tile(root, veg, vx, vz, ts) > 0
            tiles += [
                (vx * step + i, vz * step + j) for j in range(step) for i in range(step)
                if land[j * part:(j + 1) * part, i * part:(i + 1) * part].any()
            ]
    return tiles


def make_greenness_tiles(root: Path, *, jobs: int = 6, only_tiles: list[tuple[int, int]] | None = None) -> dict[str, Any]:
    manifest = read_manifest(root / "manifest.json")
    world, geo, ts = manifest["world"], manifest["georeferencing"], int(manifest["tile_size"])
    width, depth = int(world["width"]), int(world["depth"])
    width_cells, depth_cells = math.ceil(width / CELL_BLOCKS), math.ceil(depth / CELL_BLOCKS)
    os.environ.setdefault("GDAL_DISABLE_READDIR_ON_OPEN", "EMPTY_DIR")
    os.environ.setdefault("GDAL_HTTP_MAX_RETRY", "5")
    os.environ.setdefault("GDAL_HTTP_RETRY_DELAY", "2")
    out = root / "greenness"
    out.mkdir(parents=True, exist_ok=True)
    _WORK.update(tile_size=ts, width_cells=width_cells, depth_cells=depth_cells, width=width, depth=depth, geo=geo, out=out)
    tasks = only_tiles or _land_tiles(root, manifest, width_cells, depth_cells, ts)
    written = 0
    with mp.get_context("fork").Pool(jobs) as pool:
        for _, _, n in tqdm(pool.imap_unordered(_tile_task, tasks), total=len(tasks), desc="greenness tiles"):
            written += n > 0
    manifest["greenness"] = {
        "path": "greenness", "extension": u8_extension(), "dtype": "uint8", "cell_blocks": CELL_BLOCKS,
        "width_cells": width_cells, "depth_cells": depth_cells, "storage": "tiles", "missing_tile": 0,
        "encoding": "0 = no data, otherwise yearly peak NDVI = value * 0.008 - 1",
        "sources": ["ESA WorldCover 2021 v200 Sentinel-2 NDVI composite (CC BY 4.0). Contains modified Copernicus Sentinel data (2021)."],
    }
    write_manifest(root / "manifest.json", manifest)
    return {"tiles": len(tasks), "tiles_with_data": written}
