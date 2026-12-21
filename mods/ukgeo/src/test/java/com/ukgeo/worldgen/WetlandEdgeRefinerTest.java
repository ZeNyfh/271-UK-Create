package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WetlandEdgeRefinerTest {
    private static final int ARABLE = 3;
    private static final int W = WetlandEdgeRefiner.WETLAND;

    /** Wetland above the line z = x / 4 on the 32-block region grid: a long, regular staircase. */
    private static int stairs(int x, int z) {
        return Math.floorDiv(z, 32) * 32 + 16 > (Math.floorDiv(x, 32) * 32 + 16) / 4.0 ? W : ARABLE;
    }

    private static int edgeZ(int x, boolean refined) {
        int edge = Integer.MIN_VALUE;
        for (int z = -600; z < 600; z += 2) {
            int region = stairs(x, z);
            int c = refined ? WetlandEdgeRefiner.refine(region, x, z, WetlandEdgeRefinerTest::stairs) : region;
            if (c != W) {
                edge = z;
            }
        }
        return edge;
    }

    @Test
    void regularStaircaseBecomesAnIrregularEdgeNearTheSameLine() {
        java.util.Set<Integer> stairSteps = new java.util.TreeSet<>();
        java.util.Set<Integer> refinedSteps = new java.util.TreeSet<>();
        int prevStair = edgeZ(-1024, false);
        int prevRefined = edgeZ(-1024, true);
        for (int x = -1020; x < 1024; x += 4) {
            int s = edgeZ(x, false);
            int r = edgeZ(x, true);
            stairSteps.add(s - prevStair);
            refinedSteps.add(r - prevRefined);
            assertTrue(Math.abs(r - x / 4.0) <= 56, "edge stays near the region edge at x=" + x + ": " + r);
            prevStair = s;
            prevRefined = r;
        }
        assertEquals(java.util.Set.of(0, 32), stairSteps, "region edge only moves in 32-block jumps");
        assertTrue(refinedSteps.size() > 6, "refined edge should move in many small steps: " + refinedSteps);
    }

    @Test
    void farFromAnEdgeNothingChanges() {
        assertEquals(ARABLE, WetlandEdgeRefiner.refine(ARABLE, 0, 0, (x, z) -> ARABLE));
        assertEquals(W, WetlandEdgeRefiner.refine(W, 0, 0, (x, z) -> W));
        assertEquals(0, WetlandEdgeRefiner.refine(0, 0, 0, (x, z) -> W));
        assertEquals(10, WetlandEdgeRefiner.refine(10, 0, 0, (x, z) -> W));
        assertEquals(ARABLE, WetlandEdgeRefiner.refine(ARABLE, 0, 0, (x, z) -> x < 0 ? 4 : ARABLE));
        assertEquals(ARABLE, WetlandEdgeRefiner.refine(ARABLE, 500, 0, (x, z) -> x < 0 ? W : ARABLE),
            "far beyond the reach of the warped cone");
    }

    @Test
    void wetlandBesideWaterKeepsWetlandUpToTheWater() {
        WetlandEdgeRefiner.ClassAt coast = (x, z) -> x < 0 ? 0 : W;
        for (int z = -200; z < 200; z += 8) {
            assertEquals(W, WetlandEdgeRefiner.refine(W, 2, z, coast));
        }
    }

    @Test
    void noiseIsDeterministicAndBounded() {
        for (int i = -5000; i < 5000; i += 37) {
            double n = WetlandEdgeRefiner.noise(i, -i * 3, 96, 1);
            assertTrue(n >= -1.0 && n <= 1.0);
            assertEquals(n, WetlandEdgeRefiner.noise(i, -i * 3, 96, 1));
        }
    }
}
