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
        int atEdge = RiverChannelForm.bowlDepthBlocks(0.5, halfWidth, maxDepth);
        int nearEdge = RiverChannelForm.bowlDepthBlocks(1.5, halfWidth, maxDepth);
        int mid = RiverChannelForm.bowlDepthBlocks(halfWidth * 0.5, halfWidth, maxDepth);
        int center = RiverChannelForm.bowlDepthBlocks(halfWidth, halfWidth, maxDepth);
        assertEquals(1, RiverChannelForm.bowlDepthBlocks(0.0, halfWidth, maxDepth), "mathematical edge factor→depth 1");
        assertTrue(atEdge >= 1 && atEdge < center, "wet rim atEdge=" + atEdge);
        assertTrue(nearEdge >= atEdge, "near=" + nearEdge + " atEdge=" + atEdge);
        assertTrue(mid >= nearEdge, "mid=" + mid + " near=" + nearEdge);
        assertTrue(center >= mid && center > atEdge, "center=" + center);
        assertEquals(maxDepth, center);
        assertTrue(mid >= 3, "mid should leave the shallow brim, mid=" + mid);
        // Semicircle mid lateral≈0.5 → factor≈0.866 → depth near max, not a terrace step.
        assertTrue(mid >= 4, "semicircle mid should deepen gradually, mid=" + mid);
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
            int edgeDepth = RiverChannelForm.bowlDepthBlocks(0.5, halfWidth, 4);
            int centerDepth = RiverChannelForm.bowlDepthBlocks(halfWidth, halfWidth, 4);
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
    void depthJitterIsIdentity() {
        int maxDepth = 6;
        double halfWidth = 3.0;
        for (int i = 0; i < 64; i++) {
            int x = i * 7;
            int z = i * 11;
            int base = RiverChannelForm.bowlDepthBlocks(halfWidth, halfWidth, maxDepth);
            assertEquals(base, RiverChannelForm.applyDepthJitter(base, maxDepth, x, z, halfWidth, halfWidth));
            int edgeBase = RiverChannelForm.bowlDepthBlocks(0.5, halfWidth, maxDepth);
            assertEquals(edgeBase, RiverChannelForm.applyDepthJitter(edgeBase, maxDepth, x, z, 0.5, halfWidth));
            assertTrue(edgeBase <= base);
        }
    }

    @Test
    void edgeOccupancyJitterNeutralized() {
        for (int i = 0; i < 64; i++) {
            assertEquals(0.0, RiverChannelForm.edgeOccupancyJitter(i * 3, i * 5), 0.0);
        }
    }

}
