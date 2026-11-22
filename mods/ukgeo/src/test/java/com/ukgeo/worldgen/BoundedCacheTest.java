package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BoundedCacheTest {
    @Test
    void clearEmptiesValuesAndFifo() {
        BoundedCache<String, Integer> cache = new BoundedCache<>(32);
        assertNull(cache.putIfAbsent("a", 1));
        assertEquals(1, cache.size());
        cache.clear();
        assertEquals(0, cache.size());
        assertNull(cache.get("a"));
    }

    @Test
    void fifoEvictsOldestWhenOverMax() {
        // maxEntries is floored at 16 in BoundedCache
        BoundedCache<Long, Boolean> cache = new BoundedCache<>(16);
        for (long i = 0; i < 20; i++) {
            assertNull(cache.putIfAbsent(i, Boolean.TRUE));
        }
        assertTrue(cache.size() <= 16, "size=" + cache.size());
        assertNull(cache.get(0L), "oldest key should be evicted");
        assertEquals(Boolean.TRUE, cache.get(19L));
        // Re-remembering an evicted empty origin must succeed (pregen soft-cap bug regression).
        assertNull(cache.putIfAbsent(0L, Boolean.TRUE));
        assertEquals(Boolean.TRUE, cache.get(0L));
    }
}
