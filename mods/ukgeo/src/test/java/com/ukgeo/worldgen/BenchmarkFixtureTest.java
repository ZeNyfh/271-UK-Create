package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.management.ThreadMXBean;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.core.Registry;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BenchmarkFixtureTest {
    private static final Path BASELINE_DIGESTS_PATH = Path.of("src/test/resources/synthetic_parity_baseline.txt");
    private static final Path LEGACY_BASELINE_DIGESTS_PATH = Path.of("src/test/resources/synthetic_parity_legacy_baseline.txt");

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
    void syntheticFullStackParityAndWorkloadCoverage() throws Exception {
        Path dataset = BenchmarkWorkloads.buildSyntheticFullStackDataset(temp.resolve("synthetic_uk_data"));
        List<ChunkParitySnapshot> run1 = runSyntheticSuite(dataset);
        List<ChunkParitySnapshot> run2 = runSyntheticSuite(dataset);

        assertEquals(BenchmarkWorkloads.SYNTHETIC_WORKLOAD.size(), run1.size());
        for (int i = 0; i < run1.size(); i++) {
            final String label = BenchmarkWorkloads.SYNTHETIC_WORKLOAD.get(i).label();
            List<String> diffs = ChunkParitySnapshot.diff(run1.get(i), run2.get(i));
            assertTrue(diffs.isEmpty(), () -> "Non-deterministic synthetic output for "
                + label + ": " + String.join("; ", diffs));
        }

        // Verify workload categories exercised meaningful features (independent of detailedPerfMetrics toggle)
        Map<String, ChunkParitySnapshot> byLabel = new LinkedHashMap<>();
        for (int i = 0; i < BenchmarkWorkloads.SYNTHETIC_WORKLOAD.size(); i++) {
            byLabel.put(BenchmarkWorkloads.SYNTHETIC_WORKLOAD.get(i).label(), run1.get(i));
        }
        assertTrue(byLabel.get("river_core").waterBlocks > 0, "river_core must produce water");
        assertTrue(byLabel.get("lake_core").waterBlocks > 0, "lake_core must produce water");
        assertTrue(byLabel.get("offshore_ocean").waterBlocks > 0, "offshore_ocean must produce ocean water");
        assertTrue(byLabel.get("woodland_edge").biomeIds.length == 3072, "768 height => 3072 quart biome samples");
        assertTrue(Arrays.stream(byLabel.get("woodland_edge").biomeIds).anyMatch(b -> b.contains("broadleaf") || b.contains("conifer")),
            "woodland_edge must hit woodland biomes");
        assertTrue(Arrays.stream(byLabel.get("cave_heavy_sulfur").biomeIds).anyMatch(b -> b.contains("sulfur_caves") || b.contains("deep_dark")),
            "cave_heavy_sulfur must hit underground/sulfur biomes, got: " + Arrays.stream(byLabel.get("cave_heavy_sulfur").biomeIds).distinct().toList());

        if (Boolean.getBoolean("ukgeo.writeParityBaseline")) {
            Files.createDirectories(BASELINE_DIGESTS_PATH.getParent());
            List<String> lines = new ArrayList<>();
            for (int i = 0; i < BenchmarkWorkloads.SYNTHETIC_WORKLOAD.size(); i++) {
                BenchmarkWorkloads.NamedChunk nc = BenchmarkWorkloads.SYNTHETIC_WORKLOAD.get(i);
                ChunkParitySnapshot snap = run1.get(i);
                lines.add(nc.label() + "|" + snap.summaryLine());
            }
            Files.write(BASELINE_DIGESTS_PATH, lines, StandardCharsets.UTF_8);
            List<ChunkParitySnapshot> legacyRun = runSyntheticSuite(dataset, UkGeoChunkGenerator.NoiseCaveMode.LEGACY);
            List<String> legacyLines = new ArrayList<>();
            for (int i = 0; i < BenchmarkWorkloads.SYNTHETIC_WORKLOAD.size(); i++) {
                legacyLines.add(BenchmarkWorkloads.SYNTHETIC_WORKLOAD.get(i).label() + "|" + legacyRun.get(i).summaryLine());
            }
            Files.write(LEGACY_BASELINE_DIGESTS_PATH, legacyLines, StandardCharsets.UTF_8);
        } else {
            UkGeoChunkGenerator.NoiseCaveMode activeMode = UkGeoChunkGenerator.NoiseCaveMode.resolve(System.getProperty("ukgeo.noiseCaveMode"), Boolean.getBoolean("ukgeo.disableNoiseCaves"), UkGeoChunkGenerator.NoiseCaveMode.VANILLA);
            Path expectedPath = activeMode == UkGeoChunkGenerator.NoiseCaveMode.LEGACY
                ? LEGACY_BASELINE_DIGESTS_PATH
                : (activeMode == UkGeoChunkGenerator.NoiseCaveMode.VANILLA ? BASELINE_DIGESTS_PATH : null);
            if (expectedPath != null && Files.exists(expectedPath)) {
                List<String> expectedLines = Files.readAllLines(expectedPath, StandardCharsets.UTF_8);
                assertEquals(run1.size(), expectedLines.size(), "Baseline digest line count mismatch");
                for (int i = 0; i < run1.size(); i++) {
                    String expected = expectedLines.get(i);
                    String actual = BenchmarkWorkloads.SYNTHETIC_WORKLOAD.get(i).label() + "|" + run1.get(i).summaryLine();
                    assertEquals(expected, actual, "Parity drift vs committed " + activeMode + " cave baseline at index " + i);
                }
            }
        }

        // Also verify fallback LEGACY cave mode remains bit-for-bit identical to the pre-change baseline.
        if (Files.exists(LEGACY_BASELINE_DIGESTS_PATH)) {
            List<ChunkParitySnapshot> legacyRun = runSyntheticSuite(dataset, UkGeoChunkGenerator.NoiseCaveMode.LEGACY);
            List<String> expectedLegacy = Files.readAllLines(LEGACY_BASELINE_DIGESTS_PATH, StandardCharsets.UTF_8);
            assertEquals(legacyRun.size(), expectedLegacy.size(), "Legacy baseline digest line count mismatch");
            for (int i = 0; i < legacyRun.size(); i++) {
                String expected = expectedLegacy.get(i);
                String actual = BenchmarkWorkloads.SYNTHETIC_WORKLOAD.get(i).label() + "|" + legacyRun.get(i).summaryLine();
                assertEquals(expected, actual, "Fallback LEGACY cave mode drifted from pre-change baseline at index " + i);
            }
        }
    }

    @Test
    void optionalBenchmarkRunner() throws Exception {
        if (!Boolean.getBoolean("ukgeo.runBenchmark")) {
            return;
        }
        Path dataset;
        List<BenchmarkWorkloads.NamedChunk> workload;
        String datasetLabel;
        String overrideRoot = System.getProperty("ukgeo.benchmarkDataRoot", "").trim();
        if (!overrideRoot.isEmpty()) {
            dataset = Path.of(overrideRoot);
            assertTrue(Files.isDirectory(dataset), "ukgeo.benchmarkDataRoot missing: " + dataset);
            workload = "estuary".equals(System.getProperty("ukgeo.benchmarkWorkload"))
                ? BenchmarkWorkloads.ESTUARY_WORKLOAD
                : BenchmarkWorkloads.GB_WORKLOAD;
            datasetLabel = dataset.toString();
        } else {
            dataset = BenchmarkWorkloads.buildSyntheticFullStackDataset(temp.resolve("bench_synthetic_uk_data"));
            workload = BenchmarkWorkloads.SYNTHETIC_WORKLOAD;
            datasetLabel = "synthetic-512x512-loose-river-packed-terrain";
        }

        System.out.printf(Locale.ROOT,
            "%n=== UKGeo Benchmark (java=%s detailedPerf=%s seed=%d dataset=%s chunks=%d) ===%n",
            System.getProperty("java.version"),
            TileIoMetrics.ENABLED,
            BenchmarkWorkloads.AUDITED_SEED,
            datasetLabel,
            workload.size()
        );

        // Warmup pass
        runBenchmarkPass("warmup", dataset, workload, true);
        // Three scored cold-cache passes (fresh GeneratorRig per pass)
        int coldRepeats = Integer.getInteger("ukgeo.benchmarkColdRepeats", 3);
        for (int r = 1; r <= coldRepeats; r++) {
            runBenchmarkPass("cold-rig-repeat-" + r, dataset, workload, true);
        }
        // Three scored warm-cache passes (single reused GeneratorRig, reset metrics between passes)
        BenchmarkWorkloads.GeneratorRig warmRig = BenchmarkWorkloads.createRig(dataset);
        executeChunkBatch(warmRig, workload); // prime tile caches
        int warmRepeats = Integer.getInteger("ukgeo.benchmarkWarmRepeats", 3);
        for (int r = 1; r <= warmRepeats; r++) {
            warmRig.generator().resetPerfMetrics();
            runWarmPass("warm-cache-repeat-" + r, warmRig, workload, false);
        }
        // Three scored concurrent fillFromNoise batch passes (exercises real queue/worker pool when async is on)
        for (int r = 1; r <= warmRepeats; r++) {
            warmRig.generator().resetPerfMetrics();
            runWarmPass("warm-concurrent-fill-repeat-" + r, warmRig, workload, true);
        }
    }

    @Test
    void optionalGbPilotScan() throws Exception {
        if (!Boolean.getBoolean("ukgeo.runGbPilot")) {
            return;
        }
        Path gbRoot = Path.of(System.getProperty("ukgeo.gbPilotRoot", "../../tools/ukgeo-tools/uk_world_data_gb")).normalize();
        assertTrue(Files.isDirectory(gbRoot), "Missing GB dataset root: " + gbRoot);
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(gbRoot);

        // Scan land chunks from candidate highland/lowland/cave areas on exact height + AUDITED_SEED
        record CaveCandidate(int cx, int cz, int bx, int bz, long candidates, long edits, long wroteBlocks, int water, int lava) {}
        List<CaveCandidate> caveRanked = new ArrayList<>();
        int[][] candidateBlocks = {
            {-13344, -34288}, // mountain
            {-11960, 12915},  // Vale of Glamorgan
            {-8000, 10700},   // prior pregen
            {-12000, -18000}, // Pennines / Lakes
            {-14000, -25000}, // Southern Uplands / Highlands
            {-16000, -30000}, // Grampians
            {-10000, 15000},  // Dartmoor / SW
            {-5000, 5000},    // Midlands
            {0, 0},           // Nottingham origin
            {-18000, -35000}, // West Highlands
            {-26301, -14619}, // Spawn/NI
            {-9000, -12000}   // Peak District
        };
        for (int[] b : candidateBlocks) {
            for (int dx = 0; dx <= 64; dx += 32) {
                int wx = b[0] + dx;
                int wz = b[1];
                int cx = Math.floorDiv(wx, 16);
                int cz = Math.floorDiv(wz, 16);
                rig.generator().resetPerfMetrics();
                ProtoChunk chunk = newChunk(rig.biomeRegistry(), new ChunkPos(cx, cz));
                rig.generator().fillFromNoise(null, null, null, chunk).join();
                rig.generator().applyCarvers(null, BenchmarkWorkloads.AUDITED_SEED, null, null, null, chunk, GenerationStep.Carving.AIR);
                ChunkLifecycleMetrics perf = rig.generator().perf;
                caveRanked.add(new CaveCandidate(
                    cx, cz, wx, wz,
                    perf.caveCandidates.sum(),
                    perf.caveRecordedEdits.sum(),
                    perf.caveBlocksWritten.sum(),
                    (int) perf.caveSelectedCells.sum(),
                    (int) perf.caveAquiferDemoteEdits.sum()
                ));
            }
        }
        caveRanked.sort((a, b) -> Long.compare(b.candidates(), a.candidates()));
        System.out.println("=== GB Cave Pilot Top Ranked Chunks ===");
        for (int i = 0; i < Math.min(10, caveRanked.size()); i++) {
            CaveCandidate c = caveRanked.get(i);
            System.out.printf(Locale.ROOT,
                "rank=%d chunk=(%d, %d) block=(%d, %d) candidates=%d edits=%d wrote=%d water=%d lava=%d%n",
                i + 1, c.cx, c.cz, c.bx, c.bz, c.candidates, c.edits, c.wroteBlocks, c.water, c.lava);
        }
    }

    private static List<ChunkParitySnapshot> runSyntheticSuite(Path dataset) throws Exception {
        return runSyntheticSuite(dataset, null);
    }

    private static List<ChunkParitySnapshot> runSyntheticSuite(
        Path dataset,
        UkGeoChunkGenerator.NoiseCaveMode modeOverride
    ) throws Exception {
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(dataset);
        if (modeOverride != null) {
            rig.generator().setNoiseCaveModeForTest(modeOverride);
        }
        Map<Long, ChunkTerrainPlanner.Plan> planMap = chunkPlanMap(rig.generator());
        List<ChunkParitySnapshot> snapshots = new ArrayList<>(BenchmarkWorkloads.SYNTHETIC_WORKLOAD.size());
        for (BenchmarkWorkloads.NamedChunk nc : BenchmarkWorkloads.SYNTHETIC_WORKLOAD) {
            ChunkPos pos = nc.pos();
            ProtoChunk chunk = newChunk(rig.biomeRegistry(), pos);
            rig.generator().fillFromNoise(null, null, null, chunk).join();
            ChunkTerrainPlanner.Plan plan = planMap.get(pos.toLong());
            assertNotNull(plan, "Missing plan in chunkPlans for " + nc.label());
            rig.generator().applyCarvers(null, BenchmarkWorkloads.AUDITED_SEED, null, null, null, chunk, GenerationStep.Carving.AIR);
            snapshots.add(ChunkParitySnapshot.capture(rig.biomeSource(), plan, chunk));
        }
        return snapshots;
    }

    private static void runBenchmarkPass(String label, Path dataset, List<BenchmarkWorkloads.NamedChunk> workload, boolean freshRig) throws Exception {
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(dataset);
        runWarmPass(label, rig, workload, false);
    }

    private static void runWarmPass(String label, BenchmarkWorkloads.GeneratorRig rig, List<BenchmarkWorkloads.NamedChunk> workload, boolean concurrentFill) throws Exception {
        ThreadMXBean threadMx = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        boolean allocSupported = threadMx.isThreadAllocatedMemorySupported();
        if (allocSupported && !threadMx.isThreadAllocatedMemoryEnabled()) {
            threadMx.setThreadAllocatedMemoryEnabled(true);
        }
        long allocBefore = allocSupported ? totalAllocatedBytes(threadMx) : -1L;
        long gcCountBefore = totalGcCount();
        long gcTimeBefore = totalGcTimeMs();
        long startNanos = System.nanoTime();

        long[] perChunkNanos = concurrentFill ? executeConcurrentFillBatch(rig, workload) : executeChunkBatch(rig, workload);

        long elapsedNanos = System.nanoTime() - startNanos;
        long allocAfter = allocSupported ? totalAllocatedBytes(threadMx) : -1L;
        long gcCountDelta = totalGcCount() - gcCountBefore;
        long gcTimeDelta = totalGcTimeMs() - gcTimeBefore;
        double totalMs = elapsedNanos / 1_000_000.0;
        double throughput = workload.size() / Math.max(1e-9, elapsedNanos / 1_000_000_000.0);
        long allocPerChunk = allocSupported ? Math.max(0L, allocAfter - allocBefore) / workload.size() : -1L;
        Arrays.sort(perChunkNanos);

        System.out.printf(Locale.ROOT,
            "[%s] chunks=%d totalMs=%.2f throughput=%.2f chunks/s chunkP50=%.2fms chunkP95=%.2fms chunkMax=%.2fms allocPerChunkKB=%.1f gcCount=%d gcTimeMs=%d%n",
            label,
            workload.size(),
            totalMs,
            throughput,
            percentileMs(perChunkNanos, 0.50),
            percentileMs(perChunkNanos, 0.95),
            perChunkNanos[perChunkNanos.length - 1] / 1_000_000.0,
            allocPerChunk / 1024.0,
            gcCountDelta,
            gcTimeDelta
        );
        System.out.println("  compact: " + rig.generator().dumpPerfSummary());
        System.out.println("  detail : " + rig.generator().dumpDetailedPerfSummary());
    }

    private static long[] executeChunkBatch(BenchmarkWorkloads.GeneratorRig rig, List<BenchmarkWorkloads.NamedChunk> workload) {
        long[] timings = new long[workload.size()];
        for (int i = 0; i < workload.size(); i++) {
            ChunkPos pos = workload.get(i).pos();
            ProtoChunk chunk = newChunk(rig.biomeRegistry(), pos);
            long t0 = System.nanoTime();
            int quartMinY = BenchmarkWorkloads.MIN_Y >> 2;
            int quartCountY = BenchmarkWorkloads.GEN_DEPTH >> 2;
            int qxBase = pos.getMinBlockX() >> 2;
            int qzBase = pos.getMinBlockZ() >> 2;
            for (int qyIdx = 0; qyIdx < quartCountY; qyIdx++) {
                int qy = quartMinY + qyIdx;
                for (int qz = 0; qz < 4; qz++) {
                    for (int qx = 0; qx < 4; qx++) {
                        rig.biomeSource().getNoiseBiome(qxBase + qx, qy, qzBase + qz, net.minecraft.world.level.biome.Climate.empty());
                    }
                }
            }
            rig.generator().fillFromNoise(null, null, null, chunk).join();
            rig.generator().applyCarvers(null, BenchmarkWorkloads.AUDITED_SEED, null, null, null, chunk, GenerationStep.Carving.AIR);
            timings[i] = System.nanoTime() - t0;
        }
        return timings;
    }

    private static long[] executeConcurrentFillBatch(BenchmarkWorkloads.GeneratorRig rig, List<BenchmarkWorkloads.NamedChunk> workload) {
        int n = workload.size();
        long[] timings = new long[n];
        @SuppressWarnings("unchecked")
        java.util.concurrent.CompletableFuture<net.minecraft.world.level.chunk.ChunkAccess>[] futures = new java.util.concurrent.CompletableFuture[n];
        ProtoChunk[] chunks = new ProtoChunk[n];
        long[] starts = new long[n];
        for (int i = 0; i < n; i++) {
            ChunkPos pos = workload.get(i).pos();
            chunks[i] = newChunk(rig.biomeRegistry(), pos);
            starts[i] = System.nanoTime();
            futures[i] = rig.generator().fillFromNoise(null, null, null, chunks[i]);
        }
        for (int i = 0; i < n; i++) {
            futures[i].join();
            rig.generator().applyCarvers(null, BenchmarkWorkloads.AUDITED_SEED, null, null, null, chunks[i], GenerationStep.Carving.AIR);
            timings[i] = System.nanoTime() - starts[i];
        }
        return timings;
    }

    private static long totalAllocatedBytes(ThreadMXBean threadMx) {
        long[] ids = threadMx.getAllThreadIds();
        long[] bytes = threadMx.getThreadAllocatedBytes(ids);
        long sum = 0L;
        for (long b : bytes) {
            if (b > 0L) sum += b;
        }
        return sum;
    }

    private static ProtoChunk newChunk(Registry<Biome> biomeRegistry, ChunkPos pos) {
        return new ProtoChunk(
            pos,
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(BenchmarkWorkloads.MIN_Y, BenchmarkWorkloads.GEN_DEPTH),
            biomeRegistry,
            (BlendingData) null
        );
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, ChunkTerrainPlanner.Plan> chunkPlanMap(UkGeoChunkGenerator generator) throws Exception {
        Field f = UkGeoChunkGenerator.class.getDeclaredField("chunkPlans");
        f.setAccessible(true);
        return (ConcurrentHashMap<Long, ChunkTerrainPlanner.Plan>) f.get(generator);
    }

    private static double percentileMs(long[] sortedNanos, double p) {
        int idx = Math.min(sortedNanos.length - 1, Math.max(0, (int) Math.ceil(p * sortedNanos.length) - 1));
        return sortedNanos[idx] / 1_000_000.0;
    }

    private static long totalGcCount() {
        long sum = 0L;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = gc.getCollectionCount();
            if (c > 0) sum += c;
        }
        return sum;
    }

    private static long totalGcTimeMs() {
        long sum = 0L;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long t = gc.getCollectionTime();
            if (t > 0) sum += t;
        }
        return sum;
    }
}
