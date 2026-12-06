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
    private volatile byte anyLandState;
    private volatile ShoreWaterBox shoreWaterBox;

    private record ShoreWaterBox(int minX, int maxX, int minZ, int maxZ, boolean hasWater) {
    }

    private HeightTileWindow(int originBlockX, int originBlockZ, int centerMinX, int centerMinZ, int sizeX, int sizeZ, short[] samples) {
        this.originBlockX = originBlockX;
        this.originBlockZ = originBlockZ;
        this.centerMinX = centerMinX;
        this.centerMinZ = centerMinZ;
        this.sizeX = sizeX;
        this.sizeZ = sizeZ;
        this.samples = samples;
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
        int minTileX = Math.max(0, floorDiv(minBlockX - manifest.minecraftMinX, tileSize));
        int maxTileX = Math.min(manifest.tilesX() - 1, floorDiv(maxBlockX - manifest.minecraftMinX, tileSize));
        int minTileZ = Math.max(0, floorDiv(minBlockZ - manifest.minecraftMinZ, tileSize));
        int maxTileZ = Math.min(manifest.tilesZ() - 1, floorDiv(maxBlockZ - manifest.minecraftMinZ, tileSize));

        if (minTileX <= maxTileX && minTileZ <= maxTileZ) {
            for (int tileZ = minTileZ; tileZ <= maxTileZ; tileZ++) {
                int tileWorldMinZ = manifest.minecraftMinZ + tileZ * tileSize;
                int tileWorldMaxZ = tileWorldMinZ + tileSize - 1;
                int copyMinZ = Math.max(minBlockZ, tileWorldMinZ);
                int copyMaxZ = Math.min(maxBlockZ, Math.min(tileWorldMaxZ, manifest.minecraftMinZ + manifest.paddedDepth - 1));
                if (copyMinZ > copyMaxZ) {
                    continue;
                }
                for (int tileX = minTileX; tileX <= maxTileX; tileX++) {
                    int tileWorldMinX = manifest.minecraftMinX + tileX * tileSize;
                    int tileWorldMaxX = tileWorldMinX + tileSize - 1;
                    int copyMinX = Math.max(minBlockX, tileWorldMinX);
                    int copyMaxX = Math.min(maxBlockX, Math.min(tileWorldMaxX, manifest.minecraftMinX + manifest.paddedWidth - 1));
                    if (copyMinX > copyMaxX) {
                        continue;
                    }
                    short[] tile = layer.readTile(new TileCoord(tileX, tileZ));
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
        }
        return new HeightTileWindow(minBlockX, minBlockZ, chunkMinX, chunkMinZ, sizeX, sizeZ, samples);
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
        int localX = worldX - originBlockX;
        int localZ = worldZ - originBlockZ;
        if (localX < 0 || localZ < 0 || localX >= sizeX || localZ >= sizeZ) {
            return OptionalInt.empty();
        }
        int value = R16HeightTileLayer.normalizeSample(samples[localZ * sizeX + localX]);
        return value == NODATA ? OptionalInt.empty() : OptionalInt.of(value);
    }

    int decimetresOrNodata(int worldX, int worldZ) {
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

    private static int floorMod(int a, int b) {
        return a - floorDiv(a, b) * b;
    }
}
