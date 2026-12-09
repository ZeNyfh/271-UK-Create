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
 */
public final class BathymetryLayer {
    public static final int NODATA = -32768;
    /** Depth (m) below which the vertical scale is compressed towards {@code maxDepthBlocks}. */
    static final double COMPRESSION_START_METRES = 200.0;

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
    private final TileGrid grid;
    private final TileCache<TileCoord, LoadedTile> cache;
    private final LoadedTile missingTile;
    private final LoadedTile corruptTile;
    private final AtomicBoolean warnedCorrupt = new AtomicBoolean();

    public BathymetryLayer(TileManifest manifest, TileManifest.LayerStorage storage) {
        this.manifest = manifest;
        this.storage = storage;
        this.grid = new TileGrid(manifest);
        this.cache = new TileCache<>(Math.max(1, Integer.getInteger("ukgeo.bathymetryTileCacheEntries", 96)));
        short[] empty = new short[manifest.tileSize * manifest.tileSize];
        Arrays.fill(empty, (short) NODATA);
        this.missingTile = new LoadedTile(empty, SampleState.MISSING_TILE);
        this.corruptTile = new LoadedTile(empty, SampleState.CORRUPT);
    }

    /** Null when the manifest has no bathymetry layer (legacy datasets). */
    public static BathymetryLayer open(TileManifest manifest) {
        return manifest.bathymetryStorage == null ? null : new BathymetryLayer(manifest, manifest.bathymetryStorage);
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
        if (coord.tileX() < 0 || coord.tileZ() < 0 || coord.tileX() >= manifest.tilesX() || coord.tileZ() >= manifest.tilesZ()) {
            return missingTile;
        }
        try {
            return cache.get(coord, this::load);
        } catch (IOException ex) {
            warnCorrupt(coord, ex);
            return corruptTile;
        }
    }

    private LoadedTile load(TileCoord coord) {
        int cells = manifest.tileSize * manifest.tileSize;
        byte[] data;
        try {
            if (storage.usesRegions()) {
                int rt = Math.max(1, storage.regionTiles());
                Path regionFile = manifest.root.resolve(storage.regionPath()).resolve("%03d_%03d%s".formatted(
                    Math.floorDiv(coord.tileX(), rt), Math.floorDiv(coord.tileZ(), rt), storage.regionExtension()));
                if (!Files.exists(regionFile)) {
                    return missingTile;
                }
                data = PackedRegionTileReader.readTile(manifest.root, storage, manifest.tileSize, coord.tileX(), coord.tileZ(), 2, NODATA);
            } else {
                Path resolved = R16HeightTileLayer.resolveTilePath(manifest.root.resolve(storage.path()).resolve(coord.fileStem() + storage.extension()));
                if (!Files.exists(resolved)) {
                    return missingTile;
                }
                data = R16HeightTileLayer.readTileBytes(resolved, cells * 2);
            }
        } catch (IOException ex) {
            warnCorrupt(coord, ex);
            return corruptTile;
        }
        short[] values = new short[cells];
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(values);
        return new LoadedTile(values, SampleState.VALID);
    }

    private void warnCorrupt(TileCoord coord, IOException ex) {
        if (warnedCorrupt.compareAndSet(false, true)) {
            UkGeoMod.LOGGER.warn("Bathymetry tile {} unreadable ({}); legacy ocean floor used there", coord.fileStem(), ex.getMessage());
        }
    }

    public String cacheStats() {
        return "bathymetry:" + cache.stats();
    }
}
