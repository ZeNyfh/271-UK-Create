package com.ukgeo.worldgen;

/**
 * Pure bank/water-surface fit math for rivers.
 * Mountain incision is capped as a total DEM drop including channel bed depth
 * so stamps cannot open artificial canyons. Established lowland valleys keep
 * absolute baked water Y.
 */
final class RiverBankFit {
    static final int MAX_BANK_RAISE = 2;
    /**
     * Inland bank influence. Softened vs Python bake {@code BANK_CARVE_REACH=8}
     * so dry banks rise more gently without widening the wet mask.
     */
    static final double BANK_CARVE_REACH = 10.0;
    /**
     * Max DEM → bed drop for mountain notches (includes channel depth).
     * Target ~2–3 blocks of visible incision into local mountain terrain.
     */
    static final int MOUNTAIN_TOTAL_INCISION = 3;
    /**
     * DEM tops at or above this Y are treated as highland/mountain terrain.
     * Lower established valleys keep absolute baked water even when deep.
     */
    static final int MOUNTAIN_SURFACE_MIN = 128;
    /**
     * When highland DEM is more than this many blocks above baked water, limit
     * dry-bank carving too.
     */
    static final int MOUNTAIN_DROP_TRIGGER = MOUNTAIN_TOTAL_INCISION;
    /** Near-water bank drop cap on mountain stamps; tapers to 1 at reach. */
    static final int MAX_BANK_INCISION_NEAR = 3;
    /** Linear rise so dry banks climb into land sooner (soup-bowl rim, not flat brim). */
    private static final double BANK_CARVE_TALUS = 0.40;

    /** Alias for tests / older call sites. */
    static final int MAX_CHANNEL_INCISION = MOUNTAIN_TOTAL_INCISION;
    /** Alias for tests / older call sites. */
    static final int EXTREME_CHANNEL_DROP = MOUNTAIN_DROP_TRIGGER;

    private RiverBankFit() {
    }

    /**
     * Whether dry-bank carving needs the mountain incision limit.
     * Highland only — deep lowland valleys stay absolute.
     */
    static boolean isMountainStamp(int originalTop, int waterPlane) {
        return originalTop >= MOUNTAIN_SURFACE_MIN
            && (originalTop - waterPlane) > MOUNTAIN_DROP_TRIGGER;
    }

    /**
     * Limit terrain incision independently of water Y, including shallow highland
     * channels whose requested depth alone would exceed the budget. A result at or
     * above the baked plane cannot support a wet channel at this column.
     */
    static int capBedIncision(int originalTop, int bed) {
        return originalTop >= MOUNTAIN_SURFACE_MIN
            ? Math.max(bed, originalTop - MOUNTAIN_TOTAL_INCISION)
            : bed;
    }

    /** Keep mountain smoothing from filling a source river valley; fade across its banks. */
    static double preserveValleyMetres(double source, double smoothed, double riverDistance, int waterRadius) {
        if (smoothed <= source) {
            return smoothed;
        }
        // Small margin past wet radius before bank-reach fade begins.
        double t = Math.clamp((riverDistance - waterRadius - 0.5) / BANK_CARVE_REACH, 0.0, 1.0);
        double weight = t * t * (3.0 - 2.0 * t);
        return source + (smoothed - source) * weight;
    }

    /** Allowed drop below original DEM at distance {@code dOut} from the wet edge (mountain banks). */
    static int maxBankIncision(double dOut, double reach) {
        double safeReach = Math.max(1.0, reach);
        double t = Math.clamp(dOut / safeReach, 0.0, 1.0);
        double s = t * t * (3.0 - 2.0 * t);
        return Math.max(1, (int) Math.round(MAX_BANK_INCISION_NEAR + (1.0 - MAX_BANK_INCISION_NEAR) * s));
    }

    static int resolveWaterSurface(int waterSurface, int minBank) {
        if (minBank == Integer.MAX_VALUE) {
            return waterSurface;
        }
        int d = waterSurface - minBank;
        if (d > MAX_BANK_RAISE) {
            return minBank;
        }
        if (d > 0) {
            int raisedMinBank = Math.min(minBank + MAX_BANK_RAISE, waterSurface);
            return Math.min(waterSurface, raisedMinBank);
        }
        if (d >= -MAX_BANK_RAISE) {
            return minBank;
        }
        return waterSurface;
    }

    static int raiseBankToward(int bankTop, int waterSurface) {
        if (bankTop >= waterSurface) {
            return bankTop;
        }
        return Math.min(waterSurface, bankTop + MAX_BANK_RAISE);
    }

    static int bedForWater(int waterSurface, int depth, int minBuildY) {
        return Math.max(minBuildY + 1, waterSurface - Math.max(1, depth));
    }

    /**
     * Carve target for a dry bank. Mountain stamps cap total DEM drop;
     * valley banks still talus toward the baked plane.
     */
    static int bankCarveTarget(int originalTop, int waterSurface, double dOut, double reach) {
        if (originalTop <= waterSurface) {
            return originalTop;
        }
        boolean mountain = isMountainStamp(originalTop, waterSurface);
        double safeReach = Math.max(2.0, reach);
        double heightAbove = originalTop - waterSurface;
        double rise = RiverChannelForm.bankRise(Math.max(0.0, dOut), heightAbove, safeReach, BANK_CARVE_TALUS);
        int target = waterSurface + (int) Math.round(Math.min(rise, heightAbove));
        target = Math.min(target, originalTop);
        if (mountain) {
            int floor = originalTop - maxBankIncision(dOut, reach);
            target = Math.max(target, floor);
        }
        return target;
    }

    static int bankConformTarget(int originalTop, int bankPlane, double dOut, double reach) {
        if (dOut <= 0) {
            return originalTop;
        }
        if (originalTop > bankPlane) {
            return bankCarveTarget(originalTop, bankPlane, dOut, reach);
        }
        if (originalTop < bankPlane && dOut <= 3.0) {
            return raiseBankToward(originalTop, bankPlane);
        }
        return originalTop;
    }

    /** Land at most this far above sea gets the flat beach blend toward {@code sea+1}. */
    static final int SHORE_BEACH_MAX_HEIGHT = 12;
    /** Blocks of rise per block inland allowed by the shore talus cap. */
    static final double SHORE_TALUS_RISE = 1.25;
    /** Ceiling on talus cut; dialled back so estuary shelves are not flooded flats. */
    static final int SHORE_TALUS_MAX_DROP = 8;
    /**
     * Above this height over sea, shore talus is faded out so highland
     * river valleys near coasts are not pulled toward sea level.
     */
    static final int SHORE_TALUS_MAX_HEIGHT = 40;
    /** Spikes taller than this over their neighbours are real features, not artefacts. */
    static final int SHORE_SPIKE_MAX_HEIGHT = 2;

    /**
     * True when {@link #shoreSurfaceY} returns {@code rawY} for every water distance in
     * {@code [0, radius]} (and when no water is found). Safe to skip nearest-water probes:
     * {@code heightAboveSea <= 1} (beach target is sea+1) or
     * {@code heightAboveSea >= SHORE_TALUS_MAX_HEIGHT - 1} (talus fade rounds drop to 0).
     */
    static boolean shoreSurfaceYAlwaysIdentity(int rawY, int seaLevelY) {
        int heightAboveSea = rawY - seaLevelY;
        return heightAboveSea <= 1 || heightAboveSea >= (SHORE_TALUS_MAX_HEIGHT - 1);
    }

    static int shoreSurfaceY(int rawY, int seaLevelY, double waterDistance, double radius) {
        int heightAboveSea = rawY - seaLevelY;
        if (heightAboveSea <= 1 || heightAboveSea >= (SHORE_TALUS_MAX_HEIGHT - 1)) {
            return rawY;
        }
        if (!(waterDistance < radius)) {
            return rawY;
        }
        double t = Math.clamp(waterDistance / radius, 0.0, 1.0);
        double shoreWeight = 1.0 - t * t * (3.0 - 2.0 * t);
        double beachWeight = 1.0 - Math.clamp(heightAboveSea / (double) SHORE_BEACH_MAX_HEIGHT, 0.0, 1.0);
        double softened = rawY + (seaLevelY + 1 - rawY) * shoreWeight * beachWeight;
        double talusCap = seaLevelY + 1 + SHORE_TALUS_RISE * waterDistance;
        double fadeSpan = Math.max(1.0, (double) (SHORE_TALUS_MAX_HEIGHT - SHORE_BEACH_MAX_HEIGHT));
        double talusHeightFade = 1.0 - Math.clamp((heightAboveSea - SHORE_BEACH_MAX_HEIGHT) / fadeSpan, 0.0, 1.0);
        double drop = Math.min(SHORE_TALUS_MAX_DROP, Math.max(0.0, softened - talusCap) * shoreWeight) * talusHeightFade;
        return (int) Math.round(softened - drop);
    }

    /** Lower a column that pokes 1-{@link #SHORE_SPIKE_MAX_HEIGHT} blocks above both neighbours on an axis (spike / comb tooth). */
    static int despikeShoreY(int y, int west, int east, int north, int south) {
        int ew = Math.max(west, east);
        int ns = Math.max(north, south);
        if (y <= ew && y <= ns) {
            return y;
        }
        int target = y;
        if (y > ew && y - ew <= SHORE_SPIKE_MAX_HEIGHT) {
            target = Math.min(target, ew);
        }
        if (y > ns && y - ns <= SHORE_SPIKE_MAX_HEIGHT) {
            target = Math.min(target, ns);
        }
        return target;
    }
}
