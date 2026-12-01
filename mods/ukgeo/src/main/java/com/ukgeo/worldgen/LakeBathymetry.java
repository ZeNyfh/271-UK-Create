package com.ukgeo.worldgen;

/**
 * Continuous deterministic lake-basin depth from edge distance.
 * Evaluated in world coordinates so adjacent chunks agree without
 * chunk-local averaging. No high-frequency occupancy/depth jitter.
 */
final class LakeBathymetry {
    /** Distance from shore where the basin reaches full depth (soup-bowl radius). */
    static final double BASIN_BLOCKS = 16.0;
    static final int MAX_DEPTH = 12;
    /**
     * Semicircle bowl has a vertical tangent at the rim; cap deepen-per-block from shore
     * so lake edges stay a soup-bowl, not a cliff. Ceiling: remove once MAX/BASIN ratio drops.
     */
    // ponytail: shore slope cap; upgrade = wider BASIN or shared RiverChannelForm shore ease
    private static final double SHORE_SLOPE = 1.5;

    private LakeBathymetry() {
    }

    /**
     * Depth under the lake water surface for a column {@code edgeDistance}
     * blocks inside the freshwater mask (0 at the shore).
     * Continuous semicircle soup-bowl — no shelf terrace then abrupt drop.
     */
    static int depthBlocks(double edgeDistance, int worldX, int worldZ) {
        double d = Math.max(0.0, edgeDistance);
        double towardCenter = Math.clamp(d / BASIN_BLOCKS, 0.0, 1.0);
        double lateral01 = 1.0 - towardCenter;
        double factor = RiverChannelForm.bowlDepth01(lateral01);
        int depth = 1 + (int) Math.round(factor * (MAX_DEPTH - 1));
        int shoreCap = Math.max(1, 1 + (int) Math.floor(d * SHORE_SLOPE));
        depth = Math.min(depth, shoreCap);
        // Very low-frequency ±1 variation so lakes are not identical bowls.
        depth += lowFrequencyDelta(worldX, worldZ);
        return Math.clamp(depth, 1, MAX_DEPTH);
    }

    /** Coarse value-noise delta in {-1,0,+1}; spatially coherent. */
    static int lowFrequencyDelta(int worldX, int worldZ) {
        double n = SurfaceExposureNoise.valueNoise2(worldX * 0.035, worldZ * 0.035, 0x4C414B45);
        if (n < 0.28) {
            return -1;
        }
        if (n > 0.78) {
            return 1;
        }
        return 0;
    }
}
