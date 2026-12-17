package com.ukgeo.worldgen;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Opt-in: -Dukgeo.coastWaterSite=x,z -Dukgeo.riverOceanDataRoot=<dataset> [-Dukgeo.coastWaterChunks=r]. Prints water above sea level per column. */
class CoastWaterSiteDiagnosticsTest {
    @BeforeAll
    static void boot() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void dumpElevatedWater() throws Exception {
        long SEED = Long.getLong("ukgeo.coastWaterSeed", BenchmarkWorkloads.AUDITED_SEED);
        String site = System.getProperty("ukgeo.coastWaterSite", "").trim();
        if (site.isEmpty()) {
            return;
        }
        String[] p = site.split(",");
        int sx = Integer.parseInt(p[0].trim()), sz = Integer.parseInt(p[1].trim());
        int r = Integer.getInteger("ukgeo.coastWaterChunks", 3);
        Path root = Path.of(System.getProperty("ukgeo.riverOceanDataRoot"));
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        Holder<NoiseGeneratorSettings> ow = VanillaCaveSampler.BuiltInWorldgenLookup.noiseSettingsRegistry().getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        RandomState rs = RandomState.create(ow.value(), VanillaCaveSampler.BuiltInWorldgenLookup.noises(), SEED);
        int ccx = sx >> 4, ccz = sz >> 4;
        StringBuilder out = new StringBuilder();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int cz = ccz - r; cz <= ccz + r; cz++) {
            for (int cx = ccx - r; cx <= ccx + r; cx++) {
                ChunkPos pos = new ChunkPos(cx, cz);
                ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, BenchmarkWorkloads.levelHeight(), rig.biomeRegistry(), (BlendingData) null);
                rig.generator().fillFromNoise(null, rs, null, chunk).join();
                int[] afterNoise = topWater(chunk, m);
                rig.generator().applyCarvers(null, SEED, rs, null, null, chunk, GenerationStep.Carving.AIR);
                int[] afterCarve = topWater(chunk, m);
                for (int i = 0; i < 256; i++) {
                    if (afterNoise[i] > 64 || afterCarve[i] > 64) {
                        int x = pos.getMinBlockX() + (i & 15), z = pos.getMinBlockZ() + (i >> 4);
                        int top = chunk.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG, i & 15, i >> 4);
                        out.append(x).append(',').append(z).append(",noise=").append(afterNoise[i]).append(",carve=").append(afterCarve[i]).append(",wsTop=").append(top).append('\n');
                    }
                }
            }
        }
        Path o = Path.of(System.getProperty("ukgeo.coastWaterOut", "coast_water.txt"));
        Files.writeString(o, out.toString());
    }

    @Test
    void dumpPlanVsNoise() throws Exception {
        String site = System.getProperty("ukgeo.planSite", "").trim();
        if (site.isEmpty()) {
            return;
        }
        String[] p = site.split(",");
        int sx = Integer.parseInt(p[0].trim()), sz = Integer.parseInt(p[1].trim());
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(Path.of(System.getProperty("ukgeo.riverOceanDataRoot")));
        Holder<NoiseGeneratorSettings> ow = VanillaCaveSampler.BuiltInWorldgenLookup.noiseSettingsRegistry().getOrThrow(NoiseGeneratorSettings.OVERWORLD);
        RandomState rs = RandomState.create(ow.value(), VanillaCaveSampler.BuiltInWorldgenLookup.noises(), BenchmarkWorkloads.AUDITED_SEED);
        ChunkPos pos = new ChunkPos(sx >> 4, sz >> 4);
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, BenchmarkWorkloads.levelHeight(), rig.biomeRegistry(), (BlendingData) null);
        rig.generator().fillFromNoise(null, rs, null, chunk).join();
        java.lang.reflect.Field f = UkGeoChunkGenerator.class.getDeclaredField("chunkPlans");
        f.setAccessible(true);
        ChunkTerrainPlanner.Plan plan = ((Map<Long, ChunkTerrainPlanner.Plan>) f.get(rig.generator())).get(pos.toLong());
        StringBuilder out = new StringBuilder();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                ChunkTerrainPlanner.ColumnPlan c = plan.columns()[lz * 16 + lx];
                int y = 319;
                while (y > -64 && chunk.getBlockState(m.set(lx, y, lz)).isAir()) y--;
                boolean w = chunk.getBlockState(m.set(lx, y, lz)).is(Blocks.WATER);
                out.append(String.format("%4d%s/%s%-4s ", y, w ? "w" : ".", c.terrainTop(),
                    c.river().hasWater() ? "w" + c.river().waterSurfaceY() : (c.river().influenced() ? "i" : "")));
            }
            out.append('\n');
        }
        Files.writeString(Path.of(System.getProperty("ukgeo.coastWaterOut", "plan_site.txt")), out.toString());
    }

    private static int[] topWater(ProtoChunk c, BlockPos.MutableBlockPos m) {
        int[] r = new int[256];
        for (int i = 0; i < 256; i++) {
            r[i] = Integer.MIN_VALUE;
            for (int y = 319; y >= -64; y--) {
                if (c.getBlockState(m.set(i & 15, y, i >> 4)).is(Blocks.WATER)) {
                    r[i] = y;
                    break;
                }
            }
        }
        return r;
    }
}
