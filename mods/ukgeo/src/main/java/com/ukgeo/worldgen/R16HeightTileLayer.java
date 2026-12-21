package com.ukgeo.worldgen;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.OptionalInt;
import java.util.zip.GZIPInputStream;

public final class R16HeightTileLayer {
    public static final short NODATA = (short) -32768;

    static final byte TILE_VALID_DATA = 1;
    static final byte TILE_EMPTY = 2;
    static final byte TILE_MISSING = 3;
    static final byte TILE_CORRUPT = 4;

    enum HeightSampleState {
        VALID,
        NODATA,
        NEGATIVE_BATHY,
        OUT_OF_BOUNDS,
        MISSING_REGION,
        EMPTY_TILE,
        CORRUPT;

        boolean isRepresentedOcean() {
            return this == NODATA || this == NEGATIVE_BATHY;
        }
    }

    record LoadedTile(short[] samples, byte tileState) {
    }

    private final TileManifest manifest;
    private final TileGrid grid;
    private final short[] sharedNodataTile;
    private final TileCache<TileCoord, LoadedTile> cache = new TileCache<>(Math.max(1, Integer.getInteger("ukgeo.heightTileCacheEntries", 512)));

    public R16HeightTileLayer(TileManifest manifest) {
        this.manifest = manifest;
        this.grid = new TileGrid(manifest);
        this.sharedNodataTile = new short[manifest.tileSize * manifest.tileSize];
        Arrays.fill(this.sharedNodataTile, NODATA);
    }

    public OptionalInt sampleDecimetres(int x, int z) {
        return grid.locate(x, z).flatMap(cell -> {
            LoadedTile loaded = readLoadedTile(cell.coord());
            if (loaded.tileState() != TILE_VALID_DATA) {
                return java.util.Optional.<Integer>empty();
            }
            int value = normalizeSample(loaded.samples()[cell.localZ() * manifest.tileSize + cell.localX()]);
            return value == NODATA ? java.util.Optional.<Integer>empty() : java.util.Optional.of(value);
        }).map(OptionalInt::of).orElseGet(OptionalInt::empty);
    }

    public int sampleDecimetresOrNodata(int x, int z) {
        return grid.locate(x, z).map(cell -> {
            LoadedTile loaded = readLoadedTile(cell.coord());
            if (loaded.tileState() != TILE_VALID_DATA) {
                return (int) NODATA;
            }
            return normalizeSample(loaded.samples()[cell.localZ() * manifest.tileSize + cell.localX()]);
        }).orElse((int) NODATA);
    }

    /**
     * Raw DEM decimetres including negative samples (which {@link #normalizeSample} maps to NODATA);
     * NODATA for missing/invalid tiles or outside the grid. Used by {@link Fenland} only.
     */
    int sampleRawDecimetresOrNodata(int x, int z) {
        return grid.locate(x, z).map(cell -> {
            LoadedTile loaded = readLoadedTile(cell.coord());
            if (loaded.tileState() != TILE_VALID_DATA) {
                return (int) NODATA;
            }
            return (int) loaded.samples()[cell.localZ() * manifest.tileSize + cell.localX()];
        }).orElse((int) NODATA);
    }

    HeightSampleState sampleState(int x, int z) {
        if (x < manifest.minecraftMinX || z < manifest.minecraftMinZ || x > manifest.minecraftMaxX || z > manifest.minecraftMaxZ) {
            return HeightSampleState.OUT_OF_BOUNDS;
        }
        int dataX = x - manifest.minecraftMinX;
        int dataZ = z - manifest.minecraftMinZ;
        int tileSize = manifest.tileSize;
        int tileX = Math.floorDiv(dataX, tileSize);
        int tileZ = Math.floorDiv(dataZ, tileSize);
        TileCoord coord = new TileCoord(tileX, tileZ);
        if (!isValidTile(coord)) {
            return HeightSampleState.OUT_OF_BOUNDS;
        }
        LoadedTile loaded = readLoadedTile(coord);
        return switch (loaded.tileState()) {
            case TILE_MISSING -> HeightSampleState.MISSING_REGION;
            case TILE_EMPTY -> HeightSampleState.EMPTY_TILE;
            case TILE_CORRUPT -> HeightSampleState.CORRUPT;
            default -> {
                int localX = dataX - tileX * tileSize;
                int localZ = dataZ - tileZ * tileSize;
                short raw = loaded.samples()[localZ * tileSize + localX];
                if (raw == NODATA) {
                    yield HeightSampleState.NODATA;
                }
                yield raw < 0 ? HeightSampleState.NEGATIVE_BATHY : HeightSampleState.VALID;
            }
        };
    }

    int sampleDecimetresOrNodataFast(int x, int z, VanillaCaveSampler.ChunkCaveScratch scratch) {
        if (x < manifest.minecraftMinX || z < manifest.minecraftMinZ || x > manifest.minecraftMaxX || z > manifest.minecraftMaxZ) {
            return NODATA;
        }
        int dataX = x - manifest.minecraftMinX;
        int dataZ = z - manifest.minecraftMinZ;
        if (dataX < 0 || dataZ < 0 || dataX >= manifest.paddedWidth || dataZ >= manifest.paddedDepth) {
            return NODATA;
        }
        int tileSize = manifest.tileSize;
        int tileX = Math.floorDiv(dataX, tileSize);
        int tileZ = Math.floorDiv(dataZ, tileSize);
        int localX = dataX - tileX * tileSize;
        int localZ = dataZ - tileZ * tileSize;

        short[] tile = null;
        if (scratch != null) {
            tile = scratch.findHeightTile(tileX, tileZ);
        }
        if (tile == null) {
            tile = readLoadedTile(new TileCoord(tileX, tileZ)).samples();
            if (scratch != null) {
                scratch.putHeightTile(tileX, tileZ, tile);
            }
        }
        return normalizeSample(tile[localZ * tileSize + localX]);
    }

    /**
     * Treat negative source heights as ocean/no-data. The source raster can contain
     * below-sea bathymetry, but UKGeo should not generate underwater terrain from it.
     */
    static int normalizeSample(short value) {
        return value < 0 ? (int) NODATA : (int) value;
    }

    LoadedTile readLoadedTile(TileCoord coord) {
        if (!isValidTile(coord)) {
            return new LoadedTile(sharedNodataTile, TILE_MISSING);
        }
        try {
            return cache.get(coord, this::loadEntry);
        } catch (IOException ex) {
            UkGeoMod.LOGGER.warn("Could not read height tile {}: {}", coord.fileStem(), ex.getMessage());
            return new LoadedTile(sharedNodataTile, TILE_CORRUPT);
        }
    }

    short[] readTile(TileCoord coord) throws IOException {
        return readLoadedTile(coord).samples();
    }

    private LoadedTile loadEntry(TileCoord coord) {
        if (!isValidTile(coord)) {
            return new LoadedTile(sharedNodataTile, TILE_MISSING);
        }
        byte[] data;
        try {
            if (manifest.heightStorage.usesRegions()) {
                int rt = Math.max(1, manifest.heightStorage.regionTiles());
                Path regionFile = manifest.root.resolve(manifest.heightStorage.regionPath())
                    .resolve("%03d_%03d%s".formatted(
                        Math.floorDiv(coord.tileX(), rt),
                        Math.floorDiv(coord.tileZ(), rt),
                        manifest.heightStorage.regionExtension()
                    ));
                if (!Files.exists(regionFile)) {
                    return new LoadedTile(sharedNodataTile, TILE_MISSING);
                }
                data = PackedRegionTileReader.readTile(
                    manifest.root, manifest.heightStorage, manifest.tileSize, coord.tileX(), coord.tileZ(), 2, NODATA
                );
            } else {
                Path path = manifest.root.resolve(manifest.heightPath).resolve(coord.fileStem() + manifest.heightExtension);
                Path resolved = resolveTilePath(path);
                if (!Files.exists(resolved)) {
                    return new LoadedTile(sharedNodataTile, TILE_MISSING);
                }
                data = readTileBytes(resolved, manifest.tileSize * manifest.tileSize * 2);
            }
        } catch (IOException ex) {
            UkGeoMod.LOGGER.warn("Could not read height tile {}: {}", coord.fileStem(), ex.getMessage());
            return new LoadedTile(sharedNodataTile, TILE_CORRUPT);
        }
        long decodeStart = TileIoMetrics.ENABLED ? System.nanoTime() : 0L;
        short[] values = new short[manifest.tileSize * manifest.tileSize];
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(values);
        boolean anyData = false;
        for (short v : values) {
            if (v != NODATA) {
                anyData = true;
                break;
            }
        }
        if (TileIoMetrics.ENABLED) {
            TileIoMetrics.recordLayerDecode(System.nanoTime() - decodeStart);
        }
        return anyData ? new LoadedTile(values, TILE_VALID_DATA) : new LoadedTile(sharedNodataTile, TILE_EMPTY);
    }

    private boolean isValidTile(TileCoord coord) {
        return coord.tileX() >= 0 && coord.tileZ() >= 0 && coord.tileX() < manifest.tilesX() && coord.tileZ() < manifest.tilesZ();
    }

    static byte[] readTileBytes(Path path, int expectedSize) throws IOException {
        long readStart = TileIoMetrics.ENABLED ? System.nanoTime() : 0L;
        Path resolved = resolveTilePath(path);
        boolean gzip = resolved.getFileName().toString().endsWith(".gz");
        byte[] data;
        if (gzip) {
            try (InputStream in = new GZIPInputStream(Files.newInputStream(resolved))) {
                data = in.readAllBytes();
            }
        } else {
            data = Files.readAllBytes(resolved);
        }
        if (TileIoMetrics.ENABLED) {
            TileIoMetrics.recordLooseRead(data.length, System.nanoTime() - readStart, gzip);
        }
        if (data.length != expectedSize) {
            throw new IOException(resolved + " raw tile size was " + data.length + " bytes, expected " + expectedSize);
        }
        return data;
    }

    static Path resolveTilePath(Path path) {
        if (Files.exists(path)) {
            return path;
        }
        String fileName = path.getFileName().toString();
        Path parent = path.getParent();
        if (fileName.endsWith(".gz")) {
            Path raw = parent == null ? Path.of(fileName.substring(0, fileName.length() - 3)) : parent.resolve(fileName.substring(0, fileName.length() - 3));
            if (Files.exists(raw)) {
                return raw;
            }
        } else {
            Path gzip = parent == null ? Path.of(fileName + ".gz") : parent.resolve(fileName + ".gz");
            if (Files.exists(gzip)) {
                return gzip;
            }
        }
        return path;
    }

    /** Backwards-compatible name for old call sites. Reads raw or gzip based on the file name. */
    static byte[] readGzip(Path path, int expectedSize) throws IOException {
        return readTileBytes(path, expectedSize);
    }

    public String cacheStats() {
        return cache.stats();
    }

    TileCache.Snapshot cacheSnapshot() {
        return cache.snapshot();
    }

    void resetCacheStats() {
        cache.resetStats();
    }
}
