package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.Test;

class RiverWaterPlaneTest {
    @Test
    void stationPlaneNotRaisedByHighProvisionalBed() {
        int plane = 100;
        int highProvisionalBed = 108;
        assertTrue(highProvisionalBed + 1 > plane, "setup: provisional would wrongly raise water");
        int bed = RiverWaterPlane.bedUnderPlane(plane, 5, -64);
        assertEquals(95, bed);
        assertTrue(bed < plane);
        assertEquals(-63, RiverWaterPlane.bedUnderPlane(plane, 200, -64));
    }

    @Test
    void smoothBowlDepthEdgeShallowCenterDeeper() {
        double halfWidth = 4.0;
        int maxDepth = 5;
        int x = 42;
        int z = 17;
        int edge = RiverWaterPlane.smoothBowlDepth(0.5, halfWidth, maxDepth, x, z);
        int near = RiverWaterPlane.smoothBowlDepth(1.5, halfWidth, maxDepth, x + 1, z);
        int mid = RiverWaterPlane.smoothBowlDepth(halfWidth * 0.5, halfWidth, maxDepth, x + 2, z);
        int center = RiverWaterPlane.smoothBowlDepth(halfWidth, halfWidth, maxDepth, x + 3, z);
        assertTrue(edge >= 1 && edge < center, "wet edge=" + edge);
        // Bed roughness can add ±1 on top of the bowl, so adjacent samples may step by 2.
        assertTrue(near >= edge - 2, "soup-bowl rises inward: near=" + near + " edge=" + edge);
        assertTrue(mid >= 2, "mid should not stay on a 1-deep brim, mid=" + mid);
        assertTrue(near <= mid + 2, "near should be ≤ mid: near=" + near + " mid=" + mid);
        assertTrue(mid <= center + 2, "mid should be ≤ center: mid=" + mid + " center=" + center);
        assertTrue(center > edge, "center deeper than edge");
        assertTrue(center >= maxDepth - 3, "center near max=" + center);
        assertEquals(center, RiverWaterPlane.smoothBowlDepth(halfWidth, halfWidth, maxDepth, x + 3, z));
        assertEquals(edge, RiverWaterPlane.smoothBowlDepth(0.5, halfWidth, maxDepth, x, z));
    }

    @Test
    void conformBankTopCapsMountainIncision() {
        // DEM 160, baked water 100 must not open a 60-block canyon.
        int near = RiverWaterPlane.conformBankTop(160, 100, 1.0, RiverBankFit.BANK_CARVE_REACH);
        assertTrue(near >= 160 - RiverBankFit.MAX_BANK_INCISION_NEAR, "near=" + near);
        assertTrue(near <= 160);
        int far = RiverWaterPlane.conformBankTop(160, 100, RiverBankFit.BANK_CARVE_REACH, RiverBankFit.BANK_CARVE_REACH);
        assertTrue(far >= near, "far should be at least as high as near: near=" + near + " far=" + far);
        assertTrue(far <= 160);
    }

    @Test
    void conformBankTopModestValleyStillLowersNearWater() {
        int near = RiverWaterPlane.conformBankTop(110, 100, 1.0, RiverBankFit.BANK_CARVE_REACH);
        assertTrue(near < 110, "near=" + near);
        assertTrue(near >= 100, "should not go below water plane, near=" + near);
    }

    @Test
    void conformBankTopLowBankUnchangedOrLightRaise() {
        int raised = RiverWaterPlane.conformBankTop(98, 100, 1.0, 12.0);
        assertTrue(raised >= 98 && raised <= 100);
        assertEquals(98, RiverWaterPlane.conformBankTop(98, 100, 8.0, 12.0));
    }

    @Test
    void conformBankTopFarHighBankTalusNotFullCarve() {
        int far = RiverWaterPlane.conformBankTop(110, 100, 7.5, RiverBankFit.BANK_CARVE_REACH);
        assertTrue(far > 100 && far <= 110);
    }

    @Test
    void preferHigherNeighborRaisesSingleStepWhenDemAllows() {
        ChunkTerrainPlanner.ColumnPlan[] cols = new ChunkTerrainPlanner.ColumnPlan[256];
        for (int i = 0; i < cols.length; i++) {
            cols[i] = new ChunkTerrainPlanner.ColumnPlan(
                105, 105, 105, false, 0, UkGeoChunkGenerator.RiverShape.none(105), 0,
                Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true
            );
        }
        cols[8 * 16 + 8] = new ChunkTerrainPlanner.ColumnPlan(
            105, 97, 99, false, 0,
            new UkGeoChunkGenerator.RiverShape(true, true, 97, 99, Blocks.GRAVEL.defaultBlockState()),
            0, Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true
        );
        cols[8 * 16 + 9] = new ChunkTerrainPlanner.ColumnPlan(
            105, 98, 100, false, 0,
            new UkGeoChunkGenerator.RiverShape(true, true, 98, 100, Blocks.GRAVEL.defaultBlockState()),
            0, Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true
        );
        ChunkTerrainPlanner.preferHigherNeighborWhenSingleStep(cols, -64, 639);
        assertEquals(100, cols[8 * 16 + 8].river().waterSurfaceY());
        assertEquals(100, cols[8 * 16 + 9].river().waterSurfaceY());
    }
}
