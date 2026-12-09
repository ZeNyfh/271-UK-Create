import numpy as np

from ukgeo import bathymetry as b
from ukgeo.tiles import HEIGHT_NODATA, read_layer_tile, region_metadata, write_r16_tile


def _setup(tmp_path, tile_size=16, tiles=2):
    blocks = tile_size * tiles
    height = np.full((blocks, blocks), HEIGHT_NODATA, dtype="<i2")
    height[:, :6] = 300  # land strip in the west
    (tmp_path / "height").mkdir()
    for tz in range(tiles):
        for tx in range(tiles):
            tile = height[tz * tile_size : (tz + 1) * tile_size, tx * tile_size : (tx + 1) * tile_size]
            write_r16_tile(tmp_path / "height" / f"{tx:03d}_{tz:03d}.r16", tile, tile_size)
    work = tmp_path / "work"
    work.mkdir()
    coarse = blocks // b.COARSE_BLOCKS
    rows, cols = np.meshgrid(np.arange(coarse), np.arange(coarse), indexing="ij")
    base = (-2.0 - 3.0 * cols - 0.5 * rows).astype(np.float32)
    np.save(work / "base.npy", base)
    np.save(work / "source.npy", np.full((coarse, coarse), b.SOURCE_DTM_SURVEYED, dtype=np.uint8))
    ctx = {
        "root": str(tmp_path),
        "work": str(work),
        "tile_size": tile_size,
        "tiles": (tiles, tiles),
        "region_tiles": 2,
        "height_layer": {"path": "height", "extension": ".r16", "dtype": "int16_le"},
        "hr": [],
    }
    return ctx, base


def test_tiles_align_with_height_grid_and_are_seam_free(tmp_path):
    ctx, base = _setup(tmp_path)
    b._init_worker(ctx)
    b.build_region((0, 0))
    layer = {"path": "bathymetry", "dtype": "int16_le", **region_metadata("bathymetry", "int16_le", region_tiles=2, missing_tile=HEIGHT_NODATA)}
    full = np.block([[read_layer_tile(tmp_path, layer, tx, tz, 16) for tx in range(2)] for tz in range(2)])
    # Land (height >= domain threshold) is NODATA; the sea is the bilinear coarse field at block centres.
    assert (full[:, :6] == HEIGHT_NODATA).all()
    centres = np.arange(32) + 0.5
    expected = b.bilinear_grid(base, b.grid_coord(centres, b.COARSE_BLOCKS), b.grid_coord(centres, b.COARSE_BLOCKS))
    assert np.array_equal(full[:, 6:], np.rint(expected[:, 6:] * 10).astype("<i2"))
    # No step across the tile boundary at x = 16 beyond the field's own gradient.
    assert np.abs(np.diff(full[:, 14:19].astype(int), axis=1)).max() <= 4
    source_layer = {"path": "bathymetry_source", "dtype": "uint8", **region_metadata("bathymetry_source", "uint8", region_tiles=2, missing_tile=0)}
    source = read_layer_tile(tmp_path, source_layer, 0, 0, 16)
    assert (source[:, :6] == b.SOURCE_NONE).all() and (source[:, 6:] == b.SOURCE_DTM_SURVEYED).all()


def test_gap_fill_between_coast_and_deep_water_is_monotonic_without_ridges():
    values = np.zeros((40, 80), dtype=np.float32)
    weights = np.zeros_like(values)
    values[:, :8], weights[:, :8] = b.COAST_ELEVATION_M, 1.0
    values[:, 64:], weights[:, 64:] = -60.0, 1.0
    filled = b.relax_unknown(b.push_pull_fill(values, weights), weights == 0, b.RELAX_ITERATIONS)
    profile = filled[20]
    assert np.all(np.diff(profile) <= 1e-4)
    assert profile[:8].max() == b.COAST_ELEVATION_M and profile[64:].min() == -60.0


def test_datum_offset_is_spatial_and_matches_ports():
    stations = [b.DatumStation("A", 51.0, -3.0, -6.0), b.DatumStation("B", 53.0, 1.0, -2.0)]
    from pyproj import Transformer

    to_bng = Transformer.from_crs(4326, 27700, always_xy=True)
    ea, na = to_bng.transform(-3.0, 51.0)
    eb, nb = to_bng.transform(1.0, 53.0)
    offset, nearest = b.datum_offset_field(stations, np.array([ea, eb, (ea + eb) / 2]), np.array([na, nb, (na + nb) / 2]))
    assert abs(offset[0] + 6.0) < 0.05 and abs(offset[1] + 2.0) < 0.05
    assert -6.0 < offset[2] < -2.0
    assert nearest[0] < 1.0 and nearest[2] > 100_000


def test_low_ground_without_dtm_keeps_provenance_but_is_not_seabed(tmp_path):
    ctx, _ = _setup(tmp_path)
    height = np.full((32, 32), HEIGHT_NODATA, dtype="<i2")
    height[:, :6] = 300
    height[:, 6:16] = 10  # sub-threshold valid DEM (tidal river / marsh)
    for tz in range(2):
        for tx in range(2):
            write_r16_tile(tmp_path / "height" / f"{tx:03d}_{tz:03d}.r16", height[tz * 16 : (tz + 1) * 16, tx * 16 : (tx + 1) * 16], 16)
    source = np.full((4, 4), b.SOURCE_DTM_SURVEYED, dtype=np.uint8)
    source[:, 1] = b.SOURCE_HEIGHT_LAYER  # blocks 8..15 have no DTM coverage
    source[:, 0] = b.SOURCE_COASTAL_FILL
    np.save(tmp_path / "work" / "source.npy", source)
    b._init_worker(ctx)
    dm, src = b.build_tile(0, 0)
    # Low ground under HEIGHT_LAYER: no seabed elevation, provenance retained.
    assert (dm[:, 8:16] == HEIGHT_NODATA).all()
    assert (src[:, 8:16] == b.SOURCE_HEIGHT_LAYER).all()
    # Low valid height under a marine / coastal-fill coarse source stays in the domain.
    assert (dm[:, 6:8] != HEIGHT_NODATA).all() and (src[:, 6:8] == b.SOURCE_COASTAL_FILL).all()
    # Dry land stays outside the domain.
    assert (dm[:, :6] == HEIGHT_NODATA).all() and (src[:, :6] == b.SOURCE_NONE).all()
    # Open sea inside a low-ground coarse cell is gap-filled base field, i.e. fallback.
    dm_e, src_e = b.build_tile(1, 0)
    assert (dm_e != HEIGHT_NODATA).all() and (src_e == b.SOURCE_DTM_SURVEYED).all()
    source[:, 2] = b.SOURCE_HEIGHT_LAYER
    np.save(tmp_path / "work" / "source.npy", source)
    b._init_worker(ctx)
    dm_e, src_e = b.build_tile(1, 0)
    assert (src_e[:, 0:8] == b.SOURCE_FALLBACK).all() and (dm_e[:, 0:8] != HEIGHT_NODATA).all()
