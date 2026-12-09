package com.ukgeo.worldgen;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ukgeo.worldgen.geo.UkGeoReference;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class TileManifest {
    public static final String DEFAULT_HEIGHT_EXTENSION = ".r16";
    public static final String DEFAULT_U8_EXTENSION = ".u8";

    public final Path root;
    public final int tileSize;
    public final int width;
    public final int depth;
    public final int paddedWidth;
    public final int paddedDepth;
    public final int minecraftMinX;
    public final int minecraftMinZ;
    public final int minecraftMaxX;
    public final int minecraftMaxZ;
    public final String crs;
    public final double bngMinEasting;
    public final double bngMinNorthing;
    public final double bngMaxEasting;
    public final double bngMaxNorthing;
    public final int seaLevelY;
    public final String heightPath;
    public final String heightExtension;
    public final LayerStorage heightStorage;
    public final int manifestVersion;
    /** WG4 seabed layer; null for datasets without {@code bathymetry}. */
    public final LayerStorage bathymetryStorage;
    public final LayerStorage bathymetrySourceStorage;
    public final int bathymetrySchemaVersion;
    public final Map<String, String> orePaths;
    public final Map<String, String> oreExtensions;
    public final Map<String, LayerStorage> u8Storages;
    public final String surfaceGeologyPath;
    public final String surfaceGeologyExtension;
    public final Map<Integer, SurfaceGeologyClass> surfaceGeologyClasses;
    public final String vegetationPath;
    public final String vegetationExtension;
    public final int vegetationCellBlocks;
    public final Map<Integer, VegetationClass> vegetationClasses;
    public final String biomeRegionsPath;
    public final String biomeRegionsExtension;
    public final int biomeRegionsCellBlocks;
    public final Map<Integer, VegetationClass> biomeRegionClasses;
    public final String riversPath;
    public final String riversExtension;
    public final String riverOrderPath;
    public final String riverHalfWidthPath;
    public final String riverDistancePath;
    public final String riverNearestHalfWidthPath;
    public final int riverDistanceSearchRadius;
    public final int maxRiverHalfWidth;
    public final int stationSchemaVersion;
    public final String riverReachIdPath;
    public final String riverStationIdPath;
    public final String riverWaterYPath;
    public final String riverFlowAzimuthPath;
    public final String riverReachIdExtension;
    public final String riverStationIdExtension;
    public final String riverWaterYExtension;
    public final String riverFlowAzimuthExtension;
    public final LayerStorage riverReachIdStorage;
    public final LayerStorage riverStationIdStorage;
    public final LayerStorage riverWaterYStorage;
    public final LayerStorage riverFlowAzimuthStorage;
    public final Map<String, LayerStorage> u16Storages;
    public final Map<String, LayerStorage> u32Storages;
    public final double axisScaleX;
    public final double axisScaleZ;

    private TileManifest(Path root, JsonObject json) {
        this.root = root;
        this.tileSize = json.get("tile_size").getAsInt();
        JsonObject world = json.getAsJsonObject("world");
        this.width = world.get("width").getAsInt();
        this.depth = world.get("depth").getAsInt();
        this.paddedWidth = world.get("padded_width").getAsInt();
        this.paddedDepth = world.get("padded_depth").getAsInt();
        this.minecraftMinX = world.get("minecraft_min_x").getAsInt();
        this.minecraftMinZ = world.get("minecraft_min_z").getAsInt();
        this.minecraftMaxX = world.get("minecraft_max_x").getAsInt();
        this.minecraftMaxZ = world.get("minecraft_max_z").getAsInt();
        JsonObject axisScale = json.getAsJsonObject("axis_scale");
        this.axisScaleX = axisScale != null && axisScale.has("x") ? axisScale.get("x").getAsDouble() : 1.0;
        this.axisScaleZ = axisScale != null && axisScale.has("z") ? axisScale.get("z").getAsDouble() : 1.0;
        JsonObject georeferencing = json.getAsJsonObject("georeferencing");
        this.crs = georeferencing != null && georeferencing.has("crs") ? georeferencing.get("crs").getAsString() : "EPSG:27700";
        this.bngMinEasting = optionalDouble(georeferencing, "bng_min_easting");
        this.bngMinNorthing = optionalDouble(georeferencing, "bng_min_northing");
        this.bngMaxEasting = optionalDouble(georeferencing, "bng_max_easting");
        this.bngMaxNorthing = optionalDouble(georeferencing, "bng_max_northing");
        JsonObject height = json.getAsJsonObject("height");
        this.seaLevelY = height.get("sea_level_y").getAsInt();
        this.heightPath = height.get("path").getAsString();
        this.heightExtension = extension(height, DEFAULT_HEIGHT_EXTENSION);
        this.heightStorage = LayerStorage.fromLayer(height, this.heightPath, this.heightExtension, ".r16rg", -32768);
        this.manifestVersion = optionalInt(json, "manifest_version", 1);
        JsonObject bathymetry = json.getAsJsonObject("bathymetry");
        if (bathymetry != null) {
            String bathymetryPath = bathymetry.get("path").getAsString();
            this.bathymetryStorage = LayerStorage.fromLayer(bathymetry, bathymetryPath, extension(bathymetry, DEFAULT_HEIGHT_EXTENSION), ".r16rg", -32768);
            this.bathymetrySchemaVersion = optionalInt(bathymetry, "schema_version", 1);
            JsonObject source = bathymetry.getAsJsonObject("source_layer");
            this.bathymetrySourceStorage = source == null
                ? null
                : LayerStorage.fromLayer(source, source.get("path").getAsString(), extension(source, DEFAULT_U8_EXTENSION), ".u8rg", 0);
        } else {
            this.bathymetryStorage = null;
            this.bathymetrySourceStorage = null;
            this.bathymetrySchemaVersion = 0;
        }
        this.u8Storages = new LinkedHashMap<>();
        this.u16Storages = new LinkedHashMap<>();
        this.u32Storages = new LinkedHashMap<>();
        this.surfaceGeologyClasses = new LinkedHashMap<>();
        JsonObject surface = json.getAsJsonObject("surface_geology");
        if (surface != null) {
            this.surfaceGeologyPath = surface.get("path").getAsString();
            this.surfaceGeologyExtension = extension(surface, DEFAULT_U8_EXTENSION);
            this.u8Storages.put("surface_geology", LayerStorage.fromLayer(surface, this.surfaceGeologyPath, this.surfaceGeologyExtension, ".u8rg", 0));
            JsonObject classes = surface.getAsJsonObject("classes");
            if (classes != null) {
                for (Map.Entry<String, JsonElement> entry : classes.entrySet()) {
                    int id = Integer.parseInt(entry.getKey());
                    JsonObject value = entry.getValue().getAsJsonObject();
                    String name = value.has("name") ? value.get("name").getAsString() : entry.getKey();
                    String block = value.has("block") ? value.get("block").getAsString() : "minecraft:stone";
                    String fallback = value.has("fallback_block") ? value.get("fallback_block").getAsString() : "minecraft:stone";
                    this.surfaceGeologyClasses.put(id, new SurfaceGeologyClass(id, name, block, fallback));
                }
            }
        } else {
            this.surfaceGeologyPath = null;
            this.surfaceGeologyExtension = DEFAULT_U8_EXTENSION;
        }
        this.vegetationClasses = new LinkedHashMap<>();
        JsonObject vegetation = json.getAsJsonObject("vegetation");
        if (vegetation != null) {
            this.vegetationPath = vegetation.get("path").getAsString();
            this.vegetationExtension = extension(vegetation, DEFAULT_U8_EXTENSION);
            this.u8Storages.put("vegetation", LayerStorage.fromLayer(vegetation, this.vegetationPath, this.vegetationExtension, ".u8rg", 0));
            this.vegetationCellBlocks = vegetation.has("cell_blocks") ? Math.max(1, vegetation.get("cell_blocks").getAsInt()) : 1;
            this.vegetationClasses.putAll(parseVegetationClasses(vegetation));
        } else {
            this.vegetationPath = null;
            this.vegetationExtension = DEFAULT_U8_EXTENSION;
            this.vegetationCellBlocks = 1;
        }
        this.biomeRegionClasses = new LinkedHashMap<>();
        JsonObject biomeRegions = json.getAsJsonObject("biome_regions");
        if (biomeRegions != null) {
            this.biomeRegionsPath = biomeRegions.get("path").getAsString();
            this.biomeRegionsExtension = extension(biomeRegions, DEFAULT_U8_EXTENSION);
            this.u8Storages.put("biome_regions", LayerStorage.fromLayer(biomeRegions, this.biomeRegionsPath, this.biomeRegionsExtension, ".u8rg", 0));
            this.biomeRegionsCellBlocks = biomeRegions.has("cell_blocks") ? Math.max(1, biomeRegions.get("cell_blocks").getAsInt()) : this.vegetationCellBlocks;
            this.biomeRegionClasses.putAll(parseVegetationClasses(biomeRegions));
        } else {
            this.biomeRegionsPath = null;
            this.biomeRegionsExtension = DEFAULT_U8_EXTENSION;
            this.biomeRegionsCellBlocks = 1;
        }
        JsonObject rivers = json.getAsJsonObject("rivers");
        if (rivers == null) {
            this.riversPath = null;
            this.riversExtension = DEFAULT_U8_EXTENSION;
            this.riverOrderPath = null;
            this.riverHalfWidthPath = null;
            this.riverDistancePath = null;
            this.riverNearestHalfWidthPath = null;
            this.riverDistanceSearchRadius = 0;
            this.maxRiverHalfWidth = 0;
            this.stationSchemaVersion = 0;
            this.riverReachIdPath = null;
            this.riverStationIdPath = null;
            this.riverWaterYPath = null;
            this.riverFlowAzimuthPath = null;
            this.riverReachIdExtension = ".u32";
            this.riverStationIdExtension = ".u16";
            this.riverWaterYExtension = ".r16";
            this.riverFlowAzimuthExtension = ".u8";
            this.riverReachIdStorage = null;
            this.riverStationIdStorage = null;
            this.riverWaterYStorage = null;
            this.riverFlowAzimuthStorage = null;
        } else {
            this.riversPath = rivers.get("path").getAsString();
            this.riversExtension = extension(rivers, DEFAULT_U8_EXTENSION);
            this.u8Storages.put("rivers", LayerStorage.fromRiver(rivers, "path", null, this.riversPath, this.riversExtension, ".u8rg", 0));
            this.riverOrderPath = rivers.has("order_path") ? rivers.get("order_path").getAsString() : null;
            this.riverHalfWidthPath = rivers.has("half_width_path") ? rivers.get("half_width_path").getAsString() : null;
            this.riverDistancePath = rivers.has("distance_path") ? rivers.get("distance_path").getAsString() : null;
            this.riverNearestHalfWidthPath = rivers.has("nearest_half_width_path") ? rivers.get("nearest_half_width_path").getAsString() : null;
            this.riverDistanceSearchRadius = rivers.has("distance_search_radius") ? Math.max(0, rivers.get("distance_search_radius").getAsInt()) : 0;
            if (this.riverOrderPath != null) {
                this.u8Storages.put("river_order", LayerStorage.fromRiver(rivers, "order_path", "order", this.riverOrderPath, this.riversExtension, ".u8rg", 0));
            }
            if (this.riverHalfWidthPath != null) {
                this.u8Storages.put("river_half_width", LayerStorage.fromRiver(rivers, "half_width_path", "half_width", this.riverHalfWidthPath, this.riversExtension, ".u8rg", 0));
            }
            if (this.riverDistancePath != null) {
                this.u8Storages.put("river_distance", LayerStorage.fromRiver(rivers, "distance_path", "distance", this.riverDistancePath, this.riversExtension, ".u8rg", 255));
            }
            if (this.riverNearestHalfWidthPath != null) {
                this.u8Storages.put("river_nearest_half_width", LayerStorage.fromRiver(rivers, "nearest_half_width_path", "nearest_half_width", this.riverNearestHalfWidthPath, this.riversExtension, ".u8rg", 0));
            }
            this.maxRiverHalfWidth = rivers.has("max_half_width") ? Math.max(0, rivers.get("max_half_width").getAsInt()) : 0;
            this.stationSchemaVersion = optionalInt(rivers, "station_schema_version", 0);
            this.riverReachIdPath = nullableString(rivers, "reach_id_path");
            this.riverStationIdPath = nullableString(rivers, "station_id_path");
            this.riverWaterYPath = nullableString(rivers, "water_y_path");
            this.riverFlowAzimuthPath = nullableString(rivers, "flow_azimuth_path");
            this.riverReachIdExtension = namedExtension(rivers, "reach_id_extension", ".u32");
            this.riverStationIdExtension = namedExtension(rivers, "station_id_extension", ".u16");
            this.riverWaterYExtension = namedExtension(rivers, "water_y_extension", ".r16");
            this.riverFlowAzimuthExtension = namedExtension(rivers, "flow_azimuth_extension", ".u8");
            this.riverReachIdStorage = this.riverReachIdPath == null
                ? null
                : LayerStorage.fromRiver(rivers, "reach_id_path", "reach_id", this.riverReachIdPath, this.riverReachIdExtension, ".u32rg", 0);
            this.riverStationIdStorage = this.riverStationIdPath == null
                ? null
                : LayerStorage.fromRiver(rivers, "station_id_path", "station_id", this.riverStationIdPath, this.riverStationIdExtension, ".u16rg", 0);
            this.riverWaterYStorage = this.riverWaterYPath == null
                ? null
                : LayerStorage.fromRiver(rivers, "water_y_path", "water_y", this.riverWaterYPath, this.riverWaterYExtension, ".r16rg", -32768);
            this.riverFlowAzimuthStorage = this.riverFlowAzimuthPath == null
                ? null
                : LayerStorage.fromRiver(rivers, "flow_azimuth_path", "flow_azimuth", this.riverFlowAzimuthPath, this.riverFlowAzimuthExtension, ".u8rg", 0);
            if (this.riverReachIdStorage != null) {
                this.u32Storages.put("river_reach_id", this.riverReachIdStorage);
            }
            if (this.riverStationIdStorage != null) {
                this.u16Storages.put("river_station_id", this.riverStationIdStorage);
            }
            if (this.riverFlowAzimuthStorage != null) {
                this.u8Storages.put("river_flow_azimuth", this.riverFlowAzimuthStorage);
            }
        }
        this.orePaths = new LinkedHashMap<>();
        this.oreExtensions = new LinkedHashMap<>();
        JsonObject ores = json.getAsJsonObject("ore_layers");
        if (ores != null) {
            for (Map.Entry<String, JsonElement> entry : ores.entrySet()) {
                JsonObject value = entry.getValue().getAsJsonObject();
                String orePath = value.get("path").getAsString();
                String oreExtension = extension(value, DEFAULT_U8_EXTENSION);
                this.orePaths.put(entry.getKey(), orePath);
                this.oreExtensions.put(entry.getKey(), oreExtension);
                this.u8Storages.put(entry.getKey(), LayerStorage.fromLayer(value, orePath, oreExtension, ".u8rg", 0));
            }
        }
    }

    public static TileManifest load(Path root) throws IOException {
        Path path = root.resolve("manifest.json");
        try (Reader reader = Files.newBufferedReader(path)) {
            JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
            if (!"uk-raster-tiles-v1".equals(json.get("format").getAsString())) {
                throw new IOException("Unsupported ukgeo tile format");
            }
            return new TileManifest(root, json);
        }
    }

    public int tilesX() {
        return paddedWidth / tileSize;
    }

    public int tilesZ() {
        return paddedDepth / tileSize;
    }

    public String u8ExtensionFor(String layerName) {
        return switch (layerName) {
            case "surface_geology" -> surfaceGeologyExtension;
            case "vegetation" -> vegetationExtension;
            case "biome_regions" -> biomeRegionsExtension;
            case "rivers", "river_order", "river_half_width", "river_distance", "river_nearest_half_width" -> riversExtension;
            case "river_flow_azimuth" -> riverFlowAzimuthExtension;
            default -> oreExtensions.getOrDefault(layerName, DEFAULT_U8_EXTENSION);
        };
    }

    public LayerStorage u8StorageFor(String layerName, String path, String extension) {
        return u8Storages.getOrDefault(layerName, LayerStorage.tiles(path, extension, 0));
    }

    public List<String> riverStationProblems() {
        List<String> missing = new ArrayList<>();
        if (stationSchemaVersion != RiverStationColumn.REQUIRED_SCHEMA) {
            missing.add("station_schema_version=" + stationSchemaVersion + " (required " + RiverStationColumn.REQUIRED_SCHEMA + ")");
        }
        if (riverReachIdPath == null) {
            missing.add("reach_id_path");
        }
        if (riverStationIdPath == null) {
            missing.add("station_id_path");
        }
        if (riverWaterYPath == null) {
            missing.add("water_y_path");
        }
        if (riverFlowAzimuthPath == null) {
            missing.add("flow_azimuth_path");
        }
        return List.copyOf(missing);
    }

    public boolean riverStationsEnabled() {
        return riverStationProblems().isEmpty();
    }

    public String originSummary() {
        if (Double.isNaN(bngMinEasting) || Double.isNaN(bngMinNorthing) || Double.isNaN(bngMaxEasting) || Double.isNaN(bngMaxNorthing)) {
            return "BNG unavailable";
        }
        double dataX = 0 - minecraftMinX;
        double dataZ = 0 - minecraftMinZ;
        double easting = bngMinEasting + (dataX + 0.5D) * (bngMaxEasting - bngMinEasting) / width;
        double northing = bngMaxNorthing - (dataZ + 0.5D) * (bngMaxNorthing - bngMinNorthing) / depth;
        return "BNG E %.0f N %.0f".formatted(easting, northing);
    }

    public UkGeoReference toReference() {
        return new UkGeoReference(
            crs,
            minecraftMinX,
            minecraftMinZ,
            minecraftMaxX,
            minecraftMaxZ,
            bngMinEasting,
            bngMinNorthing,
            bngMaxEasting,
            bngMaxNorthing,
            width,
            depth
        );
    }

    private static String extension(JsonObject object, String fallback) {
        if (object == null || !object.has("extension") || object.get("extension").isJsonNull()) {
            return fallback;
        }
        String value = object.get("extension").getAsString();
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String nullableString(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) {
            return null;
        }
        String value = object.get(key).getAsString();
        return value == null || value.isBlank() ? null : value;
    }

    private static String namedExtension(JsonObject object, String key, String fallback) {
        String value = nullableString(object, key);
        return value == null ? fallback : value;
    }

    private static String optionalString(JsonObject object, String key, String fallback) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) {
            return fallback;
        }
        String value = object.get(key).getAsString();
        return value == null || value.isBlank() ? fallback : value;
    }

    private static int optionalInt(JsonObject object, String key, int fallback) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) {
            return fallback;
        }
        return object.get(key).getAsInt();
    }

    private static double optionalDouble(JsonObject object, String key) {
        if (object == null || !object.has(key) || object.get(key).isJsonNull()) {
            return Double.NaN;
        }
        return object.get(key).getAsDouble();
    }

    private static Map<Integer, VegetationClass> parseVegetationClasses(JsonObject layer) {
        Map<Integer, VegetationClass> result = new LinkedHashMap<>();
        JsonObject classes = layer.getAsJsonObject("classes");
        if (classes != null) {
            for (Map.Entry<String, JsonElement> entry : classes.entrySet()) {
                int id = Integer.parseInt(entry.getKey());
                JsonObject value = entry.getValue().getAsJsonObject();
                String name = value.has("name") ? value.get("name").getAsString() : entry.getKey();
                String color = value.has("color") ? value.get("color").getAsString() : "#777777";
                result.put(id, new VegetationClass(id, name, color));
            }
        }
        return result;
    }

    public record LayerStorage(
            String path,
            String extension,
            String storage,
            String regionPath,
            String regionExtension,
            int regionTiles,
            int missingTile
    ) {
        public static LayerStorage tiles(String path, String extension, int missingTile) {
            return new LayerStorage(path, extension, "tiles", path + "/regions", ".u8rg", 8, missingTile);
        }

        public static LayerStorage fromLayer(JsonObject layer, String path, String extension, String defaultRegionExtension, int defaultMissingTile) {
            return new LayerStorage(
                    path,
                    extension,
                    optionalString(layer, "storage", "tiles"),
                    optionalString(layer, "region_path", path + "/regions"),
                    optionalString(layer, "region_extension", defaultRegionExtension),
                    Math.max(1, optionalInt(layer, "region_tiles", 8)),
                    optionalInt(layer, "missing_tile", defaultMissingTile)
            );
        }

        public static LayerStorage fromRiver(JsonObject rivers, String pathKey, String prefix, String path, String extension, String defaultRegionExtension, int defaultMissingTile) {
            if (prefix == null) {
                return fromLayer(rivers, path, extension, defaultRegionExtension, defaultMissingTile);
            }
            return new LayerStorage(
                    path,
                    extension,
                    optionalString(rivers, prefix + "_storage", "tiles"),
                    optionalString(rivers, prefix + "_region_path", path + "/regions"),
                    optionalString(rivers, prefix + "_region_extension", defaultRegionExtension),
                    Math.max(1, optionalInt(rivers, prefix + "_region_tiles", 8)),
                    optionalInt(rivers, prefix + "_missing_tile", defaultMissingTile)
            );
        }

        public boolean usesRegions() {
            return "regions".equalsIgnoreCase(storage);
        }
    }
}
