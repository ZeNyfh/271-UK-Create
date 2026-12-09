package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BathymetryLayerTest {
    @TempDir
    Path root;

    @Test
    void samplesAlignWithHeightTilesAcrossNegativeCoordinatesAndReportTileStates() throws Exception {
        BathymetryLayer layer = BathymetryLayer.open(fixture(true));
        // Tile 000 covers x -16..-1; values encode the local column so alignment is exact.
        assertEquals(-100, layer.sampleDecimetresOrNodata(-16, -16));
        assertEquals(-115, layer.sampleDecimetresOrNodata(-1, -16));
        assertEquals(-115, layer.sampleDecimetresOrNodata(-1, -1));
        assertEquals(BathymetryLayer.SampleState.VALID, layer.state(-1, -8));
        assertEquals(BathymetryLayer.SampleState.NO_COVERAGE, layer.state(-8, -8));
        assertEquals(BathymetryLayer.SampleState.CORRUPT, layer.state(0, -8));
        assertEquals(BathymetryLayer.SampleState.MISSING_TILE, layer.state(16, -8));
        assertEquals(BathymetryLayer.SampleState.OUT_OF_BOUNDS, layer.state(-17, -8));
        assertEquals(BathymetryLayer.NODATA, layer.sampleDecimetresOrNodata(0, -8));
    }

    @Test
    void legacyManifestHasNoBathymetryLayer() throws Exception {
        assertNull(BathymetryLayer.open(fixture(false)));
    }

    @Test
    void floorMappingIsContinuousMonotonicAndBounded() {
        int sea = 64;
        int previous = sea;
        for (int dm = 0; dm >= -60_000; dm -= 5) {
            int y = BathymetryLayer.floorY(dm, sea, -128, 0.27, 0.045, 100);
            assertTrue(y <= previous, "floor must not rise with depth at " + dm);
            assertTrue(previous - y <= 1, "floor must not step more than one block per 0.5 m at " + dm);
            assertTrue(y >= sea - 100 && y <= sea - 1);
            previous = y;
        }
        assertEquals(sea - 1, BathymetryLayer.floorY(-20, sea, -128, 0.27, 0.045, 100));
        assertEquals(sea - 1, BathymetryLayer.floorY(35, sea, -128, 0.27, 0.045, 100));
        assertEquals(sea - 6, BathymetryLayer.floorY(-200, sea, -128, 0.27, 0.045, 100));
        assertEquals(sea - 54, BathymetryLayer.floorY(-2000, sea, -128, 0.27, 0.045, 100));
    }

    private TileManifest fixture(boolean withBathymetry) throws Exception {
        String bathymetry = withBathymetry
            ? ", \"bathymetry\": {\"path\": \"bathymetry\", \"extension\": \".r16\", \"schema_version\": 1}"
            : "";
        Files.writeString(root.resolve("manifest.json"), """
            {
              "format": "uk-raster-tiles-v1",
              "manifest_version": 2,
              "tile_size": 16,
              "world": {
                "width": 48, "depth": 16, "padded_width": 48, "padded_depth": 16,
                "minecraft_min_x": -16, "minecraft_min_z": -16,
                "minecraft_max_x": 31, "minecraft_max_z": -1
              },
              "height": {"sea_level_y": 64, "path": "height", "extension": ".r16"}%s
            }
            """.formatted(bathymetry));
        Files.createDirectories(root.resolve("height"));
        Files.createDirectories(root.resolve("bathymetry"));
        ByteBuffer buffer = ByteBuffer.allocate(16 * 16 * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                buffer.putShort(x == 8 ? (short) BathymetryLayer.NODATA : (short) (-100 - x));
            }
        }
        Files.write(root.resolve("bathymetry/000_000.r16"), buffer.array());
        Files.write(root.resolve("bathymetry/001_000.r16"), new byte[17]);
        return TileManifest.load(root);
    }
}
