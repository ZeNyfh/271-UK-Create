package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.serialization.Codec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import net.minecraft.SharedConstants;
import net.neoforged.fml.loading.LoadingModList;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import com.mojang.serialization.Lifecycle;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PerfInstrumentationTest {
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
    void lifecycleMetricsTrackQueueStagesPercentilesAndReset() {
        ChunkLifecycleMetrics metrics = new ChunkLifecycleMetrics();
        ChunkPos pos = new ChunkPos(3, -4);
        long key = pos.toLong();
        long t0 = 1_000_000_000L;

        metrics.recordPrefetchTicket(pos, t0);
        metrics.recordStageStart(pos, ChunkLifecycleMetrics.Stage.STRUCTURE_STARTS, t0 + 100_000L);
        metrics.recordStageEnd(pos, ChunkLifecycleMetrics.Stage.STRUCTURE_STARTS, t0 + 100_000L, t0 + 400_000L, true);
        metrics.recordStageStart(pos, ChunkLifecycleMetrics.Stage.BIOMES, t0 + 500_000L);
        metrics.recordStageEnd(pos, ChunkLifecycleMetrics.Stage.BIOMES, t0 + 500_000L, t0 + 1_200_000L, true);

        metrics.recordPlanSubmitted(key, t0 + 2_000_000L);
        metrics.sampleQueueState(t0 + 2_600_000L);
        assertEquals(1L, metrics.planSubmitted.sum());
        assertEquals(1, metrics.queuedSubmitNanos.size());

        metrics.recordPlanStarted(key, t0 + 3_000_000L);
        assertEquals(0, metrics.queuedSubmitNanos.size());
        assertEquals(1, metrics.activePlanWorkers.get());

        metrics.recordPlanFinished(key, true, false, 250_000L);
        assertEquals(0, metrics.activePlanWorkers.get());
        assertEquals(1L, metrics.planCompleted.sum());
        assertEquals(250_000L, metrics.planBlockedWaitNanos.sum());

        metrics.recordFill(pos, 5_000_000L, 100_000L, 1_000_000L, 2_000_000L, 300_000L, 1_500_000L, 1);
        metrics.recordStageEnd(pos, ChunkLifecycleMetrics.Stage.NOISE, t0 + 1_500_000L, t0 + 6_500_000L, true);
        metrics.recordInstantStage(pos, ChunkLifecycleMetrics.Stage.FULL, t0 + 12_000_000L);
        metrics.recordInstantStage(pos, ChunkLifecycleMetrics.Stage.PACKET_QUEUED, t0 + 13_000_000L);
        metrics.recordInstantStage(pos, ChunkLifecycleMetrics.Stage.PACKET_SENT, t0 + 14_000_000L);

        // Pre-start cancel should increment planCancelled without decrementing activePlanWorkers below zero.
        ChunkPos cancelledPos = new ChunkPos(4, -4);
        metrics.recordPlanSubmitted(cancelledPos.toLong(), t0 + 15_000_000L);
        metrics.recordPlanCancelledBeforeStart(cancelledPos.toLong());
        assertEquals(0, metrics.activePlanWorkers.get());
        assertEquals(1L, metrics.planCancelled.sum());

        var tpe = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            assertTrue(ChunkLifecycleMetrics.describeExecutor(tpe, true, true).contains("ThreadPoolExecutor("));
        } finally {
            tpe.shutdownNow();
        }
        var fjp = new java.util.concurrent.ForkJoinPool(2);
        try {
            assertEquals("ForkJoinPool", ChunkLifecycleMetrics.describeExecutor(fjp, true, true));
        } finally {
            fjp.shutdownNow();
        }
        assertEquals("ForkJoinPool/Util.backgroundExecutor", ChunkLifecycleMetrics.describeExecutor(null, true, false));
        assertEquals("sync", ChunkLifecycleMetrics.describeExecutor(null, false, false));

        String compact = metrics.dumpCompact(10, 1000, null, "sync", null, false, false, false, true);
        assertTrue(compact.contains("submitted=2"));
        assertTrue(compact.contains("planDone=1"));
        assertTrue(compact.contains("planCancelled=1"));
        assertTrue(compact.contains("p50Fill="));
        assertTrue(compact.contains("p95Fill="));
        assertTrue(compact.contains("p99Fill="));
        assertTrue(compact.contains("fullPromoted=1"));

        String lifecycle = metrics.dumpLifecycle();
        assertTrue(lifecycle.contains("clientAck=not_observed_server_side"));
        assertTrue(lifecycle.contains("STRUCTURE_STARTS={count=1"));
        assertTrue(lifecycle.contains("reqToFull={count=1"));
        assertTrue(lifecycle.contains("reqToPacketSent={count=1"));
        assertTrue(lifecycle.contains("prefetchToFull={count=1"));

        metrics.reset();
        assertEquals(0L, metrics.planSubmitted.sum());
        assertEquals(0L, metrics.chunksFilled.sum());
        assertEquals(0L, metrics.stages.get(ChunkLifecycleMetrics.Stage.FULL).count.sum());
    }

    @Test
    void tileCacheAndLakeSurfaceWaitScopesMeasureContention() throws Exception {
        TileCache<Integer, String> cache = new TileCache<>(8);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var f1 = pool.submit(() -> cache.get(1, key -> {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("timeout");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return "tile-1";
            }));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var f2 = pool.submit(() -> {
                TileCache.beginWaitScope();
                try {
                    String value = cache.get(1, k -> "unexpected");
                    long waited = TileCache.endWaitScope();
                    assertEquals("tile-1", value);
                    return waited;
                } catch (Throwable t) {
                    TileCache.endWaitScope();
                    throw new RuntimeException(t);
                }
            });
            Thread.sleep(30);
            release.countDown();
            assertEquals("tile-1", f1.get(5, TimeUnit.SECONDS));
            long waitedNanos = f2.get(5, TimeUnit.SECONDS);
            assertTrue(waitedNanos > 0L, "contended waiter should record non-zero wait scope nanos");
        }
        TileCache.Snapshot snap = cache.snapshot();
        assertEquals(1L, snap.loadsStarted());
        assertEquals(1L, snap.inFlightWaits());
        assertTrue(snap.inFlightWaitNanos() > 0L);
        assertEquals(2L, snap.misses());
        cache.resetStats();
        assertEquals(0L, cache.snapshot().misses());

        // LakeSurface lock wait instrumentation
        CountDownLatch lakeEntered = new CountDownLatch(1);
        CountDownLatch lakeRelease = new CountDownLatch(1);
        LakeSurface lake = new LakeSurface(0, 0, 1, 16, 16, (x, z) -> {
            if (x == 2 && z == 2) {
                lakeEntered.countDown();
                try {
                    lakeRelease.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return 70;
            }
            return LakeSurface.NODATA;
        });
        try (var pool = Executors.newFixedThreadPool(2)) {
            var l1 = pool.submit(() -> lake.waterY(2, 2));
            assertTrue(lakeEntered.await(5, TimeUnit.SECONDS));
            var l2 = pool.submit(() -> {
                TileCache.beginWaitScope();
                int y = lake.waterY(2, 2);
                long w = TileCache.endWaitScope();
                assertEquals(70, y);
                return w;
            });
            Thread.sleep(30);
            lakeRelease.countDown();
            assertEquals(70, l1.get(5, TimeUnit.SECONDS));
            long lakeWait = l2.get(5, TimeUnit.SECONDS);
            if (TileIoMetrics.ENABLED) {
                assertTrue(lakeWait > 0L, "contended LakeSurface resolve should propagate lock wait");
            } else {
                assertEquals(0L, lakeWait);
            }
        }
        LakeSurface.MetricsSnapshot ls = lake.metricsSnapshot();
        if (TileIoMetrics.ENABLED) {
            assertTrue(ls.planeResolves() >= 1L);
            assertTrue(ls.planeLockWaitNanos() > 0L);
        } else {
            assertEquals(0L, ls.planeResolves());
            assertEquals(0L, ls.planeLockWaitNanos());
        }
        lake.resetMetrics();
        assertEquals(0L, lake.metricsSnapshot().planeResolves());
    }

    @Test
    void syntheticGeneratorAndBiomeSourcePopulateDetailedTelemetry() throws Exception {
        TileIoMetrics.reset();
        Path dataDir = createSyntheticDataset(temp.resolve("uk_data"));
        Holder<Biome> dummyBiome = dummyBiomeHolder();
        UkGeoVegetationBiomeSource biomeSource = new UkGeoVegetationBiomeSource(
            dummyBiome, dummyBiome, dummyBiome, dummyBiome, dummyBiome, dummyBiome, dummyBiome,
            dummyBiome, dummyBiome, dummyBiome, dummyBiome, dummyBiome, dummyBiome, dummyBiome,
            dummyBiome, Optional.empty(), dataDir
        );
        UkGeoChunkGenerator generator = new UkGeoChunkGenerator(
            biomeSource,
            Optional.empty(),
            64,
            1.0,
            0.0,
            120.0,
            1.0,
            300.0,
            900.0,
            0,
            52,
            0,
            2,
            -64,
            384,
            72,
            dataDir
        );

        // Exercise biome telemetry across land, woodland, river, ocean.
        Climate.Sampler sampler = Climate.empty();
        for (int z = 0; z < 4; z++) {
            for (int x = 0; x < 4; x++) {
                biomeSource.getNoiseBiome(x, 16, z, sampler);
            }
        }
        UkGeoVegetationBiomeSource.BiomeMetricsSnapshot bs = biomeSource.perfSnapshot();
        if (TileIoMetrics.ENABLED) {
            assertEquals(16L, bs.calls());
            assertTrue(bs.riverCalls() > 0L || bs.surfaceClassCalls() > 0L);
        } else {
            assertEquals(0L, bs.calls());
        }

        MappedRegistry<Biome> biomeRegistry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        Registry.register(biomeRegistry, ResourceKey.create(Registries.BIOME, ResourceLocation.withDefaultNamespace("plains")), dummyBiome.value());
        biomeRegistry.freeze();
        ProtoChunk chunk = new ProtoChunk(
            new ChunkPos(0, 0),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-64, 384),
            biomeRegistry,
            (BlendingData) null
        );
        UkGeoChunkGenerator.RuntimeData runtime = invokeRuntimeData(generator);
        assertNotNull(runtime);

        long t0 = System.nanoTime();
        generator.perf.recordStageStart(chunk.getPos(), ChunkLifecycleMetrics.Stage.NOISE, t0);
        ChunkTerrainPlanner.Plan plan = ChunkTerrainPlanner.compute(generator, runtime, chunk);
        ChunkTerrainPlanner.apply(plan, chunk, ChunkTerrainPlanner.CaveMask.none());
        generator.perf.recordFill(chunk.getPos(), System.nanoTime() - t0, 1_000L, 2_000L, 3_000L, 500L, 4_000L, 0);
        generator.perf.recordStageEnd(chunk.getPos(), ChunkLifecycleMetrics.Stage.NOISE, t0, System.nanoTime(), true);
        generator.applyCarvers(null, 12345L, null, null, null, chunk, net.minecraft.world.level.levelgen.GenerationStep.Carving.AIR);

        String compact = generator.dumpPerfSummary();
        String lifecycle = generator.dumpLifecycleSummary();
        String detail = generator.dumpDetailedPerfSummary();

        assertTrue(compact.contains("filled=1"), compact);
        assertTrue(compact.contains("avgHeightWin="), compact);
        assertTrue(lifecycle.contains("NOISE={count=1"), lifecycle);
        assertTrue(lifecycle.contains("CARVERS={count=1"), lifecycle);
        if (TileIoMetrics.ENABLED) {
            assertTrue(detail.contains("riverIndex={req=0,built=0,nonEmpty=0,skipped=1"), detail);
            assertTrue(detail.contains("riverLookup={finiteHits="), detail);
            assertTrue(detail.contains("caves={chunks=1"), detail);
            assertTrue(detail.contains("biomes={calls=16"), detail);
            assertTrue(detail.contains("tileIo={packedReads="), detail);
        } else {
            assertTrue(detail.contains("riverIndex={req=0"), detail);
            assertTrue(detail.contains("biomes={calls=0"), detail);
            assertTrue(detail.contains("tileIo={packedReads=0"), detail);
        }
        assertTrue(detail.contains("tileCaches={height={sz="), detail);

        assertTrue(compact.contains("p50NoiseCave="), compact);
        assertTrue(compact.contains("p95NoiseCave="), compact);
        if (TileIoMetrics.ENABLED) {
            assertTrue(detail.contains("carvedAir="), detail);
            assertTrue(detail.contains("aquiferDec="), detail);
        }

        generator.resetPerfMetrics();
        assertEquals(0L, generator.perf.chunksFilled.sum());
        assertEquals(0L, biomeSource.perfSnapshot().calls());
        assertEquals(0L, TileIoMetrics.snapshot().looseReads());

        // Verify NoiseCaveMode parsing & per-instance override
        assertEquals(UkGeoChunkGenerator.NoiseCaveMode.VANILLA,
            UkGeoChunkGenerator.NoiseCaveMode.resolve("vanilla", false, UkGeoChunkGenerator.NoiseCaveMode.LEGACY));
        assertEquals(UkGeoChunkGenerator.NoiseCaveMode.LEGACY,
            UkGeoChunkGenerator.NoiseCaveMode.resolve("LEGACY", true, UkGeoChunkGenerator.NoiseCaveMode.VANILLA));
        assertEquals(UkGeoChunkGenerator.NoiseCaveMode.BOTH,
            UkGeoChunkGenerator.NoiseCaveMode.resolve("both", false, UkGeoChunkGenerator.NoiseCaveMode.VANILLA));
        assertEquals(UkGeoChunkGenerator.NoiseCaveMode.OFF,
            UkGeoChunkGenerator.NoiseCaveMode.resolve("off", false, UkGeoChunkGenerator.NoiseCaveMode.VANILLA));
        assertEquals(UkGeoChunkGenerator.NoiseCaveMode.OFF,
            UkGeoChunkGenerator.NoiseCaveMode.resolve(null, true, UkGeoChunkGenerator.NoiseCaveMode.VANILLA));
        assertEquals(UkGeoChunkGenerator.NoiseCaveMode.VANILLA,
            UkGeoChunkGenerator.NoiseCaveMode.resolve("", false, UkGeoChunkGenerator.NoiseCaveMode.VANILLA));
        assertThrows(IllegalArgumentException.class, () ->
            UkGeoChunkGenerator.NoiseCaveMode.resolve("bogus_mode", false, UkGeoChunkGenerator.NoiseCaveMode.VANILLA));

        generator.setNoiseCaveModeForTest(UkGeoChunkGenerator.NoiseCaveMode.OFF);
        ProtoChunk offChunk = new ProtoChunk(
            new ChunkPos(0, 0),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-64, 384),
            biomeRegistry,
            (BlendingData) null
        );
        ChunkTerrainPlanner.apply(plan, offChunk, ChunkTerrainPlanner.CaveMask.none());
        generator.applyCarvers(null, 12345L, null, null, null, offChunk, net.minecraft.world.level.levelgen.GenerationStep.Carving.AIR);
        assertEquals(0L, generator.perf.noiseCaveChunks.sum(), "NoiseCaveMode.OFF must skip UKGeo noise caves");
    }

    private static UkGeoChunkGenerator.RuntimeData invokeRuntimeData(UkGeoChunkGenerator generator) throws Exception {
        var m = UkGeoChunkGenerator.class.getDeclaredMethod("data");
        m.setAccessible(true);
        return (UkGeoChunkGenerator.RuntimeData) m.invoke(generator);
    }

    private static Holder<Biome> dummyBiomeHolder() {
        Biome biome = new Biome.BiomeBuilder()
            .hasPrecipitation(true)
            .temperature(0.5f)
            .downfall(0.5f)
            .specialEffects(new BiomeSpecialEffects.Builder()
                .waterColor(0x3F76E4)
                .waterFogColor(0x050533)
                .fogColor(0xC0D8FF)
                .skyColor(0x78A7FF)
                .build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY)
            .generationSettings(BiomeGenerationSettings.EMPTY)
            .build();
        return Holder.direct(biome);
    }

    private static Path createSyntheticDataset(Path root) throws IOException {
        Files.createDirectories(root.resolve("height"));
        Files.createDirectories(root.resolve("vegetation"));
        Files.createDirectories(root.resolve("biome_regions"));
        Files.createDirectories(root.resolve("surface_geology"));
        Files.createDirectories(root.resolve("water/rivers"));
        Files.createDirectories(root.resolve("water/river_order"));
        Files.createDirectories(root.resolve("water/river_half_width"));
        Files.createDirectories(root.resolve("water/river_distance"));
        Files.createDirectories(root.resolve("water/river_nearest_half_width"));
        Files.createDirectories(root.resolve("water/river_reach_id"));
        Files.createDirectories(root.resolve("water/river_station_id"));
        Files.createDirectories(root.resolve("water/river_water_y"));
        Files.createDirectories(root.resolve("water/river_flow_azimuth"));

        String manifest = """
            {
              "format": "uk-raster-tiles-v1",
              "tile_size": 16,
              "world": {
                "width": 16,
                "depth": 16,
                "padded_width": 16,
                "padded_depth": 16,
                "minecraft_min_x": 0,
                "minecraft_min_z": 0,
                "minecraft_max_x": 15,
                "minecraft_max_z": 15
              },
              "height": { "path": "height", "extension": ".r16", "sea_level_y": 64 },
              "vegetation": { "path": "vegetation", "extension": ".u8", "cell_blocks": 1 },
              "biome_regions": { "path": "biome_regions", "extension": ".u8", "cell_blocks": 1 },
              "surface_geology": { "path": "surface_geology", "extension": ".u8" },
              "rivers": {
                "path": "water/rivers",
                "extension": ".u8",
                "order_path": "water/river_order",
                "half_width_path": "water/river_half_width",
                "distance_path": "water/river_distance",
                "nearest_half_width_path": "water/river_nearest_half_width",
                "max_half_width": 2,
                "station_schema_version": 1,
                "reach_id_path": "water/river_reach_id",
                "station_id_path": "water/river_station_id",
                "water_y_path": "water/river_water_y",
                "flow_azimuth_path": "water/river_flow_azimuth"
              }
            }
            """;
        Files.writeString(root.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);

        int cells = 16 * 16;
        short[] heights = new short[cells];
        byte[] veg = new byte[cells];
        byte[] surface = new byte[cells];
        byte[] rivers = new byte[cells];
        byte[] riverOrder = new byte[cells];
        byte[] riverHw = new byte[cells];
        byte[] riverDist = new byte[cells];
        byte[] riverNearHw = new byte[cells];
        int[] reachId = new int[cells];
        short[] stationId = new short[cells];
        short[] waterY = new short[cells];
        byte[] azimuth = new byte[cells];

        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int idx = z * 16 + x;
                heights[idx] = (short) 180; // +18.0m => ~y=82
                veg[idx] = (byte) (x < 6 ? 1 : 5); // woodland & grassland
                surface[idx] = 0;
                if (x == 10) {
                    rivers[idx] = 1;
                    riverOrder[idx] = 2;
                    riverHw[idx] = 1;
                    riverDist[idx] = 0;
                    riverNearHw[idx] = 1;
                } else {
                    int dist = Math.abs(x - 10);
                    riverDist[idx] = (byte) Math.min(255, dist * 2);
                    riverNearHw[idx] = 1;
                }
                if (Math.abs(x - 10) <= 3) {
                    reachId[idx] = 1;
                    stationId[idx] = 1;
                    waterY[idx] = 80;
                    azimuth[idx] = 1;
                } else {
                    waterY[idx] = (short) RiverStationColumn.WATER_NODATA;
                }
            }
        }

        writeR16(root.resolve("height/000_000.r16"), heights);
        writeU8(root.resolve("vegetation/000_000.u8"), veg);
        writeU8(root.resolve("biome_regions/000_000.u8"), veg);
        writeU8(root.resolve("surface_geology/000_000.u8"), surface);
        writeU8(root.resolve("water/rivers/000_000.u8"), rivers);
        writeU8(root.resolve("water/river_order/000_000.u8"), riverOrder);
        writeU8(root.resolve("water/river_half_width/000_000.u8"), riverHw);
        writeU8(root.resolve("water/river_distance/000_000.u8"), riverDist);
        writeU8(root.resolve("water/river_nearest_half_width/000_000.u8"), riverNearHw);
        writeU32(root.resolve("water/river_reach_id/000_000.u32"), reachId);
        writeU16(root.resolve("water/river_station_id/000_000.u16"), stationId);
        writeR16(root.resolve("water/river_water_y/000_000.r16"), waterY);
        writeU8(root.resolve("water/river_flow_azimuth/000_000.u8"), azimuth);
        return root;
    }

    private static void writeU8(Path path, byte[] data) throws IOException {
        Files.write(path, data);
    }

    private static void writeR16(Path path, short[] data) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(data.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (short v : data) buf.putShort(v);
        Files.write(path, buf.array());
    }

    private static void writeU16(Path path, short[] data) throws IOException {
        writeR16(path, data);
    }

    private static void writeU32(Path path, int[] data) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(data.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int v : data) buf.putInt(v);
        Files.write(path, buf.array());
    }
}
