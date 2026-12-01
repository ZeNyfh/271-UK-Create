package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class WoodlandEdgeSoftenerTest {
    private static final int BROADLEAF = 1;
    private static final int IMPROVED = 4;
    private static final int CELL = 4;
    private static final int SOFT = 48;

    @Test
    void smoothstepEndpointsAndMid() {
        assertEquals(0.0, WoodlandEdgeSoftener.smoothstep(0.0), 1e-12);
        assertEquals(1.0, WoodlandEdgeSoftener.smoothstep(1.0), 1e-12);
        assertEquals(0.0, WoodlandEdgeSoftener.smoothstep(-1.0), 1e-12);
        assertEquals(1.0, WoodlandEdgeSoftener.smoothstep(2.0), 1e-12);
        assertEquals(0.5, WoodlandEdgeSoftener.smoothstep(0.5), 1e-12);
    }

    @Test
    void unitHashIsStableAndInUnitInterval() {
        double a = WoodlandEdgeSoftener.unitHash(12, -34);
        double b = WoodlandEdgeSoftener.unitHash(12, -34);
        assertEquals(a, b);
        assertTrue(a >= 0.0 && a < 1.0);
        assertNotEquals(a, WoodlandEdgeSoftener.unitHash(13, -34));
    }

    @Test
    void deepInteriorAlwaysKeepsWoodland() {
        // 64x64 cell grid of woodland; soft radius can't reach the edge from center.
        int[][] grid = filled(64, 64, BROADLEAF);
        WoodlandEdgeSoftener.ClassAt sample = gridSampler(grid, CELL);
        int cx = 32 * CELL;
        int cz = 32 * CELL;
        for (int i = 0; i < 64; i++) {
            int x = cx + (i % 8);
            int z = cz + (i / 8);
            assertEquals(
                BROADLEAF,
                WoodlandEdgeSoftener.soften(BROADLEAF, x, z, SOFT, CELL, sample, WoodlandEdgeSoftener::unitHash),
                "interior must keep woodland"
            );
        }
    }

    @Test
    void edgeSometimesDemotesToNeighbourGrassland() {
        // Woodland blob with grassland outside; sample on the woodland edge cell.
        int[][] grid = filled(32, 32, IMPROVED);
        for (int z = 8; z < 24; z++) {
            for (int x = 8; x < 24; x++) {
                grid[z][x] = BROADLEAF;
            }
        }
        WoodlandEdgeSoftener.ClassAt sample = gridSampler(grid, CELL);
        int edgeX = 8 * CELL; // left edge of woodland
        int edgeZ = 16 * CELL;

        int kept = 0;
        int demoted = 0;
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                int resolved = WoodlandEdgeSoftener.soften(
                    BROADLEAF, edgeX + dx, edgeZ + dz, SOFT, CELL, sample, WoodlandEdgeSoftener::unitHash
                );
                if (resolved == BROADLEAF) {
                    kept++;
                } else {
                    demoted++;
                    assertEquals(IMPROVED, resolved, "demote to dominant neighbour");
                }
            }
        }
        assertTrue(demoted > 0, "edge must demote some samples");
        assertTrue(kept > 0, "edge must keep some samples (soft fade, not hard cut)");
    }

    @Test
    void softBlocksZeroDisablesFade() {
        int[][] grid = filled(8, 8, IMPROVED);
        grid[1][1] = BROADLEAF;
        WoodlandEdgeSoftener.ClassAt sample = gridSampler(grid, CELL);
        assertEquals(
            BROADLEAF,
            WoodlandEdgeSoftener.soften(BROADLEAF, CELL, CELL, 0, CELL, sample, (x, z) -> 0.99)
        );
    }

    private static int[][] filled(int w, int h, int value) {
        int[][] grid = new int[h][w];
        for (int z = 0; z < h; z++) {
            for (int x = 0; x < w; x++) {
                grid[z][x] = value;
            }
        }
        return grid;
    }

    private static WoodlandEdgeSoftener.ClassAt gridSampler(int[][] grid, int cellBlocks) {
        int h = grid.length;
        int w = grid[0].length;
        return (blockX, blockZ) -> {
            int cx = Math.floorDiv(blockX, cellBlocks);
            int cz = Math.floorDiv(blockZ, cellBlocks);
            if (cx < 0 || cz < 0 || cx >= w || cz >= h) {
                return IMPROVED;
            }
            return grid[cz][cx];
        };
    }
}
