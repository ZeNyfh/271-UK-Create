package com.ukgeo.worldgen;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.Iterator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

final class PackedRegionTileReader {
    private static final byte[] MAGIC = new byte[] {'U', 'K', 'R', 'G'};
    private static final int VERSION = 1;
    private static final int HEADER_BYTES = 28;
    private static final int ENTRY_BYTES = 12;
    private static final int INITIAL_TOC_PREFETCH_ENTRIES = 64;
    /**
     * Legacy full-file cache (GB-class height .r16rg blobs) caused humongous GC + multi-second cliffs
     * under CSV pregen. Prefer partial FileChannel reads; decoded tiles stay in per-layer TileCache.
     * ponytail: property kept as escape hatch (0=partial read default; >0 re-enables full-file cache).
     */
    private static final int REGION_FILE_CACHE_ENTRIES = Math.max(0, Integer.getInteger("ukgeo.regionFileCacheEntries", 0));
    private static final TileCache<Path, byte[]> REGION_FILE_CACHE =
        REGION_FILE_CACHE_ENTRIES > 0 ? new TileCache<>(REGION_FILE_CACHE_ENTRIES) : null;

    private static final int MAX_TOC_CACHE_ENTRIES = Math.max(16, Integer.getInteger("ukgeo.regionTocCacheEntries", 512));
    /**
     * Concurrent TOC map — previous Collections.synchronizedMap(LinkedHashMap) serialized every
     * packed read across all layers under Chunky plan threads.
     */
    private static final ConcurrentHashMap<Path, RegionToc> TOC_CACHE = new ConcurrentHashMap<>(128);
    private static final AtomicInteger TOC_CACHE_SIZE = new AtomicInteger();

    /**
     * Shared read-only channels for positional payload reads. FileChannel positional reads are
     * thread-safe; reusing avoids open/close syscall storms when regionFileCacheEntries=0.
     */
    private static final int MAX_CHANNEL_CACHE_ENTRIES = Math.max(0, Integer.getInteger("ukgeo.regionChannelCacheEntries", 64));
    private static final ConcurrentHashMap<Path, FileChannel> CHANNEL_CACHE =
        MAX_CHANNEL_CACHE_ENTRIES > 0 ? new ConcurrentHashMap<>(32) : null;
    private static final AtomicInteger CHANNEL_CACHE_SIZE = new AtomicInteger();

    private static final ConcurrentHashMap<DefaultTileKey, byte[]> SHARED_DEFAULT_TILES = new ConcurrentHashMap<>();
    private static final int MAX_SHARED_DEFAULT_TILES = 64;

    private static final ThreadLocal<Inflater> INFLATER = ThreadLocal.withInitial(Inflater::new);

    private PackedRegionTileReader() {
    }

    static byte[] readTile(Path root, TileManifest.LayerStorage storage, int tileSize, int tileX, int tileZ, int bytesPerCell, int defaultValue) throws IOException {
        int tileBytes = tileSize * tileSize * bytesPerCell;
        int regionTiles = Math.max(1, storage.regionTiles());
        int regionX = Math.floorDiv(tileX, regionTiles);
        int regionZ = Math.floorDiv(tileZ, regionTiles);
        int localX = Math.floorMod(tileX, regionTiles);
        int localZ = Math.floorMod(tileZ, regionTiles);
        int index = localZ * regionTiles + localX;
        Path regionPath = root.resolve(storage.regionPath()).resolve("%03d_%03d%s".formatted(regionX, regionZ, storage.regionExtension()));
        if (REGION_FILE_CACHE != null) {
            if (!Files.exists(regionPath)) {
                TileIoMetrics.recordPackedDefaultTile();
                return defaultTile(tileBytes, bytesPerCell, defaultValue);
            }
            return readTileFromCachedFile(regionPath, tileSize, regionTiles, tileBytes, index, bytesPerCell, defaultValue);
        }
        // Always re-stat so same-size in-place rewrites invalidate TOC (tests + tool pipelines).
        // Hot-path wins come from concurrent TOC + shared channels, not skipping attrs.
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(regionPath, BasicFileAttributes.class);
        } catch (NoSuchFileException ex) {
            TileIoMetrics.recordPackedDefaultTile();
            return defaultTile(tileBytes, bytesPerCell, defaultValue);
        }
        Path normalized = regionPath.toAbsolutePath().normalize();
        return readTilePartial(regionPath, normalized, attrs, tileSize, regionTiles, tileBytes, index, bytesPerCell, defaultValue);
    }

    private static byte[] readTileWithToc(
        Path normalized,
        Path regionPath,
        RegionToc toc,
        int tileSize,
        int regionTiles,
        int tileBytes,
        int index,
        int bytesPerCell,
        int defaultValue
    ) throws IOException {
        long readStart = TileIoMetrics.ENABLED ? System.nanoTime() : 0L;
        validateHeaderMatchesManifest(regionPath, toc, tileSize, regionTiles, tileBytes);
        if (index >= toc.entryCount) {
            TileIoMetrics.recordPackedDefaultTile();
            return defaultTile(tileBytes, bytesPerCell, toc.storedDefault);
        }
        if (index >= toc.availableEntries) {
            throw new IOException(regionPath + " packed region entry table is truncated");
        }
        long payloadOffset = toc.offsets[index];
        int payloadSize = toc.sizes[index];
        if (payloadOffset == 0L || payloadSize == 0) {
            TileIoMetrics.recordPackedDefaultTile();
            return defaultTile(tileBytes, bytesPerCell, toc.storedDefault);
        }
        if (payloadSize < 0 || payloadOffset < 0 || payloadOffset + payloadSize > toc.fileSize) {
            throw new IOException(regionPath + " packed region payload is invalid");
        }
        try (OpenedChannel opened = openRegionChannel(normalized, regionPath)) {
            FileChannel channel = opened.channel();
            long actualSize = channel.size();
            if (actualSize != toc.fileSize) {
                throw new StaleRegionEx();
            }
            ByteBuffer payloadBuf = ByteBuffer.allocate(payloadSize);
            readFully(channel, payloadBuf, payloadOffset);
            TileIoMetrics.recordPackedRead(payloadSize, TileIoMetrics.ENABLED ? System.nanoTime() - readStart : 0L);
            byte[] payload = payloadBuf.array();
            if (payloadSize == tileBytes) {
                return payload;
            }
            return inflate(regionPath, payload, tileBytes);
        }
    }

    private static byte[] readTilePartial(
        Path regionPath,
        Path normalized,
        BasicFileAttributes attrs,
        int tileSize,
        int regionTiles,
        int tileBytes,
        int index,
        int bytesPerCell,
        int defaultValue
    ) throws IOException {
        long readStart = TileIoMetrics.ENABLED ? System.nanoTime() : 0L;
        long fileSize = attrs.size();
        long mtimeNanos = attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS);
        RegionToc toc = TOC_CACHE.get(normalized);
        if (toc != null && toc.fileSize == fileSize && toc.lastModifiedNanos == mtimeNanos) {
            try {
                return readTileWithToc(normalized, regionPath, toc, tileSize, regionTiles, tileBytes, index, bytesPerCell, defaultValue);
            } catch (StaleRegionEx stale) {
                invalidateRegion(normalized, toc);
            }
        } else if (toc != null) {
            // mtime/size changed — drop TOC + cached FD (inode may have been replaced).
            invalidateRegion(normalized, toc);
        }

        int bytesRead = 0;
        try (OpenedChannel opened = openRegionChannel(normalized, regionPath)) {
            FileChannel channel = opened.channel();
            long actualSize = channel.size();
            if (actualSize < HEADER_BYTES) {
                throw new IOException(regionPath + " is too small to be a UKGeo packed region");
            }
            int initialReadBytes = (int) Math.min(actualSize, HEADER_BYTES + INITIAL_TOC_PREFETCH_ENTRIES * ENTRY_BYTES);
            ByteBuffer initialBuf = ByteBuffer.allocate(initialReadBytes).order(ByteOrder.LITTLE_ENDIAN);
            readFully(channel, initialBuf, 0L);
            bytesRead += initialReadBytes;
            initialBuf.flip();

            for (byte expected : MAGIC) {
                if (initialBuf.get() != expected) {
                    throw new IOException(regionPath + " is not a UKGeo packed region");
                }
            }
            int version = initialBuf.getInt();
            int storedTileSize = initialBuf.getInt();
            int storedRegionTiles = initialBuf.getInt();
            int storedTileBytes = initialBuf.getInt();
            int storedDefault = initialBuf.getInt();
            int entryCount = initialBuf.getInt();
            if (version != VERSION || storedTileSize != tileSize || storedRegionTiles != regionTiles || storedTileBytes != tileBytes) {
                throw new IOException(regionPath + " packed region metadata does not match manifest");
            }
            int availableEntries = entryCount <= 0
                ? 0
                : (int) Math.min((long) entryCount, Math.max(0L, (actualSize - HEADER_BYTES) / ENTRY_BYTES));
            long[] offsets = new long[availableEntries];
            int[] sizes = new int[availableEntries];
            int prefetchedEntries = Math.min(availableEntries, initialBuf.remaining() / ENTRY_BYTES);
            for (int i = 0; i < prefetchedEntries; i++) {
                offsets[i] = initialBuf.getLong();
                sizes[i] = initialBuf.getInt();
            }
            if (prefetchedEntries < availableEntries) {
                int remainingEntries = availableEntries - prefetchedEntries;
                int remBytes = remainingEntries * ENTRY_BYTES;
                ByteBuffer restBuf = ByteBuffer.allocate(remBytes).order(ByteOrder.LITTLE_ENDIAN);
                readFully(channel, restBuf, HEADER_BYTES + (long) prefetchedEntries * ENTRY_BYTES);
                bytesRead += remBytes;
                restBuf.flip();
                for (int i = prefetchedEntries; i < availableEntries; i++) {
                    offsets[i] = restBuf.getLong();
                    sizes[i] = restBuf.getInt();
                }
            }

            RegionToc freshToc = new RegionToc(
                actualSize,
                mtimeNanos,
                storedTileSize,
                storedRegionTiles,
                storedTileBytes,
                storedDefault,
                entryCount,
                availableEntries,
                offsets,
                sizes
            );
            putToc(normalized, freshToc);

            if (index >= entryCount) {
                TileIoMetrics.recordPackedRead(bytesRead, TileIoMetrics.ENABLED ? System.nanoTime() - readStart : 0L);
                TileIoMetrics.recordPackedDefaultTile();
                return defaultTile(tileBytes, bytesPerCell, storedDefault);
            }
            if (index >= availableEntries) {
                throw new IOException(regionPath + " packed region entry table is truncated");
            }
            long payloadOffset = offsets[index];
            int payloadSize = sizes[index];
            if (payloadOffset == 0L || payloadSize == 0) {
                TileIoMetrics.recordPackedRead(bytesRead, TileIoMetrics.ENABLED ? System.nanoTime() - readStart : 0L);
                TileIoMetrics.recordPackedDefaultTile();
                return defaultTile(tileBytes, bytesPerCell, storedDefault);
            }
            if (payloadSize < 0 || payloadOffset < 0 || payloadOffset + payloadSize > actualSize) {
                throw new IOException(regionPath + " packed region payload is invalid");
            }
            ByteBuffer payloadBuf = ByteBuffer.allocate(payloadSize);
            readFully(channel, payloadBuf, payloadOffset);
            bytesRead += payloadSize;
            TileIoMetrics.recordPackedRead(bytesRead, TileIoMetrics.ENABLED ? System.nanoTime() - readStart : 0L);
            byte[] payload = payloadBuf.array();
            if (payloadSize == tileBytes) {
                return payload;
            }
            return inflate(regionPath, payload, tileBytes);
        } catch (NoSuchFileException ex) {
            invalidateRegion(normalized, null);
            throw ex;
        }
    }

    private static void validateHeaderMatchesManifest(Path regionPath, RegionToc toc, int tileSize, int regionTiles, int tileBytes) throws IOException {
        if (toc.tileSize != tileSize || toc.regionTiles != regionTiles || toc.tileBytes != tileBytes) {
            throw new IOException(regionPath + " packed region metadata does not match manifest");
        }
    }

    private record RegionToc(
        long fileSize,
        long lastModifiedNanos,
        int tileSize,
        int regionTiles,
        int tileBytes,
        int storedDefault,
        int entryCount,
        int availableEntries,
        long[] offsets,
        int[] sizes
    ) {
    }

    private static final class StaleRegionEx extends IOException {
        StaleRegionEx() {
            super("packed region changed on disk");
        }
    }

    private static void putToc(Path normalized, RegionToc toc) {
        RegionToc prev = TOC_CACHE.put(normalized, toc);
        if (prev == null) {
            int size = TOC_CACHE_SIZE.incrementAndGet();
            if (size > MAX_TOC_CACHE_ENTRIES) {
                evictApproximate(TOC_CACHE, TOC_CACHE_SIZE, size - MAX_TOC_CACHE_ENTRIES);
            }
        }
    }

    private static void invalidateRegion(Path normalized, RegionToc expectedToc) {
        if (expectedToc == null) {
            if (TOC_CACHE.remove(normalized) != null) {
                TOC_CACHE_SIZE.updateAndGet(v -> Math.max(0, v - 1));
            }
        } else if (TOC_CACHE.remove(normalized, expectedToc)) {
            TOC_CACHE_SIZE.updateAndGet(v -> Math.max(0, v - 1));
        }
        closeCachedChannel(normalized);
    }

    /** @param closeRequired true when caller must close (uncached open). */
    private record OpenedChannel(FileChannel channel, boolean closeRequired) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            if (closeRequired) {
                channel.close();
            }
        }
    }

    private static OpenedChannel openRegionChannel(Path normalized, Path regionPath) throws IOException {
        if (CHANNEL_CACHE == null) {
            return new OpenedChannel(FileChannel.open(regionPath, StandardOpenOption.READ), true);
        }
        FileChannel existing = CHANNEL_CACHE.get(normalized);
        if (existing != null && existing.isOpen()) {
            return new OpenedChannel(existing, false);
        }
        FileChannel opened = FileChannel.open(regionPath, StandardOpenOption.READ);
        // Avoid closing in-use channels: if cache is full, use an ephemeral channel.
        if (CHANNEL_CACHE_SIZE.get() >= MAX_CHANNEL_CACHE_ENTRIES && !CHANNEL_CACHE.containsKey(normalized)) {
            return new OpenedChannel(opened, true);
        }
        FileChannel raced = CHANNEL_CACHE.putIfAbsent(normalized, opened);
        if (raced != null) {
            try {
                opened.close();
            } catch (IOException ignored) {
                // loser of the race; keep the winner
            }
            if (raced.isOpen()) {
                return new OpenedChannel(raced, false);
            }
            CHANNEL_CACHE.replace(normalized, raced, opened);
            return new OpenedChannel(opened, false);
        }
        CHANNEL_CACHE_SIZE.incrementAndGet();
        return new OpenedChannel(opened, false);
    }

    private static void closeCachedChannel(Path normalized) {
        if (CHANNEL_CACHE == null) {
            return;
        }
        FileChannel removed = CHANNEL_CACHE.remove(normalized);
        if (removed != null) {
            CHANNEL_CACHE_SIZE.updateAndGet(v -> Math.max(0, v - 1));
            try {
                removed.close();
            } catch (IOException ignored) {
                // best-effort close on invalidate
            }
        }
    }

    private static <V> void evictApproximate(ConcurrentHashMap<Path, V> map, AtomicInteger sizeCounter, int excess) {
        if (excess <= 0) {
            return;
        }
        Iterator<Path> keys = map.keySet().iterator();
        while (excess > 0 && keys.hasNext()) {
            keys.next();
            keys.remove();
            sizeCounter.updateAndGet(v -> Math.max(0, v - 1));
            excess--;
        }
    }

    private static byte[] readTileFromCachedFile(
        Path regionPath,
        int tileSize,
        int regionTiles,
        int tileBytes,
        int index,
        int bytesPerCell,
        int defaultValue
    ) throws IOException {
        byte[] file = REGION_FILE_CACHE.get(regionPath.toAbsolutePath().normalize(), Files::readAllBytes);
        if (file.length < HEADER_BYTES) {
            throw new IOException(regionPath + " is too small to be a UKGeo packed region");
        }
        ByteBuffer buffer = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
        for (byte expected : MAGIC) {
            if (buffer.get() != expected) {
                throw new IOException(regionPath + " is not a UKGeo packed region");
            }
        }
        int version = buffer.getInt();
        int storedTileSize = buffer.getInt();
        int storedRegionTiles = buffer.getInt();
        int storedTileBytes = buffer.getInt();
        int storedDefault = buffer.getInt();
        int entryCount = buffer.getInt();
        if (version != VERSION || storedTileSize != tileSize || storedRegionTiles != regionTiles || storedTileBytes != tileBytes) {
            throw new IOException(regionPath + " packed region metadata does not match manifest");
        }
        if (index >= entryCount) {
            return defaultTile(tileBytes, bytesPerCell, storedDefault);
        }
        int entryOffset = HEADER_BYTES + index * ENTRY_BYTES;
        if (file.length < entryOffset + ENTRY_BYTES) {
            throw new IOException(regionPath + " packed region entry table is truncated");
        }
        buffer.position(entryOffset);
        long payloadOffset = buffer.getLong();
        int payloadSize = buffer.getInt();
        if (payloadOffset == 0L || payloadSize == 0) {
            return defaultTile(tileBytes, bytesPerCell, storedDefault);
        }
        if (payloadSize <= 0 || payloadOffset < 0 || payloadOffset + payloadSize > file.length) {
            throw new IOException(regionPath + " packed region payload is invalid");
        }
        byte[] payload = Arrays.copyOfRange(file, (int) payloadOffset, (int) payloadOffset + payloadSize);
        if (payloadSize == tileBytes) {
            return payload;
        }
        return inflate(regionPath, payload, tileBytes);
    }

    private static void readFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
        buffer.clear();
        while (buffer.hasRemaining()) {
            int n = channel.read(buffer, position + buffer.position());
            if (n < 0) {
                throw new IOException("Unexpected EOF reading " + channel);
            }
        }
    }

    private static byte[] inflate(Path path, byte[] payload, int expectedSize) throws IOException {
        long start = TileIoMetrics.ENABLED ? System.nanoTime() : 0L;
        Inflater inflater = INFLATER.get();
        inflater.reset();
        try {
            inflater.setInput(payload);
            byte[] data = new byte[expectedSize];
            int length = inflater.inflate(data);
            if (length != expectedSize || !inflater.finished()) {
                throw new IOException(path + " packed region payload decompressed to " + length + " bytes, expected " + expectedSize);
            }
            TileIoMetrics.recordPackedInflate(TileIoMetrics.ENABLED ? System.nanoTime() - start : 0L);
            return data;
        } catch (DataFormatException ex) {
            // Corrupt input can leave inflater unusable until reset; drop ThreadLocal instance.
            INFLATER.remove();
            throw new IOException(path + " packed region payload is not valid deflate data", ex);
        }
    }

    private record DefaultTileKey(int tileBytes, int bytesPerCell, int normalizedDefault) {
    }

    /**
     * Read-only shared default byte patterns across missing/empty region entries.
     * Verified safe because every caller in {@code com.ukgeo.worldgen} treats {@code readTile} arrays as immutable.
     */
    private static byte[] defaultTile(int tileBytes, int bytesPerCell, int defaultValue) {
        int normalized = switch (bytesPerCell) {
            case 1 -> defaultValue & 0xff;
            case 4 -> defaultValue;
            default -> (short) defaultValue;
        };
        DefaultTileKey key = new DefaultTileKey(tileBytes, bytesPerCell, normalized);
        byte[] cached = SHARED_DEFAULT_TILES.get(key);
        if (cached != null) {
            return cached;
        }
        byte[] data = new byte[tileBytes];
        if (bytesPerCell == 1) {
            Arrays.fill(data, (byte) normalized);
        } else if (bytesPerCell == 4) {
            ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < tileBytes / 4; i++) {
                buffer.putInt(normalized);
            }
        } else {
            ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            short value = (short) normalized;
            for (int i = 0; i < tileBytes / 2; i++) {
                buffer.putShort(value);
            }
        }
        if (SHARED_DEFAULT_TILES.size() < MAX_SHARED_DEFAULT_TILES) {
            byte[] prev = SHARED_DEFAULT_TILES.putIfAbsent(key, data);
            if (prev != null) {
                return prev;
            }
        }
        return data;
    }
}
