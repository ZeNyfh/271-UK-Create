from __future__ import annotations

from pathlib import Path
import gzip
import math
import struct
import zlib
from typing import Any, Iterable
import numpy as np

from .config import get_config_value
from .coords import tile_filename


HEIGHT_NODATA = -32768
REGION_MAGIC = b"UKRG"
REGION_VERSION = 1
DEFAULT_REGION_TILES = 8
REGION_HEADER = struct.Struct("<4sIIIIiI")
REGION_ENTRY = struct.Struct("<QI")


def tile_compression() -> str:
    """Return the output tile compression mode for newly generated tiles.

    The runtime mod reads both compressed and uncompressed tiles.  New datasets
    default to uncompressed files because Minecraft performs many small random
    tile reads during chunk generation, where gzip decompression CPU cost tends
    to be more expensive than the extra disk space.
    """
    config_path = Path(__file__).resolve().parents[2] / "config.yml"
    value = str(get_config_value(config_path, "runtime.UKGEO_TILE_COMPRESSION", "none")).strip().lower()
    if value in {"", "none", "raw", "uncompressed", "off", "0", "false"}:
        return "none"
    if value in {"gzip", "gz", "compressed", "on", "1", "true"}:
        return "gzip"
    raise ValueError("runtime.UKGEO_TILE_COMPRESSION in config.yml must be 'none' or 'gzip'")


def r16_extension(compression: str | None = None) -> str:
    mode = tile_compression() if compression is None else compression
    return ".r16.gz" if mode == "gzip" else ".r16"


def u8_extension(compression: str | None = None) -> str:
    mode = tile_compression() if compression is None else compression
    return ".u8.gz" if mode == "gzip" else ".u8"


def u16_extension(compression: str | None = None) -> str:
    mode = tile_compression() if compression is None else compression
    return ".u16.gz" if mode == "gzip" else ".u16"


def u32_extension(compression: str | None = None) -> str:
    mode = tile_compression() if compression is None else compression
    return ".u32.gz" if mode == "gzip" else ".u32"


def is_gzip_path(path: Path) -> bool:
    return path.name.lower().endswith(".gz")


def gzip_alternate(path: Path) -> Path:
    name = path.name
    if name.lower().endswith(".gz"):
        return path.with_name(name[:-3])
    return path.with_name(name + ".gz")


def resolve_existing_tile(path: Path) -> Path:
    if path.exists():
        return path
    alt = gzip_alternate(path)
    if alt.exists():
        return alt
    return path


def _read_tile_bytes(path: Path, expected: int) -> bytes:
    resolved = resolve_existing_tile(path)
    if is_gzip_path(resolved):
        with gzip.open(resolved, "rb") as fh:
            data = fh.read()
        size_label = "decompressed"
    else:
        data = resolved.read_bytes()
        size_label = "raw"
    if len(data) != expected:
        raise ValueError(f"{resolved} {size_label} size is {len(data)} bytes, expected {expected}")
    return data


def write_r16_tile(path: Path, array: np.ndarray, tile_size: int = 512) -> None:
    arr = np.asarray(array, dtype="<i2")
    if arr.shape != (tile_size, tile_size):
        raise ValueError(f"height tile must be {tile_size}x{tile_size}, got {arr.shape}")
    if np.all(arr == HEIGHT_NODATA):
        path.unlink(missing_ok=True)
        gzip_alternate(path).unlink(missing_ok=True)
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    data = arr.tobytes(order="C")
    if is_gzip_path(path):
        with gzip.open(path, "wb", compresslevel=1) as fh:
            fh.write(data)
    else:
        path.write_bytes(data)


def read_r16_tile(path: Path, tile_size: int = 512) -> np.ndarray:
    if not resolve_existing_tile(path).exists():
        return np.full((tile_size, tile_size), HEIGHT_NODATA, dtype="<i2")
    data = _read_tile_bytes(path, tile_size * tile_size * 2)
    return np.frombuffer(data, dtype="<i2").reshape((tile_size, tile_size))


def write_u8_tile(path: Path, array: np.ndarray, tile_size: int = 512, *, sparse_fill: int = 0) -> None:
    arr = np.asarray(array, dtype=np.uint8)
    if arr.shape != (tile_size, tile_size):
        raise ValueError(f"uint8 tile must be {tile_size}x{tile_size}, got {arr.shape}")
    if np.all(arr == sparse_fill):
        path.unlink(missing_ok=True)
        gzip_alternate(path).unlink(missing_ok=True)
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    data = arr.tobytes(order="C")
    if is_gzip_path(path):
        with gzip.open(path, "wb", compresslevel=1) as fh:
            fh.write(data)
    else:
        path.write_bytes(data)


def read_u8_tile(path: Path, tile_size: int = 512) -> np.ndarray:
    if not resolve_existing_tile(path).exists():
        return np.zeros((tile_size, tile_size), dtype=np.uint8)
    data = _read_tile_bytes(path, tile_size * tile_size)
    return np.frombuffer(data, dtype=np.uint8).reshape((tile_size, tile_size))


def write_u16_tile(path: Path, array: np.ndarray, tile_size: int = 512, *, sparse_fill: int = 0) -> None:
    arr = np.asarray(array, dtype="<u2")
    if arr.shape != (tile_size, tile_size):
        raise ValueError(f"uint16 tile must be {tile_size}x{tile_size}, got {arr.shape}")
    if np.all(arr == sparse_fill):
        path.unlink(missing_ok=True)
        gzip_alternate(path).unlink(missing_ok=True)
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    data = arr.tobytes(order="C")
    if is_gzip_path(path):
        with gzip.open(path, "wb", compresslevel=1) as fh:
            fh.write(data)
    else:
        path.write_bytes(data)


def read_u16_tile(path: Path, tile_size: int = 512) -> np.ndarray:
    if not resolve_existing_tile(path).exists():
        return np.zeros((tile_size, tile_size), dtype="<u2")
    data = _read_tile_bytes(path, tile_size * tile_size * 2)
    return np.frombuffer(data, dtype="<u2").reshape((tile_size, tile_size))


def write_u32_tile(path: Path, array: np.ndarray, tile_size: int = 512, *, sparse_fill: int = 0) -> None:
    arr = np.asarray(array, dtype="<u4")
    if arr.shape != (tile_size, tile_size):
        raise ValueError(f"uint32 tile must be {tile_size}x{tile_size}, got {arr.shape}")
    if np.all(arr == sparse_fill):
        path.unlink(missing_ok=True)
        gzip_alternate(path).unlink(missing_ok=True)
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    data = arr.tobytes(order="C")
    if is_gzip_path(path):
        with gzip.open(path, "wb", compresslevel=1) as fh:
            fh.write(data)
    else:
        path.write_bytes(data)


def read_u32_tile(path: Path, tile_size: int = 512) -> np.ndarray:
    if not resolve_existing_tile(path).exists():
        return np.zeros((tile_size, tile_size), dtype="<u4")
    data = _read_tile_bytes(path, tile_size * tile_size * 4)
    return np.frombuffer(data, dtype="<u4").reshape((tile_size, tile_size))


def read_r16_tile_or_nodata(path: Path, tile_size: int = 512) -> np.ndarray:
    return read_r16_tile(path, tile_size)


def tile_path(root: Path, tile_x: int, tile_z: int, extension: str) -> Path:
    return root / tile_filename(tile_x, tile_z, extension)


def region_extension(dtype: str) -> str:
    if dtype == "uint8":
        return ".u8rg"
    if dtype == "uint16_le":
        return ".u16rg"
    if dtype == "uint32_le":
        return ".u32rg"
    if dtype == "int16_le":
        return ".r16rg"
    raise ValueError(f"Unsupported packed region dtype: {dtype}")


def default_tile_extension(dtype: str) -> str:
    if dtype == "uint16_le":
        return u16_extension()
    if dtype == "uint32_le":
        return u32_extension()
    if dtype == "int16_le":
        return r16_extension()
    if dtype == "uint8":
        return u8_extension()
    raise ValueError(f"Unsupported tile dtype: {dtype}")


def default_tile_value(dtype: str) -> int:
    if dtype in {"uint8", "uint16_le", "uint32_le"}:
        return 0
    return HEIGHT_NODATA


def raw_tile_bytes(dtype: str, tile_size: int) -> int:
    if dtype in {"int16_le", "uint16_le"}:
        return tile_size * tile_size * 2
    if dtype == "uint32_le":
        return tile_size * tile_size * 4
    if dtype == "uint8":
        return tile_size * tile_size
    raise ValueError(f"Unsupported tile dtype: {dtype}")


def tile_dtype(dtype: str) -> np.dtype:
    if dtype == "int16_le":
        return np.dtype("<i2")
    if dtype == "uint16_le":
        return np.dtype("<u2")
    if dtype == "uint32_le":
        return np.dtype("<u4")
    if dtype == "uint8":
        return np.dtype(np.uint8)
    raise ValueError(f"Unsupported tile dtype: {dtype}")


# River station layers stamped by the canonical station bake.
# Reach ids are uint32 so a UK-wide edge count above 65535 still fits.
RIVER_STATION_LAYERS = (
    ("reach_id_path", "reach_id", "uint32_le"),
    ("station_id_path", "station_id", "uint16_le"),
    ("water_y_path", "water_y", "int16_le"),
    ("flow_azimuth_path", "flow_azimuth", "uint8"),
)


def river_typed_layer(rivers: dict[str, Any], path_key: str, prefix: str, dtype: str) -> dict[str, Any]:
    """Build a pack/read layer dict for one typed river auxiliary."""
    layer: dict[str, Any] = {
        "path": rivers[path_key],
        "extension": rivers.get(f"{prefix}_extension", default_tile_extension(dtype)),
        "dtype": dtype,
        "missing_tile": int(rivers.get(f"{prefix}_missing_tile", default_tile_value(dtype))),
    }
    for key in ("storage", "region_path", "region_extension", "region_tiles", "missing_tile"):
        prefixed = f"{prefix}_{key}"
        if prefixed in rivers:
            layer[key] = rivers[prefixed]
    return layer


def region_metadata(
    layer_path: str,
    dtype: str,
    *,
    region_tiles: int = DEFAULT_REGION_TILES,
    missing_tile: int | None = None,
) -> dict[str, Any]:
    return {
        "storage": "regions",
        "region_path": f"{layer_path}/regions",
        "region_extension": region_extension(dtype),
        "region_tiles": int(region_tiles),
        "missing_tile": int(missing_tile) if missing_tile is not None else default_tile_value(dtype),
    }


def layer_uses_regions(layer: dict[str, Any]) -> bool:
    return str(layer.get("storage", "tiles")).lower() == "regions"


def river_u8_layer(rivers: dict[str, Any], path_key: str = "path", prefix: str | None = None) -> dict[str, Any]:
    layer: dict[str, Any] = {
        "path": rivers[path_key],
        "extension": rivers.get("extension", u8_extension()),
        "dtype": "uint8",
    }
    if prefix is None:
        for key in ("storage", "region_path", "region_extension", "region_tiles", "missing_tile"):
            if key in rivers:
                layer[key] = rivers[key]
    else:
        for key in ("storage", "region_path", "region_extension", "region_tiles", "missing_tile"):
            prefixed = f"{prefix}_{key}"
            if prefixed in rivers:
                layer[key] = rivers[prefixed]
    return layer


def read_layer_tile(root: Path, layer: dict[str, Any], tile_x: int, tile_z: int, tile_size: int) -> np.ndarray:
    dtype = str(layer.get("dtype", "uint8"))
    if layer_uses_regions(layer):
        return read_region_tile(root, layer, tile_x, tile_z, tile_size)
    extension = str(layer.get("extension", default_tile_extension(dtype)))
    path = root / str(layer["path"]) / tile_filename(tile_x, tile_z, extension)
    if dtype == "int16_le":
        return read_r16_tile_or_nodata(path, tile_size)
    if dtype == "uint16_le":
        default = int(layer.get("missing_tile", 0))
        if not resolve_existing_tile(path).exists():
            return np.full((tile_size, tile_size), default, dtype="<u2")
        return read_u16_tile(path, tile_size)
    if dtype == "uint32_le":
        default = int(layer.get("missing_tile", 0))
        if not resolve_existing_tile(path).exists():
            return np.full((tile_size, tile_size), default, dtype="<u4")
        return read_u32_tile(path, tile_size)
    default = int(layer.get("missing_tile", default_tile_value(dtype)))
    if not resolve_existing_tile(path).exists():
        return np.full((tile_size, tile_size), default, dtype=np.uint8)
    return read_u8_tile(path, tile_size)


def read_region_tile(root: Path, layer: dict[str, Any], tile_x: int, tile_z: int, tile_size: int) -> np.ndarray:
    dtype = str(layer.get("dtype", "uint8"))
    np_dtype = tile_dtype(dtype)
    default = int(layer.get("missing_tile", default_tile_value(dtype)))
    region_tiles = int(layer.get("region_tiles", DEFAULT_REGION_TILES))
    region_path = str(layer.get("region_path", f"{layer['path']}/regions"))
    extension = str(layer.get("region_extension", region_extension(dtype)))
    region_x = tile_x // region_tiles
    region_z = tile_z // region_tiles
    index = (tile_z % region_tiles) * region_tiles + (tile_x % region_tiles)
    path = root / region_path / tile_filename(region_x, region_z, extension)
    if not path.exists():
        return np.full((tile_size, tile_size), default, dtype=np_dtype)
    with path.open("rb") as fh:
        header = fh.read(REGION_HEADER.size)
        magic, version, stored_tile_size, stored_region_tiles, tile_bytes, stored_default, entry_count = REGION_HEADER.unpack(header)
        if magic != REGION_MAGIC or version != REGION_VERSION:
            raise ValueError(f"{path} is not a supported UKGeo region file")
        if stored_tile_size != tile_size or stored_region_tiles != region_tiles:
            raise ValueError(f"{path} region geometry does not match manifest")
        if index >= entry_count:
            return np.full((tile_size, tile_size), stored_default, dtype=np_dtype)
        fh.seek(REGION_HEADER.size + index * REGION_ENTRY.size)
        offset, size = REGION_ENTRY.unpack(fh.read(REGION_ENTRY.size))
        if offset == 0 or size == 0:
            return np.full((tile_size, tile_size), stored_default, dtype=np_dtype)
        fh.seek(offset)
        data = fh.read(size)
    if size != tile_bytes:
        data = zlib.decompress(data)
        if len(data) != tile_bytes:
            raise ValueError(f"{path} decompressed tile payload was {len(data)} bytes, expected {tile_bytes}")
    return np.frombuffer(data, dtype=np_dtype).reshape((tile_size, tile_size))


def pack_manifest_regions(root: Path, manifest: dict[str, Any], *, region_tiles: int = DEFAULT_REGION_TILES, delete_raw: bool = True) -> dict[str, Any]:
    pack_layer_regions(root, manifest["height"], manifest, region_tiles=region_tiles, delete_raw=delete_raw)
    for key in ("surface_geology", "vegetation", "biome_regions"):
        if key in manifest:
            pack_layer_regions(root, manifest[key], manifest, region_tiles=region_tiles, delete_raw=delete_raw)
    for layer in bathymetry_layers(manifest):
        pack_layer_regions(root, layer, manifest, region_tiles=region_tiles, delete_raw=delete_raw)
    rivers = manifest.get("rivers")
    if rivers:
        main = river_u8_layer(rivers)
        pack_layer_regions(root, main, manifest, region_tiles=region_tiles, delete_raw=delete_raw)
        _copy_layer_region_metadata(main, rivers)
        for path_key, prefix in (
            ("order_path", "order"),
            ("half_width_path", "half_width"),
            ("preview_radius_path", "preview_radius"),
            ("distance_path", "distance"),
            ("nearest_half_width_path", "nearest_half_width"),
        ):
            if path_key in rivers:
                aux = river_u8_layer(rivers, path_key, prefix)
                if path_key == "distance_path":
                    aux["missing_tile"] = 255
                pack_layer_regions(root, aux, manifest, region_tiles=region_tiles, delete_raw=delete_raw)
                _copy_layer_region_metadata(aux, rivers, prefix=prefix)
        for path_key, prefix, dtype in RIVER_STATION_LAYERS:
            if path_key in rivers:
                station_layer = river_typed_layer(rivers, path_key, prefix, dtype)
                pack_layer_regions(root, station_layer, manifest, region_tiles=region_tiles, delete_raw=delete_raw)
                _copy_layer_region_metadata(station_layer, rivers, prefix=prefix)
    for layer in manifest.get("ore_layers", {}).values():
        pack_layer_regions(root, layer, manifest, region_tiles=region_tiles, delete_raw=delete_raw)
    for layer in manifest.get("animal_habitats", {}).get("entities", {}).values():
        pack_layer_regions(root, layer, manifest, region_tiles=region_tiles, delete_raw=delete_raw)
    manifest["tile_storage"] = {
        "format": "ukgeo-region-tiles-v1",
        "region_tiles": int(region_tiles),
        "sparse_zero_u8": True,
        "missing_height": "nodata",
    }
    return manifest


def _copy_layer_region_metadata(layer: dict[str, Any], target: dict[str, Any], prefix: str | None = None) -> None:
    for key in ("storage", "region_path", "region_extension", "region_tiles", "missing_tile"):
        if key in layer:
            target[f"{prefix}_{key}" if prefix else key] = layer[key]


def bathymetry_layers(manifest: dict[str, Any]) -> list[dict[str, Any]]:
    bathymetry = manifest.get("bathymetry")
    if not bathymetry:
        return []
    layers = [bathymetry]
    if "source_layer" in bathymetry:
        layers.append(bathymetry["source_layer"])
    return layers


def iter_packable_layers(manifest: dict[str, Any]) -> Iterable[dict[str, Any]]:
    yield manifest["height"]
    for key in ("surface_geology", "vegetation", "biome_regions"):
        if key in manifest:
            yield manifest[key]
    yield from bathymetry_layers(manifest)
    rivers = manifest.get("rivers")
    if rivers:
        yield {"path": rivers["path"], "extension": rivers.get("extension", u8_extension()), "dtype": "uint8"}
        for key in ("order_path", "half_width_path", "preview_radius_path", "nearest_half_width_path"):
            if key in rivers:
                yield {"path": rivers[key], "extension": rivers.get("extension", u8_extension()), "dtype": "uint8"}
        if "distance_path" in rivers:
            yield {
                "path": rivers["distance_path"],
                "extension": rivers.get("extension", u8_extension()),
                "dtype": "uint8",
                "missing_tile": 255,
            }
        for path_key, prefix, dtype in RIVER_STATION_LAYERS:
            if path_key in rivers:
                yield river_typed_layer(rivers, path_key, prefix, dtype)
    yield from manifest.get("ore_layers", {}).values()
    for layer in manifest.get("animal_habitats", {}).get("entities", {}).values():
        yield layer


def pack_layer_regions(root: Path, layer: dict[str, Any], manifest: dict[str, Any], *, region_tiles: int, delete_raw: bool) -> None:
    dtype = str(layer.get("dtype", "uint8"))
    tile_size = int(manifest["tile_size"])
    cell_blocks = int(layer.get("cell_blocks", 1))
    width = int(layer.get("width_cells", math.ceil(int(manifest["world"]["padded_width"]) / cell_blocks)))
    depth = int(layer.get("depth_cells", math.ceil(int(manifest["world"]["padded_depth"]) / cell_blocks)))
    tiles_x = math.ceil(width / tile_size)
    tiles_z = math.ceil(depth / tile_size)
    extension = str(layer.get("extension", default_tile_extension(dtype)))
    layer_path = str(layer["path"])
    raw_root = root / layer_path
    region_root = root / layer_path / "regions"
    region_ext = region_extension(dtype)
    # Resume-safe: if raw tiles were already deleted after a prior pack, keep existing
    # regions and only refresh metadata. Re-reading missing raws would zero-fill and
    # overwrite good region files.
    missing_tile = int(layer.get("missing_tile", default_tile_value(dtype)))
    has_raw = _has_raw_tiles(raw_root, extension)
    has_regions = _has_region_files(region_root, region_ext)
    if not has_raw and has_regions:
        layer.update(region_metadata(layer_path, dtype, region_tiles=region_tiles, missing_tile=missing_tile))
        return
    # Sparse EGDI/overlay raws over an already-packed layer: merge only touched
    # region windows so missing raws keep existing region data instead of zero-fill.
    if has_raw and has_regions:
        tiles_layer = {**layer, "extension": extension, "dtype": dtype, "missing_tile": missing_tile, "storage": "tiles"}
        regions_layer = {
            **layer,
            "extension": extension,
            "dtype": dtype,
            "missing_tile": missing_tile,
            **region_metadata(layer_path, dtype, region_tiles=region_tiles, missing_tile=missing_tile),
        }
        for region_z in range(math.ceil(tiles_z / region_tiles)):
            for region_x in range(math.ceil(tiles_x / region_tiles)):
                if not _region_window_has_raw(raw_root, region_x, region_z, tiles_x, tiles_z, region_tiles, extension):
                    continue
                tiles: list[np.ndarray | None] = []
                for local_z in range(region_tiles):
                    for local_x in range(region_tiles):
                        tile_x = region_x * region_tiles + local_x
                        tile_z = region_z * region_tiles + local_z
                        if tile_x >= tiles_x or tile_z >= tiles_z:
                            tiles.append(None)
                            continue
                        raw_path = raw_root / tile_filename(tile_x, tile_z, extension)
                        if resolve_existing_tile(raw_path).exists():
                            tiles.append(read_layer_tile(root, tiles_layer, tile_x, tile_z, tile_size))
                        else:
                            tiles.append(read_region_tile(root, regions_layer, tile_x, tile_z, tile_size))
                write_region_file_from_tiles(
                    region_root / tile_filename(region_x, region_z, region_ext),
                    tiles=tiles,
                    tile_size=tile_size,
                    region_tiles=region_tiles,
                    dtype=dtype,
                    missing_tile=missing_tile,
                )
        layer.update(region_metadata(layer_path, dtype, region_tiles=region_tiles, missing_tile=missing_tile))
        if delete_raw and raw_root.exists():
            for tile in raw_root.glob(f"*{extension}"):
                tile.unlink(missing_ok=True)
            for tile in raw_root.glob(f"*{extension}.gz"):
                tile.unlink(missing_ok=True)
        return
    source_layer = {**layer, "extension": extension, "dtype": dtype, "missing_tile": missing_tile}
    if has_raw:
        source_layer["storage"] = "tiles"
    region_root.mkdir(parents=True, exist_ok=True)
    for region_z in range(math.ceil(tiles_z / region_tiles)):
        for region_x in range(math.ceil(tiles_x / region_tiles)):
            _write_region_file(
                root,
                source_layer,
                raw_root,
                region_root / tile_filename(region_x, region_z, region_ext),
                region_x,
                region_z,
                tiles_x,
                tiles_z,
                tile_size,
                region_tiles,
                dtype,
                extension,
                missing_tile=missing_tile,
            )
    layer.update(region_metadata(layer_path, dtype, region_tiles=region_tiles, missing_tile=missing_tile))
    if delete_raw and raw_root.exists():
        for tile in raw_root.glob(f"*{extension}"):
            tile.unlink(missing_ok=True)
        for tile in raw_root.glob(f"*{extension}.gz"):
            tile.unlink(missing_ok=True)


def _has_raw_tiles(raw_root: Path, extension: str) -> bool:
    if not raw_root.exists():
        return False
    return any(raw_root.glob(f"*{extension}")) or any(raw_root.glob(f"*{extension}.gz"))


def _region_window_has_raw(
    raw_root: Path,
    region_x: int,
    region_z: int,
    tiles_x: int,
    tiles_z: int,
    region_tiles: int,
    extension: str,
) -> bool:
    for local_z in range(region_tiles):
        for local_x in range(region_tiles):
            tile_x = region_x * region_tiles + local_x
            tile_z = region_z * region_tiles + local_z
            if tile_x >= tiles_x or tile_z >= tiles_z:
                continue
            if resolve_existing_tile(raw_root / tile_filename(tile_x, tile_z, extension)).exists():
                return True
    return False


def is_valid_region_file(path: Path) -> bool:
    """True when path looks like a complete UKGeo region file (not empty/truncated)."""
    try:
        size = path.stat().st_size
    except FileNotFoundError:
        return False
    if size < REGION_HEADER.size:
        return False
    with path.open("rb") as fh:
        return fh.read(4) == REGION_MAGIC


def _has_region_files(region_root: Path, region_ext: str) -> bool:
    if not region_root.exists():
        return False
    return any(is_valid_region_file(path) for path in region_root.glob(f"*{region_ext}"))


def write_region_file_from_tiles(
    out: Path,
    *,
    tiles: list[np.ndarray | None],
    tile_size: int,
    region_tiles: int,
    dtype: str,
    missing_tile: int | None = None,
) -> None:
    """Write one region file from a row-major list of tile arrays (None = missing/default)."""
    expected = region_tiles * region_tiles
    if len(tiles) != expected:
        raise ValueError(f"expected {expected} tiles for region, got {len(tiles)}")
    tile_bytes = raw_tile_bytes(dtype, tile_size)
    default = int(missing_tile) if missing_tile is not None else default_tile_value(dtype)
    payloads: list[bytes | None] = []
    for tile in tiles:
        if tile is None or np.all(tile == default):
            payloads.append(None)
            continue
        raw = np.asarray(tile, dtype=tile_dtype(dtype)).tobytes(order="C")
        if len(raw) != tile_bytes:
            raise ValueError(f"tile payload was {len(raw)} bytes, expected {tile_bytes}")
        compressed = zlib.compress(raw, level=6)
        payloads.append(compressed if len(compressed) < len(raw) else raw)
    if not any(payloads):
        out.unlink(missing_ok=True)
        return
    out.parent.mkdir(parents=True, exist_ok=True)
    offset = REGION_HEADER.size + expected * REGION_ENTRY.size
    entries: list[tuple[int, int]] = []
    body = bytearray()
    for payload in payloads:
        if payload is None:
            entries.append((0, 0))
            continue
        entries.append((offset + len(body), len(payload)))
        body.extend(payload)
    with out.open("wb") as fh:
        fh.write(REGION_HEADER.pack(REGION_MAGIC, REGION_VERSION, tile_size, region_tiles, tile_bytes, default, expected))
        for entry in entries:
            fh.write(REGION_ENTRY.pack(*entry))
        fh.write(body)


def _write_region_file(
    root: Path,
    layer: dict[str, Any],
    raw_root: Path,
    out: Path,
    region_x: int,
    region_z: int,
    tiles_x: int,
    tiles_z: int,
    tile_size: int,
    region_tiles: int,
    dtype: str,
    extension: str,
    *,
    missing_tile: int | None = None,
) -> None:
    tiles: list[np.ndarray | None] = []
    default = int(missing_tile) if missing_tile is not None else int(layer.get("missing_tile", default_tile_value(dtype)))
    source = {**layer, "extension": extension, "dtype": dtype, "missing_tile": default}
    for local_z in range(region_tiles):
        for local_x in range(region_tiles):
            tile_x = region_x * region_tiles + local_x
            tile_z = region_z * region_tiles + local_z
            if tile_x >= tiles_x or tile_z >= tiles_z:
                tiles.append(None)
                continue
            tiles.append(read_layer_tile(root, source, tile_x, tile_z, tile_size))
    write_region_file_from_tiles(
        out,
        tiles=tiles,
        tile_size=tile_size,
        region_tiles=region_tiles,
        dtype=dtype,
        missing_tile=default,
    )
