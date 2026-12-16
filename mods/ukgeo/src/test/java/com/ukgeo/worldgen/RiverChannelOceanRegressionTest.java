package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import com.ukgeo.worldgen.RiverOceanNodataRegressionTest.Col;
import com.ukgeo.worldgen.RiverOceanNodataRegressionTest.Harness;
import com.ukgeo.worldgen.RiverProfileAndLakeIntersectionTest.SyntheticGrid;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Hard rule: river GIS over represented ocean / NODATA never generates a river channel or trench.
 * Ocean columns keep {@code waterFloorY}; inland bowls and sea-level water-plane blending remain.
 */
class RiverChannelOceanRegressionTest {
    private static final int SEA = 64;

    @TempDir
    Path temp;

    @BeforeAll
    static void bootstrapMinecraft() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void validOnlyRiverIsUnaffectedByChannelEdgeMetric() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(20.0);
        g.stampStraightRiverZ(64, 8, 120, 5, 4, 201, SEA);
        keepTilesValid(g);
        Harness h = new Harness(g.writeTo(temp.resolve("valid_only")));
        for (int z = 40; z <= 88; z += 8) {
            for (int x = 56; x <= 72; x++) {
                UkGeoChunkGenerator.CombinedWaterField f = h.rig.generator().debugCombinedWaterField(h.rig.runtimeData(), x, z);
                int li = f.localIndex(x, z);
                assertEquals(f.shoreOrBankDistance(li), f.channelEdgeDistance(li), 0.0f, "Inland channel metric must equal dry-shore distance at (" + x + "," + z + ")");
            }
            assertBowl(h, true, z, 64, 5, "valid-only z=" + z);
        }
    }

    @Test
    void riverIntoInBoundsNodataKeepsInlandDepthJustAfterTheCoast() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(20.0);
        fillOceanNodata(g, 0, 127, 64, 127);
        fillLandBox(g, 0, 10, 116, 127, 16.0);
        fillLandBox(g, 117, 127, 116, 127, 16.0);
        g.stampStraightRiverZ(64, 8, 104, 5, 4, 202, SEA);
        keepTilesValid(g);
        Harness h = new Harness(g.writeTo(temp.resolve("into_nodata")));

        int inland = centreDepth(h, true, 36, 64);
        int midApproach = centreDepth(h, true, 48, 64);
        int justBefore = centreDepth(h, true, 62, 64);
        assertTrue(inland >= 3, "Inland reference channel must have a real bowl, depth=" + inland);
        assertTrue(midApproach >= 2, "Mid-approach channel must remain wet, depth=" + midApproach);
        assertTrue(justBefore >= 1, "Mouth must stay wet before coast, depth=" + justBefore);
        // Mouth taper may shoal toward the shelf; inland bowl stays deep.
        assertTrue(justBefore <= inland, "Mouth should not deepen vs inland: inland=" + inland + " before=" + justBefore);
        assertBowl(h, true, 36, 64, 5, "into-nodata inland");
        for (int z : new int[]{67, 80, 96}) {
            Col c = h.col(64, z);
            assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, c.fieldKind(), "Expected KIND_OCEAN over NODATA at z=" + z);
            // Estuary may raise floor toward shelf; never carve a trench below open-ocean floor.
            assertTrue(c.terrainTop() >= c.origTop() - 1, "Ocean∪river must not carve a trench at z=" + z);
            assertTrue(c.terrainTop() <= SEA - 1, "Ocean∪river stays submerged at z=" + z);
            assertEquals(SEA, c.plannedWaterY(), "Ocean water plane at z=" + z);
        }
        // One waterbody through the mouth: the centreline bed neither ends abruptly nor rises as a ridge.
        // Longer coastal shelf (radius 48) allows ~3-block neighbour steps mid-shelf.
        int previousTop = h.col(64, 56).terrainTop();
        for (int z = 57; z <= 100; z++) {
            int top = h.col(64, z).terrainTop();
            assertTrue(Math.abs(top - previousTop) <= 6, "Mouth bed step at z=" + z + ": " + previousTop + " -> " + top);
            previousTop = top;
        }
        assertCentreline(h, true, 64, 30, 62, "into-nodata inland");
    }

    @Test
    void riverCrossingNegativeBathymetryKeepsBowlAndHeightStates() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(20.0);
        for (int z = 64; z < 96; z++) {
            for (int x = 0; x < 128; x++) {
                setRawDm(g, x, z, (short) (-10 - (z - 64) * 2));
            }
        }
        fillOceanNodata(g, 0, 127, 96, 127);
        fillLandBox(g, 0, 10, 116, 127, 16.0);
        g.stampStraightRiverZ(64, 8, 110, 5, 4, 203, SEA);
        keepTilesValid(g);
        Harness h = new Harness(g.writeTo(temp.resolve("neg_bathy")));
        assertEquals(R16HeightTileLayer.HeightSampleState.NEGATIVE_BATHY, h.col(64, 72).hState());
        assertEquals(R16HeightTileLayer.HeightSampleState.NODATA, h.col(64, 100).hState());
        int inland = centreDepth(h, true, 36, 64);
        assertTrue(inland >= 3, "Inland reference must keep a bowl, depth=" + inland);
        assertBowl(h, true, 36, 64, 5, "neg-bathy inland");
        for (int z : new int[]{68, 76, 88, 100}) {
            Col c = h.col(64, z);
            assertTrue(c.fieldKind() == UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, "Ocean kind at z=" + z);
            RiverOceanNodataRegressionTest.assertMouthBlendsIntoSeabed(c, "Neg-bathy∪river must keep ocean floor at z=" + z);
            assertEquals(SEA, c.plannedWaterY());
        }
        assertCentreline(h, true, 64, 30, 62, "neg-bathy inland");
    }

    @Test
    void channelExtendedIntoOceanMergesIntoOceanFloorWithoutSill() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(20.0);
        fillOceanNodata(g, 0, 127, 48, 127);
        fillLandBox(g, 0, 8, 120, 127, 16.0);
        g.stampStraightRiverZ(64, 4, 80, 5, 4, 204, SEA);
        keepTilesValid(g);
        Harness h = new Harness(g.writeTo(temp.resolve("extended")));
        assertBowl(h, true, 24, 64, 5, "extended inland");
        // Ocean starts at z=48; river stamp ends ~80. Overlap must not trench; past the raster stays ocean floor.
        for (int z = 56; z <= 110; z++) {
            Col c = h.col(64, z);
            if (c.fieldKind() == UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN) {
                RiverOceanNodataRegressionTest.assertMouthBlendsIntoSeabed(c, "Open ocean / ocean∪river floor at z=" + z);
            }
        }
        assertCentreline(h, true, 64, 24, 46, "extended inland");
    }

    @Test
    void angledEntryKeepsBowlAcrossTheCoast() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(20.0);
        for (int z = 0; z < 128; z++) {
            for (int x = 0; x < 128; x++) {
                if (x + z >= 128) {
                    setRawDm(g, x, z, R16HeightTileLayer.NODATA);
                }
            }
        }
        fillLandBox(g, 120, 127, 120, 127, 15.0);
        g.stampLineRiver(16, 16, 104, 104, 5, 4, 205, SEA);
        keepTilesValid(g);
        Harness h = new Harness(g.writeTo(temp.resolve("angled")));
        int inlandDepth = SEA - h.col(40, 40).terrainTop();
        assertTrue(inlandDepth >= 3, "Inland diagonal reference must be a real channel, depth=" + inlandDepth);
        for (int i = 44; i <= 96; i++) {
            Col c = h.col(i, i);
            assertEquals(SEA, c.plannedWaterY(), "Continuous water on diagonal at " + i);
            assertTrue(c.terrainTop() <= c.origTop() + 1, "No large raised bed on diagonal at " + i);
            if (c.hState() == R16HeightTileLayer.HeightSampleState.VALID
                && c.fieldKind() == UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER) {
                int distToOceanDiag = 128 - (i + i); // NODATA when x+z >= 128
                if (distToOceanDiag > 28) {
                    assertTrue(SEA - c.terrainTop() >= inlandDepth - 1, "Inland diagonal keeps bowl at " + i);
                } else {
                    assertTrue(SEA - c.terrainTop() >= 1, "Mouth diagonal stays wet at " + i);
                }
            } else if (c.fieldKind() == UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN) {
                // Estuary may raise the open-ocean floor toward the coastal shelf.
                assertTrue(c.terrainTop() <= SEA - 1, "Ocean∪river diagonal stays submerged at " + i);
            }
        }
        // Inland cross-section only (still on VALID land, outside mouth taper).
        int centre = 40;
        int edgeTop = h.col(centre - 3, centre + 3).terrainTop();
        Col centreCol = h.col(centre, centre);
        assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER, centreCol.fieldKind());
        assertTrue(centreCol.terrainTop() < edgeTop, "Inland diagonal centre deeper than edge at " + centre);
    }

    @Test
    void broadEstuaryReachesFullDepthAndStaysContinuous() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(18.0);
        fillOceanNodata(g, 0, 127, 64, 127);
        fillLandBox(g, 0, 6, 120, 127, 14.0);
        fillLandBox(g, 121, 127, 120, 127, 14.0);
        g.stampStraightRiverZ(64, 8, 110, 14, 6, 206, SEA);
        keepTilesValid(g);
        Harness h = new Harness(g.writeTo(temp.resolve("broad")));
        int inland = centreDepth(h, true, 40, 64);
        assertTrue(inland >= 5, "Broad estuary must be deep inland, depth=" + inland);
        assertBowl(h, true, 40, 64, 14, "broad inland z=40");
        assertTrue(centreDepth(h, true, 40, 64) >= inland - 1, "Broad estuary keeps inland depth at z=40");
        // Near-coast mouth tapers toward the shelf; stay wet and continuous rather than full inland depth.
        assertTrue(centreDepth(h, true, 60, 64) >= 1, "Broad mouth stays wet at z=60");
        for (int z : new int[]{68, 80}) {
            Col c = h.col(64, z);
            assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, c.fieldKind());
            assertTrue(c.terrainTop() >= c.origTop() - 1, "Broad estuary ocean∪river must not trench at z=" + z);
            assertTrue(c.terrainTop() <= SEA - 1, "Broad estuary ocean stays submerged at z=" + z);
        }
        assertCentreline(h, true, 64, 30, 62, "broad inland");
    }

    @Test
    void narrowMouthHasNoDryGapOrSill() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(16.0);
        fillOceanNodata(g, 0, 127, 64, 127);
        fillLandBox(g, 0, 10, 116, 127, 14.0);
        g.stampStraightRiverZ(64, 8, 80, 1, 2, 207, SEA);
        keepTilesValid(g);
        Harness h = new Harness(g.writeTo(temp.resolve("narrow")));
        for (int z = 40; z <= 84; z++) {
            Col c = h.col(64, z);
            assertEquals(SEA, c.plannedWaterY(), "Narrow mouth water continuous at z=" + z);
            assertTrue(c.terrainTop() < SEA, "Narrow mouth has no dry gap at z=" + z + ", top=" + c.terrainTop());
            if (c.fieldKind() == UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN) {
                RiverOceanNodataRegressionTest.assertMouthBlendsIntoSeabed(c, "Narrow mouth ocean∪river keeps ocean floor at z=" + z);
            } else {
                assertTrue(c.terrainTop() <= 62, "Narrow inland mouth must not shoal at z=" + z + ", top=" + c.terrainTop());
            }
        }
        assertCentreline(h, true, 64, 40, 62, "narrow inland");
    }

    @Test
    void riverParallelToCoastStraddlingTheShorelineHasNoInternalBank() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(20.0);
        fillOceanNodata(g, 0, 127, 64, 127);
        fillLandBox(g, 0, 10, 116, 127, 16.0);
        g.stampStraightRiverX(8, 120, 64, 5, 4, 208, SEA);
        keepTilesValid(g);
        Harness h = new Harness(g.writeTo(temp.resolve("parallel")));
        for (int x : new int[]{40, 56, 72}) {
            // Landward half (VALID river) keeps a bowl; seaward half is open ocean floor (union).
            Col landward = h.col(x, 62);
            Col seaward = h.col(x, 66);
            assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER, landward.fieldKind());
            assertTrue(landward.plannedWaterY() - landward.terrainTop() >= 2, "Landward parallel river keeps depth at x=" + x);
            assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, seaward.fieldKind());
            RiverOceanNodataRegressionTest.assertMouthBlendsIntoSeabed(seaward, "Seaward parallel ocean∪river keeps ocean floor at x=" + x);
        }
    }

    @Test
    void channelCrossingChunkAndTileSeamsIsOrderIndependent() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 192, 128, 64, 4);
        g.fillHeightMetres(20.0);
        fillOceanNodata(g, 64, 191, 0, 127);
        fillLandBox(g, 180, 191, 0, 127, 16.0);
        g.stampStraightRiverX(8, 150, 64, 6, 5, 209, SEA);
        keepTilesValid(g);
        Path dir = g.writeTo(temp.resolve("seams"));
        Harness forward = new Harness(dir);
        Harness reverse = new Harness(dir);
        for (int cx = 1; cx <= 8; cx++) {
            for (int cz = 2; cz <= 5; cz++) {
                forward.ensureChunk(cx, cz);
            }
        }
        for (int cx = 8; cx >= 1; cx--) {
            for (int cz = 5; cz >= 2; cz--) {
                reverse.ensureChunk(cx, cz);
            }
        }
        for (int z = 48; z <= 80; z++) {
            for (int x = 24; x <= 136; x++) {
                Col cf = forward.col(x, z);
                Col cr = reverse.col(x, z);
                assertEquals(cf.terrainTop(), cr.terrainTop(), "Chunk-order terrainTop mismatch at (" + x + "," + z + ")");
                assertEquals(cf.plannedWaterY(), cr.plannedWaterY(), "Chunk-order water mismatch at (" + x + "," + z + ")");
            }
        }
        for (int x : new int[]{24, 40}) {
            assertBowl(forward, false, x, 64, 6, "seam inland x=" + x);
        }
        assertTrue(centreDepth(forward, false, 56, 64) >= 1, "Near-mouth seam stays wet at x=56");
        for (int x : new int[]{65, 80, 127, 128}) {
            Col c = forward.col(x, 64);
            if (c.fieldKind() == UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN) {
                RiverOceanNodataRegressionTest.assertMouthBlendsIntoSeabed(c, "Seam ocean∪river keeps ocean floor at x=" + x);
            }
        }
        assertCentreline(forward, false, 64, 24, 62, "seam inland");
    }

    @Test
    void differentBakedWaterElevationsMeetSeaLevelWithoutLosingTheBowl() throws Exception {
        for (int baked : new int[]{68, 62}) {
            SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
            g.fillHeightMetres(baked > SEA ? 25.0 : 10.0);
            fillOceanNodata(g, 0, 127, 72, 127);
            fillLandBox(g, 0, 10, 116, 127, 16.0);
            g.stampStraightRiverZ(64, 8, 108, 5, 4, 210 + baked, baked);
            keepTilesValid(g);
            Harness h = new Harness(g.writeTo(temp.resolve("baked_" + baked)));
            int prevW = h.col(64, 40).plannedWaterY();
            for (int z = 41; z <= 100; z++) {
                Col c = h.col(64, z);
                assertTrue(Math.abs(c.plannedWaterY() - prevW) <= 1, "Water meets sea level smoothly at z=" + z + " baked=" + baked);
                prevW = c.plannedWaterY();
                if (c.fieldKind() == UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER) {
                    int depth = c.plannedWaterY() - c.terrainTop();
                    int distToOcean = 72 - z;
                    if (distToOcean > 28) {
                        assertTrue(depth >= 3, "Inland centre keeps bowl at z=" + z + " baked=" + baked);
                    } else {
                        assertTrue(depth >= 1, "Mouth centre stays wet at z=" + z + " baked=" + baked);
                    }
                } else if (c.fieldKind() == UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN) {
                    assertTrue(c.terrainTop() <= SEA - 1, "Ocean∪river stays submerged at z=" + z + " baked=" + baked);
                }
            }
            assertEquals(SEA, h.col(64, 80).plannedWaterY());
            assertCentreline(h, true, 64, 40, 70, "baked=" + baked);
        }
    }

    /** Cross-section through the channel: wet, centre deeper than edges, no raised internal bank. */
    private static void assertBowl(Harness h, boolean alongX, int fixed, int centre, int hw, String label) {
        int[] tops = new int[2 * hw + 1];
        boolean[] shapedByChannel = new boolean[2 * hw + 1];
        for (int k = -hw; k <= hw; k++) {
            Col c = alongX ? h.col(centre + k, fixed) : h.col(fixed, centre + k);
            assertTrue(c.plannedWaterY() > c.terrainTop(), label + ": dry cell inside channel at offset " + k);
            assertTrue(c.hState() == R16HeightTileLayer.HeightSampleState.VALID || c.terrainTop() <= c.origTop(), label + ": raised ocean floor at offset " + k);
            tops[k + hw] = c.terrainTop();
            shapedByChannel[k + hw] = c.hState() == R16HeightTileLayer.HeightSampleState.VALID || c.terrainTop() < c.origTop();
        }
        int centreTop = tops[hw];
        Col centreCol = alongX ? h.col(centre, fixed) : h.col(fixed, centre);
        if (hw > 1 && centreTop < centreCol.origTop()) {
            // Where the existing ocean floor is already deeper than the bowl it owns the bed (flat section).
            assertTrue(centreTop < tops[0] || centreTop < tops[2 * hw], label + ": centre not deeper than edges " + java.util.Arrays.toString(tops));
        }
        for (int k = 1; k <= hw; k++) {
            // Plain ocean floor (not carved by the channel) keeps the ocean system's own bathymetry.
            // Edge jitter + bed roughness may raise/lower a neighbour by up to ~2 on the bowl floor.
            if (shapedByChannel[hw + k - 1]) {
                assertTrue(tops[hw + k] >= tops[hw + k - 1] - 2, label + ": raised internal bank east/south " + java.util.Arrays.toString(tops));
            }
            if (shapedByChannel[hw - k + 1]) {
                assertTrue(tops[hw - k] >= tops[hw - k + 1] - 2, label + ": raised internal bank west/north " + java.util.Arrays.toString(tops));
            }
        }
    }

    private static int centreDepth(Harness h, boolean alongX, int fixed, int centre) {
        Col c = alongX ? h.col(centre, fixed) : h.col(fixed, centre);
        return c.plannedWaterY() - c.terrainTop();
    }

    /** Along-flow centreline: continuous water, no sill, no vertical steps. */
    private static void assertCentreline(Harness h, boolean flowAlongZ, int centre, int from, int to, String label) {
        int prevTop = Integer.MIN_VALUE;
        int prevPrevTop = Integer.MIN_VALUE;
        boolean prevShaped = true;
        for (int t = from; t <= to; t++) {
            Col c = flowAlongZ ? h.col(centre, t) : h.col(t, centre);
            assertTrue(c.plannedWaterY() > c.terrainTop(), label + ": dry centreline at " + t);
            boolean shaped = c.hState() == R16HeightTileLayer.HeightSampleState.VALID || c.terrainTop() < c.origTop();
            if (!shaped && !prevShaped) {
                // Both cells are plain ocean floor owned by the ocean bathymetry system.
                prevPrevTop = Integer.MIN_VALUE;
                prevTop = c.terrainTop();
                continue;
            }
            prevShaped = shaped;
            if (prevTop != Integer.MIN_VALUE) {
                assertTrue(Math.abs(c.terrainTop() - prevTop) <= 2, label + ": vertical step on centreline at " + t + " (" + prevTop + " -> " + c.terrainTop() + ")");
            }
            if (prevPrevTop != Integer.MIN_VALUE) {
                assertFalse(prevTop > prevPrevTop && prevTop > c.terrainTop() && prevTop - Math.min(prevPrevTop, c.terrainTop()) >= 2,
                    label + ": sill on centreline at " + (t - 1));
            }
            prevPrevTop = prevTop;
            prevTop = c.terrainTop();
        }
    }

    /** An all-NODATA tile loads as EMPTY_TILE (never ocean); keep a tiny far-corner islet so it stays represented ocean. */
    private static void keepTilesValid(SyntheticGrid g) {
        for (int tz = 0; tz < g.depth / g.tileSize; tz++) {
            for (int tx = 0; tx < g.width / g.tileSize; tx++) {
                int x0 = g.minX + tx * g.tileSize + (tx % 2 == 0 ? 0 : g.tileSize - 4);
                int z0 = g.minZ + tz * g.tileSize + (tz % 2 == 0 ? 0 : g.tileSize - 4);
                boolean anyData = false;
                for (int z = tz * g.tileSize; z < (tz + 1) * g.tileSize && !anyData; z++) {
                    for (int x = tx * g.tileSize; x < (tx + 1) * g.tileSize; x++) {
                        if (g.heightDm[z * g.width + x] != R16HeightTileLayer.NODATA) {
                            anyData = true;
                            break;
                        }
                    }
                }
                if (!anyData) {
                    fillLandBox(g, x0, x0 + 3, z0, z0 + 3, 12.0);
                }
            }
        }
    }

    private static void fillOceanNodata(SyntheticGrid g, int x0, int x1, int z0, int z1) {
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                setRawDm(g, x, z, R16HeightTileLayer.NODATA);
            }
        }
    }

    private static void fillLandBox(SyntheticGrid g, int x0, int x1, int z0, int z1, double metres) {
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                g.setHeightMetres(x, z, metres);
            }
        }
    }

    private static void setRawDm(SyntheticGrid g, int wx, int wz, short raw) {
        int gx = wx - g.minX;
        int gz = wz - g.minZ;
        if (gx >= 0 && gx < g.width && gz >= 0 && gz < g.depth) {
            g.heightDm[gz * g.width + gx] = raw;
        }
    }
}
