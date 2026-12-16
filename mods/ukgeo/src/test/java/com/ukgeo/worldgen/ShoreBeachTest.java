package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

class ShoreBeachTest {
    private static final byte[] BODIES = {
        ShoreBeach.BODY_OPEN_COAST, ShoreBeach.BODY_ESTUARY, ShoreBeach.BODY_LARGE_LAKE,
        ShoreBeach.BODY_SMALL_POND, ShoreBeach.BODY_RIVERBANK
    };

    @Test
    void widthRangesMatchTheSpecification() {
        assertRange(ShoreBeach.BODY_OPEN_COAST, 2, 6);
        assertRange(ShoreBeach.BODY_ESTUARY, 2, 6);
        // Vanilla-style: inland water never gets sand (widths forced to 0).
        assertRange(ShoreBeach.BODY_LARGE_LAKE, 0, 0);
        assertRange(ShoreBeach.BODY_SMALL_POND, 0, 0);
        assertRange(ShoreBeach.BODY_RIVERBANK, 0, 0);
    }

    @Test
    void widthsStayInRangeUseItAndVarySmoothlyWithWorldPosition() {
        for (byte body : BODIES) {
            double min = Double.MAX_VALUE;
            double max = -Double.MAX_VALUE;
            double maxStep = 0.0;
            for (int x = -4000; x < 4000; x += 1) {
                int z = 3 * x + 17;
                double w = ShoreBeach.width(body, 0.5f, x, z);
                assertTrue(w >= ShoreBeach.minWidth(body) && w <= ShoreBeach.maxWidth(body), "width " + w);
                min = Math.min(min, w);
                max = Math.max(max, w);
                maxStep = Math.max(maxStep, Math.abs(w - ShoreBeach.width(body, 0.5f, x + 1, z)));
            }
            int span = ShoreBeach.maxWidth(body) - ShoreBeach.minWidth(body);
            if (span == 0) {
                assertEquals(ShoreBeach.minWidth(body), min, body + " inland width must stay fixed");
                assertEquals(ShoreBeach.maxWidth(body), max, body + " inland width must stay fixed");
            } else {
                assertTrue(min <= ShoreBeach.minWidth(body) + 0.25 * span, body + " never reaches narrow widths: " + min);
                assertTrue(max >= ShoreBeach.maxWidth(body) - 0.25 * span, body + " never reaches wide widths: " + max);
            }
            assertTrue(maxStep <= 1.0, body + " width is not coherent: step " + maxStep);
        }
    }

    /** Along most 96-block stretches of straight open coast the beach takes several distinct widths. */
    @Test
    void straightCoastsRarelyGetAUniformRing() {
        int lines = 0;
        int varied = 0;
        int uniform = 0;
        int[] seen = new int[ShoreBeach.MAX_WIDTH + 2];
        for (int z = -4000; z <= 4000; z += 97) {
            for (int x0 = -4000; x0 <= 4000; x0 += 389) {
                boolean[] widths = new boolean[ShoreBeach.MAX_WIDTH + 2];
                for (int x = x0; x < x0 + 96; x++) {
                    int w = (int) (ShoreBeach.width(ShoreBeach.BODY_OPEN_COAST, 1.0f, x, z) + 0.25);
                    widths[w] = true;
                    seen[w]++;
                }
                int distinct = 0;
                for (boolean b : widths) {
                    distinct += b ? 1 : 0;
                }
                lines++;
                uniform += distinct <= 1 ? 1 : 0;
                varied += distinct >= 3 ? 1 : 0;
            }
        }
        assertTrue(uniform <= 0.01 * lines, uniform + "/" + lines + " coast stretches have one constant width");
        assertTrue(varied >= 0.6 * lines, "only " + varied + "/" + lines + " coast stretches vary across 3+ widths");
        for (int w = 2; w <= ShoreBeach.MAX_WIDTH; w++) {
            assertTrue(seen[w] > 0, "open-coast width " + w + " never occurs: " + java.util.Arrays.toString(seen));
        }
    }

    @Test
    void widthIsDeterministicAndIndependentOfChunkLocalState() {
        for (int i = 0; i < 1000; i++) {
            int x = i * 37 - 18000;
            int z = i * -53 + 9000;
            assertEquals(ShoreBeach.width(ShoreBeach.BODY_OPEN_COAST, 0.3f, x, z), ShoreBeach.width(ShoreBeach.BODY_OPEN_COAST, 0.3f, x, z));
            assertEquals(ShoreBeach.sandDepth(x, z), ShoreBeach.sandDepth(x, z));
        }
    }

    @Test
    void sandDepthVariesSlightlyBetweenTwoAndFourBlocks() {
        int[] seen = new int[6];
        for (int x = -2000; x < 2000; x += 3) {
            int d = ShoreBeach.sandDepth(x, x / 2);
            assertTrue(d >= 2 && d <= 4, "depth " + d);
            seen[d]++;
        }
        assertTrue(seen[2] > 0 && seen[3] > 0 && seen[4] > 0, java.util.Arrays.toString(seen));
    }

    @Test
    void riseLimitNarrowsBeachesOnHillsAndCliffs() {
        assertEquals(ShoreBeach.STATE_BEACH, ShoreBeach.baseState(ShoreBeach.BODY_OPEN_COAST, 2.0f, 1.0f, 1, 0, 0));
        assertEquals(ShoreBeach.STATE_NONE, ShoreBeach.baseState(ShoreBeach.BODY_OPEN_COAST, 2.0f, 1.0f, 9, 0, 0));
        assertEquals(ShoreBeach.STATE_NONE, ShoreBeach.baseState(ShoreBeach.BODY_OPEN_COAST, 2.0f, 1.0f, -4, 0, 0));
        assertEquals(ShoreBeach.STATE_WATER, ShoreBeach.baseState(ShoreBeach.BODY_OPEN_COAST, 0.0f, 1.0f, 0, 0, 0));
        assertEquals(ShoreBeach.STATE_NONE, ShoreBeach.baseState(ShoreBeach.BODY_NONE, 2.0f, 1.0f, 0, 0, 0));
        assertEquals(ShoreBeach.STATE_NONE, ShoreBeach.baseState(ShoreBeach.BODY_OPEN_COAST, 13.0f, 1.0f, 0, 0, 0));
    }

    /** Per-chunk planning over overlapping windows must equal one global evaluation (no seams). */
    @Test
    void perChunkPlanningMatchesAGlobalEvaluation() {
        int size = 160;
        int origin = -80;
        float[] dist = new float[size * size];
        byte[] body = new byte[size * size];
        short[] waterY = new short[size * size];
        byte[] scale = new byte[size * size];
        int[] surface = new int[size * size];
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                int wx = origin + x;
                int wz = origin + z;
                double coast = 7 * Math.sin(wx / 11.0) + 4 * Math.sin(wx / 5.0);
                double pond = Math.hypot(wx - 30, wz - 40) - 6;
                double d = Math.min(Math.max(0.0, wz - coast), Math.max(0.0, pond));
                int i = z * size + x;
                dist[i] = d < 0.5 ? 0.0f : (float) d;
                body[i] = pond < wz - coast ? ShoreBeach.BODY_SMALL_POND : ShoreBeach.BODY_OPEN_COAST;
                waterY[i] = 64;
                scale[i] = 50;
                surface[i] = 64 + (int) Math.floor(d * 0.35) + ((wx * 7 + wz * 3) % 5 == 0 ? 1 : 0);
            }
        }
        byte[] globalState = new byte[size * size];
        for (int i = 0; i < globalState.length; i++) {
            globalState[i] = ShoreBeach.baseState(body[i], dist[i], scale[i] / 100.0f, surface[i] - waterY[i], origin + i % size, origin + i / size);
        }
        ShoreBeach.Cells global = new ShoreBeach.Cells() {
            @Override
            public byte state(int x, int z) {
                return globalState[(z - origin) * size + (x - origin)];
            }

            @Override
            public float dist(int x, int z) {
                return dist[(z - origin) * size + (x - origin)];
            }

            @Override
            public byte body(int x, int z) {
                return body[(z - origin) * size + (x - origin)];
            }
        };
        int border = 4;
        int gs = 16 + 2 * border;
        byte[] scratch = new byte[gs * gs];
        int sand = 0;
        for (int cz = -4; cz < 4; cz++) {
            for (int cx = -4; cx < 4; cx++) {
                int chunkMinX = cx * 16;
                int chunkMinZ = cz * 16;
                float[] d = new float[gs * gs];
                byte[] b = new byte[gs * gs];
                short[] w = new short[gs * gs];
                byte[] s = new byte[gs * gs];
                int[] sf = new int[gs * gs];
                for (int gz = 0; gz < gs; gz++) {
                    for (int gx = 0; gx < gs; gx++) {
                        int src = (chunkMinZ - border + gz - origin) * size + (chunkMinX - border + gx - origin);
                        d[gz * gs + gx] = dist[src];
                        b[gz * gs + gx] = body[src];
                        w[gz * gs + gx] = waterY[src];
                        s[gz * gs + gx] = scale[src];
                        sf[gz * gs + gx] = surface[src];
                    }
                }
                int[] out = new int[256];
                ShoreBeach.planChunk(chunkMinX, chunkMinZ, border, d, b, w, s, sf, new boolean[256], scratch, out);
                int[] expected = new int[256];
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int x = chunkMinX + lx;
                        int z = chunkMinZ + lz;
                        expected[lz * 16 + lx] = ShoreBeach.isSand(x, z, global, false) ? ShoreBeach.sandDepth(x, z) : 0;
                        sand += expected[lz * 16 + lx] > 0 ? 1 : 0;
                    }
                }
                assertArrayEquals(expected, out, "chunk " + cx + "," + cz);
            }
        }
        assertTrue(sand > 100, "fixture must contain beaches: " + sand);
    }


    /**
     * Cardinal gap-close stays; long diagonal bridges stay closed; stair notches on diagonal
     * shores fill via {@code fillsStairCorner} without re-enabling diagonal AXES.
     */
    @Test
    void gapCloseCardinalAndStairCorner() {
        // Cardinal: beach anchors at (-1,0) and (1,0), NEAR cell at (0,0) — gap closes (CLOSE_GAP=3).
        ShoreBeach.Cells cardinal = cells(
            Map.of(pack(0, 0), state(0, 0, ShoreBeach.STATE_NEAR, 2.0f, ShoreBeach.BODY_OPEN_COAST),
                pack(-1, 0), state(-1, 0, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_OPEN_COAST),
                pack(1, 0), state(1, 0, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_OPEN_COAST))
        );
        assertTrue(ShoreBeach.isSand(0, 0, cardinal, false), "cardinal gap must still close");

        // Long diagonal: beach anchors at (±2,±2), NEAR at (0,0) — must NOT close into a bridge.
        ShoreBeach.Cells diagonal = cells(
            Map.of(pack(0, 0), state(0, 0, ShoreBeach.STATE_NEAR, 2.0f, ShoreBeach.BODY_OPEN_COAST),
                pack(-2, -2), state(-2, -2, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_OPEN_COAST),
                pack(2, 2), state(2, 2, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_OPEN_COAST),
                pack(-2, 2), state(-2, 2, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_OPEN_COAST),
                pack(2, -2), state(2, -2, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_OPEN_COAST))
        );
        assertFalse(ShoreBeach.isSand(0, 0, diagonal, false), "diagonal gap must not close into a sand bridge");

        // Stair with mutual NEAR corners: beaches at (0,0) and (1,1); NEAR at (1,0) and (0,1).
        ShoreBeach.Cells stairNear = cells(
            Map.of(pack(0, 0), state(0, 0, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_OPEN_COAST),
                pack(1, 1), state(1, 1, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_RIVERBANK),
                pack(1, 0), state(1, 0, ShoreBeach.STATE_NEAR, 2.0f, ShoreBeach.BODY_OPEN_COAST),
                pack(0, 1), state(0, 1, ShoreBeach.STATE_NEAR, 2.0f, ShoreBeach.BODY_RIVERBANK))
        );
        assertTrue(ShoreBeach.isSand(1, 0, stairNear, false), "stair notch NEAR (1,0) must fill");
        assertTrue(ShoreBeach.isSand(0, 1, stairNear, false), "stair notch NEAR (0,1) must fill");

        // River stair: corner of the two beaches is WATER — G at (0,1) must still fill.
        //   S W
        //   G S
        ShoreBeach.Cells stairWater = cells(
            Map.of(pack(0, 0), state(0, 0, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_RIVERBANK),
                pack(1, 0), state(1, 0, ShoreBeach.STATE_WATER, 0.0f, ShoreBeach.BODY_RIVERBANK),
                pack(0, 1), state(0, 1, ShoreBeach.STATE_NEAR, 2.0f, ShoreBeach.BODY_RIVERBANK),
                pack(1, 1), state(1, 1, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_RIVERBANK))
        );
        assertTrue(ShoreBeach.isSand(0, 1, stairWater, false), "stair with WATER corner must fill G");

        assertFalse(ShoreBeach.isSand(0, 0, diagonal, false), "long diagonal must still not close");
    }

    /** One-wide shore sand with modest beach/water support must not be stripped as a thin strip. */
    @Test
    void normalOneWideShoreSandIsKept() {
        // Typical 1-wide shore: water on one side, beach along the shore, support ~3–4.
        ShoreBeach.Cells shore = cells(
            Map.of(pack(0, 0), state(0, 0, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_RIVERBANK),
                pack(-1, 0), state(-1, 0, ShoreBeach.STATE_WATER, 0.0f, ShoreBeach.BODY_RIVERBANK),
                pack(0, -1), state(0, -1, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_RIVERBANK),
                pack(0, 1), state(0, 1, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_RIVERBANK),
                pack(-1, -1), state(-1, -1, ShoreBeach.STATE_WATER, 0.0f, ShoreBeach.BODY_RIVERBANK),
                pack(-1, 1), state(-1, 1, ShoreBeach.STATE_WATER, 0.0f, ShoreBeach.BODY_RIVERBANK))
        );
        assertTrue(ShoreBeach.isSand(0, 0, shore, false), "1-wide shore with support>=3 must keep sand");

        // Truly isolated beach (support < 3) is still removed.
        ShoreBeach.Cells isolated = cells(
            Map.of(pack(0, 0), state(0, 0, ShoreBeach.STATE_BEACH, 1.0f, ShoreBeach.BODY_RIVERBANK),
                pack(-1, 0), state(-1, 0, ShoreBeach.STATE_WATER, 0.0f, ShoreBeach.BODY_RIVERBANK))
        );
        assertFalse(ShoreBeach.isSand(0, 0, isolated, false), "isolated beach with support<3 must be stripped");
    }

    private static long pack(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }

    private static record Cell(byte state, float dist, byte body) {
    }

    private static Cell state(int x, int z, byte st, float dist, byte body) {
        return new Cell(st, dist, body);
    }

    private static ShoreBeach.Cells cells(java.util.Map<Long, Cell> map) {
        return new ShoreBeach.Cells() {
            private Cell at(int x, int z) {
                return map.getOrDefault(pack(x, z), new Cell(ShoreBeach.STATE_NONE, ShoreBeach.NO_WATER, ShoreBeach.BODY_NONE));
            }

            @Override
            public byte state(int x, int z) {
                return at(x, z).state();
            }

            @Override
            public float dist(int x, int z) {
                return at(x, z).dist();
            }

            @Override
            public byte body(int x, int z) {
                return at(x, z).body();
            }
        };
    }

    private static void assertRange(byte body, int lo, int hi) {
        assertEquals(lo, ShoreBeach.minWidth(body));
        assertEquals(hi, ShoreBeach.maxWidth(body));
    }
}
