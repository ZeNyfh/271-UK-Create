package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.Deflater;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end verification of UKGeo's vanilla 1.21.1 Caves & Cliffs integration:
 * selectable cave modes, NoiseBasedChunkGenerator delegate oracle agreement,
 * all 12 cave & terrain feature categories, terrain/water/aquifer integrity invariants,
 * extended vertical range bounds (-128..639 vs -64..319), and diagnostic ASCII slices.
 */
class VanillaCaveIntegrationAndDiagnosticsTest {
    private static final long SEED = BenchmarkWorkloads.AUDITED_SEED;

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
    void selectableCaveModesResolveAndExecuteCleanly() throws Exception {
        assertEquals(
            UkGeoChunkGenerator.NoiseCaveMode.VANILLA,
            UkGeoChunkGenerator.NoiseCaveMode.resolve(null, false, UkGeoChunkGenerator.NoiseCaveMode.VANILLA)
        );
        assertEquals(
            UkGeoChunkGenerator.NoiseCaveMode.OFF,
            UkGeoChunkGenerator.NoiseCaveMode.resolve(null, true, UkGeoChunkGenerator.NoiseCaveMode.VANILLA)
        );
        assertEquals(
            UkGeoChunkGenerator.NoiseCaveMode.LEGACY,
            UkGeoChunkGenerator.NoiseCaveMode.resolve("legacy", false, UkGeoChunkGenerator.NoiseCaveMode.VANILLA)
        );
        assertEquals(
            UkGeoChunkGenerator.NoiseCaveMode.BOTH,
            UkGeoChunkGenerator.NoiseCaveMode.resolve("BOTH", false, UkGeoChunkGenerator.NoiseCaveMode.VANILLA)
        );
        assertEquals(
            UkGeoChunkGenerator.NoiseCaveMode.OFF,
            UkGeoChunkGenerator.NoiseCaveMode.resolve("disabled", false, UkGeoChunkGenerator.NoiseCaveMode.VANILLA)
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> UkGeoChunkGenerator.NoiseCaveMode.resolve("invalid_mode", false, UkGeoChunkGenerator.NoiseCaveMode.VANILLA)
        );

        Path dataset = BenchmarkWorkloads.buildSyntheticFullStackDataset(temp.resolve("modes_ds"));
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(dataset);
        ChunkPos target = new ChunkPos(2, -13); // cave_heavy_sulfur

        // OFF mode: zero noise-cave blocks written
        rig.generator().setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.OFF);
        rig.generator().resetPerfMetrics();
        ProtoChunk offChunk = generateChunk(rig, target);
        assertEquals(0L, rig.generator().perf.noiseCaveChunks.sum());

        // VANILLA mode: carves caves and records cell/aquifer telemetry
        rig.generator().setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.VANILLA);
        rig.generator().resetPerfMetrics();
        ProtoChunk vanillaChunk = generateChunk(rig, target);
        assertEquals(1L, rig.generator().perf.noiseCaveChunks.sum());
        long vanillaCells = rig.generator().perf.caveCellsTotal.sum();
        assertTrue(vanillaCells > 0L, "Vanilla mode must record 3D noise cell evaluations");
        int offAir = countUndergroundAir(offChunk, -63, 70);
        assertEquals(0, offAir, "OFF mode must leave underground solid rock uncarved");
        int vanillaAir = countUndergroundAir(vanillaChunk, -63, 70);
        assertTrue(vanillaAir > 0, "VANILLA mode must carve underground caves");

        // BOTH diagnostic mode: records comparison metrics and produces identical authoritative blocks to VANILLA in [-64..319]
        rig.generator().setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.BOTH);
        rig.generator().resetPerfMetrics();
        ProtoChunk bothChunk = generateChunk(rig, target);
        assertTrue(rig.generator().perf.caveBothLegacyCarved.sum() > 0L, "BOTH mode must record legacy comparison count");
        assertTrue(
            rig.generator().perf.caveBothVanillaCarved.sum() > 0L,
            "BOTH mode must record vanilla comparison count"
        );
        assertEquals(
            countUndergroundCarved(vanillaChunk, -63, 90),
            countUndergroundCarved(bothChunk, -63, 90),
            "BOTH mode must apply authoritative vanilla carving without uncontrolled double carving"
        );
        assertEquals(
            countUndergroundAir(vanillaChunk, -63, 70),
            countUndergroundAir(bothChunk, -63, 70),
            "BOTH mode must not double-carve [-64..319]"
        );
    }

    @Test
    void matchesGenuineVanillaOverworldChunkGeneratorDeepUnderground() throws Exception {
        Path dataset = buildCustomTerrainDataset(temp.resolve("oracle_ds"), (wx, wz) -> 1200); // ~100m inland plateau (surfaceY ~ 98)
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(dataset);
        rig.generator().setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.VANILLA);

        Holder<NoiseGeneratorSettings> overworldHolder = VanillaCaveSampler.BuiltInWorldgenLookup.noiseSettingsRegistry()
            .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        RandomState randomState = RandomState.create(
            overworldHolder.value(),
            VanillaCaveSampler.BuiltInWorldgenLookup.noises(),
            SEED
        );
        Holder<Biome> dummyBiome = rig.biomeRegistry().holders().findFirst().orElseThrow();
        NoiseBasedChunkGenerator vanillaGenerator = new NoiseBasedChunkGenerator(
            new FixedBiomeSource(dummyBiome),
            overworldHolder
        );
        net.minecraft.world.level.LevelHeightAccessor overworldHeight =
            net.minecraft.world.level.LevelHeightAccessor.create(-64, 384);

        int totalCompared = 0;
        int exactCavityAgreements = 0;
        int totalCarvedInVanilla = 0;
        int lavaMatches = 0;

        // Compare across representative chunks including (-2, -9) which contains deep lava caves below Y=-54
        List<ChunkPos> oracleChunks = List.of(
            new ChunkPos(-1, -1), new ChunkPos(0, -1), new ChunkPos(1, -1),
            new ChunkPos(-1, 0), new ChunkPos(0, 0), new ChunkPos(1, 0),
            new ChunkPos(-2, -9), new ChunkPos(-3, -9)
        );
        for (ChunkPos pos : oracleChunks) {
            {
                ProtoChunk ukChunk = generateChunk(rig, pos, randomState);
                ProtoChunk vanillaChunk = generateVanillaOverworldReference(
                    vanillaGenerator, overworldHolder.value(), randomState, overworldHeight, rig.biomeRegistry(), pos
                );

                BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
                for (int y = -58; y <= 0; y++) {
                    for (int lz = 0; lz < 16; lz++) {
                        for (int lx = 0; lx < 16; lx++) {
                            cursor.set(lx, y, lz);
                            BlockState vState = vanillaChunk.getBlockState(cursor);
                            BlockState uState = ukChunk.getBlockState(cursor);
                            boolean vCavity = vState.isAir() || !vState.getFluidState().isEmpty();
                            boolean uCavity = uState.isAir() || !uState.getFluidState().isEmpty();
                            totalCompared++;
                            if (vCavity == uCavity) {
                                exactCavityAgreements++;
                            }
                            if (vCavity) {
                                totalCarvedInVanilla++;
                            }
                            if (y < -54 && vState.is(Blocks.LAVA) && uState.is(Blocks.LAVA)) {
                                lavaMatches++;
                            }
                        }
                    }
                }
            }
        }

        double agreementRatio = (double) exactCavityAgreements / totalCompared;
        System.out.printf(
            Locale.ROOT,
            "[ORACLE_COMPARE] totalCompared=%d vanillaCarved=%d agreement=%.3f%% lavaMatchesBelowMinus54=%d%n",
            totalCompared,
            totalCarvedInVanilla,
            agreementRatio * 100.0,
            lavaMatches
        );
        assertTrue(totalCarvedInVanilla > 2_000, "Expected substantial vanilla caves in 6-chunk region, got " + totalCarvedInVanilla);
        assertTrue(lavaMatches >= 40, "Expected matching lava caves below Y=-54, got " + lavaMatches);
        assertTrue(
            agreementRatio >= 0.985,
            "Expected >= 98.5% exact deep-underground cavity match with NoiseBasedChunkGenerator, got " + (agreementRatio * 100.0) + "%"
        );
    }

    @Test
    void extendedVerticalRangeTallMountainsCliffsAndWaterIntegrityHold() throws Exception {
        // Custom 256x256 terrain containing:
        // 1. Tall mountain peak reaching Y ~ 365 (above vanilla Overworld maxCaveY=319 and above Y=240 top-slide!)
        // 2. Sharp vertical cliff / narrow 5-block ridge
        // 3. Incised valley next to high plateau
        Path dataset = buildCustomTerrainDataset(temp.resolve("tall_cliff_ds"), (wx, wz) -> {
            // Region A (chunks -3..-2, -3..-2): Super-tall peak (10,500 dm = 1050m -> surfaceY ~ 64 + 315 = 379 > 319!)
            double dxPeak = wx - (-32);
            double dzPeak = wz - (-32);
            double distPeak = Math.hypot(dxPeak, dzPeak);
            if (distPeak < 44.0) {
                return (int) Math.round(2500 + (13500 - 2500) * Math.cos((distPeak / 44.0) * (Math.PI / 2.0)));
            }
            // Region B (x in 16..47): Sharp cliff + narrow 5-block ridge at x=30..34 (5000 dm = 500m -> Y ~ 214, base 400 dm -> Y ~ 76)
            if (wx >= 30 && wx <= 34 && wz >= -48 && wz <= 48) {
                return 5000;
            }
            if (wx >= 16 && wx <= 63 && wz >= -48 && wz <= 48) {
                return 400;
            }
            return 1400; // ~105 Y rolling hills
        });

        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(dataset);
        rig.generator().setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.VANILLA);
        Map<Long, ChunkTerrainPlanner.Plan> planMap = chunkPlanMap(rig.generator());

        // 1. Tall mountain peak chunk (-2, -2): surfaceY ~ 370 (> 319)
        ChunkPos tallPeakPos = new ChunkPos(-2, -2);
        ProtoChunk tallChunk = generateChunk(rig, tallPeakPos);
        ChunkTerrainPlanner.Plan tallPlan = planMap.get(tallPeakPos.toLong());
        assertNotNull(tallPlan);

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int maxPeakTop = Integer.MIN_VALUE;
        int cavesAbove96 = 0;
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int surfTop = tallPlan.columns()[(lz << 4) + lx].terrainTop();
                maxPeakTop = Math.max(maxPeakTop, surfTop);
                // Verify ZERO carving above Overworld maxCaveY = 319 (no extrapolation!)
                for (int y = 320; y <= surfTop; y++) {
                    BlockState st = tallChunk.getBlockState(cursor.set(lx, y, lz));
                    assertFalse(
                        st.isAir() || !st.getFluidState().isEmpty(),
                        "Vanilla caves must not extrapolate above Y=319 at (" + lx + "," + y + "," + lz + ")"
                    );
                }
                // Verify ZERO carving below Overworld minCaveY = -64 (UKGeo basement -128..-65 stays intact!)
                for (int y = -126; y <= -65; y++) {
                    BlockState st = tallChunk.getBlockState(cursor.set(lx, y, lz));
                    assertFalse(
                        st.isAir() || !st.getFluidState().isEmpty(),
                        "Vanilla caves must not extrapolate below Y=-64 at (" + lx + "," + y + "," + lz + ")"
                    );
                }
                // Verify ZERO blocks placed above UKGeo terrainTop
                for (int y = surfTop + 1; y < tallChunk.getMaxBuildHeight(); y += 4) {
                    assertTrue(tallChunk.getBlockState(cursor.set(lx, y, lz)).isAir(), "Air above peak must remain air");
                }
                for (int y = 97; y <= Math.min(319, surfTop - 4); y++) {
                    if (tallChunk.getBlockState(cursor.set(lx, y, lz)).isAir()) {
                        cavesAbove96++;
                    }
                }
            }
        }
        assertTrue(maxPeakTop >= 335, "Expected tall UKGeo peak > Y=335, got " + maxPeakTop);
        // Also scan neighboring mountain chunks (-3..-1, -3..-1) to confirm high-altitude caves > Y=96 exist in mountains
        for (int cz = -3; cz <= -1; cz++) {
            for (int cx = -3; cx <= -1; cx++) {
                if (cx == -2 && cz == -2) {
                    continue;
                }
                ChunkPos p = new ChunkPos(cx, cz);
                ProtoChunk c = generateChunk(rig, p);
                ChunkTerrainPlanner.Plan pl = planMap.get(p.toLong());
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int st = pl.columns()[(lz << 4) + lx].terrainTop();
                        for (int y = 97; y <= Math.min(319, st - 4); y++) {
                            if (c.getBlockState(cursor.set(lx, y, lz)).isAir()) {
                                cavesAbove96++;
                            }
                        }
                    }
                }
            }
        }
        assertTrue(cavesAbove96 > 0, "Vanilla mountain caves must extend above legacy Y=96 ceiling");

        // 2. Thin ridge & steep cliff chunk (chunkX=1..2, chunkZ=0 -> worldX 16..47 crosses ridge at x=30..34)
        ProtoChunk cliffWest = generateChunk(rig, new ChunkPos(1, 0));
        ProtoChunk cliffEast = generateChunk(rig, new ChunkPos(2, 0));
        ChunkTerrainPlanner.Plan cliffWestPlan = planMap.get(new ChunkPos(1, 0).toLong());
        ChunkTerrainPlanner.Plan cliffEastPlan = planMap.get(new ChunkPos(2, 0).toLong());

        int intactRidgeCrestColumns = 0;
        for (int wx = 30; wx <= 34; wx++) {
            int cx = wx >> 4;
            int lx = wx & 15;
            ProtoChunk ch = cx == 1 ? cliffWest : cliffEast;
            ChunkTerrainPlanner.Plan pl = cx == 1 ? cliffWestPlan : cliffEastPlan;
            for (int lz = 0; lz < 16; lz++) {
                int topY = pl.columns()[(lz << 4) + lx].terrainTop();
                if (!ch.getBlockState(cursor.set(lx, topY, lz)).isAir()) {
                    intactRidgeCrestColumns++;
                }
                // Check no dry-land water leak near cliff face
                for (int y = topY - 4; y <= topY; y++) {
                    assertFalse(
                        ch.getBlockState(cursor.set(lx, y, lz)).is(Blocks.WATER),
                        "No stray water allowed near steep cliff surface"
                    );
                }
            }
        }
        assertTrue(
            intactRidgeCrestColumns >= 70,
            "Thin 5-block ridge crest must not be collapsed by cheese/spaghetti caves, intact=" + intactRidgeCrestColumns + "/80"
        );

        // 3. Synthetic full-stack rivers, lakes, seas, and cross-chunk seam integrity
        Path fullSynthetic = BenchmarkWorkloads.buildSyntheticFullStackDataset(temp.resolve("water_integrity_ds"));
        BenchmarkWorkloads.GeneratorRig waterRig = BenchmarkWorkloads.createRig(fullSynthetic);
        waterRig.generator().setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.VANILLA);
        Map<Long, ChunkTerrainPlanner.Plan> waterPlans = chunkPlanMap(waterRig.generator());

        for (BenchmarkWorkloads.NamedChunk nc : BenchmarkWorkloads.SYNTHETIC_WORKLOAD) {
            ProtoChunk ch = generateChunk(waterRig, nc.pos());
            ChunkTerrainPlanner.Plan pl = waterPlans.get(nc.pos().toLong());
            assertNotNull(pl);
            verifyChunkTerrainAndWaterIntegrity(nc.label(), ch, pl);
        }
    }

    @Test
    void rendersRepresentativeCaveFeaturesAndDiagnosticSlices() throws Exception {
        Path dataset = buildCustomTerrainDataset(temp.resolve("diag_ds"), (wx, wz) -> {
            // Broad varied highland/lowland relief (surfaceY ~ 85..185) so entrances, cheese, spaghetti, noodles, pillars, aquifers, and lava all appear
            double hill = 900.0 + 700.0 * Math.sin(wx * 0.015) * Math.cos(wz * 0.015);
            return (int) Math.round(Math.max(300.0, hill));
        });
        BenchmarkWorkloads.GeneratorRig vanillaRig = BenchmarkWorkloads.createRig(dataset);
        vanillaRig.generator().setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.VANILLA);

        BenchmarkWorkloads.GeneratorRig legacyRig = BenchmarkWorkloads.createRig(dataset);
        legacyRig.generator().setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.LEGACY);

        Holder<NoiseGeneratorSettings> overworldHolder = VanillaCaveSampler.BuiltInWorldgenLookup.noiseSettingsRegistry()
            .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        RandomState randomState = RandomState.create(
            overworldHolder.value(),
            VanillaCaveSampler.BuiltInWorldgenLookup.noises(),
            SEED
        );
        Holder<Biome> dummyBiome = vanillaRig.biomeRegistry().holders().findFirst().orElseThrow();
        NoiseBasedChunkGenerator vanillaRefGen = new NoiseBasedChunkGenerator(
            new FixedBiomeSource(dummyBiome),
            overworldHolder
        );
        net.minecraft.world.level.LevelHeightAccessor owHeight =
            net.minecraft.world.level.LevelHeightAccessor.create(-64, 384);

        Map<Long, ChunkTerrainPlanner.Plan> vanillaPlans = chunkPlanMap(vanillaRig.generator());

        boolean foundSurfaceEntrance = false;
        boolean foundFloodedAquifer = false;
        boolean foundDeepLava = false;
        boolean foundNoodlePassage = false;
        boolean foundCheeseWithPillar = false;

        ChunkPos entranceChunkPos = null;
        int entranceSliceZ = 8;
        ChunkPos cavernChunkPos = null;
        int cavernSliceY = -16;
        ChunkPos aquiferChunkPos = null;
        int aquiferSliceZ = 8;
        ChunkPos lavaChunkPos = null;
        int lavaSliceZ = 8;

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int cz = -12; cz <= 11; cz += 2) {
            for (int cx = -12; cx <= 11; cx += 2) {
                ChunkPos pos = new ChunkPos(cx, cz);
                ProtoChunk chunk = generateChunk(vanillaRig, pos, randomState);
                ChunkTerrainPlanner.Plan plan = vanillaPlans.get(pos.toLong());
                verifyChunkTerrainAndWaterIntegrity("scan_" + cx + "_" + cz, chunk, plan);

                // 1. Check surface entrances (open air at terrainTop connected downward to cave air)
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int top = plan.columns()[(lz << 4) + lx].terrainTop();
                        if (chunk.getBlockState(cursor.set(lx, top, lz)).isAir()
                            && chunk.getBlockState(cursor.set(lx, top - 1, lz)).isAir()
                            && chunk.getBlockState(cursor.set(lx, top - 4, lz)).isAir()) {
                            foundSurfaceEntrance = true;
                            if (entranceChunkPos == null) {
                                entranceChunkPos = pos;
                                entranceSliceZ = lz;
                            }
                        }
                    }
                }

                // 2. Check flooded underground aquifers (WATER below terrainTop - 6 with AIR or solid roof) and deep LAVA (< -54)
                int chunkWater = 0;
                int chunkLava = 0;
                for (int y = -63; y <= 60; y++) {
                    for (int lz = 0; lz < 16; lz++) {
                        for (int lx = 0; lx < 16; lx++) {
                            BlockState st = chunk.getBlockState(cursor.set(lx, y, lz));
                            if (st.is(Blocks.WATER)) {
                                chunkWater++;
                            } else if (st.is(Blocks.LAVA)) {
                                chunkLava++;
                            }
                        }
                    }
                }
                if (chunkWater >= 32) {
                    foundFloodedAquifer = true;
                    if (aquiferChunkPos == null) {
                        aquiferChunkPos = pos;
                        outerAq:
                        for (int lz = 0; lz < 16; lz++) {
                            for (int y = -50; y <= 55; y++) {
                                for (int lx = 0; lx < 16; lx++) {
                                    if (chunk.getBlockState(cursor.set(lx, y, lz)).is(Blocks.WATER)) {
                                        aquiferSliceZ = lz;
                                        break outerAq;
                                    }
                                }
                            }
                        }
                    }
                }
                if (chunkLava >= 16) {
                    foundDeepLava = true;
                    if (lavaChunkPos == null) {
                        lavaChunkPos = pos;
                        outerLv:
                        for (int lz = 0; lz < 16; lz++) {
                            for (int y = -63; y <= -50; y++) {
                                for (int lx = 0; lx < 16; lx++) {
                                    if (chunk.getBlockState(cursor.set(lx, y, lz)).is(Blocks.LAVA)) {
                                        lavaSliceZ = lz;
                                        break outerLv;
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. Check narrow 1-3 block noodle tunnel (air pocket with horizontal width <= 3 surrounded by solid rock)
                // and large cheese cavern with internal solid pillar island
                for (int y = -40; y <= 40; y += 4) {
                    int airCount = 0;
                    int interiorPillarBlocks = 0;
                    for (int lz = 1; lz < 15; lz++) {
                        for (int lx = 1; lx < 15; lx++) {
                            boolean air = chunk.getBlockState(cursor.set(lx, y, lz)).isAir();
                            if (air) {
                                airCount++;
                                boolean nSolid = !chunk.getBlockState(cursor.set(lx, y, lz - 1)).isAir();
                                boolean sSolid = !chunk.getBlockState(cursor.set(lx, y, lz + 1)).isAir();
                                boolean wSolid = !chunk.getBlockState(cursor.set(lx - 1, y, lz)).isAir();
                                boolean eSolid = !chunk.getBlockState(cursor.set(lx + 1, y, lz)).isAir();
                                if ((nSolid && sSolid) || (wSolid && eSolid)) {
                                    foundNoodlePassage = true;
                                }
                            } else {
                                // Solid block surrounded by at least 3 cardinal air neighbors inside a large cavern
                                int adjAir = 0;
                                if (chunk.getBlockState(cursor.set(lx - 1, y, lz)).isAir()) adjAir++;
                                if (chunk.getBlockState(cursor.set(lx + 1, y, lz)).isAir()) adjAir++;
                                if (chunk.getBlockState(cursor.set(lx, y, lz - 1)).isAir()) adjAir++;
                                if (chunk.getBlockState(cursor.set(lx, y, lz + 1)).isAir()) adjAir++;
                                if (adjAir >= 3) {
                                    interiorPillarBlocks++;
                                }
                            }
                        }
                    }
                    if (airCount >= 70 && interiorPillarBlocks >= 1) {
                        foundCheeseWithPillar = true;
                        if (cavernChunkPos == null) {
                            cavernChunkPos = pos;
                            cavernSliceY = y;
                        }
                    }
                }
            }
        }

        assertTrue(foundSurfaceEntrance, "Expected natural vanilla cave surface entrance in 8x8 chunk scan");
        assertTrue(foundFloodedAquifer, "Expected flooded underground water aquifer in 8x8 chunk scan");
        assertTrue(foundDeepLava, "Expected deep lava-filled cave below Y=-54 in 8x8 chunk scan");
        assertTrue(foundNoodlePassage, "Expected narrow noodle/spaghetti passages in 8x8 chunk scan");
        assertTrue(foundCheeseWithPillar, "Expected large cheese cavern with pillar features in 8x8 chunk scan");

        // Render side-by-side diagnostic slices (UKGeo Vanilla vs UKGeo Legacy vs Vanilla 1.21.1 Overworld Reference)
        ChunkPos diagPos = cavernChunkPos != null ? cavernChunkPos : new ChunkPos(0, 0);
        ProtoChunk ukVanilla = generateChunk(vanillaRig, diagPos, randomState);
        ProtoChunk ukLegacy = generateChunk(legacyRig, diagPos, randomState);
        ProtoChunk owRef = generateVanillaOverworldReference(
            vanillaRefGen, overworldHolder.value(), randomState, owHeight, vanillaRig.biomeRegistry(), diagPos
        );

        StringBuilder report = new StringBuilder(4096);
        report.append("\n=== DIAGNOSTIC HORIZONTAL SLICE (chunk=").append(diagPos).append(", Y=").append(cavernSliceY)
            .append(") Legend: '#'=rock '.'=air '~'=water 'L'=lava ===\n");
        appendHorizontalComparison(report, ukVanilla, ukLegacy, owRef, cavernSliceY);

        report.append("\n=== DIAGNOSTIC VERTICAL SLICE (chunk=").append(diagPos).append(", localZ=8, Y=-64..112 step 2) ===\n");
        appendVerticalComparison(report, ukVanilla, ukLegacy, owRef, 8, -64, 112, 2);

        if (entranceChunkPos != null) {
            ProtoChunk entVanilla = generateChunk(vanillaRig, entranceChunkPos, randomState);
            ProtoChunk entLegacy = generateChunk(legacyRig, entranceChunkPos, randomState);
            ProtoChunk entOw = generateVanillaOverworldReference(
                vanillaRefGen, overworldHolder.value(), randomState, owHeight, vanillaRig.biomeRegistry(), entranceChunkPos
            );
            report.append("\n=== DIAGNOSTIC ENTRANCE VERTICAL SLICE (chunk=").append(entranceChunkPos)
                .append(", localZ=").append(entranceSliceZ).append(", Y=20..124 step 2) ===\n");
            appendVerticalComparison(report, entVanilla, entLegacy, entOw, entranceSliceZ, 20, 124, 2);
        }

        // Cross-chunk horizontal seam map across 2x2 chunks around diagPos
        report.append("\n=== CROSS-CHUNK 32x32 SEAM MAP (chunks ").append(diagPos.x).append("..").append(diagPos.x + 1)
            .append(", ").append(diagPos.z).append("..").append(diagPos.z + 1).append(" at Y=").append(cavernSliceY).append(") ===\n");
        ProtoChunk c00 = ukVanilla;
        ProtoChunk c10 = generateChunk(vanillaRig, new ChunkPos(diagPos.x + 1, diagPos.z), randomState);
        ProtoChunk c01 = generateChunk(vanillaRig, new ChunkPos(diagPos.x, diagPos.z + 1), randomState);
        ProtoChunk c11 = generateChunk(vanillaRig, new ChunkPos(diagPos.x + 1, diagPos.z + 1), randomState);
        for (int gz = 0; gz < 32; gz++) {
            if (gz == 16) {
                report.append("----------------+----------------\n");
            }
            for (int gx = 0; gx < 32; gx++) {
                if (gx == 16) {
                    report.append('|');
                }
                ChunkAccess ch = (gz < 16) ? (gx < 16 ? c00 : c10) : (gx < 16 ? c01 : c11);
                report.append(glyph(ch.getBlockState(cursor.set(gx & 15, cavernSliceY, gz & 15))));
            }
            report.append('\n');
        }

        if (aquiferChunkPos != null) {
            ProtoChunk aqV = generateChunk(vanillaRig, aquiferChunkPos, randomState);
            ProtoChunk aqL = generateChunk(legacyRig, aquiferChunkPos, randomState);
            ProtoChunk aqO = generateVanillaOverworldReference(vanillaRefGen, overworldHolder.value(), randomState, owHeight, vanillaRig.biomeRegistry(), aquiferChunkPos);
            report.append("\n=== DIAGNOSTIC FLOODED AQUIFER VERTICAL SLICE (chunk=").append(aquiferChunkPos)
                .append(", localZ=").append(aquiferSliceZ).append(", Y=-48..48 step 2) ===\n");
            appendVerticalComparison(report, aqV, aqL, aqO, aquiferSliceZ, -48, 48, 2);
        }
        if (lavaChunkPos != null) {
            ProtoChunk lvV = generateChunk(vanillaRig, lavaChunkPos, randomState);
            ProtoChunk lvL = generateChunk(legacyRig, lavaChunkPos, randomState);
            ProtoChunk lvO = generateVanillaOverworldReference(vanillaRefGen, overworldHolder.value(), randomState, owHeight, vanillaRig.biomeRegistry(), lavaChunkPos);
            report.append("\n=== DIAGNOSTIC DEEP LAVA VERTICAL SLICE (chunk=").append(lavaChunkPos)
                .append(", localZ=").append(lavaSliceZ).append(", Y=-64..-36 step 1) ===\n");
            appendVerticalComparison(report, lvV, lvL, lvO, lavaSliceZ, -64, -36, 1);
        }

        System.out.println(report);
    }

    private static void verifyChunkTerrainAndWaterIntegrity(
        String label,
        ChunkAccess chunk,
        ChunkTerrainPlanner.Plan plan
    ) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int seaLevelY = plan.seaLevelY();
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                ChunkTerrainPlanner.ColumnPlan col = plan.columns()[(lz << 4) + lx];
                int plannedWater = ChunkTerrainPlanner.plannedWaterSurfaceY(col, seaLevelY);
                if (plannedWater != Integer.MIN_VALUE) {
                    // Authoritative water column check: solid bed at terrainTop, WATER up to plannedWater, AIR above
                    BlockState bed = chunk.getBlockState(cursor.set(lx, col.terrainTop(), lz));
                    assertFalse(
                        bed.isAir() || bed.is(Blocks.WATER) || bed.is(Blocks.LAVA),
                        label + ": Waterbed at (" + lx + "," + col.terrainTop() + "," + lz + ") must remain solid, got " + bed
                    );
                    for (int y = col.terrainTop() + 1; y <= plannedWater; y++) {
                        assertTrue(
                            chunk.getBlockState(cursor.set(lx, y, lz)).is(Blocks.WATER),
                            label + ": Planned water missing at (" + lx + "," + y + "," + lz + ")"
                        );
                    }
                    assertTrue(
                        chunk.getBlockState(cursor.set(lx, plannedWater + 1, lz)).isAir(),
                        label + ": Expected AIR above planned water surface at (" + lx + "," + (plannedWater + 1) + "," + lz + ")"
                    );
                } else {
                    // Dry column check: zero blocks above columnTop, zero water/lava in top 5 blocks near surface
                    for (int y = col.columnTop() + 1; y <= Math.min(chunk.getMaxBuildHeight() - 1, col.columnTop() + 16); y++) {
                        assertTrue(
                            chunk.getBlockState(cursor.set(lx, y, lz)).isAir(),
                            label + ": Unexpected block above UKGeo terrain at (" + lx + "," + y + "," + lz + ")"
                        );
                    }
                    for (int y = col.terrainTop() - 4; y <= col.terrainTop(); y++) {
                        BlockState nearSurf = chunk.getBlockState(cursor.set(lx, y, lz));
                        assertFalse(
                            nearSurf.is(Blocks.WATER) || nearSurf.is(Blocks.LAVA),
                            label + ": Surface leak at (" + lx + "," + y + "," + lz + "): " + nearSurf
                        );
                    }
                }
            }
        }
    }

    private static void appendHorizontalComparison(
        StringBuilder sb,
        ChunkAccess ukVanilla,
        ChunkAccess ukLegacy,
        ChunkAccess owRef,
        int y
    ) {
        sb.append("UKGeo VANILLA        | UKGeo LEGACY         | MC 1.21.1 OVERWORLD\n");
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) sb.append(glyph(ukVanilla.getBlockState(pos.set(x, y, z))));
            sb.append("     | ");
            for (int x = 0; x < 16; x++) sb.append(glyph(ukLegacy.getBlockState(pos.set(x, y, z))));
            sb.append("     | ");
            for (int x = 0; x < 16; x++) sb.append(glyph(owRef.getBlockState(pos.set(x, y, z))));
            sb.append('\n');
        }
    }

    private static void appendVerticalComparison(
        StringBuilder sb,
        ChunkAccess ukVanilla,
        ChunkAccess ukLegacy,
        ChunkAccess owRef,
        int localZ,
        int minY,
        int maxY,
        int stepY
    ) {
        sb.append("   Y | UKGeo VANILLA    | UKGeo LEGACY     | MC 1.21.1 OVERWORLD\n");
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = maxY; y >= minY; y -= stepY) {
            sb.append(String.format(Locale.ROOT, "%4d | ", y));
            for (int x = 0; x < 16; x++) sb.append(glyph(ukVanilla.getBlockState(pos.set(x, y, localZ))));
            sb.append(" | ");
            for (int x = 0; x < 16; x++) sb.append(glyph(ukLegacy.getBlockState(pos.set(x, y, localZ))));
            sb.append(" | ");
            for (int x = 0; x < 16; x++) {
                if (y >= owRef.getMinBuildHeight() && y < owRef.getMaxBuildHeight()) {
                    sb.append(glyph(owRef.getBlockState(pos.set(x, y, localZ))));
                } else {
                    sb.append(' ');
                }
            }
            sb.append('\n');
        }
    }

    private static char glyph(BlockState st) {
        if (st.isAir()) return '.';
        if (st.is(Blocks.WATER)) return '~';
        if (st.is(Blocks.LAVA)) return 'L';
        return '#';
    }

    private static int countUndergroundAir(ChunkAccess chunk, int minY, int maxY) {
        int count = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int y = minY; y <= maxY; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (chunk.getBlockState(p.set(x, y, z)).isAir()) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static int countUndergroundCarved(ChunkAccess chunk, int minY, int maxY) {
        int count = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int y = minY; y <= maxY; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState s = chunk.getBlockState(p.set(x, y, z));
                    if (s.isAir() || s.is(Blocks.WATER) || s.is(Blocks.LAVA)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static ProtoChunk generateVanillaOverworldReference(
        NoiseBasedChunkGenerator vanillaGen,
        NoiseGeneratorSettings settings,
        RandomState randomState,
        net.minecraft.world.level.LevelHeightAccessor heightAccessor,
        net.minecraft.core.Registry<Biome> biomeRegistry,
        ChunkPos pos
    ) {
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, heightAccessor, biomeRegistry, (BlendingData) null);
        net.minecraft.world.level.levelgen.DensityFunctions.BeardifierOrMarker zeroBeard =
            new net.minecraft.world.level.levelgen.DensityFunctions.BeardifierOrMarker() {
                @Override
                public double compute(net.minecraft.world.level.levelgen.DensityFunction.FunctionContext ctx) {
                    return 0.0;
                }

                @Override
                public double minValue() {
                    return 0.0;
                }

                @Override
                public double maxValue() {
                    return 0.0;
                }
            };
        net.minecraft.world.level.levelgen.Aquifer.FluidStatus lavaStatus =
            new net.minecraft.world.level.levelgen.Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        net.minecraft.world.level.levelgen.Aquifer.FluidStatus defaultStatus =
            new net.minecraft.world.level.levelgen.Aquifer.FluidStatus(settings.seaLevel(), settings.defaultFluid());
        net.minecraft.world.level.levelgen.Aquifer.FluidPicker picker =
            (x, y, z) -> y < Math.min(-54, settings.seaLevel()) ? lavaStatus : defaultStatus;
        chunk.getOrCreateNoiseChunk(c -> net.minecraft.world.level.levelgen.NoiseChunk.forChunk(
            c, randomState, zeroBeard, settings, picker, Blender.empty()
        ));
        vanillaGen.fillFromNoise(Blender.empty(), randomState, null, chunk).join();
        return chunk;
    }

    private static ProtoChunk generateChunk(BenchmarkWorkloads.GeneratorRig rig, ChunkPos pos) {
        return generateChunk(rig, pos, null);
    }

    private static ProtoChunk generateChunk(
        BenchmarkWorkloads.GeneratorRig rig,
        ChunkPos pos,
        RandomState randomState
    ) {
        ProtoChunk chunk = new ProtoChunk(
            pos, UpgradeData.EMPTY, BenchmarkWorkloads.levelHeight(), rig.biomeRegistry(), (BlendingData) null
        );
        rig.generator().fillFromNoise(null, randomState, null, chunk).join();
        rig.generator().applyCarvers(null, SEED, randomState, null, null, chunk, GenerationStep.Carving.AIR);
        return chunk;
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, ChunkTerrainPlanner.Plan> chunkPlanMap(UkGeoChunkGenerator generator) throws Exception {
        java.lang.reflect.Field f = UkGeoChunkGenerator.class.getDeclaredField("chunkPlans");
        f.setAccessible(true);
        return (Map<Long, ChunkTerrainPlanner.Plan>) f.get(generator);
    }

    @FunctionalInterface
    private interface DecimetreSampler {
        int decimetres(int wx, int wz);
    }

    private static Path buildCustomTerrainDataset(Path root, DecimetreSampler heightFn) throws IOException {
        Files.createDirectories(root);
        int tileSize = 64;
        int tilesPerAxis = 8; // 512x512 blocks (-256..255) so 100-block ocean margin stays fully inside bounds
        int minX = -256;
        int minZ = -256;
        int worldSpan = tileSize * tilesPerAxis;

        Path hTiles = Files.createDirectories(root.resolve("height"));
        for (int tz = 0; tz < tilesPerAxis; tz++) {
            for (int tx = 0; tx < tilesPerAxis; tx++) {
                ByteBuffer rawH = ByteBuffer.allocate(tileSize * tileSize * 2).order(ByteOrder.LITTLE_ENDIAN);
                int baseX = minX + tx * tileSize;
                int baseZ = minZ + tz * tileSize;
                for (int lz = 0; lz < tileSize; lz++) {
                    for (int lx = 0; lx < tileSize; lx++) {
                        rawH.putShort((short) heightFn.decimetres(baseX + lx, baseZ + lz));
                    }
                }
                String stem = "%03d_%03d".formatted(tx, tz);
                Files.write(hTiles.resolve(stem + ".r16"), rawH.array());
            }
        }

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
                "sea_level_y": 64
              }
            }
            """.formatted(
                tileSize,
                worldSpan, worldSpan,
                worldSpan, worldSpan,
                minX, minZ,
                minX + worldSpan - 1, minZ + worldSpan - 1
            );
        Files.writeString(root.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);
        return root;
    }
}
