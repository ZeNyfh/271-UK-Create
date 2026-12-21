"""Tree layer: per vegetation cell, a tree density and tree type built from real woodland data.

Sources (combined by taking the strongest signal per cell):
- National Forest Inventory GB woodland polygons (Forestry Commission, OGL v3), typed broadleaf/conifer/mixed.
- OpenStreetMap (ODbL): woods/forests, scrub, parks/cemeteries/recreation grounds/golf, residential,
  tree rows, hedges and single trees.
- The existing CORINE vegetation layer's woodland classes, as a fallback where neither of the above has
  woods (mainly Ireland, which NFI does not cover).

Encoding of each uint8 cell: ``type << 6 | density`` where density is 0..63 (63 = full canopy) and type is
0 broadleaf, 1 conifer, 2 mixed, 3 parkland/hedgerow. 0 means no trees. The mod turns density into a
per-cell tree chance.
"""
from __future__ import annotations

import math
import multiprocessing as mp
import os
import re
import tempfile
from pathlib import Path
from typing import Any

import numpy as np
import pyogrio
import shapely
from rasterio.features import rasterize
from rasterio.transform import from_bounds
from tqdm import tqdm

from .manifest import read_manifest, write_manifest
from .tiles import read_layer_tile, u8_extension, write_u8_tile
from .vegetation import _window_transform

BROADLEAF, CONIFER, MIXED, PARKLAND = 0, 1, 2, 3
TYPE_NAMES = {BROADLEAF: "broadleaf", CONIFER: "conifer", MIXED: "mixed", PARKLAND: "parkland"}

# NFI interpreted forest type -> (canopy density 0..1, tree type). Missing = not woodland.
NFI_CLASSES: dict[str, tuple[float, int]] = {
    "Broadleaved": (0.95, BROADLEAF),
    "Coppice": (0.85, BROADLEAF),
    "Coppice with standards": (0.9, BROADLEAF),
    "Conifer": (0.95, CONIFER),
    "Mixed mainly broadleaved": (0.95, MIXED),
    "Mixed mainly conifer": (0.95, MIXED),
    "Assumed woodland": (0.8, BROADLEAF),
    "Young trees": (0.55, MIXED),
    "Low density": (0.4, BROADLEAF),
    "Shrub": (0.3, BROADLEAF),
    "Felled": (0.06, CONIFER),
    "Ground prep": (0.04, CONIFER),
    "Failed": (0.06, CONIFER),
    "Windblow": (0.08, CONIFER),
}

# OSM polygons: (density, type). Woods default to broadleaf unless leaf_type says otherwise.
OSM_WOOD = 0.85
OSM_POLYGONS: dict[tuple[str, str], tuple[float, int]] = {
    ("natural", "scrub"): (0.3, BROADLEAF),
    ("leisure", "park"): (0.2, PARKLAND),
    ("leisure", "garden"): (0.15, PARKLAND),
    ("leisure", "golf_course"): (0.15, PARKLAND),
    ("landuse", "cemetery"): (0.2, PARKLAND),
    ("amenity", "grave_yard"): (0.2, PARKLAND),
    ("landuse", "recreation_ground"): (0.1, PARKLAND),
    ("landuse", "village_green"): (0.1, PARKLAND),
    ("landuse", "orchard"): (0.5, PARKLAND),
    ("landuse", "residential"): (0.07, PARKLAND),
}
# OSM lines (density on every cell the line touches) and points (added per tree).
OSM_TREE_ROW = 0.5
OSM_HEDGE = 0.22
OSM_TREE_POINT = 0.3
CORINE_WOODLAND = {1: (0.7, BROADLEAF), 2: (0.7, CONIFER)}

OSM_CONF = """\
[general]
closed_ways_are_polygons=aeroway,amenity,boundary,building,craft,geological,historic,landuse,leisure,military,natural,office,place,shop,sport,tourism
attribute_name_laundering=yes
report_all_nodes=no
report_all_ways=no
[points]
osm_id=yes
attributes=natural
[lines]
osm_id=yes
attributes=natural,barrier
[multipolygons]
osm_id=yes
attributes=natural,landuse,leisure,amenity,leaf_type
[multilinestrings]
attributes=
[other_relations]
attributes=
"""

_WORK: dict[str, Any] = {}


def encode(density: np.ndarray, kind: np.ndarray) -> np.ndarray:
    d = np.clip(np.rint(density * 63.0), 0, 63).astype(np.uint8)
    return np.where(d > 0, (kind.astype(np.uint8) << 6) | d, 0).astype(np.uint8)


def decode(value: int) -> tuple[float, int]:
    return (value & 63) / 63.0, value >> 6


def load_nfi(path: Path, bbox: tuple[float, float, float, float] | None = None):
    src = f"/vsizip/{path.resolve()}" if path.suffix.lower() == ".zip" else str(path)
    gdf = pyogrio.read_dataframe(src, columns=["IFT_IOA"], bbox=bbox)
    gdf = gdf[gdf["IFT_IOA"].isin(NFI_CLASSES)]
    dens = gdf["IFT_IOA"].map(lambda c: NFI_CLASSES[c][0]).to_numpy(float)
    kind = gdf["IFT_IOA"].map(lambda c: NFI_CLASSES[c][1]).to_numpy(np.uint8)
    return gdf.geometry.to_numpy(), dens, kind


def load_osm(pbf: Path, bbox: tuple[float, float, float, float] | None = None):
    """Returns (polygons, dens, kind), (lines, dens, kind), (points) in EPSG:27700."""
    with tempfile.NamedTemporaryFile("w", suffix=".ini", delete=False) as fh:
        fh.write(OSM_CONF)
        conf = fh.name
    os.environ["OSM_CONFIG_FILE"] = conf
    os.environ.setdefault("OSM_MAX_TMPFILE_SIZE", "4096")
    wbox = None
    if bbox is not None:
        import pyproj
        t = pyproj.Transformer.from_crs(27700, 4326, always_xy=True)
        xs, ys = t.transform([bbox[0], bbox[2], bbox[0], bbox[2]], [bbox[1], bbox[1], bbox[3], bbox[3]])
        wbox = (min(xs), min(ys), max(xs), max(ys))
    polys = pyogrio.read_dataframe(
        pbf, layer="multipolygons", columns=["natural", "landuse", "leisure", "amenity", "leaf_type"], bbox=wbox,
        where="natural IN ('wood','scrub') OR landuse IN ('forest','cemetery','recreation_ground','village_green','orchard','residential') "
              "OR leisure IN ('park','garden','golf_course') OR amenity = 'grave_yard'",
    ).to_crs(27700)
    def tag(v):
        return v if isinstance(v, str) else ""

    pd_, pk = [], []
    for row in polys.itertuples(index=False):
        if tag(row.natural) == "wood" or tag(row.landuse) == "forest":
            lt = tag(row.leaf_type).lower()
            pd_.append(OSM_WOOD); pk.append(CONIFER if lt == "needleleaved" else MIXED if lt == "mixed" else BROADLEAF)
            continue
        hit = None
        for key in ("natural", "leisure", "landuse", "amenity"):
            hit = OSM_POLYGONS.get((key, tag(getattr(row, key))))
            if hit:
                break
        pd_.append(hit[0] if hit else 0.0); pk.append(hit[1] if hit else PARKLAND)
    lines = pyogrio.read_dataframe(pbf, layer="lines", columns=["natural", "barrier"], bbox=wbox,
                                   where="natural = 'tree_row' OR barrier = 'hedge'").to_crs(27700)
    ld = np.where(lines["natural"].to_numpy() == "tree_row", OSM_TREE_ROW, OSM_HEDGE)
    lk = np.where(lines["natural"].to_numpy() == "tree_row", PARKLAND, BROADLEAF).astype(np.uint8)
    pts = pyogrio.read_dataframe(pbf, layer="points", columns=["natural"], bbox=wbox, where="natural = 'tree'").to_crs(27700)
    os.unlink(conf)
    return ((polys.geometry.to_numpy(), np.asarray(pd_, float), np.asarray(pk, np.uint8)),
            (lines.geometry.to_numpy(), ld, lk), pts.geometry.to_numpy())


def _concat(parts):
    geoms = np.concatenate([p[0] for p in parts]) if parts else np.empty(0, object)
    dens = np.concatenate([p[1] for p in parts]) if parts else np.empty(0)
    kind = np.concatenate([p[2] for p in parts]) if parts else np.empty(0, np.uint8)
    return geoms, dens, kind


def _burn_max(shape, transform, geoms, dens, kind, idx, *, all_touched: bool):
    """Strongest density per pixel and its type. Densities are burned as ranked ints so max wins."""
    out_d = np.zeros(shape, np.float32)
    out_k = np.zeros(shape, np.uint8)
    if len(idx) == 0:
        return out_d, out_k
    order = idx[np.argsort(dens[idx], kind="stable")]  # weakest first, strongest painted last
    code = rasterize(((geoms[i], int(n) + 1) for n, i in enumerate(order)), out_shape=shape, transform=transform,
                     fill=0, all_touched=all_touched, dtype=np.int32)
    hit = code > 0
    sel = order[code[hit] - 1]
    out_d[hit] = dens[sel]
    out_k[hit] = kind[sel]
    return out_d, out_k


def _tile_task(args):
    tile_x, tile_z = args
    w = _WORK
    ts, cb = w["tile_size"], w["cell_blocks"]
    cell_x0, cell_z0 = tile_x * ts, tile_z * ts
    valid_w = max(0, min(ts, w["width_cells"] - cell_x0))
    valid_h = max(0, min(ts, w["depth_cells"] - cell_z0))
    if valid_w == 0 or valid_h == 0:
        return tile_x, tile_z, 0
    bx0, bz0 = cell_x0 * cb, cell_z0 * cb
    bw, bh = valid_w * cb, valid_h * cb
    fine_t = _window_transform(w["geo"], w["width"], w["depth"], bx0, bz0, bw, bh)
    west, north = fine_t * (0, 0)
    east, south = fine_t * (bw, bh)
    cell_t = from_bounds(west, south, east, north, valid_w, valid_h)
    box = shapely.box(west, south, east, north)

    dens = np.zeros((valid_h, valid_w), np.float32)
    kind = np.zeros((valid_h, valid_w), np.uint8)

    def take(d, k):
        better = d > dens
        dens[better] = d[better]
        kind[better] = k[better]

    # Polygons: burn at block resolution, then canopy fraction per cell.
    pg, pdn, pk = w["polys"]
    idx = w["poly_tree"].query(box) if len(pg) else np.empty(0, int)
    if len(idx):
        fd, fk = _burn_max((bh, bw), fine_t, pg, pdn, pk, idx, all_touched=False)
        frac = fd.reshape(valid_h, cb, valid_w, cb).mean(axis=(1, 3))
        # type of a cell = type of its strongest pixel
        fk4 = fk.reshape(valid_h, cb, valid_w, cb).transpose(0, 2, 1, 3).reshape(valid_h, valid_w, cb * cb)
        fd4 = fd.reshape(valid_h, cb, valid_w, cb).transpose(0, 2, 1, 3).reshape(valid_h, valid_w, cb * cb)
        ck = np.take_along_axis(fk4, fd4.argmax(axis=2)[..., None], axis=2)[..., 0]
        take(frac.astype(np.float32), ck)
    # Lines: full line density on every touched cell.
    lg, ldn, lk = w["lines"]
    idx = w["line_tree"].query(box) if len(lg) else np.empty(0, int)
    if len(idx):
        ld, lkk = _burn_max((valid_h, valid_w), cell_t, lg, ldn, lk, idx, all_touched=True)
        take(ld, lkk)
    # Single trees: add per tree.
    pts = w["points"]
    idx = w["point_tree"].query(box) if len(pts) else np.empty(0, int)
    if len(idx):
        xy = shapely.get_coordinates(pts[idx])
        inv = ~cell_t
        cx, cz = inv * (xy[:, 0], xy[:, 1])
        cx, cz = np.floor(cx).astype(int), np.floor(cz).astype(int)
        ok = (cx >= 0) & (cx < valid_w) & (cz >= 0) & (cz < valid_h)
        counts = np.zeros((valid_h, valid_w), np.float32)
        np.add.at(counts, (cz[ok], cx[ok]), 1.0)
        add = np.minimum(1.0, dens + counts * OSM_TREE_POINT)
        k = np.where((counts > 0) & (dens == 0), PARKLAND, kind).astype(np.uint8)
        take(add.astype(np.float32), k)
    # CORINE woodland fallback.
    if w["veg_layer"] is not None:
        veg = read_layer_tile(w["root"], w["veg_layer"], tile_x, tile_z, ts)[:valid_h, :valid_w]
        for cls, (d, k) in CORINE_WOODLAND.items():
            m = (veg == cls) & (dens < d * 0.5)  # only where real data has little
            dens[m] = d
            kind[m] = k
        dens[veg == 0] = 0  # never on ocean
        dens[veg == 10] = 0  # nor in lakes/rivers

    tile = np.zeros((ts, ts), np.uint8)
    tile[:valid_h, :valid_w] = encode(dens, kind)
    write_u8_tile(w["out"] / f"{tile_x:03d}_{tile_z:03d}{u8_extension()}", tile, ts)
    return tile_x, tile_z, int(np.count_nonzero(tile))


def make_tree_tiles(root: Path, nfi: Path | None, osm: list[Path], *, jobs: int = 8, bbox: tuple[float, float, float, float] | None = None,
                    only_tiles: list[tuple[int, int]] | None = None) -> dict[str, Any]:
    manifest = read_manifest(root / "manifest.json")
    veg = manifest["vegetation"]
    world, geo, ts = manifest["world"], manifest["georeferencing"], int(manifest["tile_size"])
    cb = int(veg.get("cell_blocks", 4))
    width_cells, depth_cells = int(veg["width_cells"]), int(veg["depth_cells"])

    parts_p, parts_l, parts_pt = [], [], []
    if nfi:
        print("reading NFI", nfi)
        parts_p.append(load_nfi(nfi, bbox))
        print("  NFI woodland polygons:", len(parts_p[-1][0]))
    for pbf in osm:
        print("reading OSM", pbf)
        p, l, pt = load_osm(pbf, bbox)
        parts_p.append(p); parts_l.append(l); parts_pt.append(pt)
        print(f"  OSM polygons {len(p[0])}, lines {len(l[0])}, trees {len(pt)}")
    polys, lines = _concat(parts_p), _concat(parts_l)
    pts = np.concatenate(parts_pt) if parts_pt else np.empty(0, object)

    out = root / "trees"
    out.mkdir(parents=True, exist_ok=True)
    _WORK.update(tile_size=ts, cell_blocks=cb, width_cells=width_cells, depth_cells=depth_cells, geo=geo,
                 width=int(world["width"]), depth=int(world["depth"]), polys=polys, lines=lines, points=pts,
                 poly_tree=shapely.STRtree(polys[0]), line_tree=shapely.STRtree(lines[0]),
                 point_tree=shapely.STRtree(pts), veg_layer=veg, root=root, out=out)
    tiles_x, tiles_z = math.ceil(width_cells / ts), math.ceil(depth_cells / ts)
    tasks = only_tiles or [(x, z) for z in range(tiles_z) for x in range(tiles_x)]
    written = 0
    ctx = mp.get_context("fork")
    with ctx.Pool(jobs) as pool:
        for _, _, n in tqdm(pool.imap_unordered(_tile_task, tasks), total=len(tasks), desc="tree tiles"):
            written += n > 0
    manifest["trees"] = {
        "path": "trees", "extension": u8_extension(), "dtype": "uint8", "cell_blocks": cb,
        "width_cells": width_cells, "depth_cells": depth_cells, "storage": "tiles", "missing_tile": 0,
        "encoding": "type<<6 | density(0..63); 0 = no trees",
        "types": {str(k): v for k, v in TYPE_NAMES.items()},
        "sources": ["Forestry Commission National Forest Inventory GB 2024 (OGL v3)",
                    "OpenStreetMap contributors (ODbL)", "CORINE Land Cover 2018 woodland (fallback)"],
    }
    write_manifest(root / "manifest.json", manifest)
    return {"tiles": len(tasks), "tiles_with_trees": written}


# Old yews from the Woodland Trust Ancient Tree Inventory. The ATI licence is non-commercial only and bars
# public internet mapping without permission, so the input and the yews.json written from it stay out of git
# (data/trees/ and uk_world_data_gb/ are both ignored) and the file carries the required acknowledgement.
ATI_ATTRIBUTION = "Data reproduced with the permission of The Woodland Trust."
ATI_GONE = {"Dead", "Felled", "Collapsed"}


def bng_to_block(geo: dict, world: dict, easting: np.ndarray, northing: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """Minecraft block x/z of BNG points, the inverse of the map transform in vegetation._window_transform."""
    min_e, max_e = float(geo["bng_min_easting"]), float(geo["bng_max_easting"])
    min_n, max_n = float(geo["bng_min_northing"]), float(geo["bng_max_northing"])
    dx = (easting - min_e) / (max_e - min_e) * int(world["width"])
    dz = (max_n - northing) / (max_n - min_n) * int(world["depth"])
    return (np.floor(dx).astype(int) + int(world["minecraft_min_x"]), np.floor(dz).astype(int) + int(world["minecraft_min_z"]))


def make_yew_points(root: Path, ati: Path) -> dict[str, Any]:
    """Write trees/yews.json: living ancient and veteran yews as [x, z, ancient] Minecraft block points."""
    import json
    import pyproj

    manifest = read_manifest(root / "manifest.json")
    data = json.loads(Path(ati).read_text())
    lon, lat, ancient = [], [], []
    for f in data["features"]:
        p = f["properties"]
        status = p.get("VeteranStatus") or ""
        if status.startswith("Lost") or p.get("LivingStatus") in ATI_GONE or not f.get("geometry"):
            continue
        x, y = f["geometry"]["coordinates"][:2]
        lon.append(x); lat.append(y); ancient.append(1 if status == "Ancient tree" else 0)
    e, n = pyproj.Transformer.from_crs(4326, 27700, always_xy=True).transform(np.asarray(lon), np.asarray(lat))
    bx, bz = bng_to_block(manifest["georeferencing"], manifest["world"], np.asarray(e), np.asarray(n))
    w = manifest["world"]
    inside = (bx >= w["minecraft_min_x"]) & (bx <= w["minecraft_max_x"]) & (bz >= w["minecraft_min_z"]) & (bz <= w["minecraft_max_z"])
    points = [[int(x), int(z), a] for x, z, a, ok in zip(bx, bz, ancient, inside) if ok]
    out = root / "trees" / "yews.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps({"attribution": ATI_ATTRIBUTION, "citation": data.get("citation", "Ancient Tree Inventory, Woodland Trust"),
                               "format": "[x, z, ancient(1) or veteran(0)] in Minecraft blocks", "points": points}))
    return {"yews": len(points), "ancient": sum(p[2] for p in points), "skipped": len(data["features"]) - len(points)}


# --- Cherry blossom spots -------------------------------------------------------------------------------------
# Pink (and white) Japanese flowering cherries grow only where they grow for real: Sakura Cherry Tree Project
# plantings, OpenStreetMap trees tagged as ornamental cherries, and a few well-known blossom gardens.

#: Well-known UK cherry blossom places: (name, lat, lon, real cherry trees, roughly).
CHERRY_LANDMARKS: list[tuple[str, float, float, int]] = [
    ("Keele University (National Collection of Flowering Cherries)", 53.0030, -2.2720, 300),
    ("Alnwick Garden cherry orchard", 55.4143, -1.7008, 330),
    ("Batsford Arboretum (Japanese village cherries)", 52.0005, -1.7275, 100),
    ("Kew Gardens Cherry Walk", 51.4787, -0.2956, 150),
    ("Greenwich Park cherry orchard", 51.4769, -0.0015, 80),
    ("Regent's Park", 51.5313, -0.1570, 60),
    ("Battersea Park", 51.4791, -0.1569, 50),
    ("The Meadows, Edinburgh", 55.9412, -3.1915, 150),
    ("Royal Botanic Garden Edinburgh", 55.9653, -3.2090, 60),
    ("Bute Park, Cardiff", 51.4874, -3.1873, 50),
    ("Alexandra Gardens, Cathays Park, Cardiff", 51.4865, -3.1802, 30),
    ("Wakehurst", 51.0687, -0.0886, 60),
    ("Westonbirt Arboretum", 51.6050, -2.2200, 60),
    ("RHS Garden Wisley", 51.3150, -0.4740, 60),
    ("Sizergh Castle", 54.2837, -2.7690, 30),
    ("Kelvingrove Park, Glasgow", 55.8687, -4.2850, 40),
    ("Birmingham Botanical Gardens", 52.4660, -1.9290, 30),
    ("Tatton Park Japanese Garden", 53.3290, -2.3830, 20),
]
#: Real trees a Sakura Cherry Tree Project site stands for, by its map category.
SAKURA_SITE_TREES = {"schools": 3, "parks": 12, "pay-to-enter": 15, "no-entry": 6}
SAKURA_SITE_TREES_DEFAULT = 6
#: Ornamental (blossom) cherries in OSM species/taxon tags; wild cherry, bird cherry, plums and laurels are left out.
ORNAMENTAL_CHERRY = re.compile(
    r"serrulat|yedoensis|sargentii|subhirtella|pseudocerasus|incisa|sakura|kanzan|kwanzan|tai ?-?haku|amanogawa|accolade"
    r"|shirotae|okame|umineko|shimidsu|ukon|pink perfection|flowering cherry|japanese cherry|cherry blossom|avium.?plena",
    re.I)
CHERRY_CLUSTER_BLOCKS = 12   # sites closer than this merge into one spot
CHERRY_REAL_TREES_PER_TREE = 20  # 1 block is 13 m, so one Minecraft cherry stands for a small group of real ones
CHERRY_MAX_TREES = 20
CHERRY_BLOCKS_PER_TREE = 36  # canopy room per Minecraft cherry, so the spot radius grows with its tree count


def osm_ornamental_cherries(sources: list[Path]) -> list[tuple[float, float, int]]:
    """(easting, northing, 1) for OSM trees tagged as ornamental cherries, from .osm.pbf files or a cached JSON."""
    import json
    import pyogrio

    out: list[tuple[float, float, int]] = []
    for src in sources:
        if src.suffix == ".json":  # [{"e", "n", "tags", "layer"}], as written by an earlier run
            rows = [(r["e"], r["n"], r.get("tags") or "") for r in json.loads(src.read_text()) if r.get("layer") == "points"]
        else:
            df = pyogrio.read_dataframe(src, layer="points", columns=["other_tags"],
                                        where="other_tags LIKE '%prunus%' OR other_tags LIKE '%cherry%' OR other_tags LIKE '%sakura%'").to_crs(27700)
            rows = [(g.x, g.y, t or "") for g, t in zip(df.geometry, df["other_tags"])]
        for e, n, t in rows:
            tags = dict(re.findall(r'"([^"]+)"=>"([^"]*)"', t))
            if tags.get("natural") != "tree" and "natural" in tags:
                continue
            what = " ".join(tags.get(k, "") for k in ("species", "taxon", "taxon:cultivar", "species:en", "genus:en", "name", "description"))
            if ORNAMENTAL_CHERRY.search(what):
                out.append((float(e), float(n), 1))
    return out


def make_cherry_spots(root: Path, sakura: Path | None, osm: list[Path]) -> dict[str, Any]:
    """Write trees/cherries.json: cherry blossom spots as [x, z, radius, trees] Minecraft block points."""
    import json
    import pyproj

    manifest = read_manifest(root / "manifest.json")
    to_bng = pyproj.Transformer.from_crs(4326, 27700, always_xy=True)
    pts: list[tuple[float, float, int]] = []
    counts = {"landmarks": 0, "sakura_sites": 0, "osm_trees": 0}
    for _, lat, lon, n in CHERRY_LANDMARKS:
        e, nn = to_bng.transform(lon, lat); pts.append((e, nn, n)); counts["landmarks"] += 1
    if sakura is not None:
        for s in json.loads(Path(sakura).read_text()):
            try:
                lat, lon = float(s["lat"]), float(s["lng"])
            except (KeyError, ValueError):
                continue
            if (lat, lon) == (55.378051, -3.435973):  # the map's default centre: a site with no real location
                continue
            cat = (s.get("categoryMarkerUrl") or "").rsplit("/", 1)[-1].removesuffix(".png")
            e, nn = to_bng.transform(lon, lat)
            pts.append((e, nn, SAKURA_SITE_TREES.get(cat, SAKURA_SITE_TREES_DEFAULT))); counts["sakura_sites"] += 1
    osm_pts = osm_ornamental_cherries(osm)
    pts += osm_pts; counts["osm_trees"] = len(osm_pts)

    e = np.array([p[0] for p in pts]); nn = np.array([p[1] for p in pts]); real = np.array([p[2] for p in pts])
    bx, bz = bng_to_block(manifest["georeferencing"], manifest["world"], e, nn)
    w = manifest["world"]
    inside = (bx >= w["minecraft_min_x"]) & (bx <= w["minecraft_max_x"]) & (bz >= w["minecraft_min_z"]) & (bz <= w["minecraft_max_z"])
    # Merge sites that fall within a few blocks of each other (a park's OSM trees and its Sakura site, say).
    spots: list[list[float]] = []  # [x*n, z*n, n]
    grid: dict[tuple[int, int], list[int]] = {}
    c = CHERRY_CLUSTER_BLOCKS
    for x, z, n in sorted(zip(bx[inside], bz[inside], real[inside]), key=lambda t: -t[2]):
        best = None
        for gx in range(x // c - 1, x // c + 2):
            for gz in range(z // c - 1, z // c + 2):
                for i in grid.get((gx, gz), ()):
                    sx, sz = spots[i][0] / spots[i][2], spots[i][1] / spots[i][2]
                    if (sx - x) ** 2 + (sz - z) ** 2 <= c * c:
                        best = i
        if best is None:
            spots.append([float(x * n), float(z * n), float(n)])
            grid.setdefault((x // c, z // c), []).append(len(spots) - 1)
        else:
            spots[best][0] += x * n; spots[best][1] += z * n; spots[best][2] += n
    points = []
    for sx, sz, n in spots:
        trees = int(min(CHERRY_MAX_TREES, max(1, round(n / CHERRY_REAL_TREES_PER_TREE))))
        radius = int(max(4, math.ceil(math.sqrt(trees * CHERRY_BLOCKS_PER_TREE / math.pi))))
        points.append([int(round(sx / n)), int(round(sz / n)), radius, trees])
    out = root / "trees" / "cherries.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps({
        "attribution": "Sakura Cherry Tree Project (japanuksakura.org); © OpenStreetMap contributors (ODbL)",
        "format": "[x, z, radius, trees] in Minecraft blocks: a cherry blossom spot and about how many cherries it holds",
        "points": points}))
    return {**counts, "outside_map": int((~inside).sum()), "spots": len(points), "trees": sum(p[3] for p in points),
            "max_radius": max(p[2] for p in points)}
