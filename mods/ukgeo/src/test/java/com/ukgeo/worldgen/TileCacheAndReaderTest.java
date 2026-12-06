package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.Deflater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TileCacheAndReaderTest {
    @TempDir
    Path temp;

    @Test
    void coldPackedRegionReadsMatchPayloadsDefaultsAndCorruptChecks() throws Exception {
        int tileSize = 64;
        int regionTiles = 8;
        int bytesPerCell = 2;
        int tileBytes = tileSize * tileSize * bytesPerCell;
        int entryCount = regionTiles * regionTiles;
        Path regions = temp.resolve("height/regions");
        Files.createDirectories(regions);

        // Build 4 packed regions (000_000 .. 001_001) mixing compressed, raw, and default-0 tiles
        byte[][][] expected = new byte[4][entryCount][];
        for (int r = 0; r < 4; r++) {
            int rx = r & 1;
            int rz = (r >>> 1) & 1;
            Path regionFile = regions.resolve("%03d_%03d.r16rg".formatted(rx, rz));
            ByteArrayOutputStream payloadStream = new ByteArrayOutputStream();
            long[] offsets = new long[entryCount];
            int[] sizes = new int[entryCount];
            long baseOffset = 28L + (long) entryCount * 12L;
            for (int i = 0; i < entryCount; i++) {
                if ((i + r) % 3 == 0) {
                    // Sparse default tile
                    expected[r][i] = defaultI16Bytes(tileBytes, -32768);
                    continue;
                }
                byte[] raw = new byte[tileBytes];
                for (int b = 0; b < tileBytes; b++) {
                    raw[b] = (byte) ((i * 31 + b + r * 7) & 0xff);
                }
                expected[r][i] = raw;
                offsets[i] = baseOffset + payloadStream.size();
                if (i % 2 == 0) {
                    byte[] compressed = deflate(raw);
                    sizes[i] = compressed.length;
                    payloadStream.write(compressed);
                } else {
                    sizes[i] = raw.length;
                    payloadStream.write(raw);
                }
            }
            byte[] allPayloads = payloadStream.toByteArray();
            ByteBuffer out = ByteBuffer.allocate((int) baseOffset + allPayloads.length).order(ByteOrder.LITTLE_ENDIAN);
            out.put((byte) 'U').put((byte) 'K').put((byte) 'R').put((byte) 'G');
            out.putInt(1);
            out.putInt(tileSize);
            out.putInt(regionTiles);
            out.putInt(tileBytes);
            out.putInt(-32768);
            out.putInt(entryCount);
            for (int i = 0; i < entryCount; i++) {
                out.putLong(offsets[i]);
                out.putInt(sizes[i]);
            }
            out.put(allPayloads);
            Files.write(regionFile, out.array());
        }

        TileManifest.LayerStorage storage = new TileManifest.LayerStorage(
            "height", ".r16", "regions", "height/regions", ".r16rg", regionTiles, -32768
        );

        // Warmup + 3 timed cold-region sweeps over 4 * 64 = 256 packed tiles (simulating cold TileCache)
        for (int pass = 0; pass < 4; pass++) {
            long t0 = System.nanoTime();
            for (int rz = 0; rz < 2; rz++) {
                for (int rx = 0; rx < 2; rx++) {
                    int r = rz * 2 + rx;
                    for (int lz = 0; lz < regionTiles; lz++) {
                        for (int lx = 0; lx < regionTiles; lx++) {
                            int idx = lz * regionTiles + lx;
                            byte[] got = PackedRegionTileReader.readTile(
                                temp, storage, tileSize, rx * regionTiles + lx, rz * regionTiles + lz, bytesPerCell, -32768
                            );
                            if (pass == 0) {
                                assertArrayEquals(expected[r][idx], got, "Mismatch region " + r + " idx " + idx);
                            }
                        }
                    }
                }
            }
            long dtMs = (System.nanoTime() - t0) / 1_000_000L;
            if (Boolean.getBoolean("ukgeo.testShowStdout")) {
                System.out.println("PackedRegion pass=" + pass + " tiles=256 elapsedMs=" + dtMs);
            }
        }

        // Concurrent 8-thread reads across all 256 packed tiles
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final int tid = t;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 128; i++) {
                        int r = (tid + i) & 3;
                        int rx = r & 1;
                        int rz = (r >>> 1) & 1;
                        int idx = (i * 17 + tid) % entryCount;
                        int lx = idx % regionTiles;
                        int lz = idx / regionTiles;
                        byte[] got = PackedRegionTileReader.readTile(
                            temp, storage, tileSize, rx * regionTiles + lx, rz * regionTiles + lz, bytesPerCell, -32768
                        );
                        assertArrayEquals(expected[r][idx], got);
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        // Corrupt header and dynamic file modification invalidation checks
        Path badRegion = regions.resolve("000_000.r16rg");
        byte[] oldBytes = Files.readAllBytes(badRegion);
        byte[] newBytes = new byte[tileBytes];
        ByteBuffer updated = ByteBuffer.allocate(28 + entryCount * 12 + tileBytes).order(ByteOrder.LITTLE_ENDIAN);
        updated.put((byte) 'U').put((byte) 'K').put((byte) 'R').put((byte) 'G');
        updated.putInt(1).putInt(tileSize).putInt(regionTiles).putInt(tileBytes).putInt(99).putInt(entryCount);
        for (int i = 0; i < entryCount; i++) {
            updated.putLong(0L).putInt(0);
        }
        updated.put(newBytes);
        Files.write(badRegion, updated.array());
        byte[] updatedDefault = PackedRegionTileReader.readTile(temp, storage, tileSize, 0, 0, bytesPerCell, -32768);
        assertArrayEquals(defaultI16Bytes(tileBytes, 99), updatedDefault);

        Files.write(badRegion, new byte[] {'B', 'A', 'D', '!'});
        assertThrows(IOException.class, () ->
            PackedRegionTileReader.readTile(temp, storage, tileSize, 0, 0, bytesPerCell, -32768));
        Files.write(badRegion, oldBytes);
    }

    private static byte[] deflate(byte[] raw) {
        Deflater def = new Deflater(6);
        def.setInput(raw);
        def.finish();
        byte[] buf = new byte[raw.length + 64];
        int len = def.deflate(buf);
        def.end();
        byte[] out = new byte[len];
        System.arraycopy(buf, 0, out, 0, len);
        return out;
    }

    private static byte[] defaultI16Bytes(int tileBytes, int value) {
        byte[] out = new byte[tileBytes];
        byte lo = (byte) (value & 0xff);
        byte hi = (byte) ((value >>> 8) & 0xff);
        for (int i = 0; i < tileBytes; i += 2) {
            out[i] = lo;
            out[i + 1] = hi;
        }
        return out;
    }

    @Test
    void tileCacheDoubleCheckPreventsDuplicateLoadAfterInFlightCleanupAndTruncatedTocMatchesContract() throws Exception {
        TileCache<String, byte[]> cache = new TileCache<>(16);
        AtomicInteger loads = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            Future<byte[]> f1 = pool.submit(() -> cache.get("k1", k -> {
                entered.countDown();
                try {
                    proceed.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                loads.incrementAndGet();
                return new byte[] {1, 2, 3};
            }));
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            // 7 concurrent waiters hit inFlightLoads
            List<Future<byte[]>> waiters = new ArrayList<>();
            for (int i = 0; i < 7; i++) {
                waiters.add(pool.submit(() -> cache.get("k1", k -> {
                    loads.incrementAndGet();
                    return new byte[] {9};
                })));
            }
            proceed.countDown();
            assertArrayEquals(new byte[] {1, 2, 3}, f1.get(5, TimeUnit.SECONDS));
            for (Future<byte[]> w : waiters) {
                assertArrayEquals(new byte[] {1, 2, 3}, w.get(5, TimeUnit.SECONDS));
            }
            assertEquals(1, loads.get());
            assertEquals(1L, cache.snapshot().loadsStarted());
        } finally {
            pool.shutdownNow();
        }

        // Truncated TOC test: header declares entryCount=4, file only holds 2 entries
        Path truncDir = temp.resolve("trunc/regions");
        Files.createDirectories(truncDir);
        Path truncFile = truncDir.resolve("000_000.u8rg");
        int tileSize = 2;
        int tileBytes = 4;
        ByteBuffer buf = ByteBuffer.allocate(28 + 2 * 12 + tileBytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) 'U').put((byte) 'K').put((byte) 'R').put((byte) 'G');
        buf.putInt(1).putInt(tileSize).putInt(2).putInt(tileBytes).putInt(42).putInt(4);
        buf.putLong(28 + 2 * 12).putInt(tileBytes); // index 0 valid raw
        buf.putLong(0L).putInt(0);                   // index 1 default (42)
        buf.put(new byte[] {5, 6, 7, 8});
        Files.write(truncFile, buf.array());
        TileManifest.LayerStorage truncStorage = new TileManifest.LayerStorage(
            "trunc", ".u8", "regions", "trunc/regions", ".u8rg", 2, 0
        );
        assertArrayEquals(new byte[] {5, 6, 7, 8}, PackedRegionTileReader.readTile(temp, truncStorage, tileSize, 0, 0, 1, 0));
        assertArrayEquals(new byte[] {42, 42, 42, 42}, PackedRegionTileReader.readTile(temp, truncStorage, tileSize, 1, 0, 1, 0));
        // Missing region returns same shared default instance across repeated calls
        byte[] d1 = PackedRegionTileReader.readTile(temp, truncStorage, tileSize, 8, 8, 1, 77);
        byte[] d2 = PackedRegionTileReader.readTile(temp, truncStorage, tileSize, 16, 16, 1, 77);
        assertArrayEquals(new byte[] {77, 77, 77, 77}, d1);
        assertEquals(d1, d2);
        // Truncated entry index 2 (< entryCount=4, >= availableEntries=2) must throw IOException
        assertThrows(IOException.class, () -> PackedRegionTileReader.readTile(temp, truncStorage, tileSize, 0, 1, 1, 0));
    }
}
