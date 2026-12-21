package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class TileCacheLruTest {

    @Test
    void hotEntrySurvivesAStreamOfColdLoads() throws Exception {
        TileCache<Integer, Integer> cache = new TileCache<>(8);
        AtomicInteger hotLoads = new AtomicInteger();
        for (int cold = 1; cold <= 500; cold++) {
            cache.get(0, k -> {
                hotLoads.incrementAndGet();
                return k;
            });
            int c = cold;
            assertEquals(c, cache.get(c, k -> k));
            assertTrue(cache.snapshot().entries() <= 8, "cache grew past its limit");
        }
        assertEquals(1, hotLoads.get(), "the hot tile was evicted and reloaded");
        assertEquals(500 + 1 - 8, cache.snapshot().evictions());
    }

    @Test
    void evictsLeastRecentlyUsedFirst() throws Exception {
        TileCache<Integer, Integer> cache = new TileCache<>(3);
        cache.get(1, k -> k);
        cache.get(2, k -> k);
        cache.get(3, k -> k);
        cache.get(1, k -> k); // 1 is now newer than 2 and 3
        cache.get(4, k -> k); // evicts 2
        AtomicInteger reloads = new AtomicInteger();
        cache.get(1, k -> { reloads.incrementAndGet(); return k; });
        assertEquals(0, reloads.get(), "1 was used recently and must still be cached");
        cache.get(2, k -> { reloads.incrementAndGet(); return k; });
        assertEquals(1, reloads.get(), "2 was the least recently used and must have been evicted");
    }

    @Test
    void staysBoundedAndLoadsEachHotKeyOnceUnderConcurrency() throws Exception {
        TileCache<Integer, Integer> cache = new TileCache<>(64);
        ConcurrentHashMap<Integer, AtomicInteger> loads = new ConcurrentHashMap<>();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int t = 0; t < 8; t++) {
                int seed = t;
                pool.submit(() -> {
                    for (int i = 0; i < 20_000; i++) {
                        int key = (i % 8 == 0) ? 1000 + ((i * 31 + seed) % 5000) : (i % 7); // 7 hot keys, many cold keys
                        try {
                            cache.get(key, k -> {
                                loads.computeIfAbsent(k, x -> new AtomicInteger()).incrementAndGet();
                                return k;
                            });
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    }
                    return null;
                });
            }
            pool.shutdown();
            assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertTrue(cache.snapshot().entries() <= 64, "cache grew past its limit: " + cache.snapshot().entries());
        for (int hot = 0; hot < 7; hot++) {
            assertEquals(1, loads.get(hot).get(), "hot key " + hot + " was reloaded");
        }
    }
}
