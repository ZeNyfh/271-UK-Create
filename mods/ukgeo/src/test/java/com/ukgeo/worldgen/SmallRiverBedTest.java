package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import org.junit.jupiter.api.Test;

class SmallRiverBedTest {
    private static final int REGION = WideRiverBed.REGION;

    /** Where a river lies: blocks from its middle line. */
    private interface Line {
        double distance(int x, int z);
    }

    private static WideRiverBed.Cells cells(Line line, int halfWidth) {
        return new WideRiverBed.Cells() {
            @Override
            public boolean wet(int x, int z) {
                return line.distance(x, z) <= halfWidth;
            }

            @Override
            public boolean sea(int x, int z) {
                return false;
            }

            @Override
            public boolean shapesSeaFloor(int x, int z) {
                return true;
            }

            @Override
            public int riverHalfWidth(int x, int z) {
                return wet(x, z) ? halfWidth : 0;
            }

            @Override
            public int riverDepth(int x, int z) {
                return 3;
            }
        };
    }

    /** A river through the middle of a region, {@code slant} blocks sideways for each block down. */
    private static Line straight(double slant) {
        return (x, z) -> Math.abs(x - 128 - Math.round(slant * (z - 128))) / Math.hypot(1.0, slant);
    }

    static WideRiverBed.Region river(double slant, int halfWidth) {
        return WideRiverBed.build(cells(straight(slant), halfWidth), 0, 0, 48);
    }

    private static int[][] depths(WideRiverBed.Cells cells, int minX, int minZ) {
        int margin = 128;
        int n = REGION + 2 * margin;
        int[] toBankSq = new int[n * n];
        for (int k = 0; k < toBankSq.length; k++) {
            toBankSq[k] = cells.wet(minX - margin + k % n, minZ - margin + k / n) ? HeightTileWindow.INF_DIST_SQ : 0;
        }
        HeightTileWindow.squaredDistances(toBankSq, n, n);
        byte[] flat = SmallRiverBed.depths(cells, toBankSq, margin, minX, minZ);
        int[][] rows = new int[REGION][REGION];
        for (int k = 0; k < flat.length; k++) {
            rows[k / REGION][k % REGION] = flat[k];
        }
        return rows;
    }

    /** Columns of one depth touching each other, corners included. */
    private static int patchSize(int[][] depths, int x, int z) {
        boolean[][] seen = new boolean[REGION][REGION];
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        queue.add(new int[]{x, z});
        seen[z][x] = true;
        int size = 0;
        while (!queue.isEmpty() && size < 50) {
            int[] at = queue.remove();
            size++;
            for (int nz = Math.max(0, at[1] - 1); nz <= Math.min(REGION - 1, at[1] + 1); nz++) {
                for (int nx = Math.max(0, at[0] - 1); nx <= Math.min(REGION - 1, at[0] + 1); nx++) {
                    if (!seen[nz][nx] && depths[nz][nx] == depths[z][x]) {
                        seen[nz][nx] = true;
                        queue.add(new int[]{nx, nz});
                    }
                }
            }
        }
        return size;
    }

    @Test
    void depthChangesOneBlockAtATimeInLargePatches() {
        for (int halfWidth : new int[]{1, 2, 4, 6, 8}) {
            for (double slant : new double[]{0.0, 0.3, 0.7}) {
                int[][] depths = depths(cells(straight(slant), halfWidth), 0, 0);
                for (int z = 1; z < REGION - 1; z++) {
                    for (int x = 1; x < REGION - 1; x++) {
                        String where = "half-width " + halfWidth + ", slant " + slant + " at " + x + " " + z;
                        assertEquals(straight(slant).distance(x, z) <= halfWidth, depths[z][x] > 0, where);
                        // Land is 0, so this also makes every bank 1 deep.
                        assertTrue(Math.abs(depths[z][x] - depths[z][x + 1]) <= 1, where);
                        assertTrue(Math.abs(depths[z][x] - depths[z + 1][x]) <= 1, where);
                        boolean inside = x > 8 && z > 8 && x < REGION - 8 && z < REGION - 8;
                        assertTrue(depths[z][x] == 0 || !inside || patchSize(depths, x, z) >= 4, "scrap in " + where);
                    }
                }
            }
        }
    }

    /** Mid-channel depth of every row of a river running north to south. */
    private static int[] middle(int halfWidth, int regionZ) {
        int[][] depths = depths(cells(straight(0.0), halfWidth), 0, regionZ * REGION);
        return java.util.Arrays.stream(depths).mapToInt(row -> java.util.Arrays.stream(row).max().orElseThrow()).toArray();
    }

    @Test
    void poolsAndShallowsTakeTurns() {
        int varied = 0;
        int windows = 0;
        double sum = 0.0;
        for (int regionZ = 0; regionZ < 6; regionZ++) {
            int[] depth = middle(5, regionZ);
            sum += java.util.Arrays.stream(depth).average().orElseThrow();
            for (int from = 0; from + 64 <= REGION; from += 16) {
                java.util.IntSummaryStatistics stretch = java.util.Arrays.stream(depth, from, from + 64).summaryStatistics();
                assertTrue(stretch.getMin() >= 2 && stretch.getMax() <= 5, stretch.toString());
                varied += stretch.getMax() - stretch.getMin() >= 2 ? 1 : 0;
                windows++;
            }
        }
        assertTrue(varied >= 0.75 * windows, varied + " of " + windows + " stretches of 64 blocks have a pool and a shallow");
        assertEquals(3.0, sum / 6.0, 0.5, "mapped depth");
    }

    @Test
    void outerBankOfABendIsDeeper() {
        double[] outerAndInner = new double[2];
        for (int radius : new int[]{24, 36, 48}) {
            int[][] depths = depths(cells((x, z) -> Math.abs(Math.hypot(x - 128, z - 128) - radius), 5), 0, 0);
            int[] sum = new int[2];
            int[] count = new int[2];
            for (int z = 0; z < REGION; z++) {
                for (int x = 0; x < REGION; x++) {
                    double beyond = Math.hypot(x - 128, z - 128) - radius;
                    if (Math.abs(beyond) >= 1.5 && Math.abs(beyond) <= 4.0) {
                        sum[beyond > 0.0 ? 0 : 1] += depths[z][x];
                        count[beyond > 0.0 ? 0 : 1]++;
                    }
                }
            }
            outerAndInner[0] += (double) sum[0] / count[0];
            outerAndInner[1] += (double) sum[1] / count[1];
        }
        assertTrue(outerAndInner[0] > outerAndInner[1] + 3 * 0.2, java.util.Arrays.toString(outerAndInner));
    }

    @Test
    void everyRegionSeesTheSameBed() {
        for (int halfWidth : new int[]{3, 6}) {
            WideRiverBed.Cells river = cells(straight(0.4), halfWidth);
            int[][] depths = depths(river, 0, 0);
            int[][] shifted = depths(river, 60, 128);
            for (int z = 128; z < REGION; z++) {
                for (int x = 60; x < REGION; x++) {
                    assertEquals(depths[z][x], shifted[z - 128][x - 60], "half-width " + halfWidth + " at " + x + " " + z);
                }
            }
        }
    }
}
