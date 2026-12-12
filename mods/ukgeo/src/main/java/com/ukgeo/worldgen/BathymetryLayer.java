package com.ukgeo.worldgen;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * WG4 seabed layer ({@code bathymetry/}): int16 decimetres in the height layer's vertical datum
 * (ODN in Great Britain), aligned 1:1 with height tiles. Preprocessing already resamples the
 * source DTMs to block resolution, so runtime reads are exact per block and seam-free.
 *
 * <p>The optional {@code bathymetry_source} class layer records each block's provenance. Only
 * genuine marine sources count as seabed ({@link #isMarineFloorSample}); low-ground height-layer
 * copies and coastline fill stay land-side so inland rivers keep their own channel bed.
 */
public final class BathymetryLayer {
    public static final int NODATA = -32768;
    /** Depth (m) below which the vertical scale is compressed towards {@code maxDepthBlocks}. */
    static final double COMPRESSION_START_METRES = 200.0;

    /** {@code bathymetry_source} classes; must match {@code ukgeo.bathymetry.SOURCE_*}. */
    public static final int SOURCE_NONE = 0;
    public static final int SOURCE_HR_DTM = 1;
    public static final int SOURCE_DTM_SURVEYED = 2;
    public static final int SOURCE_DTM_INTERPOLATED = 3;
    public static final int SOURCE_FALLBACK = 4;
    public static final int SOURCE_COASTAL_FILL = 5;
    public static final int SOURCE_HEIGHT_LAYER = 6;

    public enum SampleState {
        VALID,
        /** Tile exists but this block is outside the marine domain (land) or had no source. */
        NO_COVERAGE,
        OUT_OF_BOUNDS,
        MISSING_TILE,
        CORRUPT
    }

    private record LoadedTile(short[] samples, SampleState state) {
    }

    private final TileManifest manifest;
    private final TileManifest.LayerStorage storage;
    private final TileManifest.LayerStorage sourceStorage;
    private final TileGrid grid;
    private final TileCache<TileCoord, LoadedTile> cache;
    private final TileCache<TileCoord, byte[]> sourceCache;
    private final LoadedTile missingTile;
    private final LoadedTile corruptTile;
    private final byte[] emptySource;
    private final AtomicBoolean warnedCorrupt = new AtomicBoolean();
    private final AtomicBoolean warnedSourceCorrupt = new AtomicBoolean();

    public BathymetryLayer(TileManifest manifest, TileManifest.LayerStorage storage) {
        this(manifest, storage, null);
    }

    public BathymetryLayer(TileManifest manifest, TileManifest.LayerStorage storage, TileManifest.LayerStorage sourceStorage) {
        this.manifest = manifest;
        this.storage = storage;
        this.sourceStorage = sourceStorage;
        this.grid = new TileGrid(manifest);
        int entries = Math.max(1, Integer.getInteger("ukgeo.bathymetryTileCacheEntries", 96));
        this.cache = new TileCache<>(entries);
        this.sourceCache = sourceStorage == null ? null : new TileCache<>(entries);
        short[] empty = new short[manifest.tileSize * manifest.tileSize];
        Arrays.fill(empty, (short) NODATA);
        this.missingTile = new LoadedTile(empty, SampleState.MISSING_TILE);
        this.corruptTile = new LoadedTile(empty, SampleState.CORRUPT);
        this.emptySource = new byte[manifest.tileSize * manifest.tileSize];
    }

    /** Null when the manifest has no bathymetry layer (legacy datasets). */
    public static BathymetryLayer open(TileManifest manifest) {
        return manifest.bathymetryStorage == null
            ? null
            : new BathymetryLayer(manifest, manifest.bathymetryStorage, manifest.bathymetrySourceStorage);
    }

    public int sampleDecimetresOrNodata(int x, int z) {
        TileGrid.Cell cell = grid.locate(x, z).orElse(null);
        if (cell == null) {
            return NODATA;
        }
        return loaded(cell.coord()).samples()[cell.localZ() * manifest.tileSize + cell.localX()];
    }

    public SampleState state(int x, int z) {
        TileGrid.Cell cell = grid.locate(x, z).orElse(null);
        if (cell == null) {
            return SampleState.OUT_OF_BOUNDS;
        }
        LoadedTile tile = loaded(cell.coord());
        if (tile.state() != SampleState.VALID) {
            return tile.state();
        }
        return tile.samples()[cell.localZ() * manifest.tileSize + cell.localX()] == NODATA ? SampleState.NO_COVERAGE : SampleState.VALID;
    }

    /** Source class at a block; {@link #SOURCE_NONE} when the layer is absent, missing, corrupt or out of bounds. */
    public int sampleSourceClass(int x, int z) {
        if (sourceStorage == null) {
            return SOURCE_NONE;
        }
        TileGrid.Cell cell = grid.locate(x, z).orElse(null);
        if (cell == null) {
            return SOURCE_NONE;
        }
        return sourceTile(cell.coord())[cell.localZ() * manifest.tileSize + cell.localX()] & 0xFF;
    }

    /**
     * Whether this block's elevation is real seabed. Height-layer low ground, coastal fill and
     * unknown sources are never marine; procedural fallback only where it lies below the datum.
     * Datasets without a source layer treat every valid sample as marine (WG4 behaviour).
     */
    public boolean isMarineFloorSample(int x, int z) {
        TileGrid.Cell cell = grid.locate(x, z).orElse(null);
        if (cell == null) {
            return false;
        }
        LoadedTile tile = loaded(cell.coord());
        int index = cell.localZ() * manifest.tileSize + cell.localX();
        int decimetres = tile.samples()[index];
        if (tile.state() != SampleState.VALID || decimetres == NODATA) {
            return false;
        }
        if (sourceStorage == null) {
            return true;
        }
        return isMarineSource(sourceTile(cell.coord())[index] & 0xFF, decimetres);
    }

    static boolean isMarineSource(int sourceClass, int decimetres) {
        return switch (sourceClass) {
            case SOURCE_HR_DTM, SOURCE_DTM_SURVEYED, SOURCE_DTM_INTERPOLATED -> true;
            case SOURCE_FALLBACK -> decimetres < 0;
            default -> false;
        };
    }

    /**
     * Minecraft floor Y for a seabed elevation. Shallow water uses the same lowland vertical scale as
     * land just above sea level (continuous through the shoreline); deeper than
     * {@link #COMPRESSION_START_METRES} the depth approaches {@code maxDepthBlocks} asymptotically with a
     * C1-continuous slope so the Atlantic margin stays inside the build range.
     */
    static int floorY(int decimetres, int seaLevelY, int minY, double heightScale, double lowlandExtraScale, int maxDepthBlocks) {
        double depth = Math.max(0.0, -decimetres / 10.0);
        double blocks;
        if (depth <= COMPRESSION_START_METRES) {
            double lowlandWeight = 1.0 - Math.clamp(depth / 120.0, 0.0, 1.0);
            blocks = depth * (heightScale + lowlandExtraScale * lowlandWeight);
        } else {
            double atStart = COMPRESSION_START_METRES * heightScale;
            double headroom = Math.max(0.0, maxDepthBlocks - atStart);
            double length = headroom / Math.max(1.0e-6, heightScale);
            blocks = atStart + (headroom <= 0.0 ? 0.0 : headroom * (1.0 - Math.exp(-(depth - COMPRESSION_START_METRES) / length)));
        }
        blocks = Math.min(blocks, maxDepthBlocks);
        int y = seaLevelY - (int) Math.round(blocks);
        return Math.clamp(y, minY + 1, seaLevelY - 1);
    }

    private LoadedTile loaded(TileCoord coord) {
        if (!inGrid(coord)) {
            return missingTile;
        }
        try {
            return cache.get(coord, this::load);
        } catch (IOException ex) {
            warnCorrupt(coord, ex);
            return corruptTile;
        }
    }

    boolean hasSourceLayer() {
        return sourceStorage != null;
    }

    /** Source classes of one tile; all {@link #SOURCE_NONE} when missing, corrupt or out of the grid. */
    byte[] sourceTile(TileCoord coord) {
        if (sourceStorage == null) {
            return emptySource;
        }
        if (!inGrid(coord)) {
            return emptySource;
        }
        try {
            return sourceCache.get(coord, this::loadSource);
        } catch (IOException ex) {
            warnSourceCorrupt(coord, ex);
            return emptySource;
        }
    }

    private boolean inGrid(TileCoord coord) {
        return coord.tileX() >= 0 && coord.tileZ() >= 0 && coord.tileX() < manifest.tilesX() && coord.tileZ() < manifest.tilesZ();
    }

    private LoadedTile load(TileCoord coord) {
        int cells = manifest.tileSize * manifest.tileSize;
        byte[] data;
        try {
            data = readTile(storage, coord, 2, NODATA);
        } catch (IOException ex) {
            warnCorrupt(coord, ex);
            return corruptTile;
        }
        if (data == null) {
            return missingTile;
        }
        short[] values = new short[cells];
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(values);
        return new LoadedTile(values, SampleState.VALID);
    }

    private byte[] loadSource(TileCoord coord) {
        try {
            byte[] data = readTile(sourceStorage, coord, 1, SOURCE_NONE);
            return data == null ? emptySource : data;
        } catch (IOException ex) {
            warnSourceCorrupt(coord, ex);
            return emptySource;
        }
    }

    /** Raw tile bytes, or null when the tile / region file does not exist. */
    private byte[] readTile(TileManifest.LayerStorage layer, TileCoord coord, int bytesPerCell, int defaultValue) throws IOException {
        if (layer.usesRegions()) {
            int rt = Math.max(1, layer.regionTiles());
            Path regionFile = manifest.root.resolve(layer.regionPath()).resolve("%03d_%03d%s".formatted(
                Math.floorDiv(coord.tileX(), rt), Math.floorDiv(coord.tileZ(), rt), layer.regionExtension()));
            if (!Files.exists(regionFile)) {
                return null;
            }
            return PackedRegionTileReader.readTile(manifest.root, layer, manifest.tileSize, coord.tileX(), coord.tileZ(), bytesPerCell, defaultValue);
        }
        Path resolved = R16HeightTileLayer.resolveTilePath(manifest.root.resolve(layer.path()).resolve(coord.fileStem() + layer.extension()));
        if (!Files.exists(resolved)) {
            return null;
        }
        return R16HeightTileLayer.readTileBytes(resolved, manifest.tileSize * manifest.tileSize * bytesPerCell);
    }

    private void warnCorrupt(TileCoord coord, IOException ex) {
        if (warnedCorrupt.compareAndSet(false, true)) {
            UkGeoMod.LOGGER.warn("Bathymetry tile {} unreadable ({}); legacy ocean floor used there", coord.fileStem(), ex.getMessage());
        }
    }

    private void warnSourceCorrupt(TileCoord coord, IOException ex) {
        if (warnedSourceCorrupt.compareAndSet(false, true)) {
            UkGeoMod.LOGGER.warn("Bathymetry source tile {} unreadable ({}); treated as non-marine there", coord.fileStem(), ex.getMessage());
        }
    }

    public String cacheStats() {
        return sourceCache == null ? "bathymetry:" + cache.stats() : "bathymetry:" + cache.stats() + " source:" + sourceCache.stats();
    }
}
