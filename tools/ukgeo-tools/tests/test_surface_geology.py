from __future__ import annotations

import numpy as np

from ukgeo.surface import remove_isolated_surface_pixels


def test_remove_isolated_single_pixel():
    arr = np.full((9, 9), 3, dtype=np.uint8)
    arr[4, 4] = 7
    changed = remove_isolated_surface_pixels(arr, max_island=3)
    assert changed >= 1
    assert int(arr[4, 4]) == 3


def test_remove_small_cluster_keeps_large_region():
    arr = np.zeros((16, 16), dtype=np.uint8)
    arr[:, :] = 1
    arr[2:10, 2:10] = 2  # large region
    arr[12, 12] = 5
    arr[12, 13] = 5
    arr[13, 12] = 5  # 3-pixel island
    changed = remove_isolated_surface_pixels(arr, max_island=3)
    assert changed >= 3
    assert int(arr[12, 12]) != 5
    assert int(arr[5, 5]) == 2
    assert np.sum(arr == 2) == 64


def test_legitimate_boundary_stays_sharp():
    arr = np.zeros((12, 12), dtype=np.uint8)
    arr[:, :6] = 1
    arr[:, 6:] = 2
    before = arr.copy()
    changed = remove_isolated_surface_pixels(arr, max_island=3)
    assert changed == 0
    assert np.array_equal(arr, before)


def test_coherent_region_untouched():
    arr = np.full((20, 20), 4, dtype=np.uint8)
    arr[5:15, 5:15] = 9
    before = arr.copy()
    assert remove_isolated_surface_pixels(arr, max_island=3) == 0
    assert np.array_equal(arr, before)


def _rules():
    from pathlib import Path

    import yaml

    config = yaml.safe_load((Path(__file__).resolve().parents[1] / "examples" / "surface_geology_625k.yml").read_text())
    ids = {name: int(cfg["id"]) for name, cfg in config["classes"].items()}
    return config["classifier"], ids


def _classify(rcs, period="JURASSIC", lex="", group="", supergroup=""):
    from ukgeo.surface import classify_bgs_record

    classifier, ids = _rules()
    names = {v: k for k, v in ids.items()}
    record = {"RCS_D": rcs, "MAX_PERIOD": period, "LEX_D": lex, "GP_EQ_D": group, "SUPGP_EQ_D": supergroup}
    return names[classify_bgs_record(record, classifier, ids)]


def test_dominant_lithology_decides_mixed_units():
    # The first-listed rock wins: a mudstone-led unit is mudstone even though it also lists limestone.
    assert _classify("MUDSTONE, SILTSTONE, LIMESTONE AND SANDSTONE", lex="LIAS GROUP", group="LIAS GROUP", period="TRIASSIC") == "grey_mudstone"
    assert _classify("LIMESTONE, SANDSTONE, SILTSTONE AND MUDSTONE", period="CARBONIFEROUS") == "limestone"
    assert _classify("CHALK", period="CRETACEOUS") == "chalk"


def test_soft_lowland_mudstone_is_not_deepslate():
    # Gault Clay at Folkestone, Wealden mudstone on the Isle of Wight, Coal Measures.
    assert _classify("MUDSTONE, SILTSTONE AND SANDSTONE", period="CRETACEOUS") == "grey_mudstone"
    assert _classify("MUDSTONE, SILTSTONE, SANDSTONE, COAL, IRONSTONE AND FERRICRETE", period="CARBONIFEROUS") == "grey_mudstone"


def test_old_mudstone_and_slate_stay_deepslate():
    assert _classify("MUDSTONE, SILTSTONE AND SANDSTONE", period="SILURIAN") == "slate"
    assert _classify("SEMIPELITE AND PELITE", period="NEOPROTEROZOIC") == "slate"


def test_red_beds_are_red():
    assert _classify("MUDSTONE, SILTSTONE AND SANDSTONE", period="TRIASSIC", group="MERCIA MUDSTONE GROUP", supergroup="NEW RED SANDSTONE SUPERGROUP") == "red_mudstone"
    assert _classify("SANDSTONE AND CONGLOMERATE, INTERBEDDED", period="DEVONIAN", lex="MIDDLE OLD RED SANDSTONE (UNDIFFERENTIATED)") == "red_sandstone"
    assert _classify("SANDSTONE, SILTSTONE AND MUDSTONE", period="CARBONIFEROUS", group="MILLSTONE GRIT GROUP") == "sandstone"


def test_igneous_and_unmatched_rock():
    assert _classify("MAFIC LAVA AND MAFIC TUFF", period="CARBONIFEROUS") == "basalt"
    assert _classify("FELSIC TUFF", period="ORDOVICIAN") == "tuff"
    assert _classify("FELSIC-ROCK", period="DEVONIAN") == "granite"
    assert _classify("PSAMMITE", period="NEOPROTEROZOIC") == "bedrock_stone"


def test_gap_fill_takes_nearest_class_within_distance():
    from ukgeo.surface import fill_gaps_from_nearest

    arr = np.zeros((10, 30), dtype=np.uint8)
    arr[:, :10] = 1  # chalk inland, uncovered strip, then far sea
    changed = fill_gaps_from_nearest(arr, max_distance=4, tile_size=8)
    assert changed == 40
    assert (arr[:, 10:14] == 1).all()
    assert (arr[:, 14:] == 0).all()
