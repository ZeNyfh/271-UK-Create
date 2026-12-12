package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Opt-in real-data dump for river GIS overlapping represented ocean (plain ocean floor).
 * Run with -Dukgeo.dumpRiverChannelOcean=<outDir> [-Dukgeo.riverOceanDataRoot=<dataset>]
 * [-Dukgeo.riverChannelSites=x:z,x:z] [-Dukgeo.riverChannelRadius=96].
 * -Dukgeo.scanEstuaries=<step> lists broad river rasters over represented ocean instead.
 */
class RiverChannelOceanDiagnosticsTest {
    static final String HEADER = "x,z,heightState,reachId,raster,halfWidth,riverDistCode,bakedWaterY,fieldKind,fieldWaterY,"
        + "oceanW,dryDist,channel,channelEdgeDist,originalSurfaceY,terrainTop,rsWater,rsWaterY";

    @BeforeAll
    static void bootstrapMinecraft() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void optionalScanBroadEstuaries() throws Exception {
        int step = Integer.getInteger("ukgeo.scanEstuaries", 0);
        if (step <= 0) {
            return;
        }
        Path root = dataRoot();
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        UkGeoChunkGenerator.RuntimeData data = rig.runtimeData();
        TileManifest m = data.manifest();
        Map<Long, int[]> cells = new java.util.HashMap<>();
        int cluster = 1024;
        for (int z = m.minecraftMinZ; z <= m.minecraftMaxZ; z += step) {
            for (int x = m.minecraftMinX; x <= m.minecraftMaxX; x += step) {
                if (data.riverLayer().sampleOrDefault(x, z, 0) == 0) {
                    continue;
                }
                if (data.riverHalfWidthLayer().sampleOrDefault(x, z, 0) < 10) {
                    continue;
                }
                if (!data.height().sampleState(x, z).isRepresentedOcean()) {
                    continue;
                }
                long key = ((long) Math.floorDiv(x, cluster) << 32) ^ (Math.floorDiv(z, cluster) & 0xffffffffL);
                int[] agg = cells.computeIfAbsent(key, k -> new int[3]);
                agg[0]++;
                agg[1] = x;
                agg[2] = z;
            }
        }
        List<int[]> ranked = new ArrayList<>(cells.values());
        ranked.sort((a, b) -> Integer.compare(b[0], a[0]));
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < Math.min(30, ranked.size()); i++) {
            int[] r = ranked.get(i);
            lines.add("ESTUARY count=" + r[0] + " sample=" + r[1] + "," + r[2]);
        }
        Files.write(Path.of(System.getProperty("ukgeo.scanEstuariesOut", "/tmp/wg3_3_estuaries.txt")), lines, StandardCharsets.UTF_8);
    }

    @Test
    void optionalDumpRiverChannelOcean() throws Exception {
        String outProp = System.getProperty("ukgeo.dumpRiverChannelOcean", "").trim();
        if (outProp.isEmpty()) {
            return;
        }
        Path root = dataRoot();
        int radius = Integer.getInteger("ukgeo.riverChannelRadius", 96);
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        Map<Long, ChunkTerrainPlanner.Plan> planMap = RiverOceanNodataDiagnosticsTest.chunkPlanMap(rig.generator());
        RiverOceanNodataDiagnosticsTest.HeightStateClassifier classifier =
            new RiverOceanNodataDiagnosticsTest.HeightStateClassifier(rig.runtimeData().manifest());
        Path outDir = Path.of(outProp);
        Files.createDirectories(outDir);
        String sites = System.getProperty("ukgeo.riverChannelSites", "-1895:-2623,2023:-5497,6252:12318");
        for (String site : sites.split(",")) {
            String[] p = site.trim().split(":");
            dumpSite(rig, planMap, classifier, Integer.parseInt(p[0]), Integer.parseInt(p[1]), radius, outDir);
        }
    }

    private static Path dataRoot() {
        Path root = Path.of(System.getProperty("ukgeo.riverOceanDataRoot", "/tmp/ukgeo_wg3_overlay")).toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(root.resolve("manifest.json")), "Missing dataset manifest under " + root);
        return root;
    }

    private static void dumpSite(
        BenchmarkWorkloads.GeneratorRig rig,
        Map<Long, ChunkTerrainPlanner.Plan> planMap,
        RiverOceanNodataDiagnosticsTest.HeightStateClassifier classifier,
        int cx,
        int cz,
        int radius,
        Path outDir
    ) throws Exception {
        UkGeoChunkGenerator gen = rig.generator();
        UkGeoChunkGenerator.RuntimeData data = rig.runtimeData();
        Method channelM = optionalMethod("isOceanChannel");
        Method edgeM = optionalMethod("channelEdgeDistance");
        List<String> csv = new ArrayList<>();
        csv.add(HEADER);
        for (int z = cz - radius; z <= cz + radius; z++) {
            for (int x = cx - radius; x <= cx + radius; x++) {
                ChunkTerrainPlanner.ColumnPlan col = RiverOceanNodataDiagnosticsTest.sampleCol(rig, planMap, x, z);
                UkGeoChunkGenerator.RiverShape rs = col.river();
                UkGeoChunkGenerator.CombinedWaterField field = gen.debugCombinedWaterField(data, x, z);
                int li = field.localIndex(x, z);
                int reachId = data.riverReachIdLayer() == null ? 0 : data.riverReachIdLayer().sampleOrDefault(x, z, 0);
                int baked = data.riverWaterYLayer() == null ? RiverStationColumn.WATER_NODATA : data.riverWaterYLayer().sampleOrNodata(x, z);
                int raster = data.riverLayer() == null ? 0 : data.riverLayer().sampleOrDefault(x, z, 0);
                int hw = data.riverHalfWidthLayer() == null ? 0 : data.riverHalfWidthLayer().sampleOrDefault(x, z, 0);
                int distCode = data.riverDistanceLayer() == null ? 255 : data.riverDistanceLayer().sampleOrDefault(x, z, 255);
                String channel = channelM == null ? "" : String.valueOf(channelM.invoke(field, li));
                String edge = edgeM == null ? "" : String.format(Locale.ROOT, "%.2f", ((Number) edgeM.invoke(field, li)).doubleValue());
                csv.add(String.format(Locale.ROOT,
                    "%d,%d,%s,%d,%d,%d,%d,%d,%d,%d,%.3f,%.2f,%s,%s,%d,%d,%s,%s",
                    x, z, classifier.classify(x, z), reachId, raster, hw, distCode, baked,
                    field.kind(li), field.waterY(li), field.oceanMouthWeight(li), field.shoreOrBankDistance(li),
                    channel, edge, col.originalSurfaceY(), col.terrainTop(), rs.hasWater(),
                    rs.hasWater() ? Integer.toString(rs.waterSurfaceY()) : ""));
            }
        }
        String name = "site_" + cx + "_" + cz;
        Files.write(outDir.resolve(name + "_channel.csv"), csv, StandardCharsets.UTF_8);
        System.out.println("Wrote " + name);
    }

    private static Method optionalMethod(String name) {
        try {
            Method m = UkGeoChunkGenerator.CombinedWaterField.class.getDeclaredMethod(name, int.class);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException ex) {
            return null;
        }
    }
}
