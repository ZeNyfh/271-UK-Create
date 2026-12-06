package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RiverLakeProfileDiagnosticsTest {
    @TempDir
    Path temp;

    @BeforeAll
    static void bootstrapMinecraft() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void optionalExtractGbCrossSections() throws Exception {
        String outProp = System.getProperty("ukgeo.dumpGbProfiles", "").trim();
        if (outProp.isEmpty()) {
            return;
        }
        Path gbRoot = Path.of(System.getProperty("ukgeo.gbDataRoot", "../../tools/ukgeo-tools/uk_world_data_gb")).toAbsolutePath().normalize();
        assertTrue(Files.isDirectory(gbRoot), "Missing GB dataset root: " + gbRoot);

        Path overlay = createReadOnlyGbPackedRiverOverlay(gbRoot, temp.resolve("gb_overlay"));
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(overlay);
        UkGeoChunkGenerator gen = rig.generator();
        UkGeoChunkGenerator.RuntimeData data = rig.runtimeData();
        Map<Long, ChunkTerrainPlanner.Plan> planMap = chunkPlanMap(gen);

        Path outDir = Path.of(outProp);
        Files.createDirectories(outDir);

        record SectionSpec(String name, int x0, int z0, int dx, int dz, int steps) {}
        List<SectionSpec> sections = List.of(
            // 1a. Narrow river (order 1, hw=2) on incised valley terrain at (-732, -188)
            new SectionSpec("narrow_river_steep_-732_-188", -752, -188, 1, 0, 41),
            // 1b. Narrow river (order 1, hw=2) with steep west bank at (576, 284)
            new SectionSpec("narrow_river_steep_576_284", 560, 284, 1, 0, 32),
            // 2a. Wide river (order 5, hw=10) with high SE bank at (-195, 333)
            new SectionSpec("wide_river_steep_-195_333", -212, 316, 1, 1, 38),
            // 2b. Wide river (order 5, hw=10) on flat floodplain at (668, -240)
            new SectionSpec("wide_river_flat_668_-240", 640, -240, 1, 0, 58),
            // 3a. Narrow river entering lake Comp 7 from south (longitudinal along mouth)
            new SectionSpec("river_entering_lake_longitudinal_286_158", 285, 168, 1, -1, 24),
            // 3b. Transverse across mouth where river enters lake Comp 7 at z=158
            new SectionSpec("river_entering_lake_transverse_z158", 268, 158, 1, 0, 36),
            // 4a. Wide river (hw=10) passing through / alongside lake Comp 4 at z=74
            new SectionSpec("river_through_lake_comp4_z74", 246, 74, 1, 0, 58),
            // 4b. Wide river (hw=10) passing through lake Comp 4 middle at z=52
            new SectionSpec("river_through_lake_comp4_z52", 240, 52, 1, 0, 66),
            // 4c. Wide river (hw=10) oblique intersection with lake Comp 8 at z=450
            new SectionSpec("river_through_lake_comp8_z450", -405, 450, 1, 0, 58),
            // 4d. Wide river (hw=10) north tip intersection with lake Comp 8 at z=393
            new SectionSpec("river_through_lake_comp8_z393", -360, 393, 1, 0, 36)
        );

        for (SectionSpec spec : sections) {
            List<String> lines = new ArrayList<>();
            lines.add("step,worldX,worldZ,rawDemY,originalSurfaceY,finalTerrainY,riverDistance,halfWidth,reachId,stationId,bakedWaterY,effectiveLake,classification,finalWaterY,finalBedY");
            for (int i = 0; i < spec.steps(); i++) {
                int wx = spec.x0() + i * spec.dx();
                int wz = spec.z0() + i * spec.dz();
                ChunkTerrainPlanner.Plan plan = ensureChunkPlanned(rig, planMap, Math.floorDiv(wx, 16), Math.floorDiv(wz, 16));
                int lx = Math.floorMod(wx, 16);
                int lz = Math.floorMod(wz, 16);
                ChunkTerrainPlanner.ColumnPlan col = plan.columns()[lz * 16 + lx];
                UkGeoChunkGenerator.RiverShape rs = col.river();

                int dm = data.height().sampleDecimetresOrNodata(wx, wz);
                int rawDemY = dm == R16HeightTileLayer.NODATA ? -9999 : rawDemYFromDm(dm);
                UkGeoChunkGenerator.RiverDistance rd = gen.nearestRiver(data, wx, wz, 48, null);
                double rDist = rd.found() ? rd.blocks() : -1.0;
                int centerHw = data.riverHalfWidthLayer() == null ? 0 : data.riverHalfWidthLayer().sampleOrDefault(wx, wz, 0);
                int hw = Math.max(centerHw, rd.found() ? rd.halfWidth() : 0);
                int reachId = data.riverReachIdLayer() == null ? 0 : data.riverReachIdLayer().sampleOrDefault(wx, wz, 0);
                int stationId = data.riverStationIdLayer() == null ? 65535 : data.riverStationIdLayer().sampleOrDefault(wx, wz, 65535);
                int bakedWy = data.riverWaterYLayer() == null ? RiverStationColumn.WATER_NODATA : data.riverWaterYLayer().sampleOrNodata(wx, wz);
                boolean effLake = gen.isEffectiveLakeCell(data, wx, wz, null);

                String cls;
                if (rs.hasWater()) {
                    cls = rs.lake() ? "wet_lake" : "wet_river";
                } else if (rs.influenced()) {
                    cls = reachId != 0 && bakedWy != RiverStationColumn.WATER_NODATA ? "river_bank" : "lake_bank";
                } else {
                    cls = "unaffected";
                }
                String waterYStr = rs.hasWater() ? Integer.toString(rs.waterSurfaceY()) : "";
                String bedYStr = rs.hasWater() ? Integer.toString(col.terrainTop()) : "";

                lines.add(String.format(Locale.ROOT,
                    "%d,%d,%d,%d,%d,%d,%.2f,%d,%d,%d,%d,%s,%s,%s,%s",
                    i, wx, wz, rawDemY, col.originalSurfaceY(), col.terrainTop(),
                    rDist, hw, reachId, stationId, bakedWy, effLake, cls, waterYStr, bedYStr
                ));
            }
            Files.write(outDir.resolve(spec.name() + ".csv"), lines, StandardCharsets.UTF_8);
            System.out.println("Wrote " + spec.name() + ".csv (" + spec.steps() + " rows)");
        }
    }

    static Path createReadOnlyGbPackedRiverOverlay(Path gbRoot, Path overlayDir) throws IOException {
        Files.createDirectories(overlayDir);
        for (String dir : List.of("height", "surface_geology", "vegetation", "biome_regions", "ores", "water")) {
            Path target = gbRoot.resolve(dir);
            if (Files.exists(target)) {
                Files.createSymbolicLink(overlayDir.resolve(dir), target);
            }
        }
        JsonObject manifest = JsonParser.parseString(Files.readString(gbRoot.resolve("manifest.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject rivers = manifest.getAsJsonObject("rivers");
        if (rivers != null) {
            rivers.addProperty("storage", "regions");
            rivers.addProperty("order_storage", "regions");
            rivers.addProperty("half_width_storage", "regions");
            rivers.addProperty("distance_storage", "regions");
        }
        Files.writeString(overlayDir.resolve("manifest.json"), new GsonBuilder().setPrettyPrinting().create().toJson(manifest), StandardCharsets.UTF_8);
        return overlayDir;
    }

    private static ChunkTerrainPlanner.Plan ensureChunkPlanned(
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
    private static Map<Long, ChunkTerrainPlanner.Plan> chunkPlanMap(UkGeoChunkGenerator generator) throws Exception {
        Field f = UkGeoChunkGenerator.class.getDeclaredField("chunkPlans");
        f.setAccessible(true);
        return (Map<Long, ChunkTerrainPlanner.Plan>) f.get(generator);
    }


    @Test
    void realGbDatasetProfilesVerifySmoothBanksAndSeamlessLakesWhenAvailable() throws Exception {
        Path gbRoot = Path.of(System.getProperty("ukgeo.gbDataRoot", "../../tools/ukgeo-tools/uk_world_data_gb")).toAbsolutePath().normalize();
        Assumptions.assumeTrue(Files.isDirectory(gbRoot) && Files.isRegularFile(gbRoot.resolve("manifest.json")),
            "Local GB dataset not present at " + gbRoot);

        Path overlay = createReadOnlyGbPackedRiverOverlay(gbRoot, temp.resolve("gb_verify_overlay"));
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(overlay);
        UkGeoChunkGenerator gen = rig.generator();
        Map<Long, ChunkTerrainPlanner.Plan> planMap = chunkPlanMap(gen);

        // 1. Narrow incised river at (-732, -188): zero >1-block steps across [-752..-712]
        int prevY = sampleCol(rig, planMap, -752, -188).terrainTop();
        for (int x = -751; x <= -712; x++) {
            int y = sampleCol(rig, planMap, x, -188).terrainTop();
            assertTrue(Math.abs(y - prevY) <= 1, "Steep step on narrow GB river at x=" + x + ": " + prevY + " -> " + y);
            prevY = y;
        }

        // 2. Wide steep-banked river at (-195, 333): former 13-block vertical cliff (68->81) must now be <=3 per diagonal step
        prevY = sampleCol(rig, planMap, -212, 316).terrainTop();
        for (int i = 1; i < 38; i++) {
            int y = sampleCol(rig, planMap, -212 + i, 316 + i).terrainTop();
            assertTrue(Math.abs(y - prevY) <= 3, "Vertical cliff remained on (-195,333) diagonal at step=" + i + ": " + prevY + " -> " + y);
            prevY = y;
        }

        // 3. Wide flat floodplain river at (668, -240): bowl cross-section with <=1-block steps across [640..697]
        prevY = sampleCol(rig, planMap, 640, -240).terrainTop();
        for (int x = 641; x <= 697; x++) {
            int y = sampleCol(rig, planMap, x, -240).terrainTop();
            assertTrue(Math.abs(y - prevY) <= 1, "Abrupt step on wide flat GB river at x=" + x + ": " + prevY + " -> " + y);
            prevY = y;
        }

        // 4. River passing through Lake Comp 4 at z=52 (x=255..305) and z=74 (x=246..295): continuous water, flat Y=70, no sills
        for (int x = 255; x <= 305; x++) {
            ChunkTerrainPlanner.ColumnPlan c = sampleCol(rig, planMap, x, 52);
            assertTrue(c.river().hasWater(), "Internal dry bank in Lake Comp 4 at (" + x + ",52)");
            assertEquals(70, c.river().waterSurfaceY());
        }
        for (int x = 246; x <= 295; x++) {
            ChunkTerrainPlanner.ColumnPlan c = sampleCol(rig, planMap, x, 74);
            assertTrue(c.river().hasWater(), "Internal dry bank at Lake Comp 4 outlet (" + x + ",74)");
            assertEquals(70, c.river().waterSurfaceY());
        }

        // 5. Wide river oblique intersection with Lake Comp 8 at z=450 (x=-405..-359): single flat water surface Y=72, no 72->71 step
        for (int x = -405; x <= -359; x++) {
            ChunkTerrainPlanner.ColumnPlan c = sampleCol(rig, planMap, x, 450);
            assertTrue(c.river().hasWater(), "Disconnected water at Lake Comp 8 (" + x + ",450)");
            assertEquals(72, c.river().waterSurfaceY(), "Water elevation step at Lake Comp 8 (" + x + ",450)");
        }
    }

    private static ChunkTerrainPlanner.ColumnPlan sampleCol(
        BenchmarkWorkloads.GeneratorRig rig,
        Map<Long, ChunkTerrainPlanner.Plan> planMap,
        int wx,
        int wz
    ) {
        ChunkTerrainPlanner.Plan plan = ensureChunkPlanned(rig, planMap, Math.floorDiv(wx, 16), Math.floorDiv(wz, 16));
        return plan.columns()[Math.floorMod(wz, 16) * 16 + Math.floorMod(wx, 16)];
    }

    private static int rawDemYFromDm(int dm) {
        double m = dm / 10.0;
        double lw = m <= 0.0 ? 1.0 : 1.0 - Math.clamp(m / 120.0, 0.0, 1.0);
        return 64 + Math.round((float) (m * (0.27 + 0.045 * lw)));
    }

}
