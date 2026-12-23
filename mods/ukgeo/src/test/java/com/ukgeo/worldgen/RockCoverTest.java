package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RockCoverTest {
    private static final int ROCKY = UkGeoChunkGenerator.VEGETATION_ROCKY;
    private static final int ACID = UkGeoChunkGenerator.VEGETATION_ACID_GRASSLAND;

    /** Layer value for a yearly peak NDVI. */
    private static int green(double ndvi) {
        return (int) Math.round((ndvi + 1.0) / 0.008);
    }

    @Test
    void grassyMountainKeepsItsGrassEvenWhereLandCoverSaysRocky() {
        // Blencathra: CORINE calls it rocky, the satellite sees 0.73, slopes about 30 degrees.
        assertEquals(0.0, RockCover.rockShare(green(0.73), 30, 700, ROCKY, false), 1e-9);
        assertFalse(RockCover.isBareRock(-9613, -14444, green(0.73), 30, 700, ROCKY, false));
    }

    @Test
    void stonyMountainIsMostlyRock() {
        assertTrue(RockCover.rockShare(green(0.38), 25, 970, ROCKY, false) > 0.7); // Scafell Pike
        assertEquals(1.0, RockCover.rockShare(green(0.22), 38, 1300, ROCKY, false), 1e-9); // Ben Nevis
    }

    @Test
    void cragsAreBareHoweverGreenTheyLookFromAbove() {
        assertEquals(1.0, RockCover.rockShare(green(0.75), 50, 600, ACID, false), 1e-9); // Suilven's flanks
        assertTrue(RockCover.isBareRock(1, 2, green(0.75), 50, 600, ACID, false));
    }

    @Test
    void seaCliffsNeedLessSlopeThanInlandOnes() {
        int arable = UkGeoChunkGenerator.VEGETATION_ARABLE;
        assertEquals(1.0, RockCover.rockShare(green(0.7), 35, 60, arable, true), 1e-9);
        assertEquals(0.0, RockCover.rockShare(green(0.7), 35, 60, arable, false), 1e-9);
    }

    @Test
    void brownFieldsTownsAndShoresAreNotBedrock() {
        assertEquals(0.0, RockCover.rockShare(green(0.2), 3, 80, UkGeoChunkGenerator.VEGETATION_URBAN, false), 1e-9);
        assertEquals(0.0, RockCover.rockShare(green(0.2), 3, 80, UkGeoChunkGenerator.VEGETATION_ARABLE, false), 1e-9);
        assertEquals(0.0, RockCover.rockShare(green(0.2), 3, 5, ROCKY, false), 1e-9);
    }

    @Test
    void steepGrassIsTurfAndGentleOrFarmedGrassStaysGrass() {
        assertEquals(RockCover.Cover.TURF, RockCover.cover(5, 9, green(0.75), 28, 600, ACID, false));
        assertEquals(RockCover.Cover.GRASS, RockCover.cover(5, 9, green(0.75), 10, 600, ACID, false));
        assertEquals(RockCover.Cover.GRASS, RockCover.cover(5, 9, green(0.75), 28, 100, UkGeoChunkGenerator.VEGETATION_IMPROVED_GRASSLAND, false));
        assertEquals(RockCover.Cover.ROCK, RockCover.cover(5, 9, green(0.75), 50, 600, ACID, false));
    }

    @Test
    void missingSatelliteDataFallsBackToLandCover() {
        assertEquals(0.0, RockCover.rockShare(0, 25, 700, ACID, false), 1e-9);
        double rocky = RockCover.rockShare(0, 25, 700, ROCKY, false);
        assertTrue(rocky > 0.3 && rocky < 0.7, "rocky=" + rocky);
    }

    @Test
    void mixedGroundPutsRockOnTheSteeperParts() {
        assertTrue(RockCover.rockShare(green(0.5), 34, 700, ROCKY, false) > RockCover.rockShare(green(0.5), 12, 700, ROCKY, false) + 0.3);
    }

    @Test
    void patchesFollowTheRockShare() {
        for (double ndvi : new double[] {0.52, 0.45, 0.38}) {
            double share = RockCover.rockShare(green(ndvi), 25, 700, ROCKY, false);
            int bare = 0;
            int size = 400;
            for (int z = 0; z < size; z++) {
                for (int x = 0; x < size; x++) {
                    bare += RockCover.isBareRock(x, z, green(ndvi), 25, 700, ROCKY, false) ? 1 : 0;
                }
            }
            assertEquals(share, bare / (double) (size * size), 0.12, "ndvi=" + ndvi);
        }
    }

    @Test
    void slopeUsesRealMetres() {
        // 52 m of rise over the 52 m between samples is 45 degrees.
        assertEquals(45.0, RockCover.slopeDegrees(100, 152, 100, 100), 1e-6);
        assertEquals(0.0, RockCover.slopeDegrees(100, 100, 100, 100), 1e-6);
    }
}
