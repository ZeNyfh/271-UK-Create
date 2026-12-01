package com.ukgeo.worldgen;

/**
 * Pure helpers for soft woodland biome edges (testable without Minecraft).
 * Deep interior keeps woodland; near non-woodland edges demote with probability
 * rising toward the boundary ({@code unitHash < smoothstep(dist / softBlocks)}).
 */
final class WoodlandEdgeSoftener {
    /** Improved grassland — demotion fallback when no usable neighbour class. */
    static final int FALLBACK_DEMOTION_CLASS = 4;

    private static final long HASH_SALT = 0x574F4F444C414E44L; // "WOODLAND"

    private WoodlandEdgeSoftener() {
    }

    static boolean isWoodland(int vegetationClass) {
        return vegetationClass == 1 || vegetationClass == 2;
    }

    static double smoothstep(double value) {
        double t = Math.clamp(value, 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    /** Deterministic unit hash in {@code [0, 1)}. */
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
    interface ClassAt {
        int sample(int blockX, int blockZ);
    }

    @FunctionalInterface
    interface UnitHashFn {
        double hash(int blockX, int blockZ);
    }

    /**
     * Soft-fade a woodland class at {@code (blockX, blockZ)}.
     *
     * @param woodlandClass current class (expected 1 or 2)
     * @param softBlocks    fade radius in blocks; {@code <= 0} disables
     * @param cellBlocks    vegetation cell size (typically 4); ring step
     * @param vegetation    samples vegetation / effective woodland class at cells
     * @param unitHash      deterministic {@code [0,1)} hash
     * @return kept woodland class, or demoted non-woodland neighbour / grassland
     */
    static int soften(
        int woodlandClass,
        int blockX,
        int blockZ,
        int softBlocks,
        int cellBlocks,
        ClassAt vegetation,
        UnitHashFn unitHash
    ) {
        if (!isWoodland(woodlandClass) || softBlocks <= 0) {
            return woodlandClass;
        }
        Edge edge = nearestNonWoodland(blockX, blockZ, softBlocks, cellBlocks, vegetation);
        double w = smoothstep((double) edge.distBlocks / (double) softBlocks);
        if (unitHash.hash(blockX, blockZ) < w) {
            return woodlandClass;
        }
        return edge.demoteClass;
    }

    /**
     * Chebyshev distance (in blocks, stepped by {@code cellBlocks}) to nearest
     * non-woodland cell within {@code softBlocks}. Caps at {@code softBlocks} when
     * none found (deep interior).
     */
    static Edge nearestNonWoodland(int blockX, int blockZ, int softBlocks, int cellBlocks, ClassAt vegetation) {
        int cell = Math.max(1, cellBlocks);
        int maxRing = (softBlocks + cell - 1) / cell;
        for (int ring = 1; ring <= maxRing; ring++) {
            int demote = -1;
            int bestCount = 0;
            int[] counts = null;
            for (int dz = -ring; dz <= ring; dz++) {
                for (int dx = -ring; dx <= ring; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) {
                        continue;
                    }
                    int c = vegetation.sample(blockX + dx * cell, blockZ + dz * cell);
                    if (isWoodland(c) || c < 0) {
                        continue;
                    }
                    if (counts == null) {
                        counts = new int[256];
                    }
                    if (c < counts.length) {
                        int n = ++counts[c];
                        if (n > bestCount) {
                            bestCount = n;
                            demote = c;
                        }
                    } else if (demote < 0) {
                        demote = c;
                    }
                }
            }
            if (demote >= 0) {
                // Ocean / freshwater demotion looks wrong on land edges → grassland.
                if (demote == 0 || demote == 10) {
                    demote = FALLBACK_DEMOTION_CLASS;
                }
                return new Edge(ring * cell, demote);
            }
        }
        return new Edge(softBlocks, FALLBACK_DEMOTION_CLASS);
    }

    record Edge(int distBlocks, int demoteClass) {
    }
}
