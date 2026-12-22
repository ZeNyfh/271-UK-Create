package com.ukgeo.worldgen;

/**
 * Pure lateral channel / bank fillet math for river cross-sections.
 * Bowl depths deepen gradually from the water's edge to the thalweg without
 * vertical shoreline walls, and dry banks follow a rounded S-curve back into
 * the surrounding terrain.
 */
final class RiverChannelForm {
    /** Max depth increase per block from the wet rim (gentle bowl walls). */
    private static final double MAX_SHORE_DEPTH_SLOPE = 0.85;
    private static final double MIN_SHORE_DEPTH_SLOPE = 0.55;
    private static final int DEPTH_DITHER_SEED = 0xB01D7E57;
    private static final int BED_ROUGH_SEED = 0xBED20471;
    /** Sub-block edge-distance micro-jitter amplitude (~0.45–0.55 blocks). */
    private static final double EDGE_JITTER_AMP = 0.5;
    /**
     * Widest half-width the bank profile is stretched to. Wider rivers keep this
     * bank slope and a full-depth bed across the middle, so a wide river does not
     * get a proportionally wider shallow margin along each bank.
     */
    static final double BANK_PROFILE_MAX_HALF_WIDTH = 10.0;

    private RiverChannelForm() {
    }

    /**
     * Bowl factor from normalized lateral offset.
     * Raised-cosine style: shallow rim, rounded thalweg, finite gentle slope
     * at the water's edge (no vertical shoreline cliffs).
     *
     * @param lateral01 0 at centerline, 1 at channel edge
     * @return depth factor in [0,1] (1 = deepest)
     */
    static double bowlDepth01(double lateral01) {
        double s = Math.clamp(lateral01, 0.0, 1.0);
        // Raised cosine: 1 at centre, 0 at edge, finite gentle rim slope.
        double c = 0.5 * (1.0 + Math.cos(Math.PI * s));
        // Smoothstep the cosine so the mid-channel stays fuller without a sharp rim cliff.
        return c * c * (3.0 - 2.0 * c);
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
     * Half-width used for bowl shaping; expands when depth would otherwise force steep walls.
     */
    static double bowlShapingHalfWidth(double halfWidth, int maxDepth) {
        double hw = Math.max(1.0, halfWidth);
        int capped = Math.max(1, maxDepth);
        if (capped <= 1) {
            return hw;
        }
        double needed = 0.5 + (capped - 1) / MAX_SHORE_DEPTH_SLOPE;
        return Math.max(Math.min(hw, BANK_PROFILE_MAX_HALF_WIDTH), needed);
    }

    /**
     * Continuous channel depth from edge distance: 1 at the water's edge,
     * gradually deepening toward the channel centre without shoreline cliffs.
     */
    static double continuousBowlDepth(double edgeDistance, double halfWidth, int maxDepth) {
        int capped = Math.max(1, maxDepth);
        if (edgeDistance <= 0.0 || capped == 1) {
            return 1.0;
        }
        double shapeHw = bowlShapingHalfWidth(halfWidth, capped);
        double lateral = normalizedLateral01(edgeDistance, shapeHw);
        double factor = bowlDepth01(lateral);
        double bowl = 1.0 + factor * (capped - 1);
        double naturalSlope = (capped - 1) / Math.max(1.5, shapeHw - 0.5);
        double shoreSlope = Math.clamp(naturalSlope, MIN_SHORE_DEPTH_SLOPE, MAX_SHORE_DEPTH_SLOPE);
        double shoreLimit = 1.0 + Math.max(0.0, edgeDistance - 0.5) * shoreSlope;
        return Math.clamp(Math.min(bowl, shoreLimit), 1.0, capped);
    }

    /**
     * Vanilla-like bed bumps: low-freq undulation + fine grain, stronger toward thalweg.
     * Applied after the continuous bowl so wet-rim columns stay depth 1.
     */
    static double bedRoughnessDelta(double edgeDistance, double halfWidth, int maxDepth, int x, int z) {
        int capped = Math.max(1, maxDepth);
        if (edgeDistance <= 0.5 || capped <= 1) {
            return 0.0;
        }
        double profileHw = Math.min(Math.max(1.0, halfWidth), BANK_PROFILE_MAX_HALF_WIDTH);
        double towardCenter = Math.clamp(edgeDistance / profileHw, 0.0, 1.0);
        // Stronger in channel centre (vanilla bed roughness lives on the valley floor).
        double amp = towardCenter * Math.min(2.0, 0.55 + 0.35 * (capped - 1));
        double undulation = SurfaceExposureNoise.valueNoise2(x / 13.0, z / 13.0, BED_ROUGH_SEED) - 0.5;
        double fine = SurfaceExposureNoise.valueNoise2(x / 5.5, z / 5.5, BED_ROUGH_SEED ^ 0x51A7E) - 0.5;
        // Bias slightly deeper on average so rivers don't shoal into flats.
        return amp * (1.15 * undulation + 0.55 * fine - 0.08);
    }

    /**
     * Integer channel depth with world-stable sub-block edge-distance jitter so
     * iso-distance depth bands break into irregular edges without terrace steps,
     * plus bed-roughness noise for a bumpy valley floor (vanilla-like, not a smooth trough).
     * True wet-rim columns ({@code edgeDistance <= 0.5}) stay at depth 1.
     */
    static int bowlDepthBlocks(double edgeDistance, double halfWidth, int maxDepth, int x, int z) {
        int capped = Math.max(1, maxDepth);
        if (edgeDistance <= 0.0 || capped == 1) {
            return 1;
        }
        // Wet rim: never deepen via positive edge jitter into depth 2.
        if (edgeDistance <= 0.5) {
            return 1;
        }
        double jitter = (unitHash01(x, z) - 0.5) * EDGE_JITTER_AMP;
        double jitteredEdge = Math.max(0.0, edgeDistance + jitter);
        int base = Math.clamp(
            (int) Math.round(continuousBowlDepth(jitteredEdge, halfWidth, capped)),
            1,
            capped
        );
        double rough = bedRoughnessDelta(edgeDistance, halfWidth, capped, x, z);
        return Math.clamp((int) Math.round(base + rough), 1, capped);
    }

    /**
     * Thin wrapper: round continuous depth. Contour-breaking lives in
     * {@link #bowlDepthBlocks} via edge-distance micro-jitter (not fractional dither).
     */
    static int applyDepthJitter(double continuousDepth, int maxDepth, int x, int z) {
        int capped = Math.max(1, maxDepth);
        return Math.clamp((int) Math.round(Math.clamp(continuousDepth, 1.0, capped)), 1, capped);
    }

    private static double unitHash01(int x, int z) {
        int h = x * 374761393 + z * 668265263 ^ DEPTH_DITHER_SEED;
        h = (h ^ (h >>> 13)) * 1274126177;
        return ((h >>> 1) & 0x7fffffff) / (double) 0x7fffffff;
    }

    /** Occupancy jitter disabled — was ±0.5 edge wobble that noisy-shelved wide channels. */
    static double edgeOccupancyJitter(int x, int z) {
        return 0.0;
    }
}
