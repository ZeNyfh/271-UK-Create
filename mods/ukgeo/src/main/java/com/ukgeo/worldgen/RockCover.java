package com.ukgeo.worldgen;

/**
 * Decides whether a column of ground shows bare rock or keeps its grass, from what the place really looks like:
 * how green it is in satellite data (the greenness layer) and how steep it really is (source heights, not the
 * squashed in-game slope). The rock type is not an input: geology only picks which block bare rock is made of.
 *
 * <p>Tuned on 23 Dec 2026 against about 40 real places. Blencathra comes out about 8% rock, Scafell Pike 75%,
 * Ben Nevis 100%, Cheviot 0%. Kept free of Minecraft types so unit tests can run without bootstrapping the game.
 */
final class RockCover {
    /** Real metres per block, east-west and north-south. */
    static final double METRES_PER_BLOCK = 13.0;
    /** Height samples this many blocks either side give the slope; the source grid is 50 m, about 4 blocks. */
    static final int SLOPE_STEP = 2;
    /** Sea within this many blocks makes a slope a sea cliff. */
    static final int COAST_REACH = 8;

    /** Greener than this (yearly peak NDVI) is fully covered; {@link #THIN_RANGE} below it is all rock. */
    private static final double FULL_COVER_NDVI = 0.58;
    private static final double THIN_RANGE = 0.26;
    /** Within thin ground, rock goes to the steeper parts and grass to the flatter ones. */
    private static final double STEEP_BIAS_NDVI = 0.10;
    private static final double STEEP_BIAS_CENTRE = 25.0;
    private static final double STEEP_BIAS_SPAN = 15.0;
    /** Crags: no soil holds above the second angle. Sea cliffs start lower as the source grid smooths them out. */
    private static final double CRAG_START = 35.0;
    private static final double CRAG_FULL = 47.0;
    private static final double SEA_CLIFF_START = 18.0;
    private static final double SEA_CLIFF_FULL = 28.0;
    /** Grass becomes turf somewhere between these angles. */
    private static final double TURF_START = 16.0;
    private static final double TURF_FULL = 24.0;
    /** Below this height low greenness means sand, mud or works, not bedrock. */
    private static final double MIN_THIN_METRES = 15.0;
    /** Used where the greenness layer has no data (cloud, deep shadow). */
    private static final double DEFAULT_NDVI = 0.70;
    private static final double DEFAULT_ROCKY_NDVI = 0.45;
    private static final int NOISE_SEED = 0x524F434B;

    enum Cover {
        /** Bare geology. */
        ROCK,
        /** Steep vegetation, drawn green on its sides too: a grass block's side is mostly brown dirt. */
        TURF,
        /** Ordinary grass. */
        GRASS
    }

    private RockCover() {
    }

    /** What covers a column; parameters as in {@link #isBareRock}. */
    static Cover cover(int x, int z, int greenness, double slopeDegrees, double metres, int vegetationClass, boolean seaCliff) {
        if (isBareRock(x, z, greenness, slopeDegrees, metres, vegetationClass, seaCliff)) {
            return Cover.ROCK;
        }
        boolean wild = seaCliff || isWildGround(vegetationClass);
        return wild && slopeDegrees > TURF_START + (TURF_FULL - TURF_START) * patchNoise(x, z) ? Cover.TURF : Cover.GRASS;
    }

    /**
     * @param greenness raw layer value, 0 for no data
     * @param slopeDegrees real slope, see {@link #slopeDegrees}
     * @param metres real height above sea level
     */
    static boolean isBareRock(int x, int z, int greenness, double slopeDegrees, double metres, int vegetationClass, boolean seaCliff) {
        double share = rockShare(greenness, slopeDegrees, metres, vegetationClass, seaCliff);
        if (share <= 0.0) {
            return false;
        }
        return share >= 1.0 || share > patchNoise(x, z);
    }

    /** How much of the ground here is bare rock, 0 to 1. */
    static double rockShare(int greenness, double slopeDegrees, double metres, int vegetationClass, boolean seaCliff) {
        double thin = 0.0;
        if (metres >= MIN_THIN_METRES && isWildGround(vegetationClass)) {
            double steepBias = Math.clamp((slopeDegrees - STEEP_BIAS_CENTRE) / STEEP_BIAS_SPAN, -1.0, 1.0);
            double cover = ndvi(greenness, vegetationClass) - STEEP_BIAS_NDVI * steepBias;
            thin = Math.clamp((FULL_COVER_NDVI - cover) / THIN_RANGE, 0.0, 1.0);
        }
        double start = seaCliff ? SEA_CLIFF_START : CRAG_START;
        double full = seaCliff ? SEA_CLIFF_FULL : CRAG_FULL;
        double t = Math.clamp((slopeDegrees - start) / (full - start), 0.0, 1.0);
        double crag = t * t * (3.0 - 2.0 * t);
        return 1.0 - (1.0 - thin) * (1.0 - crag);
    }

    /** Real slope from heights in metres {@link #SLOPE_STEP} blocks to each side. */
    static double slopeDegrees(double west, double east, double north, double south) {
        double run = 2.0 * SLOPE_STEP * METRES_PER_BLOCK;
        return Math.toDegrees(Math.atan(Math.hypot((east - west) / run, (south - north) / run)));
    }

    private static double ndvi(int greenness, int vegetationClass) {
        if (greenness <= 0) {
            return vegetationClass == UkGeoChunkGenerator.VEGETATION_ROCKY ? DEFAULT_ROCKY_NDVI : DEFAULT_NDVI;
        }
        return greenness * 0.008 - 1.0;
    }

    /** Fields, towns, woods and water are never thin rocky ground, however brown they look. */
    private static boolean isWildGround(int vegetationClass) {
        return switch (vegetationClass) {
            case UkGeoChunkGenerator.VEGETATION_NEUTRAL_GRASSLAND,
                 UkGeoChunkGenerator.VEGETATION_CALCAREOUS_GRASSLAND,
                 UkGeoChunkGenerator.VEGETATION_ACID_GRASSLAND,
                 UkGeoChunkGenerator.VEGETATION_WETLAND,
                 UkGeoChunkGenerator.VEGETATION_HEATH,
                 UkGeoChunkGenerator.VEGETATION_ROCKY -> true;
            default -> false;
        };
    }

    /** Patchy 0 to 1 noise, so mixed ground breaks into outcrops and ledges instead of speckles. */
    private static double patchNoise(int x, int z) {
        double n = 0.65 * SurfaceExposureNoise.valueNoise2(x * 0.13, z * 0.13, NOISE_SEED)
            + 0.35 * SurfaceExposureNoise.valueNoise2(x * 0.37, z * 0.37, NOISE_SEED ^ 0x5BD1E995);
        return Math.clamp((n - 0.5) * 1.5 + 0.5, 0.001, 0.999);
    }
}
