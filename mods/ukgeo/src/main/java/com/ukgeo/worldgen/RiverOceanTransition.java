package com.ukgeo.worldgen;

/**
 * River corridor → ocean mouth geometry: shared bed/floor profile, estuary flare,
 * and waterfall-preserving blend spans. Inland channels keep their bowl; only the
 * ocean-connected approach is reshaped.
 */
final class RiverOceanTransition {
    /** Default along-channel blend length when the river is already near sea level. */
    static final double DEFAULT_BLEND_RADIUS = 24.0;
    /** Short blend for true inland drops (waterfalls / steep mountain outlets). */
    static final double WATERFALL_BLEND_RADIUS = 3.0;
    /** Elevation gap (blocks) above which the short waterfall span is used. */
    static final int WATERFALL_ELEV_GAP = 8;
    /** How far estuary weight propagates from the river/ocean interface into open ocean. */
    static final double ESTUARY_INTO_OCEAN_RADIUS = 12.0;
    /** Shallowest estuary floor next to dry land (matches the shallow coastal shelf). */
    static final int MOUTH_SHELF_DEPTH = 2;
    /**
     * Depth gained per block away from dry land across a river mouth. River and estuary
     * columns share it, so where a river runs beside deep tidal water (the Thames through
     * London has no height data mid-channel) the bank slopes into the deep water instead
     * of forming a flat shallow shelf.
     */
    static final double SHORE_SLOPE_PER_BLOCK = 0.6;

    private RiverOceanTransition() {
    }

    /**
     * Along-channel span for sea-level / bed blending. Large elevation jumps keep a
     * short span so inland waterfalls survive; near-sea mouths get a longer estuary.
     */
    static double mouthBlendSpan(int waterY, int seaLevelY, int halfWidth) {
        int elevGap = Math.abs(waterY - seaLevelY);
        if (elevGap > WATERFALL_ELEV_GAP) {
            return WATERFALL_BLEND_RADIUS;
        }
        double widthSpan = Math.max(DEFAULT_BLEND_RADIUS, 12.0 + Math.max(1, halfWidth) * 3.0);
        // Slightly longer when already close to sea level (true tidal mouths).
        double nearSeaBoost = (WATERFALL_ELEV_GAP - elevGap) * 0.75;
        return Math.min(40.0, widthSpan + nearSeaBoost);
    }

    /** River level this many blocks along the water from the sea: comes down to sea level over {@link #mouthBlendSpan}. */
    static int levelTowardSea(int waterY, int seaLevelY, double blocks) {
        double span = mouthBlendSpan(waterY, seaLevelY, 4);
        double u = Math.clamp((blocks - 1.5) / Math.max(1.0, span - 1.5), 0.0, 1.0);
        return Math.round((float) (seaLevelY + (waterY - seaLevelY) * (u * u * (3.0 - 2.0 * u))));
    }

    /**
     * Most blocks a river's water drops to be level with the tide: 3 in tidal water, and one from 8 blocks up a side stream.
     * The banks keep their ground, at about the older level, so this is also how far they stand above the water. Water more
     * than 3 above the sea belongs to steep side streams and rivers running downhill, which keep the rest of their slope.
     */
    static int maxTidalDrop(double blocks) {
        return 1 + Math.max(0, 2 - (int) (blocks / 4.0));
    }

    /** 1 at the ocean interface, 0 at/beyond {@code span}. */
    static float oceanMouthWeight(double oceanBlocks, double span) {
        if (span <= 0.0 || oceanBlocks <= 0.0) {
            return oceanBlocks <= 0.0 ? 1.0f : 0.0f;
        }
        if (oceanBlocks >= span) {
            return 0.0f;
        }
        double u = Math.clamp((oceanBlocks - 1.5) / Math.max(1.0, span - 1.5), 0.0, 1.0);
        return (float) (1.0 - smoothstep(u));
    }

    /**
     * Interpolate river bed toward the local ocean-floor target so neighbouring
     * river and ocean columns share a continuous elevation profile.
     */
    static int blendBedTowardOceanFloor(int riverBed, int oceanFloorY, float oceanMouthWeight) {
        double t = clamp01(oceanMouthWeight);
        if (t <= 0.0) {
            return riverBed;
        }
        return (int) Math.round(lerp(riverBed, oceanFloorY, smoothstep(t)));
    }

    /**
     * Raise (shallower) open-ocean floor toward the coastal shelf inside an estuary.
     */
    static int estuaryOceanFloor(int openOceanFloor, int shallowShelfY, float estuaryWeight) {
        double t = clamp01(estuaryWeight);
        if (t <= 0.0) {
            return openOceanFloor;
        }
        int target = Math.max(openOceanFloor, shallowShelfY);
        return (int) Math.round(lerp(openOceanFloor, target, smoothstep(t)));
    }

    /** Flare channel half-width toward an estuary as mouth weight rises. */
    static int mouthHalfWidth(int inlandHalfWidth, float oceanMouthWeight) {
        int base = Math.max(1, inlandHalfWidth);
        double flare = 1.0 + 0.9 * smoothstep(clamp01(oceanMouthWeight));
        return Math.max(base, (int) Math.round(base * flare));
    }

    /** Depth of a bank sloping down from dry land, {@code edgeDistance} blocks out from it. */
    static double shoreSlopeDepth(double edgeDistance) {
        return 1.0 + Math.max(0.0, edgeDistance - 0.5) * SHORE_SLOPE_PER_BLOCK;
    }

    /** Estuary shelf floor Y: the shore slope, never shallower than the coastal shelf. */
    static int estuaryShelfY(int seaLevelY, double edgeDistance) {
        int depth = Math.max(MOUTH_SHELF_DEPTH, (int) Math.round(shoreSlopeDepth(edgeDistance)));
        return seaLevelY - depth;
    }

    /**
     * Blend the inland bowl depth toward the shore slope as a river meets the sea, so the
     * channel meets the estuary floor ({@link #estuaryShelfY}) at the same depth.
     */
    static int mouthChannelDepth(int inlandBowlDepth, double edgeDistance, float oceanMouthWeight) {
        int inland = Math.max(1, inlandBowlDepth);
        double t = smoothstep(clamp01(oceanMouthWeight));
        return Math.max(1, (int) Math.round(lerp(inland, shoreSlopeDepth(edgeDistance), t)));
    }

    /** Stretch dry-bank carve reach so mouth walls soften into beach/shelf. */
    static double mouthBankReach(double inlandReach, float oceanMouthWeight) {
        double reach = Math.max(1.0, inlandReach);
        return reach * (1.0 + 0.85 * smoothstep(clamp01(oceanMouthWeight)));
    }

    private static double clamp01(double value) {
        return Math.clamp(value, 0.0, 1.0);
    }

    private static double smoothstep(double value) {
        double t = clamp01(value);
        return t * t * (3.0 - 2.0 * t);
    }

    private static double lerp(double start, double end, double amount) {
        return start + (end - start) * amount;
    }
}
