package com.ukgeo.worldgen;

/**
 * Variable-width sand beaches around every kind of surface water.
 *
 * <p>Inputs are pure functions of world position (distance to the nearest water cell, the class of
 * that water body, its surface elevation and a local size factor, all from
 * {@link UkGeoChunkGenerator.CombinedWaterField}), plus the column's surface height. Widths come from
 * coherent world-coordinate value noise, so neighbouring chunks and LOD samples agree without seams.
 * Kept free of Minecraft types so the rules can be unit tested without bootstrapping the game.
 */
final class ShoreBeach {
    static final byte BODY_NONE = 0;
    static final byte BODY_OPEN_COAST = 1;
    static final byte BODY_ESTUARY = 2;
    static final byte BODY_LARGE_LAKE = 3;
    static final byte BODY_SMALL_POND = 4;
    static final byte BODY_RIVERBANK = 5;

    static final int MAX_WIDTH = 8;
    /** Water-edge cells with this many beach/water neighbours are wedges between channels, not strips. */
    private static final int WEDGE_SUPPORT = 6;
    /** Longest run of non-beach columns (the column itself included) closed between two beach anchors. */
    static final int CLOSE_GAP = 3;
    /** Neighbourhood needed around a column by gap closing and thin-strip removal. */
    static final int NEIGHBOURHOOD = CLOSE_GAP;
    /** Distance beyond which no column can be beach sand or a beach anchor for its neighbours. */
    static final int WATER_REACH = MAX_WIDTH + CLOSE_GAP + NEIGHBOURHOOD;
    static final float NO_WATER = 32.0f;
    static final int MIN_RISE = -1;

    static final byte STATE_NONE = 0;
    static final byte STATE_NEAR = 1;
    static final byte STATE_BEACH = 2;
    static final byte STATE_WATER = 3;

    private static final int[][] AXES = {{1, 0}, {0, 1}, {1, 1}, {1, -1}};
    private static final int[][] NEIGHBOURS_8 = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    private static final int WIDTH_SEED = 0x5EA5A4D1;
    private static final int DEPTH_SEED = 0x51D7DE9;

    private ShoreBeach() {
    }

    /** Per-column beach inputs addressed by world coordinates. */
    interface Cells {
        /** {@link #STATE_WATER}, {@link #STATE_BEACH}, {@link #STATE_NEAR} or {@link #STATE_NONE}. */
        byte state(int x, int z);

        float dist(int x, int z);

        /** Water-body class used for gap closing (must match between anchors and the cell). */
        byte body(int x, int z);
    }

    static int minWidth(byte body) {
        return switch (body) {
            case BODY_OPEN_COAST, BODY_ESTUARY, BODY_LARGE_LAKE -> 3;
            case BODY_SMALL_POND, BODY_RIVERBANK -> 0;
            default -> 0;
        };
    }

    static int maxWidth(byte body) {
        return switch (body) {
            case BODY_OPEN_COAST, BODY_ESTUARY -> 8;
            case BODY_LARGE_LAKE -> 7;
            case BODY_RIVERBANK -> 5;
            case BODY_SMALL_POND -> 2;
            default -> 0;
        };
    }

    /** Beach width in blocks for the water body nearest (x, z); always within [minWidth, maxWidth]. */
    static double width(byte body, float scale, int x, int z) {
        int lo = minWidth(body);
        int hi = maxWidth(body);
        double t = Math.clamp(0.85 * shapeNoise(x, z, body) + 0.15 * scale, 0.0, 1.0);
        return lo + (hi - lo) * t;
    }

    /** Low-frequency world-coordinate noise in [0, 1], stretched so the full width range is used. */
    static double shapeNoise(int x, int z, byte body) {
        int seed = WIDTH_SEED + body * 0x9E3779B1;
        double n = 0.65 * SurfaceExposureNoise.valueNoise2(x / 33.0, z / 33.0, seed)
            + 0.35 * SurfaceExposureNoise.valueNoise2(x / 12.0, z / 12.0, seed ^ 0x2F6B1C3D);
        return Math.clamp((n - 0.5) * 2.2 + 0.5, 0.0, 1.0);
    }

    /** Highest surface (relative to the water level) a beach column may have at distance d. */
    static int maxRise(double d) {
        return Math.min(3, 2 + (int) (d / 5.0));
    }

    /** Sand thickness on beach columns: 2..4 blocks, varying slowly with world position. */
    static int sandDepth(int x, int z) {
        return 2 + (int) (SurfaceExposureNoise.valueNoise2(x / 23.0, z / 23.0, DEPTH_SEED) * 2.999);
    }

    /** Base classification of one cell before gap closing and thin-strip removal. */
    static byte baseState(byte body, float dist, float scale, int rise, int x, int z) {
        if (dist < 0.5f) {
            return STATE_WATER;
        }
        if (body == BODY_NONE || dist > MAX_WIDTH + CLOSE_GAP + 0.5f || rise < MIN_RISE) {
            return STATE_NONE;
        }
        int riseLimit = maxRise(dist);
        if (rise > riseLimit + 1 || dist > maxWidth(body) + CLOSE_GAP) {
            return STATE_NONE;
        }
        if (dist <= minWidth(body) + 0.25f && rise <= riseLimit) {
            return STATE_BEACH;
        }
        double w = width(body, scale, x, z);
        if (dist <= w + 0.25 && rise <= riseLimit) {
            return STATE_BEACH;
        }
        if (dist <= w + CLOSE_GAP) {
            return STATE_NEAR;
        }
        return STATE_NONE;
    }

    /** Final decision for the column at (x, z); steep columns (cliffs, rocky slopes) never get sand. */
    static boolean isSand(int x, int z, Cells cells, boolean steep) {
        if (steep) {
            return false;
        }
        byte own = cells.state(x, z);
        if (own == STATE_BEACH) {
            return !isThinStrip(x, z, cells);
        }
        return own == STATE_NEAR && closesGap(x, z, cells);
    }

    private static boolean isThinStrip(int x, int z, Cells cells) {
        float d = cells.dist(x, z);
        int support = 0;
        boolean inward = false;
        for (int[] n : NEIGHBOURS_8) {
            byte s = cells.state(x + n[0], z + n[1]);
            if (s == STATE_BEACH || s == STATE_WATER) {
                support++;
            }
            if (s == STATE_BEACH && cells.dist(x + n[0], z + n[1]) > d + 0.5f) {
                inward = true;
            }
        }
        return support < 3 || (d < 1.5f && !inward && support < WEDGE_SUPPORT);
    }

    private static boolean closesGap(int x, int z, Cells cells) {
        byte ownBody = cells.body(x, z);
        if (ownBody == BODY_NONE) {
            return false;
        }
        for (int[] a : AXES) {
            int forward = anchorStep(x, z, a[0], a[1], cells);
            if (forward == 0) {
                continue;
            }
            int backward = anchorStep(x, z, -a[0], -a[1], cells);
            if (backward == 0 || forward + backward > CLOSE_GAP + 1) {
                continue;
            }
            int fx = x + a[0] * forward;
            int fz = z + a[1] * forward;
            int bx = x - a[0] * backward;
            int bz = z - a[1] * backward;
            if (cells.body(fx, fz) != ownBody || cells.body(bx, bz) != ownBody) {
                continue;
            }
            boolean beachAnchor = cells.state(fx, fz) == STATE_BEACH || cells.state(bx, bz) == STATE_BEACH;
            if (beachAnchor) {
                return true;
            }
        }
        return false;
    }

    private static int anchorStep(int x, int z, int dx, int dz, Cells cells) {
        for (int step = 1; step <= CLOSE_GAP; step++) {
            byte s = cells.state(x + dx * step, z + dz * step);
            if (s == STATE_BEACH || s == STATE_WATER) {
                return step;
            }
        }
        return 0;
    }

    /**
     * Plan one chunk. Inputs cover the chunk plus {@code border} cells on every side (row-major,
     * {@code size = 16 + 2 * border}, origin at chunkMin - border); {@code border >= NEIGHBOURHOOD}.
     * Writes the sand depth (0 = no beach) of every chunk column into {@code outDepth}.
     */
    static void planChunk(
        int chunkMinX,
        int chunkMinZ,
        int border,
        float[] dist,
        byte[] body,
        short[] waterY,
        byte[] scalePct,
        int[] surface,
        boolean[] steep,
        byte[] stateScratch,
        int[] outDepth
    ) {
        int size = 16 + 2 * border;
        int originX = chunkMinX - border;
        int originZ = chunkMinZ - border;
        boolean any = false;
        for (int gz = 0; gz < size; gz++) {
            for (int gx = 0; gx < size; gx++) {
                int i = gz * size + gx;
                byte state = baseState(body[i], dist[i], scalePct[i] / 100.0f, surface[i] - waterY[i], originX + gx, originZ + gz);
                stateScratch[i] = state;
                any |= state == STATE_BEACH;
            }
        }
        if (!any) {
            java.util.Arrays.fill(outDepth, 0, 256, 0);
            return;
        }
        Cells cells = new Cells() {
            @Override
            public byte state(int x, int z) {
                return stateScratch[(z - originZ) * size + (x - originX)];
            }

            @Override
            public float dist(int x, int z) {
                return dist[(z - originZ) * size + (x - originX)];
            }

            @Override
            public byte body(int x, int z) {
                return body[(z - originZ) * size + (x - originX)];
            }
        };
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int x = chunkMinX + lx;
                int z = chunkMinZ + lz;
                outDepth[lz * 16 + lx] = isSand(x, z, cells, steep[lz * 16 + lx]) ? sandDepth(x, z) : 0;
            }
        }
    }
}
