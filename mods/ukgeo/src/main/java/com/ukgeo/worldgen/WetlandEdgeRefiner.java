package com.ukgeo.worldgen;

/**
 * Organic wetland biome edges (testable without Minecraft).
 * Biome classes come from the 32-block {@code biome_regions} layer, so wetland borders such as the
 * Lincolnshire coastal marsh against arable show as a regular 32-block staircase. Near a wetland
 * border this warps the lookup point with smooth noise (up to about {@link #WARP_BLOCKS} blocks) and
 * keeps wetland where the cone-weighted wetland share of land region samples within
 * {@link #RADIUS} blocks is at least one half. Each wetland area keeps its outline; only its edge
 * becomes a natural curve. Water samples are left out of the share, so coasts and lakes stay where the
 * height data puts them. Away from wetland borders the class is unchanged.
 */
final class WetlandEdgeRefiner {
    static final int WETLAND = 8;
    static final boolean ENABLED =
        !"false".equalsIgnoreCase(System.getProperty("ukgeo.wetlandEdgeSmooth", "true"));
    static final int RADIUS = 24;
    static final int STEP = 8;
    static final double WARP_BLOCKS = 28.0;
    private static final double WARP_FINE_BLOCKS = 10.0;
    private static final int WARP_CELL = 96;
    private static final int WARP_FINE_CELL = 37;
    private static final int REGION_CELL = 32;
    /** Region cells the warped cone can reach: warp + radius, rounded up to whole cells. */
    private static final int REACH =
        (int) Math.ceil((WARP_BLOCKS + WARP_FINE_BLOCKS + RADIUS + STEP) / REGION_CELL) * REGION_CELL;

    private WetlandEdgeRefiner() {
    }

    @FunctionalInterface
    interface ClassAt {
        int sample(int blockX, int blockZ);
    }

    private static boolean isDryLandClass(int c) {
        return c > 0 && c < 256 && c != WETLAND && c != 10;
    }

    /**
     * @param smoothedClass class from the smoothed biome-region vote
     * @param region biome-region class at a block (-1 outside data)
     */
    static int refine(int smoothedClass, int blockX, int blockZ, ClassAt region) {
        if (smoothedClass <= 0 || smoothedClass == 10 || smoothedClass >= 256) {
            return smoothedClass;
        }
        // Region cells the warped cone can reach: an edge needs wetland and dry land among them.
        boolean anyWet = false;
        boolean anyDry = false;
        for (int dz = -REACH; dz <= REACH && !(anyWet && anyDry); dz += REGION_CELL) {
            for (int dx = -REACH; dx <= REACH; dx += REGION_CELL) {
                int c = region.sample(blockX + dx, blockZ + dz);
                if (c == WETLAND) {
                    anyWet = true;
                } else if (isDryLandClass(c)) {
                    anyDry = true;
                }
            }
        }
        if (!anyWet || !anyDry) {
            return smoothedClass;
        }
        int wx = blockX + (int) Math.round(WARP_BLOCKS * noise(blockX, blockZ, WARP_CELL, 1)
            + WARP_FINE_BLOCKS * noise(blockX, blockZ, WARP_FINE_CELL, 3));
        int wz = blockZ + (int) Math.round(WARP_BLOCKS * noise(blockX, blockZ, WARP_CELL, 2)
            + WARP_FINE_BLOCKS * noise(blockX, blockZ, WARP_FINE_CELL, 4));
        double wet = 0.0;
        double land = 0.0;
        double[] dryWeight = null;
        int bestDry = -1;
        for (int dz = -RADIUS; dz <= RADIUS; dz += STEP) {
            for (int dx = -RADIUS; dx <= RADIUS; dx += STEP) {
                double w = 1.0 - Math.sqrt((double) dx * dx + (double) dz * dz) / (RADIUS + STEP);
                if (w <= 0.0) {
                    continue;
                }
                int c = region.sample(wx + dx, wz + dz);
                if (c == WETLAND) {
                    wet += w;
                    land += w;
                } else if (isDryLandClass(c)) {
                    land += w;
                    if (dryWeight == null) {
                        dryWeight = new double[256];
                    }
                    dryWeight[c] += w;
                    if (bestDry < 0 || dryWeight[c] > dryWeight[bestDry]) {
                        bestDry = c;
                    }
                }
            }
        }
        if (land <= 0.0) {
            return smoothedClass;
        }
        if (wet * 2.0 >= land) {
            return WETLAND;
        }
        if (smoothedClass != WETLAND) {
            return smoothedClass;
        }
        return bestDry >= 0 ? bestDry : smoothedClass;
    }

    /** Smooth value noise in [-1, 1]. */
    static double noise(int x, int z, int cell, int salt) {
        double fx = (double) x / cell;
        double fz = (double) z / cell;
        int ix = (int) Math.floor(fx);
        int iz = (int) Math.floor(fz);
        double tx = fx - ix;
        double tz = fz - iz;
        tx = tx * tx * (3.0 - 2.0 * tx);
        tz = tz * tz * (3.0 - 2.0 * tz);
        double a = lerp(tx, hash(ix, iz, salt), hash(ix + 1, iz, salt));
        double b = lerp(tx, hash(ix, iz + 1, salt), hash(ix + 1, iz + 1, salt));
        return lerp(tz, a, b) * 2.0 - 1.0;
    }

    private static double lerp(double t, double a, double b) {
        return a + (b - a) * t;
    }

    private static double hash(int x, int z, int salt) {
        long v = x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL ^ (salt + 0x5745544CL) * 0x165667B19E3779F9L;
        v ^= v >>> 30;
        v *= 0xBF58476D1CE4E5B9L;
        v ^= v >>> 27;
        v *= 0x94D049BB133111EBL;
        v ^= v >>> 31;
        return (v >>> 11) * 0x1.0p-53;
    }
}
