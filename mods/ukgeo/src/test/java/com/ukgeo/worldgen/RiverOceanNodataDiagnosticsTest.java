package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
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

/**
 * Opt-in real-data dump of river / ocean-NODATA intersections.
 * Run with -Dukgeo.dumpRiverOceanNodata=<outDir> [-Dukgeo.riverOceanDataRoot=<dataset>].
 */
class RiverOceanNodataDiagnosticsTest {
    static final int[][] SITES = {
        {-1895, -2623},
        {2023, -5497},
        {6252, 12318}
    };

    @BeforeAll
    static void bootstrapMinecraft() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void optionalDumpRiverOceanNodataSites() throws Exception {
        String outProp = System.getProperty("ukgeo.dumpRiverOceanNodata", "").trim();
        if (outProp.isEmpty()) {
            return;
        }
        Path root = Path.of(System.getProperty("ukgeo.riverOceanDataRoot", "/tmp/ukgeo_wg3_overlay")).toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(root.resolve("manifest.json")), "Missing dataset manifest under " + root);
        int radius = Integer.getInteger("ukgeo.riverOceanRadius", 128);
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        Map<Long, ChunkTerrainPlanner.Plan> planMap = chunkPlanMap(rig.generator());
        Path outDir = Path.of(outProp);
        Files.createDirectories(outDir);
        HeightStateClassifier classifier = new HeightStateClassifier(rig.runtimeData().manifest());
        String sitesProp = System.getProperty("ukgeo.riverOceanSites", "").trim();
        int[][] sites = sitesProp.isEmpty() ? SITES : java.util.Arrays.stream(sitesProp.split(";"))
            .map(s -> java.util.Arrays.stream(s.split(",")).mapToInt(v -> Integer.parseInt(v.trim())).toArray())
            .toArray(int[][]::new);
        for (int[] site : sites) {
            dumpSite(rig, planMap, classifier, site[0], site[1], radius, outDir);
        }
    }

    static void dumpSite(
        BenchmarkWorkloads.GeneratorRig rig,
        Map<Long, ChunkTerrainPlanner.Plan> planMap,
        HeightStateClassifier classifier,
        int cx,
        int cz,
        int radius,
        Path outDir
    ) throws IOException {
        UkGeoChunkGenerator gen = rig.generator();
        UkGeoChunkGenerator.RuntimeData data = rig.runtimeData();
        String name = "site_" + cx + "_" + cz;
        List<String> csv = new ArrayList<>();
        csv.add(ColumnSample.HEADER);
        StringBuilder map = new StringBuilder();
        Map<String, Integer> stateCounts = new java.util.TreeMap<>();
        for (int z = cz - radius; z <= cz + radius; z++) {
            for (int x = cx - radius; x <= cx + radius; x++) {
                ColumnSample s = ColumnSample.sample(rig, planMap, classifier, x, z);
                csv.add(s.csv());
                map.append(s.mapChar());
                stateCounts.merge(s.heightState, 1, Integer::sum);
            }
            map.append('\n');
        }
        Files.write(outDir.resolve(name + "_grid.csv"), csv, StandardCharsets.UTF_8);
        String legend = "# " + name + " (" + (2 * radius + 1) + "x" + (2 * radius + 1) + ", x->east, z->south)\n"
            + "# ~ ocean NODATA, * river raster over NODATA, O out-of-bounds, M missing region, E empty tile, X corrupt, n negative-bathy\n"
            + "# r river water, L lake water, + raised dry bank, - lowered dry bank, i influenced dry, . unaffected land\n"
            + "# height states: " + stateCounts + "\n";
        Files.writeString(outDir.resolve(name + "_map.txt"), legend + map, StandardCharsets.UTF_8);
        System.out.println("Wrote " + name + " " + stateCounts);
    }

    record ColumnSample(
        int x,
        int z,
        String heightState,
        int rawDm,
        int vegetationClass,
        int originalSurfaceY,
        int terrainTop,
        boolean hasHeightData,
        int fieldKind,
        int nearestWetKind,
        float shoreOrBankDist,
        int fieldWaterY,
        float mouthWeight,
        int reachId,
        int bakedWaterY,
        int riverRaster,
        int halfWidth,
        boolean rsWater,
        boolean rsLake,
        boolean rsInfluenced,
        int rsWaterY
    ) {
        static final String HEADER = "x,z,heightState,rawDm,veg,originalSurfaceY,terrainTop,delta,hasHeightData,fieldKind,nearestWetKind,"
            + "shoreOrBankDist,fieldWaterY,mouthWeight,reachId,bakedWaterY,riverRaster,halfWidth,rsWater,rsLake,rsInfluenced,rsWaterY,cls";

        static ColumnSample sample(
            BenchmarkWorkloads.GeneratorRig rig,
            Map<Long, ChunkTerrainPlanner.Plan> planMap,
            HeightStateClassifier classifier,
            int x,
            int z
        ) {
            UkGeoChunkGenerator gen = rig.generator();
            UkGeoChunkGenerator.RuntimeData data = rig.runtimeData();
            ChunkTerrainPlanner.ColumnPlan col = sampleCol(rig, planMap, x, z);
            UkGeoChunkGenerator.RiverShape rs = col.river();
            UkGeoChunkGenerator.CombinedWaterField field = gen.debugCombinedWaterField(data, x, z);
            int li = field.localIndex(x, z);
            int reachId = data.riverReachIdLayer() == null ? 0 : data.riverReachIdLayer().sampleOrDefault(x, z, 0);
            int baked = data.riverWaterYLayer() == null ? RiverStationColumn.WATER_NODATA : data.riverWaterYLayer().sampleOrNodata(x, z);
            int raster = data.riverLayer() == null ? 0 : data.riverLayer().sampleOrDefault(x, z, 0);
            int hw = data.riverHalfWidthLayer() == null ? 0 : data.riverHalfWidthLayer().sampleOrDefault(x, z, 0);
            return new ColumnSample(
                x, z,
                classifier.classify(x, z),
                data.height().sampleDecimetresOrNodata(x, z),
                col.vegetationClass(),
                col.originalSurfaceY(),
                col.terrainTop(),
                col.hasHeightData(),
                field.kind(li),
                field.nearestWetKind(li),
                field.shoreOrBankDistance(li),
                field.waterY(li),
                field.lakeMouthWeight(li),
                reachId,
                baked,
                raster,
                hw,
                rs.hasWater(),
                rs.lake(),
                rs.influenced(),
                rs.hasWater() || rs.influenced() ? rs.waterSurfaceY() : Integer.MIN_VALUE
            );
        }

        String cls() {
            if (!heightState.equals("VALID")) {
                return heightState;
            }
            if (rsWater) {
                return rsLake ? "wet_lake" : "wet_river";
            }
            if (terrainTop > originalSurfaceY) {
                return "bank_raised";
            }
            if (terrainTop < originalSurfaceY) {
                return "bank_lowered";
            }
            return rsInfluenced ? "influenced" : "unaffected";
        }

        char mapChar() {
            return switch (heightState) {
                case "NODATA" -> reachId != 0 || riverRaster > 0 ? '*' : '~';
                case "OUT_OF_BOUNDS" -> 'O';
                case "MISSING_REGION" -> 'M';
                case "EMPTY_TILE" -> 'E';
                case "CORRUPT" -> 'X';
                case "NEGATIVE_BATHY" -> 'n';
                default -> switch (cls()) {
                    case "wet_lake" -> 'L';
                    case "wet_river" -> 'r';
                    case "bank_raised" -> '+';
                    case "bank_lowered" -> '-';
                    case "influenced" -> 'i';
                    default -> '.';
                };
            };
        }

        String csv() {
            return String.format(Locale.ROOT,
                "%d,%d,%s,%d,%d,%d,%d,%d,%s,%d,%d,%.2f,%d,%.3f,%d,%d,%d,%d,%s,%s,%s,%s,%s",
                x, z, heightState, rawDm, vegetationClass, originalSurfaceY, terrainTop, terrainTop - originalSurfaceY,
                hasHeightData, fieldKind, nearestWetKind, shoreOrBankDist, fieldWaterY, mouthWeight,
                reachId, bakedWaterY, riverRaster, halfWidth, rsWater, rsLake, rsInfluenced,
                rsWaterY == Integer.MIN_VALUE ? "" : Integer.toString(rsWaterY), cls());
        }
    }

    /** Distinguishes in-bounds NODATA from out-of-bounds, missing/empty tiles, corrupt tiles and negative bathymetry. */
    static final class HeightStateClassifier {
        private final TileManifest manifest;
        private final Map<TileCoord, Object> tiles = new HashMap<>();

        HeightStateClassifier(TileManifest manifest) {
            this.manifest = manifest;
        }

        String classify(int x, int z) {
            if (x < manifest.minecraftMinX || z < manifest.minecraftMinZ || x > manifest.minecraftMaxX || z > manifest.minecraftMaxZ) {
                return "OUT_OF_BOUNDS";
            }
            int dataX = x - manifest.minecraftMinX;
            int dataZ = z - manifest.minecraftMinZ;
            TileCoord coord = new TileCoord(Math.floorDiv(dataX, manifest.tileSize), Math.floorDiv(dataZ, manifest.tileSize));
            Object tile = tiles.computeIfAbsent(coord, this::load);
            if (tile instanceof String state) {
                return state;
            }
            short raw = ((short[]) tile)[Math.floorMod(dataZ, manifest.tileSize) * manifest.tileSize + Math.floorMod(dataX, manifest.tileSize)];
            if (raw == R16HeightTileLayer.NODATA) {
                return "NODATA";
            }
            return raw < 0 ? "NEGATIVE_BATHY" : "VALID";
        }

        private Object load(TileCoord coord) {
            TileManifest.LayerStorage storage = manifest.heightStorage;
            if (storage.usesRegions()) {
                int rt = Math.max(1, storage.regionTiles());
                Path region = manifest.root.resolve(storage.regionPath())
                    .resolve("%03d_%03d%s".formatted(Math.floorDiv(coord.tileX(), rt), Math.floorDiv(coord.tileZ(), rt), storage.regionExtension()));
                if (!Files.exists(region)) {
                    return "MISSING_REGION";
                }
            }
            try {
                byte[] bytes = PackedRegionTileReader.readTile(manifest.root, storage, manifest.tileSize, coord.tileX(), coord.tileZ(), 2, R16HeightTileLayer.NODATA);
                short[] values = new short[manifest.tileSize * manifest.tileSize];
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(values);
                boolean anyData = false;
                for (short v : values) {
                    if (v != R16HeightTileLayer.NODATA) {
                        anyData = true;
                        break;
                    }
                }
                return anyData ? values : "EMPTY_TILE";
            } catch (IOException ex) {
                return "CORRUPT";
            }
        }
    }

    static ChunkTerrainPlanner.ColumnPlan sampleCol(
        BenchmarkWorkloads.GeneratorRig rig,
        Map<Long, ChunkTerrainPlanner.Plan> planMap,
        int wx,
        int wz
    ) {
        ChunkTerrainPlanner.Plan plan = ensureChunkPlanned(rig, planMap, Math.floorDiv(wx, 16), Math.floorDiv(wz, 16));
        return plan.columns()[Math.floorMod(wz, 16) * 16 + Math.floorMod(wx, 16)];
    }

    static ChunkTerrainPlanner.Plan ensureChunkPlanned(
        BenchmarkWorkloads.GeneratorRig rig,
        Map<Long, ChunkTerrainPlanner.Plan> planMap,
        int cx,
        int cz
    ) {
        ChunkPos pos = new ChunkPos(cx, cz);
        ChunkTerrainPlanner.Plan existing = planMap.get(pos.toLong());
        if (existing != null) {
            return existing;
        }
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, BenchmarkWorkloads.levelHeight(), rig.biomeRegistry(), (BlendingData) null);
        rig.generator().fillFromNoise(null, null, null, chunk).join();
        ChunkTerrainPlanner.Plan created = planMap.get(pos.toLong());
        assertNotNull(created, "Plan missing for chunk " + pos);
        return created;
    }

    @SuppressWarnings("unchecked")
    static Map<Long, ChunkTerrainPlanner.Plan> chunkPlanMap(UkGeoChunkGenerator generator) throws Exception {
        Field f = UkGeoChunkGenerator.class.getDeclaredField("chunkPlans");
        f.setAccessible(true);
        return (Map<Long, ChunkTerrainPlanner.Plan>) f.get(generator);
    }
}
