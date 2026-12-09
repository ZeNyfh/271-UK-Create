"""WG4 seabed raster: EMODnet DTM 2024 (+ EMODnet HR DTMs) -> UKGeo ``bathymetry/`` tiles.

The output is aligned 1:1 with ``height/`` tiles (same tile size, origin and region packing).
Values are decimetres in the land layer's vertical reference (ODN in Great Britain); EMODnet
elevations are relative to Lowest Astronomical Tide and are moved onto that reference with a
spatial chart-datum offset field interpolated from NTSLF port datum differences.

Pipeline:

1. Coarse base field on an ``COARSE_BLOCKS`` grid: DTM 2024 bilinear-sampled at cell centres
   (LAT -> ODN), OS/BGS land cells pinned to a shallow coastline elevation, gaps filled with a
   push-pull pyramid plus relaxation, extrapolated DTM cells softened, and a procedural shelf +
   low-frequency detail faded in only where no data is near.
2. HR DTMs resampled onto the block grid per dataset with feathered edges.
3. Per-tile pass: bilinear upsample of the base field, HR overlays blended in, written as
   packed ``.r16rg`` regions plus a ``bathymetry_source`` class layer.
"""
from __future__ import annotations

import csv
import json
import math
import os
import shutil
import zipfile
from concurrent.futures import ProcessPoolExecutor, ThreadPoolExecutor
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import numpy as np
from rich.console import Console
from scipy import ndimage
from tqdm import tqdm

from .coords import tile_filename
from .manifest import read_manifest, write_manifest
from .tiles import HEIGHT_NODATA, read_layer_tile, region_metadata, write_region_file_from_tiles

console = Console()

SCHEMA_VERSION = 1
MANIFEST_VERSION = 2
COARSE_BLOCKS = 8
DATUM_STEP_BLOCKS = 64
SHELF_STEP_BLOCKS = 32
COAST_ELEVATION_M = -2.0
DOMAIN_MAX_DECIMETRES = 50
LAND_MIN_DECIMETRES = 16
HR_FEATHER_BLOCKS = 12.0
INTERP_SMOOTH_SIGMA = 2.0
INTERP_SMOOTH_STRENGTH = 0.75
RELAX_ITERATIONS = 40
FALLBACK_FADE_SIGMA = 6.0
FALLBACK_NOISE_M = 3.0
SHELF_SLOPE = 1.0 / 250.0
SHELF_MAX_DEPTH_M = 120.0
DATUM_LENGTH_M = 20_000.0
MIN_ISLAND_CELLS = 3
STRIP_ROWS = 256

SOURCE_NONE = 0
SOURCE_HR_DTM = 1
SOURCE_DTM_SURVEYED = 2
SOURCE_DTM_INTERPOLATED = 3
SOURCE_FALLBACK = 4
SOURCE_COASTAL_FILL = 5
SOURCE_HEIGHT_LAYER = 6
# Coarse classes whose low (< DOMAIN_MAX_DECIMETRES) valid-height blocks join the seabed domain.
DOMAIN_SOURCES = (SOURCE_HR_DTM, SOURCE_DTM_SURVEYED, SOURCE_DTM_INTERPOLATED, SOURCE_FALLBACK, SOURCE_COASTAL_FILL)
SOURCE_CLASSES = {
    str(SOURCE_NONE): {"name": "none", "note": "Outside the marine domain (land) or no tile."},
    str(SOURCE_HR_DTM): {"name": "emodnet_hr_dtm", "note": "EMODnet high-resolution DTM (feather weight >= 0.5)."},
    str(SOURCE_DTM_SURVEYED): {"name": "emodnet_dtm_surveyed", "note": "EMODnet DTM 2024 cell built from soundings / survey DTMs."},
    str(SOURCE_DTM_INTERPOLATED): {"name": "emodnet_dtm_interpolated", "note": "EMODnet DTM 2024 cell flagged interpolated; low-pass softened."},
    str(SOURCE_FALLBACK): {"name": "procedural_fallback", "note": "No DTM coverage: inpainted from neighbours, shelf and low-frequency detail fade in away from data."},
    str(SOURCE_COASTAL_FILL): {"name": "coastal_fill", "note": "Coarse cell is OS/BGS land; seabed interpolated between the coastline elevation and adjacent data. Not seabed at runtime."},
    str(SOURCE_HEIGHT_LAYER): {"name": "height_layer_low_ground", "note": "Provenance only: no DTM coverage over valid height below the dry-land threshold (tidal river, sub-ODN marsh). Elevation is NODATA; the height layer owns these blocks."},
}

DTM_2024 = {
    "name": "EMODnet Digital Bathymetry (DTM 2024)",
    "doi": "https://doi.org/10.12770/cf51df64-56f9-4a99-b1aa-36b8d7b743a1",
    "download": "https://downloads.emodnet-bathymetry.eu/v12/<tile>_2024.nc.zip",
    "resolution": "1/16 x 1/16 arc-minute (~115 m)",
    "vertical_datum": "Lowest Astronomical Tide (SDN:P01::HGHTALAT)",
    "terms": "EMODnet open data: free re-use with attribution to the EMODnet Bathymetry Consortium; "
    "not for navigation. Underlying surveys may carry their own access terms; only the published "
    "gridded DTM product is used.",
}


@dataclass(frozen=True)
class WorldGrid:
    min_e: float
    max_n: float
    x_scale: float
    y_scale: float
    padded_width: int
    padded_depth: int
    tile_size: int

    @classmethod
    def from_manifest(cls, manifest: dict[str, Any]) -> "WorldGrid":
        geo = manifest["georeferencing"]
        world = manifest["world"]
        return cls(
            min_e=float(geo["bng_min_easting"]),
            max_n=float(geo["bng_max_northing"]),
            x_scale=(float(geo["bng_max_easting"]) - float(geo["bng_min_easting"])) / int(world["width"]),
            y_scale=(float(geo["bng_max_northing"]) - float(geo["bng_min_northing"])) / int(world["depth"]),
            padded_width=int(world["padded_width"]),
            padded_depth=int(world["padded_depth"]),
            tile_size=int(manifest["tile_size"]),
        )

    def bng(self, u: np.ndarray, v: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
        """BNG metres for block-edge coordinates (block ``b`` centre is ``b + 0.5``)."""
        return self.min_e + u * self.x_scale, self.max_n - v * self.y_scale

    def blocks(self, e: np.ndarray, n: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
        return (e - self.min_e) / self.x_scale, (self.max_n - n) / self.y_scale

    @property
    def coarse_shape(self) -> tuple[int, int]:
        return self.padded_depth // COARSE_BLOCKS, self.padded_width // COARSE_BLOCKS

    @property
    def tiles(self) -> tuple[int, int]:
        return self.padded_width // self.tile_size, self.padded_depth // self.tile_size


def grid_coord(block_centres: np.ndarray, step: int) -> np.ndarray:
    """Fractional index into a grid whose cell ``i`` covers blocks ``[i*step, (i+1)*step)``."""
    return block_centres / step - 0.5


def bilinear_grid(arr: np.ndarray, rows_f: np.ndarray, cols_f: np.ndarray) -> np.ndarray:
    """Separable edge-clamped bilinear sample of ``arr`` on an outer product of fractional indices."""
    h, w = arr.shape
    rows_f = np.clip(rows_f, 0.0, h - 1.0)
    cols_f = np.clip(cols_f, 0.0, w - 1.0)
    r0 = np.floor(rows_f).astype(np.int64)
    c0 = np.floor(cols_f).astype(np.int64)
    r1 = np.minimum(r0 + 1, h - 1)
    c1 = np.minimum(c0 + 1, w - 1)
    fr = (rows_f - r0).astype(np.float32)[:, None]
    fc = (cols_f - c0).astype(np.float32)[None, :]
    rmin, rmax = int(r0.min()), int(r1.max())
    cmin, cmax = int(c0.min()), int(c1.max())
    window = np.asarray(arr[rmin : rmax + 1, cmin : cmax + 1], dtype=np.float32)
    r0, r1, c0, c1 = r0 - rmin, r1 - rmin, c0 - cmin, c1 - cmin
    top = window[r0][:, c0] * (1.0 - fc) + window[r0][:, c1] * fc
    bottom = window[r1][:, c0] * (1.0 - fc) + window[r1][:, c1] * fc
    return top * (1.0 - fr) + bottom * fr


def nearest_grid(arr: np.ndarray, rows_f: np.ndarray, cols_f: np.ndarray) -> np.ndarray:
    h, w = arr.shape
    r = np.clip(np.rint(rows_f).astype(np.int64), 0, h - 1)
    c = np.clip(np.rint(cols_f).astype(np.int64), 0, w - 1)
    rmin, cmin = int(r.min()), int(c.min())
    window = np.asarray(arr[rmin : int(r.max()) + 1, cmin : int(c.max()) + 1])
    return window[r - rmin][:, c - cmin]


def smoothstep(x: np.ndarray) -> np.ndarray:
    x = np.clip(x, 0.0, 1.0)
    return x * x * (3.0 - 2.0 * x)


# --------------------------------------------------------------------------------------------
# Lat/lon source grids


@dataclass
class LatLonGrid:
    elevation: np.ndarray
    interpolated: np.ndarray | None
    lon0: float
    lat0: float
    res: float


def sample_latlon(
    arr: np.ndarray, lon0: float, lat0: float, res: float, lon: np.ndarray, lat: np.ndarray, *, min_weight: float = 0.5
) -> np.ndarray:
    """NaN-aware bilinear sample of a north-up lat/lon grid (``lon0``/``lat0`` = centre of [0, 0])."""
    h, w = arr.shape
    fx = (lon - lon0) / res
    fy = (lat0 - lat) / res
    x0 = np.floor(fx).astype(np.int64)
    y0 = np.floor(fy).astype(np.int64)
    tx = (fx - x0).astype(np.float32)
    ty = (fy - y0).astype(np.float32)
    total = np.zeros(lon.shape, dtype=np.float32)
    weight = np.zeros(lon.shape, dtype=np.float32)
    for dy, dx, wgt in ((0, 0, (1 - tx) * (1 - ty)), (0, 1, tx * (1 - ty)), (1, 0, (1 - tx) * ty), (1, 1, tx * ty)):
        xi = x0 + dx
        yi = y0 + dy
        inside = (xi >= 0) & (xi < w) & (yi >= 0) & (yi < h)
        values = np.full(lon.shape, np.nan, dtype=np.float32)
        values[inside] = arr[yi[inside], xi[inside]]
        ok = np.isfinite(values)
        total += np.where(ok, values * wgt, 0.0)
        weight += np.where(ok, wgt, 0.0)
    return np.where(weight >= min_weight, total / np.maximum(weight, 1.0e-6), np.nan).astype(np.float32)


def load_dtm_mosaic(paths: list[Path], bounds: tuple[float, float, float, float]) -> LatLonGrid:
    import rasterio
    from rasterio.windows import Window

    lon_min, lon_max, lat_min, lat_max = bounds
    infos = []
    res = None
    for path in paths:
        with rasterio.open(f"netcdf:{path}:elevation") as ds:
            t = ds.transform
            if res is None:
                res = t.a
            if abs(t.a - res) > 1e-9 or abs(-t.e - res) > 1e-9:
                raise ValueError(f"{path}: resolution {t.a} differs from {res}")
            infos.append((path, t.c, t.f, ds.width, ds.height))
    if res is None:
        raise ValueError("no DTM tiles given")
    ref_c, ref_f = infos[0][1], infos[0][2]
    left = ref_c + math.floor((lon_min - ref_c) / res) * res
    top = ref_f - math.floor((ref_f - lat_max) / res) * res
    ncols = int(math.ceil((lon_max - left) / res))
    nrows = int(math.ceil((top - lat_min) / res))
    elevation = np.full((nrows, ncols), np.nan, dtype=np.float32)
    interpolated = np.zeros((nrows, ncols), dtype=np.uint8)
    for path, c, f, width, height in infos:
        col_off_f = (c - left) / res
        row_off_f = (top - f) / res
        if abs(col_off_f - round(col_off_f)) > 1e-3 or abs(row_off_f - round(row_off_f)) > 1e-3:
            raise ValueError(f"{path}: grid is not aligned with the mosaic")
        col_off, row_off = int(round(col_off_f)), int(round(row_off_f))
        dc0, dr0 = max(0, col_off), max(0, row_off)
        dc1, dr1 = min(ncols, col_off + width), min(nrows, row_off + height)
        if dc0 >= dc1 or dr0 >= dr1:
            continue
        window = Window(dc0 - col_off, dr0 - row_off, dc1 - dc0, dr1 - dr0)
        with rasterio.open(f"netcdf:{path}:elevation") as ds:
            data = ds.read(1, window=window).astype(np.float32)
        with rasterio.open(f"netcdf:{path}:interpolation_flag") as ds:
            flags = ds.read(1, window=window)
        dst = elevation[dr0:dr1, dc0:dc1]
        take = np.isnan(dst) & np.isfinite(data)
        dst[take] = data[take]
        interpolated[dr0:dr1, dc0:dc1][take] = (flags[take] == 1).astype(np.uint8)
        console.print(f"DTM {path.name}: {int(take.sum()):,} cells")
    return LatLonGrid(elevation, interpolated, left + res / 2.0, top - res / 2.0, float(res))


# --------------------------------------------------------------------------------------------
# Vertical datum


@dataclass(frozen=True)
class DatumStation:
    name: str
    lat: float
    lon: float
    offset_m: float


def load_datum_stations(path: Path) -> list[DatumStation]:
    with path.open("r", encoding="utf-8") as fh:
        rows = list(csv.DictReader(line for line in fh if line.strip() and not line.startswith("#")))
    return [
        DatumStation(row["name"], float(row["lat"]), float(row["lon"]), float(row["cd_minus_od_m"]) + float(row["common_offset_m"]))
        for row in rows
    ]


def datum_offset_field(stations: list[DatumStation], e: np.ndarray, n: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """Chart datum minus common datum (m) and distance to the nearest station (m) at BNG points.

    Inverse-distance weighting with a softening length keeps the field smooth between ports;
    far from all ports it relaxes towards a weighted regional mean.
    """
    from pyproj import Transformer

    to_bng = Transformer.from_crs(4326, 27700, always_xy=True)
    numerator = np.zeros(e.shape, dtype=np.float64)
    denominator = np.zeros(e.shape, dtype=np.float64)
    nearest = np.full(e.shape, np.inf, dtype=np.float64)
    for station in stations:
        se, sn = to_bng.transform(station.lon, station.lat)
        d2 = (e - se) ** 2 + (n - sn) ** 2
        weight = 1.0 / (d2 + DATUM_LENGTH_M**2) ** 2
        numerator += weight * station.offset_m
        denominator += weight
        nearest = np.minimum(nearest, d2)
    return (numerator / denominator).astype(np.float32), np.sqrt(nearest).astype(np.float32)


def build_datum_grid(grid: WorldGrid, stations: list[DatumStation]) -> tuple[np.ndarray, np.ndarray]:
    rows = math.ceil(grid.padded_depth / DATUM_STEP_BLOCKS)
    cols = math.ceil(grid.padded_width / DATUM_STEP_BLOCKS)
    u = (np.arange(cols) + 0.5) * DATUM_STEP_BLOCKS
    v = (np.arange(rows) + 0.5) * DATUM_STEP_BLOCKS
    e, n = grid.bng(u[None, :], v[:, None])
    return datum_offset_field(stations, np.broadcast_to(e, (rows, cols)), np.broadcast_to(n, (rows, cols)))


# --------------------------------------------------------------------------------------------
# Coarse field helpers


def push_pull_fill(values: np.ndarray, weights: np.ndarray) -> np.ndarray:
    """Fill ``weights == 0`` cells from a weighted image pyramid; known cells are preserved."""
    levels: list[tuple[np.ndarray, np.ndarray]] = []
    v = (np.nan_to_num(values) * weights).astype(np.float32)
    w = weights.astype(np.float32)
    while v.shape[0] > 1 or v.shape[1] > 1:
        levels.append((v, w))
        v = _downsample_sum(v)
        w = _downsample_sum(w)
    filled = np.where(w > 0, v / np.maximum(w, 1.0e-12), 0.0).astype(np.float32)
    for v, w in reversed(levels):
        up = _upsample2(filled, v.shape)
        alpha = np.minimum(w, 1.0)
        mean = np.where(w > 0, v / np.maximum(w, 1.0e-12), 0.0)
        filled = (alpha * mean + (1.0 - alpha) * up).astype(np.float32)
    return filled


def _downsample_sum(a: np.ndarray) -> np.ndarray:
    h, w = a.shape
    if h % 2 or w % 2:
        a = np.pad(a, ((0, h % 2), (0, w % 2)))
    return a.reshape(a.shape[0] // 2, 2, a.shape[1] // 2, 2).sum(axis=(1, 3), dtype=np.float32)


def _upsample2(c: np.ndarray, shape: tuple[int, int]) -> np.ndarray:
    """Centre-aligned bilinear x2 upsample (edge clamped), cropped to ``shape``."""
    out = c
    for axis in (0, 1):
        prev = np.concatenate([np.take(out, [0], axis=axis), np.take(out, range(out.shape[axis] - 1), axis=axis)], axis=axis)
        nxt = np.concatenate([np.take(out, range(1, out.shape[axis]), axis=axis), np.take(out, [-1], axis=axis)], axis=axis)
        even = 0.75 * out + 0.25 * prev
        odd = 0.75 * out + 0.25 * nxt
        stacked = np.stack([even, odd], axis=axis + 1)
        new_shape = list(out.shape)
        new_shape[axis] *= 2
        out = stacked.reshape(new_shape)
    return out[: shape[0], : shape[1]].astype(np.float32)


def relax_unknown(field: np.ndarray, unknown: np.ndarray, iterations: int) -> np.ndarray:
    """Jacobi smoothing restricted to filled cells; removes pyramid block artefacts."""
    if not unknown.any():
        return field
    rows = np.flatnonzero(unknown.any(axis=1))
    r0, r1 = max(0, rows[0] - 1), min(field.shape[0], rows[-1] + 2)
    sub = field[r0:r1].copy()
    mask = unknown[r0:r1]
    for _ in range(iterations):
        smooth = ndimage.uniform_filter(sub, size=3, mode="nearest")
        sub[mask] = smooth[mask]
    field[r0:r1] = sub
    return field


def fallback_detail(rows: np.ndarray, cols: np.ndarray, cell_metres: float) -> np.ndarray:
    """Deterministic low-frequency seabed undulation in [-1, 1] from global coarse indices."""
    y = rows[:, None].astype(np.float64) * cell_metres
    x = cols[None, :].astype(np.float64) * cell_metres
    total = np.zeros((rows.size, cols.size), dtype=np.float64)
    norm = 0.0
    for wavelength, amp, angle, phase in (
        (6100.0, 1.0, 0.31, 1.7),
        (4300.0, 0.8, 1.93, 4.1),
        (2700.0, 0.6, 2.71, 0.6),
        (1800.0, 0.45, 0.97, 2.9),
        (1150.0, 0.3, 2.24, 5.3),
        (760.0, 0.2, 1.38, 3.6),
    ):
        k = 2.0 * math.pi / wavelength
        total += amp * np.sin((x * math.cos(angle) + y * math.sin(angle)) * k + phase)
        norm += amp
    return (total / norm).astype(np.float32)


def coastal_shelf(land_frac: np.ndarray, grid: WorldGrid) -> np.ndarray:
    """Broad shelf elevation (m) from a coarsened coastline with tiny islands removed."""
    factor = SHELF_STEP_BLOCKS // COARSE_BLOCKS
    h, w = land_frac.shape
    hp, wp = math.ceil(h / factor) * factor, math.ceil(w / factor) * factor
    padded = np.pad(land_frac, ((0, hp - h), (0, wp - w)))
    land = padded.reshape(hp // factor, factor, wp // factor, factor).mean(axis=(1, 3)) >= 0.5
    labels, count = ndimage.label(land)
    if count:
        sizes = ndimage.sum(land, labels, index=np.arange(1, count + 1))
        land &= np.isin(labels, np.flatnonzero(sizes >= MIN_ISLAND_CELLS) + 1)
    metres = SHELF_STEP_BLOCKS * 0.5 * (grid.x_scale + grid.y_scale)
    distance = ndimage.distance_transform_edt(~land).astype(np.float32) * metres
    shelf = (COAST_ELEVATION_M - np.minimum(SHELF_MAX_DEPTH_M, distance * SHELF_SLOPE)).astype(np.float32)
    centres_r = (np.arange(h) + 0.5) * COARSE_BLOCKS
    centres_c = (np.arange(w) + 0.5) * COARSE_BLOCKS
    return bilinear_grid(shelf, grid_coord(centres_r, SHELF_STEP_BLOCKS), grid_coord(centres_c, SHELF_STEP_BLOCKS))


def coarse_height_summary(root: Path, manifest: dict[str, Any], grid: WorldGrid, jobs: int) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Per coarse cell: dry-land fraction, low-ground fraction and mean low-ground elevation (m)."""
    tiles_x, tiles_z = grid.tiles
    cells = grid.tile_size // COARSE_BLOCKS
    land_frac = np.zeros(grid.coarse_shape, dtype=np.float32)
    low_frac = np.zeros(grid.coarse_shape, dtype=np.float32)
    low_mean = np.zeros(grid.coarse_shape, dtype=np.float32)
    layer = manifest["height"]

    def work(tile_z: int) -> None:
        rows = slice(tile_z * cells, (tile_z + 1) * cells)
        for tile_x in range(tiles_x):
            tile = read_layer_tile(root, layer, tile_x, tile_z, grid.tile_size)
            valid = tile != HEIGHT_NODATA
            if not valid.any():
                continue
            cols = slice(tile_x * cells, (tile_x + 1) * cells)
            land = valid & (tile >= LAND_MIN_DECIMETRES)
            low = valid & ~land
            land_frac[rows, cols] = land.reshape(cells, COARSE_BLOCKS, cells, COARSE_BLOCKS).mean(axis=(1, 3))
            if low.any():
                count = low.reshape(cells, COARSE_BLOCKS, cells, COARSE_BLOCKS).sum(axis=(1, 3))
                total = np.where(low, tile.astype(np.float32), 0.0).reshape(cells, COARSE_BLOCKS, cells, COARSE_BLOCKS).sum(axis=(1, 3))
                low_frac[rows, cols] = count / float(COARSE_BLOCKS * COARSE_BLOCKS)
                low_mean[rows, cols] = np.where(count > 0, total / np.maximum(count, 1) / 10.0, 0.0)

    with ThreadPoolExecutor(max_workers=max(1, jobs)) as pool:
        list(tqdm(pool.map(work, range(tiles_z)), total=tiles_z, desc="height summary rows"))
    return land_frac, low_frac, low_mean


def world_lonlat_bounds(grid: WorldGrid, margin: float = 0.05) -> tuple[float, float, float, float]:
    from pyproj import Transformer

    to_wgs = Transformer.from_crs(27700, 4326, always_xy=True)
    u = np.linspace(0, grid.padded_width, 200)
    v = np.linspace(0, grid.padded_depth, 200)
    uu, vv = np.meshgrid(u, v)
    lon, lat = to_wgs.transform(*grid.bng(uu, vv))
    return float(lon.min() - margin), float(lon.max() + margin), float(lat.min() - margin), float(lat.max() + margin)


def build_coarse_field(
    *,
    root: Path,
    manifest: dict[str, Any],
    grid: WorldGrid,
    dtm_paths: list[Path],
    datum: np.ndarray,
    jobs: int,
) -> tuple[np.ndarray, np.ndarray, dict[str, Any]]:
    from pyproj import Transformer

    h8, w8 = grid.coarse_shape
    console.print(f"Coarse grid {w8}x{h8} ({COARSE_BLOCKS} blocks/cell)")
    land_frac, low_frac, low_mean = coarse_height_summary(root, manifest, grid, jobs)
    land = land_frac >= 0.5
    low_ground = ~land & (low_frac >= 0.5)

    mosaic = load_dtm_mosaic(dtm_paths, world_lonlat_bounds(grid))
    interp_src = np.where(np.isfinite(mosaic.elevation), mosaic.interpolated.astype(np.float32), np.nan).astype(np.float32)
    mosaic.interpolated = None
    to_wgs = Transformer.from_crs(27700, 4326, always_xy=True)
    dtm = np.full((h8, w8), np.nan, dtype=np.float32)
    interp_weight = np.zeros((h8, w8), dtype=np.float32)
    cols = np.arange(w8)
    u = (cols + 0.5) * COARSE_BLOCKS
    datum_cols = grid_coord(u, DATUM_STEP_BLOCKS)
    for r0 in tqdm(range(0, h8, STRIP_ROWS), desc="DTM sample strips"):
        rows = np.arange(r0, min(h8, r0 + STRIP_ROWS))
        v = (rows + 0.5) * COARSE_BLOCKS
        e, n = grid.bng(u[None, :], v[:, None])
        lon, lat = to_wgs.transform(np.broadcast_to(e, (rows.size, w8)), np.broadcast_to(n, (rows.size, w8)))
        elev = sample_latlon(mosaic.elevation, mosaic.lon0, mosaic.lat0, mosaic.res, lon, lat)
        offset = bilinear_grid(datum, grid_coord(v, DATUM_STEP_BLOCKS), datum_cols)
        dtm[rows] = elev + offset
        interp_weight[rows] = np.nan_to_num(
            sample_latlon(interp_src, mosaic.lon0, mosaic.lat0, mosaic.res, lon, lat, min_weight=0.01)
        )
    del mosaic, interp_src

    known_dtm = np.isfinite(dtm) & ~land
    low_ground &= ~known_dtm
    weights = (land | low_ground | known_dtm).astype(np.float32)
    values = np.where(land, COAST_ELEVATION_M, np.where(low_ground, low_mean, np.where(known_dtm, dtm, 0.0))).astype(np.float32)
    del dtm, low_mean, low_frac
    console.print("Filling gaps (push-pull + relaxation)")
    field = push_pull_fill(values, weights)
    del values
    unknown = weights == 0
    field = relax_unknown(field, unknown, RELAX_ITERATIONS)

    interpolated = known_dtm & (interp_weight >= 0.5)
    del interp_weight
    if interpolated.any():
        smooth = ndimage.gaussian_filter(field, INTERP_SMOOTH_SIGMA, mode="nearest")
        blend = ndimage.gaussian_filter(interpolated.astype(np.float32), INTERP_SMOOTH_SIGMA, mode="nearest") * INTERP_SMOOTH_STRENGTH
        blend[land | low_ground] = 0.0
        field += blend * (smooth - field)
        del smooth, blend

    console.print("Procedural fallback (shelf + low-frequency detail away from data)")
    knownness = ndimage.gaussian_filter(weights, FALLBACK_FADE_SIGMA, mode="nearest")
    fade = (smoothstep((0.5 - knownness) / 0.5) * unknown).astype(np.float32)
    del knownness, weights
    fallback_rows = np.flatnonzero(fade.max(axis=1) > 1.0e-4)
    if fallback_rows.size:
        shelf = coastal_shelf(land_frac, grid)
        cell_metres = COARSE_BLOCKS * 0.5 * (grid.x_scale + grid.y_scale)
        for r0 in range(0, fallback_rows.size, STRIP_ROWS):
            rows = fallback_rows[r0 : r0 + STRIP_ROWS]
            f = fade[rows]
            base = field[rows]
            detail = fallback_detail(rows, cols, cell_metres) * FALLBACK_NOISE_M
            field[rows] = base + f * (np.minimum(base, shelf[rows]) - base) + f * detail
        del shelf

    source = np.full((h8, w8), SOURCE_FALLBACK, dtype=np.uint8)
    source[known_dtm] = SOURCE_DTM_SURVEYED
    source[interpolated] = SOURCE_DTM_INTERPOLATED
    source[land] = SOURCE_COASTAL_FILL
    source[low_ground] = SOURCE_HEIGHT_LAYER
    stats = {
        "coarse_cells": int(h8 * w8),
        "coarse_land_cells": int(land.sum()),
        "coarse_low_ground_cells": int(low_ground.sum()),
        "coarse_dtm_surveyed_cells": int((known_dtm & ~interpolated).sum()),
        "coarse_dtm_interpolated_cells": int(interpolated.sum()),
        "coarse_fallback_cells": int(unknown.sum()),
        "coarse_fallback_faded_cells": int((fade > 0.5).sum()),
    }
    return field, source, stats


# --------------------------------------------------------------------------------------------
# High-resolution DTMs


def _hr_bbox(ds, grid: WorldGrid) -> tuple[int, int, int, int] | None:
    from pyproj import Transformer

    to_bng = Transformer.from_crs(4326, 27700, always_xy=True)
    b = ds.bounds
    t = np.linspace(0.0, 1.0, 64)
    lon = np.concatenate([b.left + t * (b.right - b.left), np.full(64, b.right), b.left + t * (b.right - b.left), np.full(64, b.left)])
    lat = np.concatenate([np.full(64, b.bottom), b.bottom + t * (b.top - b.bottom), np.full(64, b.top), b.bottom + t * (b.top - b.bottom)])
    bx, bz = grid.blocks(*to_bng.transform(lon, lat))
    x0 = max(0, int(math.floor(bx.min())) - 1)
    z0 = max(0, int(math.floor(bz.min())) - 1)
    x1 = min(grid.padded_width, int(math.ceil(bx.max())) + 1)
    z1 = min(grid.padded_depth, int(math.ceil(bz.max())) + 1)
    if x0 >= x1 or z0 >= z1:
        return None
    return x0, z0, x1, z1


def prepare_hr_dataset(zip_path: Path, grid: WorldGrid, datum: np.ndarray, work: Path) -> dict[str, Any] | None:
    """Resample one HR DTM onto its block-grid bounding box (value + feather weight .npy)."""
    import rasterio
    from rasterio.windows import Window
    from pyproj import Transformer

    ident = zip_path.name.removesuffix(".emo.zip").removesuffix(".zip")
    with zipfile.ZipFile(zip_path) as zf:
        members = [m for m in zf.namelist() if m.lower().endswith(".nc")]
        if not members:
            return {"id": ident, "skipped": "no NetCDF grid in archive"}
        tmp = work / "hr_extract"
        tmp.mkdir(parents=True, exist_ok=True)
        nc_path = tmp / Path(members[0]).name
        with zf.open(members[0]) as src, nc_path.open("wb") as dst:
            shutil.copyfileobj(src, dst)
    try:
        with rasterio.open(f"netcdf:{nc_path}:elevation") as ds:
            bbox = _hr_bbox(ds, grid)
            if bbox is None:
                return {"id": ident, "skipped": "outside world extent"}
            x0, z0, x1, z1 = bbox
            width, height = x1 - x0, z1 - z0
            res = ds.transform.a
            t = ds.transform
            lon0, lat0 = t.c + res / 2.0, t.f - res / 2.0
            block_deg = 0.5 * (grid.x_scale + grid.y_scale) / 111_000.0
            sigma = 0.5 * block_deg / res
            to_wgs = Transformer.from_crs(27700, 4326, always_xy=True)
            out_dir = work / "hr"
            out_dir.mkdir(parents=True, exist_ok=True)
            value = np.lib.format.open_memmap(out_dir / f"{ident}.value.npy", mode="w+", dtype=np.float32, shape=(height, width))
            u = np.arange(x0, x1) + 0.5
            datum_cols = grid_coord(u, DATUM_STEP_BLOCKS)
            for r0 in range(0, height, STRIP_ROWS):
                rows = np.arange(z0 + r0, min(z1, z0 + r0 + STRIP_ROWS))
                v = rows + 0.5
                e, n = grid.bng(u[None, :], v[:, None])
                lon, lat = to_wgs.transform(np.broadcast_to(e, (rows.size, width)), np.broadcast_to(n, (rows.size, width)))
                c0 = int(math.floor((lon.min() - lon0) / res)) - 2
                c1 = int(math.ceil((lon.max() - lon0) / res)) + 3
                rr0 = int(math.floor((lat0 - lat.max()) / res)) - 2
                rr1 = int(math.ceil((lat0 - lat.min()) / res)) + 3
                c0, rr0 = max(0, c0), max(0, rr0)
                c1, rr1 = min(ds.width, c1), min(ds.height, rr1)
                strip = value[r0 : r0 + rows.size]
                if c0 >= c1 or rr0 >= rr1:
                    strip[:] = np.nan
                    continue
                data = ds.read(1, window=Window(c0, rr0, c1 - c0, rr1 - rr0)).astype(np.float32)
                if sigma > 0.7:
                    ok = np.isfinite(data)
                    num = ndimage.gaussian_filter(np.where(ok, data, 0.0), sigma)
                    den = ndimage.gaussian_filter(ok.astype(np.float32), sigma)
                    data = np.where(ok, num / np.maximum(den, 1.0e-6), np.nan).astype(np.float32)
                elev = sample_latlon(data, lon0 + c0 * res, lat0 - rr0 * res, res, lon, lat)
                strip[:] = elev + bilinear_grid(datum, grid_coord(v, DATUM_STEP_BLOCKS), datum_cols)
            value.flush()
        valid = np.isfinite(value)
        count = int(valid.sum())
        if count == 0:
            del value
            (out_dir / f"{ident}.value.npy").unlink(missing_ok=True)
            return {"id": ident, "skipped": "no valid cells inside world extent"}
        weight = hr_feather_weight(valid)
        value[~valid] = 0.0
        value.flush()
        np.save(out_dir / f"{ident}.weight.npy", weight)
        del weight
        return {
            "id": ident,
            "x0": x0,
            "z0": z0,
            "width": width,
            "height": height,
            "valid_blocks": count,
            "resolution_deg": float(res),
        }
    finally:
        nc_path.unlink(missing_ok=True)


def hr_feather_weight(valid: np.ndarray, step: int = 4) -> np.ndarray:
    """Edge feather (0 at the data boundary -> 1 inside) from a distance transform on a coarsened mask.

    Coarse cells count as valid only when fully valid, so the feather never reaches outside the data.
    """
    h, w = valid.shape
    hp, wp = math.ceil(h / step) * step, math.ceil(w / step) * step
    padded = np.zeros((hp, wp), dtype=bool)
    padded[:h, :w] = valid
    coarse = padded.reshape(hp // step, step, wp // step, step).all(axis=(1, 3))
    distance = ndimage.distance_transform_edt(np.pad(coarse, 1))[1:-1, 1:-1].astype(np.float32) * step
    rows = grid_coord(np.arange(h) + 0.5, step)
    weight = np.empty((h, w), dtype=np.float32)
    cols = grid_coord(np.arange(w) + 0.5, step)
    for r0 in range(0, h, 1024):
        sl = slice(r0, min(h, r0 + 1024))
        weight[sl] = smoothstep((bilinear_grid(distance, rows[sl], cols) - step) / HR_FEATHER_BLOCKS)
    weight[~valid] = 0.0
    return weight


# --------------------------------------------------------------------------------------------
# Tile pass

_CTX: dict[str, Any] = {}


def _init_worker(ctx: dict[str, Any]) -> None:
    _CTX.clear()
    _CTX.update(ctx)
    work = Path(ctx["work"])
    _CTX["base"] = np.load(work / "base.npy", mmap_mode="r")
    _CTX["source"] = np.load(work / "source.npy", mmap_mode="r")
    hr = []
    for info in ctx["hr"]:
        hr.append(
            (
                info,
                np.load(work / "hr" / f"{info['id']}.value.npy", mmap_mode="r"),
                np.load(work / "hr" / f"{info['id']}.weight.npy", mmap_mode="r"),
            )
        )
    _CTX["hr_arrays"] = hr


def build_tile(tile_x: int, tile_z: int) -> tuple[np.ndarray, np.ndarray] | None:
    ts = _CTX["tile_size"]
    height = read_layer_tile(Path(_CTX["root"]), _CTX["height_layer"], tile_x, tile_z, ts)
    sea = height == HEIGHT_NODATA
    low = ~sea & (height < DOMAIN_MAX_DECIMETRES)
    if not (sea | low).any():
        return None
    bx0, bz0 = tile_x * ts, tile_z * ts
    rows_f = grid_coord(np.arange(bz0, bz0 + ts) + 0.5, COARSE_BLOCKS)
    cols_f = grid_coord(np.arange(bx0, bx0 + ts) + 0.5, COARSE_BLOCKS)
    value = bilinear_grid(_CTX["base"], rows_f, cols_f)
    source = nearest_grid(_CTX["source"], rows_f, cols_f).astype(np.uint8)
    for info, hr_value, hr_weight in _CTX["hr_arrays"]:
        x0, z0 = info["x0"], info["z0"]
        ix0, iz0 = max(bx0, x0), max(bz0, z0)
        ix1, iz1 = min(bx0 + ts, x0 + info["width"]), min(bz0 + ts, z0 + info["height"])
        if ix0 >= ix1 or iz0 >= iz1:
            continue
        w = np.asarray(hr_weight[iz0 - z0 : iz1 - z0, ix0 - x0 : ix1 - x0])
        if not (w > 0).any():
            continue
        v = np.asarray(hr_value[iz0 - z0 : iz1 - z0, ix0 - x0 : ix1 - x0])
        sl = (slice(iz0 - bz0, iz1 - bz0), slice(ix0 - bx0, ix1 - bx0))
        value[sl] += w * (v - value[sl])
        source[sl][w >= 0.5] = SOURCE_HR_DTM
    # Low valid height only becomes seabed under marine coverage; low ground without a DTM keeps
    # its provenance class but no elevation, so runtime rivers there keep the height-layer bed.
    low_ground = low & (source == SOURCE_HEIGHT_LAYER)
    domain = sea | (low & np.isin(source, DOMAIN_SOURCES))
    # Open sea inside a low-ground coarse cell only has the gap-filled base field.
    source[sea & (source == SOURCE_HEIGHT_LAYER)] = SOURCE_FALLBACK
    dm = np.rint(value * 10.0).clip(-32767, 32767).astype("<i2")
    dm[~domain] = HEIGHT_NODATA
    source[~domain] = SOURCE_NONE
    source[low_ground] = SOURCE_HEIGHT_LAYER
    return dm, source


def build_region(args: tuple[int, int]) -> dict[str, Any]:
    region_x, region_z = args
    rt = _CTX["region_tiles"]
    tiles_x, tiles_z = _CTX["tiles"]
    ts = _CTX["tile_size"]
    root = Path(_CTX["root"])
    values: list[np.ndarray | None] = []
    sources: list[np.ndarray | None] = []
    counts = np.zeros(len(SOURCE_CLASSES), dtype=np.int64)
    lo, hi = 32767, -32768
    for local_z in range(rt):
        for local_x in range(rt):
            tile_x, tile_z = region_x * rt + local_x, region_z * rt + local_z
            built = build_tile(tile_x, tile_z) if tile_x < tiles_x and tile_z < tiles_z else None
            if built is None:
                values.append(None)
                sources.append(None)
                continue
            dm, source = built
            values.append(dm)
            sources.append(source)
            counts += np.bincount(source.ravel(), minlength=len(SOURCE_CLASSES))[: len(SOURCE_CLASSES)]
            valid = dm[dm != HEIGHT_NODATA]
            if valid.size:
                lo, hi = min(lo, int(valid.min())), max(hi, int(valid.max()))
    if all(tile is None for tile in values):
        return {"counts": counts.tolist(), "min": lo, "max": hi}
    name = tile_filename(region_x, region_z, "")
    write_region_file_from_tiles(
        root / "bathymetry" / "regions" / f"{name}.r16rg", tiles=values, tile_size=ts, region_tiles=rt, dtype="int16_le", missing_tile=HEIGHT_NODATA
    )
    write_region_file_from_tiles(
        root / "bathymetry_source" / "regions" / f"{name}.u8rg", tiles=sources, tile_size=ts, region_tiles=rt, dtype="uint8", missing_tile=0
    )
    return {"counts": counts.tolist(), "min": lo, "max": hi}


# --------------------------------------------------------------------------------------------
# Entry point


def make_bathymetry_tiles(
    *,
    manifest_path: Path,
    out: Path,
    dtm_paths: list[Path],
    datum_stations: Path,
    hr_dir: Path | None = None,
    work_dir: Path | None = None,
    jobs: int = 8,
    reuse_work: bool = False,
) -> None:
    manifest = read_manifest(manifest_path)
    grid = WorldGrid.from_manifest(manifest)
    work = work_dir or (out / ".bathymetry-work")
    work.mkdir(parents=True, exist_ok=True)
    stations = load_datum_stations(datum_stations)
    datum, nearest_station = build_datum_grid(grid, stations)
    np.save(work / "datum.npy", datum)

    stats_path = work / "coarse_stats.json"
    if reuse_work and (work / "base.npy").exists() and stats_path.exists():
        coarse_stats = json.loads(stats_path.read_text())
        console.print("Reusing coarse base field from work dir")
    else:
        base, source, coarse_stats = build_coarse_field(
            root=out, manifest=manifest, grid=grid, dtm_paths=dtm_paths, datum=datum, jobs=jobs
        )
        np.save(work / "base.npy", base)
        np.save(work / "source.npy", source)
        stats_path.write_text(json.dumps(coarse_stats, indent=2))
        del base, source

    hr_used: list[dict[str, Any]] = []
    hr_skipped: list[dict[str, Any]] = []
    if hr_dir is not None and hr_dir.is_dir():
        index_path = work / "hr_index.json"
        cached = json.loads(index_path.read_text()) if reuse_work and index_path.exists() else {}
        footprints = _hr_footprint_metadata(hr_dir)
        for zip_path in tqdm(sorted(hr_dir.glob("*.zip")), desc="HR DTMs"):
            ident = zip_path.name.removesuffix(".emo.zip").removesuffix(".zip")
            info = cached.get(ident)
            if info is None or ("skipped" not in info and not (work / "hr" / f"{ident}.weight.npy").exists()):
                try:
                    info = prepare_hr_dataset(zip_path, grid, datum, work)
                except Exception as exc:  # corrupt archive / unreadable grid
                    info = {"id": ident, "skipped": f"error: {exc}"}
                cached[ident] = info
                index_path.write_text(json.dumps(cached, indent=2))
            meta = footprints.get(ident, {})
            if info is None or "skipped" in info:
                hr_skipped.append({**(info or {"id": ident}), **meta})
            else:
                hr_used.append({**info, **meta})
        # Coarser datasets first so finer surveys win where they overlap.
        hr_used.sort(key=lambda item: -item["resolution_deg"])

    for layer in ("bathymetry", "bathymetry_source"):
        shutil.rmtree(out / layer, ignore_errors=True)
    rt = int(manifest.get("tile_storage", {}).get("region_tiles", manifest["height"].get("region_tiles", 8)))
    tiles_x, tiles_z = grid.tiles
    ctx = {
        "root": str(out),
        "work": str(work),
        "tile_size": grid.tile_size,
        "tiles": (tiles_x, tiles_z),
        "region_tiles": rt,
        "height_layer": manifest["height"],
        "hr": hr_used,
    }
    regions = [(rx, rz) for rz in range(math.ceil(tiles_z / rt)) for rx in range(math.ceil(tiles_x / rt))]
    counts = np.zeros(len(SOURCE_CLASSES), dtype=np.int64)
    lo, hi = 32767, -32768
    with ProcessPoolExecutor(max_workers=max(1, jobs), initializer=_init_worker, initargs=(ctx,)) as pool:
        for result in tqdm(pool.map(build_region, regions), total=len(regions), desc="bathymetry regions"):
            counts += np.asarray(result["counts"], dtype=np.int64)
            lo, hi = min(lo, result["min"]), max(hi, result["max"])

    marine = (nearest_station >= 0)
    manifest["manifest_version"] = MANIFEST_VERSION
    manifest["bathymetry"] = {
        "schema_version": SCHEMA_VERSION,
        "path": "bathymetry",
        "extension": ".r16",
        "dtype": "int16_le",
        "unit": "decimetres",
        "scale_to_metres": 0.1,
        "nodata": int(HEIGHT_NODATA),
        "note": "Seabed elevation in the height layer's vertical reference. Valid only inside the "
        "marine domain; NODATA elsewhere (including low ground without DTM coverage). Aligned 1:1 with height tiles.",
        "vertical_datum": {
            "reference": "Ordnance Datum Newlyn (GB); OD Belfast/Malin-equivalent (Ireland, Isle of Man local OD)",
            "same_as_layer": "height",
            "sea_level_y_represents": "common water datum (~mean sea level); Minecraft Y = height.sea_level_y",
        },
        "domain": {
            "rule": f"height NODATA, or height < {DOMAIN_MAX_DECIMETRES} dm under a marine coarse source "
            "(HR / surveyed / interpolated DTM, fallback, coastal fill); low ground without DTM coverage is "
            "NODATA with source class height_layer_low_ground (provenance only)",
            "land_mask_rule": f"height >= {LAND_MIN_DECIMETRES} dm (coarse cell land fraction >= 0.5)",
        },
        **region_metadata("bathymetry", "int16_le", region_tiles=rt, missing_tile=HEIGHT_NODATA),
        "source_layer": {
            "path": "bathymetry_source",
            "extension": ".u8",
            "dtype": "uint8",
            "classes": SOURCE_CLASSES,
            **region_metadata("bathymetry_source", "uint8", region_tiles=rt, missing_tile=0),
        },
        "sources": {
            "standard_dtm": {**DTM_2024, "tiles": [p.name for p in dtm_paths]},
            "high_resolution": {
                "collection": "EMODnet Bathymetry High Resolution DTMs (WFS emodnet:hr_bathymetry_area)",
                "download": "https://downloads.emodnet-bathymetry.eu/high_resolution/<id>.emo.zip (NetCDF member)",
                "vertical_datum": "Lowest Astronomical Tide",
                "used": hr_used,
                "skipped": hr_skipped,
            },
        },
        "datum_transformation": {
            "from": "Lowest Astronomical Tide (EMODnet chart datum)",
            "to": "Ordnance Datum Newlyn / common land datum",
            "method": "elevation_common = elevation_LAT + offset(x, z); offset = CD - OD interpolated by "
            f"inverse-distance weighting (w = 1/(d^2 + L^2)^2, L = {DATUM_LENGTH_M:.0f} m) from port values",
            "stations_source": "NTSLF 'Chart datum and ordnance datum' (https://ntslf.org/tides/datum)",
            "stations_file": datum_stations.name,
            "station_count": len(stations),
            "grid_step_blocks": DATUM_STEP_BLOCKS,
            "offset_range_m": [float(datum.min()), float(datum.max())],
            "max_distance_to_station_km": float(nearest_station[marine].max() / 1000.0),
            "uncertainty": "About +/-0.3 m within ~20 km of a listed port; offshore the offset relaxes "
            "towards regional port values and may differ from true LAT by 1-1.5 m (no open VORF-equivalent "
            "model is used). Irish values use OD Belfast = OD Dublin + 2.71 m.",
        },
        "processing": {
            "coarse_blocks": COARSE_BLOCKS,
            "coarse_resampling": "NaN-aware bilinear from DTM cell centres",
            "block_resampling": "bilinear upsample of coarse field; HR DTMs bilinear (pre-smoothed when finer than a block)",
            "coast_elevation_m": COAST_ELEVATION_M,
            "gap_fill": f"push-pull pyramid + {RELAX_ITERATIONS} relaxation passes",
            "interpolated_cell_smoothing": {"sigma_cells": INTERP_SMOOTH_SIGMA, "strength": INTERP_SMOOTH_STRENGTH},
            "hr_feather_blocks": HR_FEATHER_BLOCKS,
            "fallback": {
                "fade_sigma_cells": FALLBACK_FADE_SIGMA,
                "detail_amplitude_m": FALLBACK_NOISE_M,
                "shelf_slope": SHELF_SLOPE,
                "shelf_max_depth_m": SHELF_MAX_DEPTH_M,
                "shelf_grid_blocks": SHELF_STEP_BLOCKS,
                "min_island_cells": MIN_ISLAND_CELLS,
            },
        },
        "statistics": {
            **coarse_stats,
            "block_counts_by_source": {SOURCE_CLASSES[str(i)]["name"]: int(c) for i, c in enumerate(counts)},
            "min_decimetres": int(lo),
            "max_decimetres": int(hi),
        },
    }
    write_manifest(out / "manifest.json", manifest)
    console.print(f"[green]Bathymetry written: {int(counts[1:].sum()):,} blocks, range {lo / 10:.1f}..{hi / 10:.1f} m[/green]")


def _hr_footprint_metadata(hr_dir: Path) -> dict[str, dict[str, Any]]:
    path = hr_dir / "footprints_uk_extent.geojson"
    if not path.exists():
        return {}
    result: dict[str, dict[str, Any]] = {}
    for feature in json.loads(path.read_text()).get("features", []):
        props = feature.get("properties", {})
        url = str(props.get("download_url", ""))
        ident = url.rsplit("/", 1)[-1].removesuffix(".emo.zip")
        if ident:
            result[ident] = {
                "edmo_id": props.get("edmo_id"),
                "resolution_arcmin_fraction": f"1/{props.get('resolution')}",
                "release": props.get("release"),
                "metadata_url": props.get("metadata_url"),
            }
    return result
