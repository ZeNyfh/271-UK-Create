package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SurfaceGeologyExposureTest {
    @Test
    void rejectedSteepGeologyFallsBackToDirtThenRock() {
        assertEquals(ChunkTerrainPlanner.SteepSubsurfaceMaterial.DIRT,
            ChunkTerrainPlanner.steepSubsurfaceMaterial(99, 100));
        assertEquals(ChunkTerrainPlanner.SteepSubsurfaceMaterial.DIRT,
            ChunkTerrainPlanner.steepSubsurfaceMaterial(97, 100));
        assertEquals(ChunkTerrainPlanner.SteepSubsurfaceMaterial.ROCK,
            ChunkTerrainPlanner.steepSubsurfaceMaterial(96, 100));
    }

    @Test
    void cliffColumnsReachDownToTheirExposedFloor() {
        // A 45-block cliff in shallow geology: the top is at y 90, the beach below the face at y 45.
        assertEquals(43, ChunkTerrainPlanner.geologyFloorY(90, 45, 12));
        // Flat ground keeps the normal depth.
        assertEquals(90 - 12, ChunkTerrainPlanner.geologyFloorY(90, 89, 12));
        assertEquals(90 - 72, ChunkTerrainPlanner.geologyFloorY(90, 89, 72));
        // A very tall face is capped.
        assertEquals(90 - ChunkTerrainPlanner.MAX_EXPOSED_GEOLOGY_DEPTH, ChunkTerrainPlanner.geologyFloorY(90, -40, 12));
        assertTrue(ChunkTerrainPlanner.isCliffColumn(90, 85));
        assertTrue(!ChunkTerrainPlanner.isCliffColumn(90, 87));
    }

    @Test
    void rockFloorIsTheLowestNearbySurface() {
        int border = 4;
        int grid = 16 + 2 * border;
        int[] surface = new int[grid * grid];
        java.util.Arrays.fill(surface, 90);
        surface[(border + 5) * grid + border + 7] = 40; // one low column two blocks east of (5, 5)
        int[] floor = ChunkTerrainPlanner.buildRockFloorY(surface, grid);
        assertEquals(40, floor[5 * 16 + 5]);
        assertEquals(40, floor[5 * 16 + 9]);
        assertEquals(90, floor[5 * 16 + 2]);
    }

    @Test
    void valueNoiseIsDeterministicAndBounded() {
        double a = SurfaceExposureNoise.valueNoise2(12.3, -4.5, 42);
        double b = SurfaceExposureNoise.valueNoise2(12.3, -4.5, 42);
        assertEquals(a, b);
        assertTrue(a >= 0.0 && a <= 1.0);
    }

    @Test
    void valueNoiseIsSpatiallyCoherentNotIndependentSpeckles() {
        double localSum = 0.0;
        double farSum = 0.0;
        int n = 200;
        for (int i = 0; i < n; i++) {
            double x = i * 3.1;
            double z = i * 1.7;
            double here = SurfaceExposureNoise.valueNoise2(x, z, 7);
            double near = SurfaceExposureNoise.valueNoise2(x + 0.15, z + 0.1, 7);
            double far = SurfaceExposureNoise.valueNoise2(x + 40.0, z - 35.0, 7);
            localSum += Math.abs(here - near);
            farSum += Math.abs(here - far);
        }
        assertTrue(localSum / n < 0.12, "localMean=" + (localSum / n));
        assertTrue(farSum / n > localSum / n * 2.0, "far=" + (farSum / n) + " local=" + (localSum / n));
    }

    @Test
    void exposureThresholdFormsPatchesNotSinglePixels() {
        int size = 64;
        boolean[][] on = new boolean[size][size];
        int seed = "minecraft:smooth_basalt".hashCode();
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                on[z][x] = SurfaceExposureNoise.allowExposure(x, z, seed);
            }
        }
        boolean[][] seen = new boolean[size][size];
        int components = 0;
        int singles = 0;
        int totalOn = 0;
        int[] dz = {-1, 1, 0, 0};
        int[] dx = {0, 0, -1, 1};
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                if (!on[z][x] || seen[z][x]) {
                    continue;
                }
                components++;
                int count = 0;
                java.util.ArrayDeque<int[]> q = new java.util.ArrayDeque<>();
                q.add(new int[] {z, x});
                seen[z][x] = true;
                while (!q.isEmpty()) {
                    int[] c = q.removeFirst();
                    count++;
                    totalOn++;
                    for (int i = 0; i < 4; i++) {
                        int nz = c[0] + dz[i];
                        int nx = c[1] + dx[i];
                        if (nz < 0 || nx < 0 || nz >= size || nx >= size || seen[nz][nx] || !on[nz][nx]) {
                            continue;
                        }
                        seen[nz][nx] = true;
                        q.add(new int[] {nz, nx});
                    }
                }
                if (count == 1) {
                    singles++;
                }
            }
        }
        assertTrue(totalOn > 0, "expected some exposure cells");
        assertTrue(singles * 2 <= components, "singles=" + singles + " components=" + components);
        assertTrue(totalOn >= components, "on=" + totalOn + " components=" + components);
    }
}
