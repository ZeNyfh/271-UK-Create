import numpy as np
from rasterio.transform import from_bounds
import shapely

from ukgeo.trees import BROADLEAF, CONIFER, NFI_CLASSES, PARKLAND, _burn_max, decode, encode


def test_encode_packs_type_and_density_and_zero_means_no_trees():
    v = encode(np.array([0.0, 1.0, 0.5, 0.004]), np.array([CONIFER, CONIFER, PARKLAND, BROADLEAF]))
    assert v[0] == 0
    assert decode(int(v[1])) == (1.0, CONIFER)
    density, kind = decode(int(v[2]))
    assert kind == PARKLAND and abs(density - 0.5) < 1 / 63
    assert v[3] == 0  # rounds to no trees, so the type bits are not left behind


def test_nfi_woodland_types_are_mapped_and_non_woodland_is_not():
    assert NFI_CLASSES["Conifer"][1] == CONIFER
    assert NFI_CLASSES["Broadleaved"][1] == BROADLEAF
    for non_woodland in ("Agriculture land", "Grassland", "Urban", "Open water", "Road"):
        assert non_woodland not in NFI_CLASSES


def test_strongest_source_wins_where_shapes_overlap():
    t = from_bounds(0, 0, 4, 4, 4, 4)
    geoms = np.array([shapely.box(0, 0, 4, 4), shapely.box(0, 0, 2, 2)], dtype=object)
    dens = np.array([0.2, 0.9])
    kind = np.array([PARKLAND, CONIFER], dtype=np.uint8)
    d, k = _burn_max((4, 4), t, geoms, dens, kind, np.array([1, 0]), all_touched=False)
    assert d[3, 0] == np.float32(0.9) and k[3, 0] == CONIFER  # south-west corner: both shapes, strong one wins
    assert d[0, 3] == np.float32(0.2) and k[0, 3] == PARKLAND  # north-east: only the park
