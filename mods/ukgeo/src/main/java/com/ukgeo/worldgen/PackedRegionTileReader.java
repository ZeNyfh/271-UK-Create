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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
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
    private static final Map<Path, RegionToc> TOC_CACHE = Collections.synchronizedMap(
        new LinkedHashMap<>(128, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Path, RegionToc> eldest) {
                return size() > MAX_TOC_CACHE_ENTRIES;
            }
        }
    );
    private static final ConcurrentHashMap<DefaultTileKey, byte[]> SHARED_DEFAULT_TILES = new ConcurrentHashMap<>();
    private static final int MAX_SHARED_DEFAULT_TILES = 64;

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
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(regionPath, BasicFileAttributes.class);
        } catch (NoSuchFileException ex) {
            TileIoMetrics.recordPackedDefaultTile();
            return defaultTile(tileBytes, bytesPerCell, defaultValue);
        }
        if (REGION_FILE_CACHE != null) {
            return readTileFromCachedFile(regionPath, tileSize, regionTiles, tileBytes, index, bytesPerCell, defaultValue);
        }
        return readTilePartial(regionPath, attrs, tileSize, regionTiles, tileBytes, index, bytesPerCell, defaultValue);
    }

    private static byte[] readTilePartial(
        Path regionPath,
        BasicFileAttributes attrs,
        int tileSize,
        int regionTiles,
        int tileBytes,
        int index,
        int bytesPerCell,
        int defaultValue
    ) throws IOException {
        long readStart = TileIoMetrics.ENABLED ? System.nanoTime() : 0L;
        Path normalized = regionPath.toAbsolutePath().normalize();
        long fileSize = attrs.size();
        long mtimeNanos = attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS);
        RegionToc toc = TOC_CACHE.get(normalized);
        if (toc != null && toc.fileSize == fileSize && toc.lastModifiedNanos == mtimeNanos) {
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
            try (FileChannel channel = FileChannel.open(regionPath, StandardOpenOption.READ)) {
                if (channel.size() == toc.fileSize) {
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
            // File size changed concurrently after stat; invalidate and reload TOC cleanly below.
            TOC_CACHE.remove(normalized, toc);
        }

        int bytesRead = 0;
        try (FileChannel channel = FileChannel.open(regionPath, StandardOpenOption.READ)) {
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
            TOC_CACHE.put(normalized, freshToc);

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
        Inflater inflater = new Inflater();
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
            throw new IOException(path + " packed region payload is not valid deflate data", ex);
        } finally {
            inflater.end();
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
