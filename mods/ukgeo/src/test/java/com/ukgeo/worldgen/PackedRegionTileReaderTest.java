package com.ukgeo.worldgen;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PackedRegionTileReaderTest {
    @TempDir
    Path temp;

    @Test
    void partialReadRoundTripRawPayload() throws Exception {
        int tileSize = 4;
        int regionTiles = 2;
        int bytesPerCell = 2;
        int tileBytes = tileSize * tileSize * bytesPerCell;
        byte[] rawTile = new byte[tileBytes];
        for (int i = 0; i < tileBytes; i++) {
            rawTile[i] = (byte) (i + 3);
        }

        Path regions = temp.resolve("height/regions");
        Files.createDirectories(regions);
        Path regionFile = regions.resolve("000_000.r16rg");

        int entryCount = regionTiles * regionTiles;
        int headerBytes = 28;
        int entryBytes = 12;
        long payloadOffset = headerBytes + (long) entryCount * entryBytes;
        ByteBuffer buf = ByteBuffer.allocate((int) payloadOffset + tileBytes).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) 'U').put((byte) 'K').put((byte) 'R').put((byte) 'G');
        buf.putInt(1);
        buf.putInt(tileSize);
        buf.putInt(regionTiles);
        buf.putInt(tileBytes);
        buf.putInt(0);
        buf.putInt(entryCount);
        buf.putLong(payloadOffset);
        buf.putInt(tileBytes);
        for (int i = 1; i < entryCount; i++) {
            buf.putLong(0L);
            buf.putInt(0);
        }
        buf.put(rawTile);
        Files.write(regionFile, buf.array());

        TileManifest.LayerStorage storage = new TileManifest.LayerStorage(
            "height",
            ".r16",
            "regions",
            "height/regions",
            ".r16rg",
            regionTiles,
            0
        );
        byte[] loaded = PackedRegionTileReader.readTile(temp, storage, tileSize, 0, 0, bytesPerCell, 0);
        assertArrayEquals(rawTile, loaded);

        // Empty entries use the region header's storedDefault (0 in this fixture), not the caller's defaultValue.
        byte[] missing = PackedRegionTileReader.readTile(temp, storage, tileSize, 1, 0, bytesPerCell, 7);
        assertEquals(tileBytes, missing.length);
        assertEquals(0, ByteBuffer.wrap(missing).order(ByteOrder.LITTLE_ENDIAN).getShort());
    }
}
