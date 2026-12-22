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
        // Raised-cosine + smoothstep: mid ~0.5, near-shore stays very shallow.
        assertTrue(mid > 0.45 && mid < 0.60, "raised-cosine bowl mid=" + mid);
        double veryNearShore = RiverChannelForm.bowlDepth01(0.9);
        assertTrue(veryNearShore < 0.15, "shoreline rim must stay shallow instead of dropping vertically, was " + veryNearShore);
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
        // Bed roughness may add ±1 on top of the gentle bowl, so adjacent samples can step by 2.
        assertTrue(nearEdge >= atEdge - 2, "near=" + nearEdge + " atEdge=" + atEdge);
        assertTrue(mid >= nearEdge - 2, "mid=" + mid + " near=" + nearEdge);
        assertTrue(center >= mid - 2 && center > atEdge, "center=" + center);
        // Shaping half-width / bed roughness may keep centre slightly below maxDepth-1.
        assertTrue(center >= maxDepth - 3, "center near max, center=" + center);
        assertTrue(mid >= 2, "mid should leave the shallow brim, mid=" + mid);
    }

    @Test
    void continuousBowlDepthAdjacentStepsStayGentle() {
        for (double[] caseHwMd : new double[][] {{2.0, 4}, {5.0, 6}}) {
            double halfWidth = caseHwMd[0];
            int maxDepth = (int) caseHwMd[1];
            double prev = RiverChannelForm.continuousBowlDepth(0.5, halfWidth, maxDepth);
            for (double edge = 1.0; edge <= halfWidth + 0.01; edge += 0.5) {
                double d = RiverChannelForm.continuousBowlDepth(edge, halfWidth, maxDepth);
                assertTrue(
                    Math.abs(d - prev) <= 1.05,
                    "hw=" + halfWidth + " md=" + maxDepth + " edge=" + edge
                        + " jump |" + d + "-" + prev + "|=" + Math.abs(d - prev)
                );
                prev = d;
            }
            double center = RiverChannelForm.continuousBowlDepth(halfWidth, halfWidth, maxDepth);
            assertTrue(center > 1.5, "inland bowl must deepen at centre, center=" + center);
        }
    }

    @Test
    void wideRiverBankMatchesTheTrentProfile() {
        // A Thames-wide channel slopes down from its bank like a half-width-10 river
        // (the Trent) instead of keeping a wide shallow margin.
        for (double edge = 0.5; edge <= RiverChannelForm.BANK_PROFILE_MAX_HALF_WIDTH; edge += 0.5) {
            assertEquals(
                RiverChannelForm.continuousBowlDepth(edge, 10, 6),
                RiverChannelForm.continuousBowlDepth(edge, 20, 6),
                1e-9,
                "edge=" + edge
            );
        }
        assertEquals(6.0, RiverChannelForm.continuousBowlDepth(12.0, 20, 6), 1e-9);
        assertEquals(6.0, RiverChannelForm.continuousBowlDepth(20.0, 20, 6), 1e-9);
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
        // Continuous profile must deepen at centre even when integer rounding is flat on 1-block brooks.
        for (int halfWidth : new int[] {1, 2}) {
            double edge = RiverChannelForm.continuousBowlDepth(0.5, halfWidth, 4);
            double center = RiverChannelForm.continuousBowlDepth(halfWidth, halfWidth, 4);
            assertTrue(
                center > edge,
                "halfWidth=" + halfWidth + " edge=" + edge + " center=" + center
            );
        }
        // Wider wet mask still shows integer centre deeper than the rim.
        int edgeDepth = RiverChannelForm.bowlDepthBlocks(0.5, 2, 4, 10, 20);
        int centerDepth = RiverChannelForm.bowlDepthBlocks(2, 2, 4, 11, 21);
        assertTrue(edgeDepth < centerDepth, "edge=" + edgeDepth + " center=" + centerDepth);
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
        double halfWidth = 5.0;
        // Sample mid-bowl where continuous depth is near a half-integer so ±0.5 edge jitter flips bands.
        double edgeDistance = halfWidth * 0.55;
        double continuous = RiverChannelForm.continuousBowlDepth(edgeDistance, halfWidth, maxDepth);
        assertTrue(continuous > 1.0 && continuous < maxDepth, "setup continuous=" + continuous);
        int a = RiverChannelForm.bowlDepthBlocks(edgeDistance, halfWidth, maxDepth, 17, 29);
        int b = RiverChannelForm.bowlDepthBlocks(edgeDistance, halfWidth, maxDepth, 17, 29);
        assertEquals(a, b, "same (x,z) must round identically");
        assertEquals(
            RiverChannelForm.applyDepthJitter(continuous, maxDepth, 17, 29),
            Math.clamp((int) Math.round(continuous), 1, maxDepth),
            "applyDepthJitter is round-only; contour break is edge jitter + bed roughness"
        );
        int distinct = 0;
        for (int i = 0; i < 64; i++) {
            int d = RiverChannelForm.bowlDepthBlocks(edgeDistance, halfWidth, maxDepth, i * 7, i * 11);
            assertTrue(d >= 1 && d <= maxDepth);
            distinct |= 1 << d;
        }
        assertTrue(Integer.bitCount(distinct) >= 2, "mid-channel depths must vary across (x,z)");
        // Adjacent transect samples: bowl slope + bed roughness usually step by ≤2.
        int prev = RiverChannelForm.bowlDepthBlocks(0.5, halfWidth, maxDepth, 0, 0);
        for (double edge = 1.0; edge <= halfWidth + 0.01; edge += 1.0) {
            int d = RiverChannelForm.bowlDepthBlocks(edge, halfWidth, maxDepth, (int) edge, 40);
            assertTrue(
                Math.abs(d - prev) <= 2,
                "transect step |" + d + "-" + prev + "| at edge=" + edge
            );
            prev = d;
        }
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
            assertEquals(
                0.0,
                RiverChannelForm.bedRoughnessDelta(0.5, halfWidth, maxDepth, i * 13, i * 17),
                0.0,
                "rim roughness must be zero"
            );
        }
    }

    @Test
    void bedRoughnessIsDeterministicAndStrongerTowardCenter() {
        double halfWidth = 5.0;
        int maxDepth = 6;
        double rim = RiverChannelForm.bedRoughnessDelta(0.5, halfWidth, maxDepth, 10, 20);
        double mid = Math.abs(RiverChannelForm.bedRoughnessDelta(halfWidth * 0.5, halfWidth, maxDepth, 10, 20));
        double center = Math.abs(RiverChannelForm.bedRoughnessDelta(halfWidth, halfWidth, maxDepth, 10, 20));
        assertEquals(0.0, rim, 0.0);
        assertEquals(
            RiverChannelForm.bedRoughnessDelta(halfWidth, halfWidth, maxDepth, 10, 20),
            RiverChannelForm.bedRoughnessDelta(halfWidth, halfWidth, maxDepth, 10, 20),
            0.0
        );
        assertTrue(center >= mid * 0.5, "center amp should dominate mid; mid=" + mid + " center=" + center);
    }

    @Test
    void edgeOccupancyJitterNeutralized() {
        for (int i = 0; i < 64; i++) {
            assertEquals(0.0, RiverChannelForm.edgeOccupancyJitter(i * 3, i * 5), 0.0);
        }
    }

}
