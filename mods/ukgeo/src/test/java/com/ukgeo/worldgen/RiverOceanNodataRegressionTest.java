package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.ukgeo.worldgen.RiverProfileAndLakeIntersectionTest.SyntheticGrid;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RiverOceanNodataRegressionTest {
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
    void riverCrossingIntoInBoundsOceanNodataHasNoInternalBankOrRidge() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(22.0); // land ~ Y=71
        fillOceanNodata(g, 0, 127, 64, 127);
        // Ensure bottom tiles (z=64..127) also contain a small far-shore headland so they are valid data tiles, not EMPTY_TILE.
        fillLandBox(g, 0, 12, 112, 127, 18.0);
        fillLandBox(g, 115, 127, 112, 127, 18.0);
        g.stampStraightRiverZ(64, 12, 100, 3, 3, 101, 64);

        Harness h = new Harness(g.writeTo(temp.resolve("nodata_cross")));
        for (int z = 48; z <= 80; z++) {
            Col c = h.col(64, z);
            if (z < 64) {
                assertEquals(R16HeightTileLayer.HeightSampleState.VALID, c.hState);
                assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER, c.fieldKind, "Expected KIND_RIVER at z=" + z);
                assertTrue(c.rs.hasWater(), "Expected wet river at z=" + z);
                assertEquals(64, c.plannedWaterY, "Expected continuous Y=64 water at z=" + z);
                assertTrue(c.shoreDist >= 2.5f, "River centerline must not see ocean NODATA as dry shoreline at z=" + z + ", got " + c.shoreDist);
                assertTrue(c.terrainTop <= 62, "River mouth must not shoal into a depth-1 lip at z=" + z + ", got top=" + c.terrainTop);
                assertTrue(c.terrainTop <= c.origTop, "River mouth must not raise bed above original surface at z=" + z);
            } else {
                assertEquals(R16HeightTileLayer.HeightSampleState.NODATA, c.hState);
                assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, c.fieldKind, "Expected KIND_OCEAN in NODATA at z=" + z);
                assertFalse(c.hasHeightData, "Ocean NODATA column must have hasHeightData=false");
                // WG3.7: river ∪ ocean share one floor — overlapping river must not trench the open-ocean seabed.
                assertMouthBlendsIntoSeabed(c, "Ocean∪river column must keep open-ocean floor at z=" + z);
                assertEquals(64, c.plannedWaterY, "Ocean column must fill to seaLevel=64");
            }
        }
    }

    @Test
    void obliqueRiverOceanIntersectionIsContinuousAndRidgeFree() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(20.0);
        for (int z = 0; z < 128; z++) {
            for (int x = 0; x < 128; x++) {
                if (x + z >= 132) {
                    setRawDm(g, x, z, R16HeightTileLayer.NODATA);
                }
            }
        }
        // Keep bottom-right tile non-empty with a small far-corner island far from the river mouth.
        fillLandBox(g, 118, 127, 118, 127, 15.0);
        g.stampLineRiver(24, 24, 96, 96, 3, 3, 102, 64);

        Harness h = new Harness(g.writeTo(temp.resolve("oblique_cross")));
        for (int i = 45; i <= 80; i++) {
            Col c = h.col(i, i);
            assertEquals(64, c.plannedWaterY, "Continuous water across oblique river/ocean intersection at (" + i + "," + i + ")");
            assertTrue(c.terrainTop <= 62, "No shallow sill or dry ridge on oblique centerline at (" + i + "," + i + "), top=" + c.terrainTop);
            assertTrue(c.terrainTop <= c.origTop, "No raised bed at (" + i + "," + i + ")");
            assertNotEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_DRY, c.fieldKind);
        }
    }

    @Test
    void riverRunningAlongCoastUnionsCleanlyWithoutSeawardBank() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(22.0);
        fillOceanNodata(g, 0, 127, 64, 127);
        fillLandBox(g, 0, 10, 116, 127, 16.0);
        fillLandBox(g, 116, 127, 116, 127, 16.0);
        // River runs E-W at z=61 (hw=3 -> z=58..63 wet river directly abutting z=64 ocean).
        g.stampStraightRiverX(20, 108, 61, 3, 3, 103, 64);

        Harness h = new Harness(g.writeTo(temp.resolve("along_coast")));
        for (int z = 58; z <= 68; z++) {
            Col c = h.col(64, z);
            assertEquals(64, c.plannedWaterY, "Expected continuous water sheet across coastal river into ocean at z=" + z);
            assertTrue(c.terrainTop < 64, "Must have no dry bank between coastal river and ocean at z=" + z + ", top=" + c.terrainTop);
            if (z < 64) {
                assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER, c.fieldKind);
            } else {
                assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, c.fieldKind);
            }
        }
        // Landward bank (z=55..57) still slopes gently upward into land.
        assertTrue(h.col(64, 57).terrainTop >= 64);
        assertTrue(h.col(64, 54).terrainTop >= h.col(64, 57).terrainTop);
    }

    @Test
    void riverCrossingNegativeBathymetryPreservesHeightStateDistinctionAndUnions() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(20.0);
        for (int z = 64; z < 88; z++) {
            for (int x = 0; x < 128; x++) {
                setRawDm(g, x, z, (short) (-15 - (z - 64) * 3));
            }
        }
        fillOceanNodata(g, 0, 127, 88, 127);
        g.stampStraightRiverZ(64, 16, 104, 3, 3, 104, 64);

        Harness h = new Harness(g.writeTo(temp.resolve("neg_bathy")));
        Col landRiver = h.col(64, 63);
        Col negBathy = h.col(64, 70);
        Col nodataSea = h.col(64, 96);

        assertEquals(R16HeightTileLayer.HeightSampleState.VALID, landRiver.hState);
        assertEquals(R16HeightTileLayer.HeightSampleState.NEGATIVE_BATHY, negBathy.hState, "Must preserve NEGATIVE_BATHY distinction");
        assertEquals(R16HeightTileLayer.HeightSampleState.NODATA, nodataSea.hState, "Must preserve NODATA distinction");

        assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER, landRiver.fieldKind);
        assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, negBathy.fieldKind);
        assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, nodataSea.fieldKind);

        assertTrue(landRiver.terrainTop <= 62, "No false bank lip before negative bathymetry");
        assertEquals(64, landRiver.plannedWaterY);
        assertEquals(64, negBathy.plannedWaterY);
        assertEquals(64, nodataSea.plannedWaterY);
    }

    @Test
    void riverEnteringOceanAtDifferentBakedWaterYTransitionsSmoothlyToSeaLevel() throws Exception {
        // Case A: Baked river water Y above sea level (68 -> 64)
        SyntheticGrid gHigh = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        gHigh.fillHeightMetres(25.0);
        fillOceanNodata(gHigh, 0, 127, 72, 127);
        fillLandBox(gHigh, 0, 12, 116, 127, 20.0);
        fillLandBox(gHigh, 115, 127, 116, 127, 20.0);
        gHigh.stampStraightRiverZ(64, 16, 92, 3, 3, 105, 68);

        Harness hHigh = new Harness(gHigh.writeTo(temp.resolve("baked_high")));
        assertEquals(68, hHigh.col(64, 40).plannedWaterY, "Inland river keeps baked water Y=68");
        assertEquals(64, hHigh.col(64, 71).plannedWaterY, "River cell touching ocean reaches seaLevel=64");
        assertEquals(64, hHigh.col(64, 72).plannedWaterY, "Ocean cell is at seaLevel=64");
        int prevW = hHigh.col(64, 48).plannedWaterY;
        for (int z = 49; z <= 75; z++) {
            int curW = hHigh.col(64, z).plannedWaterY;
            assertTrue(curW <= prevW, "Water Y must step monotonically down toward sea level: z=" + z + " prev=" + prevW + " cur=" + curW);
            assertTrue(prevW - curW <= 1, "No abrupt >1-block water step at z=" + z + ": prev=" + prevW + " cur=" + curW);
            prevW = curW;
        }

        // Case B: Baked river water Y below sea level (62 -> 64)
        SyntheticGrid gLow = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        gLow.fillHeightMetres(10.0);
        fillOceanNodata(gLow, 0, 127, 72, 127);
        fillLandBox(gLow, 0, 12, 116, 127, 10.0);
        fillLandBox(gLow, 115, 127, 116, 127, 10.0);
        gLow.stampStraightRiverZ(64, 16, 92, 3, 3, 106, 62);

        Harness hLow = new Harness(gLow.writeTo(temp.resolve("baked_low")));
        assertEquals(62, hLow.col(64, 40).plannedWaterY, "Inland low-lying river keeps baked water Y=62");
        assertEquals(64, hLow.col(64, 71).plannedWaterY, "River cell touching ocean rises smoothly to seaLevel=64");
        prevW = hLow.col(64, 48).plannedWaterY;
        for (int z = 49; z <= 75; z++) {
            int curW = hLow.col(64, z).plannedWaterY;
            assertTrue(curW >= prevW && curW - prevW <= 1, "Smooth upward transition to seaLevel=64 at z=" + z + ": prev=" + prevW + " cur=" + curW);
            prevW = curW;
        }
    }

    @Test
    void riverPassingThroughValidNodataValidHeightmapTransition() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(18.0);
        fillOceanNodata(g, 0, 127, 52, 75); // In-bounds NODATA inlet across z=52..75
        g.stampStraightRiverZ(64, 16, 112, 3, 3, 107, 64);

        Harness h = new Harness(g.writeTo(temp.resolve("valid_nodata_valid")));
        for (int z = 40; z <= 88; z++) {
            Col c = h.col(64, z);
            assertEquals(64, c.plannedWaterY, "Continuous water across VALID->NODATA->VALID at z=" + z);
            if (z >= 52 && z <= 75) {
                assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, c.fieldKind);
                assertFalse(c.hasHeightData);
                assertMouthBlendsIntoSeabed(c, "Ocean∪river inlet must keep open-ocean floor at z=" + z);
            } else {
                assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER, c.fieldKind);
                assertTrue(c.hasHeightData);
                assertTrue(c.terrainTop <= 62, "No false bank lip on inland river at z=" + z + ", top=" + c.terrainTop);
            }
        }
    }

    @Test
    void oceanAtChunkAndTileBoundariesIsDeterministic() throws Exception {
        // 192x128 => tilesX=3, tilesZ=2 => loose .r16 tiles; tile seam at x=64 and x=128, chunk seams every 16 blocks.
        // Also test 128x128 => packed .r16rg regions with tile seam at x=64 and z=64.
        for (int width : new int[]{128, 192}) {
            SyntheticGrid g = new SyntheticGrid(0, 0, width, 128, 64, 4);
            g.fillHeightMetres(20.0);
            // Ocean starts exactly on tile & chunk boundary x=64 for z=16..111 (keeping land strips z=0..15 so tile (1,*) has valid data).
            fillOceanNodata(g, 64, width - 1, 16, 111);
            g.stampStraightRiverX(16, 96, 64, 3, 3, 108, 66);

            Path dir = g.writeTo(temp.resolve("seam_" + width));
            Harness forward = new Harness(dir);
            Harness reverse = new Harness(dir);

            for (int cx = 2; cx <= 5; cx++) {
                for (int cz = 2; cz <= 5; cz++) {
                    forward.ensureChunk(cx, cz);
                }
            }
            for (int cx = 5; cx >= 2; cx--) {
                for (int cz = 5; cz >= 2; cz--) {
                    reverse.ensureChunk(cx, cz);
                }
            }

            for (int z = 48; z <= 79; z++) {
                for (int x = 48; x <= 79; x++) {
                    Col cf = forward.col(x, z);
                    Col cr = reverse.col(x, z);
                    assertEquals(cf.terrainTop, cr.terrainTop, "Chunk-order terrainTop mismatch at (" + x + "," + z + ") w=" + width);
                    assertEquals(cf.plannedWaterY, cr.plannedWaterY, "Chunk-order waterY mismatch at (" + x + "," + z + ") w=" + width);
                    assertEquals(cf.fieldKind, cr.fieldKind, "Chunk-order fieldKind mismatch at (" + x + "," + z + ") w=" + width);
                }
            }
            // Verify seamless crossing at tile/chunk boundary x=63 -> x=64 along river centerline z=64
            assertEquals(64, forward.col(63, 64).plannedWaterY);
            assertEquals(64, forward.col(64, 64).plannedWaterY);
            assertTrue(Math.abs(forward.col(63, 64).terrainTop - forward.col(64, 64).terrainTop) <= 1);
        }
    }

    @Test
    void outOfBoundsMissingEmptyAndCorruptTilesNeverSilentlyBecomeOcean() throws Exception {
        // Use 3x1 tiles (192x64, tileSize=64 => loose tiles: 000_000, 001_000, 002_000).
        // Tile (0,0) = valid land + river running to x=0 (west out-of-bounds) and east into Tile (1,0).
        // Case 1: Tile (1,0) is EMPTY_TILE (all NODATA), Tile (2,0) is CORRUPT, and we also test MISSING_REGION (deleted 001_000.r16).
        SyntheticGrid g = new SyntheticGrid(0, 0, 192, 64, 64, 4);
        g.fillHeightMetres(22.0);
        fillOceanNodata(g, 64, 191, 0, 63); // Tiles (1,0) and (2,0) are 100% NODATA -> EMPTY_TILE
        g.stampStraightRiverX(0, 96, 32, 3, 3, 109, 68);

        Path dirEmptyAndCorrupt = g.writeTo(temp.resolve("invalid_states"));
        // Corrupt tile 002_000.r16 with truncated payload
        Files.write(dirEmptyAndCorrupt.resolve("height/002_000.r16"), new byte[]{1, 2, 3, 4, 5});

        Harness h1 = new Harness(dirEmptyAndCorrupt);
        // Out of bounds (x = -1, z = 32)
        assertEquals(R16HeightTileLayer.HeightSampleState.OUT_OF_BOUNDS, h1.rig.runtimeData().height().sampleState(-1, 32));
        // River at x=1 near out-of-bounds x=-1 must NOT ocean-blend its baked water Y=68 down to 64!
        assertEquals(68, h1.col(2, 32).plannedWaterY, "Out-of-bounds edge must not trigger ocean water blending");

        // Empty tile (1,0) at (70, 32)
        Col emptyCol = h1.col(70, 32);
        assertEquals(R16HeightTileLayer.HeightSampleState.EMPTY_TILE, emptyCol.hState);
        assertNotEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, emptyCol.fieldKind, "EMPTY_TILE must not silently become KIND_OCEAN");
        assertEquals(68, h1.col(60, 32).plannedWaterY, "River approaching EMPTY_TILE must not treat it as valid ocean");

        // Corrupt tile (2,0) at (140, 32)
        Col corruptCol = h1.col(140, 32);
        assertEquals(R16HeightTileLayer.HeightSampleState.CORRUPT, corruptCol.hState);
        assertNotEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, corruptCol.fieldKind, "CORRUPT tile must not silently become KIND_OCEAN");

        // Missing tile / missing region
        Path dirMissing = g.writeTo(temp.resolve("missing_tile"));
        Files.deleteIfExists(dirMissing.resolve("height/001_000.r16"));
        Harness hMissing = new Harness(dirMissing);
        Col missingCol = hMissing.col(70, 32);
        assertEquals(R16HeightTileLayer.HeightSampleState.MISSING_REGION, missingCol.hState);
        assertNotEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, missingCol.fieldKind, "MISSING tile/region must not silently become KIND_OCEAN");
    }

    @Test
    void preservesCoastalCliffsNormalCoastlinesAndRiverLakeUnion() throws Exception {
        // Steep coastal cliff (~110m DEM => rawSurfaceY ~ 99, well above seaLevel+SHORE_TALUS_MAX_HEIGHT)
        // 2 blocks from open ocean AND in the same chunk as a nearby small stream so CombinedWaterField is active!
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(120.0); // highland coastal cliff
        fillOceanNodata(g, 0, 127, 64, 127);
        fillLandBox(g, 0, 10, 116, 127, 20.0);
        fillLandBox(g, 116, 127, 116, 127, 20.0);
        // Put a river mouth at x=48 so chunk (3, 3) covering x=48..63, z=48..63 builds CombinedWaterField,
        // while x=62, z=62 is 14 blocks away from the river (> BANK_CARVE_REACH=10) and 2 blocks from KIND_OCEAN (z=64)!
        for (int z = 0; z < 64; z++) {
            for (int x = 38; x <= 56; x++) {
                g.setHeightMetres(x, z, 15.0);
            }
        }
        g.stampStraightRiverZ(47, 12, 80, 2, 2, 110, 65);

        // Compare cliff at (62, 62) with a pure cliff control dataset that has NO rivers at all
        SyntheticGrid gPureCliff = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        gPureCliff.fillHeightMetres(120.0);
        fillOceanNodata(gPureCliff, 0, 127, 64, 127);
        fillLandBox(gPureCliff, 0, 10, 116, 127, 20.0);
        fillLandBox(gPureCliff, 116, 127, 116, 127, 20.0);

        Harness hWithRiver = new Harness(g.writeTo(temp.resolve("cliff_with_river")));
        Harness hPureCliff = new Harness(gPureCliff.writeTo(temp.resolve("cliff_pure")));

        Col cliffNearStream = hWithRiver.col(62, 62);
        Col cliffControl = hPureCliff.col(62, 62);
        assertEquals(cliffControl.terrainTop, cliffNearStream.terrainTop,
            "Coastal cliff outside river bank reach must NOT be carved down by KIND_OCEAN in CombinedWaterField");
        assertTrue(cliffNearStream.terrainTop >= 92, "Coastal cliff should remain steep and tall, got " + cliffNearStream.terrainTop);
    }

    @Test
    void zeroDemAndNonEmergentRiverOverlapClassifyAsOceanNotRiver() throws Exception {
        // WG3.8: river reaches over dm==0 or positive non-emergent DEM must be KIND_OCEAN
        // (open-ocean floor), not KIND_RIVER carve — same effective dry-land predicate as EDT.
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(20.0);
        // Zero-DEM corridor around x=64 (VALID dm=0, not NODATA / NEGATIVE_BATHY).
        for (int z = 40; z <= 88; z++) {
            for (int x = 56; x <= 72; x++) {
                setRawDm(g, x, z, (short) 0);
            }
        }
        // Positive non-emergent corridor around x=44 (dm=3; with default heightScale fails emerge).
        for (int z = 40; z <= 88; z++) {
            for (int x = 36; x <= 52; x++) {
                setRawDm(g, x, z, (short) 3);
            }
        }
        fillOceanNodata(g, 0, 127, 104, 127);
        fillLandBox(g, 0, 12, 116, 127, 16.0);
        fillLandBox(g, 115, 127, 116, 127, 16.0);
        g.stampStraightRiverZ(64, 16, 96, 3, 3, 301, 64);
        g.stampStraightRiverZ(44, 16, 96, 3, 3, 302, 64);

        DryLandSeedPolicy policy = new DryLandSeedPolicy(
            BenchmarkWorkloads.HEIGHT_SCALE,
            BenchmarkWorkloads.LOWLAND_EXTRA_SCALE,
            BenchmarkWorkloads.LOWLAND_CEILING_METRES
        );
        assertFalse(policy.emergesAboveSea(0), "dm=0 must not emerge");
        assertFalse(policy.emergesAboveSea(3), "dm=3 must not emerge under test heightScale");
        assertTrue(policy.emergesAboveSea(200), "20m land must emerge");

        Harness h = new Harness(g.writeTo(temp.resolve("wg38_non_emergent_river")));

        Col zeroRiver = h.col(64, 64);
        assertEquals(R16HeightTileLayer.HeightSampleState.VALID, zeroRiver.hState);
        assertEquals(0, h.rig.runtimeData().height().sampleDecimetresOrNodata(64, 64));
        assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, zeroRiver.fieldKind,
            "zero DEM + river reach must classify as KIND_OCEAN, not KIND_RIVER");
        assertMouthBlendsIntoSeabed(zeroRiver, "zero DEM ocean∪river must keep open-ocean floor (no river carve)");
        assertEquals(64, zeroRiver.plannedWaterY);

        Col microRiver = h.col(44, 64);
        assertEquals(R16HeightTileLayer.HeightSampleState.VALID, microRiver.hState);
        assertEquals(3, h.rig.runtimeData().height().sampleDecimetresOrNodata(44, 64));
        assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN, microRiver.fieldKind,
            "positive non-emergent DEM + river reach must classify as KIND_OCEAN");
        assertMouthBlendsIntoSeabed(microRiver, "non-emergent ocean∪river must keep open-ocean floor (no river carve)");
        assertEquals(64, microRiver.plannedWaterY);
        assertTrue(microRiver.origTop < 64,
            "computeSurfaceY must use ocean floor for non-emergent DEM, not raw near-sea surface; got " + microRiver.origTop);

        // Emergent inland river control still KIND_RIVER.
        Col landRiver = h.col(64, 24);
        assertEquals(R16HeightTileLayer.HeightSampleState.VALID, landRiver.hState);
        assertTrue(h.rig.runtimeData().height().sampleDecimetresOrNodata(64, 24) > 0);
        assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER, landRiver.fieldKind,
            "emergent dry-land river must remain KIND_RIVER");
        assertTrue(landRiver.terrainTop <= 62, "inland river bowl still carved, top=" + landRiver.terrainTop);
    }

    @Test
    void inlandPositiveNonEmergentFloodplainStaysDryAtSeaLevel() throws Exception {
        // Positive non-emergent DEM far from NODATA and without river claim must stay KIND_DRY
        // at sea level (flat shelf), not flooded as KIND_OCEAN / open-ocean floor.
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(20.0);
        for (int z = 16; z <= 80; z++) {
            for (int x = 16; x <= 80; x++) {
                setRawDm(g, x, z, (short) 3);
            }
        }
        // True NODATA ocean only at the far south edge — >12 blocks from the shelf probe.
        fillOceanNodata(g, 0, 127, 112, 127);
        fillLandBox(g, 0, 12, 100, 111, 16.0);
        fillLandBox(g, 115, 127, 100, 111, 16.0);

        DryLandSeedPolicy policy = new DryLandSeedPolicy(
            BenchmarkWorkloads.HEIGHT_SCALE,
            BenchmarkWorkloads.LOWLAND_EXTRA_SCALE,
            BenchmarkWorkloads.LOWLAND_CEILING_METRES
        );
        assertFalse(policy.emergesAboveSea(3), "dm=3 must not emerge under test heightScale");

        Harness h = new Harness(g.writeTo(temp.resolve("inland_non_emergent_shelf")));
        UkGeoChunkGenerator gen = h.rig.generator();

        Col shelf = h.col(48, 48);
        assertEquals(R16HeightTileLayer.HeightSampleState.VALID, shelf.hState);
        assertEquals(3, h.rig.runtimeData().height().sampleDecimetresOrNodata(48, 48));
        assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_DRY, shelf.fieldKind,
            "inland positive non-emergent floodplain must stay KIND_DRY, not KIND_OCEAN");
        assertEquals(64, shelf.origTop, "computeSurfaceY must return seaLevel for dry shelf, got " + shelf.origTop);
        assertEquals(64, shelf.terrainTop, "dry shelf terrain top must sit at sea level");
        assertFalse(shelf.rs.hasWater(), "inland non-emergent shelf must not be flooded");
        assertEquals(Integer.MIN_VALUE, shelf.plannedWaterY, "no planned open-water surface on dry shelf");

        // Direct surface probe agrees with column plan.
        assertEquals(64, gen.computeSurfaceY(h.rig.runtimeData(), null, 48, 48));
        assertFalse(gen.nearOpenOceanNodata(null, h.rig.runtimeData(), 48, 48),
            "shelf probe must be outside OPEN_OCEAN_NODATA_RADIUS of true NODATA");

        // No open-coast/estuary beach from the dry shelf (null grid = no wet seeds at all).
        UkGeoChunkGenerator.CombinedWaterField field = gen.debugCombinedWaterField(h.rig.runtimeData(), 48, 48);
        UkGeoChunkGenerator.CombinedWaterField.BeachGrid beach = field.beachGrid();
        if (beach != null) {
            int gi = ((48 & 15) + UkGeoChunkGenerator.CombinedWaterField.BEACH_BORDER)
                * UkGeoChunkGenerator.CombinedWaterField.BEACH_SIZE
                + (48 & 15) + UkGeoChunkGenerator.CombinedWaterField.BEACH_BORDER;
            byte body = beach.body()[gi];
            assertTrue(body != ShoreBeach.BODY_OPEN_COAST && body != ShoreBeach.BODY_ESTUARY,
                "dry inland shelf must not seed OPEN_COAST/ESTUARY sand, body=" + body);
        }
    }

    @Test
    void realGbDiagnosticSitesRegressionWhenDatasetAvailable() throws Exception {

        Path overlay = resolveGbOverlayIfPresent();
        assumeTrue(overlay != null, "Real GB dataset not present locally; skipping real-GB regression check");

        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(overlay);
        Map<Long, ChunkTerrainPlanner.Plan> planMap = RiverOceanNodataDiagnosticsTest.chunkPlanMap(rig.generator());

        // 1. Inland control (-1895, -2623): all VALID, river present
        int wetInland = 0;
        for (int z = -2630; z <= -2590; z++) {
            for (int x = -1895; x <= -1845; x++) {
                assertEquals(R16HeightTileLayer.HeightSampleState.VALID, rig.runtimeData().height().sampleState(x, z));
                ChunkTerrainPlanner.ColumnPlan col = RiverOceanNodataDiagnosticsTest.sampleCol(rig, planMap, x, z);
                if (col.river().hasWater()) {
                    wetInland++;
                }
            }
        }
        assertTrue(wetInland > 50, "Expected wet upland river columns around (-1895, -2623)");

        // 2. Tidal estuary over NEGATIVE_BATHY (2023, -5497)
        assertEquals(R16HeightTileLayer.HeightSampleState.NEGATIVE_BATHY, rig.runtimeData().height().sampleState(2023, -5497));
        for (int x = 2010; x <= 2039; x++) {
            ChunkTerrainPlanner.ColumnPlan col = RiverOceanNodataDiagnosticsTest.sampleCol(rig, planMap, x, -5497);
            int waterY = ChunkTerrainPlanner.plannedWaterSurfaceY(col, 64);
            assertEquals(64, waterY, "Continuous Y=64 water across (2023, -5497) estuary section at x=" + x);
            assertTrue(col.terrainTop() <= 63, "No Y=64 raised lip in (2023, -5497) estuary section at x=" + x + ", got " + col.terrainTop());
            assertTrue(col.terrainTop() <= col.originalSurfaceY(), "No raised wet bed at x=" + x);
        }

        // 3. Broad estuary mouth with lake, NEGATIVE_BATHY, and NODATA (6252, 12318) + former perched sill (6282..6285, 12277)
        assertEquals(R16HeightTileLayer.HeightSampleState.NEGATIVE_BATHY, rig.runtimeData().height().sampleState(6252, 12318));
        assertEquals(R16HeightTileLayer.HeightSampleState.NODATA, rig.runtimeData().height().sampleState(6255, 12318));
        for (int x = 6228; x <= 6272; x++) {
            ChunkTerrainPlanner.ColumnPlan col = RiverOceanNodataDiagnosticsTest.sampleCol(rig, planMap, x, 12318);
            assertEquals(64, ChunkTerrainPlanner.plannedWaterSurfaceY(col, 64), "Continuous Y=64 water at (x=" + x + ", z=12318)");
            assertTrue(col.terrainTop() <= col.originalSurfaceY(), "No raised bed at (x=" + x + ", z=12318)");
        }
        int prevTop = Integer.MIN_VALUE;
        byte prevKind = -1;
        for (int x = 6279; x <= 6289; x++) {
            ChunkTerrainPlanner.ColumnPlan col = RiverOceanNodataDiagnosticsTest.sampleCol(rig, planMap, x, 12277);
            UkGeoChunkGenerator.CombinedWaterField field = rig.generator().debugCombinedWaterField(rig.runtimeData(), x, 12277);
            byte kind = field.kind(field.localIndex(x, 12277));
            assertEquals(64, ChunkTerrainPlanner.plannedWaterSurfaceY(col, 64), "Former perched Y=65 sill at (" + x + ", 12277) must be Y=64");
            assertTrue(col.terrainTop() < 64, "No perched dry/sill across intertidal/ocean seam at (" + x + ", 12277), got " + col.terrainTop());
            assertTrue(col.terrainTop() <= col.originalSurfaceY(), "No raised bed at (" + x + ", 12277)");
            if (prevTop != Integer.MIN_VALUE && prevKind == kind) {
                int maxStep = kind == UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER ? 2 : 1;
                assertTrue(Math.abs(col.terrainTop() - prevTop) <= maxStep,
                    "Seamless floor within same water kind across intertidal/ocean seam at (" + x + ", 12277)");
            }
            prevTop = col.terrainTop();
            prevKind = kind;
        }
    }

    private Path resolveGbOverlayIfPresent() throws IOException {
        String explicit = System.getProperty("ukgeo.riverOceanDataRoot", "").trim();
        if (!explicit.isEmpty() && Files.isRegularFile(Path.of(explicit).resolve("manifest.json"))) {
            return Path.of(explicit);
        }
        Path gb = Path.of("../../tools/ukgeo-tools/uk_world_data_gb").toAbsolutePath().normalize();
        if (!Files.isRegularFile(gb.resolve("manifest.json"))) {
            return null;
        }
        Path overlay = temp.resolve("gb_packed_river_overlay");
        Files.createDirectories(overlay);
        try (var entries = Files.list(gb)) {
            for (Path entry : entries.toList()) {
                String name = entry.getFileName().toString();
                if (!name.equals("manifest.json")) {
                    Files.createSymbolicLink(overlay.resolve(name), entry);
                }
            }
        }
        String rawManifest = Files.readString(gb.resolve("manifest.json"), StandardCharsets.UTF_8);
        String patched = rawManifest.replace(
            "\"path\": \"water/rivers\",",
            "\"path\": \"water/rivers\", \"storage\": \"regions\", \"order_storage\": \"regions\", "
                + "\"half_width_storage\": \"regions\", \"distance_storage\": \"regions\", \"nearest_half_width_storage\": \"regions\","
        );
        Files.writeString(overlay.resolve("manifest.json"), patched, StandardCharsets.UTF_8);
        return overlay;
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

    /**
     * Ocean / NODATA columns must not deepen the seabed
     * ({@code terrainTop == origTop} after {@code RiverShape.none}).
     */
    static void assertMouthBlendsIntoSeabed(Col c, String message) {
        assertEquals(c.origTop(), c.terrainTop(),
            message + ": ocean floor must stay plain seabed, top=" + c.terrainTop() + " floor=" + c.origTop());
    }

    record Col(
        int origTop,
        int terrainTop,
        boolean hasHeightData,
        int plannedWaterY,
        R16HeightTileLayer.HeightSampleState hState,
        byte fieldKind,
        float shoreDist,
        UkGeoChunkGenerator.RiverShape rs
    ) {
    }

    static final class Harness {
        final BenchmarkWorkloads.GeneratorRig rig;
        final Map<Long, ChunkTerrainPlanner.Plan> planMap;

        @SuppressWarnings("unchecked")
        Harness(Path root) throws Exception {
            this.rig = BenchmarkWorkloads.createRig(root);
            Field f = UkGeoChunkGenerator.class.getDeclaredField("chunkPlans");
            f.setAccessible(true);
            this.planMap = (Map<Long, ChunkTerrainPlanner.Plan>) f.get(rig.generator());
        }

        ChunkTerrainPlanner.Plan ensureChunk(int cx, int cz) {
            ChunkPos pos = new ChunkPos(cx, cz);
            ChunkTerrainPlanner.Plan existing = planMap.get(pos.toLong());
            if (existing != null) {
                return existing;
            }
            ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, BenchmarkWorkloads.levelHeight(), rig.biomeRegistry(), (BlendingData) null);
            rig.generator().fillFromNoise(null, null, null, chunk).join();
            return planMap.get(pos.toLong());
        }

        Col col(int wx, int wz) {
            ChunkTerrainPlanner.Plan plan = ensureChunk(Math.floorDiv(wx, 16), Math.floorDiv(wz, 16));
            ChunkTerrainPlanner.ColumnPlan cp = plan.columns()[Math.floorMod(wz, 16) * 16 + Math.floorMod(wx, 16)];
            UkGeoChunkGenerator.CombinedWaterField field = rig.generator().debugCombinedWaterField(rig.runtimeData(), wx, wz);
            int li = field.localIndex(wx, wz);
            return new Col(
                cp.originalSurfaceY(),
                cp.terrainTop(),
                cp.hasHeightData(),
                ChunkTerrainPlanner.plannedWaterSurfaceY(cp, plan.seaLevelY()),
                rig.runtimeData().height().sampleState(wx, wz),
                field.kind(li),
                field.shoreOrBankDistance(li),
                cp.river()
            );
        }
    }
}
