package com.ukgeo.worldgen;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

final class PackedRegionTileReader {
    private static final byte[] MAGIC = new byte[] {'U', 'K', 'R', 'G'};
    private static final int VERSION = 1;
    private static final int HEADER_BYTES = 28;
    private static final int ENTRY_BYTES = 12;
    /**
     * Legacy full-file cache (GB-class height .r16rg blobs) caused humongous GC + multi-second cliffs
     * under CSV pregen. Prefer partial FileChannel reads; decoded tiles stay in per-layer TileCache.
     * ponytail: property kept as escape hatch (0=partial read default; >0 re-enables full-file cache).
     */
    private static final int REGION_FILE_CACHE_ENTRIES = Math.max(0, Integer.getInteger("ukgeo.regionFileCacheEntries", 0));
    private static final TileCache<Path, byte[]> REGION_FILE_CACHE =
        REGION_FILE_CACHE_ENTRIES > 0 ? new TileCache<>(REGION_FILE_CACHE_ENTRIES) : null;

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
        if (!Files.exists(regionPath)) {
            TileIoMetrics.recordPackedDefaultTile();
            return defaultTile(tileBytes, bytesPerCell, defaultValue);
        }
        if (REGION_FILE_CACHE != null) {
            return readTileFromCachedFile(regionPath, tileSize, regionTiles, tileBytes, index, bytesPerCell, defaultValue);
        }
        return readTilePartial(regionPath, tileSize, regionTiles, tileBytes, index, bytesPerCell, defaultValue);
    }

    private static byte[] readTilePartial(
        Path regionPath,
        int tileSize,
        int regionTiles,
        int tileBytes,
        int index,
        int bytesPerCell,
        int defaultValue
    ) throws IOException {
        long readStart = TileIoMetrics.ENABLED ? System.nanoTime() : 0L;
        int bytesRead = 0;
        try (FileChannel channel = FileChannel.open(regionPath, StandardOpenOption.READ)) {
            long fileSize = channel.size();
            if (fileSize < HEADER_BYTES) {
                throw new IOException(regionPath + " is too small to be a UKGeo packed region");
            }
            ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            readFully(channel, header, 0L);
            bytesRead += HEADER_BYTES;
            header.flip();
            for (byte expected : MAGIC) {
                if (header.get() != expected) {
                    throw new IOException(regionPath + " is not a UKGeo packed region");
                }
            }
            int version = header.getInt();
            int storedTileSize = header.getInt();
            int storedRegionTiles = header.getInt();
            int storedTileBytes = header.getInt();
            int storedDefault = header.getInt();
            int entryCount = header.getInt();
            if (version != VERSION || storedTileSize != tileSize || storedRegionTiles != regionTiles || storedTileBytes != tileBytes) {
                throw new IOException(regionPath + " packed region metadata does not match manifest");
            }
            if (index >= entryCount) {
                TileIoMetrics.recordPackedRead(bytesRead, TileIoMetrics.ENABLED ? System.nanoTime() - readStart : 0L);
                TileIoMetrics.recordPackedDefaultTile();
                return defaultTile(tileBytes, bytesPerCell, storedDefault);
            }
            int entryOffset = HEADER_BYTES + index * ENTRY_BYTES;
            if (fileSize < entryOffset + ENTRY_BYTES) {
                throw new IOException(regionPath + " packed region entry table is truncated");
            }
            ByteBuffer entry = ByteBuffer.allocate(ENTRY_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            readFully(channel, entry, entryOffset);
            bytesRead += ENTRY_BYTES;
            entry.flip();
            long payloadOffset = entry.getLong();
            int payloadSize = entry.getInt();
            if (payloadOffset == 0L || payloadSize == 0) {
                TileIoMetrics.recordPackedRead(bytesRead, TileIoMetrics.ENABLED ? System.nanoTime() - readStart : 0L);
                TileIoMetrics.recordPackedDefaultTile();
                return defaultTile(tileBytes, bytesPerCell, storedDefault);
            }
            if (payloadSize <= 0 || payloadOffset < 0 || payloadOffset + payloadSize > fileSize) {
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

    private static byte[] defaultTile(int tileBytes, int bytesPerCell, int defaultValue) {
        byte[] data = new byte[tileBytes];
        if (bytesPerCell == 1) {
            Arrays.fill(data, (byte) (defaultValue & 0xff));
            return data;
        }
        ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (bytesPerCell == 4) {
            for (int i = 0; i < tileBytes / 4; i++) {
                buffer.putInt(defaultValue);
            }
            return data;
        }
        short value = (short) defaultValue;
        for (int i = 0; i < tileBytes / 2; i++) {
            buffer.putShort(value);
        }
        return data;
    }
}
