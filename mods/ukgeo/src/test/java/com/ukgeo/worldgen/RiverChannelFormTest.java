package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RiverChannelFormTest {
    @Test
    void bowlDepth01CenterFullEdgeZero() {
        assertEquals(1.0, RiverChannelForm.bowlDepth01(0.0), 1e-9);
        assertEquals(0.0, RiverChannelForm.bowlDepth01(1.0), 1e-9);
        double mid = RiverChannelForm.bowlDepth01(0.5);
        // Rounded bowl: gentle finite slope at shoreline (no vertical semicircle rim) and smooth deepen to centre.
        assertTrue(mid > 0.55 && mid < 0.75, "rounded bowl mid=" + mid);
        double veryNearShore = RiverChannelForm.bowlDepth01(0.9);
        assertTrue(veryNearShore < 0.25, "shoreline rim must stay shallow instead of dropping vertically, was " + veryNearShore);
        double nearRim = RiverChannelForm.bowlDepth01(0.8);
        double nearCenter = RiverChannelForm.bowlDepth01(0.2);
        assertTrue(nearRim < mid && mid < nearCenter, "gradual deepen toward center");
    }

    @Test
    void bowlDepthRisesSoonFromEdge() {
        int maxDepth = 6;
        double halfWidth = 5.0;
        int x = 100;
        int z = 200;
        int atEdge = RiverChannelForm.bowlDepthBlocks(0.5, halfWidth, maxDepth, x, z);
        int nearEdge = RiverChannelForm.bowlDepthBlocks(1.5, halfWidth, maxDepth, x + 1, z);
        int mid = RiverChannelForm.bowlDepthBlocks(halfWidth * 0.5, halfWidth, maxDepth, x + 2, z);
        int center = RiverChannelForm.bowlDepthBlocks(halfWidth, halfWidth, maxDepth, x + 3, z);
        assertEquals(1, RiverChannelForm.bowlDepthBlocks(0.0, halfWidth, maxDepth, x, z), "mathematical edge factor→depth 1");
        assertTrue(atEdge >= 1 && atEdge < center, "wet rim atEdge=" + atEdge);
        assertTrue(nearEdge >= atEdge - 1, "near=" + nearEdge + " atEdge=" + atEdge);
        assertTrue(mid >= nearEdge - 1, "mid=" + mid + " near=" + nearEdge);
        assertTrue(center >= mid - 1 && center > atEdge, "center=" + center);
        assertTrue(center >= maxDepth - 1, "center near max, center=" + center);
        assertTrue(mid >= 3, "mid should leave the shallow brim, mid=" + mid);
        assertTrue(mid >= 3, "semicircle mid should deepen gradually, mid=" + mid);
    }

    @Test
    void bankRiseZeroAtChannelThenIncreases() {
        assertEquals(0.0, RiverChannelForm.bankRise(0.0, 2.0, 3.0, 0.55), 1e-9);
        double near = RiverChannelForm.bankRise(0.5, 2.0, 3.0, 0.55);
        double mid = RiverChannelForm.bankRise(1.5, 2.0, 3.0, 0.55);
        double far = RiverChannelForm.bankRise(3.0, 2.0, 3.0, 0.55);
        assertTrue(near > 0.0);
        assertTrue(mid > near);
        assertTrue(far >= mid);
    }

    @Test
    void thinChannelCenterDeeperThanEdge() {
        for (int halfWidth : new int[] {1, 2}) {
            int edgeDepth = RiverChannelForm.bowlDepthBlocks(0.5, halfWidth, 4, 10, 20);
            int centerDepth = RiverChannelForm.bowlDepthBlocks(halfWidth, halfWidth, 4, 11, 21);
            assertTrue(
                edgeDepth < centerDepth,
                "halfWidth=" + halfWidth + " edge=" + edgeDepth + " center=" + centerDepth
            );
        }
    }

    @Test
    void effectiveHalfWidthMountainBrookFloor() {
        assertEquals(2, RiverChannelForm.effectiveHalfWidth(1, 2.0, 1));
        assertEquals(2, RiverChannelForm.effectiveHalfWidth(1, 2.5, 2));
        assertEquals(1, RiverChannelForm.effectiveHalfWidth(1, 1.0, 1));
        assertEquals(3, RiverChannelForm.effectiveHalfWidth(3, 2.0, 1));
    }

    @Test
    void depthJitterIsDeterministicAndBreaksContours() {
        int maxDepth = 6;
        double halfWidth = 3.0;
        double edgeDistance = halfWidth * 0.45;
        double continuous = RiverChannelForm.continuousBowlDepth(edgeDistance, halfWidth, maxDepth);
        assertTrue(continuous > 1.0 && continuous < maxDepth, "setup continuous=" + continuous);
        int a = RiverChannelForm.bowlDepthBlocks(edgeDistance, halfWidth, maxDepth, 17, 29);
        int b = RiverChannelForm.bowlDepthBlocks(edgeDistance, halfWidth, maxDepth, 17, 29);
        assertEquals(a, b, "same (x,z) must round identically");
        assertEquals(
            RiverChannelForm.applyDepthJitter(continuous, maxDepth, 17, 29),
            Math.clamp((int) Math.round(continuous), 1, maxDepth),
            "applyDepthJitter is round-only; contour break is edge jitter"
        );
        int distinct = 0;
        int minD = maxDepth;
        int maxD = 1;
        for (int i = 0; i < 64; i++) {
            int d = RiverChannelForm.bowlDepthBlocks(edgeDistance, halfWidth, maxDepth, i * 7, i * 11);
            assertTrue(d >= 1 && d <= maxDepth);
            minD = Math.min(minD, d);
            maxD = Math.max(maxD, d);
            distinct |= 1 << d;
        }
        assertTrue(Integer.bitCount(distinct) >= 2, "iso-distance contour must vary across (x,z) via edge jitter");
        // Edge micro-jitter of ~±0.5 blocks should not systematically open 2-block cliffs.
        assertTrue(maxD - minD <= 1, "neighbour-ish depths must stay within 1 of each other; min=" + minD + " max=" + maxD);
        int edge = RiverChannelForm.bowlDepthBlocks(0.5, halfWidth, maxDepth, 3, 5);
        int center = RiverChannelForm.bowlDepthBlocks(halfWidth, halfWidth, maxDepth, 4, 6);
        assertEquals(1, edge, "wet rim must stay depth 1");
        assertTrue(edge < center, "edge=" + edge + " center=" + center);
        for (int i = 0; i < 32; i++) {
            assertEquals(
                1,
                RiverChannelForm.bowlDepthBlocks(0.5, halfWidth, maxDepth, i * 13, i * 17),
                "rim must not deepen for any (x,z)"
            );
        }
    }

    @Test
    void edgeOccupancyJitterNeutralized() {
        for (int i = 0; i < 64; i++) {
            assertEquals(0.0, RiverChannelForm.edgeOccupancyJitter(i * 3, i * 5), 0.0);
        }
    }

}
