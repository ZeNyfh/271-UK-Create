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

        // With production slope radius, mid-ocean around micros is beyond the northern coast → uniform deepFloor.
        // Nearshore band still sees the coast; micros must never seed either band.
        int slopeRadius = UkGeoChunkGenerator.OCEAN_FLOOR_SLOPE_RADIUS;
        int towerLike = 0;
        int maxNeighborStep = 0;
        for (int z = 48; z <= 80; z++) {
            for (int x = 48; x <= 80; x++) {
                Optional<?> exact = (Optional<?>) nearestLand.invoke(gen, null, x, z, slopeRadius, 1, true, null);
                Optional<?> stepped = (Optional<?>) nearestLand.invoke(gen, null, x, z, slopeRadius, 8, true, null);
                assertEquals(exact.isPresent(), stepped.isPresent(),
                    "step-1 and step-8 presence must agree at " + x + "," + z);
                if (exact.isPresent()) {
                    double dExact = blocksOf(exact.get());
                    double dStepped = blocksOf(stepped.get());
                    assertEquals(dExact, dStepped, 1e-6,
                        "refined step-8 search must match step-1 at " + x + "," + z + " exact=" + dExact + " stepped=" + dStepped);
                    assertTrue(dExact > 10.0,
                        "ocean near micros must follow far coastline, not local speckles; dist=" + dExact + " at " + x + "," + z);
                }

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

        // Mid-ocean columns around micros must sit on deepFloor (beyond shelf) — not a micro shelf.
        int adjacentFloor = gen.computeSurfaceY(rig.runtimeData(), null, 64, 67);
        int neighborFloor = gen.computeSurfaceY(rig.runtimeData(), null, 65, 67);
        assertTrue(Math.abs(adjacentFloor - neighborFloor) <= 6,
            "mid-ocean floor near micros must be locally smooth; a=" + adjacentFloor + " b=" + neighborFloor);
        assertTrue(adjacentFloor < gen.seaLevel() - 20,
            "mid-ocean floor must follow deep floor / far coastline, not a micro shelf; floor=" + adjacentFloor);

        // Window EDT must agree with null-window fallback and keep the same ocean-floor smoothness.
        HeightTileWindow hw = HeightTileWindow.forChunk(
            rig.runtimeData().height(), rig.runtimeData().manifest(), 48, 48, gen.sampleMargin());
        hw.setLandSeedPolicy(gen.dryLandSeedPolicy());
        assertTrue(hw.coversBox(64 - slopeRadius, 66 - slopeRadius, 64 + slopeRadius, 66 + slopeRadius),
            "window must cover ocean-floor slope radius");
        int edtTowerLike = 0;
        int edtMaxStep = 0;
        for (int z = 48; z <= 80; z++) {
            for (int x = 48; x <= 80; x++) {
                Optional<?> exact = (Optional<?>) nearestLand.invoke(gen, null, x, z, slopeRadius, 1, true, null);
                Optional<?> viaEdt = (Optional<?>) nearestLand.invoke(gen, hw, x, z, slopeRadius, 8, true, null);
                assertEquals(exact.isPresent(), viaEdt.isPresent(), "EDT presence must match null-window at " + x + "," + z);
                if (exact.isPresent()) {
                    assertEquals(blocksOf(exact.get()), blocksOf(viaEdt.get()), 1e-6,
                        "window EDT step-8 must match step-1 at " + x + "," + z);
                }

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
    void edtHorizontalPassRunsWhenEveryColumnHasASeed() throws Exception {
        // Reproduce the all-finite row early-out: a far N–S coast puts ≥1 land seed in every
        // column (vertical EDT fills the whole field), plus a sparse N–S ridge so correct 2D
        // distance must still propagate horizontally. Skipping the row pass leaves ocean-floor stripes.
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        fillOceanNodata(g, 0, 127, 0, 127);
        fillLandBox(g, 0, 127, 0, 7, 18.0); // far northern coast → seed in every column
        fillLandBox(g, 64, 64, 16, 112, 18.0); // N–S ridge (one column of land amid open water)
        keepTilesValid(g);
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(g.writeTo(temp.resolve("edt_horizontal_pass")));
        UkGeoChunkGenerator gen = rig.generator();

        // Explicit wide margin: this test validates 2D EDT continuity, not production slope radius.
        HeightTileWindow hw = HeightTileWindow.forChunk(
            rig.runtimeData().height(), rig.runtimeData().manifest(), 48, 48, 96);
        hw.setLandSeedPolicy(gen.dryLandSeedPolicy());
        int slopeRadius = UkGeoChunkGenerator.OCEAN_FLOOR_SLOPE_RADIUS;
        assertTrue(hw.coversBox(40, 48, 64 + slopeRadius + 8, 96),
            "window must cover ridge-adjacent and beyond-shelf ocean probe");

        int radius = 96;
        double maxDistJump = 0.0;
        int cliffLike = 0;
        int maxDeepFloorStep = 0;
        // Probe open water east of the ridge, away from the northern coast and tile keepers.
        for (int z = 48; z <= 96; z++) {
            for (int x = 66; x <= 88; x++) {
                double d = hw.nearestLandBlocksOrNeg(x, z, radius);
                assertTrue(d >= 0.0, "ocean cell must see land within radius at " + x + "," + z);
                // Adjacent ocean columns must be Lipschitz in land distance (Δ ≤ ~1).
                double dx = hw.nearestLandBlocksOrNeg(x + 1, z, radius);
                if (dx >= 0.0) {
                    maxDistJump = Math.max(maxDistJump, Math.abs(d - dx));
                    assertTrue(Math.abs(d - dx) <= 1.5,
                        "adjacent ocean columns must not stripe after EDT; |d-dx|="
                            + Math.abs(d - dx) + " at " + x + "," + z
                            + " d=" + d + " dx=" + dx);
                }
            }
            // Floor continuity beyond the production shelf from ridge at x=64.
            int x0 = 64 + slopeRadius;
            for (int x = x0; x <= x0 + 6 && x < 126; x++) {
                int floor = gen.computeSurfaceY(rig.runtimeData(), hw, x, z);
                int floorE = gen.computeSurfaceY(rig.runtimeData(), hw, x + 1, z);
                int step = Math.abs(floor - floorE);
                maxDeepFloorStep = Math.max(maxDeepFloorStep, step);
                if (step >= 12) {
                    cliffLike++;
                }
            }
        }
        assertEquals(0, cliffLike, "no ≥12-block ocean-floor cliffs beyond shelf; maxStep=" + maxDeepFloorStep);
        assertTrue(maxDeepFloorStep <= 2, "beyond slope radius floor must be uniform deepFloor; maxStep=" + maxDeepFloorStep);
        assertTrue(maxDistJump <= 1.5, "land-distance Lipschitz across columns; maxJump=" + maxDistJump);
    }

    @Test
    void sparseMarshFingersDoNotPaintOceanFloorRings() throws Exception {
        // 1-wide emergent marsh fingers across a bay seed dry-land EDT (neighbour rule) but must
        // NOT seed ocean-floor EDT (need support >= 5). Mid-bay floor stays flat deepFloor; a
        // continuous coast still produces a rising nearshore shelf.
        // BenchmarkWorkloads heightScale≈0.27: ~2.5 m emerges as exactly 1 block (not solid ≥2).
        DryLandSeedPolicy policy = new DryLandSeedPolicy(
            BenchmarkWorkloads.HEIGHT_SCALE,
            BenchmarkWorkloads.LOWLAND_EXTRA_SCALE,
            120.0
        );
        short marshDm = 25; // 2.5 m → 1 block under test heightScale
        assertTrue(policy.emergesAboveSea(marshDm), "marsh dm must emerge under test heightScale");
        assertEquals(1, policy.blocksAboveSea(marshDm), "marsh must be 1-block islets under test heightScale");

        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        fillOceanNodata(g, 0, 127, 0, 127);
        fillLandBox(g, 0, 127, 0, 7, 18.0); // continuous northern coast (solid land)
        int[] fingerXs = {40, 56, 72, 88};
        for (int fx : fingerXs) {
            for (int z = 24; z <= 96; z++) {
                setRawDm(g, fx, z, marshDm);
            }
        }
        keepTilesValid(g);
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(g.writeTo(temp.resolve("marsh_fingers")));
        UkGeoChunkGenerator gen = rig.generator();
        policy = gen.dryLandSeedPolicy();
        assertEquals(1, policy.blocksAboveSea(marshDm), "generator policy must keep marsh at 1 block");

        // Finger cells are dry-land seeds (4-neighbour along the finger) but not ocean-floor seeds.
        assertTrue(
            HeightTileWindow.isDryLandSeedSample(
                policy, marshDm, R16HeightTileLayer.NODATA, R16HeightTileLayer.NODATA, marshDm, marshDm),
            "1-wide finger with N/S neighbours remains a dry-land seed"
        );
        assertFalse(
            HeightTileWindow.isOceanFloorLandSeedSample(
                policy,
                marshDm,
                R16HeightTileLayer.NODATA, R16HeightTileLayer.NODATA, marshDm, marshDm,
                R16HeightTileLayer.NODATA, R16HeightTileLayer.NODATA,
                R16HeightTileLayer.NODATA, R16HeightTileLayer.NODATA
            ),
            "1-wide finger (support=2) must not be an ocean-floor seed"
        );

        // Wide window covering northern coast + mid-bay (production margin alone is too narrow for this probe).
        HeightTileWindow hw = HeightTileWindow.forChunk(
            rig.runtimeData().height(), rig.runtimeData().manifest(), 48, 16, 64);
        hw.setLandSeedPolicy(policy);
        int slopeRadius = UkGeoChunkGenerator.OCEAN_FLOOR_SLOPE_RADIUS;

        // Mid-bay between fingers: ocean-floor distance ignores fingers; floor is deep and flat.
        int bowlLike = 0;
        int maxStep = 0;
        int midBayFloor = gen.computeSurfaceY(rig.runtimeData(), hw, 64, 64);
        assertTrue(midBayFloor < gen.seaLevel() - 20,
            "mid-bay must be deepFloor / far-shelf, not a marsh bowl; floor=" + midBayFloor);
        for (int z = 48; z <= 80; z++) {
            for (int x = 48; x <= 80; x++) {
                // Skip the finger cells themselves (they are land columns).
                boolean onFinger = false;
                for (int fx : fingerXs) {
                    if (x == fx) {
                        onFinger = true;
                        break;
                    }
                }
                if (onFinger) {
                    continue;
                }
                double oceanDist = hw.nearestOceanFloorLandBlocksOrNeg(x, z, slopeRadius);
                // Fingers are within a few blocks via dry-land EDT, but ocean-floor must ignore them.
                double dryDist = hw.nearestLandBlocksOrNeg(x, z, slopeRadius);
                if (dryDist >= 0.0 && dryDist <= 8.0) {
                    assertTrue(oceanDist < 0.0 || oceanDist > 20.0,
                        "ocean-floor EDT must ignore nearby marsh fingers at " + x + "," + z
                            + " dry=" + dryDist + " ocean=" + oceanDist);
                }
                int floor = gen.computeSurfaceY(rig.runtimeData(), hw, x, z);
                // Local maxima / bowls vs 4-neighbours: no ≥12 ring cliffs mid-bay.
                for (int[] o : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    int nx = x + o[0];
                    int nz = z + o[1];
                    if (nx < 48 || nx > 80 || nz < 48 || nz > 80) {
                        continue;
                    }
                    boolean nFinger = false;
                    for (int fx : fingerXs) {
                        if (nx == fx) {
                            nFinger = true;
                            break;
                        }
                    }
                    if (nFinger) {
                        continue;
                    }
                    int nf = gen.computeSurfaceY(rig.runtimeData(), hw, nx, nz);
                    int step = Math.abs(floor - nf);
                    maxStep = Math.max(maxStep, step);
                    if (step >= 12) {
                        bowlLike++;
                    }
                    // Ring-like local max: cell higher than all water neighbours by ≥12.
                    if (floor - nf >= 12) {
                        bowlLike++;
                    }
                }
            }
        }
        assertEquals(0, bowlLike, "marsh fingers must not create ≥12-block mid-bay floor bowls/rings; maxStep=" + maxStep);
        assertTrue(maxStep <= 6, "mid-bay ocean floor should stay continuous; maxStep=" + maxStep);

        // Continuous coastline still produces a nearshore shelf; beyond radius → deepFloor.
        // Coast ends ~z=7 → z=10 (d≈3) shallower than z=18 (d≈11); probe past radius for deepFloor.
        int nearShore = gen.computeSurfaceY(rig.runtimeData(), hw, 64, 10);
        int midShelf = gen.computeSurfaceY(rig.runtimeData(), hw, 64, 18);
        int farBay = gen.computeSurfaceY(rig.runtimeData(), hw, 64, 64);
        assertTrue(nearShore > midShelf,
            "nearshore shelf must rise toward coast; near=" + nearShore + " mid=" + midShelf);
        assertTrue(midShelf >= farBay,
            "floor must deepen away from coast; mid=" + midShelf + " far=" + farBay);
        assertTrue(nearShore > farBay + 5,
            "shelf dynamic range toward coast; near=" + nearShore + " far=" + farBay);
        int beyondShelfZ = 7 + slopeRadius + 2;
        assertEquals(farBay, gen.computeSurfaceY(rig.runtimeData(), hw, 64, beyondShelfZ),
            "beyond slope radius mid-bay must be uniform deepFloor; z=" + beyondShelfZ);
    }

    @Test
    void smallIslandDoesNotPaintCircularOceanFloorShelf() throws Exception {
        // A compact 5x5 emergent island qualifies as local ocean-floor seed candidates but its
        // 4-connected component (25) is below OCEAN_FLOOR_MIN_LAND_COMPONENT (48), so it must
        // not raise nearby open-water floor. A large continuous coast still seeds a nearshore shelf.
        assertEquals(48, HeightTileWindow.OCEAN_FLOOR_MIN_LAND_COMPONENT,
            "component threshold must stay at the documented default unless overridden");

        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        fillOceanNodata(g, 0, 127, 0, 127);
        fillLandBox(g, 0, 127, 0, 7, 18.0); // large northern coast (≥48 seeds)
        // 5x5 island far from coast (center ~64,64) — solid enough for ocean-floor candidate seeds.
        fillLandBox(g, 62, 66, 62, 66, 18.0);
        keepTilesValid(g);
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(g.writeTo(temp.resolve("small_island_shelf")));
        UkGeoChunkGenerator gen = rig.generator();
        DryLandSeedPolicy policy = gen.dryLandSeedPolicy();

        HeightTileWindow hw = HeightTileWindow.forChunk(
            rig.runtimeData().height(), rig.runtimeData().manifest(), 48, 48, 64);
        hw.setLandSeedPolicy(policy);

        assertFalse(hw.isOceanFloorLandSeedAt(64, 64),
            "5x5 island cell must not remain an ocean-floor seed after component filter");
        assertTrue(hw.isOceanFloorLandSeedAt(64, 4),
            "continuous coastal bulk must remain an ocean-floor seed");

        int deepFloor = gen.oceanDeepFloorY();
        int raised = 0;
        int maxRaise = 0;
        // Water ring ~8–15 blocks from island centre — would sit on a circular shelf if seeded.
        for (int z = 49; z <= 79; z++) {
            for (int x = 49; x <= 79; x++) {
                if (x >= 62 && x <= 66 && z >= 62 && z <= 66) {
                    continue; // island land columns
                }
                int dx = x - 64;
                int dz = z - 64;
                int distSq = dx * dx + dz * dz;
                if (distSq < 8 * 8 || distSq > 15 * 15) {
                    continue;
                }
                int floor = gen.computeSurfaceY(rig.runtimeData(), hw, x, z);
                int raise = floor - deepFloor;
                maxRaise = Math.max(maxRaise, raise);
                if (raise > 5) {
                    raised++;
                }
            }
        }
        assertEquals(0, raised,
            "small island must not raise mid-water floor above deepFloor+5; maxRaise=" + maxRaise
                + " deepFloor=" + deepFloor);
        assertTrue(maxRaise <= 5, "mid-water near island must stay near deepFloor; maxRaise=" + maxRaise);

        // Large coastal landmass still creates a nearshore shelf.
        int nearShore = gen.computeSurfaceY(rig.runtimeData(), hw, 64, 10);
        int midShelf = gen.computeSurfaceY(rig.runtimeData(), hw, 64, 18);
        int farBay = gen.computeSurfaceY(rig.runtimeData(), hw, 80, 80);
        assertTrue(nearShore > midShelf,
            "coastal shelf must rise toward shore; near=" + nearShore + " mid=" + midShelf);
        assertTrue(nearShore > farBay + 5,
            "coastal shelf must sit above far-bay deepFloor; near=" + nearShore + " far=" + farBay);
        assertTrue(Math.abs(farBay - deepFloor) <= 1,
            "far bay should be deepFloor; far=" + farBay + " deep=" + deepFloor);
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
            Optional<?> a = (Optional<?>) nearestLand.invoke(gen, null, x, cz, 20, 8, true, null);
            Optional<?> b = (Optional<?>) nearestLand.invoke(gen, null, x, cz, 20, 1, true, null);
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
