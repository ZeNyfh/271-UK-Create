package com.ukgeo.worldgen;

import java.io.IOException;
import java.util.OptionalInt;

/**
 * In-memory height samples for a block window. Avoids per-sample tile loading during chunk generation.
 */
final class HeightTileWindow {
    static final short NODATA = R16HeightTileLayer.NODATA;

    private final int originBlockX;
    private final int originBlockZ;
    private final int centerMinX;
    private final int centerMinZ;
    private final int sizeX;
    private final int sizeZ;
    private final short[] samples;
    private final int manifestMinX;
    private final int manifestMaxX;
    private final int manifestMinZ;
    private final int manifestMaxZ;
    private final int tileSize;
    private final int windowMinTileX;
    private final int windowMinTileZ;
    private final int windowTilesW;
    private final byte[] windowTileStates;
    private final boolean allTilesValidData;
    private volatile byte anyLandState;
    private volatile ShoreWaterBox shoreWaterBox;

    private record ShoreWaterBox(int minX, int maxX, int minZ, int maxZ, boolean hasWater) {
    }

    private HeightTileWindow(
        int originBlockX,
        int originBlockZ,
        int centerMinX,
        int centerMinZ,
        int sizeX,
        int sizeZ,
        short[] samples,
        int manifestMinX,
        int manifestMaxX,
        int manifestMinZ,
        int manifestMaxZ,
        int tileSize,
        int windowMinTileX,
        int windowMinTileZ,
        int windowTilesW,
        byte[] windowTileStates,
        boolean allTilesValidData
    ) {
        this.originBlockX = originBlockX;
        this.originBlockZ = originBlockZ;
        this.centerMinX = centerMinX;
        this.centerMinZ = centerMinZ;
        this.sizeX = sizeX;
        this.sizeZ = sizeZ;
        this.samples = samples;
        this.manifestMinX = manifestMinX;
        this.manifestMaxX = manifestMaxX;
        this.manifestMinZ = manifestMinZ;
        this.manifestMaxZ = manifestMaxZ;
        this.tileSize = tileSize;
        this.windowMinTileX = windowMinTileX;
        this.windowMinTileZ = windowMinTileZ;
        this.windowTilesW = windowTilesW;
        this.windowTileStates = windowTileStates;
        this.allTilesValidData = allTilesValidData;
    }

    static HeightTileWindow forChunk(R16HeightTileLayer layer, TileManifest manifest, int chunkMinX, int chunkMinZ, int margin) throws IOException {
        int minBlockX = chunkMinX - margin;
        int minBlockZ = chunkMinZ - margin;
        int maxBlockX = chunkMinX + 15 + margin;
        int maxBlockZ = chunkMinZ + 15 + margin;
        int sizeX = maxBlockX - minBlockX + 1;
        int sizeZ = maxBlockZ - minBlockZ + 1;
        short[] samples = new short[sizeX * sizeZ];
        java.util.Arrays.fill(samples, NODATA);

        int tileSize = manifest.tileSize;
        int rawMinTileX = floorDiv(minBlockX - manifest.minecraftMinX, tileSize);
        int rawMaxTileX = floorDiv(maxBlockX - manifest.minecraftMinX, tileSize);
        int rawMinTileZ = floorDiv(minBlockZ - manifest.minecraftMinZ, tileSize);
        int rawMaxTileZ = floorDiv(maxBlockZ - manifest.minecraftMinZ, tileSize);
        int tilesW = Math.max(1, rawMaxTileX - rawMinTileX + 1);
        int tilesH = Math.max(1, rawMaxTileZ - rawMinTileZ + 1);
        byte[] tileStates = new byte[tilesW * tilesH];
        boolean allValid = true;

        for (int tileZ = rawMinTileZ; tileZ <= rawMaxTileZ; tileZ++) {
            int tzIdx = tileZ - rawMinTileZ;
            boolean validTileZ = tileZ >= 0 && tileZ < manifest.tilesZ();
            int tileWorldMinZ = manifest.minecraftMinZ + tileZ * tileSize;
            int tileWorldMaxZ = tileWorldMinZ + tileSize - 1;
            int copyMinZ = Math.max(minBlockZ, tileWorldMinZ);
            int copyMaxZ = Math.min(maxBlockZ, Math.min(tileWorldMaxZ, manifest.minecraftMaxZ));
            for (int tileX = rawMinTileX; tileX <= rawMaxTileX; tileX++) {
                int txIdx = tileX - rawMinTileX;
                if (!validTileZ || tileX < 0 || tileX >= manifest.tilesX()) {
                    tileStates[tzIdx * tilesW + txIdx] = R16HeightTileLayer.TILE_MISSING;
                    allValid = false;
                    continue;
                }
                R16HeightTileLayer.LoadedTile loaded = layer.readLoadedTile(new TileCoord(tileX, tileZ));
                byte ts = loaded.tileState();
                tileStates[tzIdx * tilesW + txIdx] = ts;
                if (ts != R16HeightTileLayer.TILE_VALID_DATA) {
                    allValid = false;
                    continue;
                }
                if (copyMinZ > copyMaxZ) {
                    continue;
                }
                int tileWorldMinX = manifest.minecraftMinX + tileX * tileSize;
                int tileWorldMaxX = tileWorldMinX + tileSize - 1;
                int copyMinX = Math.max(minBlockX, tileWorldMinX);
                int copyMaxX = Math.min(maxBlockX, Math.min(tileWorldMaxX, manifest.minecraftMaxZ >= manifest.minecraftMinZ ? manifest.minecraftMaxX : tileWorldMaxX));
                if (copyMinX > copyMaxX) {
                    continue;
                }
                short[] tile = loaded.samples();
                int length = copyMaxX - copyMinX + 1;
                int srcX = copyMinX - tileWorldMinX;
                int dstX = copyMinX - minBlockX;
                for (int worldZ = copyMinZ; worldZ <= copyMaxZ; worldZ++) {
                    int srcZ = worldZ - tileWorldMinZ;
                    int dstZ = worldZ - minBlockZ;
                    System.arraycopy(tile, srcZ * tileSize + srcX, samples, dstZ * sizeX + dstX, length);
                }
            }
        }
        return new HeightTileWindow(
            minBlockX, minBlockZ, chunkMinX, chunkMinZ, sizeX, sizeZ, samples,
            manifest.minecraftMinX, manifest.minecraftMaxX, manifest.minecraftMinZ, manifest.minecraftMaxZ,
            tileSize, rawMinTileX, rawMinTileZ, tilesW, tileStates, allValid
        );
    }

    R16HeightTileLayer.HeightSampleState sampleState(int worldX, int worldZ) {
        if (worldX < manifestMinX || worldX > manifestMaxX || worldZ < manifestMinZ || worldZ > manifestMaxZ) {
            return R16HeightTileLayer.HeightSampleState.OUT_OF_BOUNDS;
        }
        int localX = worldX - originBlockX;
        int localZ = worldZ - originBlockZ;
        if (localX < 0 || localZ < 0 || localX >= sizeX || localZ >= sizeZ) {
            return R16HeightTileLayer.HeightSampleState.OUT_OF_BOUNDS;
        }
        if (!allTilesValidData) {
            int tx = floorDiv(worldX - manifestMinX, tileSize) - windowMinTileX;
            int tz = floorDiv(worldZ - manifestMinZ, tileSize) - windowMinTileZ;
            byte ts = windowTileStates[tz * windowTilesW + tx];
            if (ts == R16HeightTileLayer.TILE_MISSING) {
                return R16HeightTileLayer.HeightSampleState.MISSING_REGION;
            }
            if (ts == R16HeightTileLayer.TILE_EMPTY) {
                return R16HeightTileLayer.HeightSampleState.EMPTY_TILE;
            }
            if (ts == R16HeightTileLayer.TILE_CORRUPT) {
                return R16HeightTileLayer.HeightSampleState.CORRUPT;
            }
        }
        short raw = samples[localZ * sizeX + localX];
        if (raw == NODATA) {
            return R16HeightTileLayer.HeightSampleState.NODATA;
        }
        return raw < 0
            ? R16HeightTileLayer.HeightSampleState.NEGATIVE_BATHY
            : R16HeightTileLayer.HeightSampleState.VALID;
    }

    boolean containsAnyLand() {
        byte state = anyLandState;
        if (state != 0) {
            return state > 0;
        }
        boolean found = false;
        short[] s = samples;
        for (int i = 0; i < s.length; i++) {
            int v = R16HeightTileLayer.normalizeSample(s[i]);
            if (v != NODATA && v > 0) {
                found = true;
                break;
            }
        }
        anyLandState = (byte) (found ? 1 : -1);
        return found;
    }

    /**
     * Conservative: false only when every sample within {@code margin} of the window's chunk is valid
     * land above 0 m. Returns true when the window does not cover that box.
     */
    boolean mayHaveWaterNearChunk(int margin) {
        int minX = centerMinX - margin;
        int minZ = centerMinZ - margin;
        int maxX = centerMinX + 15 + margin;
        int maxZ = centerMinZ + 15 + margin;
        if (!coversBox(minX, minZ, maxX, maxZ)) {
            return true;
        }
        short[] s = samples;
        for (int rz = minZ - originBlockZ; rz <= maxZ - originBlockZ; rz++) {
            int row = rz * sizeX;
            for (int rx = minX - originBlockX; rx <= maxX - originBlockX; rx++) {
                int v = R16HeightTileLayer.normalizeSample(s[row + rx]);
                if (v == NODATA || v <= 0) {
                    return true;
                }
            }
        }
        return false;
    }

    boolean mayHaveWaterInDisk(int x, int z, int radius, int border) {
        if (radius < 0 || border < 0) {
            return true;
        }
        ShoreWaterBox box = shoreWaterBox;
        int expectedMinX = centerMinX - border - radius;
        int expectedMaxX = centerMinX + 15 + border + radius;
        int expectedMinZ = centerMinZ - border - radius;
        int expectedMaxZ = centerMinZ + 15 + border + radius;
        if (box == null
            || box.minX != expectedMinX || box.maxX != expectedMaxX
            || box.minZ != expectedMinZ || box.maxZ != expectedMaxZ) {
            if (!coversBox(expectedMinX, expectedMinZ, expectedMaxX, expectedMaxZ)) {
                return true;
            }
            boolean foundWater = false;
            int relMinZ = expectedMinZ - originBlockZ;
            int relMaxZ = expectedMaxZ - originBlockZ;
            int relMinX = expectedMinX - originBlockX;
            int relMaxX = expectedMaxX - originBlockX;
            short[] s = samples;
            int w = sizeX;
            outer:
            for (int rz = relMinZ; rz <= relMaxZ; rz++) {
                int row = rz * w;
                for (int rx = relMinX; rx <= relMaxX; rx++) {
                    int v = R16HeightTileLayer.normalizeSample(s[row + rx]);
                    if (v == NODATA || v <= 0) {
                        foundWater = true;
                        break outer;
                    }
                }
            }
            box = new ShoreWaterBox(expectedMinX, expectedMaxX, expectedMinZ, expectedMaxZ, foundWater);
            shoreWaterBox = box;
        }
        if (x - radius < box.minX || x + radius > box.maxX
            || z - radius < box.minZ || z + radius > box.maxZ) {
            return true;
        }
        return box.hasWater;
    }

    boolean coversBox(int minX, int minZ, int maxX, int maxZ) {
        return minX >= originBlockX && maxX < originBlockX + sizeX
            && minZ >= originBlockZ && maxZ < originBlockZ + sizeZ;
    }

    OptionalInt decimetres(int worldX, int worldZ) {
        if (worldX < manifestMinX || worldX > manifestMaxX || worldZ < manifestMinZ || worldZ > manifestMaxZ) {
            return OptionalInt.empty();
        }
        int localX = worldX - originBlockX;
        int localZ = worldZ - originBlockZ;
        if (localX < 0 || localZ < 0 || localX >= sizeX || localZ >= sizeZ) {
            return OptionalInt.empty();
        }
        int value = R16HeightTileLayer.normalizeSample(samples[localZ * sizeX + localX]);
        return value == NODATA ? OptionalInt.empty() : OptionalInt.of(value);
    }

    int decimetresOrNodata(int worldX, int worldZ) {
        if (worldX < manifestMinX || worldX > manifestMaxX || worldZ < manifestMinZ || worldZ > manifestMaxZ) {
            return NODATA;
        }
        int localX = worldX - originBlockX;
        int localZ = worldZ - originBlockZ;
        if (localX < 0 || localZ < 0 || localX >= sizeX || localZ >= sizeZ) {
            return NODATA;
        }
        return R16HeightTileLayer.normalizeSample(samples[localZ * sizeX + localX]);
    }

    /** Structure and LOD queries have no chunk window; read the cached dataset instead. */
    static int sampleDecimetresOrNodata(HeightTileWindow window, R16HeightTileLayer fallback, int x, int z) {
        if (window != null) {
            return window.decimetresOrNodata(x, z);
        }
        return fallback == null ? NODATA : fallback.sampleDecimetresOrNodata(x, z);
    }

    private static int floorDiv(int a, int b) {
        int result = a / b;
        if ((a ^ b) < 0 && result * b != a) {
            result--;
        }
        return result;
    }
}
