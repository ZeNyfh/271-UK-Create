package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.NoiseData;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouterData;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end production conditions: datapack-registry {@code cave_settings} plus the dummy-settings RandomState a
 * dedicated server hands a non-noise generator must leave the planned dry surface in place.
 */
class ProductionRandomStateCaveTest {
    private static final long SEED = 1707024272693402335L;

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
    void productionCaveSettingsKeepPlannedDrySurface() throws Exception {
        Path gbRoot = Path.of(System.getProperty("ukgeo.gbDataRoot", "../../tools/ukgeo-tools/uk_world_data_gb")).toAbsolutePath().normalize();
        Assumptions.assumeTrue(Files.isRegularFile(gbRoot.resolve("manifest.json")), "Local GB dataset not present at " + gbRoot);
        Path overlay = RiverLakeProfileDiagnosticsTest.createReadOnlyGbPackedRiverOverlay(gbRoot, temp.resolve("gb"));
        RandomState serverRandom = RandomState.create(
            NoiseGeneratorSettings.dummy(), VanillaCaveSampler.BuiltInWorldgenLookup.noises(), SEED
        );
        int[][] chunks = {{0, -1}, {1, -1}, {-1, 0}, {1, 1}, {-2, -2}};
        int[] builtIn = carveAndMeasure(overlay, null, null, chunks);
        int[] production = carveAndMeasure(overlay, serverRandom, independentlyLoadedOverworld(), chunks);
        assertTrue(production[1] > 0, "no dry columns sampled");
        assertTrue(
            production[0] * 50 < production[1],
            "production cave settings stripped " + production[0] + "/" + production[1] + " dry columns (built-in: " + builtIn[0] + ")"
        );
    }

    private static NoiseGeneratorSettings independentlyLoadedOverworld() {
        return new RegistrySetBuilder()
            .add(Registries.NOISE, NoiseData::bootstrap)
            .add(Registries.DENSITY_FUNCTION, NoiseRouterData::bootstrap)
            .add(Registries.NOISE_SETTINGS, NoiseGeneratorSettings::bootstrap)
            .build(RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY))
            .lookupOrThrow(Registries.NOISE_SETTINGS)
            .getOrThrow(NoiseGeneratorSettings.OVERWORLD)
            .value();
    }

    private static int[] carveAndMeasure(Path root, RandomState random, NoiseGeneratorSettings caveSettings, int[][] chunks) throws Exception {
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        if (caveSettings != null) {
            Field f = UkGeoChunkGenerator.class.getDeclaredField("caveSettings");
            f.setAccessible(true);
            f.set(rig.generator(), Optional.of(Holder.direct(caveSettings)));
        }
        Map<Long, ChunkTerrainPlanner.Plan> plans = chunkPlanMap(rig.generator());
        int stripped = 0;
        int dryColumns = 0;
        for (int[] c : chunks) {
            ChunkPos pos = new ChunkPos(c[0], c[1]);
            ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, BenchmarkWorkloads.levelHeight(), rig.biomeRegistry(), (BlendingData) null);
            rig.generator().fillFromNoise(null, random, null, chunk).join();
            ChunkTerrainPlanner.Plan plan = plans.get(pos.toLong());
            assertNotNull(plan);
            rig.generator().applyCarvers(null, SEED, random, null, null, chunk, GenerationStep.Carving.AIR);
            for (int i = 0; i < 256; i++) {
                ChunkTerrainPlanner.ColumnPlan col = plan.columns()[i];
                if (col.river().hasWater() || col.terrainTop() <= plan.seaLevelY()) {
                    continue;
                }
                dryColumns++;
                if (col.terrainTop() - topSolid(chunk, i & 15, i >> 4) > 8) {
                    stripped++;
                }
            }
        }
        return new int[] {stripped, dryColumns};
    }

    private static int topSolid(ProtoChunk chunk, int lx, int lz) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int y = chunk.getMaxBuildHeight() - 1; y >= chunk.getMinBuildHeight(); y--) {
            BlockState s = chunk.getBlockState(cursor.set(lx, y, lz));
            if (!s.isAir() && s.getFluidState().isEmpty()) {
                return y;
            }
        }
        return chunk.getMinBuildHeight() - 1;
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, ChunkTerrainPlanner.Plan> chunkPlanMap(UkGeoChunkGenerator generator) throws Exception {
        Field f = UkGeoChunkGenerator.class.getDeclaredField("chunkPlans");
        f.setAccessible(true);
        return (Map<Long, ChunkTerrainPlanner.Plan>) f.get(generator);
    }
}
