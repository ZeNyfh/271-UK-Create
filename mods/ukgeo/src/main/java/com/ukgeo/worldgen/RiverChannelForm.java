package com.ukgeo.worldgen;

/**
 * Pure lateral channel / bank fillet math for river cross-sections.
 * Bowl depths deepen gradually from the water's edge to the thalweg without
 * vertical shoreline walls, and dry banks follow a rounded S-curve back into
 * the surrounding terrain.
 */
final class RiverChannelForm {
    private static final double SHORE_DEPTH_SLOPE = 1.25;

    private RiverChannelForm() {
    }

    /**
     * Bowl factor from normalized lateral offset.
     * Rounded bowl: horizontal tangent at the centre (0) and finite gentle
     * slope at the water's edge (1), avoiding the vertical rim wall of a
     * semicircle.
     *
     * @param lateral01 0 at centerline, 1 at channel edge
     * @return depth factor in [0,1] (1 = deepest)
     */
    static double bowlDepth01(double lateral01) {
        double s = Math.clamp(lateral01, 0.0, 1.0);
        double u = 1.0 - s;
        return u * (2.0 - u) * (0.65 + 0.35 * u);
    }

    /**
     * Map edge-distance-from-bank (0 at water edge, ~halfWidth at center) to lateral 01.
     *
     * @return 0 at center, 1 at edge
     */
    static double normalizedLateral01(double edgeDistance, double halfWidth) {
        double radius = Math.max(1.0, halfWidth);
        double towardCenter = Math.clamp(edgeDistance / radius, 0.0, 1.0);
        return 1.0 - towardCenter;
    }

    /**
     * Smooth, monotonic S-curve rise of dry bank above the water plane as
     * distance grows outward. Starts gently near the water's edge (~1 vertical
     * block per 2 horizontal blocks on gentle terrain) and blends smoothly back
     * to {@code height} at {@code reach}.
     */
    static double bankRise(double dOut, double height, double reach, double talus) {
        if (dOut <= 0.0 || height <= 0.0) {
            return 0.0;
        }
        double safeReach = Math.max(1.0, reach);
        if (dOut >= safeReach) {
            return height;
        }
        double safeTalus = Math.max(0.05, talus);
        double t = Math.clamp(dOut / safeReach, 0.0, 1.0);
        double s = t * t * (3.0 - 2.0 * t);
        double toeCap = Math.min(height, safeReach * safeTalus);
        double toe = toeCap * (0.35 * t + 0.65 * s);
        double rest = Math.max(0.0, height - toeCap);
        return Math.min(height, toe + rest * (t * s));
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
     * Integer channel depth from edge distance: 1 at the water's edge,
     * gradually deepening toward the channel centre without shoreline cliffs.
     */
    static int bowlDepthBlocks(double edgeDistance, double halfWidth, int maxDepth) {
        int capped = Math.max(1, maxDepth);
        if (edgeDistance <= 0.0 || capped == 1) {
            return 1;
        }
        double lateral = normalizedLateral01(edgeDistance, halfWidth);
        double factor = bowlDepth01(lateral);
        double bowl = 1.0 + factor * (capped - 1);
        double shoreSlope = Math.max(SHORE_DEPTH_SLOPE, (capped - 1) / Math.max(1.0, Math.max(1.0, halfWidth) - 0.5));
        double shoreLimit = 1.0 + Math.max(0.0, edgeDistance - 0.5) * shoreSlope;
        int depth = (int) Math.round(Math.min(bowl, shoreLimit));
        return Math.clamp(depth, 1, capped);
    }

    /**
     * Depth jitter disabled — kept as identity so callers stay simple.
     */
    static int applyDepthJitter(int depth, int maxDepth, int x, int z, double edgeDistance, double halfWidth) {
        return Math.clamp(depth, 1, Math.max(1, maxDepth));
    }

    /** Occupancy jitter disabled — was ±0.5 edge wobble that noisy-shelved wide channels. */
    static double edgeOccupancyJitter(int x, int z) {
        return 0.0;
    }
}
