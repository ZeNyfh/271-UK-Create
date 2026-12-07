package com.ukgeo.worldgen;

import com.mojang.serialization.Lifecycle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.Deflater;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;

/**
 * Repeatable benchmark fixtures, exact uk_geological_create configuration,
 * and frozen workload coordinates for P0-P5 verification.
 */
final class BenchmarkWorkloads {
    static final long AUDITED_SEED = -2497759359217841512L;
    static final int MIN_Y = -128;
    static final int GEN_DEPTH = 768;
    static final int SEA_LEVEL_Y = 64;
    static final double HEIGHT_SCALE = 0.27;
    static final double LOWLAND_EXTRA_SCALE = 0.045;
    static final double LOWLAND_CEILING_METRES = 120.0;
    static final double HIGHLAND_SCALE = 0.3;
    static final double HIGHLAND_START_METRES = 120.0;
    static final double HIGHLAND_FULL_METRES = 750.0;
    static final int HIGHLAND_SMOOTHING_RADIUS = 20;
    static final int NODATA_SURFACE_Y = 48;
    static final int RIVER_WIDEN_RADIUS = 0;
    static final int RIVER_CARVE_DEPTH = 4;
    static final int FALLBACK_HEIGHT = 72;

    record NamedChunk(String label, String category, int chunkX, int chunkZ) {
        ChunkPos pos() {
            return new ChunkPos(chunkX, chunkZ);
        }
    }

    /**
     * Frozen synthetic workload chunks inside the 512x512 (-256..255) fixture dataset.
     * Coordinates are invariant across commits so P1-P3 comparisons run identically.
     */
    static final List<NamedChunk> SYNTHETIC_WORKLOAD = List.of(
        new NamedChunk("river_core", "water_river", 0, 2),
        new NamedChunk("river_radius_edge", "water_river", 2, 2),
        new NamedChunk("river_sentinel_255", "water_river", 0, -6),
        new NamedChunk("river_missing_width", "water_river", 1, -6),
        new NamedChunk("river_missing_tile_fallback", "water_river", -2, -9),
        new NamedChunk("lake_core", "water_lake", -8, 2),
        new NamedChunk("lake_edge", "water_lake", -6, 2),
        new NamedChunk("lake_artifact_corridor", "water_lake", 0, 7),
        new NamedChunk("coast_transition", "water_coast", 10, -4),
        new NamedChunk("offshore_ocean", "water_coast", 12, -4),
        new NamedChunk("mountain_peak", "terrain_mountain", -12, -12),
        new NamedChunk("woodland_edge", "biome_woodland", -4, 8),
        new NamedChunk("woodland_pale_eryri", "biome_woodland", -10, -8),
        new NamedChunk("cave_heavy_sulfur", "cave_sulfur", 2, -13),
        new NamedChunk("tile_seam_west", "seam", 3, 4),
        new NamedChunk("tile_seam_east", "seam", 4, 4)
    );

    /**
     * Frozen GB workload chunks (6 audit coordinates + pilot-selected coast, woodland, and cave-heavy chunks).
     * NOTE: Only valid for river parity/benchmarks when paired with an active-server verified copy of uk_world_data.
     */
    static final List<NamedChunk> GB_WORKLOAD = List.of(
        new NamedChunk("thames_river", "water_river", Math.floorDiv(6442, 16), Math.floorDiv(12373, 16)),
        new NamedChunk("prior_pregen", "mixed", Math.floorDiv(-8000, 16), Math.floorDiv(10700, 16)),
        new NamedChunk("mountain_highland", "terrain_mountain", Math.floorDiv(-13344, 16), Math.floorDiv(-34288, 16)),
        new NamedChunk("lough_neagh_lake", "water_lake", Math.floorDiv(-26254, 16), Math.floorDiv(-14832, 16)),
        new NamedChunk("spawn_mixed", "mixed", Math.floorDiv(-26301, 16), Math.floorDiv(-14619, 16)),
        new NamedChunk("vale_of_glamorgan", "cave_sulfur", Math.floorDiv(-11960, 16), Math.floorDiv(12915, 16)),
        new NamedChunk("north_sea_coast_edge", "water_coast", 908, 312),
        new NamedChunk("north_sea_offshore", "water_coast", 909, 312),
        new NamedChunk("kent_woodland_edge", "biome_woodland", 613, 877),
        new NamedChunk("surrey_woodland_edge", "biome_woodland", 293, 557),
        new NamedChunk("cave_heavy_midlands_top", "cave_heavy", 4, 0),
        new NamedChunk("cave_heavy_aquifer_top", "cave_heavy", 2, 0),
        new NamedChunk("cave_heavy_west_highlands", "cave_heavy", -1125, -2188)
    );

    /** WG3.3/WG3.4 river-mouth, estuary and coastline workload: 6x6 chunks around each diagnostic site. */
    static final List<NamedChunk> ESTUARY_WORKLOAD = estuaryWorkload();

    private static List<NamedChunk> estuaryWorkload() {
        int[][] sites = {{-1895, -2623}, {2023, -5497}, {6252, 12318}, {-7748, 11206}, {14588, 3718}};
        List<NamedChunk> chunks = new java.util.ArrayList<>();
        for (int[] site : sites) {
            int cx0 = Math.floorDiv(site[0], 16) - 3;
            int cz0 = Math.floorDiv(site[1], 16) - 3;
            for (int dz = 0; dz < 6; dz++) {
                for (int dx = 0; dx < 6; dx++) {
                    chunks.add(new NamedChunk("estuary_" + site[0] + "_" + site[1], "water_estuary", cx0 + dx, cz0 + dz));
                }
            }
        }
        return List.copyOf(chunks);
    }

    record GeneratorRig(
        Registry<Biome> biomeRegistry,
        UkGeoVegetationBiomeSource biomeSource,
        UkGeoChunkGenerator generator,
        UkGeoChunkGenerator.RuntimeData runtimeData
    ) {
    }

    static LevelHeightAccessor levelHeight() {
        return LevelHeightAccessor.create(MIN_Y, GEN_DEPTH);
    }

    static GeneratorRig createRig(Path dataRoot) throws Exception {
        MappedRegistry<Biome> registry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        Map<String, Holder<Biome>> holders = new LinkedHashMap<>();
        String[] ids = {
            "ukgeo:improved_grassland",
            "ukgeo:coastal_ocean",
            "ukgeo:freshwater",
            "ukgeo:broadleaf_woodland",
            "ukgeo:conifer_woodland",
            "ukgeo:arable",
            "ukgeo:neutral_grassland",
            "ukgeo:calcareous_grassland",
            "ukgeo:acid_grassland",
            "ukgeo:wetland",
            "ukgeo:heath",
            "ukgeo:urban",
            "ukgeo:rocky",
            "ukgeo:mountains",
            "minecraft:lush_caves",
            "minecraft:deep_dark",
            "minecraft:dripstone_caves",
            "minecraft:pale_garden",
            "minecraft:dappled_forest",
            "minecraft:sulfur_caves",
            "minecraft:plains"
        };
        for (String id : ids) {
            ResourceLocation loc = ResourceLocation.parse(id);
            ResourceKey<Biome> key = ResourceKey.create(Registries.BIOME, loc);
            Biome biome = new Biome.BiomeBuilder()
                .hasPrecipitation(true)
                .temperature(0.5f)
                .downfall(0.5f)
                .specialEffects(new BiomeSpecialEffects.Builder()
                    .waterColor(0x3F76E4)
                    .waterFogColor(0x050533)
                    .fogColor(0xC0D8FF)
                    .skyColor(0x78A7FF)
                    .build())
                .mobSpawnSettings(MobSpawnSettings.EMPTY)
                .generationSettings(BiomeGenerationSettings.EMPTY)
                .build();
            holders.put(id, Registry.registerForHolder(registry, key, biome));
        }
        registry.freeze();

        Object extras = createExtraBiomes(
            holders.get("ukgeo:mountains"),
            holders.get("minecraft:lush_caves"),
            holders.get("minecraft:deep_dark"),
            holders.get("minecraft:dripstone_caves"),
            Optional.of(holders.get("minecraft:pale_garden")),
            Optional.of(holders.get("minecraft:dappled_forest")),
            Optional.of(holders.get("minecraft:sulfur_caves"))
        );

        @SuppressWarnings("unchecked")
        Constructor<UkGeoVegetationBiomeSource> ctor = (Constructor<UkGeoVegetationBiomeSource>)
            findBiomeSourceTestCtor();
        ctor.setAccessible(true);
        UkGeoVegetationBiomeSource biomeSource = ctor.newInstance(
            holders.get("ukgeo:improved_grassland"),
            holders.get("ukgeo:coastal_ocean"),
            holders.get("ukgeo:freshwater"),
            holders.get("ukgeo:broadleaf_woodland"),
            holders.get("ukgeo:conifer_woodland"),
            holders.get("ukgeo:arable"),
            holders.get("ukgeo:improved_grassland"),
            holders.get("ukgeo:neutral_grassland"),
            holders.get("ukgeo:calcareous_grassland"),
            holders.get("ukgeo:acid_grassland"),
            holders.get("ukgeo:wetland"),
            holders.get("ukgeo:heath"),
            holders.get("ukgeo:freshwater"),
            holders.get("ukgeo:urban"),
            holders.get("ukgeo:rocky"),
            Optional.of(extras),
            dataRoot
        );

        UkGeoChunkGenerator generator = new UkGeoChunkGenerator(
            biomeSource,
            Optional.empty(),
            SEA_LEVEL_Y,
            HEIGHT_SCALE,
            LOWLAND_EXTRA_SCALE,
            LOWLAND_CEILING_METRES,
            HIGHLAND_SCALE,
            HIGHLAND_START_METRES,
            HIGHLAND_FULL_METRES,
            HIGHLAND_SMOOTHING_RADIUS,
            NODATA_SURFACE_Y,
            RIVER_WIDEN_RADIUS,
            RIVER_CARVE_DEPTH,
            MIN_Y,
            GEN_DEPTH,
            FALLBACK_HEIGHT,
            dataRoot
        );

        var dataMethod = UkGeoChunkGenerator.class.getDeclaredMethod("data");
        dataMethod.setAccessible(true);
        UkGeoChunkGenerator.RuntimeData runtime = (UkGeoChunkGenerator.RuntimeData) dataMethod.invoke(generator);
        if (runtime == null) {
            throw new IllegalStateException("Failed to load UKGeo RuntimeData from " + dataRoot);
        }
        return new GeneratorRig(registry, biomeSource, generator, runtime);
    }

    private static Constructor<?> findBiomeSourceTestCtor() {
        for (Constructor<?> c : UkGeoVegetationBiomeSource.class.getDeclaredConstructors()) {
            Class<?>[] params = c.getParameterTypes();
            if (params.length == 17 && params[16] == Path.class) {
                return c;
            }
        }
        throw new IllegalStateException("UkGeoVegetationBiomeSource test constructor not found");
    }

    private static Object createExtraBiomes(
        Holder<Biome> mountains,
        Holder<Biome> lushCaves,
        Holder<Biome> deepDark,
        Holder<Biome> dripstoneCaves,
        Optional<Holder<Biome>> paleGarden,
        Optional<Holder<Biome>> dappledForest,
        Optional<Holder<Biome>> sulfurCaves
    ) throws Exception {
        Class<?> extraClass = Class.forName("com.ukgeo.worldgen.UkGeoVegetationBiomeSource$ExtraBiomes");
        Constructor<?> ctor = extraClass.getDeclaredConstructors()[0];
        ctor.setAccessible(true);
        return ctor.newInstance(mountains, lushCaves, deepDark, dripstoneCaves, paleGarden, dappledForest, sulfurCaves);
    }

    static Path buildSyntheticFullStackDataset(Path root) throws IOException {
        final int size = 512;
        final int tileSize = 64;
        final int tilesPerAxis = size / tileSize;
        final int regionTiles = 2;
        final int minX = -256;
        final int minZ = -256;

        Files.createDirectories(root.resolve("height/regions"));
        Files.createDirectories(root.resolve("vegetation/regions"));
        Files.createDirectories(root.resolve("biome_regions/regions"));
        Files.createDirectories(root.resolve("geology/surface/regions"));
        for (String ore : List.of("coal", "iron", "copper", "zinc", "gold")) {
            Files.createDirectories(root.resolve("ores/" + ore + "/regions"));
        }
        for (String sub : List.of(
            "water/rivers", "water/river_order", "water/river_half_width",
            "water/river_distance", "water/river_nearest_half_width",
            "water/river_reach_id", "water/river_station_id",
            "water/river_water_y", "water/river_flow_azimuth"
        )) {
            Files.createDirectories(root.resolve(sub));
        }

        String manifest = """
            {
              "format": "uk-raster-tiles-v1",
              "tile_size": 64,
              "world": {
                "width": 512,
                "depth": 512,
                "padded_width": 512,
                "padded_depth": 512,
                "minecraft_min_x": -256,
                "minecraft_min_z": -256,
                "minecraft_max_x": 255,
                "minecraft_max_z": 255
              },
              "georeferencing": {
                "crs": "EPSG:27700",
                "bng_min_easting": 240000.0,
                "bng_min_northing": 140000.0,
                "bng_max_easting": 360000.0,
                "bng_max_northing": 400000.0
              },
              "height": {
                "path": "height",
                "extension": ".r16",
                "sea_level_y": 64,
                "storage": "regions",
                "region_path": "height/regions",
                "region_extension": ".r16rg",
                "region_tiles": 2,
                "missing_tile": -32768
              },
              "ore_layers": {
                "coal": { "path": "ores/coal", "extension": ".u8", "storage": "regions", "region_path": "ores/coal/regions", "region_extension": ".u8rg", "region_tiles": 2, "missing_tile": 0 },
                "iron": { "path": "ores/iron", "extension": ".u8", "storage": "regions", "region_path": "ores/iron/regions", "region_extension": ".u8rg", "region_tiles": 2, "missing_tile": 0 },
                "copper": { "path": "ores/copper", "extension": ".u8", "storage": "regions", "region_path": "ores/copper/regions", "region_extension": ".u8rg", "region_tiles": 2, "missing_tile": 0 },
                "zinc": { "path": "ores/zinc", "extension": ".u8", "storage": "regions", "region_path": "ores/zinc/regions", "region_extension": ".u8rg", "region_tiles": 2, "missing_tile": 0 },
                "gold": { "path": "ores/gold", "extension": ".u8", "storage": "regions", "region_path": "ores/gold/regions", "region_extension": ".u8rg", "region_tiles": 2, "missing_tile": 0 }
              },
              "surface_geology": {
                "path": "geology/surface",
                "extension": ".u8",
                "storage": "regions",
                "region_path": "geology/surface/regions",
                "region_extension": ".u8rg",
                "region_tiles": 2,
                "missing_tile": 0,
                "classes": {
                  "0": { "name": "default", "block": "minecraft:stone", "fallback_block": "minecraft:stone" },
                  "1": { "name": "chalk", "block": "minecraft:calcite", "fallback_block": "minecraft:calcite" },
                  "3": { "name": "granite", "block": "minecraft:granite", "fallback_block": "minecraft:granite" },
                  "8": { "name": "sandstone", "block": "minecraft:sandstone", "fallback_block": "minecraft:sandstone" },
                  "12": { "name": "peat", "block": "minecraft:mud", "fallback_block": "minecraft:dirt" }
                }
              },
              "vegetation": {
                "path": "vegetation",
                "extension": ".u8",
                "cell_blocks": 4,
                "storage": "regions",
                "region_path": "vegetation/regions",
                "region_extension": ".u8rg",
                "region_tiles": 2,
                "missing_tile": 0
              },
              "biome_regions": {
                "path": "biome_regions",
                "extension": ".u8",
                "cell_blocks": 32,
                "storage": "regions",
                "region_path": "biome_regions/regions",
                "region_extension": ".u8rg",
                "region_tiles": 2,
                "missing_tile": 0
              },
              "rivers": {
                "path": "water/rivers",
                "extension": ".u8",
                "order_path": "water/river_order",
                "half_width_path": "water/river_half_width",
                "distance_path": "water/river_distance",
                "nearest_half_width_path": "water/river_nearest_half_width",
                "distance_search_radius": 32,
                "max_half_width": 20,
                "station_schema_version": 1,
                "reach_id_path": "water/river_reach_id",
                "reach_id_extension": ".u32",
                "station_id_path": "water/river_station_id",
                "station_id_extension": ".u16",
                "water_y_path": "water/river_water_y",
                "water_y_extension": ".r16",
                "flow_azimuth_path": "water/river_flow_azimuth",
                "flow_azimuth_extension": ".u8"
              }
            }
            """;
        Files.writeString(root.resolve("manifest.json"), manifest, StandardCharsets.UTF_8);

        int cells = size * size;
        short[] height = new short[cells];
        byte[] geology = new byte[cells];
        byte[] coal = new byte[cells];
        byte[] iron = new byte[cells];
        byte[] copper = new byte[cells];
        byte[] zinc = new byte[cells];
        byte[] gold = new byte[cells];
        byte[] rivers = new byte[cells];
        byte[] riverOrder = new byte[cells];
        byte[] riverHw = new byte[cells];
        byte[] riverDist = new byte[cells];
        byte[] riverNearHw = new byte[cells];
        int[] reachId = new int[cells];
        short[] stationId = new short[cells];
        short[] waterY = new short[cells];
        byte[] azimuth = new byte[cells];

        int vegGridSize = 512;
        byte[] veg = new byte[vegGridSize * vegGridSize];
        byte[] biomeRegions = new byte[vegGridSize * vegGridSize];

        for (int gz = 0; gz < size; gz++) {
            int z = minZ + gz;
            for (int gx = 0; gx < size; gx++) {
                int x = minX + gx;
                int idx = gz * size + gx;

                int hDm;
                if (x >= 176) {
                    hDm = -32768;
                } else if (x >= 152) {
                    hDm = Math.max(5, (176 - x) * 15);
                } else if (x <= -140 && z <= -140) {
                    double dx = x + 190;
                    double dz = z + 190;
                    hDm = (int) Math.round(6200.0 - Math.sqrt(dx * dx + dz * dz) * 18.0);
                } else if (x >= 16 && x < 96 && z >= -224 && z < -160) {
                    hDm = 1550 + ((x * 7 + z * 11) & 63);
                } else {
                    hDm = 280 + (int) Math.round(90.0 * Math.sin(x * 0.04) * Math.cos(z * 0.04));
                }
                height[idx] = (short) hDm;

                if (x >= 16 && x < 96 && z >= -224 && z < -160) {
                    geology[idx] = 1;
                    coal[idx] = (byte) (((x + z) & 7) == 0 ? 180 : 40);
                    iron[idx] = (byte) (((x * 3 + z) & 7) == 0 ? 160 : 30);
                    copper[idx] = (byte) (z > 160 ? 140 : 20);
                    zinc[idx] = (byte) (x > 32 ? 120 : 15);
                } else if (x <= -140 && z <= -140) {
                    geology[idx] = 3;
                    gold[idx] = (byte) (((x + z) & 15) == 0 ? 150 : 10);
                } else if (x >= 120 && x < 176) {
                    geology[idx] = 8;
                } else {
                    geology[idx] = (byte) (((x ^ z) & 15) == 0 ? 12 : 0);
                }

                riverDist[idx] = (byte) 255;
                waterY[idx] = (short) RiverStationColumn.WATER_NODATA;

                if (z >= -40 && z <= 140 && x >= -40 && x <= 56) {
                    int d = Math.abs(x - 8);
                    if (d <= 4) {
                        rivers[idx] = 1;
                        riverOrder[idx] = 5;
                        riverHw[idx] = 4;
                    }
                    if (d <= 30) {
                        riverDist[idx] = (byte) Math.min(254, d * 2);
                        riverNearHw[idx] = 4;
                        reachId[idx] = 101;
                        stationId[idx] = (short) (z + 100);
                        waterY[idx] = 68;
                        azimuth[idx] = (byte) 128;
                    }
                }

                if (z >= -120 && z <= -64 && x >= -16 && x <= 40) {
                    int d = Math.abs(x - 6);
                    if (d <= 2) {
                        rivers[idx] = 1;
                        riverOrder[idx] = 3;
                        riverHw[idx] = 2;
                    }
                    if (x < 16) {
                        riverDist[idx] = (byte) 255;
                        riverNearHw[idx] = 2;
                    } else if (d <= 24) {
                        riverDist[idx] = (byte) Math.min(254, d * 2);
                        riverNearHw[idx] = 0;
                    }
                    if (d <= 6) {
                        reachId[idx] = 202;
                        stationId[idx] = (short) (z + 200);
                        waterY[idx] = 69;
                        azimuth[idx] = 64;
                    }
                }

                if (z >= -184 && z <= -136 && (x == -24 || x == -16)) {
                    rivers[idx] = 1;
                    riverOrder[idx] = 2;
                    riverHw[idx] = 1;
                    reachId[idx] = 303;
                    stationId[idx] = (short) (z + 250);
                    waterY[idx] = 70;
                    azimuth[idx] = 32;
                }
            }
        }

        for (int cz = 0; cz < 128; cz++) {
            int wz = minZ + cz * 4;
            for (int cx = 0; cx < 128; cx++) {
                int wx = minX + cx * 4;
                int v;
                double lakeDist = Math.hypot(wx + 128.0, wz - 40.0);
                double artifactDist = Math.hypot(wx - 8.0, wz - 120.0);
                if (wx >= 176) {
                    v = 0;
                } else if (lakeDist <= 34.0) {
                    v = 10;
                } else if (artifactDist <= 3.5) {
                    v = 10;
                } else if (wx <= -140 && wz <= -140) {
                    v = 12;
                } else if (wx >= -96 && wx < -32 && wz >= 96 && wz < 176) {
                    v = wx < -60 ? 1 : (wx < -52 ? 2 : 4);
                } else if (wx >= -192 && wx < -128 && wz >= -160 && wz < -96) {
                    v = (cx + cz) % 3 == 0 ? 2 : 1;
                } else if (wx >= 16 && wx < 96 && wz >= -224 && wz < -160) {
                    v = 4;
                } else {
                    v = 5;
                }
                veg[cz * vegGridSize + cx] = (byte) v;
            }
        }
        for (int bz = 0; bz < 16; bz++) {
            for (int bx = 0; bx < 16; bx++) {
                int wx = minX + bx * 32;
                int wz = minZ + bz * 32;
                int br;
                if (wx >= 176) {
                    br = 0;
                } else if (Math.hypot(wx + 128.0, wz - 40.0) <= 34.0) {
                    br = 10;
                } else if (wx >= -96 && wx < -48 && wz >= 96 && wz < 176) {
                    br = 1;
                } else if (wx >= -192 && wx < -128 && wz >= -160 && wz < -96) {
                    br = 2;
                } else {
                    br = 4;
                }
                biomeRegions[bz * vegGridSize + bx] = (byte) br;
            }
        }

        writePackedShortRegions(root, "height/regions", ".r16rg", tileSize, tilesPerAxis, regionTiles, -32768, height, size);
        writePackedByteRegions(root, "geology/surface/regions", ".u8rg", tileSize, tilesPerAxis, regionTiles, 0, geology, size);
        writePackedByteRegions(root, "ores/coal/regions", ".u8rg", tileSize, tilesPerAxis, regionTiles, 0, coal, size);
        writePackedByteRegions(root, "ores/iron/regions", ".u8rg", tileSize, tilesPerAxis, regionTiles, 0, iron, size);
        writePackedByteRegions(root, "ores/copper/regions", ".u8rg", tileSize, tilesPerAxis, regionTiles, 0, copper, size);
        writePackedByteRegions(root, "ores/zinc/regions", ".u8rg", tileSize, tilesPerAxis, regionTiles, 0, zinc, size);
        writePackedByteRegions(root, "ores/gold/regions", ".u8rg", tileSize, tilesPerAxis, regionTiles, 0, gold, size);
        writePackedByteRegions(root, "vegetation/regions", ".u8rg", tileSize, tilesPerAxis, regionTiles, 0, veg, vegGridSize);
        writePackedByteRegions(root, "biome_regions/regions", ".u8rg", tileSize, tilesPerAxis, regionTiles, 0, biomeRegions, vegGridSize);

        for (int tz = 0; tz < tilesPerAxis; tz++) {
            for (int tx = 0; tx < tilesPerAxis; tx++) {
                String stem = "%03d_%03d".formatted(tx, tz);
                writeLooseU8Tile(root.resolve("water/rivers/" + stem + ".u8"), rivers, size, tileSize, tx, tz);
                writeLooseU8Tile(root.resolve("water/river_order/" + stem + ".u8"), riverOrder, size, tileSize, tx, tz);
                writeLooseU8Tile(root.resolve("water/river_half_width/" + stem + ".u8"), riverHw, size, tileSize, tx, tz);
                if (!(tx == 3 && tz == 1)) {
                    writeLooseU8Tile(root.resolve("water/river_distance/" + stem + ".u8"), riverDist, size, tileSize, tx, tz);
                    writeLooseU8Tile(root.resolve("water/river_nearest_half_width/" + stem + ".u8"), riverNearHw, size, tileSize, tx, tz);
                }
                writeLooseU32Tile(root.resolve("water/river_reach_id/" + stem + ".u32"), reachId, size, tileSize, tx, tz);
                writeLooseU16Tile(root.resolve("water/river_station_id/" + stem + ".u16"), stationId, size, tileSize, tx, tz);
                writeLooseU16Tile(root.resolve("water/river_water_y/" + stem + ".r16"), waterY, size, tileSize, tx, tz);
                writeLooseU8Tile(root.resolve("water/river_flow_azimuth/" + stem + ".u8"), azimuth, size, tileSize, tx, tz);
            }
        }
        return root;
    }

    private static void writePackedShortRegions(
        Path root, String dir, String ext, int tileSize, int tilesPerAxis, int regionTiles, int defaultVal, short[] data, int stride
    ) throws IOException {
        int regionsPerAxis = tilesPerAxis / regionTiles;
        int tileBytes = tileSize * tileSize * 2;
        for (int rz = 0; rz < regionsPerAxis; rz++) {
            for (int rx = 0; rx < regionsPerAxis; rx++) {
                byte[][] payloads = new byte[regionTiles * regionTiles][];
                for (int lz = 0; lz < regionTiles; lz++) {
                    for (int lx = 0; lx < regionTiles; lx++) {
                        int tx = rx * regionTiles + lx;
                        int tz = rz * regionTiles + lz;
                        ByteBuffer bb = ByteBuffer.allocate(tileBytes).order(ByteOrder.LITTLE_ENDIAN);
                        for (int py = 0; py < tileSize; py++) {
                            int gz = tz * tileSize + py;
                            for (int px = 0; px < tileSize; px++) {
                                int gx = tx * tileSize + px;
                                bb.putShort(data[gz * stride + gx]);
                            }
                        }
                        payloads[lz * regionTiles + lx] = deflate(bb.array());
                    }
                }
                writeRegionFile(root.resolve(dir).resolve("%03d_%03d%s".formatted(rx, rz, ext)), tileSize, regionTiles, tileBytes, defaultVal, payloads);
            }
        }
    }

    private static void writePackedByteRegions(
        Path root, String dir, String ext, int tileSize, int tilesPerAxis, int regionTiles, int defaultVal, byte[] data, int stride
    ) throws IOException {
        int regionsPerAxis = tilesPerAxis / regionTiles;
        int tileBytes = tileSize * tileSize;
        for (int rz = 0; rz < regionsPerAxis; rz++) {
            for (int rx = 0; rx < regionsPerAxis; rx++) {
                byte[][] payloads = new byte[regionTiles * regionTiles][];
                for (int lz = 0; lz < regionTiles; lz++) {
                    for (int lx = 0; lx < regionTiles; lx++) {
                        int tx = rx * regionTiles + lx;
                        int tz = rz * regionTiles + lz;
                        byte[] tile = new byte[tileBytes];
                        for (int py = 0; py < tileSize; py++) {
                            int gz = tz * tileSize + py;
                            System.arraycopy(data, gz * stride + tx * tileSize, tile, py * tileSize, tileSize);
                        }
                        payloads[lz * regionTiles + lx] = deflate(tile);
                    }
                }
                writeRegionFile(root.resolve(dir).resolve("%03d_%03d%s".formatted(rx, rz, ext)), tileSize, regionTiles, tileBytes, defaultVal, payloads);
            }
        }
    }

    private static void writeRegionFile(Path out, int tileSize, int regionTiles, int tileBytes, int defaultVal, byte[][] payloads) throws IOException {
        int entryCount = payloads.length;
        int headerAndToc = 28 + entryCount * 12;
        ByteBuffer hdr = ByteBuffer.allocate(headerAndToc).order(ByteOrder.LITTLE_ENDIAN);
        hdr.put((byte) 'U').put((byte) 'K').put((byte) 'R').put((byte) 'G');
        hdr.putInt(1);
        hdr.putInt(tileSize);
        hdr.putInt(regionTiles);
        hdr.putInt(tileBytes);
        hdr.putInt(defaultVal);
        hdr.putInt(entryCount);

        long offset = headerAndToc;
        for (byte[] payload : payloads) {
            hdr.putLong(offset);
            hdr.putInt(payload.length);
            offset += payload.length;
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream((int) offset);
        baos.write(hdr.array());
        for (byte[] payload : payloads) {
            baos.write(payload);
        }
        Files.write(out, baos.toByteArray());
    }

    private static byte[] deflate(byte[] raw) {
        Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION);
        d.setInput(raw);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length);
        byte[] buf = new byte[4096];
        while (!d.finished()) {
            int n = d.deflate(buf);
            out.write(buf, 0, n);
        }
        d.end();
        return out.toByteArray();
    }

    private static void writeLooseU8Tile(Path out, byte[] data, int stride, int tileSize, int tx, int tz) throws IOException {
        byte[] buf = new byte[tileSize * tileSize];
        for (int py = 0; py < tileSize; py++) {
            System.arraycopy(data, (tz * tileSize + py) * stride + tx * tileSize, buf, py * tileSize, tileSize);
        }
        Files.write(out, buf);
    }

    private static void writeLooseU16Tile(Path out, short[] data, int stride, int tileSize, int tx, int tz) throws IOException {
        ByteBuffer bb = ByteBuffer.allocate(tileSize * tileSize * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int py = 0; py < tileSize; py++) {
            int base = (tz * tileSize + py) * stride + tx * tileSize;
            for (int px = 0; px < tileSize; px++) {
                bb.putShort(data[base + px]);
            }
        }
        Files.write(out, bb.array());
    }

    private static void writeLooseU32Tile(Path out, int[] data, int stride, int tileSize, int tx, int tz) throws IOException {
        ByteBuffer bb = ByteBuffer.allocate(tileSize * tileSize * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int py = 0; py < tileSize; py++) {
            int base = (tz * tileSize + py) * stride + tx * tileSize;
            for (int px = 0; px < tileSize; px++) {
                bb.putInt(data[base + px]);
            }
        }
        Files.write(out, bb.array());
    }
}
