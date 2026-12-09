package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.Deflater;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Comprehensive regression suite for Objective 1 (bowl-shaped river cross-sections
 * and rounded banks) and Objective 2 (seamless connected river/lake water bodies),
 * including chunk/tile/region boundary determinism and generation-order invariance.
 */
class RiverProfileAndLakeIntersectionTest {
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
    void narrowAndWideRiversOnFlatTerrainFormSmoothBowlsAndRoundedBanks() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(31.8); // rawSurfaceY = 64 + round(31.8 * 0.315) = 74
        // Narrow order-1 river along x = 28 (hw = 2, waterY = 70)
        g.stampStraightRiverZ(28, 8, 119, 2, 1, 101, 70);
        // Wide order-5 river along x = 88 (hw = 10, waterY = 70), with tight 8-block bank reach stamp
        g.stampStraightRiverZ(88, 8, 119, 10, 5, 202, 70);

        Path root = g.writeTo(temp.resolve("flat_narrow_wide"));
        PlannedWorld world = new PlannedWorld(root);

        // 1. Narrow river cross-section at z = 64
        ColumnSample[] narrow = world.sampleRowX(12, 44, 64);
        assertBowlAndRoundedBanks(narrow, 28 - 12, 70, 74, 2, 3, "narrow-flat");

        // 2. Wide river cross-section at z = 64 (must NOT be an 8-deep flat bathtub or lose dry banks!)
        ColumnSample[] wide = world.sampleRowX(64, 112, 64);
        assertBowlAndRoundedBanks(wide, 88 - 64, 70, 74, 4, 6, "wide-flat");

        int narrowCenterDepth = 70 - world.sample(28, 64).terrainY;
        int wideCenterDepth = 70 - world.sample(88, 64).terrainY;
        assertTrue(wideCenterDepth > narrowCenterDepth,
            "Wide order-5 river should be deeper at thalweg than narrow order-1 brook: wide=" + wideCenterDepth + " narrow=" + narrowCenterDepth);
    }

    @Test
    void gentlySlopingAndSteepNaturalTerrainBlendMonotonicallyWithoutArtificialWalls() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        for (int z = 0; z < 128; z++) {
            for (int x = 0; x < 128; x++) {
                if (z < 64) {
                    // Gently sloping valley: ~71 near x=48 rising gently ~1 block per 3 blocks outward
                    double dist = Math.abs(x - 48);
                    g.setHeightMetres(x, z, 22.0 + dist * 1.1);
                } else {
                    // Steep natural valley: rises 18 blocks over ~12 blocks outward from channel
                    double dist = Math.max(0.0, Math.abs(x - 48) - 3.0);
                    g.setHeightMetres(x, z, 22.0 + dist * 4.8);
                }
            }
        }
        g.stampStraightRiverZ(48, 4, 123, 3, 3, 303, 70);

        PlannedWorld world = new PlannedWorld(g.writeTo(temp.resolve("sloping_steep")));

        // Gentle slope at z = 32
        ColumnSample[] gentle = world.sampleRowX(32, 64, 32);
        for (int i = 0; i < gentle.length - 1; i++) {
            int step = Math.abs(gentle[i + 1].terrainY - gentle[i].terrainY);
            assertTrue(step <= 2, "Gentle valley profile must not have abrupt wall at idx=" + i + " step=" + step);
        }
        assertEquals(gentle[0].origSurfaceY, gentle[0].terrainY, "Outer west terrain must be unaffected");
        assertEquals(gentle[gentle.length - 1].origSurfaceY, gentle[gentle.length - 1].terrainY, "Outer east terrain must be unaffected");

        // Steep natural valley at z = 96: immediate bank next to water stays flush within <=2 blocks,
        // and climbs monotonically back to the natural hillside at reach=8
        ColumnSample[] steep = world.sampleRowX(32, 64, 96);
        int leftWetEdge = -1;
        int rightWetEdge = -1;
        for (int i = 0; i < steep.length; i++) {
            if (steep[i].hasWater) {
                if (leftWetEdge < 0) leftWetEdge = i;
                rightWetEdge = i;
            }
        }
        assertTrue(leftWetEdge > 4 && rightWetEdge < steep.length - 5);
        assertTrue(Math.abs(steep[leftWetEdge - 1].terrainY - 70) <= 2,
            "Immediate steep west bank should start near water level, got " + steep[leftWetEdge - 1].terrainY);
        assertTrue(Math.abs(steep[rightWetEdge + 1].terrainY - 70) <= 2,
            "Immediate steep east bank should start near water level, got " + steep[rightWetEdge + 1].terrainY);
        for (int i = rightWetEdge + 1; i < steep.length - 1; i++) {
            assertTrue(steep[i + 1].terrainY >= steep[i].terrainY,
                "Steep natural bank must climb monotonically outward at i=" + i);
        }
    }

    @Test
    void mountainStreamPreservesIncisionSafeguardWithoutArtificialCanyon() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        // Highland plateau well above MOUNTAIN_SURFACE_MIN (128): 340m -> seaLevel(64) + round(340 * 0.315) = 171
        g.fillHeightMetres(340.0);
        // 1. Valid shallow mountain brook at x = 32 (waterY = 170, within 3-block incision budget)
        g.stampStraightRiverZ(32, 12, 115, 2, 1, 401, 170);
        // 2. Mismatched deep corridor at x = 92 (baked waterY = 105, 51 blocks below highland DEM!)
        g.stampStraightRiverZ(92, 12, 115, 3, 2, 402, 105);

        PlannedWorld world = new PlannedWorld(g.writeTo(temp.resolve("mountain_incision")));

        ColumnSample brookCenter = world.sample(32, 64);
        assertTrue(brookCenter.origSurfaceY >= RiverBankFit.MOUNTAIN_SURFACE_MIN);
        assertTrue(brookCenter.hasWater, "Valid shallow mountain stream must carry water");
        int brookIncision = brookCenter.origSurfaceY - brookCenter.terrainY;
        assertTrue(brookIncision <= RiverBankFit.MOUNTAIN_TOTAL_INCISION,
            "Mountain stream bed incision exceeded budget: " + brookIncision);
        for (int x = 20; x <= 44; x++) {
            ColumnSample c = world.sample(x, 64);
            assertTrue(c.origSurfaceY - c.terrainY <= RiverBankFit.MOUNTAIN_TOTAL_INCISION,
                "Mountain bank/bed drop exceeded MOUNTAIN_TOTAL_INCISION at x=" + x);
        }

        for (int x = 80; x <= 104; x++) {
            ColumnSample c = world.sample(x, 64);
            assertFalse(c.hasWater, "Mismatched deep mountain corridor must stay dry at x=" + x);
            assertEquals(c.origSurfaceY, c.terrainY,
                "Mismatched deep mountain corridor must not excavate artificial canyon at x=" + x);
        }
    }

    @Test
    void variedRiverWidthsOrdersAndDiagonalCrossChunkChannelStaySmooth() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 192, 128, 64, 4);
        g.fillHeightMetres(25.0); // Y ~ 72
        int[] xs = {20, 52, 88, 128, 168};
        int[] hws = {1, 2, 4, 6, 9};
        int[] orders = {1, 2, 3, 4, 5};
        for (int i = 0; i < xs.length; i++) {
            g.stampStraightRiverZ(xs[i], 8, 56, hws[i], orders[i], 500 + i, 69);
        }
        // Diagonal river across z = 72..120 crossing multiple chunk boundaries
        g.stampLineRiver(24, 72, 96, 120, 4, 4, 599, 69);

        PlannedWorld world = new PlannedWorld(g.writeTo(temp.resolve("widths_diagonal")));

        int prevDepth = 0;
        for (int i = 0; i < xs.length; i++) {
            ColumnSample center = world.sample(xs[i], 32);
            assertTrue(center.hasWater, "Center must be wet for hw=" + hws[i]);
            int depth = center.waterY - center.terrainY;
            assertTrue(depth >= prevDepth,
                "Thalweg depth should be non-decreasing with width/order: hw=" + hws[i] + " depth=" + depth + " prev=" + prevDepth);
            prevDepth = depth;

            ColumnSample edge = world.sample(xs[i] - hws[i], 32);
            assertTrue(edge.hasWater, "Expected wet edge at hw=" + hws[i]);
            int edgeDepth = edge.waterY - edge.terrainY;
            assertEquals(1, edgeDepth, "Outermost wet column should have depth 1 for hw=" + hws[i]);
        }

        for (int step = 4; step <= 44; step++) {
            int x = 24 + (int) Math.round(step * (72.0 / 48.0));
            int z = 72 + step;
            ColumnSample diag = world.sample(x, z);
            assertTrue(diag.hasWater, "Diagonal river lost water across chunk seam at (" + x + "," + z + ")");
            assertEquals(69, diag.waterY);
        }
    }

    @Test
    void riverEnteringLeavingAndPassingThroughLakeFormsSingleConnectedWaterBody() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 192, 64, 4);
        g.fillHeightMetres(25.0); // Y ~ 72
        g.stampCircularLake(64, 96, 28.0, 19.0);
        // Intentionally leave a 2-block GIS raster seam at z=66..67 between river mask and lake!
        g.stampStraightRiverZ(64, 8, 65, 5, 4, 601, 70);
        g.stampStraightRiverZ(64, 68, 184, 5, 4, 601, 70);
        g.stampStationBox(56, 72, 65, 69, 601, 70);

        PlannedWorld world = new PlannedWorld(g.writeTo(temp.resolve("through_lake")));

        int prevBed = world.sample(64, 16).terrainY;
        for (int z = 16; z <= 176; z++) {
            ColumnSample c = world.sample(64, z);
            assertTrue(c.hasWater, "Disconnected water / internal dry ridge at (64," + z + ")");
            assertEquals(70, c.waterY, "Water surface discontinuity at (64," + z + ")");
            assertTrue(c.waterY - c.terrainY >= 2,
                "Mouth or lake crushed to depth=1 sill at (64," + z + "): bed=" + c.terrainY + " water=" + c.waterY);
            assertTrue(Math.abs(c.terrainY - prevBed) <= 2,
                "Abrupt underwater wall at (64," + z + "): prevBed=" + prevBed + " bed=" + c.terrainY);
            prevBed = c.terrainY;
        }

        int wetLakeWidth = 0;
        for (int x = 32; x <= 96; x++) {
            if (world.sample(x, 96).hasWater) {
                wetLakeWidth++;
            }
        }
        assertTrue(wetLakeWidth >= 48, "Lake footprint was narrowed by river passing through it: wetWidth=" + wetLakeWidth);
        assertTrue(world.sample(48, 96).isLake && world.sample(64, 96).isLake && world.sample(80, 96).isLake,
            "Lake interior crossed by river must remain effective lake water");
    }

    @Test
    void obliqueIntersectionTributaryAndNarrowAndWideLakesMergeSeamlessly() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 192, 192, 64, 4);
        g.fillHeightMetres(25.0); // Y ~ 72

        g.stampCircularLake(64, 64, 26.0, 19.0);
        g.stampLineRiver(16, 16, 64, 64, 4, 4, 701, 70);
        g.stampStraightRiverX(12, 44, 64, 2, 2, 702, 70);

        // Narrow lake (~18 blocks wide) at (144, 64) joined by a river
        g.stampEllipticalLake(144, 64, 9.0, 22.0, 19.0);
        g.stampStraightRiverZ(144, 12, 50, 2, 2, 703, 70);

        // Standalone elongated river-corridor freshwater artifact strip along z = 156 (no open lake!)
        g.stampStraightRiverX(16, 176, 156, 6, 4, 704, 68);
        for (int x = 24; x <= 168; x += 4) {
            g.setVegetationAtBlock(x, 156, UkGeoChunkGenerator.VEGETATION_FRESHWATER);
            g.setVegetationAtBlock(x, 160, UkGeoChunkGenerator.VEGETATION_FRESHWATER);
        }

        PlannedWorld world = new PlannedWorld(g.writeTo(temp.resolve("oblique_tributary_narrow_artifact")));

        for (int d = 20; d <= 64; d++) {
            assertTrue(world.sample(d, d).hasWater, "Oblique river-lake intersection produced dry gap at (" + d + "," + d + ")");
        }
        for (int x = 16; x <= 64; x++) {
            assertTrue(world.sample(x, 64).hasWater, "Tributary-lake junction produced dry gap at x=" + x);
        }
        assertTrue(world.sample(144, 64).isLake, "Narrow genuine lake was wrongly discarded as river artifact");
        for (int z = 16; z <= 80; z++) {
            assertTrue(world.sample(144, z).hasWater, "River joining narrow lake produced dry gap at z=" + z);
        }
        ColumnSample artifactCheck = world.sample(96, 156);
        assertTrue(artifactCheck.hasWater);
        assertFalse(artifactCheck.isLake, "Elongated Thames-style river corridor freshwater must not become a lake");
        assertEquals(68, artifactCheck.waterY);
    }

    @Test
    void connectedWaterBodiesWithDifferentSourceElevationsTransitionSmoothly() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 192, 64, 4);
        for (int z = 0; z < 192; z++) {
            double m = z < 64 ? 44.0 : (z > 112 ? 24.0 : 44.0 - (z - 64) * (20.0 / 48.0));
            for (int x = 0; x < 128; x++) {
                g.setHeightMetres(x, z, m);
            }
        }
        g.stampCircularLake(64, 40, 20.0, 38.0);
        g.stampCircularLake(64, 140, 22.0, 19.0);
        for (int z = 56; z <= 122; z++) {
            int stationW = (int) Math.round(76.0 - (z - 56) * (6.0 / 66.0));
            g.stampStraightRiverZ(64, z, z, 3, 3, 801, stationW);
        }
        g.stampStraightRiverX(16, 46, 140, 2, 2, 802, 73);

        PlannedWorld world = new PlannedWorld(g.writeTo(temp.resolve("different_elevations")));

        int upperLakeY = world.sample(64, 40).waterY;
        int lowerLakeY = world.sample(64, 140).waterY;
        assertTrue(upperLakeY >= lowerLakeY + 4, "Setup must have distinct lake elevations: upper=" + upperLakeY + " lower=" + lowerLakeY);

        int prevW = upperLakeY;
        for (int z = 40; z <= 140; z++) {
            ColumnSample c = world.sample(64, z);
            assertTrue(c.hasWater, "Dry gap between upper and lower lakes at z=" + z);
            assertTrue(c.waterY <= prevW, "Water surface rose uphill along outlet channel at z=" + z + ": " + prevW + " -> " + c.waterY);
            assertTrue(prevW - c.waterY <= 1,
                "Abrupt water-surface discontinuity (>1 block) at z=" + z + ": " + prevW + " -> " + c.waterY);
            prevW = c.waterY;
        }

        int prevTribW = world.sample(16, 140).waterY;
        for (int x = 16; x <= 64; x++) {
            ColumnSample c = world.sample(x, 140);
            assertTrue(c.hasWater, "Dry gap on mismatched-elevation tributary mouth at x=" + x);
            assertTrue(Math.abs(c.waterY - prevTribW) <= 1,
                "Abrupt water-surface jump on tributary mouth at x=" + x + ": " + prevTribW + " -> " + c.waterY);
            prevTribW = c.waterY;
        }
        assertEquals(lowerLakeY, world.sample(42, 140).waterY, "Mouth must match lake plane at shoreline");
    }

    @Test
    void lakeIntersectingWideRiverCorridorStaysGenuineConnectedLakeWithoutInternalRidge() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 192, 192, 64, 4);
        g.fillHeightMetres(25.0); // Y ~ 72
        // Genuine lake intersecting a wide order-5 river corridor (hw = 10, total wet width ~21 blocks)
        g.stampEllipticalLake(108, 96, 30.0, 26.0, 19.0);
        g.stampStraightRiverZ(88, 12, 180, 10, 5, 855, 70);

        PlannedWorld world = new PlannedWorld(g.writeTo(temp.resolve("wide_corridor_lake")));

        // Verify the lake is NOT misclassified as a river artifact (despite hw=10 corridor passing through its west half)
        assertTrue(world.sample(116, 96).isLake, "Genuine lake intersecting wide river corridor must remain an effective lake");
        assertTrue(world.sample(128, 96).isLake, "East lobe of lake must remain an effective lake");

        // Verify transverse cross-section across both the wide river corridor and lake (x = 76..134, z = 96)
        // is one continuous body of water with flat water surface and smooth bed (no internal bank or sill!)
        int prevBed = world.sample(78, 96).terrainY;
        for (int x = 78; x <= 134; x++) {
            ColumnSample c = world.sample(x, 96);
            assertTrue(c.hasWater, "Dry internal ridge between wide river corridor and lake at x=" + x);
            assertEquals(70, c.waterY, "Water surface discontinuity at x=" + x);
            if (x >= 82 && x <= 130) {
                assertTrue(c.waterY - c.terrainY >= 2, "Interior sill (depth < 2) between wide river and lake at x=" + x);
            }
            assertTrue(Math.abs(c.terrainY - prevBed) <= 2, "Underwater wall between wide river and lake at x=" + x);
            prevBed = c.terrainY;
        }
    }

    @Test
    void standaloneLakeAndStandaloneRiverDoNotRegress() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(26.0);
        g.stampCircularLake(36, 64, 20.0, 19.0);
        g.stampStraightRiverZ(100, 12, 116, 4, 3, 901, 69);

        PlannedWorld world = new PlannedWorld(g.writeTo(temp.resolve("standalone_non_regression")));

        int lakePlane = world.sample(36, 64).waterY;
        int centerBed = world.sample(36, 64).terrainY;
        int rimBed = world.sample(20, 64).terrainY;
        assertTrue(world.sample(36, 64).isLake);
        assertEquals(lakePlane, world.sample(28, 64).waterY);
        assertTrue(centerBed < rimBed, "Standalone lake centre must be deeper than rim");

        ColumnSample[] riverSec = world.sampleRowX(84, 116, 64);
        assertBowlAndRoundedBanks(riverSec, 100 - 84, 69, riverSec[0].origSurfaceY, 3, 5, "standalone-river");
    }

    @Test
    void determinismAcrossChunkSeamsTileBoundariesNegativeCoordsAndGenerationOrders() throws Exception {
        SyntheticGrid g = new SyntheticGrid(-192, -192, 256, 256, 64, 4);
        for (int z = -192; z < 64; z++) {
            for (int x = -192; x < 64; x++) {
                g.setHeightMetres(x, z, 26.0 + 3.0 * Math.sin(x * 0.05) * Math.cos(z * 0.05));
            }
        }
        g.stampCircularLake(-128, -128, 26.0, 19.0);
        g.stampLineRiver(-176, -176, 32, 32, 5, 4, 1001, 70);

        Path root = g.writeTo(temp.resolve("negative_seams_determinism"));

        List<ChunkPos> targetChunks = new ArrayList<>();
        for (int cz = -10; cz <= -7; cz++) {
            for (int cx = -10; cx <= -7; cx++) {
                targetChunks.add(new ChunkPos(cx, cz));
            }
        }
        for (int cz = -1; cz <= 0; cz++) {
            for (int cx = -1; cx <= 0; cx++) {
                targetChunks.add(new ChunkPos(cx, cz));
            }
        }

        List<ChunkPos> reverseChunks = new ArrayList<>(targetChunks);
        Collections.reverse(reverseChunks);
        List<ChunkPos> shuffledChunks = new ArrayList<>(targetChunks);
        Collections.shuffle(shuffledChunks, new Random(0x5EED1234L));

        Map<Long, ChunkParitySnapshot> forward = generateOrderSnapshots(root, targetChunks);
        Map<Long, ChunkParitySnapshot> reverse = generateOrderSnapshots(root, reverseChunks);
        Map<Long, ChunkParitySnapshot> shuffled = generateOrderSnapshots(root, shuffledChunks);

        for (ChunkPos pos : targetChunks) {
            long key = pos.toLong();
            List<String> diffRev = ChunkParitySnapshot.diff(forward.get(key), reverse.get(key));
            assertTrue(diffRev.isEmpty(), () -> "Forward vs reverse order mismatch at " + pos + ": " + diffRev);
            List<String> diffShuf = ChunkParitySnapshot.diff(forward.get(key), shuffled.get(key));
            assertTrue(diffShuf.isEmpty(), () -> "Forward vs shuffled order mismatch at " + pos + ": " + diffShuf);
        }

        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        UkGeoChunkGenerator gen = rig.generator();
        UkGeoChunkGenerator.RuntimeData data = gen.data();
        Map<Long, ChunkTerrainPlanner.Plan> plans = chunkPlanMap(gen);
        for (ChunkPos pos : targetChunks) {
            ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, BenchmarkWorkloads.levelHeight(), rig.biomeRegistry(), (BlendingData) null);
            gen.fillFromNoise(null, null, null, chunk).join();
            ChunkTerrainPlanner.Plan plan = plans.get(pos.toLong());
            assertNotNull(plan);
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    int wx = pos.getMinBlockX() + lx;
                    int wz = pos.getMinBlockZ() + lz;
                    ChunkTerrainPlanner.ColumnPlan col = plan.columns()[lz * 16 + lx];
                    if (((lx + lz) & 7) == 0) {
                        clearWaterFieldCache(gen);
                    }
                    UkGeoChunkGenerator.RiverShape direct = gen.computeSurfaceWaterShape(
                        data, null, wx, wz, col.originalSurfaceY(), BenchmarkWorkloads.MIN_Y, col.vegetationClass(), null
                    );
                    assertEquals(col.river().hasWater(), direct.hasWater(), "Direct vs chunk hasWater mismatch at (" + wx + "," + wz + ")");
                    assertEquals(col.river().waterSurfaceY(), direct.waterSurfaceY(), "Direct vs chunk waterY mismatch at (" + wx + "," + wz + ")");
                    assertEquals(col.river().lake(), direct.lake(), "Direct vs chunk lake flag mismatch at (" + wx + "," + wz + ")");
                }
            }
        }
    }

    private static void assertBowlAndRoundedBanks(
        ColumnSample[] row,
        int centerIdx,
        int expectedWaterY,
        int expectedOuterY,
        int minCenterDepth,
        int maxCenterDepth,
        String label
    ) {
        assertEquals(expectedOuterY, row[0].terrainY, label + ": outer west DEM should be untouched");
        assertEquals(expectedOuterY, row[row.length - 1].terrainY, label + ": outer east DEM should be untouched");

        int firstWet = -1;
        int lastWet = -1;
        for (int i = 0; i < row.length; i++) {
            if (row[i].hasWater) {
                if (firstWet < 0) firstWet = i;
                lastWet = i;
                assertEquals(expectedWaterY, row[i].waterY, label + ": flat water plane at i=" + i);
            }
        }
        assertTrue(firstWet > 2 && lastWet < row.length - 3, label + ": expected wet channel with dry banks on both sides");

        int leftRimDepth = expectedWaterY - row[firstWet].terrainY;
        int rightRimDepth = expectedWaterY - row[lastWet].terrainY;
        int centerDepth = expectedWaterY - row[centerIdx].terrainY;
        assertEquals(1, leftRimDepth, label + ": left water edge must start at depth 1");
        assertEquals(1, rightRimDepth, label + ": right water edge must start at depth 1");
        assertTrue(centerDepth >= minCenterDepth && centerDepth <= maxCenterDepth,
            label + ": centerDepth=" + centerDepth + " expected in [" + minCenterDepth + ".." + maxCenterDepth + "]");
        assertTrue(centerDepth > leftRimDepth && centerDepth > rightRimDepth, label + ": centre must be deeper than edges");

        for (int i = 0; i < row.length - 1; i++) {
            int step = Math.abs(row[i + 1].terrainY - row[i].terrainY);
            assertTrue(step <= 1,
                label + ": abrupt vertical step >1 block on flat terrain between idx " + i + " (" + row[i].terrainY + ") and " + (i + 1) + " (" + row[i + 1].terrainY + ")");
        }
        for (int i = 0; i < firstWet; i++) {
            assertTrue(row[i].terrainY >= row[i + 1].terrainY, label + ": west bank/rim must descend monotonically toward channel");
        }
        for (int i = lastWet; i < row.length - 1; i++) {
            assertTrue(row[i + 1].terrainY >= row[i].terrainY, label + ": east bank/rim must ascend monotonically away from channel");
        }
    }

    private static Map<Long, ChunkParitySnapshot> generateOrderSnapshots(Path root, List<ChunkPos> order) throws Exception {
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        Map<Long, ChunkTerrainPlanner.Plan> planMap = chunkPlanMap(rig.generator());
        Map<Long, ChunkParitySnapshot> out = new LinkedHashMap<>();
        for (ChunkPos pos : order) {
            ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, BenchmarkWorkloads.levelHeight(), rig.biomeRegistry(), (BlendingData) null);
            rig.generator().fillFromNoise(null, null, null, chunk).join();
            ChunkTerrainPlanner.Plan plan = planMap.get(pos.toLong());
            assertNotNull(plan);
            rig.generator().applyCarvers(null, BenchmarkWorkloads.AUDITED_SEED, null, null, null, chunk, GenerationStep.Carving.AIR);
            out.put(pos.toLong(), ChunkParitySnapshot.capture(rig.biomeSource(), plan, chunk));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, ChunkTerrainPlanner.Plan> chunkPlanMap(UkGeoChunkGenerator generator) throws Exception {
        Field f = UkGeoChunkGenerator.class.getDeclaredField("chunkPlans");
        f.setAccessible(true);
        return (Map<Long, ChunkTerrainPlanner.Plan>) f.get(generator);
    }

    private static void clearWaterFieldCache(UkGeoChunkGenerator generator) throws Exception {
        Field f = UkGeoChunkGenerator.class.getDeclaredField("chunkWaterFieldCache");
        f.setAccessible(true);
        ((BoundedCache<?, ?>) f.get(generator)).clear();
    }

    record ColumnSample(int x, int z, int origSurfaceY, int terrainY, int waterY, boolean hasWater, boolean isLake, boolean influenced) {}

    static final class PlannedWorld {
        final BenchmarkWorkloads.GeneratorRig rig;
        final Map<Long, ChunkTerrainPlanner.Plan> plans;

        PlannedWorld(Path root) throws Exception {
            this.rig = BenchmarkWorkloads.createRig(root);
            this.plans = chunkPlanMap(rig.generator());
        }

        ColumnSample sample(int wx, int wz) throws Exception {
            int cx = Math.floorDiv(wx, 16);
            int cz = Math.floorDiv(wz, 16);
            ChunkPos pos = new ChunkPos(cx, cz);
            ChunkTerrainPlanner.Plan plan = plans.get(pos.toLong());
            if (plan == null) {
                ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, BenchmarkWorkloads.levelHeight(), rig.biomeRegistry(), (BlendingData) null);
                rig.generator().fillFromNoise(null, null, null, chunk).join();
                plan = plans.get(pos.toLong());
                assertNotNull(plan);
                BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        ChunkTerrainPlanner.ColumnPlan cp = plan.columns()[lz * 16 + lx];
                        if (cp.river().hasWater()) {
                            assertTrue(chunk.getBlockState(cursor.set(lx, cp.river().waterSurfaceY(), lz)).is(Blocks.WATER),
                                "Expected WATER at surface of wet column");
                            assertTrue(chunk.getBlockState(cursor.set(lx, cp.river().waterSurfaceY() + 1, lz)).isAir(),
                                "Expected AIR above water surface");
                        }
                    }
                }
            }
            int lx = Math.floorMod(wx, 16);
            int lz = Math.floorMod(wz, 16);
            ChunkTerrainPlanner.ColumnPlan cp = plan.columns()[lz * 16 + lx];
            return new ColumnSample(
                wx, wz,
                cp.originalSurfaceY(),
                cp.terrainTop(),
                cp.river().waterSurfaceY(),
                cp.river().hasWater(),
                cp.river().lake(),
                cp.river().influenced()
            );
        }

        ColumnSample[] sampleRowX(int x0, int x1, int z) throws Exception {
            ColumnSample[] out = new ColumnSample[x1 - x0 + 1];
            for (int x = x0; x <= x1; x++) {
                out[x - x0] = sample(x, z);
            }
            return out;
        }
    }

    static final class SyntheticGrid {
        final int minX, minZ, width, depth, tileSize, vegCellBlocks;
        final short[] heightDm;
        final byte[] veg;
        final int vegW, vegH;
        final byte[] rivers, riverOrder, riverHw, riverDist, riverNearHw, azimuth;
        final int[] reachId;
        final short[] stationId, waterY;
        /** Optional WG4 seabed layer (decimetres + source class); null until {@link #setBathymetry}. */
        short[] bathymetryDm;
        byte[] bathymetrySource;

        SyntheticGrid(int minX, int minZ, int width, int depth, int tileSize, int vegCellBlocks) {
            this.minX = minX;
            this.minZ = minZ;
            this.width = width;
            this.depth = depth;
            this.tileSize = tileSize;
            this.vegCellBlocks = vegCellBlocks;
            int n = width * depth;
            this.heightDm = new short[n];
            this.vegW = width / vegCellBlocks;
            this.vegH = depth / vegCellBlocks;
            this.veg = new byte[vegW * vegH];
            this.rivers = new byte[n];
            this.riverOrder = new byte[n];
            this.riverHw = new byte[n];
            this.riverDist = new byte[n];
            this.riverNearHw = new byte[n];
            this.azimuth = new byte[n];
            this.reachId = new int[n];
            this.stationId = new short[n];
            this.waterY = new short[n];
            java.util.Arrays.fill(this.veg, (byte) 5);
            java.util.Arrays.fill(this.riverDist, (byte) 255);
            java.util.Arrays.fill(this.waterY, (short) RiverStationColumn.WATER_NODATA);
        }

        void fillHeightMetres(double metres) {
            short dm = (short) Math.round(metres * 10.0);
            java.util.Arrays.fill(heightDm, dm);
        }

        void setHeightMetres(int wx, int wz, double metres) {
            int gx = wx - minX;
            int gz = wz - minZ;
            if (gx >= 0 && gx < width && gz >= 0 && gz < depth) {
                heightDm[gz * width + gx] = (short) Math.round(metres * 10.0);
            }
        }

        void setBathymetry(int x0, int x1, int z0, int z1, int decimetres, int sourceClass) {
            if (bathymetryDm == null) {
                bathymetryDm = new short[width * depth];
                bathymetrySource = new byte[width * depth];
                java.util.Arrays.fill(bathymetryDm, (short) BathymetryLayer.NODATA);
            }
            for (int z = Math.max(z0, minZ); z <= Math.min(z1, minZ + depth - 1); z++) {
                for (int x = Math.max(x0, minX); x <= Math.min(x1, minX + width - 1); x++) {
                    int idx = (z - minZ) * width + (x - minX);
                    bathymetryDm[idx] = (short) decimetres;
                    bathymetrySource[idx] = (byte) sourceClass;
                }
            }
        }

        void setVegetationAtBlock(int wx, int wz, int v) {
            int cx = Math.floorDiv(wx - minX, vegCellBlocks);
            int cz = Math.floorDiv(wz - minZ, vegCellBlocks);
            if (cx >= 0 && cx < vegW && cz >= 0 && cz < vegH) {
                veg[cz * vegW + cx] = (byte) v;
            }
        }

        void stampCircularLake(int cx, int cz, double radius, double basinHeightMetres) {
            stampEllipticalLake(cx, cz, radius, radius, basinHeightMetres);
        }

        void stampEllipticalLake(int cx, int cz, double rx, double rz, double basinHeightMetres) {
            int x0 = (int) Math.floor(cx - rx - 4);
            int x1 = (int) Math.ceil(cx + rx + 4);
            int z0 = (int) Math.floor(cz - rz - 4);
            int z1 = (int) Math.ceil(cz + rz + 4);
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    double nx = (x - cx) / rx;
                    double nz = (z - cz) / rz;
                    if (nx * nx + nz * nz <= 1.0) {
                        setHeightMetres(x, z, basinHeightMetres);
                        setVegetationAtBlock(x, z, UkGeoChunkGenerator.VEGETATION_FRESHWATER);
                    }
                }
            }
        }

        void stampStraightRiverZ(int centerX, int z0, int z1, int hw, int order, int reach, int wy) {
            stampLineRiver(centerX, z0, centerX, z1, hw, order, reach, wy);
        }

        void stampStraightRiverX(int x0, int x1, int centerZ, int hw, int order, int reach, int wy) {
            stampLineRiver(x0, centerZ, x1, centerZ, hw, order, reach, wy);
        }

        void stampStationBox(int x0, int x1, int z0, int z1, int reach, int wy) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    int gx = x - minX;
                    int gz = z - minZ;
                    if (gx < 0 || gx >= width || gz < 0 || gz >= depth) continue;
                    int idx = gz * width + gx;
                    if (reachId[idx] == 0) {
                        reachId[idx] = reach;
                        stationId[idx] = 1;
                        waterY[idx] = (short) wy;
                    }
                }
            }
        }

        void stampLineRiver(int x0, int z0, int x1, int z1, int hw, int order, int reach, int wy) {
            int bankReach = (int) Math.round(RiverBankFit.BANK_CARVE_REACH);
            int minBx = Math.min(x0, x1) - hw - bankReach - 4;
            int maxBx = Math.max(x0, x1) + hw + bankReach + 4;
            int minBz = Math.min(z0, z1) - hw - bankReach - 4;
            int maxBz = Math.max(z0, z1) + hw + bankReach + 4;
            double segDx = x1 - x0;
            double segDz = z1 - z0;
            double segLenSq = segDx * segDx + segDz * segDz;

            for (int z = minBz; z <= maxBz; z++) {
                int gz = z - minZ;
                if (gz < 0 || gz >= depth) continue;
                for (int x = minBx; x <= maxBx; x++) {
                    int gx = x - minX;
                    if (gx < 0 || gx >= width) continue;
                    double t = segLenSq == 0.0 ? 0.0 : Math.clamp(((x - x0) * segDx + (z - z0) * segDz) / segLenSq, 0.0, 1.0);
                    double projX = x0 + t * segDx;
                    double projZ = z0 + t * segDz;
                    double distCenter = Math.hypot(x - projX, z - projZ);
                    int idx = gz * width + gx;
                    if (distCenter <= hw + 0.01) {
                        rivers[idx] = (byte) 255;
                        riverOrder[idx] = (byte) Math.max(riverOrder[idx] & 0xFF, order);
                        riverHw[idx] = (byte) Math.max(riverHw[idx] & 0xFF, hw);
                        riverDist[idx] = 0;
                        riverNearHw[idx] = (byte) Math.max(riverNearHw[idx] & 0xFF, hw);
                        reachId[idx] = reach;
                        stationId[idx] = (short) (1 + (int) Math.round(t * 50.0));
                        waterY[idx] = (short) wy;
                        azimuth[idx] = 64;
                    } else {
                        double distOutsideMask = Math.max(0.5, distCenter - hw);
                        int code = Math.min(254, (int) Math.round(distOutsideMask * 2.0));
                        if (code < (riverDist[idx] & 0xFF)) {
                            riverDist[idx] = (byte) code;
                            riverNearHw[idx] = (byte) hw;
                        }
                        if (distOutsideMask <= bankReach + 0.25 && reachId[idx] == 0) {
                            reachId[idx] = reach;
                            stationId[idx] = (short) (1 + (int) Math.round(t * 50.0));
                            waterY[idx] = (short) wy;
                            azimuth[idx] = 64;
                        }
                    }
                }
            }
        }

        Path writeTo(Path root) throws IOException {
            Files.createDirectories(root);
            int tilesX = width / tileSize;
            int tilesZ = depth / tileSize;
            boolean useRegions = (tilesX % 2 == 0) && (tilesZ % 2 == 0);
            String manifest = """
                {
                  "format": "uk-raster-tiles-v1",
                  "tile_size": %d,
                  "world": {
                    "width": %d,
                    "depth": %d,
                    "padded_width": %d,
                    "padded_depth": %d,
                    "minecraft_min_x": %d,
                    "minecraft_min_z": %d,
                    "minecraft_max_x": %d,
                    "minecraft_max_z": %d
                  },
                  "height": {
                    "path": "height",
                    "extension": ".r16",
                    %s
                    "sea_level_y": 64
                  },
                  %s
                  "vegetation": {
                    "path": "vegetation",
                    "extension": ".u8",
                    "cell_blocks": %d
                  },
                  "rivers": {
                    "path": "water/rivers",
                    "extension": ".u8",
                    "order_path": "water/river_order",
                    "half_width_path": "water/river_half_width",
                    "distance_path": "water/river_distance",
                    "nearest_half_width_path": "water/river_nearest_half_width",
                    "distance_search_radius": 32,
                    "max_half_width": 20,
                    "station_schema_version": 1,
                    "reach_id_path": "water/river_reach_id",
                    "reach_id_extension": ".u32",
                    "station_id_path": "water/river_station_id",
                    "station_id_extension": ".u16",
                    "water_y_path": "water/river_water_y",
                    "water_y_extension": ".r16",
                    "flow_azimuth_path": "water/river_flow_azimuth",
                    "flow_azimuth_extension": ".u8"
                  }
                }
                """.formatted(
                tileSize, width, depth, width, depth,
                minX, minZ, minX + width - 1, minZ + depth - 1,
                useRegions ? "\"storage\": \"regions\", \"region_path\": \"height/regions\", \"region_extension\": \".r16rg\", \"region_tiles\": 2," : "",
                bathymetryDm == null ? "" : "\"bathymetry\": {\"path\": \"bathymetry\", \"extension\": \".r16\", \"schema_version\": 1, "
                    + "\"source_layer\": {\"path\": \"bathymetry_source\", \"extension\": \".u8\"}},",
                vegCellBlocks
            );
            Files.writeString(root.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);

            if (useRegions) {
                writeShortRegions(root.resolve("height/regions"), tileSize, tilesX, tilesZ, 2, heightDm, width);
            }
            for (int tz = 0; tz < tilesZ; tz++) {
                for (int tx = 0; tx < tilesX; tx++) {
                    String stem = "%03d_%03d".formatted(tx, tz);
                    if (!useRegions) {
                        writeShortTile(root.resolve("height/" + stem + ".r16"), heightDm, width, tx * tileSize, tz * tileSize, tileSize);
                    }
                    writeByteTile(root.resolve("water/rivers/" + stem + ".u8"), rivers, width, tx * tileSize, tz * tileSize, tileSize);
                    writeByteTile(root.resolve("water/river_order/" + stem + ".u8"), riverOrder, width, tx * tileSize, tz * tileSize, tileSize);
                    writeByteTile(root.resolve("water/river_half_width/" + stem + ".u8"), riverHw, width, tx * tileSize, tz * tileSize, tileSize);
                    writeByteTile(root.resolve("water/river_distance/" + stem + ".u8"), riverDist, width, tx * tileSize, tz * tileSize, tileSize);
                    writeByteTile(root.resolve("water/river_nearest_half_width/" + stem + ".u8"), riverNearHw, width, tx * tileSize, tz * tileSize, tileSize);
                    writeIntTile(root.resolve("water/river_reach_id/" + stem + ".u32"), reachId, width, tx * tileSize, tz * tileSize, tileSize);
                    writeShortTile(root.resolve("water/river_station_id/" + stem + ".u16"), stationId, width, tx * tileSize, tz * tileSize, tileSize);
                    writeShortTile(root.resolve("water/river_water_y/" + stem + ".r16"), waterY, width, tx * tileSize, tz * tileSize, tileSize);
                    writeByteTile(root.resolve("water/river_flow_azimuth/" + stem + ".u8"), azimuth, width, tx * tileSize, tz * tileSize, tileSize);
                    if (bathymetryDm != null) {
                        writeShortTile(root.resolve("bathymetry/" + stem + ".r16"), bathymetryDm, width, tx * tileSize, tz * tileSize, tileSize);
                        writeByteTile(root.resolve("bathymetry_source/" + stem + ".u8"), bathymetrySource, width, tx * tileSize, tz * tileSize, tileSize);
                    }
                }
            }

            int vegTilesX = Math.max(1, (vegW + tileSize - 1) / tileSize);
            int vegTilesZ = Math.max(1, (vegH + tileSize - 1) / tileSize);
            for (int tz = 0; tz < vegTilesZ; tz++) {
                for (int tx = 0; tx < vegTilesX; tx++) {
                    String stem = "%03d_%03d".formatted(tx, tz);
                    byte[] tile = new byte[tileSize * tileSize];
                    for (int lz = 0; lz < tileSize; lz++) {
                        int gz = tz * tileSize + lz;
                        if (gz >= vegH) continue;
                        for (int lx = 0; lx < tileSize; lx++) {
                            int gx = tx * tileSize + lx;
                            if (gx >= vegW) continue;
                            tile[lz * tileSize + lx] = veg[gz * vegW + gx];
                        }
                    }
                    Path p = root.resolve("vegetation/" + stem + ".u8");
                    Files.createDirectories(p.getParent());
                    Files.write(p, tile);
                }
            }
            return root;
        }

        private static void writeByteTile(Path p, byte[] src, int stride, int ox, int oz, int size) throws IOException {
            Files.createDirectories(p.getParent());
            byte[] out = new byte[size * size];
            for (int z = 0; z < size; z++) {
                System.arraycopy(src, (oz + z) * stride + ox, out, z * size, size);
            }
            Files.write(p, out);
        }

        private static void writeShortTile(Path p, short[] src, int stride, int ox, int oz, int size) throws IOException {
            Files.createDirectories(p.getParent());
            ByteBuffer bb = ByteBuffer.allocate(size * size * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (int z = 0; z < size; z++) {
                int row = (oz + z) * stride + ox;
                for (int x = 0; x < size; x++) {
                    bb.putShort(src[row + x]);
                }
            }
            Files.write(p, bb.array());
        }

        private static void writeIntTile(Path p, int[] src, int stride, int ox, int oz, int size) throws IOException {
            Files.createDirectories(p.getParent());
            ByteBuffer bb = ByteBuffer.allocate(size * size * 4).order(ByteOrder.LITTLE_ENDIAN);
            for (int z = 0; z < size; z++) {
                int row = (oz + z) * stride + ox;
                for (int x = 0; x < size; x++) {
                    bb.putInt(src[row + x]);
                }
            }
            Files.write(p, bb.array());
        }

        private static void writeShortRegions(Path dir, int tileSize, int tilesX, int tilesZ, int regionTiles, short[] src, int stride) throws IOException {
            Files.createDirectories(dir);
            int rxCount = tilesX / regionTiles;
            int rzCount = tilesZ / regionTiles;
            for (int rz = 0; rz < rzCount; rz++) {
                for (int rx = 0; rx < rxCount; rx++) {
                    int slots = regionTiles * regionTiles;
                    byte[][] comp = new byte[slots][];
                    for (int lz = 0; lz < regionTiles; lz++) {
                        for (int lx = 0; lx < regionTiles; lx++) {
                            int tx = rx * regionTiles + lx;
                            int tz = rz * regionTiles + lz;
                            ByteBuffer raw = ByteBuffer.allocate(tileSize * tileSize * 2).order(ByteOrder.LITTLE_ENDIAN);
                            for (int z = 0; z < tileSize; z++) {
                                int row = (tz * tileSize + z) * stride + tx * tileSize;
                                for (int x = 0; x < tileSize; x++) {
                                    raw.putShort(src[row + x]);
                                }
                            }
                            comp[lz * regionTiles + lx] = zlibCompress(raw.array());
                        }
                    }
                    int headerSize = 28 + slots * 12;
                    int total = headerSize;
                    for (byte[] b : comp) total += b.length;
                    ByteBuffer out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
                    out.put("UKRG".getBytes(StandardCharsets.US_ASCII));
                    out.putInt(1); // VERSION
                    out.putInt(tileSize);
                    out.putInt(regionTiles);
                    out.putInt(tileSize * tileSize * 2);
                    out.putInt(0); // defaultValue
                    out.putInt(slots);
                    long offset = headerSize;
                    for (byte[] b : comp) {
                        out.putLong(offset);
                        out.putInt(b.length);
                        offset += b.length;
                    }
                    for (byte[] b : comp) out.put(b);
                    Files.write(dir.resolve("%03d_%03d.r16rg".formatted(rx, rz)), out.array());
                }
            }
        }

        private static byte[] zlibCompress(byte[] raw) {
            Deflater deflater = new Deflater(Deflater.BEST_SPEED);
            try {
                deflater.setInput(raw);
                deflater.finish();
                ByteArrayOutputStream bos = new ByteArrayOutputStream(raw.length);
                byte[] buf = new byte[4096];
                while (!deflater.finished()) {
                    int n = deflater.deflate(buf);
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            } finally {
                deflater.end();
            }
        }
    }
}
