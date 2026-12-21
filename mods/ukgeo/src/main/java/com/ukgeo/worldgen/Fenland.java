package com.ukgeo.worldgen;

/**
 * Inland fenland and marsh that the DEM puts at or below sea level.
 *
 * <p>OS Terrain 50 gives drained land such as the Fens and the Broads heights at or below
 * 0 m OD. Treated as sea, those cells became open-sea floor up to {@code ukgeo.oceanDeepFloorDepth}
 * blocks deep. Fenland keeps them as shallow marsh instead: standing water at sea level only
 * 1–2 blocks deep, broken up by tussocks flush with the water surface.
 *
 * <p>Scope is deliberately narrow so rivers and lakes are untouched: callers only ask for a fen
 * surface on a cell with DEM between {@link #MIN_FEN_DM} and 0 m that is not a lake or an active
 * river claim, and {@link OpenSeaClearance} keeps anything near open sea (NODATA, missing height
 * data, or DEM below {@link #MIN_FEN_DM}) on the existing sea and intertidal rules.
 *
 * <p>Note the height layer reports every negative DEM sample as {@code NEGATIVE_BATHY}; in this
 * dataset nearly all of those are drained land between 0 and -3 m, so fen membership is decided
 * by depth, not by that state.
 */
final class Fenland {
    /** Master switch: {@code -Dukgeo.fenland=false} restores the old sea behaviour. */
    static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("ukgeo.fenland", "true"));
    /** Cells within this many blocks of represented open sea stay sea / intertidal. */
    static final int OPEN_SEA_CLEARANCE = Math.max(0, Integer.getInteger("ukgeo.fenlandOpenSeaClearance", 32));
    /** Open-sea clearance is decided once per square lattice cell of this many blocks. */
    static final int CLEARANCE_LATTICE = 8;
    /** Sample spacing (blocks) of the open-sea probe. */
    static final int CLEARANCE_STEP = 4;
    /** Deepest DEM (decimetres, -5.0 m) still treated as fen; deeper negative samples are real seabed. */
    static final int MIN_FEN_DM = -50;
    /** DEM at or below this (decimetres, -1.0 m) may hold 2 blocks of water; shallower holds 1. */
    static final int DEEP_POOL_DM = -10;
    /** Share of fen columns that rise as tussocks flush with the water surface (dry, no water above). */
    static final double TUSSOCK_SHARE = clamp01(Double.parseDouble(System.getProperty("ukgeo.fenlandTussockShare", "0.35")));
    /** Noise above {@code TUSSOCK_SHARE + DEEP_POOL_MARGIN} lets deep DEM cells hold 2 blocks; below stays 1 (shelving pool edges). */
    static final double DEEP_POOL_MARGIN = 0.2;
    private static final int COARSE_NOISE_CELL = 7;
    private static final int FINE_NOISE_CELL = 3;
    private static final double FINE_NOISE_WEIGHT = 0.35;
    /** Smoothed noise is not uniform, so shares are turned into noise cut-offs by sampling it once. */
    private static final double[] NOISE_SAMPLE = sampleNoise();
    static final double TUSSOCK_CUTOFF = quantile(TUSSOCK_SHARE);
    static final double DEEP_POOL_CUTOFF = quantile(Math.min(1.0, TUSSOCK_SHARE + DEEP_POOL_MARGIN));

    private Fenland() {
    }

    /** True when the DEM sample is fen material (0 to -5 m). Callers still exclude lakes, rivers and open sea. */
    static boolean isFenDecimetres(int decimetres) {
        return decimetres != R16HeightTileLayer.NODATA && decimetres <= 0 && decimetres >= MIN_FEN_DM;
    }

    /** Open sea for the clearance probe: no usable height data, or DEM deeper than any fen. */
    static boolean isOpenSea(R16HeightTileLayer.HeightSampleState state, int decimetres) {
        return switch (state) {
            case NODATA, OUT_OF_BOUNDS, MISSING_REGION, EMPTY_TILE -> true;
            case NEGATIVE_BATHY, VALID -> decimetres != R16HeightTileLayer.NODATA && decimetres < MIN_FEN_DM;
            case CORRUPT -> false;
        };
    }

    /**
     * Top solid block for a fen column. Water fills {@code (surfaceY, seaLevelY]}, so the result is
     * {@code seaLevelY} (tussock), {@code seaLevelY - 1} or {@code seaLevelY - 2}; never deeper.
     */
    static int surfaceY(int seaLevelY, int x, int z, int decimetres) {
        double n = marshNoise(x, z);
        if (n < TUSSOCK_CUTOFF) {
            return seaLevelY;
        }
        int depth = decimetres <= DEEP_POOL_DM && n >= DEEP_POOL_CUTOFF ? 2 : 1;
        return seaLevelY - depth;
    }

    /** Deterministic two-octave value noise in [0, 1). */
    static double marshNoise(int x, int z) {
        double coarse = valueNoise(x, z, COARSE_NOISE_CELL, 0x5F3759DFL);
        double fine = valueNoise(x, z, FINE_NOISE_CELL, 0x2545F491L);
        double n = (coarse + fine * FINE_NOISE_WEIGHT) / (1.0 + FINE_NOISE_WEIGHT);
        return Math.min(Math.nextDown(1.0), Math.max(0.0, n));
    }

    private static double valueNoise(int x, int z, int cell, long salt) {
        int cx = Math.floorDiv(x, cell);
        int cz = Math.floorDiv(z, cell);
        double fx = smooth((x - cx * cell + 0.5) / cell);
        double fz = smooth((z - cz * cell + 0.5) / cell);
        double a = lattice(cx, cz, salt);
        double b = lattice(cx + 1, cz, salt);
        double c = lattice(cx, cz + 1, salt);
        double d = lattice(cx + 1, cz + 1, salt);
        double top = a + (b - a) * fx;
        double bottom = c + (d - c) * fx;
        return top + (bottom - top) * fz;
    }

    private static double lattice(int cx, int cz, long salt) {
        long h = (cx * 0x9E3779B97F4A7C15L) ^ (cz * 0xC2B2AE3D27D4EB4FL) ^ salt;
        h ^= h >>> 33;
        h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 33;
        h *= 0xC4CEB9FE1A85EC53L;
        h ^= h >>> 33;
        return (h >>> 11) * 0x1.0p-53;
    }

    private static double smooth(double t) {
        return t * t * (3.0 - 2.0 * t);
    }

    private static double[] sampleNoise() {
        int side = 512;
        double[] v = new double[side * side];
        int i = 0;
        for (int z = 0; z < side; z++) {
            for (int x = 0; x < side; x++) {
                v[i++] = marshNoise(x * 5 - 1280, z * 5 - 1280);
            }
        }
        java.util.Arrays.sort(v);
        return v;
    }

    private static double quantile(double share) {
        if (share <= 0.0) {
            return 0.0;
        }
        if (share >= 1.0) {
            return 1.0;
        }
        return NOISE_SAMPLE[(int) Math.min(NOISE_SAMPLE.length - 1, Math.round(share * (NOISE_SAMPLE.length - 1)))];
    }

    private static double clamp01(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }

    /** Answers "is (x, z) represented open sea?" for the clearance probe. */
    @FunctionalInterface
    interface OpenSeaProbe {
        boolean isOpenSea(int x, int z);
    }

    /**
     * Per-generator memo of "no represented open sea within {@link #OPEN_SEA_CLEARANCE}", decided
     * once per {@link #CLEARANCE_LATTICE} cell so every column (and every chunk) agrees on the
     * fen/sea boundary and the probe runs once per 64 columns instead of per column.
     */
    static final class OpenSeaClearance {
        private final BoundedCache<Long, Boolean> farFromSea = new BoundedCache<>(1 << 17);

        boolean farFromOpenSea(int x, int z, OpenSeaProbe probe) {
            if (OPEN_SEA_CLEARANCE <= 0) {
                return true;
            }
            int lx = Math.floorDiv(x, CLEARANCE_LATTICE);
            int lz = Math.floorDiv(z, CLEARANCE_LATTICE);
            long key = (((long) lx) << 32) | (lz & 0xFFFFFFFFL);
            Boolean cached = farFromSea.get(key);
            if (cached != null) {
                return cached;
            }
            boolean far = probe(lx, lz, probe);
            Boolean raced = farFromSea.putIfAbsent(key, far);
            return raced != null ? raced : far;
        }

        private static boolean probe(int lx, int lz, OpenSeaProbe probe) {
            int half = CLEARANCE_LATTICE / 2;
            int cx = lx * CLEARANCE_LATTICE + half;
            int cz = lz * CLEARANCE_LATTICE + half;
            // Cover the whole lattice cell: any column in it is within OPEN_SEA_CLEARANCE of the probe disc's edge.
            int r = OPEN_SEA_CLEARANCE + half;
            long r2 = (long) r * r;
            for (int dz = -r; dz <= r; dz += CLEARANCE_STEP) {
                for (int dx = -r; dx <= r; dx += CLEARANCE_STEP) {
                    if ((long) dx * dx + (long) dz * dz > r2) {
                        continue;
                    }
                    if (probe.isOpenSea(cx + dx, cz + dz)) {
                        return false;
                    }
                }
            }
            return true;
        }
    }
}
