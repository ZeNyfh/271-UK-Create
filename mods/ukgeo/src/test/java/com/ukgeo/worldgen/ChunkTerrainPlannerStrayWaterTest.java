package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ChunkTerrainPlannerStrayWaterTest {
    @Test
    void keepsFloodedCavesUnderRiverSurface() {
        assertFalse(ChunkTerrainPlanner.isStrayCaveWater(90, 100, false));
        assertFalse(ChunkTerrainPlanner.isStrayCaveWater(100, 100, false));
    }

    @Test
    void stripsWaterOnDryLand() {
        assertTrue(ChunkTerrainPlanner.isStrayCaveWater(80, Integer.MIN_VALUE, true));
    }

    @Test
    void stripsWaterAbovePlannedSurface() {
        assertTrue(ChunkTerrainPlanner.isStrayCaveWater(105, 100, false));
    }

    @Test
    void keepsDryLandWaterAtOrBelowNeighborFloodCeiling() {
        assertFalse(ChunkTerrainPlanner.isStrayCaveWater(64, Integer.MIN_VALUE, true, 64));
        assertFalse(ChunkTerrainPlanner.isStrayCaveWater(50, Integer.MIN_VALUE, true, 64));
        assertTrue(ChunkTerrainPlanner.isStrayCaveWater(65, Integer.MIN_VALUE, true, 64));
    }

    @Test
    void keepThroughMinMeansFallThroughToThreeArg() {
        assertTrue(ChunkTerrainPlanner.isStrayCaveWater(80, Integer.MIN_VALUE, true, Integer.MIN_VALUE));
        assertFalse(ChunkTerrainPlanner.isStrayCaveWater(90, 100, false, Integer.MIN_VALUE));
    }
}
