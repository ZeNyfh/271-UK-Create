package com.ukgeo.worldgen;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Bounded tile cache that evicts the least recently used entries.
 *
 * <p>Hits stay lock-free: each entry carries a "last used" stamp read from a per-cache clock that only
 * advances when a tile is loaded, so a hit is one volatile read plus, at most, one volatile write. Recency is
 * therefore tracked at load granularity ("used since the Nth load"), which is enough to keep the working set
 * resident. Eviction scans the map under a lock, which is cheap next to the tile load that triggered it.
 * (The previous version removed keys in hash order, which evicted hot tiles and made long pregen runs
 * reload the same tiles over and over.)
 */
public final class TileCache<K, V> {
    private static final boolean DEBUG_TILE_CACHE = Boolean.getBoolean("ukgeo.debugTileCache");
    private static final long SLOW_TILE_LOAD_WARN_MS = Long.getLong("ukgeo.slowTileLoadWarnMs", 100L);
    private static final long TILE_CACHE_LOG_INTERVAL = Long.getLong("ukgeo.tileCacheLogInterval", 4096L);
    private final int maxEntries;
    private final ConcurrentHashMap<K, Entry<V>> cache;
    private final AtomicLong clock = new AtomicLong();
    private final ReentrantLock evictLock = new ReentrantLock();
    private final ConcurrentHashMap<K, CompletableFuture<V>> inFlightLoads = new ConcurrentHashMap<>();
    private final LongAdder hits = new LongAdder();
    private final LongAdder doubleCheckHits = new LongAdder();
    private final LongAdder misses = new LongAdder();
    private final LongAdder loadsStarted = new LongAdder();
    private final LongAdder inFlightWaits = new LongAdder();
    private final LongAdder inFlightWaitNanos = new LongAdder();
    private final LongAdder loadNanos = new LongAdder();
    private final LongAdder evictions = new LongAdder();

    private static final ThreadLocal<long[]> SCOPED_WAIT_NANOS = new ThreadLocal<>();

    static void beginWaitScope() {
        long[] acc = SCOPED_WAIT_NANOS.get();
        if (acc == null) {
            SCOPED_WAIT_NANOS.set(new long[1]);
        } else {
            acc[0] = 0L;
        }
    }

    static long endWaitScope() {
        long[] acc = SCOPED_WAIT_NANOS.get();
        if (acc == null) {
            return 0L;
        }
        long waited = acc[0];
        SCOPED_WAIT_NANOS.remove();
        return waited;
    }

    static void recordScopedWait(long nanos) {
        if (nanos <= 0L) {
            return;
        }
        long[] acc = SCOPED_WAIT_NANOS.get();
        if (acc != null) {
            acc[0] += nanos;
        }
    }

    public TileCache(int maxEntries) {
        this.maxEntries = maxEntries;
        this.cache = new ConcurrentHashMap<>(16);
    }

    public V get(K key, ThrowingLoader<K, V> loader) throws IOException {
        Entry<V> entry = cache.get(key);
        if (entry != null) {
            touch(entry);
            hits.increment();
            maybeLogStats();
            return entry.value;
        }
        misses.increment();
        maybeLogStats();

        CompletableFuture<V> loadFuture = new CompletableFuture<>();
        CompletableFuture<V> existingFuture = inFlightLoads.putIfAbsent(key, loadFuture);
        if (existingFuture != null) {
            inFlightWaits.increment();
            return awaitLoad(key, existingFuture);
        }

        try {
            Entry<V> alreadyCached = cache.get(key);
            if (alreadyCached != null) {
                touch(alreadyCached);
                doubleCheckHits.increment();
                loadFuture.complete(alreadyCached.value);
                return alreadyCached.value;
            }
            loadsStarted.increment();
            long startNanos = System.nanoTime();
            V loaded = loader.load(key);
            long elapsedNanos = Math.max(0L, System.nanoTime() - startNanos);
            loadNanos.add(elapsedNanos);
            long elapsedMs = elapsedNanos / 1_000_000L;
            if (DEBUG_TILE_CACHE && elapsedMs >= SLOW_TILE_LOAD_WARN_MS) {
                UkGeoMod.LOGGER.warn("UKGeo tile cache slow load key={} elapsed={}ms threshold={}ms", key, elapsedMs, SLOW_TILE_LOAD_WARN_MS);
            }
            Entry<V> existing = cache.putIfAbsent(key, new Entry<>(loaded, clock.incrementAndGet()));
            if (existing != null) {
                touch(existing);
                loadFuture.complete(existing.value);
                return existing.value;
            }
            maybeEvict();
            loadFuture.complete(loaded);
            return loaded;
        } catch (IOException | RuntimeException ex) {
            loadFuture.completeExceptionally(ex);
            throw ex;
        } finally {
            inFlightLoads.remove(key, loadFuture);
        }
    }

    private void touch(Entry<V> entry) {
        long now = clock.get();
        if (entry.lastUsed != now) {
            entry.lastUsed = now;
        }
    }

    private void maybeEvict() {
        if (cache.size() <= maxEntries) {
            return;
        }
        evictLock.lock();
        try {
            int excess = cache.size() - maxEntries;
            if (excess <= 0) {
                return;
            }
            if (excess == 1) {
                K oldestKey = null;
                Entry<V> oldest = null;
                for (var e : cache.entrySet()) {
                    Entry<V> candidate = e.getValue();
                    if (oldest == null || candidate.lastUsed < oldest.lastUsed) {
                        oldest = candidate;
                        oldestKey = e.getKey();
                    }
                }
                if (oldestKey != null && cache.remove(oldestKey, oldest)) {
                    evictions.increment();
                }
                return;
            }
            List<Map.Entry<K, Entry<V>>> entries = new ArrayList<>(cache.entrySet());
            entries.sort(Comparator.comparingLong(e -> e.getValue().lastUsed));
            for (int i = 0; i < entries.size() && excess > 0; i++) {
                Map.Entry<K, Entry<V>> e = entries.get(i);
                if (cache.remove(e.getKey(), e.getValue())) {
                    evictions.increment();
                    excess--;
                }
            }
        } finally {
            evictLock.unlock();
        }
    }

    private static final class Entry<V> {
        final V value;
        volatile long lastUsed;

        Entry(V value, long lastUsed) {
            this.value = value;
            this.lastUsed = lastUsed;
        }
    }

    private V awaitLoad(K key, CompletableFuture<V> future) throws IOException {
        long waitStart = System.nanoTime();
        try {
            return future.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while loading tile " + key, ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IOException("Failed to load tile " + key, cause);
        } finally {
            long waited = Math.max(0L, System.nanoTime() - waitStart);
            inFlightWaitNanos.add(waited);
            recordScopedWait(waited);
        }
    }

    public String stats() {
        return "entries=%d hits=%d dblHits=%d misses=%d loads=%d waits=%d waitMs=%.3f loadMs=%.3f evictions=%d".formatted(
            cache.size(),
            hits.sum(),
            doubleCheckHits.sum(),
            misses.sum(),
            loadsStarted.sum(),
            inFlightWaits.sum(),
            inFlightWaitNanos.sum() / 1_000_000.0,
            loadNanos.sum() / 1_000_000.0,
            evictions.sum()
        );
    }

    Snapshot snapshot() {
        return new Snapshot(
            cache.size(),
            maxEntries,
            hits.sum(),
            misses.sum(),
            loadsStarted.sum(),
            doubleCheckHits.sum(),
            inFlightWaits.sum(),
            inFlightWaitNanos.sum(),
            loadNanos.sum(),
            evictions.sum()
        );
    }

    void resetStats() {
        hits.reset();
        doubleCheckHits.reset();
        misses.reset();
        loadsStarted.reset();
        inFlightWaits.reset();
        inFlightWaitNanos.reset();
        loadNanos.reset();
        evictions.reset();
    }

    record Snapshot(
        int entries,
        int maxEntries,
        long hits,
        long misses,
        long loadsStarted,
        long doubleCheckHits,
        long inFlightWaits,
        long inFlightWaitNanos,
        long loadNanos,
        long evictions
    ) {
    }

    private void maybeLogStats() {
        if (!DEBUG_TILE_CACHE) {
            return;
        }
        long total = hits.sum() + misses.sum();
        if (total > 0 && total % TILE_CACHE_LOG_INTERVAL == 0) {
            UkGeoMod.LOGGER.info("UKGeo tile cache {}", stats());
        }
    }

    @FunctionalInterface
    public interface ThrowingLoader<K, V> {
        V load(K key) throws IOException;
    }
}
