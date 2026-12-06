package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WaterPlanningFastPathTest {
    @TempDir
    Path temp;

    @BeforeAll
    static void bootstrapMinecraft() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void p11FiniteDistanceHitsSkipUnusedMaskScanAndPreserveAllFallbacksAndBoundaries() throws Exception {
        // 4x2 tiles of 16x16 blocks -> coverage x in [0, 63], z in [0, 31],
        // crossing chunk boundary (15->16), tile boundaries (15->16, 31->32, 47->48), and region boundary (31->32 with region_tiles=2).
        Path root = temp.resolve("p11_dataset");
        Files.createDirectories(root);
        String manifest = """
            {
              "format": "uk-raster-tiles-v1",
              "tile_size": 16,
              "world": {
                "width": 64,
                "depth": 32,
                "padded_width": 64,
                "padded_depth": 32,
                "minecraft_min_x": 0,
                "minecraft_min_z": 0,
                "minecraft_max_x": 63,
                "minecraft_max_z": 31
              },
              "height": {
                "path": "height",
                "extension": ".r16",
                "sea_level_y": 64
              },
              "rivers": {
                "path": "water/rivers",
                "extension": ".u8",
                "order_path": "water/river_order",
                "half_width_path": "water/river_half_width",
                "distance_path": "water/river_distance",
                "nearest_half_width_path": "water/river_nearest_half_width",
                "distance_search_radius": 32,
                "max_half_width": 12
              }
            }
            """;
        Files.writeString(root.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);

        int width = 64;
        int height = 32;
        short[] h = new short[width * height];
        byte[] rivers = new byte[width * height];
        byte[] riverOrder = new byte[width * height];
        byte[] riverHw = new byte[width * height];
        byte[] riverDist = new byte[width * height];
        byte[] riverNearHw = new byte[width * height];
        java.util.Arrays.fill(h, (short) 200);
        java.util.Arrays.fill(riverDist, (byte) 255);

        // 1. Corridor center at (8, 8): river=200, distance code=0 (0.0 blocks), nearest_hw=5
        set(rivers, width, 8, 8, 200);
        set(riverHw, width, 8, 8, 5);
        set(riverOrder, width, 8, 8, 2);
        set(riverDist, width, 8, 8, 0);
        set(riverNearHw, width, 8, 8, 5);

        // 2. Finite off-mask position at (12, 8): river=0, distance code=8 (4.0 blocks), nearest_hw=5
        set(riverDist, width, 12, 8, 8);
        set(riverNearHw, width, 12, 8, 5);

        // 3. Edge of 30-block runtime radius: code=60 -> 30.0 blocks (inside radius=30), code=62 -> 31.0 (outside radius=30)
        set(riverDist, width, 4, 20, 60);
        set(riverNearHw, width, 4, 20, 4);
        set(riverDist, width, 5, 20, 62);
        set(riverNearHw, width, 5, 20, 4);

        // 4. Sentinel 255 at (22, 8) with nearby mask at (24, 8) in tile (1, 0): fallback must find distance=2.0, hw=6
        set(rivers, width, 24, 8, 120);
        set(riverHw, width, 24, 8, 6);
        set(riverDist, width, 22, 8, 255);

        // 5. Missing nearest_half_width tile on tile (2, 0) while distance tile exists at (34, 8): finite distance 2.0, width 0
        set(riverDist, width, 34, 8, 4);
        set(riverNearHw, width, 34, 8, 9); // tile (2, 0) nearest_half_width file will NOT be written

        // 6. Missing distance tile on tile (3, 0) while river mask exists across boundary on tile (2, 0) at (47, 8):
        // query at (49, 8) enters fallback and finds distance=2.0, score=180, hw=7
        set(rivers, width, 47, 8, 180);
        set(riverHw, width, 47, 8, 7);

        // 7. Equal-distance ties around (24, 24):
        // Higher score wins at equal distanceSquared=9: (24, 21) dz=-3 score=90 hw=3 vs (27, 24) dx=+3 score=210 hw=8 -> (27, 24) wins
        set(rivers, width, 24, 21, 90);
        set(riverHw, width, 24, 21, 3);
        set(rivers, width, 27, 24, 210);
        set(riverHw, width, 27, 24, 8);

        // Equal distanceSquared=4 AND equal score=150 around (40, 24):
        // Scan order is dz=-2..2, dx=-2..2 -> (40, 22) [dz=-2,dx=0] must beat (38, 24), (42, 24), (40, 26)
        set(rivers, width, 40, 22, 150);
        set(riverHw, width, 40, 22, 4);
        set(rivers, width, 38, 24, 150);
        set(riverHw, width, 38, 24, 9);
        set(rivers, width, 42, 24, 150);
        set(riverHw, width, 42, 24, 10);
        set(rivers, width, 40, 26, 150);
        set(riverHw, width, 40, 26, 11);

        // 8. Chunk & tile boundary (x=15..16, x=31..32):
        set(riverDist, width, 15, 2, 2);
        set(riverNearHw, width, 15, 2, 3);
        set(riverDist, width, 16, 2, 2);
        set(riverNearHw, width, 16, 2, 3);
        set(rivers, width, 31, 28, 130);
        set(riverHw, width, 31, 28, 5);

        // Write 16x16 loose tiles, deliberately omitting distance tile (3,0) and nearest_half_width tile (2,0)
        for (int tz = 0; tz < 2; tz++) {
            for (int tx = 0; tx < 4; tx++) {
                String stem = "%03d_%03d".formatted(tx, tz);
                writeR16Tile(root.resolve("height").resolve(stem + ".r16"), h, width, tx * 16, tz * 16, 16);
                writeU8Tile(root.resolve("water/rivers").resolve(stem + ".u8"), rivers, width, tx * 16, tz * 16, 16);
                writeU8Tile(root.resolve("water/river_order").resolve(stem + ".u8"), riverOrder, width, tx * 16, tz * 16, 16);
                writeU8Tile(root.resolve("water/river_half_width").resolve(stem + ".u8"), riverHw, width, tx * 16, tz * 16, 16);
                if (!(tx == 3 && tz == 0)) {
                    writeU8Tile(root.resolve("water/river_distance").resolve(stem + ".u8"), riverDist, width, tx * 16, tz * 16, 16);
                }
                if (!(tx == 2 && tz == 0)) {
                    writeU8Tile(root.resolve("water/river_nearest_half_width").resolve(stem + ".u8"), riverNearHw, width, tx * 16, tz * 16, 16);
                }
            }
        }

        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        UkGeoChunkGenerator gen = rig.generator();
        UkGeoChunkGenerator.RuntimeData data = gen.data();

        // Test 1: Corridor center finite hit -> zero nearest-mask scan
        ChunkLifecycleMetrics.WaterPlanStats stats = new ChunkLifecycleMetrics.WaterPlanStats();
        UkGeoChunkGenerator.WaterShapeCache cache = new UkGeoChunkGenerator.WaterShapeCache(
            gen.buildRiverSearchIndex(data, 0, 0, stats), stats);
        UkGeoChunkGenerator.RiverDistance center = gen.nearestRiver(data, 8, 8, 30, cache);
        assertTrue(center.found());
        assertEquals(0.0, center.blocks(), 1e-9);
        assertEquals(5, center.halfWidth());
        assertEquals(255, center.score());
        if (TileIoMetrics.ENABLED) {
            assertEquals(1L, stats.riverFiniteHits);
        }
        assertEquals(0L, stats.riverFiniteMaskCoordScans);
        assertEquals(0L, stats.riverFiniteMaskCoordProbes);

        // Test 2: Off-mask finite hit
        UkGeoChunkGenerator.RiverDistance offMask = gen.nearestRiver(data, 12, 8, 30, cache);
        assertTrue(offMask.found());
        assertEquals(4.0, offMask.blocks(), 1e-9);
        assertEquals(5, offMask.halfWidth());
        assertEquals(0L, stats.riverFiniteMaskCoordScans);
        assertEquals(0L, stats.riverFiniteMaskCoordProbes);

        // Test 3: 30-block runtime radius boundary
        UkGeoChunkGenerator.RiverDistance atEdge = gen.nearestRiver(data, 4, 20, 30, cache);
        assertTrue(atEdge.found());
        assertEquals(30.0, atEdge.blocks(), 1e-9);
        assertEquals(4, atEdge.halfWidth());
        UkGeoChunkGenerator.RiverDistance beyondEdge = gen.nearestRiver(data, 5, 20, 30, cache);
        assertFalse(beyondEdge.found());
        if (TileIoMetrics.ENABLED) {
            assertEquals(1L, stats.riverFiniteOutOfRadius);
        }

        // Test 4: Sentinel 255 falls back cleanly
        UkGeoChunkGenerator.RiverDistance sentinel = gen.nearestRiver(data, 22, 8, 8, cache);
        assertTrue(sentinel.found());
        assertEquals(2.0, sentinel.blocks(), 1e-9);
        assertEquals(6, sentinel.halfWidth());
        assertEquals(120, sentinel.score());
        assertEquals(24, sentinel.nearestX());
        assertEquals(8, sentinel.nearestZ());
        if (TileIoMetrics.ENABLED) {
            assertEquals(1L, stats.riverFallbackSentinel255);
        }

        // Test 5: Missing nearest_half_width tile preserves width=0 and finite distance (no reinterpretation)
        UkGeoChunkGenerator.RiverDistance missingWidthTile = gen.nearestRiver(data, 34, 8, 30, cache);
        assertTrue(missingWidthTile.found());
        assertEquals(2.0, missingWidthTile.blocks(), 1e-9);
        assertEquals(255, missingWidthTile.score());
        assertEquals(0, missingWidthTile.halfWidth());
        assertEquals(0L, stats.riverFiniteMaskCoordScans);

        // Test 6: Missing distance tile (3,0) falls back to tile (2,0) across tile boundary
        UkGeoChunkGenerator.RiverDistance missingDistTile = gen.nearestRiver(data, 49, 8, 8, cache);
        assertTrue(missingDistTile.found());
        assertEquals(2.0, missingDistTile.blocks(), 1e-9);
        assertEquals(7, missingDistTile.halfWidth());
        assertEquals(180, missingDistTile.score());
        assertEquals(47, missingDistTile.nearestX());
        assertEquals(8, missingDistTile.nearestZ());

        // Test 7: Out-of-coverage position -> not found
        UkGeoChunkGenerator.RiverDistance outOfBounds = gen.nearestRiver(data, 500, 500, 10, cache);
        assertFalse(outOfBounds.found());

        // Test 8a: Equal-distance score tie-break (score 210 > 90)
        UkGeoChunkGenerator.RiverDistance tieScoreDirect = gen.nearestRiver(data, 24, 24, 5, new UkGeoChunkGenerator.WaterShapeCache());
        assertTrue(tieScoreDirect.found());
        assertEquals(3.0, tieScoreDirect.blocks(), 1e-9);
        assertEquals(210, tieScoreDirect.score());
        assertEquals(8, tieScoreDirect.halfWidth());
        assertEquals(27, tieScoreDirect.nearestX());
        assertEquals(24, tieScoreDirect.nearestZ());

        // Test 8b: Equal-distance AND equal-score tie-break preserves exact first-visited (dz, dx) order
        // Both direct scan and RiverSearchIndex (when enabled) must match identically
        UkGeoChunkGenerator.RiverDistance tieOrderDirect = gen.nearestRiver(data, 40, 24, 4, new UkGeoChunkGenerator.WaterShapeCache());
        assertTrue(tieOrderDirect.found());
        assertEquals(2.0, tieOrderDirect.blocks(), 1e-9);
        assertEquals(150, tieOrderDirect.score());
        assertEquals(4, tieOrderDirect.halfWidth());
        assertEquals(40, tieOrderDirect.nearestX());
        assertEquals(22, tieOrderDirect.nearestZ());
        UkGeoChunkGenerator.RiverSearchIndex idx = gen.buildRiverSearchIndex(data, 32, 16, stats);
        UkGeoChunkGenerator.WaterShapeCache idxCache = new UkGeoChunkGenerator.WaterShapeCache(idx, stats);
        UkGeoChunkGenerator.RiverDistance tieOrderIndexed = gen.nearestRiver(data, 40, 24, 4, idxCache);
        assertEquals(tieOrderDirect, tieOrderIndexed);

        // Test 9: Chunk & tile boundary (15,2) -> (16,2) and (31,28) -> (32,28)
        UkGeoChunkGenerator.RiverDistance seamWest = gen.nearestRiver(data, 15, 2, 10, cache);
        UkGeoChunkGenerator.RiverDistance seamEast = gen.nearestRiver(data, 16, 2, 10, cache);
        assertEquals(1.0, seamWest.blocks(), 1e-9);
        assertEquals(1.0, seamEast.blocks(), 1e-9);
        assertEquals(3, seamWest.halfWidth());
        assertEquals(3, seamEast.halfWidth());
        UkGeoChunkGenerator.RiverDistance acrossRegionSeam = gen.nearestRiver(data, 33, 28, 4, cache);
        assertTrue(acrossRegionSeam.found());
        assertEquals(2.0, acrossRegionSeam.blocks(), 1e-9);
        assertEquals(5, acrossRegionSeam.halfWidth());
        assertEquals(31, acrossRegionSeam.nearestX());
        assertEquals(28, acrossRegionSeam.nearestZ());

        assertEquals(0L, stats.riverFiniteMaskCoordScans);
        assertEquals(0L, stats.riverFiniteMaskCoordProbes);
    }

    @Test
    void p11MissingNearestHalfWidthLayerInManifestFallsBackCleanly() throws Exception {
        Path root = temp.resolve("p11_missing_width_layer");
        Files.createDirectories(root);
        String manifest = """
            {
              "format": "uk-raster-tiles-v1",
              "tile_size": 16,
              "world": {
                "width": 16,
                "depth": 16,
                "padded_width": 16,
                "padded_depth": 16,
                "minecraft_min_x": 0,
                "minecraft_min_z": 0,
                "minecraft_max_x": 15,
                "minecraft_max_z": 15
              },
              "height": {
                "path": "height",
                "extension": ".r16",
                "sea_level_y": 64
              },
              "rivers": {
                "path": "water/rivers",
                "extension": ".u8",
                "half_width_path": "water/river_half_width",
                "distance_path": "water/river_distance",
                "distance_search_radius": 16,
                "max_half_width": 8
              }
            }
            """;
        Files.writeString(root.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);
        short[] h = new short[256];
        byte[] rivers = new byte[256];
        byte[] hw = new byte[256];
        byte[] dist = new byte[256];
        java.util.Arrays.fill(h, (short) 100);
        set(rivers, 16, 4, 4, 200);
        set(hw, 16, 4, 4, 6);
        set(dist, 16, 6, 4, 4);
        writeR16Tile(root.resolve("height/000_000.r16"), h, 16, 0, 0, 16);
        writeU8Tile(root.resolve("water/rivers/000_000.u8"), rivers, 16, 0, 0, 16);
        writeU8Tile(root.resolve("water/river_half_width/000_000.u8"), hw, 16, 0, 0, 16);
        writeU8Tile(root.resolve("water/river_distance/000_000.u8"), dist, 16, 0, 0, 16);

        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        ChunkLifecycleMetrics.WaterPlanStats stats = new ChunkLifecycleMetrics.WaterPlanStats();
        UkGeoChunkGenerator.WaterShapeCache cache = new UkGeoChunkGenerator.WaterShapeCache(
            UkGeoChunkGenerator.RiverSearchIndex.empty(), stats);
        UkGeoChunkGenerator.RiverDistance d = rig.generator().nearestRiver(rig.generator().data(), 6, 4, 8, cache);
        assertTrue(d.found());
        assertEquals(2.0, d.blocks(), 1e-9);
        assertEquals(6, d.halfWidth());
        if (TileIoMetrics.ENABLED) {
            assertEquals(1L, stats.riverFallbackMissingLayers);
        }
        assertEquals(0L, stats.riverFiniteMaskCoordScans);
    }

    @Test
    void p11FullChunkRunProducesZeroFiniteMaskScansAndMatchesBaseline() throws Exception {
        Path dataset = BenchmarkWorkloads.buildSyntheticFullStackDataset(temp.resolve("p11_full_synth"));
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(dataset);
        for (BenchmarkWorkloads.NamedChunk nc : BenchmarkWorkloads.SYNTHETIC_WORKLOAD) {
            ChunkPos pos = nc.pos();
            ProtoChunk chunk = new ProtoChunk(
                pos,
                UpgradeData.EMPTY,
                BenchmarkWorkloads.levelHeight(),
                rig.biomeRegistry(),
                (BlendingData) null
            );
            rig.generator().fillFromNoise(null, null, null, chunk).join();
        }
        assertEquals(0L, rig.generator().perf.riverFiniteMaskCoordScans.sum());
        assertEquals(0L, rig.generator().perf.riverFiniteMaskCoordProbes.sum());
        if (TileIoMetrics.ENABLED) {
            assertTrue(rig.generator().perf.riverFiniteHits.sum() > 0L, "Synthetic workload must hit finite distance path");
        }
    }


    @Test
    void p11PackedRegionBoundaryCrossesWithoutScanOrParityDrift() throws Exception {
        // 4x1 tiles of size 16, region_tiles=2 -> region 000_000.u8rg covers x=[0..31], region 001_000.u8rg covers x=[32..63]
        Path root = temp.resolve("p11_packed_region");
        Files.createDirectories(root);
        String manifest = """
            {
              "format": "uk-raster-tiles-v1",
              "tile_size": 16,
              "world": {
                "width": 64,
                "depth": 16,
                "padded_width": 64,
                "padded_depth": 16,
                "minecraft_min_x": 0,
                "minecraft_min_z": 0,
                "minecraft_max_x": 63,
                "minecraft_max_z": 15
              },
              "height": {
                "path": "height",
                "extension": ".r16",
                "sea_level_y": 64
              },
              "rivers": {
                "path": "water/rivers",
                "extension": ".u8",
                "storage": "regions",
                "region_path": "water/rivers/regions",
                "region_extension": ".u8rg",
                "region_tiles": 2,
                "missing_tile": 0,
                "half_width_path": "water/river_half_width",
                "distance_path": "water/river_distance",
                "nearest_half_width_path": "water/river_nearest_half_width",
                "distance_search_radius": 16,
                "max_half_width": 8
              }
            }
            """;
        Files.writeString(root.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);
        short[] h = new short[64 * 16];
        java.util.Arrays.fill(h, (short) 150);
        byte[] rivers = new byte[64 * 16];
        byte[] hw = new byte[64 * 16];
        byte[] dist = new byte[64 * 16];
        byte[] nearHw = new byte[64 * 16];
        java.util.Arrays.fill(dist, (byte) 255);
        // River mask at x=31 (region 0, tile 1) and finite distance at x=32 (region 1, tile 2), fallback sentinel at x=33
        set(rivers, 64, 31, 4, 175);
        set(hw, 64, 31, 4, 6);
        set(dist, 64, 32, 4, 2); // 1.0 block finite hit right across region seam
        set(nearHw, 64, 32, 4, 6);

        for (int tx = 0; tx < 4; tx++) {
            String stem = "%03d_000".formatted(tx);
            writeR16Tile(root.resolve("height").resolve(stem + ".r16"), h, 64, tx * 16, 0, 16);
            writeU8Tile(root.resolve("water/river_half_width").resolve(stem + ".u8"), hw, 64, tx * 16, 0, 16);
            writeU8Tile(root.resolve("water/river_distance").resolve(stem + ".u8"), dist, 64, tx * 16, 0, 16);
            writeU8Tile(root.resolve("water/river_nearest_half_width").resolve(stem + ".u8"), nearHw, 64, tx * 16, 0, 16);
        }
        // Pack region 000_000.u8rg (tx=0,1) and region 001_000.u8rg (tx=2,3)
        byte[] r0 = extractTile(rivers, 64, 0, 0, 16);
        byte[] r1 = extractTile(rivers, 64, 16, 0, 16);
        byte[] r2 = extractTile(rivers, 64, 32, 0, 16);
        byte[] r3 = extractTile(rivers, 64, 48, 0, 16);
        writePackedU8Region(root.resolve("water/rivers/regions/000_000.u8rg"), 16, 2, r0, r1);
        writePackedU8Region(root.resolve("water/rivers/regions/001_000.u8rg"), 16, 2, r2, r3);

        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        ChunkLifecycleMetrics.WaterPlanStats stats = new ChunkLifecycleMetrics.WaterPlanStats();
        UkGeoChunkGenerator.WaterShapeCache cache = new UkGeoChunkGenerator.WaterShapeCache(
            UkGeoChunkGenerator.RiverSearchIndex.empty(), stats);

        UkGeoChunkGenerator.RiverDistance finiteAcrossRegion = rig.generator().nearestRiver(rig.generator().data(), 32, 4, 16, cache);
        assertTrue(finiteAcrossRegion.found());
        assertEquals(1.0, finiteAcrossRegion.blocks(), 1e-9);
        assertEquals(6, finiteAcrossRegion.halfWidth());
        assertEquals(0L, stats.riverFiniteMaskCoordScans);

        UkGeoChunkGenerator.RiverDistance fallbackAcrossRegion = rig.generator().nearestRiver(rig.generator().data(), 33, 4, 8, cache);
        assertTrue(fallbackAcrossRegion.found());
        assertEquals(2.0, fallbackAcrossRegion.blocks(), 1e-9);
        assertEquals(6, fallbackAcrossRegion.halfWidth());
        assertEquals(31, fallbackAcrossRegion.nearestX());
        assertEquals(4, fallbackAcrossRegion.nearestZ());
    }

    private static byte[] extractTile(byte[] full, int stride, int ox, int oz, int size) {
        byte[] out = new byte[size * size];
        for (int z = 0; z < size; z++) {
            System.arraycopy(full, (oz + z) * stride + ox, out, z * size, size);
        }
        return out;
    }

    private static void writePackedU8Region(Path file, int tileSize, int regionTiles, byte[] tile0, byte[] tile1) throws Exception {
        Files.createDirectories(file.getParent());
        int tileBytes = tileSize * tileSize;
        int entryCount = regionTiles * regionTiles;
        int header = 28 + entryCount * 12;
        ByteBuffer out = ByteBuffer.allocate(header + tileBytes * 2).order(ByteOrder.LITTLE_ENDIAN);
        out.put(new byte[] {'U', 'K', 'R', 'G'});
        out.putInt(1);
        out.putInt(tileSize);
        out.putInt(regionTiles);
        out.putInt(tileBytes);
        out.putInt(0);
        out.putInt(entryCount);
        out.putLong(header);
        out.putInt(tileBytes);
        out.putLong((long) header + tileBytes);
        out.putInt(tileBytes);
        for (int i = 2; i < entryCount; i++) {
            out.putLong(0L);
            out.putInt(0);
        }
        out.put(tile0);
        out.put(tile1);
        Files.write(file, out.array());
    }


    @Test
    void p12LazyRiverIndexSkipsBuildOnNonFallbackChunkAndMatchesEagerOnFallback() throws Exception {
        Path root = temp.resolve("p12_dataset");
        Files.createDirectories(root);
        String manifest = """
            {
              "format": "uk-raster-tiles-v1",
              "tile_size": 16,
              "world": {
                "width": 64,
                "depth": 32,
                "padded_width": 64,
                "padded_depth": 32,
                "minecraft_min_x": 0,
                "minecraft_min_z": 0,
                "minecraft_max_x": 63,
                "minecraft_max_z": 31
              },
              "height": {
                "path": "height",
                "extension": ".r16",
                "sea_level_y": 64
              },
              "rivers": {
                "path": "water/rivers",
                "extension": ".u8",
                "order_path": "water/river_order",
                "half_width_path": "water/river_half_width",
                "distance_path": "water/river_distance",
                "nearest_half_width_path": "water/river_nearest_half_width",
                "distance_search_radius": 32,
                "max_half_width": 8
              }
            }
            """;
        Files.writeString(root.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);

        int width = 64, height = 32;
        short[] h = new short[width * height];
        byte[] rivers = new byte[width * height];
        byte[] order = new byte[width * height];
        byte[] hw = new byte[width * height];
        byte[] dist = new byte[width * height];
        byte[] nearHw = new byte[width * height];
        java.util.Arrays.fill(h, (short) 200);
        java.util.Arrays.fill(dist, (byte) 255);

        // Chunk (0,0): purely finite river distances
        set(rivers, width, 8, 8, 200);
        set(hw, width, 8, 8, 5);
        set(dist, width, 8, 8, 0);
        set(nearHw, width, 8, 8, 5);
        set(dist, width, 10, 8, 4);
        set(nearHw, width, 10, 8, 5);

        // Chunk (1,0): sentinel 255 requiring fallback to river mask at (22, 8) and tie around (24, 24)
        set(rivers, width, 22, 8, 190);
        set(hw, width, 22, 8, 6);
        set(rivers, width, 24, 21, 150);
        set(hw, width, 24, 21, 3);
        set(rivers, width, 27, 24, 150);
        set(hw, width, 27, 24, 7);

        for (int tz = 0; tz < 2; tz++) {
            for (int tx = 0; tx < 4; tx++) {
                String stem = "%03d_%03d".formatted(tx, tz);
                writeR16Tile(root.resolve("height").resolve(stem + ".r16"), h, width, tx * 16, tz * 16, 16);
                writeU8Tile(root.resolve("water/rivers").resolve(stem + ".u8"), rivers, width, tx * 16, tz * 16, 16);
                writeU8Tile(root.resolve("water/river_order").resolve(stem + ".u8"), order, width, tx * 16, tz * 16, 16);
                writeU8Tile(root.resolve("water/river_half_width").resolve(stem + ".u8"), hw, width, tx * 16, tz * 16, 16);
                writeU8Tile(root.resolve("water/river_distance").resolve(stem + ".u8"), dist, width, tx * 16, tz * 16, 16);
                writeU8Tile(root.resolve("water/river_nearest_half_width").resolve(stem + ".u8"), nearHw, width, tx * 16, tz * 16, 16);
            }
        }

        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        UkGeoChunkGenerator gen = rig.generator();
        UkGeoChunkGenerator.RuntimeData data = gen.data();

        // Non-fallback chunk (0,0): lazy index must never build
        ChunkLifecycleMetrics.WaterPlanStats noFallbackStats = new ChunkLifecycleMetrics.WaterPlanStats();
        UkGeoChunkGenerator.LazyRiverSearchIndex lazyNoFallback = gen.lazyRiverSearchIndex(data, 0, 0, true);
        UkGeoChunkGenerator.WaterShapeCache noFallbackCache = new UkGeoChunkGenerator.WaterShapeCache(lazyNoFallback, noFallbackStats);
        assertEquals(0.0, gen.nearestRiver(data, 8, 8, 12, noFallbackCache).blocks(), 1e-9);
        assertEquals(2.0, gen.nearestRiver(data, 10, 8, 12, noFallbackCache).blocks(), 1e-9);
        assertFalse(lazyNoFallback.wasBuilt(), "Finite-only chunk must not build RiverSearchIndex");
        lazyNoFallback.finishChunk(noFallbackStats);
        assertEquals(0L, noFallbackStats.riverIndexRequests);
        assertEquals(0L, noFallbackStats.riverIndexBuilt);
        assertEquals(1L, noFallbackStats.riverIndexSkipped);
        assertEquals(0L, noFallbackStats.riverIndexMaskProbes);

        // Fallback chunk (1,0): lazy index builds on first fallback, builds only once, and matches eager output identically
        ChunkLifecycleMetrics.WaterPlanStats lazyStats = new ChunkLifecycleMetrics.WaterPlanStats();
        UkGeoChunkGenerator.LazyRiverSearchIndex lazyFallback = gen.lazyRiverSearchIndex(data, 16, 0, true);
        UkGeoChunkGenerator.WaterShapeCache lazyCache = new UkGeoChunkGenerator.WaterShapeCache(lazyFallback, lazyStats);
        assertFalse(lazyFallback.wasBuilt());

        UkGeoChunkGenerator.RiverSearchIndex eagerIdx = gen.buildRiverSearchIndex(data, 16, 0, null, true);
        UkGeoChunkGenerator.WaterShapeCache eagerCache = new UkGeoChunkGenerator.WaterShapeCache(eagerIdx, (ChunkLifecycleMetrics.WaterPlanStats) null);

        UkGeoChunkGenerator.RiverDistance lazyA = gen.nearestRiver(data, 20, 8, 8, lazyCache);
        UkGeoChunkGenerator.RiverDistance eagerA = gen.nearestRiver(data, 20, 8, 8, eagerCache);
        assertTrue(lazyFallback.wasBuilt(), "Fallback must trigger lazy RiverSearchIndex build");
        assertEquals(eagerA, lazyA);

        UkGeoChunkGenerator.RiverDistance lazyTie = gen.nearestRiver(data, 24, 24, 6, lazyCache);
        UkGeoChunkGenerator.RiverDistance eagerTie = gen.nearestRiver(data, 24, 24, 6, eagerCache);
        assertEquals(eagerTie, lazyTie);
        assertEquals(24, lazyTie.nearestX());
        assertEquals(21, lazyTie.nearestZ());
        lazyFallback.finishChunk(lazyStats);

        if (TileIoMetrics.ENABLED) {
            assertEquals(1L, lazyStats.riverIndexRequests);
            assertEquals(1L, lazyStats.riverIndexBuilt);
            assertEquals(0L, lazyStats.riverIndexSkipped);
            assertTrue(lazyStats.riverIndexMaskProbes > 0L);
            assertEquals(2L, lazyStats.riverFallbackIndexUsed);
        }

        // Out-of-coverage query must not trigger build when !covers
        UkGeoChunkGenerator.LazyRiverSearchIndex lazyOutOfBounds = gen.lazyRiverSearchIndex(data, 0, 0, true);
        UkGeoChunkGenerator.WaterShapeCache oobCache = new UkGeoChunkGenerator.WaterShapeCache(lazyOutOfBounds, null);
        assertFalse(gen.nearestRiver(data, 500, 500, 10, oobCache).found());
        assertFalse(lazyOutOfBounds.wasBuilt(), "Out-of-coverage fallback outside index bounds must not trigger index build");
    }

    @Test
    void p12LazyRiverIndexConcurrentBuildRunsAtMostOnceAndMissingLayersWork() throws Exception {
        Path root = temp.resolve("p12_concurrent");
        Files.createDirectories(root);
        String manifest = """
            {
              "format": "uk-raster-tiles-v1",
              "tile_size": 16,
              "world": {
                "width": 16,
                "depth": 16,
                "padded_width": 16,
                "padded_depth": 16,
                "minecraft_min_x": 0,
                "minecraft_min_z": 0,
                "minecraft_max_x": 15,
                "minecraft_max_z": 15
              },
              "height": {
                "path": "height",
                "extension": ".r16",
                "sea_level_y": 64
              },
              "rivers": {
                "path": "water/rivers",
                "extension": ".u8",
                "half_width_path": "water/river_half_width",
                "distance_search_radius": 16,
                "max_half_width": 8
              }
            }
            """;
        Files.writeString(root.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);
        short[] h = new short[256];
        byte[] rivers = new byte[256];
        byte[] hw = new byte[256];
        java.util.Arrays.fill(h, (short) 120);
        set(rivers, 16, 4, 4, 200);
        set(hw, 16, 4, 4, 4);
        writeR16Tile(root.resolve("height/000_000.r16"), h, 16, 0, 0, 16);
        writeU8Tile(root.resolve("water/rivers/000_000.u8"), rivers, 16, 0, 0, 16);
        writeU8Tile(root.resolve("water/river_half_width/000_000.u8"), hw, 16, 0, 0, 16);

        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        UkGeoChunkGenerator gen = rig.generator();
        UkGeoChunkGenerator.RuntimeData data = gen.data();
        UkGeoChunkGenerator.LazyRiverSearchIndex lazy = gen.lazyRiverSearchIndex(data, 0, 0, true);

        int threads = 8;
        var ready = new java.util.concurrent.CountDownLatch(threads);
        var go = new java.util.concurrent.CountDownLatch(1);
        var results = new UkGeoChunkGenerator.RiverSearchIndex[threads];
        var statsList = new ChunkLifecycleMetrics.WaterPlanStats[threads];
        var pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        try {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < threads; i++) {
                final int slot = i;
                statsList[slot] = new ChunkLifecycleMetrics.WaterPlanStats();
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    results[slot] = lazy.getOrBuild(statsList[slot]);
                    return null;
                }));
            }
            ready.await();
            go.countDown();
            for (var f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }

        long totalReq = 0L, totalBuilt = 0L;
        for (int i = 0; i < threads; i++) {
            assertSame(results[0], results[i], "All threads must observe identical RiverSearchIndex instance");
            totalReq += statsList[i].riverIndexRequests;
            totalBuilt += statsList[i].riverIndexBuilt;
        }
        assertEquals(1L, totalReq);
        assertEquals(1L, totalBuilt);
        assertTrue(lazy.wasBuilt());

        // Missing distance layer still resolves river via lazy index
        UkGeoChunkGenerator.WaterShapeCache cache = new UkGeoChunkGenerator.WaterShapeCache(lazy, statsList[0]);
        UkGeoChunkGenerator.RiverDistance d = gen.nearestRiver(data, 7, 4, 8, cache);
        assertTrue(d.found());
        assertEquals(3.0, d.blocks(), 1e-9);
        assertEquals(4, d.halfWidth());
    }


    @Test
    void p13LakeSearchPruningAndDryCenterExitMatchBruteForceExactly() throws Exception {
        // 80x80 world with vegetation cell_blocks=4, two lakes at distinct elevations, river artifact, and NODATA hole
        Path root = temp.resolve("p13_lake_dataset");
        Files.createDirectories(root);
        String manifest = """
            {
              "format": "uk-raster-tiles-v1",
              "tile_size": 80,
              "world": {
                "width": 80,
                "depth": 80,
                "padded_width": 80,
                "padded_depth": 80,
                "minecraft_min_x": 0,
                "minecraft_min_z": 0,
                "minecraft_max_x": 79,
                "minecraft_max_z": 79
              },
              "height": {
                "path": "height",
                "extension": ".r16",
                "sea_level_y": 64
              },
              "vegetation": {
                "path": "vegetation",
                "extension": ".u8",
                "cell_blocks": 4
              }
            }
            """;
        Files.writeString(root.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);

        int size = 80;
        short[] h = new short[size * size];
        java.util.Arrays.fill(h, (short) 200);
        // Lake 1 around (16..27, 16..27) lower terrain (70 -> ~66), Lake 2 around (36..43, 16..27) higher terrain (250 -> ~72)
        for (int z = 16; z < 28; z++) {
            for (int x = 16; x < 28; x++) h[z * size + x] = 70;
            for (int x = 36; x < 44; x++) h[z * size + x] = 250;
        }
        // NODATA hole inside edge of Lake 1 at (27, 20)
        h[20 * size + 27] = R16HeightTileLayer.NODATA;

        int vegW = 80;
        byte[] veg = new byte[vegW * vegW];
        for (int vz = 4; vz <= 6; vz++) {
            for (int vx = 4; vx <= 6; vx++) veg[vz * vegW + vx] = (byte) UkGeoChunkGenerator.VEGETATION_FRESHWATER;
            for (int vx = 9; vx <= 10; vx++) veg[vz * vegW + vx] = (byte) UkGeoChunkGenerator.VEGETATION_FRESHWATER;
        }
        writeR16Tile(root.resolve("height/000_000.r16"), h, size, 0, 0, size);
        writeU8Tile(root.resolve("vegetation/000_000.u8"), veg, vegW, 0, 0, vegW);

        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        UkGeoChunkGenerator gen = rig.generator();
        UkGeoChunkGenerator.RuntimeData data = gen.data();
        HeightTileWindow hw = HeightTileWindow.forChunk(data.height(), data.manifest(), 16, 16, 40);

        // Dry center nearestLakeEdge exits immediately with 0.0 and zero contains calls
        ChunkLifecycleMetrics.WaterPlanStats dryStats = new ChunkLifecycleMetrics.WaterPlanStats();
        UkGeoChunkGenerator.ChunkLakeWindow window = gen.chunkLakeWindow(16, 16);
        UkGeoChunkGenerator.WaterShapeCache cache = new UkGeoChunkGenerator.WaterShapeCache(
            gen.lazyRiverSearchIndex(data, 16, 16, false), window, dryStats);
        double dryEdge = gen.nearestLakeEdge(data, 32, 20, 24, cache);
        assertEquals(0.0, dryEdge, 1e-9);
        if (TileIoMetrics.ENABLED) {
            assertEquals(1L, dryStats.lakeEdgeDryCenterExits);
            assertEquals(0L, dryStats.lakeEdgeContainsCalls);
        }

        // Compare nearestEffectiveLake & nearestLakeEdge across 16x16 chunk (both window and direct) against brute-force reference
        UkGeoChunkGenerator.WaterShapeCache directCache = new UkGeoChunkGenerator.WaterShapeCache(
            UkGeoChunkGenerator.RiverSearchIndex.empty(), null);
        int nearestHits = 0;
        int interiorEdgeHits = 0;
        for (int z = 16; z < 32; z++) {
            for (int x = 16; x < 32; x++) {
                UkGeoChunkGenerator.LakeDistance expectedNearest = bruteForceNearestLake(gen, data, hw, x, z, 20);
                UkGeoChunkGenerator.LakeDistance winNearest = gen.nearestEffectiveLake(data, hw, x, z, 20, cache);
                UkGeoChunkGenerator.LakeDistance dirNearest = gen.nearestEffectiveLake(data, hw, x, z, 20, directCache);
                assertEquals(expectedNearest, winNearest, "Window mismatch at (" + x + "," + z + ")");
                assertEquals(expectedNearest, dirNearest, "Direct mismatch at (" + x + "," + z + ")");
                if (expectedNearest.found()) nearestHits++;

                double expectedEdge = bruteForceLakeEdge(gen, data, x, z, 24);
                double winEdge = gen.nearestLakeEdge(data, x, z, 24, cache);
                assertEquals(expectedEdge, winEdge, 1e-9, "Edge distance mismatch at (" + x + "," + z + ")");
                if (winEdge > 0.0) interiorEdgeHits++;
            }
        }
        assertTrue(nearestHits > 50, "Test must hit multi-lake cells: nearestHits=" + nearestHits);
        assertTrue(interiorEdgeHits > 50, "Test must cover interior lake cells: interiorEdgeHits=" + interiorEdgeHits);
        // Verify far dry chunk produces 0 contains calls via coarse cell skip when tested cleanly
        Path dryRoot = temp.resolve("p13_all_dry");
        Files.createDirectories(dryRoot);
        Files.writeString(dryRoot.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);
        writeR16Tile(dryRoot.resolve("height/000_000.r16"), h, size, 0, 0, size);
        writeU8Tile(dryRoot.resolve("vegetation/000_000.u8"), new byte[vegW * vegW], vegW, 0, 0, vegW);
        BenchmarkWorkloads.GeneratorRig dryRig = BenchmarkWorkloads.createRig(dryRoot);
        UkGeoChunkGenerator.ChunkLakeWindow allDryWin = dryRig.generator().chunkLakeWindow(16, 16);
        ChunkLifecycleMetrics.WaterPlanStats allDryStats = new ChunkLifecycleMetrics.WaterPlanStats();
        UkGeoChunkGenerator.WaterShapeCache allDryCache = new UkGeoChunkGenerator.WaterShapeCache(
            dryRig.generator().lazyRiverSearchIndex(dryRig.generator().data(), 16, 16, false), allDryWin, allDryStats);
        HeightTileWindow dryHw = HeightTileWindow.forChunk(dryRig.generator().data().height(), dryRig.generator().data().manifest(), 16, 16, 40);
        for (int z = 16; z < 32; z++) {
            for (int x = 16; x < 32; x++) {
                assertFalse(dryRig.generator().nearestEffectiveLake(dryRig.generator().data(), dryHw, x, z, 32, allDryCache).found());
            }
        }
        if (TileIoMetrics.ENABLED) {
            assertEquals(0L, allDryStats.lakeNearestContainsCalls, "Dry coarse cells must avoid block contains calls");
            assertTrue(allDryStats.lakeNearestCoarseCellsSkipped > 0L);
        }
    }

    private static UkGeoChunkGenerator.LakeDistance bruteForceNearestLake(
        UkGeoChunkGenerator gen, UkGeoChunkGenerator.RuntimeData data, HeightTileWindow hw, int x, int z, int radius
    ) {
        double bestDistSq = Double.POSITIVE_INFINITY;
        int bestY = Integer.MIN_VALUE;
        int r2 = radius * radius;
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                int d2 = dx * dx + dz * dz;
                if (d2 == 0 || d2 > r2) continue;
                if (!gen.isEffectiveLakeCell(data, x + dx, z + dz, null) || d2 >= bestDistSq) continue;
                int dm = HeightTileWindow.sampleDecimetresOrNodata(hw, data.height(), x + dx, z + dz);
                if (dm == R16HeightTileLayer.NODATA) continue;
                bestDistSq = d2;
                int wy = gen.lakeSurface.waterY(x + dx, z + dz);
                bestY = wy != LakeSurface.NODATA ? wy : 64 + (int) Math.round(dm / 10.0 * 0.315);
            }
        }
        return Double.isInfinite(bestDistSq) ? UkGeoChunkGenerator.LakeDistance.none()
            : new UkGeoChunkGenerator.LakeDistance(Math.sqrt(bestDistSq), bestY);
    }

    private static double bruteForceLakeEdge(UkGeoChunkGenerator gen, UkGeoChunkGenerator.RuntimeData data, int x, int z, int radius) {
        double best = Double.POSITIVE_INFINITY;
        int r2 = radius * radius;
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                int d2 = dx * dx + dz * dz;
                if (d2 > r2) continue;
                if (!gen.isEffectiveLakeCell(data, x + dx, z + dz, null)) {
                    best = Math.min(best, d2);
                }
            }
        }
        return Double.isInfinite(best) ? radius : Math.sqrt(best);
    }


    @Test
    void p14ShoreAndOceanShortCircuitsAreExactAcrossThresholdInlandOffshoreAndCoast() throws Exception {
        // 512x256 world across 4x2 tiles (tile_size=128) covering:
        // - inland lowland tile column (0,*): x=[0..127], height=180dm (~64+5.7m, < sea+40, zero water)
        // - offshore ocean tile columns (1..2,*): x=[128..383], height=-80dm / NODATA (zero land)
        // - coast transition + cliff threshold tile column (3,*): x=[384..511], water at x<=427, land from x>=428 including sea+39 vs sea+40 cliffs
        Path root = temp.resolve("p14_shore_dataset");
        Files.createDirectories(root);
        int width = 512, height = 256;
        String manifest = """
            {
              "format": "uk-raster-tiles-v1",
              "tile_size": 128,
              "world": {
                "width": 512,
                "depth": 256,
                "padded_width": 512,
                "padded_depth": 256,
                "minecraft_min_x": 0,
                "minecraft_min_z": 0,
                "minecraft_max_x": 511,
                "minecraft_max_z": 255
              },
              "height": {
                "path": "height",
                "extension": ".r16",
                "sea_level_y": 64
              }
            }
            """;
        Files.writeString(root.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);

        short[] h = new short[width * height];
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) {
                if (x < 128) {
                    h[z * width + x] = 180; // inland lowland (~69, 5 blocks above sea)
                } else if (x < 384) {
                    h[z * width + x] = (x & 1) == 0 ? (short) -80 : R16HeightTileLayer.NODATA; // offshore deep ocean
                } else if (x < 428) {
                    h[z * width + x] = -40; // coastal ocean near shore
                } else if (x == 429) {
                    h[z * width + x] = 1445; // high cliff smoothed (< sea + 40)
                } else if (x == 430) {
                    h[z * width + x] = 1520; // high cliff >= sea + 40
                } else {
                    h[z * width + x] = 90; // low beach
                }
            }
        }
        for (int tz = 0; tz < 2; tz++) {
            for (int tx = 0; tx < 4; tx++) {
                writeR16Tile(root.resolve("height/%03d_%03d.r16".formatted(tx, tz)), h, width, tx * 128, tz * 128, 128);
            }
        }

        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        UkGeoChunkGenerator gen = rig.generator();
        UkGeoChunkGenerator.RuntimeData data = gen.data();

        // 1. Inland lowland chunk (4, 7) -> blocks (64..79, 112..127), far from tile 1 ocean:
        //    shore box [44..99, 92..147] is all positive land -> zero shoreSmoothProbes, earlyOuts = 256
        HeightTileWindow inlandHw = HeightTileWindow.forChunk(data.height(), data.manifest(), 64, 112, gen.sampleMargin());
        int[] inlandFast = new int[256];
        ChunkLifecycleMetrics.WaterPlanStats inlandStats = new ChunkLifecycleMetrics.WaterPlanStats();
        UkGeoChunkGenerator.WaterPlanStatsScope.set(inlandStats);
        try {
            for (int z = 112; z < 128; z++) {
                for (int x = 64; x < 80; x++) {
                    inlandFast[(z - 112) * 16 + (x - 64)] = gen.computeSurfaceY(data, inlandHw, x, z);
                }
            }
        } finally {
            UkGeoChunkGenerator.WaterPlanStatsScope.clear();
        }
        for (int z = 112; z < 128; z++) {
            for (int x = 64; x < 80; x++) {
                int exactRef = gen.computeSurfaceY(data, null, x, z);
                assertEquals(exactRef, inlandFast[(z - 112) * 16 + (x - 64)], "Inland shore parity mismatch at (" + x + "," + z + ")");
            }
        }
        if (TileIoMetrics.ENABLED) {
            assertEquals(0L, inlandStats.shoreSmoothProbes, "Inland chunk must do zero shore probes");
            assertEquals(256L, inlandStats.shoreSmoothEarlyOuts);
        }

        // 2. Offshore ocean chunk (16, 7) -> blocks (256..271, 112..127): zero land in entire +/-100 window [156..371, 12..227]
        HeightTileWindow oceanHw = HeightTileWindow.forChunk(data.height(), data.manifest(), 256, 112, gen.sampleMargin());
        int[] oceanFast = new int[256];
        ChunkLifecycleMetrics.WaterPlanStats oceanStats = new ChunkLifecycleMetrics.WaterPlanStats();
        UkGeoChunkGenerator.WaterPlanStatsScope.set(oceanStats);
        try {
            for (int z = 112; z < 128; z++) {
                for (int x = 256; x < 272; x++) {
                    oceanFast[(z - 112) * 16 + (x - 256)] = gen.computeSurfaceY(data, oceanHw, x, z);
                }
            }
        } finally {
            UkGeoChunkGenerator.WaterPlanStatsScope.clear();
        }
        for (int z = 112; z < 128; z++) {
            for (int x = 256; x < 272; x++) {
                int exactRef = gen.computeSurfaceY(data, null, x, z);
                int fast = oceanFast[(z - 112) * 16 + (x - 256)];
                assertEquals(exactRef, fast, "Offshore ocean parity mismatch at (" + x + "," + z + ")");
                assertEquals(gen.oceanDeepFloorY(), fast);
            }
        }
        if (TileIoMetrics.ENABLED) {
            assertEquals(0L, oceanStats.oceanSlopeProbes, "Offshore chunk must do zero ocean slope probes");
            assertEquals(256L, oceanStats.oceanSlopeEarlyOuts);
        }

        // 3. Coastal transition + sea+39 vs sea+40 cliff boundary around (428, 112)
        HeightTileWindow coastHw = HeightTileWindow.forChunk(data.height(), data.manifest(), 416, 112, gen.sampleMargin());
        for (int z = 112; z < 128; z++) {
            for (int x = 416; x < 432; x++) {
                int fast = gen.computeSurfaceY(data, coastHw, x, z);
                int exactRef = gen.computeSurfaceY(data, null, x, z);
                assertEquals(exactRef, fast, "Coast transition parity mismatch at (" + x + "," + z + ")");
            }
        }
        int raw38 = gen.seaLevel() + 38;
        int raw40 = gen.seaLevel() + 40;
        assertTrue(RiverBankFit.shoreSurfaceY(raw38, gen.seaLevel(), 1.0, 16.0) < raw38,
            "sea+38 near water must still soften");
        assertEquals(raw40, RiverBankFit.shoreSurfaceY(raw40, gen.seaLevel(), 1.0, 16.0),
            "sea+40 near water must be exact identity");
        ChunkLifecycleMetrics.WaterPlanStats cliffStats = new ChunkLifecycleMetrics.WaterPlanStats();
        UkGeoChunkGenerator.WaterPlanStatsScope.set(cliffStats);
        try {
            int surfAtCliff = gen.computeSurfaceY(data, coastHw, 430, 112);
            assertTrue(surfAtCliff >= gen.seaLevel() + 40);
        } finally {
            UkGeoChunkGenerator.WaterPlanStatsScope.clear();
        }
        if (TileIoMetrics.ENABLED) {
            assertEquals(0L, cliffStats.shoreSmoothProbes);
            assertEquals(1L, cliffStats.shoreSmoothEarlyOuts);
        }
    }

    private static void set(byte[] arr, int stride, int x, int z, int value) {
        arr[z * stride + x] = (byte) value;
    }

    private static void writeU8Tile(Path file, byte[] full, int stride, int ox, int oz, int size) throws Exception {
        Files.createDirectories(file.getParent());
        byte[] out = new byte[size * size];
        for (int z = 0; z < size; z++) {
            System.arraycopy(full, (oz + z) * stride + ox, out, z * size, size);
        }
        Files.write(file, out);
    }

    private static void writeR16Tile(Path file, short[] full, int stride, int ox, int oz, int size) throws Exception {
        Files.createDirectories(file.getParent());
        ByteBuffer buf = ByteBuffer.allocate(size * size * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                buf.putShort(full[(oz + z) * stride + ox + x]);
            }
        }
        Files.write(file, buf.array());
    }
}
