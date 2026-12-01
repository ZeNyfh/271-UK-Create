package com.ukgeo.worldgen;

/**
 * Pure lateral channel / bank fillet math for river cross-sections.
 * Bowl depths deepen toward the centerline; bank rises follow a talus-style curve
 * (same idea as Dynamic Waters {@code ChannelForm.bankRise} / levee fall — original ukgeo math).
 */
final class RiverChannelForm {
    private RiverChannelForm() {
    }

    /**
     * Bowl factor from normalized lateral offset.
     * Semicircle soup-bowl: gradual deepen from edge to center (not flat floor / thin rim).
     *
     * @param lateral01 0 at centerline, 1 at channel edge
     * @return depth factor in [0,1] (1 = deepest)
     */
    static double bowlDepth01(double lateral01) {
        double s = Math.clamp(lateral01, 0.0, 1.0);
        return Math.sqrt(1.0 - s * s);
    }

    /**
     * Map edge-distance-from-bank (0 at water edge, ~radius at center) to lateral 01.
     *
     * @return 0 at center, 1 at edge
     */
    static double normalizedLateral01(double edgeDistance, double halfWidth) {
        double radius = Math.max(1.5, halfWidth + 0.5);
        double towardCenter = Math.clamp(edgeDistance / radius, 0.0, 1.0);
        return 1.0 - towardCenter;
    }

    /**
     * Rise of dry bank above the channel floor plane as distance grows outward.
     * At {@code dOut <= 0} returns 0; approaches {@code height} near {@code reach}.
     */
    static double bankRise(double dOut, double height, double reach, double talus) {
        if (dOut <= 0.0) {
            return 0.0;
        }
        double safeReach = Math.max(1.0, reach);
        double t = Math.min(1.0, dOut / safeReach);
        double safeTalus = Math.max(0.0, talus);
        double rest = Math.max(0.0, height - safeReach * safeTalus);
        return dOut * safeTalus + rest * Math.pow(t, 2.0 + Math.sqrt(safeTalus));
    }

    /**
     * Effective channel half-width, with a modest floor for steep mountain brooks.
     */
    static int effectiveHalfWidth(int halfWidth, double slope, int order) {
        int result = Math.max(1, halfWidth);
        if (slope >= 2.0 && order <= 2) {
            return Math.max(result, Math.min(2, halfWidth + 1));
        }
        return result;
    }

    /**
     * Integer channel depth from edge distance: 1 at the water edge, deeper toward center.
     */
    static int bowlDepthBlocks(double edgeDistance, double halfWidth, int maxDepth) {
        int capped = Math.max(1, maxDepth);
        double lateral = normalizedLateral01(edgeDistance, halfWidth);
        double factor = bowlDepth01(lateral);
        int depth = 1 + (int) Math.round(factor * (capped - 1));
        return Math.clamp(depth, 1, capped);
    }

    /**
     * Depth jitter disabled — kept as identity so callers stay simple.
     * (Former ±1 noise made shallow shelf rings look irregular.)
     */
    static int applyDepthJitter(int depth, int maxDepth, int x, int z, double edgeDistance, double halfWidth) {
        return Math.clamp(depth, 1, Math.max(1, maxDepth));
    }

    /** Occupancy jitter disabled — was ±0.5 edge wobble that noisy-shelved wide channels. */
    static double edgeOccupancyJitter(int x, int z) {
        return 0.0;
    }
}
