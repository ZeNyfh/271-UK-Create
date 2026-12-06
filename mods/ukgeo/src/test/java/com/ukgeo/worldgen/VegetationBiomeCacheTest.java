package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VegetationBiomeCacheTest {
    @TempDir
    Path temp;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void p23ZeroAllocVoteMatchesLegacyVoteAcrossAllTieAndBoundaryCombinations() {
        int[] validCenters = {1, 2, 3, 4, 5, 11, 12, 255};
        int[] neighbors = {-1, 0, 1, 2, 4, 10, 12, 255, 256};
        for (int center : validCenters) {
            for (int n0 : neighbors) {
                for (int n1 : neighbors) {
                    for (int n2 : neighbors) {
                        for (int n3 : neighbors) {
                            int expected = UkGeoVegetationBiomeSource.legacyVoteSmoothedClass(center, n0, n1, n2, n3);
                            int actual = UkGeoVegetationBiomeSource.voteSmoothedClass(center, n0, n1, n2, n3);
                            assertEquals(expected, actual,
                                "Vote mismatch for (" + center + "," + n0 + "," + n1 + "," + n2 + "," + n3 + ")");
                        }
                    }
                }
            }
        }
        assertEquals(-1, UkGeoVegetationBiomeSource.voteSmoothedClass(-1, 4, 4, 4, 4));
        assertEquals(256, UkGeoVegetationBiomeSource.voteSmoothedClass(256, 4, 4, 4, 4));
    }

    @Test
    void p22CachedBiomeSourceMatchesUncachedOracleAcrossAll16SyntheticChunksAndBoundaries() throws Exception {
        Path dataset = BenchmarkWorkloads.buildSyntheticFullStackDataset(temp.resolve("p2_synth"));
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(dataset);
        UkGeoVegetationBiomeSource bs = rig.biomeSource();
        bs.resetPerfMetrics();
        Climate.Sampler sampler = Climate.empty();

        int quartMinY = BenchmarkWorkloads.MIN_Y >> 2; // -32 (y=-128)
        int quartCountY = BenchmarkWorkloads.GEN_DEPTH >> 2; // 192 (y=-128..636)

        for (BenchmarkWorkloads.NamedChunk nc : BenchmarkWorkloads.SYNTHETIC_WORKLOAD) {
            ChunkPos pos = nc.pos();
            int qxBase = pos.getMinBlockX() >> 2;
            int qzBase = pos.getMinBlockZ() >> 2;
            for (int qyIdx = 0; qyIdx < quartCountY; qyIdx++) {
                int qy = quartMinY + qyIdx;
                for (int qz = 0; qz < 4; qz++) {
                    for (int qx = 0; qx < 4; qx++) {
                        int gqx = qxBase + qx;
                        int gqz = qzBase + qz;
                        Holder<Biome> cached = bs.getNoiseBiome(gqx, qy, gqz, sampler);
                        Holder<Biome> oracle = bs.getNoiseBiomeUncached(gqx, qy, gqz);
                        assertEquals(oracle, cached,
                            "Biome mismatch in " + nc.label() + " at q=(" + gqx + "," + qy + "," + gqz + ")");
                    }
                }
            }
        }

        if (TileIoMetrics.ENABLED) {
            UkGeoVegetationBiomeSource.BiomeMetricsSnapshot snap = bs.perfSnapshot();
            assertEquals(16L * 3072L, snap.calls());
            assertEquals(256L, snap.xzCacheMisses(), "Each of 256 quart X/Z columns must compute at most once");
            assertEquals(16L * 3072L - 256L, snap.xzCacheHits());
            assertTrue(snap.woodlandSoftenCalls() <= 256L, "Softener must run at most once per column: " + snap.woodlandSoftenCalls());
        }
    }

    @Test
    void p24RandomOrderRepeatedEvictionAndConcurrentQueriesMatchUncachedAndIsolateInstances() throws Exception {
        Path datasetA = BenchmarkWorkloads.buildSyntheticFullStackDataset(temp.resolve("p2_ds_a"));
        BenchmarkWorkloads.GeneratorRig rigA = BenchmarkWorkloads.createRig(datasetA);
        UkGeoVegetationBiomeSource bsA = rigA.biomeSource();
        Climate.Sampler sampler = Climate.empty();

        // Build query list spanning:
        // - random Y around underground cutoffs (-32, 0, 2, 6, 10, 11, 12, 13, 159)
        // - columns 64 quarts apart ((0,0) and (64,0)) to force cache slot eviction (4096 = 64x64)
        // - rivers, woodland edges, mountains, sulfur, NODATA ocean
        int[] qys = {-32, -1, 0, 2, 6, 10, 11, 12, 13, 20, 159};
        List<int[]> queries = new ArrayList<>();
        for (BenchmarkWorkloads.NamedChunk nc : BenchmarkWorkloads.SYNTHETIC_WORKLOAD) {
            int qxBase = nc.pos().getMinBlockX() >> 2;
            int qzBase = nc.pos().getMinBlockZ() >> 2;
            for (int qy : qys) {
                for (int qz = 0; qz < 4; qz++) {
                    for (int qx = 0; qx < 4; qx++) {
                        queries.add(new int[] {qxBase + qx, qy, qzBase + qz});
                    }
                }
            }
        }
        // Add colliding coordinates modulo 64 quarts (same cache slot as chunk (0,2) -> qx+64)
        for (int qy : qys) {
            queries.add(new int[] {0, qy, 8});
            queries.add(new int[] {64, qy, 8});
            queries.add(new int[] {-64, qy, 8});
            queries.add(new int[] {0, qy, 72});
        }
        // Repeat each query twice and shuffle to simulate arbitrary non-monotonic callers
        List<int[]> shuffled = new ArrayList<>(queries.size() * 2);
        shuffled.addAll(queries);
        shuffled.addAll(queries);
        Collections.shuffle(shuffled, new Random(20261206L));

        for (int[] q : shuffled) {
            Holder<Biome> actual = bsA.getNoiseBiome(q[0], q[1], q[2], sampler);
            Holder<Biome> expected = bsA.getNoiseBiomeUncached(q[0], q[1], q[2]);
            assertEquals(expected, actual, "Random/eviction mismatch at q=(" + q[0] + "," + q[1] + "," + q[2] + ")");
        }

        // 8-thread concurrent access on fresh cleared cache
        bsA.clearXzCache();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Void>> tasks = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final int threadIdx = t;
                tasks.add(() -> {
                    Random rng = new Random(1000L + threadIdx);
                    List<int[]> local = new ArrayList<>(queries);
                    Collections.shuffle(local, rng);
                    for (int[] q : local) {
                        Holder<Biome> actual = bsA.getNoiseBiome(q[0], q[1], q[2], sampler);
                        Holder<Biome> expected = bsA.getNoiseBiomeUncached(q[0], q[1], q[2]);
                        assertEquals(expected, actual);
                    }
                    return null;
                });
            }
            for (Future<Void> f : pool.invokeAll(tasks)) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        // Second isolated BiomeSource instance backed by a dataset with different height/vegetation
        Path datasetB = createDistinctBiomeDataset(temp.resolve("p2_ds_b"));
        BenchmarkWorkloads.GeneratorRig rigB = BenchmarkWorkloads.createRig(datasetB);
        UkGeoVegetationBiomeSource bsB = rigB.biomeSource();
        Holder<Biome> oceanInA = bsA.getNoiseBiome(12 << 2, 20, -4 << 2, sampler); // offshore ocean in A
        Holder<Biome> urbanInB = bsB.getNoiseBiome(12 << 2, 20, -4 << 2, sampler); // high urban land at exact same qx,qz in B
        assertNotEquals(oceanInA, urbanInB, "Separate BiomeSource instances must not share cache entries");
        assertEquals(bsB.getNoiseBiomeUncached(12 << 2, 20, -4 << 2), urbanInB);
    }

    private static Path createDistinctBiomeDataset(Path root) throws Exception {
        Files.createDirectories(root.resolve("height"));
        Files.createDirectories(root.resolve("vegetation"));
        int tile = 128;
        int minX = 128;
        int minZ = -128;
        String manifest = """
            {
              "format": "uk-raster-tiles-v1",
              "tile_size": 128,
              "world": {
                "width": 128,
                "depth": 128,
                "padded_width": 128,
                "padded_depth": 128,
                "minecraft_min_x": %d,
                "minecraft_min_z": %d,
                "minecraft_max_x": %d,
                "minecraft_max_z": %d
              },
              "height": {
                "path": "height",
                "extension": ".r16",
                "sea_level_y": 64
              },
              "vegetation": {
                "path": "vegetation",
                "extension": ".u8",
                "cell_blocks": 4
              }
            }
            """.formatted(minX, minZ, minX + tile - 1, minZ + tile - 1);
        Files.writeString(root.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);

        ByteBuffer hBuf = ByteBuffer.allocate(tile * tile * 2).order(ByteOrder.LITTLE_ENDIAN);
        byte[] veg = new byte[tile * tile];
        for (int i = 0; i < tile * tile; i++) {
            hBuf.putShort((short) 500);
            veg[i] = (byte) 11; // urban
        }
        Files.write(root.resolve("height/000_000.r16"), hBuf.array());
        Files.write(root.resolve("vegetation/000_000.u8"), veg);
        return root;
    }
}
