package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Times {@code enforceWaterColumns(plan, chunk, region)} (the live carver/surface call that runs the
 * cross-chunk flood) over real estuary sites, and digests every block so optimisations can prove
 * bit-identical output. Gated: {@code -Dukgeo.runFloodBench=true -Dukgeo.benchmarkDataRoot=...}.
 */
class NeighborFloodBenchTest {
    /** Stand-in for the live region: only the methods the planner calls are served. */
    static class GridRegion extends WorldGenRegion {
        Map<Long, ChunkAccess> chunks;

        GridRegion() {
            super(null, null, null, null); // never run: instances come from Unsafe.allocateInstance
        }

        @Override public boolean hasChunk(int x, int z) { return chunks.containsKey(ChunkPos.asLong(x, z)); }
        @Override public ChunkAccess getChunk(int x, int z) { return chunks.get(ChunkPos.asLong(x, z)); }
        @Override public ChunkAccess getChunk(int x, int z, ChunkStatus s, boolean req) { return getChunk(x, z); }
        @Override public BlockState getBlockState(BlockPos pos) {
            ChunkAccess c = getChunk(pos.getX() >> 4, pos.getZ() >> 4);
            if (c == null) throw new IllegalStateException("outside region " + pos);
            return c.getBlockState(pos);
        }
    }

    @BeforeAll
    static void bootstrapMinecraft() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    static GridRegion newRegion(Map<Long, ChunkAccess> chunks) throws Exception {
        Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        GridRegion r = (GridRegion) ((sun.misc.Unsafe) f.get(null)).allocateInstance(GridRegion.class);
        r.chunks = chunks;
        return r;
    }

    @Test
    void neighborFloodBench() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("ukgeo.runFloodBench"), "set -Dukgeo.runFloodBench=true");
        Path dataset = Path.of(System.getProperty("ukgeo.benchmarkDataRoot", "../../tools/ukgeo-tools/uk_world_data_gb"));
        Assumptions.assumeTrue(Files.isDirectory(dataset), "dataset missing: " + dataset);
        int reps = Integer.getInteger("ukgeo.floodBenchReps", 3);
        boolean withRegion = !"false".equals(System.getProperty("ukgeo.floodBenchRegion", "true"));
        int[][] sites = {{-1895, -2623}, {2023, -5497}, {6252, 12318}, {-7748, 11206}, {14588, 3718}, {-606, -798}};

        var threadMx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        String firstDigest = null;
        for (int rep = 0; rep < reps; rep++) {
            BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(dataset);
            Map<Long, ChunkTerrainPlanner.Plan> plans = chunkPlanMap(rig.generator());
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long[] timings = new long[sites.length * 16];
            int n = 0;
            long allocated = 0L;
            for (int[] site : sites) {
                Map<Long, ChunkAccess> chunks = new HashMap<>();
                for (int dz = 0; dz < 6; dz++) {
                    for (int dx = 0; dx < 6; dx++) {
                        ChunkPos pos = new ChunkPos(site[0] + dx, site[1] + dz);
                        ProtoChunk chunk = newChunk(rig.biomeRegistry(), pos);
                        rig.generator().fillFromNoise(null, null, null, chunk).join();
                        rig.generator().applyCarvers(null, BenchmarkWorkloads.AUDITED_SEED, null, null, null, chunk, GenerationStep.Carving.AIR);
                        chunks.put(pos.toLong(), chunk);
                    }
                }
                GridRegion region = withRegion ? newRegion(chunks) : null;
                for (int dz = 1; dz <= 4; dz++) {
                    for (int dx = 1; dx <= 4; dx++) {
                        ChunkPos pos = new ChunkPos(site[0] + dx, site[1] + dz);
                        ChunkTerrainPlanner.Plan plan = plans.get(pos.toLong());
                        assertNotNull(plan, "missing plan " + pos);
                        long a0 = threadMx.getThreadAllocatedBytes(tid);
                        long t0 = System.nanoTime();
                        ChunkTerrainPlanner.enforceWaterColumns(plan, chunks.get(pos.toLong()), region);
                        timings[n++] = System.nanoTime() - t0;
                        allocated += threadMx.getThreadAllocatedBytes(tid) - a0;
                    }
                }
                for (int dz = 0; dz < 6; dz++) {
                    for (int dx = 0; dx < 6; dx++) {
                        digestChunk(md, chunks.get(ChunkPos.asLong(site[0] + dx, site[1] + dz)));
                    }
                }
            }
            String digest = HexFormat.of().formatHex(md.digest());
            long[] sorted = Arrays.copyOf(timings, n);
            Arrays.sort(sorted);
            long total = Arrays.stream(sorted).sum();
            System.out.printf(Locale.ROOT,
                "FLOOD_BENCH rep=%d region=%s calls=%d total_ms=%.2f mean_ms=%.3f p50_ms=%.3f p95_ms=%.3f max_ms=%.3f alloc_kb_per_call=%.1f digest=%s%n",
                rep, withRegion, n, total / 1e6, total / 1e6 / n, sorted[n / 2] / 1e6,
                sorted[Math.min(n - 1, (int) Math.ceil(0.95 * n) - 1)] / 1e6, sorted[n - 1] / 1e6,
                allocated / 1024.0 / n, digest);
            if (firstDigest == null) firstDigest = digest;
            assertEquals(firstDigest, digest, "flood output not deterministic across reps");
        }
    }

    static void digestChunk(MessageDigest md, ChunkAccess chunk) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        int minY = chunk.getMinBuildHeight();
        int maxY = chunk.getMaxBuildHeight();
        byte[] buf = new byte[4];
        for (int y = minY; y < maxY; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int id = Block.getId(chunk.getBlockState(p.set(x, y, z)));
                    buf[0] = (byte) id; buf[1] = (byte) (id >> 8); buf[2] = (byte) (id >> 16); buf[3] = (byte) (id >> 24);
                    md.update(buf);
                }
            }
        }
    }

    static ProtoChunk newChunk(Registry<Biome> biomeRegistry, ChunkPos pos) {
        return new ProtoChunk(pos, UpgradeData.EMPTY,
            LevelHeightAccessor.create(BenchmarkWorkloads.MIN_Y, BenchmarkWorkloads.GEN_DEPTH),
            biomeRegistry, (BlendingData) null);
    }

    @SuppressWarnings("unchecked")
    static Map<Long, ChunkTerrainPlanner.Plan> chunkPlanMap(UkGeoChunkGenerator generator) throws Exception {
        Field f = UkGeoChunkGenerator.class.getDeclaredField("chunkPlans");
        f.setAccessible(true);
        return (ConcurrentHashMap<Long, ChunkTerrainPlanner.Plan>) f.get(generator);
    }
}
