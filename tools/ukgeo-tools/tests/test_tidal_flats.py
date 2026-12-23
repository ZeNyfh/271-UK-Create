from pathlib import Path

import numpy as np
import pytest

from ukgeo.manifest import read_manifest, write_manifest
from ukgeo.tidal_flats import TIDAL_SEA_DM, mark_tidal_strip_as_sea, tidal_strip_mask
from ukgeo.tiles import HEIGHT_NODATA, pack_layer_regions, read_layer_tile, write_r16_tile


def _coast() -> np.ndarray:
    """West to east: open sea, a wide flat -2.4 m strip, dry land, then a fen basin."""
    heights = np.full((40, 64), 50, dtype=np.int16)
    heights[:, :8] = HEIGHT_NODATA
    heights[:, 8:24] = -24
    heights[10:30, 40:60] = -10
    return heights


def test_flat_strip_touching_the_sea_is_tidal_but_inland_fen_is_not():
    strip = tidal_strip_mask(_coast())
    assert strip[:, 8:24].all()
    assert strip.sum() == 40 * 16


def test_flat_patch_close_to_the_strip_is_tidal_only_when_big():
    heights = _coast()
    heights[5:10, 26:30] = -6
    heights[20:22, 26:28] = -7
    strip = tidal_strip_mask(heights)
    assert strip[5:10, 26:30].all()
    assert not strip[20:22, 26:28].any()


@pytest.mark.parametrize("packed", [False, True])
def test_marks_only_the_strip_and_runs_once(tmp_path: Path, packed: bool):
    tile = _coast()[:, :].repeat(8, axis=0).repeat(8, axis=1)
    tile = np.vstack([tile, np.full((512 - tile.shape[0], 512), 50, dtype=np.int16)])
    tile[100, 191] = -11  # sloping beach inside a strip sample cell
    manifest = {
        "tile_size": 512,
        "world": {"width": 512, "depth": 512, "padded_width": 512, "padded_depth": 512},
        "height": {"path": "height", "extension": ".r16", "dtype": "int16_le", "missing_tile": HEIGHT_NODATA},
    }
    write_r16_tile(tmp_path / "height" / "000_000.r16", tile)
    if packed:
        pack_layer_regions(tmp_path, manifest["height"], manifest, region_tiles=8, delete_raw=True)
    manifest_path = tmp_path / "manifest.json"
    write_manifest(manifest_path, manifest)

    mark_tidal_strip_as_sea(manifest_path=manifest_path, out=tmp_path)

    manifest = read_manifest(manifest_path)
    result = read_layer_tile(tmp_path, manifest["height"], 0, 0, 512)
    expected = np.where(tile == -24, TIDAL_SEA_DM, tile)
    assert np.array_equal(result, expected)
    assert manifest["height_cleanup"]["tidal_strip"]["changed_cells"] == int((tile == -24).sum())
    assert bool(list((tmp_path / "height").glob("*.r16"))) is not packed

    mark_tidal_strip_as_sea(manifest_path=manifest_path, out=tmp_path)
    assert np.array_equal(read_layer_tile(tmp_path, manifest["height"], 0, 0, 512), expected)
