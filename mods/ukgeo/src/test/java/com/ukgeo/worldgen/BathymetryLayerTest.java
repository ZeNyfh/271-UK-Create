package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        BathymetryLayer layer = BathymetryLayer.open(fixture(true, false));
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
        assertNull(BathymetryLayer.open(fixture(false, false)));
    }

    @Test
    void withoutSourceLayerEveryValidSampleIsMarine() throws Exception {
        BathymetryLayer layer = BathymetryLayer.open(fixture(true, false));
        assertEquals(BathymetryLayer.SOURCE_NONE, layer.sampleSourceClass(-16, -8));
        assertTrue(layer.isMarineFloorSample(-16, -8));
        assertFalse(layer.isMarineFloorSample(-8, -8), "NODATA is not seabed");
        assertFalse(layer.isMarineFloorSample(0, -8), "corrupt tile is not seabed");
        assertFalse(layer.isMarineFloorSample(16, -8), "missing tile is not seabed");
        assertFalse(layer.isMarineFloorSample(-17, -8), "out of bounds is not seabed");
    }

    @Test
    void sourceClassesGateMarineFloorSamples() throws Exception {
        BathymetryLayer layer = BathymetryLayer.open(fixture(true, true));
        int z = -8;
        assertEquals(BathymetryLayer.SOURCE_HR_DTM, layer.sampleSourceClass(-16, z));
        assertEquals(BathymetryLayer.SOURCE_HEIGHT_LAYER, layer.sampleSourceClass(-10, z));
        assertTrue(layer.isMarineFloorSample(-16, z), "HR DTM");
        assertTrue(layer.isMarineFloorSample(-15, z), "DTM surveyed");
        assertTrue(layer.isMarineFloorSample(-14, z), "DTM interpolated");
        assertTrue(layer.isMarineFloorSample(-13, z), "fallback below datum");
        assertFalse(layer.isMarineFloorSample(-12, z), "fallback above datum");
        assertFalse(layer.isMarineFloorSample(-11, z), "coastal fill is not seabed");
        assertFalse(layer.isMarineFloorSample(-10, z), "height-layer low ground is not seabed");
        assertFalse(layer.isMarineFloorSample(-9, z), "no source class");
        assertFalse(layer.isMarineFloorSample(-8, z), "NODATA elevation with a source class");
        assertTrue(layer.isMarineFloorSample(-7, z), "intertidal DTM above datum is still seabed");
        // Tile 001: elevation and source both corrupt; tile 002: both missing; beyond the grid.
        assertEquals(BathymetryLayer.SOURCE_NONE, layer.sampleSourceClass(0, z));
        assertFalse(layer.isMarineFloorSample(0, z));
        assertEquals(BathymetryLayer.SOURCE_NONE, layer.sampleSourceClass(16, z));
        assertFalse(layer.isMarineFloorSample(16, z));
        assertEquals(BathymetryLayer.SOURCE_NONE, layer.sampleSourceClass(-17, z));
        assertFalse(layer.isMarineFloorSample(-17, z));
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

    private TileManifest fixture(boolean withBathymetry, boolean withSource) throws Exception {
        String source = withSource ? ", \"source_layer\": {\"path\": \"bathymetry_source\", \"extension\": \".u8\"}" : "";
        String bathymetry = withBathymetry
            ? ", \"bathymetry\": {\"path\": \"bathymetry\", \"extension\": \".r16\", \"schema_version\": 1%s}".formatted(source)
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
        Files.createDirectories(root.resolve("bathymetry_source"));
        // Local columns 0..9 exercise each source class; the rest are surveyed DTM.
        int[] sourceByColumn = {
            BathymetryLayer.SOURCE_HR_DTM, BathymetryLayer.SOURCE_DTM_SURVEYED, BathymetryLayer.SOURCE_DTM_INTERPOLATED,
            BathymetryLayer.SOURCE_FALLBACK, BathymetryLayer.SOURCE_FALLBACK, BathymetryLayer.SOURCE_COASTAL_FILL,
            BathymetryLayer.SOURCE_HEIGHT_LAYER, BathymetryLayer.SOURCE_NONE, BathymetryLayer.SOURCE_HEIGHT_LAYER,
            BathymetryLayer.SOURCE_DTM_SURVEYED
        };
        ByteBuffer buffer = ByteBuffer.allocate(16 * 16 * 2).order(ByteOrder.LITTLE_ENDIAN);
        byte[] sources = new byte[16 * 16];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int dm = x == 8 ? BathymetryLayer.NODATA : -100 - x;
                if (withSource && (x == 4 || x == 6)) {
                    dm = 20;
                } else if (withSource && x == 9) {
                    dm = 15;
                }
                buffer.putShort((short) dm);
                sources[z * 16 + x] = (byte) (x < sourceByColumn.length ? sourceByColumn[x] : BathymetryLayer.SOURCE_DTM_SURVEYED);
            }
        }
        Files.write(root.resolve("bathymetry/000_000.r16"), buffer.array());
        Files.write(root.resolve("bathymetry/001_000.r16"), new byte[17]);
        Files.write(root.resolve("bathymetry_source/000_000.u8"), sources);
        Files.write(root.resolve("bathymetry_source/001_000.u8"), new byte[3]);
        return TileManifest.load(root);
    }
}
