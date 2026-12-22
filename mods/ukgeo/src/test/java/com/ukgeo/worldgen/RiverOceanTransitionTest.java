package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RiverOceanTransitionTest {
    @Test
    void blendBedTowardOceanFloorLerpsAtZeroHalfOne() {
        assertEquals(80, RiverOceanTransition.blendBedTowardOceanFloor(80, 50, 0.0f));
        assertEquals(50, RiverOceanTransition.blendBedTowardOceanFloor(80, 50, 1.0f));
        int mid = RiverOceanTransition.blendBedTowardOceanFloor(80, 50, 0.5f);
        assertTrue(mid > 50 && mid < 80, "mid should be between beds; got " + mid);
        // smoothstep(0.5)=0.5 → exact midpoint
        assertEquals(65, mid);
    }

    @Test
    void mouthBlendSpanWaterfallShortVsNearSeaLong() {
        int sea = 64;
        assertEquals(
            RiverOceanTransition.WATERFALL_BLEND_RADIUS,
            RiverOceanTransition.mouthBlendSpan(sea + 20, sea, 4),
            1e-9
        );
        double nearSea = RiverOceanTransition.mouthBlendSpan(sea + 2, sea, 4);
        assertTrue(nearSea > RiverOceanTransition.WATERFALL_BLEND_RADIUS);
        assertTrue(nearSea >= RiverOceanTransition.DEFAULT_BLEND_RADIUS);
        assertTrue(nearSea <= 40.0);
        // elev gap exactly WATERFALL_ELEV_GAP keeps long span (strict >)
        double atGap = RiverOceanTransition.mouthBlendSpan(sea + RiverOceanTransition.WATERFALL_ELEV_GAP, sea, 4);
        assertTrue(atGap > RiverOceanTransition.WATERFALL_BLEND_RADIUS);
    }

    @Test
    void mouthHalfWidthFlares() {
        assertEquals(4, RiverOceanTransition.mouthHalfWidth(4, 0.0f));
        int flared = RiverOceanTransition.mouthHalfWidth(4, 1.0f);
        assertTrue(flared > 4, "full mouth should flare; got " + flared);
        assertTrue(RiverOceanTransition.mouthHalfWidth(4, 0.5f) >= 4);
        assertEquals(1, RiverOceanTransition.mouthHalfWidth(0, 0.0f));
    }

    @Test
    void mouthChannelDepthFollowsTheShoreSlope() {
        assertEquals(6, RiverOceanTransition.mouthChannelDepth(6, 3.0, 0.0f));
        // Fully blended: the bank slope from dry land, independent of the inland bowl.
        assertEquals(1, RiverOceanTransition.mouthChannelDepth(6, 0.5, 1.0f));
        int far = RiverOceanTransition.mouthChannelDepth(2, 12.0, 1.0f);
        assertEquals((int) Math.round(RiverOceanTransition.shoreSlopeDepth(12.0)), far);
        assertTrue(far >= 7, "a bank beside deep tidal water keeps sloping down, far=" + far);
        int mid = RiverOceanTransition.mouthChannelDepth(6, 0.5, 0.5f);
        assertTrue(mid > 1 && mid < 6, "mid=" + mid);
    }

    @Test
    void estuaryOceanFloorRaisesFloor() {
        int open = 10;
        int shallow = 62;
        assertEquals(open, RiverOceanTransition.estuaryOceanFloor(open, shallow, 0.0f));
        assertEquals(shallow, RiverOceanTransition.estuaryOceanFloor(open, shallow, 1.0f));
        int mid = RiverOceanTransition.estuaryOceanFloor(open, shallow, 0.5f);
        assertTrue(mid > open && mid < shallow, "mid=" + mid);
        // Never lowers below open ocean floor when shallow is deeper (lower Y)
        assertEquals(open, RiverOceanTransition.estuaryOceanFloor(open, 5, 1.0f));
    }

    @Test
    void helpersAreDeterministic() {
        for (int i = 0; i < 5; i++) {
            assertEquals(65, RiverOceanTransition.blendBedTowardOceanFloor(80, 50, 0.5f));
            assertEquals(
                RiverOceanTransition.mouthBlendSpan(66, 64, 4),
                RiverOceanTransition.mouthBlendSpan(66, 64, 4),
                0.0
            );
            assertEquals(RiverOceanTransition.mouthHalfWidth(5, 0.75f), RiverOceanTransition.mouthHalfWidth(5, 0.75f));
            assertEquals(RiverOceanTransition.mouthChannelDepth(6, 4.0, 0.4f), RiverOceanTransition.mouthChannelDepth(6, 4.0, 0.4f));
            assertEquals(
                RiverOceanTransition.estuaryOceanFloor(12, 62, 0.3f),
                RiverOceanTransition.estuaryOceanFloor(12, 62, 0.3f)
            );
            assertEquals(
                RiverOceanTransition.oceanMouthWeight(4.0, 24.0),
                RiverOceanTransition.oceanMouthWeight(4.0, 24.0),
                0.0f
            );
            assertEquals(
                RiverOceanTransition.mouthBankReach(8.0, 0.6f),
                RiverOceanTransition.mouthBankReach(8.0, 0.6f),
                0.0
            );
        }
    }
}
