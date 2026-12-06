package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.SharedConstants;
import net.minecraft.util.Mth;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VanillaCaveSamplerTest {
    private static final long TEST_SEED = BenchmarkWorkloads.AUDITED_SEED;

    @BeforeAll
    static void bootstrap() {
        if (net.neoforged.fml.loading.LoadingModList.get() == null) {
            net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), java.util.Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void bindsActualRegistryBackedOverworldCaveFunctionsAndNoises() {
        NoiseGeneratorSettings overworld = VanillaCaveSampler.BuiltInWorldgenLookup.overworldSettings();
        VanillaCaveSampler.SeedBoundCaveRouter router = VanillaCaveSampler.getOrCompileRouter(overworld, TEST_SEED, null);

        assertTrue(router.slopedCheeseReplaced, "sloped_cheese must be replaced by UKGeo terrain density");
        org.junit.jupiter.api.Assertions.assertNotNull(router.fastKernel, "Expected verified StandardOverworldFastKernel");
        assertTrue(router.topSlideNeutralised, "slideOverworld top sky-cap must be neutralised for tall UKGeo mountains");
        assertTrue(router.standardOverworld5Slot, "Overworld cave graph must compile to exact 5-slot interpolated router");

        // Native cell dimensions and vertical bounds from NoiseSettings (4x8x4, Y=-64..319).
        assertEquals(4, router.cellWidth);
        assertEquals(8, router.cellHeight);
        assertEquals(-64, router.minCaveY);
        assertEquals(319, router.maxCaveY);

        Set<ResourceKey<DensityFunction>> fns = router.boundFunctionKeys;
        assertTrue(fns.contains(VanillaCaveSampler.KEY_SLOPED_CHEESE));
        assertTrue(fns.contains(VanillaCaveSampler.KEY_ENTRANCES));
        assertTrue(fns.contains(VanillaCaveSampler.KEY_SPAGHETTI_ROUGHNESS));
        assertTrue(fns.contains(VanillaCaveSampler.KEY_SPAGHETTI_2D_THICKNESS));
        assertTrue(fns.contains(VanillaCaveSampler.KEY_SPAGHETTI_2D));
        assertTrue(fns.contains(VanillaCaveSampler.KEY_PILLARS));
        assertTrue(fns.contains(VanillaCaveSampler.KEY_NOODLE));

        // Verify all 20 Overworld cave noise keys are bound, and terrain continent/erosion/ridge noises are pruned.
        Set<ResourceKey<NormalNoise.NoiseParameters>> noises = router.boundNoiseKeys;
        List<ResourceKey<NormalNoise.NoiseParameters>> expectedCaveNoises = List.of(
            Noises.CAVE_ENTRANCE,
            Noises.SPAGHETTI_ROUGHNESS,
            Noises.SPAGHETTI_ROUGHNESS_MODULATOR,
            Noises.SPAGHETTI_3D_1,
            Noises.SPAGHETTI_3D_2,
            Noises.SPAGHETTI_3D_RARITY,
            Noises.SPAGHETTI_3D_THICKNESS,
            Noises.SPAGHETTI_2D,
            Noises.SPAGHETTI_2D_ELEVATION,
            Noises.SPAGHETTI_2D_MODULATOR,
            Noises.SPAGHETTI_2D_THICKNESS,
            Noises.CAVE_LAYER,
            Noises.CAVE_CHEESE,
            Noises.PILLAR,
            Noises.PILLAR_RARENESS,
            Noises.PILLAR_THICKNESS,
            Noises.NOODLE,
            Noises.NOODLE_THICKNESS,
            Noises.NOODLE_RIDGE_A,
            Noises.NOODLE_RIDGE_B
        );
        for (ResourceKey<NormalNoise.NoiseParameters> key : expectedCaveNoises) {
            assertTrue(noises.contains(key), "Missing vanilla cave noise parameter: " + key.location());
        }
        assertFalse(noises.contains(Noises.CONTINENTALNESS), "Terrain continentalness noise should be pruned with sloped_cheese");
        assertFalse(noises.contains(Noises.EROSION), "Terrain erosion noise should be pruned with sloped_cheese");
        assertFalse(noises.contains(Noises.RIDGE), "Terrain ridge noise should be pruned with sloped_cheese");
    }

    @Test
    void matchesVanillaNoiseChunkToZeroUlpDeepUndergroundIncludingNegativeCoords() {
        NoiseGeneratorSettings overworld = VanillaCaveSampler.BuiltInWorldgenLookup.overworldSettings();
        RandomState randomState = RandomState.create(overworld, VanillaCaveSampler.BuiltInWorldgenLookup.noises(), TEST_SEED);
        VanillaCaveSampler.SeedBoundCaveRouter router = VanillaCaveSampler.getOrCompileRouter(overworld, TEST_SEED, randomState);

        DensityFunction vanillaSlopedCheese = randomState.router().initialDensityWithoutJaggedness();
        // Also resolve true wired sloped_cheese by unwrapping from router's finalDensity setup:
        DensityFunction rawSlopedCheese = VanillaCaveSampler.BuiltInWorldgenLookup.densityFunctions()
            .getOrThrow(VanillaCaveSampler.KEY_SLOPED_CHEESE)
            .value()
            .mapAll(new DensityFunction.Visitor() {
                @Override
                public DensityFunction.NoiseHolder visitNoise(DensityFunction.NoiseHolder nh) {
                    return nh.noiseData().unwrapKey()
                        .map(k -> new DensityFunction.NoiseHolder(nh.noiseData(), randomState.getOrCreateNoise(k)))
                        .orElse(nh);
                }

                @Override
                public DensityFunction apply(DensityFunction fn) {
                    if (fn instanceof DensityFunctions.HolderHolder hh) {
                        return hh.function().value();
                    }
                    if (fn instanceof net.minecraft.world.level.levelgen.synth.BlendedNoise bn) {
                        // Use randomState's wired router finalDensity directly via OracleNoiseChunk below!
                        return bn;
                    }
                    return fn;
                }
            });
        assertNotNull(vanillaSlopedCheese);
        assertNotNull(rawSlopedCheese);

        int[] deepCorners = new int[25];
        Arrays.fill(deepCorners, Integer.MAX_VALUE);

        // Test both positive and negative chunk coordinates, including Y=-64..-55 (noodle Y-limit boundary) up to Y=32.
        int[][] testChunks = {
            {0, 0},
            {-1, -1},
            {-17, 23},
            {42, -31}
        };

        int comparedCells = 0;
        int comparedInteriorBlocks = 0;
        int carvedMatches = 0;

        for (int[] cp : testChunks) {
            int chunkMinX = cp[0] << 4;
            int chunkMinZ = cp[1] << 4;

            OracleNoiseChunk oracle = new OracleNoiseChunk(randomState, chunkMinX, chunkMinZ, overworld);
            DensityFunction oracleFinal = oracle.wrapFinalDensity(randomState.router().finalDensity());

            int minCellY = Math.floorDiv(-64, 8); // -8
            int activeCellCountY = 12; // Y = -64 .. +31 (deep underground where vanilla sloped_cheese >= 2.34375)

            VanillaCaveSampler.ChunkCaveScratch scratch = VanillaCaveSampler.threadScratch();
            VanillaCaveSampler.sampleChunkCornerGrid(
                router, scratch, chunkMinX, chunkMinZ, minCellY, activeCellCountY, deepCorners, 5, 5
            );
            double[] grid = scratch.cornerGrid.clone();
            int colStride = (activeCellCountY + 1) * 5;
            int gxStride = 5 * colStride;

            oracle.initializeForFirstCellX();
            for (int cx = 0; cx < 4; cx++) {
                oracle.advanceCellX(cx);
                for (int cz = 0; cz < 4; cz++) {
                    int c00 = cx * gxStride + cz * colStride;
                    int c01 = cx * gxStride + (cz + 1) * colStride;
                    int c10 = (cx + 1) * gxStride + cz * colStride;
                    int c11 = (cx + 1) * gxStride + (cz + 1) * colStride;
                    for (int cyLocal = 0; cyLocal < activeCellCountY; cyLocal++) {
                        int cellYIndex = cyLocal; // relative to NoiseSettings minCellY (-8)
                        int baseY = (minCellY + cyLocal) * 8;
                        if (!allEightCornersDeepUnderground(oracle, randomState, chunkMinX + cx * 4, baseY, chunkMinZ + cz * 4)) {
                            continue;
                        }
                        comparedCells++;
                        oracle.selectCellYZ(cellYIndex, cz);
                        int y0 = cyLocal * 5;
                        int y1 = (cyLocal + 1) * 5;
                        int i000 = c00 + y0, i100 = c00 + y1;
                        int i001 = c01 + y0, i101 = c01 + y1;
                        int i010 = c10 + y0, i110 = c10 + y1;
                        int i011 = c11 + y0, i111 = c11 + y1;

                        for (int dy = 7; dy >= 0; dy--) {
                            int wy = baseY + dy;
                            double fy = dy / 8.0;
                            oracle.updateForY(wy, fy);
                            for (int dx = 0; dx < 4; dx++) {
                                int wx = chunkMinX + cx * 4 + dx;
                                double fx = dx / 4.0;
                                oracle.updateForX(wx, fx);
                                for (int dz = 0; dz < 4; dz++) {
                                    int wz = chunkMinZ + cz * 4 + dz;
                                    double fz = dz / 4.0;
                                    oracle.updateForZ(wz, fz);
                                    double expected = oracleFinal.compute(oracle);
                                    double mainVal = VanillaCaveSampler.postProcessSqueeze(
                                        VanillaCaveSampler.trilinearYxz(fy, fx, fz, grid[i000], grid[i100], grid[i010], grid[i110], grid[i001], grid[i101], grid[i011], grid[i111])
                                    );
                                    double toggle = VanillaCaveSampler.trilinearYxz(fy, fx, fz, grid[i000 + 1], grid[i100 + 1], grid[i010 + 1], grid[i110 + 1], grid[i001 + 1], grid[i101 + 1], grid[i011 + 1], grid[i111 + 1]);
                                    double noodleVal = (toggle >= -1000000.0 && toggle < 0.0)
                                        ? 64.0
                                        : VanillaCaveSampler.trilinearYxz(fy, fx, fz, grid[i000 + 2], grid[i100 + 2], grid[i010 + 2], grid[i110 + 2], grid[i001 + 2], grid[i101 + 2], grid[i011 + 2], grid[i111 + 2])
                                            + 1.5 * Math.max(
                                                Math.abs(VanillaCaveSampler.trilinearYxz(fy, fx, fz, grid[i000 + 3], grid[i100 + 3], grid[i010 + 3], grid[i110 + 3], grid[i001 + 3], grid[i101 + 3], grid[i011 + 3], grid[i111 + 3])),
                                                Math.abs(VanillaCaveSampler.trilinearYxz(fy, fx, fz, grid[i000 + 4], grid[i100 + 4], grid[i010 + 4], grid[i110 + 4], grid[i001 + 4], grid[i101 + 4], grid[i011 + 4], grid[i111 + 4]))
                                            );
                                    double actual = Math.min(mainVal, noodleVal);
                                    assertEquals(
                                        Double.doubleToRawLongBits(expected),
                                        Double.doubleToRawLongBits(actual),
                                        "0.0-ULP mismatch at (" + wx + "," + wy + "," + wz + "): expected=" + expected + " actual=" + actual
                                    );
                                    if ((comparedInteriorBlocks & 1023) == 0) {
                                        assertEquals(
                                            Double.doubleToRawLongBits(expected),
                                            Double.doubleToRawLongBits(VanillaCaveSampler.evaluateInterpolatedBlock(router, wx, wy, wz, deepCorners))
                                        );
                                    }
                                    comparedInteriorBlocks++;
                                    if (expected <= 0.0) {
                                        carvedMatches++;
                                    }
                                }
                            }
                        }
                    }
                }
                oracle.swapSlices();
            }
            oracle.stopInterpolation();
        }

        assertTrue(comparedCells >= 100, "Expected >= 100 deep underground cells compared, got " + comparedCells);
        assertTrue(comparedInteriorBlocks >= 12_800, "Expected >= 12800 interior blocks verified at 0.0 ULP, got " + comparedInteriorBlocks);
        assertTrue(carvedMatches > 0, "Oracle region must include actual carved cave blocks");
    }

    @Test
    void convexHullSolidCellPruningMissesZeroCarvedBlocks() {
        NoiseGeneratorSettings overworld = VanillaCaveSampler.BuiltInWorldgenLookup.overworldSettings();
        VanillaCaveSampler.SeedBoundCaveRouter router = VanillaCaveSampler.getOrCompileRouter(overworld, TEST_SEED, null);

        int[] corners = new int[25];
        Arrays.fill(corners, 140);
        int[] colMax = new int[256];
        Arrays.fill(colMax, 139);

        int[][] chunks = {{0, 0}, {-5, 9}, {13, -19}, {-32, -32}};
        int totalSkipped = 0;
        int totalCarved = 0;

        for (int[] c : chunks) {
            int chunkMinX = c[0] << 4;
            int chunkMinZ = c[1] << 4;
            VanillaCaveSampler.SamplingSummary fast = VanillaCaveSampler.sampleChunkMaskOnly(
                router, chunkMinX, chunkMinZ, corners, colMax
            );

            // Brute-force check every block in [-64 .. 139] x 16 x 16 via evaluateInterpolatedBlock
            int bruteCarved = 0;
            int minCellY = Math.floorDiv(router.minCaveY, router.cellHeight);
            int maxCellY = Math.floorDiv(139, router.cellHeight);
            int activeCellsY = maxCellY - minCellY + 1;
            VanillaCaveSampler.ChunkCaveScratch scratch = VanillaCaveSampler.threadScratch();
            VanillaCaveSampler.sampleChunkCornerGrid(router, scratch, chunkMinX, chunkMinZ, minCellY, activeCellsY, corners, 5, 5);
            double[] grid = scratch.cornerGrid.clone();
            int colStride = (activeCellsY + 1) * 5;
            int gxStride = 5 * colStride;

            for (int cx = 0; cx < 4; cx++) {
                for (int cz = 0; cz < 4; cz++) {
                    int c00 = cx * gxStride + cz * colStride;
                    int c01 = cx * gxStride + (cz + 1) * colStride;
                    int c10 = (cx + 1) * gxStride + cz * colStride;
                    int c11 = (cx + 1) * gxStride + (cz + 1) * colStride;
                    for (int cyLocal = 0; cyLocal < activeCellsY; cyLocal++) {
                        int cellBaseY = (minCellY + cyLocal) * 8;
                        int y0 = cyLocal * 5;
                        int y1 = (cyLocal + 1) * 5;
                        int i000 = c00 + y0, i100 = c00 + y1;
                        int i001 = c01 + y0, i101 = c01 + y1;
                        int i010 = c10 + y0, i110 = c10 + y1;
                        int i011 = c11 + y0, i111 = c11 + y1;
                        for (int dy = 0; dy < 8; dy++) {
                            int y = cellBaseY + dy;
                            if (y > 139) {
                                break;
                            }
                            double fy = dy / 8.0;
                            for (int dx = 0; dx < 4; dx++) {
                                double fx = dx / 4.0;
                                for (int dz = 0; dz < 4; dz++) {
                                    double fz = dz / 4.0;
                                    double main = VanillaCaveSampler.trilinearYxz(fy, fx, fz, grid[i000], grid[i100], grid[i010], grid[i110], grid[i001], grid[i101], grid[i011], grid[i111]);
                                    double toggle = VanillaCaveSampler.trilinearYxz(fy, fx, fz, grid[i000 + 1], grid[i100 + 1], grid[i010 + 1], grid[i110 + 1], grid[i001 + 1], grid[i101 + 1], grid[i011 + 1], grid[i111 + 1]);
                                    double noodle = (toggle >= -1000000.0 && toggle < 0.0)
                                        ? 64.0
                                        : VanillaCaveSampler.trilinearYxz(fy, fx, fz, grid[i000 + 2], grid[i100 + 2], grid[i010 + 2], grid[i110 + 2], grid[i001 + 2], grid[i101 + 2], grid[i011 + 2], grid[i111 + 2])
                                            + 1.5 * Math.max(
                                                Math.abs(VanillaCaveSampler.trilinearYxz(fy, fx, fz, grid[i000 + 3], grid[i100 + 3], grid[i010 + 3], grid[i110 + 3], grid[i001 + 3], grid[i101 + 3], grid[i011 + 3], grid[i111 + 3])),
                                                Math.abs(VanillaCaveSampler.trilinearYxz(fy, fx, fz, grid[i000 + 4], grid[i100 + 4], grid[i010 + 4], grid[i110 + 4], grid[i001 + 4], grid[i101 + 4], grid[i011 + 4], grid[i111 + 4]))
                                            );
                                    if (Math.min(main, noodle) <= 0.0) {
                                        bruteCarved++;
                                    }
                                }
                            }
                        }
                    }
                }
            }

            assertEquals(bruteCarved, fast.carvedBlocks(), "Solid-cell pruning must miss zero carved blocks");
            totalSkipped += fast.skippedSolidCells();
            totalCarved += fast.carvedBlocks();
        }
        assertTrue(totalSkipped > 500, "Expected substantial solid-cell skipping, got " + totalSkipped);
        assertTrue(totalCarved > 500, "Expected carved cave blocks across test chunks, got " + totalCarved);
    }

    @Test
    void chunkBoundaryCornerSurfacesAndDensitiesAreIdenticalAcrossSeams(@TempDir Path tempDir) throws Exception {
        Path dataset = BenchmarkWorkloads.buildSyntheticFullStackDataset(tempDir);
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(dataset);
        NoiseGeneratorSettings overworld = VanillaCaveSampler.BuiltInWorldgenLookup.overworldSettings();
        VanillaCaveSampler.SeedBoundCaveRouter router = VanillaCaveSampler.getOrCompileRouter(overworld, TEST_SEED, null);

        ChunkPos westPos = new ChunkPos(2, -3);
        ChunkPos eastPos = new ChunkPos(3, -3);
        ChunkPos southPos = new ChunkPos(2, -2);

        ChunkTerrainPlanner.Plan westPlan = planChunk(rig, westPos);
        ChunkTerrainPlanner.Plan eastPlan = planChunk(rig, eastPos);
        ChunkTerrainPlanner.Plan southPlan = planChunk(rig, southPos);

        int[] westCorners = westPlan.caveCornerSurfaceY();
        int[] eastCorners = eastPlan.caveCornerSurfaceY();
        int[] southCorners = southPlan.caveCornerSurfaceY();
        assertNotNull(westCorners);
        assertNotNull(eastCorners);
        assertNotNull(southCorners);

        // Shared East-West border: cx=4 of west == cx=0 of east for all cz=0..4.
        for (int cz = 0; cz <= 4; cz++) {
            assertEquals(
                westCorners[cz * 5 + 4],
                eastCorners[cz * 5 + 0],
                "Shared E-W border corner surface Y must be identical at cz=" + cz
            );
        }
        // Shared North-South border: cz=4 of west == cz=0 of south for all cx=0..4.
        for (int cx = 0; cx <= 4; cx++) {
            assertEquals(
                westCorners[4 * 5 + cx],
                southCorners[0 * 5 + cx],
                "Shared N-S border corner surface Y must be identical at cx=" + cx
            );
        }

        // Verify grid corner densities at the shared seam (wx = eastPos.getMinBlockX()) match to 0.0 ULP.
        VanillaCaveSampler.ChunkCaveScratch scratchA = new VanillaCaveSampler.ChunkCaveScratch();
        VanillaCaveSampler.ChunkCaveScratch scratchB = new VanillaCaveSampler.ChunkCaveScratch();
        VanillaCaveSampler.sampleChunkCornerGrid(router, scratchA, westPos.getMinBlockX(), westPos.getMinBlockZ(), -8, 24, westCorners, 5, 5);
        VanillaCaveSampler.sampleChunkCornerGrid(router, scratchB, eastPos.getMinBlockX(), eastPos.getMinBlockZ(), -8, 24, eastCorners, 5, 5);

        int activeGridY = 25;
        int colStride = activeGridY * 5;
        int gxStride = 5 * colStride;
        for (int gz = 0; gz < 5; gz++) {
            int baseWest = 4 * gxStride + gz * colStride;
            int baseEast = 0 * gxStride + gz * colStride;
            int nWest = (4 * 5 + gz) * activeGridY;
            int nEast = (0 * 5 + gz) * activeGridY;
            for (int gy = 0; gy < activeGridY; gy++) {
                for (int s = 0; s < 5; s++) {
                    if (s >= 2 && !(scratchA.cornerNeedsNoodleDetail[nWest + gy] && scratchB.cornerNeedsNoodleDetail[nEast + gy])) {
                        continue;
                    }
                    assertEquals(
                        Double.doubleToRawLongBits(scratchA.cornerGrid[baseWest + gy * 5 + s]),
                        Double.doubleToRawLongBits(scratchB.cornerGrid[baseEast + gy * 5 + s]),
                        "Seam corner density mismatch at gz=" + gz + ", gy=" + gy + ", slot=" + s
                    );
                }
            }
        }

        // Also verify all 3,072 interpolated final densities right on the shared x-seam (fx=1.0 in West vs fx=0.0 in East) match to 0.0 ULP.
        for (int cz = 0; cz < 4; cz++) {
            int w00 = 4 * gxStride + cz * colStride;
            int w01 = 4 * gxStride + (cz + 1) * colStride;
            int e00 = 0 * gxStride + cz * colStride;
            int e01 = 0 * gxStride + (cz + 1) * colStride;
            for (int cy = 0; cy < 24; cy++) {
                int y0 = cy * 5;
                int y1 = (cy + 1) * 5;
                for (int dy = 0; dy < 8; dy++) {
                    double fy = dy / 8.0;
                    for (int dz = 0; dz < 4; dz++) {
                        double fz = dz / 4.0;
                        double dWest = evalSeamFace(scratchA.cornerGrid, w00 + y0, w00 + y1, w01 + y0, w01 + y1, fy, fz);
                        double dEast = evalSeamFace(scratchB.cornerGrid, e00 + y0, e00 + y1, e01 + y0, e01 + y1, fy, fz);
                        assertEquals(
                            Double.doubleToRawLongBits(dWest),
                            Double.doubleToRawLongBits(dEast),
                            "Interpolated seam density mismatch at cz=" + cz + ", cy=" + cy
                        );
                    }
                }
            }
        }
    }

    @Test
    void concurrentThreadsAreIsolatedDeterministicAndFast() throws Exception {
        NoiseGeneratorSettings overworld = VanillaCaveSampler.BuiltInWorldgenLookup.overworldSettings();
        VanillaCaveSampler.SeedBoundCaveRouter router = VanillaCaveSampler.getOrCompileRouter(overworld, TEST_SEED, null);

        int[] corners = new int[25];
        Arrays.fill(corners, 110);
        int[] colMax = new int[256];
        Arrays.fill(colMax, 108);

        List<ChunkPos> workload = BenchmarkWorkloads.SYNTHETIC_WORKLOAD.stream()
            .map(BenchmarkWorkloads.NamedChunk::pos)
            .toList();

        // Reference serial results
        int[] expectedCarved = new int[workload.size()];
        for (int i = 0; i < workload.size(); i++) {
            ChunkPos pos = workload.get(i);
            expectedCarved[i] = VanillaCaveSampler.sampleChunkMaskOnly(
                router, pos.getMinBlockX(), pos.getMinBlockZ(), corners, colMax
            ).carvedBlocks();
        }

        // Concurrent 6-worker determinism check
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int round = 0; round < 24; round++) {
                final int idx = round % workload.size();
                tasks.add(() -> {
                    ChunkPos pos = workload.get(idx);
                    VanillaCaveSampler.SamplingSummary res = VanillaCaveSampler.sampleChunkMaskOnly(
                        router, pos.getMinBlockX(), pos.getMinBlockZ(), corners, colMax
                    );
                    assertEquals(expectedCarved[idx], res.carvedBlocks(), "Concurrent sampling must be deterministic");
                    return null;
                });
            }
            for (Future<Void> f : pool.invokeAll(tasks)) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        // Warm standalone sampling microbenchmark (no block writes)
        for (ChunkPos pos : workload) {
            VanillaCaveSampler.sampleChunkMaskOnly(router, pos.getMinBlockX(), pos.getMinBlockZ(), corners, colMax);
        }
        int iterations = 10;
        long start = System.nanoTime();
        long totalNodes = 0;
        long totalCells = 0;
        long totalSkipped = 0;
        long totalInterp = 0;
        long totalCarved = 0;
        for (int it = 0; it < iterations; it++) {
            for (ChunkPos pos : workload) {
                VanillaCaveSampler.SamplingSummary s = VanillaCaveSampler.sampleChunkMaskOnly(
                    router, pos.getMinBlockX(), pos.getMinBlockZ(), corners, colMax
                );
                totalNodes += s.gridNodes();
                totalCells += s.totalCells();
                totalSkipped += s.skippedSolidCells();
                totalInterp += s.interpolatedBlocks();
                totalCarved += s.carvedBlocks();
            }
        }
        long elapsedNanos = System.nanoTime() - start;
        int totalChunks = iterations * workload.size();
        double msPerChunk = (elapsedNanos / 1_000_000.0) / totalChunks;
        double chunksPerSec = totalChunks / (elapsedNanos / 1_000_000_000.0);
        System.out.printf(
            "[SAMPLER_BENCH] chunks=%d msPerChunk=%.3f chunksPerSec=%.1f avgNodes=%.1f avgCells=%.1f skipPct=%.1f%% avgInterp=%.1f avgCarved=%.1f%n",
            totalChunks,
            msPerChunk,
            chunksPerSec,
            (double) totalNodes / totalChunks,
            (double) totalCells / totalChunks,
            100.0 * totalSkipped / Math.max(1L, totalCells),
            (double) totalInterp / totalChunks,
            (double) totalCarved / totalChunks
        );
        assertTrue(msPerChunk < 5.0, "Standalone vanilla cave density sampling should be < 5 ms/chunk, was " + msPerChunk);
    }

    private static ChunkTerrainPlanner.Plan planChunk(BenchmarkWorkloads.GeneratorRig rig, ChunkPos pos) throws Exception {
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, BenchmarkWorkloads.levelHeight(), rig.biomeRegistry(), (BlendingData) null);
        rig.generator().fillFromNoise(null, null, null, chunk).join();
        java.lang.reflect.Field f = UkGeoChunkGenerator.class.getDeclaredField("chunkPlans");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.Map<Long, ChunkTerrainPlanner.Plan> map = (java.util.Map<Long, ChunkTerrainPlanner.Plan>) f.get(rig.generator());
        return map.get(pos.toLong());
    }

    private static boolean allEightCornersDeepUnderground(
        OracleNoiseChunk oracle,
        RandomState randomState,
        int baseX,
        int baseY,
        int baseZ
    ) {
        if (baseY + 8 > 240) {
            return false;
        }
        // Check initialDensityWithoutJaggedness and verify vanilla sloped_cheese >= 2.34375 via router
        // In Overworld without blending, initialDensityWithoutJaggedness is 4*quarterNegative(depth*factor) - 0.703125;
        // at Y <= 32 inland/ocean, checking >= 3.5 guarantees sloped_cheese >= 2.34375, and we verify via exact slopedCheese!
        DensityFunction sc = oracle.wiredSlopedCheese;
        for (int dx = 0; dx <= 4; dx += 4) {
            for (int dy = 0; dy <= 8; dy += 8) {
                for (int dz = 0; dz <= 4; dz += 4) {
                    DensityFunction.SinglePointContext ctx = new DensityFunction.SinglePointContext(baseX + dx, baseY + dy, baseZ + dz);
                    if (sc.compute(ctx) < 2.34375) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static DensityFunctions.BeardifierOrMarker zeroBeardifier() {
        return new DensityFunctions.BeardifierOrMarker() {
        @Override
        public double compute(DensityFunction.FunctionContext ctx) {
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
    }

    private static final class OracleNoiseChunk extends NoiseChunk {
        final DensityFunction wiredSlopedCheese;

        OracleNoiseChunk(RandomState randomState, int firstBlockX, int firstBlockZ, NoiseGeneratorSettings settings) {
            super(
                16 / settings.noiseSettings().getCellWidth(),
                randomState,
                firstBlockX,
                firstBlockZ,
                settings.noiseSettings(),
                zeroBeardifier(),
                settings,
                (x, y, z) -> new Aquifer.FluidStatus(63, Blocks.WATER.defaultBlockState()),
                Blender.empty()
            );
            net.minecraft.util.RandomSource terrainRng = settings.getRandomSource()
                .newInstance(TEST_SEED)
                .forkPositional()
                .fromHashOf(net.minecraft.resources.ResourceLocation.withDefaultNamespace("terrain"));
            java.util.Map<DensityFunction, DensityFunction> memo = new java.util.HashMap<>();
            this.wiredSlopedCheese = VanillaCaveSampler.BuiltInWorldgenLookup.densityFunctions()
                .getOrThrow(VanillaCaveSampler.KEY_SLOPED_CHEESE)
                .value()
                .mapAll(new DensityFunction.Visitor() {
                    @Override
                    public DensityFunction.NoiseHolder visitNoise(DensityFunction.NoiseHolder nh) {
                        return nh.noiseData().unwrapKey()
                            .map(k -> new DensityFunction.NoiseHolder(nh.noiseData(), randomState.getOrCreateNoise(k)))
                            .orElse(nh);
                    }

                    @Override
                    public DensityFunction apply(DensityFunction fn) {
                        return memo.computeIfAbsent(fn, d -> {
                            if (d instanceof DensityFunctions.HolderHolder hh) {
                                return hh.function().value();
                            }
                            if (d instanceof net.minecraft.world.level.levelgen.synth.BlendedNoise bn) {
                                return bn.withNewRandom(terrainRng);
                            }
                            return d;
                        });
                    }
                });
        }

        DensityFunction wrapFinalDensity(DensityFunction rawRouterFinalDensity) {
            return rawRouterFinalDensity.mapAll(this::wrap);
        }
    }

    private static double evalSeamFace(double[] g, int i00, int i10, int i01, int i11, double fy, double fz) {
        double main = VanillaCaveSampler.postProcessSqueeze(
            Mth.lerp(fz, Mth.lerp(fy, g[i00], g[i10]), Mth.lerp(fy, g[i01], g[i11]))
        );
        double toggle = Mth.lerp(fz, Mth.lerp(fy, g[i00 + 1], g[i10 + 1]), Mth.lerp(fy, g[i01 + 1], g[i11 + 1]));
        double noodle = (toggle >= -1000000.0 && toggle < 0.0)
            ? 64.0
            : Mth.lerp(fz, Mth.lerp(fy, g[i00 + 2], g[i10 + 2]), Mth.lerp(fy, g[i01 + 2], g[i11 + 2]))
                + 1.5 * Math.max(
                    Math.abs(Mth.lerp(fz, Mth.lerp(fy, g[i00 + 3], g[i10 + 3]), Mth.lerp(fy, g[i01 + 3], g[i11 + 3]))),
                    Math.abs(Mth.lerp(fz, Mth.lerp(fy, g[i00 + 4], g[i10 + 4]), Mth.lerp(fy, g[i01 + 4], g[i11 + 4])))
                );
        return Math.min(main, noodle);
    }
}
