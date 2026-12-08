package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import com.ukgeo.worldgen.RiverProfileAndLakeIntersectionTest.SyntheticGrid;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * WG3.5/WG3.6: isolated VALID micro-heights in NODATA ocean must not seed coastline distance
 * (or create local shelves/towers). Ocean floor must follow the far real coastline; window EDT
 * and null-window fallback must agree.
 */
class OceanFloorMicroHeightRegressionTest {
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
    void isolatedMicroHeightsDoNotCreateOceanFloorTowers() throws Exception {
        // 128x128 tile of NODATA ocean with a few VALID dm=2..8 samples off the step-8 lattice,
        // plus a real coastline so open-ocean slope still has a far land target.
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        fillOceanNodata(g, 0, 127, 0, 127);
        fillLandBox(g, 0, 127, 0, 7, 18.0); // far northern coast
        // Micro-heights deliberately at coordinates NOT on an 8-step lattice from neighbours.
        int[][] micros = {
            {61, 64}, {62, 65}, {63, 64}, {64, 66}, {65, 65}, {66, 64}, {67, 63}
        };
        short[] dms = {3, 5, 6, 8, 4, 2, 7};
        java.util.Set<Long> microKeys = new java.util.HashSet<>();
        for (int i = 0; i < micros.length; i++) {
            setRawDm(g, micros[i][0], micros[i][1], dms[i]);
            microKeys.add((((long) micros[i][0]) << 32) | (micros[i][1] & 0xffffffffL));
        }
        keepTilesValid(g);
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(g.writeTo(temp.resolve("micro_ocean")));
        UkGeoChunkGenerator gen = rig.generator();
        DryLandSeedPolicy policy = gen.dryLandSeedPolicy();

        Method nearestLand = UkGeoChunkGenerator.class.getDeclaredMethod(
            "nearestHeightLand", HeightTileWindow.class, int.class, int.class, int.class, int.class, boolean.class,
            UkGeoChunkGenerator.WaterShapeCache.class);
        nearestLand.setAccessible(true);

        // Isolated speckles must not be dry-land seeds (no neighbourhood / insufficient emergence).
        for (int i = 0; i < micros.length; i++) {
            assertFalse(
                HeightTileWindow.isDryLandSeedSample(
                    policy,
                    dms[i],
                    R16HeightTileLayer.NODATA,
                    R16HeightTileLayer.NODATA,
                    R16HeightTileLayer.NODATA,
                    R16HeightTileLayer.NODATA
                ),
                "isolated micro dm=" + dms[i] + " at " + micros[i][0] + "," + micros[i][1] + " must not be a dry-land seed"
            );
        }
        assertTrue(policy.emergesAboveSea(180), "18m coast must emerge above sea");
        assertTrue(
            HeightTileWindow.isDryLandSeedSample(policy, 180, 180, 180, 180, 180),
            "coastline neighbourhood must remain a dry-land seed"
        );

        // Exact land distance (step=1) and production path must agree; distance tracks far coast, not micros.
        int towerLike = 0;
        int maxNeighborStep = 0;
        for (int z = 48; z <= 80; z++) {
            for (int x = 48; x <= 80; x++) {
                Optional<?> exact = (Optional<?>) nearestLand.invoke(gen, null, x, z, 96, 1, true, null);
                Optional<?> stepped = (Optional<?>) nearestLand.invoke(gen, null, x, z, 96, 8, true, null);
                assertTrue(exact.isPresent() && stepped.isPresent(), "land should exist within slope radius at " + x + "," + z);
                double dExact = blocksOf(exact.get());
                double dStepped = blocksOf(stepped.get());
                assertEquals(dExact, dStepped, 1e-6,
                    "refined step-8 search must match step-1 at " + x + "," + z + " exact=" + dExact + " stepped=" + dStepped);
                assertTrue(dExact > 40.0,
                    "ocean near micros must follow far coastline, not local speckles; dist=" + dExact + " at " + x + "," + z);

                // Smoothness is about NODATA ocean floor only — exclude micro cells themselves.
                if (microKeys.contains((((long) x) << 32) | (z & 0xffffffffL))) {
                    continue;
                }
                int floor = gen.computeSurfaceY(rig.runtimeData(), null, x, z);
                for (int[] o : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    int nx = x + o[0];
                    int nz = z + o[1];
                    if (nx < 48 || nx > 80 || nz < 48 || nz > 80) {
                        continue;
                    }
                    if (microKeys.contains((((long) nx) << 32) | (nz & 0xffffffffL))) {
                        continue;
                    }
                    int nf = gen.computeSurfaceY(rig.runtimeData(), null, nx, nz);
                    int step = Math.abs(floor - nf);
                    maxNeighborStep = Math.max(maxNeighborStep, step);
                    if (step >= 12) {
                        towerLike++;
                    }
                }
            }
        }
        assertEquals(0, towerLike, "no >=12-block ocean-floor cliffs between 4-neighbours; maxStep=" + maxNeighborStep);
        assertTrue(maxNeighborStep <= 6, "ocean floor should vary smoothly around micro-heights; maxStep=" + maxNeighborStep);

        // Mid-ocean columns around micros must sit on the deep far-coast slope (not a local micro shelf near sea level).
        int adjacentFloor = gen.computeSurfaceY(rig.runtimeData(), null, 64, 67);
        int neighborFloor = gen.computeSurfaceY(rig.runtimeData(), null, 65, 67);
        assertTrue(Math.abs(adjacentFloor - neighborFloor) <= 6,
            "mid-ocean floor near micros must be locally smooth; a=" + adjacentFloor + " b=" + neighborFloor);
        assertTrue(adjacentFloor < gen.seaLevel() - 20,
            "mid-ocean floor must follow far coastline depth, not a micro shelf; floor=" + adjacentFloor);

        // Window EDT must agree with null-window fallback and keep the same ocean-floor smoothness.
        HeightTileWindow hw = HeightTileWindow.forChunk(
            rig.runtimeData().height(), rig.runtimeData().manifest(), 48, 48, gen.sampleMargin());
        hw.setLandSeedPolicy(gen.dryLandSeedPolicy());
        assertTrue(hw.coversBox(64 - 96, 66 - 96, 64 + 96, 66 + 96), "window must cover ocean-floor slope radius");
        int edtTowerLike = 0;
        int edtMaxStep = 0;
        for (int z = 48; z <= 80; z++) {
            for (int x = 48; x <= 80; x++) {
                Optional<?> exact = (Optional<?>) nearestLand.invoke(gen, null, x, z, 96, 1, true, null);
                Optional<?> viaEdt = (Optional<?>) nearestLand.invoke(gen, hw, x, z, 96, 8, true, null);
                assertTrue(exact.isPresent() && viaEdt.isPresent(), "EDT land should exist at " + x + "," + z);
                assertEquals(blocksOf(exact.get()), blocksOf(viaEdt.get()), 1e-6,
                    "window EDT step-8 must match step-1 at " + x + "," + z);

                if (microKeys.contains((((long) x) << 32) | (z & 0xffffffffL))) {
                    continue;
                }
                int floor = gen.computeSurfaceY(rig.runtimeData(), hw, x, z);
                for (int[] o : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    int nx = x + o[0];
                    int nz = z + o[1];
                    if (nx < 48 || nx > 80 || nz < 48 || nz > 80) {
                        continue;
                    }
                    if (microKeys.contains((((long) nx) << 32) | (nz & 0xffffffffL))) {
                        continue;
                    }
                    int nf = gen.computeSurfaceY(rig.runtimeData(), hw, nx, nz);
                    int step = Math.abs(floor - nf);
                    edtMaxStep = Math.max(edtMaxStep, step);
                    if (step >= 12) {
                        edtTowerLike++;
                    }
                }
            }
        }
        assertEquals(0, edtTowerLike, "EDT path: no >=12-block ocean-floor cliffs; maxStep=" + edtMaxStep);
        assertTrue(edtMaxStep <= 6, "EDT path floor should vary smoothly; maxStep=" + edtMaxStep);
    }

    @Test
    void realEstuaryMicroHeightsNoLongerMissNearestLand() throws Exception {
        if (!Boolean.getBoolean("ukgeo.runWg35RealFloorCheck")) {
            return;
        }
        Path root = Path.of("/tmp/ukgeo_wg3_overlay");
        assertTrue(java.nio.file.Files.isRegularFile(root.resolve("manifest.json")));
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        UkGeoChunkGenerator gen = rig.generator();
        Method nearestLand = UkGeoChunkGenerator.class.getDeclaredMethod(
            "nearestHeightLand", HeightTileWindow.class, int.class, int.class, int.class, int.class, boolean.class,
            UkGeoChunkGenerator.WaterShapeCache.class);
        nearestLand.setAccessible(true);
        int cx = 14547;
        int cz = 3754;
        int disagree = 0;
        int cliff = 0;
        Integer prev = null;
        for (int x = cx - 24; x <= cx + 24; x++) {
            Optional<?> a = (Optional<?>) nearestLand.invoke(gen, null, x, cz, 96, 8, true, null);
            Optional<?> b = (Optional<?>) nearestLand.invoke(gen, null, x, cz, 96, 1, true, null);
            double da = a.isPresent() ? blocksOf(a.get()) : -1;
            double db = b.isPresent() ? blocksOf(b.get()) : -1;
            if (Math.abs(da - db) > 0.6) {
                disagree++;
            }
            int floor = gen.computeSurfaceY(rig.runtimeData(), null, x, cz);
            if (prev != null && Math.abs(floor - prev) >= 12) {
                cliff++;
            }
            prev = floor;
        }
        assertEquals(0, disagree, "step-8 refined land distance must match step-1 along the estuary cross-section");
        assertEquals(0, cliff, "no >=12-block floor cliffs along the reported formation cross-section");
    }

    private static double blocksOf(Object land) throws Exception {
        Method m = land.getClass().getDeclaredMethod("blocks");
        m.setAccessible(true);
        return ((Number) m.invoke(land)).doubleValue();
    }

    private static void keepTilesValid(SyntheticGrid g) {
        for (int tz = 0; tz < g.depth / g.tileSize; tz++) {
            for (int tx = 0; tx < g.width / g.tileSize; tx++) {
                int x0 = g.minX + tx * g.tileSize + (tx % 2 == 0 ? 0 : g.tileSize - 4);
                int z0 = g.minZ + tz * g.tileSize + (tz % 2 == 0 ? 0 : g.tileSize - 4);
                boolean anyData = false;
                for (int z = tz * g.tileSize; z < (tz + 1) * g.tileSize && !anyData; z++) {
                    for (int x = tx * g.tileSize; x < (tx + 1) * g.tileSize; x++) {
                        if (g.heightDm[z * g.width + x] != R16HeightTileLayer.NODATA) {
                            anyData = true;
                            break;
                        }
                    }
                }
                if (!anyData) {
                    fillLandBox(g, x0, x0 + 3, z0, z0 + 3, 12.0);
                }
            }
        }
    }

    private static void fillOceanNodata(SyntheticGrid g, int x0, int x1, int z0, int z1) {
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                setRawDm(g, x, z, R16HeightTileLayer.NODATA);
            }
        }
    }

    private static void fillLandBox(SyntheticGrid g, int x0, int x1, int z0, int z1, double metres) {
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                g.setHeightMetres(x, z, metres);
            }
        }
    }

    private static void setRawDm(SyntheticGrid g, int wx, int wz, short raw) {
        int gx = wx - g.minX;
        int gz = wz - g.minZ;
        if (gx >= 0 && gx < g.width && gz >= 0 && gz < g.depth) {
            g.heightDm[gz * g.width + gx] = raw;
        }
    }
}
