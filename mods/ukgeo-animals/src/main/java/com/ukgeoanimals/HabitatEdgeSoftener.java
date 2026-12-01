package com.ukgeoanimals;

/**
 * Soft habitat-mask edges: keep interior samples; near zeros accept with
 * {@code unitHash < smoothstep(dist / softBlocks)}.
 */
final class HabitatEdgeSoftener {
    private static final long HASH_SALT = 0x4841424954415400L; // "HABITAT\0"

    private HabitatEdgeSoftener() {
    }

    static double smoothstep(double value) {
        double t = Math.clamp(value, 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    static double unitHash(int x, int z) {
        long value = x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL ^ HASH_SALT;
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        value ^= value >>> 31;
        return (value >>> 11) * 0x1.0p-53;
    }

    @FunctionalInterface
    interface SampleAt {
        int sample(int blockX, int blockZ);
    }

    /**
     * @return true if habitat should remain allowed at this position
     */
    static boolean allows(int blockX, int blockZ, int softBlocks, int cellBlocks, SampleAt habitat) {
        if (softBlocks <= 0) {
            return true;
        }
        int dist = chebyshevDistToZero(blockX, blockZ, softBlocks, cellBlocks, habitat);
        double w = smoothstep((double) dist / (double) softBlocks);
        return unitHash(blockX, blockZ) < w;
    }

    static int chebyshevDistToZero(int blockX, int blockZ, int softBlocks, int cellBlocks, SampleAt habitat) {
        int cell = Math.max(1, cellBlocks);
        int maxRing = (softBlocks + cell - 1) / cell;
        for (int ring = 1; ring <= maxRing; ring++) {
            for (int dz = -ring; dz <= ring; dz++) {
                for (int dx = -ring; dx <= ring; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) {
                        continue;
                    }
                    if (habitat.sample(blockX + dx * cell, blockZ + dz * cell) <= 0) {
                        return ring * cell;
                    }
                }
            }
        }
        return softBlocks;
    }
}
