package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * WG3.2 regression and diagnostic suite for coastal cave openings, underground fluids,
 * world-coordinate-deterministic preliminary surface lookups, and UKGeo ocean/river/lake boundaries.
 *
 * <p>Covers all 10 required synthetic coastal scenarios, compares UKGeo {@link VanillaCaveAquifer}
 * directly against Minecraft 1.21.1's genuine {@link Aquifer.NoiseBasedAquifer}, and emits
 * vertical/horizontal block slices ({@code # . ~ L}) and 6-category aquifer decision maps.
 */
class CoastalCaveAquiferRegressionTest {
    private static final long SEED = BenchmarkWorkloads.AUDITED_SEED;
    private static final int SEA_LEVEL_Y = 64;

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
    void allTenCoastalCaveAndAquiferScenariosHoldAndMatchControlledVanillaReference() throws Exception {
        Holder<NoiseGeneratorSettings> owHolder = VanillaCaveSampler.BuiltInWorldgenLookup.noiseSettingsRegistry()
            .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        NoiseGeneratorSettings owSettings = owHolder.value();
        RandomState rs = RandomState.create(owSettings, VanillaCaveSampler.BuiltInWorldgenLookup.noises(), SEED);
        VanillaCaveSampler.SeedBoundCaveRouter router = VanillaCaveSampler.getOrCompileRouter(owSettings, SEED, rs);

        StringBuilder diag = new StringBuilder(131072);
        diag.append("Legend Block Slices: '#'=solid  '.'=air  '~'=water  'L'=lava\n");
        diag.append("Legend Aquifer Map : '#'=solid  'P'=planned-water-protection  'G'=forced-dry-UKGeo-guard\n");
        diag.append("                     'B'=barrier-sealed  'S'=flooded(seaLevel)  'F'=flooded(localLevel)\n");
        diag.append("                     'A'=air-above-local-fluid  'D'=dry-aquifer  'L'=lava\n\n");

        try {
        // -----------------------------------------------------------------------------------------
        // 1. Flat land surface transitioning into open ocean NODATA
        // -----------------------------------------------------------------------------------------
        Path flatCoastDs = buildDataset(
            temp.resolve("c1_flat_coast"),
            (wx, wz) -> wx <= 22 ? 60 : R16HeightTileLayer.NODATA,
            null, null
        );
        ScenarioResult s1 = evaluateScenario(
            "1_flat_land_to_ocean_nodata", flatCoastDs, new ChunkPos(1, -8), 4, 52, 36, 72, owHolder, rs, router, diag
        );
        assertCoastalWaterCoherence("1_flat_land_to_ocean_nodata", s1);
        assertTrue(s1.aquiferAgreementRatio >= 0.97, "Scenario 1 aquifer agreement too low: " + s1.aquiferAgreementRatio);

        // -----------------------------------------------------------------------------------------
        // 2. Steep coastal cliff (includes sea-straddling cliff cave at chunk [1, -8], localZ=4)
        // -----------------------------------------------------------------------------------------
        Path steepCliffDs = buildDataset(
            temp.resolve("c2_steep_cliff"),
            (wx, wz) -> {
                if (wx <= 18) return 900;
                if (wx == 19) return 260;
                if (wx == 20) return 30;
                return R16HeightTileLayer.NODATA;
            },
            null, null
        );
        ScenarioResult s2 = evaluateScenario(
            "2_steep_coastal_cliff", steepCliffDs, new ChunkPos(1, -8), 4, 62, 42, 88, owHolder, rs, router, diag
        );
        assertCoastalWaterCoherence("2_steep_coastal_cliff", s2);
        // Verify the exact sea-straddling cliff cave mouth at chunk [1, -8], localZ=4 has continuous Y=64 water
        // from inside the cliff (lx=1..4) seamlessly into open ocean (lx=5..15), with dry cave arch at Y=65..67
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        assertTrue(s2.ukChunk.getBlockState(pos.set(2, 66, 4)).isAir(), "Cliff cave arch above sea level should be dry air");
        for (int lx = 1; lx <= 15; lx++) {
            assertEquals(
                Blocks.WATER.defaultBlockState(),
                s2.ukChunk.getBlockState(pos.set(lx, SEA_LEVEL_Y, 4)),
                "Continuous Y=64 water required from cliff cavern into ocean at lx=" + lx
            );
        }
        for (int lx = 5; lx <= 12; lx++) {
            assertEquals(
                Blocks.WATER.defaultBlockState(),
                s2.ukChunk.getBlockState(pos.set(lx, 59, 4)),
                "No floating 6-block stone slab allowed across submerged cliff cave mouth at lx=" + lx
            );
        }
        assertTrue(s2.aquiferAgreementRatio >= 0.99, "Scenario 2 steep cliff aquifer agreement too low: " + s2.aquiferAgreementRatio);

        // -----------------------------------------------------------------------------------------
        // 3. Shallow-sloping coastal cliff
        // -----------------------------------------------------------------------------------------
        Path shallowCliffDs = buildDataset(
            temp.resolve("c3_shallow_cliff"),
            (wx, wz) -> {
                if (wx <= 12) return 520;
                if (wx <= 24) return Math.max(15, 520 - (wx - 12) * 42);
                return R16HeightTileLayer.NODATA;
            },
            null, null
        );
        ScenarioResult s3 = evaluateScenario(
            "3_shallow_sloping_coastal_cliff", shallowCliffDs, new ChunkPos(1, -8), 4, 60, 42, 84, owHolder, rs, router, diag
        );
        assertCoastalWaterCoherence("3_shallow_sloping_coastal_cliff", s3);
        assertTrue(s3.aquiferAgreementRatio >= 0.97, "Scenario 3 aquifer agreement too low: " + s3.aquiferAgreementRatio);

        // -----------------------------------------------------------------------------------------
        // 4. Cliff with a natural cave opening above sea level (chunk [-8, -8], localZ=8, Y=70..86)
        // -----------------------------------------------------------------------------------------
        Path highMouthDs = buildDataset(
            temp.resolve("c4_cliff_opening_above_sea"),
            (wx, wz) -> {
                if (wx <= -119) return 1150;
                if (wx == -118) return 450;
                return R16HeightTileLayer.NODATA;
            },
            null, null
        );
        ScenarioResult s4 = evaluateScenario(
            "4_cliff_cave_opening_above_sea_level", highMouthDs, new ChunkPos(-8, -8), 8, 76, 56, 102, owHolder, rs, router, diag
        );
        assertCoastalWaterCoherence("4_cliff_cave_opening_above_sea_level", s4);
        int dryHighCaveAir = 0;
        for (int y = 70; y <= 88; y++) {
            for (int lx = 0; lx <= 10; lx++) {
                int top = s4.plan.columns()[(8 << 4) + lx].terrainTop();
                if (y <= top && s4.ukChunk.getBlockState(pos.set(lx, y, 8)).isAir()) {
                    dryHighCaveAir++;
                }
            }
        }
        assertTrue(dryHighCaveAir >= 10, "Expected natural dry cave opening above sea level in cliff, got " + dryHighCaveAir);

        // -----------------------------------------------------------------------------------------
        // 5. Cave opening below sea level into the submerged ocean (chunk [1, -8], localZ=4, floorY ~ 59..49 < 64)
        // -----------------------------------------------------------------------------------------
        Path submergedMouthDs = buildDataset(
            temp.resolve("c5_submerged_ocean_cave"),
            (wx, wz) -> wx <= 8 ? 700 : R16HeightTileLayer.NODATA,
            null, null
        );
        ScenarioResult s5 = evaluateScenario(
            "5_cave_opening_below_sea_level_into_ocean", submergedMouthDs, new ChunkPos(1, -8), 4, 52, 28, 66, owHolder, rs, router, diag
        );
        assertCoastalWaterCoherence("5_cave_opening_below_sea_level_into_ocean", s5);
        // Entire chunk [1, -8] at z=4 is submerged ocean (floorY < 64), and the cave at Y=46..59 opens directly through the seabed
        for (int lx = 1; lx <= 12; lx++) {
            int plannedFloorY = s5.plan.columns()[(4 << 4) + lx].terrainTop();
            assertTrue(plannedFloorY < SEA_LEVEL_Y, "Expected submerged seabed floorY < 64 at lx=" + lx + ", got " + plannedFloorY);
            assertEquals(
                Blocks.WATER.defaultBlockState(),
                s5.ukChunk.getBlockState(pos.set(lx, plannedFloorY, 4)),
                "Flooded cave opening below sea level must breach submerged ocean floor cleanly at lx=" + lx + ", floorY=" + plannedFloorY
            );
            assertEquals(
                Blocks.WATER.defaultBlockState(),
                s5.ukChunk.getBlockState(pos.set(lx, 50, 4)),
                "Submerged ocean cave interior at Y=50 must connect continuously with ocean water at lx=" + lx
            );
        }
        assertEquals(1.0, s5.aquiferAgreementRatio, 1e-6, "Expected 100% vanilla aquifer agreement in submerged ocean opening");

        // -----------------------------------------------------------------------------------------
        // 6. Underground flooded cavern near the coastline
        // -----------------------------------------------------------------------------------------
        Path coastalCavernDs = buildDataset(
            temp.resolve("c6_flooded_cavern_near_coast"),
            (wx, wz) -> wx <= 36 ? 850 : R16HeightTileLayer.NODATA,
            null, null
        );
        ChunkPos floodedPos = new ChunkPos(1, -8);
        ScenarioResult s6 = evaluateScenario(
            "6_underground_flooded_cavern_near_coast", coastalCavernDs, floodedPos, 8, 54, 36, 74, owHolder, rs, router, diag
        );
        assertCoastalWaterCoherence("6_underground_flooded_cavern_near_coast", s6);
        assertTrue(s6.undergroundWaterBlocks >= 24, "Expected flooded underground cavern near coastline, got " + s6.undergroundWaterBlocks);
        assertTrue(s6.aquiferAgreementRatio >= 0.96, "Scenario 6 aquifer agreement too low: " + s6.aquiferAgreementRatio);

        // -----------------------------------------------------------------------------------------
        // 7. Dry cave near the coast (including dry sub-seabed chamber under protected ocean floor)
        // -----------------------------------------------------------------------------------------
        Path drySubSeabedDs = buildDataset(
            temp.resolve("c7_dry_cave_near_coast"),
            (wx, wz) -> wx <= -8 ? 700 : R16HeightTileLayer.NODATA,
            null, null
        );
        ScenarioResult s7 = evaluateScenario(
            "7_dry_cave_near_coast", drySubSeabedDs, new ChunkPos(1, -8), 2, 34, 16, 66, owHolder, rs, router, diag
        );
        assertCoastalWaterCoherence("7_dry_cave_near_coast", s7);
        assertTrue(s7.subSeaDryAirBlocks >= 32, "Expected dry cave below sea level near coast, got " + s7.subSeaDryAirBlocks);
        assertTrue(
            s7.ukChunk.getBlockState(pos.set(2, 33, 2)).isAir(),
            "Dry sub-seabed chamber separated from ocean by solid seabed/barrier must remain dry"
        );

        // -----------------------------------------------------------------------------------------
        // 8. Cave near the intersection between ocean and river
        // -----------------------------------------------------------------------------------------
        Path riverOceanCaveDs = buildDataset(
            temp.resolve("c8_river_ocean_cave"),
            (wx, wz) -> {
                if (wx > 22) return R16HeightTileLayer.NODATA;
                int bankRise = Math.min(450, Math.abs(wz - (-124)) * 35);
                return 80 + bankRise;
            },
            (wx, wz) -> Math.abs(wz - (-124)) <= 3 && wx <= 28,
            null
        );
        ScenarioResult s8 = evaluateScenario(
            "8_cave_near_river_ocean_intersection", riverOceanCaveDs, new ChunkPos(1, -8), 4, 54, 34, 78, owHolder, rs, router, diag
        );
        assertCoastalWaterCoherence("8_cave_near_river_ocean_intersection", s8);
        // Verify river mouth joins ocean at continuous Y=64 water across lx=0..15 along z=-124 (lz=4)
        for (int lx = 0; lx < 16; lx++) {
            int topW = highestWaterY(s8.ukChunk, lx, 4);
            assertEquals(SEA_LEVEL_Y, topW, "River/ocean intersection water surface must remain coherent at Y=64 at lx=" + lx);
        }

        // -----------------------------------------------------------------------------------------
        // 9. Cave near a river/lake mouth
        // -----------------------------------------------------------------------------------------
        Path riverLakeMouthDs = buildDataset(
            temp.resolve("c9_river_lake_mouth_cave"),
            (wx, wz) -> {
                if (wx > 24) return R16HeightTileLayer.NODATA;
                double dLake = Math.hypot(wx - 16, wz - (-124));
                if (dLake <= 7.0) return 20;
                return 240;
            },
            (wx, wz) -> Math.abs(wz - (-124)) <= 2 && wx <= 26,
            (wx, wz) -> Math.hypot(wx - 16, wz - (-124)) <= 6.5 && wx <= 24 ? 10 : 1
        );
        ScenarioResult s9 = evaluateScenario(
            "9_cave_near_river_lake_mouth", riverLakeMouthDs, new ChunkPos(1, -8), 4, 54, 34, 78, owHolder, rs, router, diag
        );
        assertCoastalWaterCoherence("9_cave_near_river_lake_mouth", s9);

        // -----------------------------------------------------------------------------------------
        // 10. Coastline crossing a chunk boundary (wx=16) and tile boundary (wx=64)
        // -----------------------------------------------------------------------------------------
        Path boundaryDs = buildDataset(
            temp.resolve("c10_chunk_and_tile_boundary"),
            (wx, wz) -> {
                // Diagonal coastline crossing BOTH chunk boundary wx=16 and 64-block tile boundary wx=64
                int coastX = 16 + ((wz + 128) / 2);
                return wx <= coastX ? 680 : R16HeightTileLayer.NODATA;
            },
            null, null
        );
        ScenarioResult s10 = evaluateScenario(
            "10_coastline_crossing_chunk_and_tile_boundary", boundaryDs, new ChunkPos(1, -6), 8, 44, 16, 74, owHolder, rs, router, diag
        );
        assertCoastalWaterCoherence("10_coastline_crossing_chunk_and_tile_boundary", s10);
        verifyStrictWorldCoordinateDeterminismAcrossChunkAndTileBoundaries(boundaryDs, owSettings, rs, router, diag);

        } finally {
            String dumpPath = System.getProperty("ukgeo.dumpCoastalCaveSlices");
            if (dumpPath != null && !dumpPath.isBlank()) {
                Path outFile = Path.of(dumpPath);
                if (outFile.getParent() != null) {
                    Files.createDirectories(outFile.getParent());
                }
                Files.writeString(outFile, diag.toString(), StandardCharsets.UTF_8);
            }
        }
    }

    private void verifyStrictWorldCoordinateDeterminismAcrossChunkAndTileBoundaries(
        Path dataset,
        NoiseGeneratorSettings owSettings,
        RandomState rs,
        VanillaCaveSampler.SeedBoundCaveRouter router,
        StringBuilder diag
    ) throws Exception {
        BenchmarkWorkloads.GeneratorRig rigForward = BenchmarkWorkloads.createRig(dataset);
        rigForward.generator().setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.VANILLA);
        UkGeoChunkGenerator.RuntimeData runtime = runtimeData(rigForward.generator());

        // Test both chunk boundary (chunks 0 & 1 around wx=16) and tile boundary (chunks 3 & 4 around wx=64)
        int[][] seams = {
            {0, 1, -8, 12, 20},  // chunk seam wx=16
            {3, 4, -2, 60, 68}   // tile seam wx=64
        };
        for (int[] seam : seams) {
            int cxA = seam[0], cxB = seam[1], cz = seam[2], minWx = seam[3], maxWx = seam[4];
            VanillaCaveSampler.ChunkCaveScratch scA = new VanillaCaveSampler.ChunkCaveScratch();
            VanillaCaveSampler.ChunkCaveScratch scB = new VanillaCaveSampler.ChunkCaveScratch();
            VanillaCaveAquifer aqA = new VanillaCaveAquifer(
                router, scA, cxA * 16, cz * 16, router.minCaveY, router.maxCaveY - router.minCaveY + 1, SEA_LEVEL_Y,
                (wx, wz) -> rigForward.generator().aquiferPreliminarySurfaceY(runtime, scA, wx, wz)
            );
            VanillaCaveAquifer aqB = new VanillaCaveAquifer(
                router, scB, cxB * 16, cz * 16, router.minCaveY, router.maxCaveY - router.minCaveY + 1, SEA_LEVEL_Y,
                (wx, wz) -> rigForward.generator().aquiferPreliminarySurfaceY(runtime, scB, wx, wz)
            );
            int mismatches = 0;
            for (int wy = -48; wy <= 68; wy++) {
                for (int wz = cz * 16; wz < cz * 16 + 16; wz++) {
                    for (int wx = minWx; wx < maxWx; wx++) {
                        VanillaCaveAquifer.AquiferProbe pA = aqA.probeDecisionForTest(wx, wy, wz, -0.25);
                        VanillaCaveAquifer.AquiferProbe pB = aqB.probeDecisionForTest(wx, wy, wz, -0.25);
                        if (!pA.equals(pB)) {
                            mismatches++;
                        }
                    }
                }
            }
            diag.append(String.format(Locale.ROOT,
                "Seam aquifer determinism check chunks (%d,%d) vs (%d,%d) wx=%d..%d: mismatches=%d%n",
                cxA, cz, cxB, cz, minWx, maxWx - 1, mismatches));
            assertEquals(0, mismatches, "World-coordinate aquifer determinism violated across seam wx=" + minWx + ".." + (maxWx - 1));
        }

        // Also verify full chunk generation is bit-for-bit identical regardless of forward vs reverse neighbour order
        BenchmarkWorkloads.GeneratorRig rigReverse = BenchmarkWorkloads.createRig(dataset);
        rigReverse.generator().setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.VANILLA);

        List<ChunkPos> order = List.of(
            new ChunkPos(0, -8), new ChunkPos(1, -8), new ChunkPos(3, -2), new ChunkPos(4, -2)
        );
        ProtoChunk[] fwd = new ProtoChunk[order.size()];
        for (int i = 0; i < order.size(); i++) {
            fwd[i] = genChunk(rigForward, order.get(i), rs);
        }
        ProtoChunk[] rev = new ProtoChunk[order.size()];
        for (int i = order.size() - 1; i >= 0; i--) {
            rev[i] = genChunk(rigReverse, order.get(i), rs);
        }
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int i = 0; i < order.size(); i++) {
            for (int y = -64; y <= 96; y++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        p.set(lx, y, lz);
                        assertEquals(
                            fwd[i].getBlockState(p),
                            rev[i].getBlockState(p),
                            "Chunk order non-determinism in " + order.get(i) + " at " + p
                        );
                    }
                }
            }
        }
    }

    private ChunkPos findCoastalChunkWithFeature(Path dataset, RandomState rs, boolean wantFlooded) throws Exception {
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(dataset);
        rig.generator().setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.VANILLA);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int cz = -8; cz <= 7; cz++) {
            for (int cx = 0; cx <= 2; cx++) {
                ChunkPos cp = new ChunkPos(cx, cz);
                ProtoChunk ch = genChunk(rig, cp, rs);
                int subWater = 0;
                int subDry = 0;
                for (int y = -40; y <= 50; y++) {
                    for (int lz = 0; lz < 16; lz++) {
                        for (int lx = 0; lx < 16; lx++) {
                            BlockState st = ch.getBlockState(pos.set(lx, y, lz));
                            if (st.is(Blocks.WATER)) subWater++;
                            else if (st.isAir()) subDry++;
                        }
                    }
                }
                if (wantFlooded && subWater >= 80) return cp;
                if (!wantFlooded && subDry >= 120) return cp;
            }
        }
        return new ChunkPos(1, -8);
    }

    private record ScenarioResult(
        String name,
        ProtoChunk ukChunk,
        ProtoChunk owRefChunk,
        ChunkTerrainPlanner.Plan plan,
        double aquiferAgreementRatio,
        int undergroundWaterBlocks,
        int subSeaDryAirBlocks,
        Set<Integer> observedLocalFluidLevels
    ) {}

    private ScenarioResult evaluateScenario(
        String name,
        Path dataset,
        ChunkPos chunkPos,
        int sliceLz,
        int sliceHorizY,
        int minSliceY,
        int maxSliceY,
        Holder<NoiseGeneratorSettings> owHolder,
        RandomState rs,
        VanillaCaveSampler.SeedBoundCaveRouter router,
        StringBuilder diag
    ) throws Exception {
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(dataset);
        rig.generator().setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.VANILLA);
        ProtoChunk ukChunk = genChunk(rig, chunkPos, rs);
        ChunkTerrainPlanner.Plan plan = planMap(rig.generator()).get(chunkPos.toLong());
        assertNotNull(plan, "Missing plan for " + name);

        Holder<Biome> dummyBiome = rig.biomeRegistry().holders().findFirst().orElseThrow();
        NoiseBasedChunkGenerator vanillaGen = new NoiseBasedChunkGenerator(new FixedBiomeSource(dummyBiome), owHolder);
        LevelHeightAccessor owHeight = LevelHeightAccessor.create(-64, 384);
        ProtoChunk owRefChunk = generateVanillaOverworldReference(vanillaGen, owHolder.value(), rs, owHeight, rig.biomeRegistry(), chunkPos);

        // Controlled vanilla 1.21.1 NoiseBasedAquifer given identical synthetic UKGeo preliminarySurfaceLevel!
        UkGeoChunkGenerator.RuntimeData runtime = runtimeData(rig.generator());
        VanillaCaveSampler.ChunkCaveScratch scUk = new VanillaCaveSampler.ChunkCaveScratch();
        VanillaCaveSampler.ChunkCaveScratch scRef = new VanillaCaveSampler.ChunkCaveScratch();
        VanillaCaveAquifer ukAquifer = new VanillaCaveAquifer(
            router, scUk, chunkPos.getMinBlockX(), chunkPos.getMinBlockZ(),
            router.minCaveY, router.maxCaveY - router.minCaveY + 1, SEA_LEVEL_Y,
            (wx, wz) -> rig.generator().aquiferPreliminarySurfaceY(runtime, scUk, wx, wz)
        );
        Aquifer controlledVanillaAquifer = createControlledVanillaAquifer(
            owHolder.value(), rs, owHeight, rig.biomeRegistry(), chunkPos,
            (wx, wz) -> rig.generator().aquiferPreliminarySurfaceY(runtime, scRef, wx, wz)
        );

        // Compare aquifer fluid decisions across carved positions in the chunk
        int compared = 0;
        int matched = 0;
        int undergroundWater = 0;
        int subSeaDryAir = 0;
        Set<Integer> localLevels = new TreeSet<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        DensityFunction.SinglePointContext pt;

        double[] densitySlice = sampleChunkFinalDensity(router, plan, chunkPos.getMinBlockX(), chunkPos.getMinBlockZ(), -64, 112);
        int sliceHeight = 112 - (-64) + 1;

        for (int y = -56; y <= 64; y++) {
            for (int lz = 0; lz < 16; lz++) {
                int wz = chunkPos.getMinBlockZ() + lz;
                for (int lx = 0; lx < 16; lx++) {
                    int colIdx = (lz << 4) + lx;
                    ChunkTerrainPlanner.ColumnPlan col = plan.columns()[colIdx];
                    BlockState actual = ukChunk.getBlockState(cursor.set(lx, y, lz));
                    if (y < col.terrainTop() - 5) {
                        if (actual.is(Blocks.WATER)) undergroundWater++;
                        if (y < SEA_LEVEL_Y && actual.isAir()) subSeaDryAir++;
                    }

                    double d = densitySlice[((y - (-64)) << 8) | colIdx];
                    if (d <= 0.0 && y <= col.terrainTop() - 6) {
                        int wx = chunkPos.getMinBlockX() + lx;
                        VanillaCaveAquifer.AquiferProbe ukProbe = ukAquifer.probeDecisionForTest(wx, y, wz, d);
                        pt = new DensityFunction.SinglePointContext(wx, y, wz);
                        BlockState vState = controlledVanillaAquifer.computeSubstance(pt, d);
                        compared++;
                        if (ukProbe.state() == vState) {
                            matched++;
                        }
                        if (ukProbe.nearestExclusiveFluidLevel() != DimensionType.WAY_BELOW_MIN_Y) {
                            localLevels.add(ukProbe.inclusiveFluidSurfaceY());
                        }
                    }
                }
            }
        }
        double agreement = compared == 0 ? 1.0 : (double) matched / compared;

        // Render vertical slice, horizontal slice, and 6-category aquifer decision map
        diag.append("====================================================================================\n");
        diag.append(String.format(Locale.ROOT,
            "SCENARIO %s | chunk=%s sliceZ=%d horizY=%d | controlledVanillaAquiferAgreement=%.2f%% (%d/%d) | fluidLevels=%s%n",
            name, chunkPos, sliceLz, sliceHorizY, agreement * 100.0, matched, compared, localLevels));
        diag.append("terrainTop(x=0..15): ");
        for (int lx = 0; lx < 16; lx++) {
            diag.append(String.format(Locale.ROOT, "%2d ", plan.columns()[(sliceLz << 4) + lx].terrainTop()));
        }
        diag.append("\n   Y | UKGeo BLOCKS     | AQUIFER MAP      | CONTROLLED VANILLA | MC OVERWORLD REF\n");

        int wzSlice = chunkPos.getMinBlockZ() + sliceLz;
        for (int y = maxSliceY; y >= minSliceY; y--) {
            diag.append(String.format(Locale.ROOT, "%4d | ", y));
            // 1. UKGeo blocks
            for (int lx = 0; lx < 16; lx++) {
                diag.append(blockGlyph(ukChunk.getBlockState(cursor.set(lx, y, sliceLz))));
            }
            diag.append(" | ");
            // 2. 6-category Aquifer Decision Map
            for (int lx = 0; lx < 16; lx++) {
                int colIdx = (sliceLz << 4) + lx;
                ChunkTerrainPlanner.ColumnPlan col = plan.columns()[colIdx];
                int plannedW = ChunkTerrainPlanner.plannedWaterSurfaceY(col, SEA_LEVEL_Y);
                double d = (y >= -64 && y <= 112) ? densitySlice[((y + 64) << 8) | colIdx] : 1.0;
                BlockState finalBlock = ukChunk.getBlockState(cursor.set(lx, y, sliceLz));
                diag.append(decisionGlyph(
                    chunkPos.getMinBlockX() + lx, y, wzSlice, d, col, plannedW, finalBlock, ukAquifer
                ));
            }
            diag.append(" | ");
            // 3. Controlled vanilla NoiseBasedAquifer on synthetic terrain
            for (int lx = 0; lx < 16; lx++) {
                int colIdx = (sliceLz << 4) + lx;
                ChunkTerrainPlanner.ColumnPlan col = plan.columns()[colIdx];
                int plannedW = ChunkTerrainPlanner.plannedWaterSurfaceY(col, SEA_LEVEL_Y);
                if (y > col.terrainTop()) {
                    diag.append(plannedW != Integer.MIN_VALUE && y <= plannedW ? '~' : '.');
                } else {
                    double d = (y >= -64 && y <= 112) ? densitySlice[((y + 64) << 8) | colIdx] : 1.0;
                    if (d > 0.0) {
                        diag.append('#');
                    } else {
                        BlockState vs = controlledVanillaAquifer.computeSubstance(
                            new DensityFunction.SinglePointContext(chunkPos.getMinBlockX() + lx, y, wzSlice), d
                        );
                        diag.append(vs == null ? '#' : blockGlyph(vs));
                    }
                }
            }
            diag.append("   | ");
            // 4. Genuine Overworld reference chunk
            for (int lx = 0; lx < 16; lx++) {
                if (y >= owRefChunk.getMinBuildHeight() && y < owRefChunk.getMaxBuildHeight()) {
                    diag.append(blockGlyph(owRefChunk.getBlockState(cursor.set(lx, y, sliceLz))));
                } else {
                    diag.append(' ');
                }
            }
            diag.append('\n');
        }

        diag.append(String.format(Locale.ROOT, "--- Horizontal Slice at Y=%d (UKGeo Blocks | Aquifer Decision Map) ---%n", sliceHorizY));
        for (int lz = 0; lz < 16; lz++) {
            int wz = chunkPos.getMinBlockZ() + lz;
            diag.append(String.format(Locale.ROOT, "z=%2d | ", lz));
            for (int lx = 0; lx < 16; lx++) {
                diag.append(blockGlyph(ukChunk.getBlockState(cursor.set(lx, sliceHorizY, lz))));
            }
            diag.append(" | ");
            for (int lx = 0; lx < 16; lx++) {
                int colIdx = (lz << 4) + lx;
                ChunkTerrainPlanner.ColumnPlan col = plan.columns()[colIdx];
                int plannedW = ChunkTerrainPlanner.plannedWaterSurfaceY(col, SEA_LEVEL_Y);
                double d = (sliceHorizY >= -64 && sliceHorizY <= 112)
                    ? densitySlice[((sliceHorizY + 64) << 8) | colIdx] : 1.0;
                BlockState fb = ukChunk.getBlockState(cursor.set(lx, sliceHorizY, lz));
                diag.append(decisionGlyph(
                    chunkPos.getMinBlockX() + lx, sliceHorizY, wz, d, col, plannedW, fb, ukAquifer
                ));
            }
            diag.append('\n');
        }
        diag.append('\n');

        return new ScenarioResult(
            name, ukChunk, owRefChunk, plan, agreement, undergroundWater, subSeaDryAir, localLevels
        );
    }

    private static char decisionGlyph(
        int wx,
        int y,
        int wz,
        double density,
        ChunkTerrainPlanner.ColumnPlan col,
        int plannedW,
        BlockState finalBlock,
        VanillaCaveAquifer ukAquifer
    ) {
        if (plannedW != Integer.MIN_VALUE && y > col.terrainTop() && y <= plannedW) {
            return 'P'; // Planned surface water column
        }
        if (y > col.terrainTop()) {
            return '.';
        }
        if (density > 0.0) {
            return '#';
        }
        // Protected waterbed roof kept solid over non-water cavity
        if (plannedW != Integer.MIN_VALUE && y > col.terrainTop() - 6 && !finalBlock.is(Blocks.WATER)) {
            return 'P';
        }
        int dryGuardY = plannedW != Integer.MIN_VALUE ? Integer.MAX_VALUE : Math.max(SEA_LEVEL_Y, col.terrainTop() - 6);
        VanillaCaveAquifer.AquiferProbe probe = ukAquifer.probeDecisionForTest(wx, y, wz, density);
        if (y > dryGuardY || (plannedW == Integer.MIN_VALUE && finalBlock.isAir() && probe.state() != null && probe.state().is(Blocks.WATER))) {
            return 'G'; // Forced dry by UKGeo hillside/surface guard
        }
        if (probe.barrierSealed() || probe.state() == null) {
            return 'B'; // Sealed by vanilla pressure barrier
        }
        if (probe.state().is(Blocks.LAVA)) {
            return 'L';
        }
        if (probe.state().is(Blocks.WATER)) {
            return probe.inclusiveFluidSurfaceY() == SEA_LEVEL_Y ? 'S' : 'F';
        }
        return probe.nearestExclusiveFluidLevel() == DimensionType.WAY_BELOW_MIN_Y ? 'D' : 'A';
    }

    @Test
    void openOceanSeabedClassificationNeverTreatsRiverOrLakeAsOcean() {
        // Sea-level open ocean (no river water) may use the seabed mouth path.
        assertTrue(UkGeoChunkGenerator.isOpenOceanSeabedColumn(false, SEA_LEVEL_Y, SEA_LEVEL_Y));
        // Planned river/lake water at sea level must keep the waterbed roof.
        assertFalse(UkGeoChunkGenerator.isOpenOceanSeabedColumn(true, SEA_LEVEL_Y, SEA_LEVEL_Y));
        // Inland river above sea level is never open ocean.
        assertFalse(UkGeoChunkGenerator.isOpenOceanSeabedColumn(true, SEA_LEVEL_Y + 2, SEA_LEVEL_Y));
        // Dry land / no planned water.
        assertFalse(UkGeoChunkGenerator.isOpenOceanSeabedColumn(false, Integer.MIN_VALUE, SEA_LEVEL_Y));
        // Emergent dry column with no planned water plane.
        assertFalse(UkGeoChunkGenerator.isOpenOceanSeabedColumn(false, SEA_LEVEL_Y - 1, SEA_LEVEL_Y));
    }

    @Test
    void seaLevelLowlandRiverBedStaysSolidThroughCaveCarving() throws Exception {
        Holder<NoiseGeneratorSettings> owHolder = VanillaCaveSampler.BuiltInWorldgenLookup.noiseSettingsRegistry()
            .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        NoiseGeneratorSettings owSettings = owHolder.value();
        RandomState rs = RandomState.create(owSettings, VanillaCaveSampler.BuiltInWorldgenLookup.noises(), SEED);

        // Non-emergent lowland DEM with a wet river corridor whose water plane is exactly sea level.
        Path ds = buildDataset(
            temp.resolve("sea_level_lowland_river_bed"),
            (wx, wz) -> 40, // DEM well below sea level → originalSurfaceY < seaLevel
            (wx, wz) -> Math.abs(wz - (-124)) <= 2,
            null,
            (wx, wz) -> SEA_LEVEL_Y
        );
        ScenarioResult res = evaluateScenario(
            "sea_level_lowland_river_bed",
            ds,
            new ChunkPos(1, -8),
            4,
            54,
            34,
            78,
            owHolder,
            rs,
            VanillaCaveSampler.getOrCompileRouter(owSettings, SEED, rs),
            new StringBuilder()
        );

        ChunkAccess chunk = res.ukChunk();
        ChunkTerrainPlanner.Plan plan = res.plan();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int wetCols = 0;
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                ChunkTerrainPlanner.ColumnPlan col = plan.columns()[(lz << 4) + lx];
                if (!col.river().hasWater()) {
                    continue;
                }
                wetCols++;
                int plannedW = ChunkTerrainPlanner.plannedWaterSurfaceY(col, SEA_LEVEL_Y);
                assertEquals(SEA_LEVEL_Y, plannedW, "Expected sea-level river water plane");
                assertFalse(
                    UkGeoChunkGenerator.isOpenOceanSeabedColumn(true, plannedW, SEA_LEVEL_Y),
                    "Wet river must not classify as open-ocean seabed"
                );
                int bedTop = col.terrainTop();
                for (int y = bedTop - 6 + 1; y <= bedTop; y++) {
                    BlockState st = chunk.getBlockState(pos.set(lx, y, lz));
                    assertFalse(
                        st.isAir() || st.is(Blocks.WATER) || st.is(Blocks.LAVA),
                        "Riverbed protection band carved at (" + lx + "," + y + "," + lz + ")"
                    );
                }
            }
        }
        assertTrue(wetCols > 0, "Expected at least one wet river column in synthetic lowland fixture");
    }

    /**
     * Verifies all §8 coastal invariants on a generated UKGeo chunk:
     * 1. No water leaks near dry land or cliff surfaces above sea level.
     * 2. Planned ocean/river/lake columns have coherent solid floor + continuous water up to plannedWater (zero air gaps in water).
     * 3. No cave AIR at <= seaLevelY directly touches open planned ocean water horizontally without a solid barrier.
     */
    private static void assertCoastalWaterCoherence(String label, ScenarioResult res) {
        ChunkAccess chunk = res.ukChunk();
        ChunkTerrainPlanner.Plan plan = res.plan();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int colIdx = (lz << 4) + lx;
                ChunkTerrainPlanner.ColumnPlan col = plan.columns()[colIdx];
                int plannedW = ChunkTerrainPlanner.plannedWaterSurfaceY(col, SEA_LEVEL_Y);

                if (plannedW != Integer.MIN_VALUE) {
                    // Find solid floor (<= terrainTop on submerged sea cave openings, == terrainTop on rivers/lakes)
                    boolean isSubmergedSea = UkGeoChunkGenerator.isOpenOceanSeabedColumn(
                        col.river().hasWater(), plannedW, SEA_LEVEL_Y);
                    if (!isSubmergedSea) {
                        int bedTop = col.terrainTop();
                        int protectFrom = bedTop - 6 + 1; // WATERBED_PROTECTION_DEPTH
                        for (int y = protectFrom; y <= bedTop; y++) {
                            BlockState bed = chunk.getBlockState(pos.set(lx, y, lz));
                            assertFalse(
                                bed.isAir() || bed.is(Blocks.WATER) || bed.is(Blocks.LAVA),
                                label + ": River/lake bed must stay solid at (" + lx + "," + y + "," + lz + ")"
                            );
                        }
                    }
                    int solidFloor = -128;
                    for (int y = col.terrainTop(); y >= -127; y--) {
                        BlockState st = chunk.getBlockState(pos.set(lx, y, lz));
                        if (!st.isAir() && !st.is(Blocks.WATER) && st.getFluidState().isEmpty()) {
                            solidFloor = y;
                            break;
                        }
                    }
                    for (int y = solidFloor + 1; y <= plannedW; y++) {
                        assertEquals(
                            Blocks.WATER.defaultBlockState(),
                            chunk.getBlockState(pos.set(lx, y, lz)),
                            label + ": Missing water / dry air gap inside planned water column at (" + lx + "," + y + "," + lz + ")"
                        );
                    }
                    assertTrue(
                        chunk.getBlockState(pos.set(lx, plannedW + 1, lz)).isAir(),
                        label + ": Unexpected block above planned water surface at (" + lx + "," + (plannedW + 1) + "," + lz + ")"
                    );
                } else {
                    // Dry land: zero water above seaLevelY in top 5 hillside/cliff blocks
                    int guardFrom = Math.max(SEA_LEVEL_Y + 1, col.terrainTop() - 4);
                    for (int y = guardFrom; y <= col.terrainTop() + 3; y++) {
                        BlockState st = chunk.getBlockState(pos.set(lx, y, lz));
                        assertFalse(
                            st.is(Blocks.WATER) || st.is(Blocks.LAVA),
                            label + ": Hillside/cliff water leak at (" + lx + "," + y + "," + lz + ")"
                        );
                    }
                }
            }
        }

        // Check horizontal adjacency: cave AIR at y <= SEA_LEVEL_Y must never directly touch open planned ocean water (y > oceanFloorY)
        int[][] dirs = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                ChunkTerrainPlanner.ColumnPlan col = plan.columns()[(lz << 4) + lx];
                for (int y = -36; y <= SEA_LEVEL_Y; y++) {
                    if (y > col.terrainTop() || !chunk.getBlockState(pos.set(lx, y, lz)).isAir()) {
                        continue;
                    }
                    for (int[] d : dirs) {
                        int nx = lx + d[0], nz = lz + d[1];
                        if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16) continue;
                        ChunkTerrainPlanner.ColumnPlan nCol = plan.columns()[(nz << 4) + nx];
                        int nWater = ChunkTerrainPlanner.plannedWaterSurfaceY(nCol, SEA_LEVEL_Y);
                        boolean nIsOpenOceanWater = nWater == SEA_LEVEL_Y && y > nCol.terrainTop() && y <= SEA_LEVEL_Y
                            && chunk.getBlockState(pos.set(nx, y, nz)).is(Blocks.WATER);
                        assertFalse(
                            nIsOpenOceanWater,
                            label + ": Arbitrary dry cave air at (" + lx + "," + y + "," + lz + ") directly touches open ocean water at (" + nx + "," + y + "," + nz + ")"
                        );
                    }
                }
            }
        }
    }

    private static Aquifer createControlledVanillaAquifer(
        NoiseGeneratorSettings settings,
        RandomState rs,
        LevelHeightAccessor heightAccessor,
        net.minecraft.core.Registry<Biome> biomeRegistry,
        ChunkPos chunkPos,
        VanillaCaveAquifer.SurfaceHeightLookup prelimLookup
    ) {
        ProtoChunk dummyChunk = new ProtoChunk(chunkPos, UpgradeData.EMPTY, heightAccessor, biomeRegistry, (BlendingData) null);
        NoiseSettings ns = settings.noiseSettings();
        DensityFunctions.BeardifierOrMarker zeroBeard = new DensityFunctions.BeardifierOrMarker() {
            @Override public double compute(DensityFunction.FunctionContext ctx) { return 0.0; }
            @Override public double minValue() { return 0.0; }
            @Override public double maxValue() { return 0.0; }
        };
        Aquifer.FluidStatus lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        Aquifer.FluidStatus sea = new Aquifer.FluidStatus(SEA_LEVEL_Y + 1, Blocks.WATER.defaultBlockState());
        Aquifer.FluidPicker picker = (x, y, z) -> y < -54 ? lava : sea;

        NoiseChunk controlledNoiseChunk = new NoiseChunk(
            16 / ns.getCellWidth(),
            rs,
            chunkPos.getMinBlockX(),
            chunkPos.getMinBlockZ(),
            ns,
            zeroBeard,
            settings,
            picker,
            Blender.empty()
        ) {
            @Override
            public int preliminarySurfaceLevel(int x, int z) {
                return prelimLookup.surfaceY(x, z);
            }
        };
        return Aquifer.create(
            controlledNoiseChunk,
            chunkPos,
            rs.router(),
            rs.aquiferRandom(),
            ns.minY(),
            ns.height(),
            picker
        );
    }

    private static double[] sampleChunkFinalDensity(
        VanillaCaveSampler.SeedBoundCaveRouter router,
        ChunkTerrainPlanner.Plan plan,
        int chunkMinX,
        int chunkMinZ,
        int minY,
        int maxY
    ) {
        VanillaCaveSampler.ChunkCaveScratch sc = new VanillaCaveSampler.ChunkCaveScratch();
        int cellW = router.cellWidth;
        int cellH = router.cellHeight;
        int minCellY = Math.floorDiv(minY, cellH);
        int maxCellY = Math.floorDiv(maxY, cellH);
        int activeCellsY = maxCellY - minCellY + 1;
        VanillaCaveSampler.sampleChunkCornerGrid(
            router, sc, chunkMinX, chunkMinZ, minCellY, activeCellsY, plan.caveCornerSurfaceY(), 5, 5
        );
        double[] g = sc.cornerGrid;
        int numSlots = router.interpolatedFunctions.length;
        int colStride = (activeCellsY + 1) * numSlots;
        int gxStride = 5 * colStride;
        double[] out = new double[(maxY - minY + 1) * 256];

        for (int cx = 0; cx < 4; cx++) {
            for (int cz = 0; cz < 4; cz++) {
                int c00 = cx * gxStride + cz * colStride;
                int c01 = cx * gxStride + (cz + 1) * colStride;
                int c10 = (cx + 1) * gxStride + cz * colStride;
                int c11 = (cx + 1) * gxStride + (cz + 1) * colStride;
                for (int cyL = 0; cyL < activeCellsY; cyL++) {
                    int i000 = c00 + cyL * numSlots, i100 = c00 + (cyL + 1) * numSlots;
                    int i001 = c01 + cyL * numSlots, i101 = c01 + (cyL + 1) * numSlots;
                    int i010 = c10 + cyL * numSlots, i110 = c10 + (cyL + 1) * numSlots;
                    int i011 = c11 + cyL * numSlots, i111 = c11 + (cyL + 1) * numSlots;
                    for (int dy = 0; dy < cellH; dy++) {
                        int wy = (minCellY + cyL) * cellH + dy;
                        if (wy < minY || wy > maxY) continue;
                        double fy = dy / (double) cellH;
                        for (int dx = 0; dx < cellW; dx++) {
                            int lx = cx * cellW + dx;
                            double fx = dx / (double) cellW;
                            for (int dz = 0; dz < cellW; dz++) {
                                int lz = cz * cellW + dz;
                                int colIdx = (lz << 4) + lx;
                                double fz = dz / (double) cellW;
                                double main = VanillaCaveSampler.postProcessSqueeze(VanillaCaveSampler.trilinearYxz(
                                    fy, fx, fz, g[i000], g[i100], g[i010], g[i110], g[i001], g[i101], g[i011], g[i111]
                                ));
                                ChunkTerrainPlanner.ColumnPlan col = plan.columns()[colIdx];
                                boolean steepSup = col.steep() && wy > col.terrainTop() - 3;
                                double val = main;
                                if (main > 0.0 && !steepSup) {
                                    double toggle = VanillaCaveSampler.trilinearYxz(
                                        fy, fx, fz, g[i000+1], g[i100+1], g[i010+1], g[i110+1], g[i001+1], g[i101+1], g[i011+1], g[i111+1]
                                    );
                                    double noodle;
                                    if (toggle >= -1000000.0 && toggle < 0.0) {
                                        noodle = 64.0;
                                    } else {
                                        double thick = VanillaCaveSampler.trilinearYxz(
                                            fy, fx, fz, g[i000+2], g[i100+2], g[i010+2], g[i110+2], g[i001+2], g[i101+2], g[i011+2], g[i111+2]
                                        );
                                        double ra = Math.abs(VanillaCaveSampler.trilinearYxz(
                                            fy, fx, fz, g[i000+3], g[i100+3], g[i010+3], g[i110+3], g[i001+3], g[i101+3], g[i011+3], g[i111+3]
                                        ));
                                        double rb = Math.abs(VanillaCaveSampler.trilinearYxz(
                                            fy, fx, fz, g[i000+4], g[i100+4], g[i010+4], g[i110+4], g[i001+4], g[i101+4], g[i011+4], g[i111+4]
                                        ));
                                        noodle = thick + 1.5 * Math.max(ra, rb);
                                    }
                                    val = Math.min(main, noodle);
                                }
                                out[((wy - minY) << 8) | colIdx] = val;
                            }
                        }
                    }
                }
            }
        }
        return out;
    }

    private static int highestWaterY(ChunkAccess chunk, int lx, int lz) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int y = 96; y >= -64; y--) {
            if (chunk.getBlockState(p.set(lx, y, lz)).is(Blocks.WATER)) {
                return y;
            }
        }
        return Integer.MIN_VALUE;
    }

    private static char blockGlyph(BlockState st) {
        if (st.isAir()) return '.';
        if (st.is(Blocks.WATER)) return '~';
        if (st.is(Blocks.LAVA)) return 'L';
        return '#';
    }

    private static ProtoChunk generateVanillaOverworldReference(
        NoiseBasedChunkGenerator vanillaGen,
        NoiseGeneratorSettings settings,
        RandomState rs,
        LevelHeightAccessor heightAccessor,
        net.minecraft.core.Registry<Biome> biomeRegistry,
        ChunkPos pos
    ) {
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, heightAccessor, biomeRegistry, (BlendingData) null);
        DensityFunctions.BeardifierOrMarker zeroBeard = new DensityFunctions.BeardifierOrMarker() {
            @Override public double compute(DensityFunction.FunctionContext ctx) { return 0.0; }
            @Override public double minValue() { return 0.0; }
            @Override public double maxValue() { return 0.0; }
        };
        Aquifer.FluidStatus lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        Aquifer.FluidStatus sea = new Aquifer.FluidStatus(settings.seaLevel(), settings.defaultFluid());
        Aquifer.FluidPicker picker = (x, y, z) -> y < Math.min(-54, settings.seaLevel()) ? lava : sea;
        chunk.getOrCreateNoiseChunk(c -> NoiseChunk.forChunk(c, rs, zeroBeard, settings, picker, Blender.empty()));
        vanillaGen.fillFromNoise(Blender.empty(), rs, null, chunk).join();
        return chunk;
    }

    private static ProtoChunk genChunk(BenchmarkWorkloads.GeneratorRig rig, ChunkPos pos, RandomState rs) {
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, BenchmarkWorkloads.levelHeight(), rig.biomeRegistry(), (BlendingData) null);
        rig.generator().fillFromNoise(null, rs, null, chunk).join();
        rig.generator().applyCarvers(null, SEED, rs, null, null, chunk, GenerationStep.Carving.AIR);
        return chunk;
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, ChunkTerrainPlanner.Plan> planMap(UkGeoChunkGenerator gen) throws Exception {
        Field f = UkGeoChunkGenerator.class.getDeclaredField("chunkPlans");
        f.setAccessible(true);
        return (Map<Long, ChunkTerrainPlanner.Plan>) f.get(gen);
    }

    private static UkGeoChunkGenerator.RuntimeData runtimeData(UkGeoChunkGenerator gen) throws Exception {
        Method m = UkGeoChunkGenerator.class.getDeclaredMethod("data");
        m.setAccessible(true);
        return (UkGeoChunkGenerator.RuntimeData) m.invoke(gen);
    }

    @FunctionalInterface interface Int2Fn { int apply(int wx, int wz); }
    @FunctionalInterface interface Bool2Fn { boolean test(int wx, int wz); }

    private static Path buildDataset(
        Path root,
        Int2Fn heightDmFn,
        Bool2Fn riverWetFn,
        Int2Fn vegFn
    ) throws IOException {
        return buildDataset(root, heightDmFn, riverWetFn, vegFn, null);
    }

    private static Path buildDataset(
        Path root,
        Int2Fn heightDmFn,
        Bool2Fn riverWetFn,
        Int2Fn vegFn,
        Int2Fn riverWaterYFn
    ) throws IOException {
        Files.createDirectories(root);
        int tileSize = 64, tiles = 8, minX = -256, minZ = -256, span = 512;
        Path hDir = Files.createDirectories(root.resolve("height"));
        Path vDir = vegFn != null ? Files.createDirectories(root.resolve("vegetation")) : null;
        Path rDir = riverWetFn != null ? Files.createDirectories(root.resolve("rivers")) : null;
        Path reachDir = riverWetFn != null ? Files.createDirectories(root.resolve("river_reach")) : null;
        Path statDir = riverWetFn != null ? Files.createDirectories(root.resolve("river_station")) : null;
        Path wyDir = riverWetFn != null ? Files.createDirectories(root.resolve("river_water_y")) : null;
        Path flowDir = riverWetFn != null ? Files.createDirectories(root.resolve("river_flow")) : null;

        for (int tz = 0; tz < tiles; tz++) {
            for (int tx = 0; tx < tiles; tx++) {
                String stem = "%03d_%03d".formatted(tx, tz);
                int bx = minX + tx * tileSize, bz = minZ + tz * tileSize;
                ByteBuffer hBuf = ByteBuffer.allocate(tileSize * tileSize * 2).order(ByteOrder.LITTLE_ENDIAN);
                byte[] vArr = vegFn != null ? new byte[tileSize * tileSize] : null;
                byte[] rArr = riverWetFn != null ? new byte[tileSize * tileSize] : null;
                ByteBuffer reachBuf = riverWetFn != null ? ByteBuffer.allocate(tileSize * tileSize * 4).order(ByteOrder.LITTLE_ENDIAN) : null;
                ByteBuffer statBuf = riverWetFn != null ? ByteBuffer.allocate(tileSize * tileSize * 2).order(ByteOrder.LITTLE_ENDIAN) : null;
                ByteBuffer wyBuf = riverWetFn != null ? ByteBuffer.allocate(tileSize * tileSize * 2).order(ByteOrder.LITTLE_ENDIAN) : null;
                byte[] flowArr = riverWetFn != null ? new byte[tileSize * tileSize] : null;

                for (int lz = 0; lz < tileSize; lz++) {
                    for (int lx = 0; lx < tileSize; lx++) {
                        int wx = bx + lx, wz = bz + lz;
                        int idx = lz * tileSize + lx;
                        hBuf.putShort((short) heightDmFn.apply(wx, wz));
                        if (vArr != null) {
                            vArr[idx] = (byte) vegFn.apply(wx, wz);
                        }
                        if (riverWetFn != null) {
                            boolean wet = riverWetFn.test(wx, wz);
                            boolean inCorridor = wet || riverWetFn.test(wx - 2, wz) || riverWetFn.test(wx + 2, wz)
                                || riverWetFn.test(wx, wz - 2) || riverWetFn.test(wx, wz + 2);
                            rArr[idx] = (byte) (wet ? 255 : 0);
                            reachBuf.putInt(inCorridor ? 101 : 0);
                            statBuf.putShort((short) (inCorridor ? Math.max(1, (wx - minX) / 4) : 0));
                            short bakedY = riverWaterYFn != null
                                ? (short) riverWaterYFn.apply(wx, wz)
                                // Baked river water gently sloping from Y=66 inland down to Y=65 at mouth
                                : (short) (wx < 0 ? 66 : 65);
                            wyBuf.putShort(inCorridor ? bakedY : RiverStationColumn.WATER_NODATA);
                            flowArr[idx] = (byte) (inCorridor ? 64 : 255);
                        }
                    }
                }
                Files.write(hDir.resolve(stem + ".r16"), hBuf.array());
                if (vArr != null) Files.write(vDir.resolve(stem + ".u8"), vArr);
                if (rArr != null) {
                    Files.write(rDir.resolve(stem + ".u8"), rArr);
                    Files.write(reachDir.resolve(stem + ".u32"), reachBuf.array());
                    Files.write(statDir.resolve(stem + ".u16"), statBuf.array());
                    Files.write(wyDir.resolve(stem + ".r16"), wyBuf.array());
                    Files.write(flowDir.resolve(stem + ".u8"), flowArr);
                }
            }
        }

        StringBuilder manifest = new StringBuilder();
        manifest.append("{\n  \"format\": \"uk-raster-tiles-v1\",\n  \"tile_size\": 64,\n");
        manifest.append("  \"world\": { \"width\": 512, \"depth\": 512, \"padded_width\": 512, \"padded_depth\": 512,\n");
        manifest.append("    \"minecraft_min_x\": -256, \"minecraft_min_z\": -256, \"minecraft_max_x\": 255, \"minecraft_max_z\": 255 },\n");
        manifest.append("  \"height\": { \"path\": \"height\", \"extension\": \".r16\", \"sea_level_y\": 64 }");
        if (vegFn != null) {
            manifest.append(",\n  \"vegetation\": { \"path\": \"vegetation\", \"extension\": \".u8\" }");
        }
        if (riverWetFn != null) {
            manifest.append(",\n  \"rivers\": {\n");
            manifest.append("    \"path\": \"rivers\", \"extension\": \".u8\",\n");
            manifest.append("    \"station_schema_version\": 1,\n");
            manifest.append("    \"reach_id_path\": \"river_reach\", \"reach_id_extension\": \".u32\",\n");
            manifest.append("    \"station_id_path\": \"river_station\", \"station_id_extension\": \".u16\",\n");
            manifest.append("    \"water_y_path\": \"river_water_y\", \"water_y_extension\": \".r16\",\n");
            manifest.append("    \"flow_azimuth_path\": \"river_flow\", \"flow_azimuth_extension\": \".u8\"\n  }");
        }
        manifest.append("\n}\n");
        Files.writeString(root.resolve("manifest.json"), manifest.toString(), StandardCharsets.UTF_8);
        return root;
    }
}
