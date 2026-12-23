package com.ukgeo.worldgen;

/**
 * Modded ground flora that UKGeo plants itself. The mods' own biome features are
 * skipped (full biome decoration is opt-in, see {@code applyBiomeDecoration}), so
 * a modded plant only generates if it is listed here with its exact block id.
 * Ids missing from the registry are skipped quietly, so a wrong name fails silently:
 * {@code ModdedFloraTest} checks the lists against the installed mod versions.
 */
final class ModdedFlora {
    /** Wilder Nature's only natural flora block; hazel is a native woodland shrub. */
    static final String HAZELNUT_BUSH = "wildernature:hazelnut_bush";
    /** Farmer's Delight beach shrub; its own feature places it on sand. */
    static final String SANDY_SHRUB = "farmersdelight:sandy_shrub";

    static final String[] ARABLE = {
        "farmersdelight:wild_cabbages",
        "farmersdelight:wild_onions",
        "farmersdelight:wild_tomatoes",
        "farmersdelight:wild_carrots",
        "farmersdelight:wild_potatoes",
        "farmersdelight:wild_beetroots"
    };
    static final String[] GRASSLAND = {
        "farmersdelight:wild_cabbages",
        "farmersdelight:wild_onions",
        "farmersdelight:wild_carrots",
        "farmersdelight:wild_potatoes"
    };
    static final String[] BROADLEAF = {
        "farmersdelight:brown_mushroom_colony",
        "farmersdelight:red_mushroom_colony",
        HAZELNUT_BUSH
    };
    static final String[] CONIFER = {
        "farmersdelight:brown_mushroom_colony",
        "farmersdelight:red_mushroom_colony"
    };

    /** Peak share of coastal beach columns given a sandy shrub, inside a shrub patch. */
    static final double BEACH_SHRUB_PEAK_CHANCE = 0.06;
    /** Patch noise (0..1) below this has no shrubs, so they grow in clumps along the beach. */
    static final double BEACH_SHRUB_PATCH_THRESHOLD = 0.45;

    private ModdedFlora() {
    }

    /** Hazel bushes generate part-grown or with nuts (ages 1..3), never as bare saplings. */
    static int hazelAge(double unit01) {
        return 1 + Math.min(2, (int) Math.floor(Math.clamp(unit01, 0.0, 1.0) * 3.0));
    }

    /** Whether a coastal beach column gets a sandy shrub, from patch noise and a per-column roll (both 0..1). */
    static boolean beachShrubAt(double patch01, double roll01) {
        double t = Math.clamp((patch01 - BEACH_SHRUB_PATCH_THRESHOLD) / (1.0 - BEACH_SHRUB_PATCH_THRESHOLD), 0.0, 1.0);
        return roll01 < BEACH_SHRUB_PEAK_CHANCE * t;
    }
}
