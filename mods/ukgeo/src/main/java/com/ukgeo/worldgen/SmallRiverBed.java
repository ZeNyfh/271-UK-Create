package com.ukgeo.worldgen;

/**
 * Bed of rivers up to about 16 blocks wide, in large smooth shapes: pools and shallows along the river, a deepest line that
 * is nearer the outer bank of a bend and wanders from side to side on straight stretches.
 *
 * <p>Depths are whole blocks, 1 along every bank, and neighbouring columns differ by one at most. Patches of a depth
 * smaller than {@link #SMALLEST_PATCH} columns take the depth around them, so nothing looks like a stray bump or hole.
 *
 * <p>Everything here depends on world coordinates only, like {@link WideRiverBed}, which holds the result.
 */
final class SmallRiverBed {
    private static final int CELL = WideRiverBed.CELL;
    /** Blocks around a region that can still change a depth inside it, by {@link #limitSteps} and {@link #mergePatches}. */
    static final int BORDER = 28;
    private static final int SIZE = WideRiverBed.REGION + 2 * BORDER;
    private static final int NODES = SIZE / CELL + 1;
    /** Nodes either way over which rivers are averaged, twice: about 30 blocks up and down stream. */
    private static final int BLUR = 4;

    /** Blocks further than this from the bank are not in a small river. */
    private static final int MAX_BANK_DISTANCE = 13;
    private static final int MAX_DEPTH = 7;
    /** Its distance to the bank is averaged over this many blocks either way. */
    private static final int BANK_BLUR = 2;
    /** Depth gained per block from the bank, before pools and bends make it steeper or flatter. */
    private static final double SLOPE = 0.82;
    private static final double MAX_SLOPE = 1.05;

    /** Pools are this much deeper than the river's average, and shallows this much shallower ... */
    private static final double POOL = 1.35;
    /** ... with banks that much steeper or flatter for each block of that. */
    private static final double POOL_SLOPE = 0.2;
    /** Shallows are 2 deep in the middle. */
    private static final double SHALLOWEST = 1.9;
    /** The length of a pool or shallow is about one to two of these. */
    private static final double POOL_LENGTH = 11.0;
    private static final double POOL_CONTRAST = 1.3;
    /** How far the deepest line lies toward one bank on straight stretches, and toward the outer one in bends. */
    private static final double WANDER = 0.6;
    private static final double WANDER_LENGTH = 26.0;
    private static final double BEND = 0.7;
    /** That side is up to this much deeper and by this share steeper, the other shallower and flatter. */
    private static final double SIDE_DEPTH = 0.8;

    /** Blocks either way over which the water has its middle beside a column, and up and down the river. */
    private static final int ACROSS = 9;
    private static final int ALONG = 24;
    /** The second middle lies toward the inside of a bend. This many blocks between the two is a sharp one. */
    private static final double SHARP_BEND = 2.5;

    private static final int SMALLEST_PATCH = 7;
    private static final int STEP_PASSES = 4;
    private static final int SEED = 0x706f6f6c;

    private final int minX;
    private final int minZ;
    /** Blocks to the bank, 0 on land. */
    private final float[] bank = new float[SIZE * SIZE];
    private byte[] depth = new byte[SIZE * SIZE];

    private SmallRiverBed(int regionMinX, int regionMinZ) {
        minX = regionMinX - BORDER;
        minZ = regionMinZ - BORDER;
    }

    /**
     * @param toBankSq squared distance to land, with {@code margin} columns around the region
     * @return depth of every water column of the region if it is in a small river
     */
    static byte[] depths(WideRiverBed.Cells cells, int[] toBankSq, int margin, int regionMinX, int regionMinZ) {
        SmallRiverBed bed = new SmallRiverBed(regionMinX, regionMinZ);
        bed.shape(cells, toBankSq, margin);
        bed.limitSteps();
        for (int pass = 0; pass < 2; pass++) {
            bed.mergePatches();
            bed.limitSteps();
        }
        byte[] out = new byte[WideRiverBed.REGION * WideRiverBed.REGION];
        for (int z = 0; z < WideRiverBed.REGION; z++) {
            System.arraycopy(bed.depth, (z + BORDER) * SIZE + BORDER, out, z * WideRiverBed.REGION, WideRiverBed.REGION);
        }
        return out;
    }

    private void shape(WideRiverBed.Cells cells, int[] toBankSq, int margin) {
        int across = WideRiverBed.REGION + 2 * margin;
        boolean any = false;
        for (int k = 0; k < bank.length; k++) {
            bank[k] = (float) Math.sqrt(toBankSq[(k / SIZE + margin - BORDER) * across + k % SIZE + margin - BORDER]);
            any |= bank[k] > 0.0f && bank[k] <= MAX_BANK_DISTANCE;
        }
        if (!any) {
            return;
        }
        float[] halfWidth = widestNear(bank);
        River river = new River(cells, halfWidth);
        Middle water = new Middle(toBankSq, across, margin - BORDER);
        for (int k = 0; k < bank.length; k++) {
            if (bank[k] > MAX_BANK_DISTANCE) {
                depth[k] = MAX_DEPTH;
            } else if (bank[k] > 0.0f) {
                double here = depthAt(k % SIZE, k / SIZE, Math.max(1.5, halfWidth[k]), river, water);
                depth[k] = (byte) Math.clamp(Math.round(here), 1, MAX_DEPTH);
            }
        }
    }

    private double depthAt(int lx, int lz, double halfWidth, River river, Middle water) {
        int x = minX + lx;
        int z = minZ + lz;
        double middleX = water.x(lx, lz, ACROSS);
        double middleZ = water.z(lx, lz, ACROSS);
        double insideX = (water.x(lx, lz, ALONG) - middleX) / SHARP_BEND;
        double insideZ = (water.z(lx, lz, ALONG) - middleZ) / SHARP_BEND;
        double bend = Math.hypot(insideX, insideZ);
        double sharp = Math.max(1.0, bend);
        // From the middle of the river to this column, 1 long at the bank.
        double far = Math.max(halfWidth, Math.hypot(middleX, middleZ));
        double sideX = -middleX / far;
        double sideZ = -middleZ / far;
        double wander = 1.3 * WANDER * Math.max(0.0, 1.0 - bend);
        double side = wander * (sway(x, z, WANDER_LENGTH, 1, 2.0) * sideX + sway(x, z, WANDER_LENGTH, 2, 2.0) * sideZ)
            - BEND * (insideX * sideX + insideZ * sideZ) / sharp;
        side = Math.clamp(side, -1.0, 1.0);

        // Brooks have no room for more than a hint of all this.
        double room = Math.clamp((halfWidth - 1.5) / 3.0, 0.0, 1.0);
        double pool = POOL * room * river.pool(lx, lz);
        double deepest = Math.max(SHALLOWEST, river.depth(lx, lz) + pool + SIDE_DEPTH * room * side);
        double slope = Math.min(MAX_SLOPE, SLOPE * (1.0 + POOL_SLOPE * pool + SIDE_DEPTH * side));
        return WideRiverBed.smoothMin(1.0 + slope * (evenBankDistance(lx, lz) - 1.0), deepest, 0.8);
    }

    /** Noise from -1 to 1 that changes over {@code length} blocks, stretched so that it often reaches both ends. */
    private static double sway(int x, int z, double length, int which, double stretch) {
        double noise = 2.0 * SurfaceExposureNoise.valueNoise2(x / length, z / length, SEED + which) - 1.0;
        return Math.clamp(stretch * noise, -1.0, 1.0);
    }

    /**
     * Averaged with the columns around, so that lines of equal depth do not copy every corner of the bank. In the narrowest
     * rivers averages are low, so two blocks from the bank always count as two.
     */
    private double evenBankDistance(int lx, int lz) {
        double sum = 0.0;
        int most = BANK_BLUR + 1;
        for (int dz = -BANK_BLUR; dz <= BANK_BLUR; dz++) {
            for (int dx = -BANK_BLUR; dx <= BANK_BLUR; dx++) {
                int near = Math.clamp(lz + dz, 0, SIZE - 1) * SIZE + Math.clamp(lx + dx, 0, SIZE - 1);
                sum += bank[near] * ((most - Math.abs(dx)) * (most - Math.abs(dz)));
            }
        }
        return Math.max(sum / (most * most * most * most), Math.min(2.0, bank[lz * SIZE + lx]));
    }

    /** Lowers columns until none is more than one deeper than a neighbour. Land counts as 0, so every bank starts with 1. */
    private void limitSteps() {
        for (int pass = 0; pass < STEP_PASSES; pass++) {
            byte[] next = depth.clone();
            for (int z = 1; z < SIZE - 1; z++) {
                for (int k = z * SIZE + 1; k < z * SIZE + SIZE - 1; k++) {
                    int least = Math.min(Math.min(depth[k - 1], depth[k + 1]), Math.min(depth[k - SIZE], depth[k + SIZE]));
                    next[k] = (byte) Math.min(depth[k], least + 1);
                }
            }
            depth = next;
        }
    }

    /** Moves every small patch of one depth one block toward the depth of most columns around it. */
    private void mergePatches() {
        byte[] next = depth.clone();
        boolean[] seen = new boolean[depth.length];
        int[] patch = new int[depth.length];
        for (int start = 0; start < depth.length; start++) {
            if (depth[start] == 0 || seen[start]) {
                continue;
            }
            int size = 1;
            int deeper = 0;
            int shallower = 0;
            patch[0] = start;
            seen[start] = true;
            for (int at = 0; at < size; at++) {
                int x = patch[at] % SIZE;
                int z = patch[at] / SIZE;
                for (int nz = Math.max(0, z - 1); nz <= Math.min(SIZE - 1, z + 1); nz++) {
                    for (int nx = Math.max(0, x - 1); nx <= Math.min(SIZE - 1, x + 1); nx++) {
                        int near = nz * SIZE + nx;
                        if (depth[near] == depth[start]) {
                            if (!seen[near]) {
                                seen[near] = true;
                                patch[size++] = near;
                            }
                        } else if (depth[near] > depth[start]) {
                            deeper++;
                        } else if (depth[near] > 0) {
                            shallower++;
                        }
                    }
                }
            }
            if (size < SMALLEST_PATCH && deeper + shallower > 0) {
                for (int at = 0; at < size; at++) {
                    next[patch[at]] = (byte) Math.max(1, depth[start] + (deeper > shallower ? 1 : -1));
                }
            }
        }
        depth = next;
    }

    /** Largest distance to a bank within 4 blocks of each column: half the width of a small river. */
    private static float[] widestNear(float[] bank) {
        float[] rows = new float[bank.length];
        float[] out = new float[bank.length];
        for (int k = 0; k < bank.length; k++) {
            for (int x = Math.max(0, k % SIZE - 4); x <= Math.min(SIZE - 1, k % SIZE + 4); x++) {
                rows[k] = Math.max(rows[k], bank[k - k % SIZE + x]);
            }
        }
        for (int k = 0; k < bank.length; k++) {
            for (int z = Math.max(0, k / SIZE - 4); z <= Math.min(SIZE - 1, k / SIZE + 4); z++) {
                out[k] = Math.max(out[k], rows[z * SIZE + k % SIZE]);
            }
        }
        return out;
    }

    /** Averages along the mapped rivers, on a lattice. */
    private final class River {
        private final float[] depth = new float[NODES * NODES];
        private final float[] noise = new float[NODES * NODES];
        private final float[] spread = new float[NODES * NODES];

        River(WideRiverBed.Cells cells, float[] halfWidth) {
            int n = NODES + 4 * BLUR;
            // How many river nodes there are, and what their depth, noise and squared noise add up to.
            double[][] sums = new double[4][n * n];
            for (int k = 0; k < n * n; k++) {
                int x = minX + (k % n - 2 * BLUR) * CELL;
                int z = minZ + (k / n - 2 * BLUR) * CELL;
                if (cells.riverHalfWidth(x, z) > 0) {
                    double here = poolNoise(x, z);
                    sums[0][k] = 1.0;
                    sums[1][k] = cells.riverDepth(x, z);
                    sums[2][k] = here;
                    sums[3][k] = here * here;
                }
            }
            for (int s = 0; s < sums.length; s++) {
                sums[s] = WideRiverBed.boxSum(WideRiverBed.boxSum(sums[s], n, BLUR), n, BLUR);
            }
            for (int k = 0; k < depth.length; k++) {
                int in = (k / NODES + 2 * BLUR) * n + k % NODES + 2 * BLUR;
                int column = Math.min(SIZE - 1, k / NODES * CELL) * SIZE + Math.min(SIZE - 1, k % NODES * CELL);
                double count = sums[0][in];
                double mean = count > 0.0 ? sums[2][in] / count : 0.0;
                depth[k] = (float) (count > 0.0 ? sums[1][in] / count : WideRiverBed.depthForWidth(halfWidth[column]));
                noise[k] = (float) mean;
                spread[k] = (float) (count > 0.0 ? Math.sqrt(Math.max(0.0, sums[3][in] / count - mean * mean)) : 0.4);
            }
        }

        /** Mid-channel depth without pools and shallows. */
        double depth(int lx, int lz) {
            return interpolate(depth, lx, lz);
        }

        /** From -1 in shallows to 1 in pools. Compared with the river up and down stream, so that every stretch has both. */
        double pool(int lx, int lz) {
            double above = poolNoise(minX + lx, minZ + lz) - interpolate(noise, lx, lz);
            return Math.clamp(POOL_CONTRAST * above / Math.max(0.15, interpolate(spread, lx, lz)), -1.0, 1.0);
        }

        private static double poolNoise(int x, int z) {
            return sway(x, z, POOL_LENGTH, 3, 1.0);
        }

        private static double interpolate(float[] nodes, int lx, int lz) {
            int i = (lz / CELL) * NODES + lx / CELL;
            double fx = (lx % CELL) / (double) CELL;
            double fz = (lz % CELL) / (double) CELL;
            double north = nodes[i] + (nodes[i + 1] - nodes[i]) * fx;
            double south = nodes[i + NODES] + (nodes[i + NODES + 1] - nodes[i + NODES]) * fx;
            return north + (south - north) * fz;
        }
    }

    /** Where the middle of the water within a square lies, seen from the column in the middle of that square. */
    private static final class Middle {
        private static final int WIDE = SIZE + 2 * ALONG + 1;
        /** Water columns, and the sums of their coordinates, in the rectangle from the corner to each column. */
        private final int[] count = new int[WIDE * WIDE];
        private final int[] sumX = new int[WIDE * WIDE];
        private final int[] sumZ = new int[WIDE * WIDE];

        Middle(int[] toBankSq, int across, int inset) {
            for (int z = 1; z < WIDE; z++) {
                for (int x = 1; x < WIDE; x++) {
                    int k = z * WIDE + x;
                    int water = toBankSq[(z - 1 + inset - ALONG) * across + x - 1 + inset - ALONG] > 0 ? 1 : 0;
                    count[k] = water + count[k - 1] + count[k - WIDE] - count[k - WIDE - 1];
                    sumX[k] = water * x + sumX[k - 1] + sumX[k - WIDE] - sumX[k - WIDE - 1];
                    sumZ[k] = water * z + sumZ[k - 1] + sumZ[k - WIDE] - sumZ[k - WIDE - 1];
                }
            }
        }

        double x(int lx, int lz, int reach) {
            return within(sumX, lx, lz, reach) / (double) within(count, lx, lz, reach) - (lx + ALONG + 1);
        }

        double z(int lx, int lz, int reach) {
            return within(sumZ, lx, lz, reach) / (double) within(count, lx, lz, reach) - (lz + ALONG + 1);
        }

        private static int within(int[] sums, int lx, int lz, int reach) {
            int west = lx + ALONG - reach;
            int north = (lz + ALONG - reach) * WIDE;
            int east = lx + ALONG + reach + 1;
            int south = (lz + ALONG + reach + 1) * WIDE;
            return sums[south + east] - sums[south + west] - sums[north + east] + sums[north + west];
        }
    }
}
