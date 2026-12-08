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
 * Opt-in WG3.5 dump for geometric underwater formations near ocean/NODATA river channels.
 * -Dukgeo.dumpWg35=<outDir> -Dukgeo.riverOceanDataRoot=/tmp/ukgeo_wg3_overlay
 * -Dukgeo.wg35Sites=14547:3754,14588:3718 -Dukgeo.wg35Radius=128
 */
class Wg35UnderwaterFormationDiagnosticsTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void optionalDumpWg35FormationStages() throws Exception {
        String outProp = System.getProperty("ukgeo.dumpWg35", "").trim();
        if (outProp.isEmpty()) {
            return;
        }
        Path root = Path.of(System.getProperty("ukgeo.riverOceanDataRoot", "/tmp/ukgeo_wg3_overlay")).toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(root.resolve("manifest.json")), "missing " + root);
        int radius = Integer.getInteger("ukgeo.wg35Radius", 128);
        String sites = System.getProperty("ukgeo.wg35Sites", "14547:3754,14588:3718");
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        Map<Long, ChunkTerrainPlanner.Plan> planMap = RiverOceanNodataDiagnosticsTest.chunkPlanMap(rig.generator());
        RiverOceanNodataDiagnosticsTest.HeightStateClassifier classifier =
            new RiverOceanNodataDiagnosticsTest.HeightStateClassifier(rig.runtimeData().manifest());
        Path outDir = Path.of(outProp);
        Files.createDirectories(outDir);

        Method oceanChannel = UkGeoChunkGenerator.CombinedWaterField.class.getDeclaredMethod("isOceanChannel", int.class);
        oceanChannel.setAccessible(true);
        Method edgeDist = UkGeoChunkGenerator.CombinedWaterField.class.getDeclaredMethod("channelEdgeDistance", int.class);
        edgeDist.setAccessible(true);
        Method edgeIsOcean = UkGeoChunkGenerator.CombinedWaterField.class.getDeclaredMethod("channelEdgeIsOcean", int.class);
        edgeIsOcean.setAccessible(true);
        Method bowlDepth = UkGeoChunkGenerator.class.getDeclaredMethod(
            "channelBowlDepth", UkGeoChunkGenerator.RuntimeData.class, UkGeoChunkGenerator.CombinedWaterField.class, int.class, int.class, int.class,
            UkGeoChunkGenerator.WaterShapeCache.class);
        bowlDepth.setAccessible(true);
        Method mergeBed = UkGeoChunkGenerator.class.getDeclaredMethod(
            "mergeBedIntoOpenOcean", UkGeoChunkGenerator.CombinedWaterField.class, int.class, int.class);
        mergeBed.setAccessible(true);
        Method resolveHw = UkGeoChunkGenerator.class.getDeclaredMethod(
            "resolveLocalRiverHalfWidth", UkGeoChunkGenerator.RuntimeData.class, int.class, int.class,
            UkGeoChunkGenerator.WaterShapeCache.class);
        resolveHw.setAccessible(true);
        Method resolveOrder = UkGeoChunkGenerator.class.getDeclaredMethod(
            "resolveLocalRiverOrder", UkGeoChunkGenerator.RuntimeData.class, int.class, int.class, int.class,
            UkGeoChunkGenerator.WaterShapeCache.class);
        resolveOrder.setAccessible(true);
        Method isBaseWet = UkGeoChunkGenerator.CombinedWaterField.class.getDeclaredMethod(
            "isBaseWetRiverCell", UkGeoChunkGenerator.class, UkGeoChunkGenerator.RuntimeData.class, int.class, int.class,
            UkGeoChunkGenerator.WaterShapeCache.class);
        isBaseWet.setAccessible(true);
        Method isOceanChannelCell = UkGeoChunkGenerator.CombinedWaterField.class.getDeclaredMethod(
            "isOceanChannelCell", UkGeoChunkGenerator.class, UkGeoChunkGenerator.RuntimeData.class, int.class, int.class,
            UkGeoChunkGenerator.WaterShapeCache.class);
        isOceanChannelCell.setAccessible(true);
        Method nearestLand = UkGeoChunkGenerator.class.getDeclaredMethod(
            "nearestHeightLand", HeightTileWindow.class, int.class, int.class, int.class, int.class, boolean.class,
            UkGeoChunkGenerator.WaterShapeCache.class);
        nearestLand.setAccessible(true);

        UkGeoChunkGenerator gen = rig.generator();
        UkGeoChunkGenerator.RuntimeData data = rig.runtimeData();
        int sea = gen.seaLevel();
        int minBuildY = -128;

        for (String site : sites.split(",")) {
            String[] p = site.trim().split(":");
            int cx = Integer.parseInt(p[0]);
            int cz = Integer.parseInt(p[1]);
            List<String> csv = new ArrayList<>();
            csv.add("x,z,heightState,rawDm,oceanFloorY,landDist,slopeWeight,"
                + "reachId,raster,halfWidthLayer,resolvedHw,riverDistCode,bakedWaterY,"
                + "baseWet,oceanChannelCell,fieldKind,isOceanChannel,channelEdgeDist,channelEdgeIsOcean,"
                + "bowlDepth,bedUnderPlane,bedAfterFloorClamp,bedAfterMerge,"
                + "finalTerrainTop,finalHasWater,finalWaterY,raisedAboveFloor,deltaFromFloor");
            int raised = 0, channel = 0, gaps = 0;
            int minFloor = Integer.MAX_VALUE, maxFloor = Integer.MIN_VALUE;
            int minFinal = Integer.MAX_VALUE, maxFinal = Integer.MIN_VALUE;
            for (int z = cz - radius; z <= cz + radius; z++) {
                for (int x = cx - radius; x <= cx + radius; x++) {
                    ChunkTerrainPlanner.ColumnPlan col = RiverOceanNodataDiagnosticsTest.sampleCol(rig, planMap, x, z);
                    UkGeoChunkGenerator.CombinedWaterField field = gen.debugCombinedWaterField(data, x, z);
                    int li = field.localIndex(x, z);
                    int rawDm = data.height().sampleDecimetresOrNodata(x, z);
                    String state = classifier.classify(x, z);
                    int oceanFloorY = gen.computeSurfaceY(data, null, x, z);
                    @SuppressWarnings("unchecked")
                    java.util.Optional<?> landOpt = (java.util.Optional<?>) nearestLand.invoke(
                        gen, null, x, z, 96, 8, true, null);
                    double landDist = -1;
                    double slopeWeight = 1.0;
                    if (landOpt.isPresent()) {
                        Object ld = landOpt.get();
                        Method blocks = ld.getClass().getDeclaredMethod("blocks");
                        blocks.setAccessible(true);
                        landDist = ((Number) blocks.invoke(ld)).doubleValue();
                        double frac = Math.clamp(landDist / 96.0, 0.0, 1.0);
                        double t = frac * frac * (3.0 - 2.0 * frac);
                        slopeWeight = Math.pow(t, 1.0);
                    }
                    int reachId = data.riverReachIdLayer() == null ? 0 : data.riverReachIdLayer().sampleOrDefault(x, z, 0);
                    int raster = data.riverLayer() == null ? 0 : data.riverLayer().sampleOrDefault(x, z, 0);
                    int hwLayer = data.riverHalfWidthLayer() == null ? 0 : data.riverHalfWidthLayer().sampleOrDefault(x, z, 0);
                    int distCode = data.riverDistanceLayer() == null ? 255 : data.riverDistanceLayer().sampleOrDefault(x, z, 255);
                    int baked = data.riverWaterYLayer() == null ? RiverStationColumn.WATER_NODATA : data.riverWaterYLayer().sampleOrNodata(x, z);
                    boolean baseWet = (Boolean) isBaseWet.invoke(null, gen, data, x, z, null);
                    boolean oceanCell = (Boolean) isOceanChannelCell.invoke(null, gen, data, x, z, null);
                    boolean isCh = (Boolean) oceanChannel.invoke(field, li);
                    float edge = ((Number) edgeDist.invoke(field, li)).floatValue();
                    boolean edgeOcean = (Boolean) edgeIsOcean.invoke(field, li);
                    int resolvedHw = (Integer) resolveHw.invoke(gen, data, x, z, null);
                    int bowl = 0;
                    int bedPlane = oceanFloorY;
                    int bedClamp = oceanFloorY;
                    int bedMerge = oceanFloorY;
                    if (isCh || field.kind(li) == UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER || field.kind(li) == UkGeoChunkGenerator.CombinedWaterField.KIND_BRIDGED_MOUTH) {
                        bowl = (Integer) bowlDepth.invoke(gen, data, field, li, x, z, null);
                        int waterY = field.waterY(li);
                        bedPlane = RiverWaterPlane.bedUnderPlane(waterY, bowl, minBuildY);
                        bedClamp = Math.min(bedPlane, oceanFloorY);
                        bedMerge = (Integer) mergeBed.invoke(gen, field, li, bedClamp);
                    } else if (baseWet && !oceanCell && (state.contains("NODATA") || state.contains("NEGATIVE") || rawDm <= 0)) {
                        gaps++;
                    }
                    if (isCh) {
                        channel++;
                    }
                    int finalTop = col.terrainTop();
                    boolean hasWater = col.river().hasWater();
                    int finalWater = hasWater ? col.river().waterSurfaceY() : -999;
                    int delta = finalTop - oceanFloorY;
                    boolean raisedCell = finalTop > oceanFloorY;
                    if (raisedCell) {
                        raised++;
                    }
                    minFloor = Math.min(minFloor, oceanFloorY);
                    maxFloor = Math.max(maxFloor, oceanFloorY);
                    minFinal = Math.min(minFinal, finalTop);
                    maxFinal = Math.max(maxFinal, finalTop);
                    csv.add(String.format(Locale.ROOT,
                        "%d,%d,%s,%d,%d,%.2f,%.4f,%d,%d,%d,%d,%d,%d,%s,%s,%d,%s,%.2f,%s,%d,%d,%d,%d,%d,%s,%d,%s,%d",
                        x, z, state, rawDm, oceanFloorY, landDist, slopeWeight,
                        reachId, raster, hwLayer, resolvedHw, distCode, baked,
                        baseWet, oceanCell, field.kind(li), isCh, edge, edgeOcean,
                        bowl, bedPlane, bedClamp, bedMerge,
                        finalTop, hasWater, finalWater, raisedCell, delta));
                }
            }
            String name = "site_" + cx + "_" + cz;
            Files.write(outDir.resolve(name + "_stages.csv"), csv, StandardCharsets.UTF_8);
            List<String> summary = new ArrayList<>();
            summary.add("site=" + cx + "," + cz + " radius=" + radius);
            summary.add("oceanFloorY range=" + minFloor + ".." + maxFloor);
            summary.add("finalTerrainTop range=" + minFinal + ".." + maxFinal);
            summary.add("oceanChannelCells=" + channel);
            summary.add("raisedAboveOceanFloor=" + raised);
            summary.add("possibleMaskGapsApprox=" + gaps);
            // Cross-section through centre along X
            summary.add("crossX_z=" + cz);
            summary.add("off,x,floor,bedMerge,final,channel,raster,reach,edge");
            for (int dx = -40; dx <= 40; dx++) {
                int x = cx + dx;
                int z = cz;
                ChunkTerrainPlanner.ColumnPlan col = RiverOceanNodataDiagnosticsTest.sampleCol(rig, planMap, x, z);
                UkGeoChunkGenerator.CombinedWaterField field = gen.debugCombinedWaterField(data, x, z);
                int li = field.localIndex(x, z);
                boolean isCh = (Boolean) oceanChannel.invoke(field, li);
                float edge = ((Number) edgeDist.invoke(field, li)).floatValue();
                int floor = gen.computeSurfaceY(data, null, x, z);
                int bedMerge = floor;
                if (isCh) {
                    int bowl = (Integer) bowlDepth.invoke(gen, data, field, li, x, z, null);
                    int bedClamp = Math.min(RiverWaterPlane.bedUnderPlane(field.waterY(li), bowl, minBuildY), floor);
                    bedMerge = (Integer) mergeBed.invoke(gen, field, li, bedClamp);
                }
                int raster = data.riverLayer() == null ? 0 : data.riverLayer().sampleOrDefault(x, z, 0);
                int reachId = data.riverReachIdLayer() == null ? 0 : data.riverReachIdLayer().sampleOrDefault(x, z, 0);
                summary.add(String.format(Locale.ROOT, "%d,%d,%d,%d,%d,%s,%d,%d,%.2f",
                    dx, x, floor, bedMerge, col.terrainTop(), isCh, raster, reachId, edge));
            }
            Files.write(outDir.resolve(name + "_summary.txt"), summary, StandardCharsets.UTF_8);
            System.out.println("Wrote " + name + " raised=" + raised + " channel=" + channel
                + " floor=" + minFloor + ".." + maxFloor + " final=" + minFinal + ".." + maxFinal);
        }
    }
}
