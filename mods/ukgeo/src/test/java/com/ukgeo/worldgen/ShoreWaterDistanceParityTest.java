package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * P8: shore-water window field must match stepped lattice + box refine (bit-identical distances).
 */
class ShoreWaterDistanceParityTest {
    private static final int RADIUS = 16;
    private static final int STEP = 4;

    @TempDir
    Path root;

    @Test
    void shoreWaterFieldMatchesSteppedLatticeRefine() throws Exception {
        TileManifest manifest = fixtureCoast();
        var layer = new R16HeightTileLayer(manifest);
        // Chunk covering mixed land/water around origin.
        HeightTileWindow window = HeightTileWindow.forChunk(layer, manifest, 0, 0, RADIUS + 4);

        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                double field = window.nearestShoreWaterBlocksOrNeg(x, z, RADIUS, STEP);
                double stepped = steppedLatticeRefine(window, x, z, RADIUS, STEP);
                assertEquals(stepped, field, 0.0, "mismatch at (" + x + "," + z + ")");
            }
        }
    }

    private static double steppedLatticeRefine(HeightTileWindow window, int x, int z, int radius, int step) {
        double best = Double.POSITIVE_INFINITY;
        int bestDx = 0;
        int bestDz = 0;
        int r2 = radius * radius;
        for (int dz = -radius; dz <= radius; dz += step) {
            for (int dx = -radius; dx <= radius; dx += step) {
                int d2 = dx * dx + dz * dz;
                if (d2 > r2) {
                    continue;
                }
                int sample = window.decimetresOrNodata(x + dx, z + dz);
                if (!(sample == HeightTileWindow.NODATA || sample <= 0)) {
                    continue;
                }
                if ((double) d2 < best) {
                    best = d2;
                    bestDx = dx;
                    bestDz = dz;
                }
            }
        }
        if (Double.isInfinite(best)) {
            return -1.0;
        }
        int minDx = Math.max(-radius, bestDx - step);
        int maxDx = Math.min(radius, bestDx + step);
        int minDz = Math.max(-radius, bestDz - step);
        int maxDz = Math.min(radius, bestDz + step);
        for (int dz = minDz; dz <= maxDz; dz++) {
            for (int dx = minDx; dx <= maxDx; dx++) {
                int d2 = dx * dx + dz * dz;
                if (d2 > r2) {
                    continue;
                }
                int sample = window.decimetresOrNodata(x + dx, z + dz);
                if (!(sample == HeightTileWindow.NODATA || sample <= 0)) {
                    continue;
                }
                if ((double) d2 < best) {
                    best = d2;
                }
            }
        }
        return Math.sqrt(best);
    }

    private TileManifest fixtureCoast() throws Exception {
        // 64x64 world, tile 32: land dm=50 on left, NODATA ocean on right.
        Files.writeString(root.resolve("manifest.json"), """
            {
              "format": "uk-raster-tiles-v1",
              "tile_size": 32,
              "world": {
                "width": 64, "depth": 64, "padded_width": 64, "padded_depth": 64,
                "minecraft_min_x": -16, "minecraft_min_z": -16,
                "minecraft_max_x": 47, "minecraft_max_z": 47
              },
              "height": {"sea_level_y": 64, "path": "height", "extension": ".r16"}
            }
            """);
        Files.createDirectory(root.resolve("height"));
        for (int tz = 0; tz < 2; tz++) {
            for (int tx = 0; tx < 2; tx++) {
                ByteBuffer buffer = ByteBuffer.allocate(32 * 32 * 2).order(ByteOrder.LITTLE_ENDIAN);
                for (int lz = 0; lz < 32; lz++) {
                    for (int lx = 0; lx < 32; lx++) {
                        int wx = -16 + tx * 32 + lx;
                        // water when wx >= 8
                        if (wx >= 8) {
                            buffer.putShort(HeightTileWindow.NODATA);
                        } else {
                            buffer.putShort((short) 50);
                        }
                    }
                }
                Files.write(root.resolve("height/%03d_%03d.r16".formatted(tx, tz)), buffer.array());
            }
        }
        return TileManifest.load(root);
    }
}
