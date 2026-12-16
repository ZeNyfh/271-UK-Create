package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ukgeo.worldgen.RiverProfileAndLakeIntersectionTest.PlannedWorld;
import com.ukgeo.worldgen.RiverProfileAndLakeIntersectionTest.SyntheticGrid;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * WG3.4 natural variable-width beaches: fourteen synthetic shoreline fixtures run through the full
 * planner, with top-down maps (W water, S sand, G grass/other land, R steep/rocky land, . no data),
 * beach-width histograms per water type, shared invariants, LOD agreement and order determinism.
 * Maps and histograms are written to {@code build/beach-fixtures} (override with -Dukgeo.beachFixtureOut).
 */
class BeachFixtureTest {
    private static final int SIZE = 128;
    private static final int LO = 16;
    private static final int HI = 111;
    private static final int AREA = HI - LO + 1;
    private static final String[] BODY_NAMES = {"none", "open_coast", "estuary", "large_lake", "small_pond", "riverbank"};
    private static final Map<String, String> REPORTS = new TreeMap<>();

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

    @AfterAll
    static void writeReports() throws Exception {
        Path out = Path.of(System.getProperty("ukgeo.beachFixtureOut", "build/beach-fixtures"));
        Files.createDirectories(out);
        StringBuilder summary = new StringBuilder();
        for (Map.Entry<String, String> e : REPORTS.entrySet()) {
            Files.writeString(out.resolve(e.getKey() + ".txt"), e.getValue(), StandardCharsets.UTF_8);
            summary.append(e.getValue(), 0, e.getValue().indexOf("\nmap:")).append("\n\n");
        }
        Files.writeString(out.resolve("SUMMARY.txt"), summary.toString(), StandardCharsets.UTF_8);
    }

    // ---- fixtures -------------------------------------------------------------------------------

    @Test
    void longStraightCoast() throws Exception {
        SyntheticGrid g = grid();
        for (int z = 0; z < SIZE; z++) {
            for (int x = 0; x < SIZE; x++) {
                if (z < 48) {
                    ocean(g, x, z);
                } else {
                    g.setHeightMetres(x, z, 2.0 + 0.08 * (z - 48)); // emergent under heightScale 0.27 (WG3.8)
                }
            }
        }
        Result r = run("01_long_straight_coast", g);
        assertCommon(r);
        int[] h = r.hist(ShoreBeach.BODY_OPEN_COAST);
        assertMostlyWithin(r, h, 2, 6 + ShoreBeach.CLOSE_GAP, 0.85);
        assertTrue(distinct(h) >= 2, "open-coast widths must vary along a straight coast: " + r.histLine(ShoreBeach.BODY_OPEN_COAST));
        double mean = mean(h);
        assertTrue(mean >= 2.0 && mean <= 6.5, "open-coast mean width " + mean);
        assertCoherentAlongRow(r, 48);
    }

    @Test
    void irregularCoast() throws Exception {
        SyntheticGrid g = grid();
        for (int z = 0; z < SIZE; z++) {
            for (int x = 0; x < SIZE; x++) {
                double coast = 52 + 10 * Math.sin(x / 9.0) + 6 * Math.sin(x / 23.0 + 1.0);
                if (z < coast) {
                    ocean(g, x, z);
                } else {
                    g.setHeightMetres(x, z, 2.0 + 0.06 * (z - coast)); // emergent under heightScale 0.27 (WG3.8)
                }
            }
        }
        Result r = run("02_irregular_coast", g);
        assertCommon(r);
        int[] h = r.hist(ShoreBeach.BODY_OPEN_COAST);
        assertMostlyWithin(r, h, 2, 6 + ShoreBeach.CLOSE_GAP, 0.8);
        assertTrue(distinct(h) >= 2, r.histLine(ShoreBeach.BODY_OPEN_COAST));
    }

    @Test
    void wideRiver() throws Exception {
        SyntheticGrid g = grid();
        g.fillHeightMetres(4.0);
        g.stampStraightRiverX(0, SIZE - 1, 64, 7, 5, 701, 64);
        Result r = run("03_wide_river", g);
        assertCommon(r);
        assertNoInlandBeachSand(r);
    }

    @Test
    void narrowStream() throws Exception {
        SyntheticGrid g = grid();
        g.fillHeightMetres(4.0);
        g.stampStraightRiverX(0, SIZE - 1, 64, 1, 1, 702, 64);
        Result r = run("04_narrow_stream", g);
        assertCommon(r);
        assertNoInlandBeachSand(r);
    }

    @Test
    void largeLake() throws Exception {
        SyntheticGrid g = grid();
        g.fillHeightMetres(6.0);
        g.stampCircularLake(64, 64, 36.0, 3.0);
        Result r = run("05_large_lake", g);
        assertCommon(r);
        assertNoInlandBeachSand(r);
    }

    @Test
    void smallIsolatedPond() throws Exception {
        SyntheticGrid g = grid();
        g.fillHeightMetres(6.0);
        g.stampCircularLake(64, 64, 6.0, 4.0);
        Result r = run("06_small_isolated_pond", g);
        assertCommon(r);
        assertNoInlandBeachSand(r);
        assertEquals('G', r.at(64, 80), "pond bank stays grass, not sand");
    }

    @Test
    void multipleClosePonds() throws Exception {
        SyntheticGrid g = grid();
        g.fillHeightMetres(6.0);
        g.stampCircularLake(36, 64, 6.0, 4.0);
        g.stampCircularLake(56, 64, 6.0, 4.0);
        g.stampCircularLake(100, 64, 6.0, 4.0);
        Result r = run("07_multiple_close_ponds", g);
        assertCommon(r);
        assertNoInlandBeachSand(r);
        assertEquals('G', r.at(78, 64), "no sand between ponds");
        assertEquals('G', r.at(64, 40), "no sand far from any pond");
    }

    @Test
    void multipleRiverBranches() throws Exception {
        SyntheticGrid g = grid();
        g.fillHeightMetres(4.0);
        g.stampStraightRiverX(0, SIZE - 1, 64, 4, 4, 703, 64);
        g.stampLineRiver(64, 64, 112, 16, 2, 2, 704, 64);
        g.stampLineRiver(64, 64, 16, 112, 3, 3, 705, 64);
        Result r = run("08_multiple_river_branches", g);
        assertCommon(r);
        assertNoInlandBeachSand(r);
    }

    @Test
    void riverIntoLake() throws Exception {
        SyntheticGrid g = grid();
        g.fillHeightMetres(6.0);
        g.stampCircularLake(64, 84, 26.0, 3.0);
        g.stampStraightRiverZ(64, 0, 60, 3, 3, 706, 67);
        Result r = run("09_river_into_lake", g);
        assertCommon(r);
        assertNoInlandBeachSand(r);
    }

    @Test
    void riverIntoOcean() throws Exception {
        SyntheticGrid g = grid();
        for (int z = 0; z < SIZE; z++) {
            for (int x = 0; x < SIZE; x++) {
                if (z < 40) {
                    ocean(g, x, z);
                } else {
                    g.setHeightMetres(x, z, 2.0 + 0.03 * (z - 40));
                }
            }
        }
        g.stampStraightRiverZ(64, 30, SIZE - 1, 4, 4, 707, 64);
        Result r = run("10_river_into_ocean", g);
        assertCommon(r);
        assertTrue(count(r.hist(ShoreBeach.BODY_ESTUARY)) > 10, "mouth must be classed as estuary: " + r.histLine(ShoreBeach.BODY_ESTUARY));
        assertTrue(count(r.hist(ShoreBeach.BODY_OPEN_COAST)) > 40, r.histLine(ShoreBeach.BODY_OPEN_COAST));
    }

    @Test
    void flatTerrain() throws Exception {
        SyntheticGrid g = grid();
        for (int z = 0; z < SIZE; z++) {
            for (int x = 0; x < SIZE; x++) {
                if (z < 48) {
                    ocean(g, x, z);
                } else {
                    // Must emerge above sea under production heightScale (WG3.8 effective dry-land).
                    g.setHeightMetres(x, z, 2.0);
                }
            }
        }
        Result r = run("11_flat_terrain", g);
        assertCommon(r);
        assertEquals(0, r.sandBeyond(ShoreBeach.MAX_WIDTH + ShoreBeach.CLOSE_GAP), "flat land must not fill inland");
        assertTrue(distinct(r.hist(ShoreBeach.BODY_OPEN_COAST)) >= 2, r.histLine(ShoreBeach.BODY_OPEN_COAST));
    }

    @Test
    void gentlySlopingCoast() throws Exception {
        SyntheticGrid g = grid();
        for (int z = 0; z < SIZE; z++) {
            for (int x = 0; x < SIZE; x++) {
                if (z < 48) {
                    ocean(g, x, z);
                } else {
                    // Shoreline must emerge (WG3.8); then rise inland so width stays <= flat.
                    g.setHeightMetres(x, z, 2.0 + 1.5 * (z - 48));
                }
            }
        }
        Result r = run("12_gently_sloping_coast", g);
        assertCommon(r);
        int[] h = r.hist(ShoreBeach.BODY_OPEN_COAST);
        assertMostlyWithin(r, h, 2, 6 + ShoreBeach.CLOSE_GAP, 0.85);
        double flatMean = mean(runFlatReference());
        assertTrue(mean(h) >= 2.0, "a gentle slope still carries a beach: " + r.histLine(ShoreBeach.BODY_OPEN_COAST));
        assertTrue(mean(h) <= flatMean, "a slope never widens the beach beyond flat ground: " + mean(h) + " vs " + flatMean);
    }

    @Test
    void steepCoastalCliff() throws Exception {
        SyntheticGrid g = grid();
        for (int z = 0; z < SIZE; z++) {
            for (int x = 0; x < SIZE; x++) {
                if (z < 48) {
                    ocean(g, x, z);
                } else {
                    g.setHeightMetres(x, z, Math.min(24.0, 2.0 + 9.0 * (z - 48)));
                }
            }
        }
        Result r = run("13_steep_coastal_cliff", g);
        assertCommon(r);
        int sandOnTop = 0;
        for (int z = 52; z <= HI; z++) {
            for (int x = LO; x <= HI; x++) {
                sandOnTop += r.at(x, z) == 'S' ? 1 : 0;
            }
        }
        assertEquals(0, sandOnTop, "no sand on or above a sea cliff");
    }

    @Test
    void rockyMountainLake() throws Exception {
        SyntheticGrid g = grid();
        for (int z = 0; z < SIZE; z++) {
            for (int x = 0; x < SIZE; x++) {
                double d = Math.hypot(x - 64, z - 64);
                g.setHeightMetres(x, z, 300.0 + Math.max(0.0, d - 16) * 2.5);
            }
        }
        g.stampCircularLake(64, 64, 16.0, 290.0);
        for (int z = 0; z < SIZE; z += 4) {
            for (int x = 0; x < SIZE; x += 4) {
                if (Math.hypot(x - 64, z - 64) > 18) {
                    g.setVegetationAtBlock(x, z, UkGeoChunkGenerator.VEGETATION_ROCKY);
                }
            }
        }
        Result r = run("14_rocky_mountain_lake", g);
        assertCommon(r);
        assertNoInlandBeachSand(r);
    }


    /**
     * Floodplain contour ridges beside positive non-emergent micro corridors (VALID dm&gt;0) must not
     * receive OPEN_COAST sand. True coast (dm&lt;=0 / NODATA) still beaches.
     */
    @Test
    void floodplainMicroOceanRidgeDoesNotGetOpenCoastSand() throws Exception {
        SyntheticGrid g = grid();
        // Emergent dry floodplain (~2m) under production heightScale 0.27.
        g.fillHeightMetres(2.0);
        // Two parallel flooded micro corridors (dm=3 fails DryLandSeedPolicy emerge) → KIND_OCEAN.
        for (int z = 40; z <= 90; z++) {
            for (int x = 48; x <= 54; x++) {
                g.heightDm[(z - g.minZ) * g.width + (x - g.minX)] = 3;
            }
            for (int x = 62; x <= 68; x++) {
                g.heightDm[(z - g.minZ) * g.width + (x - g.minX)] = 3;
            }
        }
        // Thin emergent ridge between corridors (x=55..61 stays at 2.0m).
        // True open coast along the south edge for the positive control.
        for (int z = 0; z < 32; z++) {
            for (int x = 0; x < SIZE; x++) {
                ocean(g, x, z);
            }
        }
        // Keep a strip of emergent land between true coast and floodplain so the coast beach is clear.
        for (int z = 32; z < 40; z++) {
            for (int x = 0; x < SIZE; x++) {
                g.setHeightMetres(x, z, 2.0);
            }
        }
        Result r = run("15_floodplain_micro_ocean_ridge", g);
        assertCommon(r);

        // Ridge between the two micro-ocean corridors must not be OPEN_COAST sand.
        int ridgeSand = 0;
        int ridgeOpenCoast = 0;
        for (int z = 50; z <= 80; z++) {
            for (int x = 55; x <= 61; x++) {
                if (r.at(x, z) == 'S') {
                    ridgeSand++;
                }
                if (r.bodyAt(x, z) == ShoreBeach.BODY_OPEN_COAST || r.bodyAt(x, z) == ShoreBeach.BODY_ESTUARY) {
                    ridgeOpenCoast++;
                }
            }
        }
        assertEquals(0, ridgeSand, "flooded-micro corridors must not sand the intervening ridge: sand=" + ridgeSand);
        assertEquals(0, ridgeOpenCoast, "ridge must not inherit OPEN_COAST/ESTUARY from dm>0 ocean seeds: " + ridgeOpenCoast);

        // True coast (dm<=0 ocean to the south) still gets open-coast beaches.
        assertTrue(count(r.hist(ShoreBeach.BODY_OPEN_COAST)) > 40,
            "true coast must still beach: " + r.histLine(ShoreBeach.BODY_OPEN_COAST));
        int coastSand = 0;
        for (int z = 32; z <= 48; z++) {
            for (int x = LO; x <= HI; x++) {
                if (r.at(x, z) == 'S' && r.bodyAt(x, z) == ShoreBeach.BODY_OPEN_COAST) {
                    coastSand++;
                }
            }
        }
        assertTrue(coastSand > 20, "true coast sand columns missing: " + coastSand);
    }


    @Test
    void beachesAreIdenticalForAnyChunkGenerationOrder() throws Exception {
        SyntheticGrid g = grid();
        for (int z = 0; z < SIZE; z++) {
            for (int x = 0; x < SIZE; x++) {
                double coast = 52 + 10 * Math.sin(x / 9.0);
                if (z < coast) {
                    ocean(g, x, z);
                } else {
                    g.setHeightMetres(x, z, 2.0 + 0.06 * (z - coast)); // emergent under heightScale 0.27 (WG3.8)
                }
            }
        }
        g.stampCircularLake(40, 92, 6.0, 4.0);
        g.stampCircularLake(58, 92, 6.0, 4.0);
        g.stampStraightRiverZ(96, 40, SIZE - 1, 3, 3, 708, 64);
        Path root = g.writeTo(temp.resolve("order"));
        int[] forward = beachDepths(new PlannedWorld(root), false);
        int[] reverse = beachDepths(new PlannedWorld(root), true);
        assertArrayEquals(forward, reverse, "beach sand must not depend on chunk generation order");
        int sand = 0;
        for (int d : forward) {
            sand += d > 0 ? 1 : 0;
        }
        assertTrue(sand > 200, "order fixture must contain beaches: " + sand);
    }

    /**
     * Opt-in real-data maps: -Dukgeo.beachRealDataRoot=&lt;dataset&gt; [-Dukgeo.beachRealSites=x:z,...]
     * [-Dukgeo.beachRealRadius=48]; writes one W/S/G/R map with width histograms per site.
     */
    @Test
    void optionalDumpRealDataBeachMaps() throws Exception {
        String rootProp = System.getProperty("ukgeo.beachRealDataRoot", "").trim();
        org.junit.jupiter.api.Assumptions.assumeTrue(!rootProp.isEmpty(), "set -Dukgeo.beachRealDataRoot to dump real beach maps");
        String sites = System.getProperty("ukgeo.beachRealSites", "2023:-5497,6252:12318,14588:3718,-7748:11206,-1895:-2623");
        int radius = Integer.getInteger("ukgeo.beachRealRadius", 48);
        Path out = Path.of(System.getProperty("ukgeo.beachFixtureOut", "build/beach-fixtures"));
        Files.createDirectories(out);
        PlannedWorld world = new PlannedWorld(Path.of(rootProp));
        for (String site : sites.split(",")) {
            String[] xz = site.trim().split(":");
            int cx = Integer.parseInt(xz[0]);
            int cz = Integer.parseInt(xz[1]);
            int span = 2 * radius + 1;
            char[] map = new char[span * span];
            float[] shoreDist = new float[span * span];
            byte[] shoreBody = new byte[span * span];
            StringBuilder sb = new StringBuilder("real-data beach map centred on (" + cx + "," + cz + "), radius " + radius
                + "; legend W water, S sand, G grass/land, R steep/rocky, . no data\n"
                + "width histogram index = sand run walking inland from the water edge while distance to water grows (15 = 15+)\n");
            int[][] hist = new int[6][16];
            UkGeoChunkGenerator gen = world.rig.generator();
            for (int z = cz - radius; z <= cz + radius; z++) {
                for (int x = cx - radius; x <= cx + radius; x++) {
                    world.sample(x, z);
                    ChunkTerrainPlanner.ColumnPlan cp = column(world, x, z);
                    boolean water = ChunkTerrainPlanner.plannedWaterSurfaceY(cp, 64) != Integer.MIN_VALUE;
                    int mi = (z - cz + radius) * span + (x - cx + radius);
                    map[mi] = water ? 'W' : !cp.hasHeightData() ? '.' : cp.beachSandDepth() > 0 ? 'S' : cp.steep() ? 'R' : 'G';
                    UkGeoChunkGenerator.CombinedWaterField.BeachGrid grid = gen.debugCombinedWaterField(world.rig.runtimeData(), x, z).beachGrid();
                    int gi = ((z & 15) + UkGeoChunkGenerator.CombinedWaterField.BEACH_BORDER) * UkGeoChunkGenerator.CombinedWaterField.BEACH_SIZE
                        + (x & 15) + UkGeoChunkGenerator.CombinedWaterField.BEACH_BORDER;
                    shoreDist[mi] = grid == null ? ShoreBeach.NO_WATER : grid.dist()[gi];
                    shoreBody[mi] = grid == null ? ShoreBeach.BODY_NONE : grid.body()[gi];
                }
            }
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int z = 1; z < span - 1; z++) {
                for (int x = 1; x < span - 1; x++) {
                    char c = map[z * span + x];
                    if (c == 'W' || c == '.') {
                        continue;
                    }
                    int best = -1;
                    for (int[] d : dirs) {
                        if (map[(z - d[1]) * span + (x - d[0])] != 'W') {
                            continue;
                        }
                        int w = 0;
                        int qx = x;
                        int qz = z;
                        float last = 0.0f;
                        while (qx >= 0 && qz >= 0 && qx < span && qz < span && map[qz * span + qx] == 'S'
                            && shoreDist[qz * span + qx] > last) {
                            last = shoreDist[qz * span + qx];
                            w++;
                            qx += d[0];
                            qz += d[1];
                        }
                        best = Math.max(best, w);
                    }
                    if (best >= 0) {
                        hist[shoreBody[z * span + x]][Math.min(15, best)]++;
                    }
                }
            }
            for (int b = 0; b < hist.length; b++) {
                if (count(hist[b]) > 0) {
                    sb.append(String.format("  %-11s n=%4d mean=%.2f %s%n", BODY_NAMES[b], count(hist[b]), mean(hist[b]), java.util.Arrays.toString(hist[b])));
                }
            }
            int waterlineGrass = 0;
            StringBuilder grassDetail = new StringBuilder();
            for (int z = 1; z < span - 1; z++) {
                for (int x = 1; x < span - 1; x++) {
                    if (map[z * span + x] != 'G') {
                        continue;
                    }
                    boolean byWater = false;
                    for (int[] d : dirs) {
                        byWater |= map[(z + d[1]) * span + (x + d[0])] == 'W';
                    }
                    if (!byWater) {
                        continue;
                    }
                    waterlineGrass++;
                    if (waterlineGrass <= 12) {
                        int wx = cx - radius + x;
                        int wz = cz - radius + z;
                        ChunkTerrainPlanner.ColumnPlan cp = column(world, wx, wz);
                        UkGeoChunkGenerator.CombinedWaterField.BeachGrid grid = gen.debugCombinedWaterField(world.rig.runtimeData(), wx, wz).beachGrid();
                        int gi = ((wz & 15) + UkGeoChunkGenerator.CombinedWaterField.BEACH_BORDER) * UkGeoChunkGenerator.CombinedWaterField.BEACH_SIZE
                            + (wx & 15) + UkGeoChunkGenerator.CombinedWaterField.BEACH_BORDER;
                        grassDetail.append(String.format("    (%d,%d) surface=%d terrainTop=%d dist=%.2f body=%s waterY=%d%n", wx, wz,
                            cp.originalSurfaceY(), cp.terrainTop(), grid == null ? -1f : grid.dist()[gi],
                            grid == null ? "-" : BODY_NAMES[grid.body()[gi]], grid == null ? 0 : grid.waterY()[gi]));
                    }
                }
            }
            sb.append("  waterline grass columns (dry, non-steep, touching water): ").append(waterlineGrass).append('\n').append(grassDetail);
            sb.append("\nmap (north = smaller z at top, x increases to the right):\n");
            for (int z = 0; z < span; z++) {
                sb.append(String.format("%6d ", cz - radius + z)).append(map, z * span, span).append('\n');
            }
            Files.writeString(out.resolve("real_" + cx + "_" + cz + ".txt"), sb.toString(), StandardCharsets.UTF_8);
        }
    }

    // ---- harness --------------------------------------------------------------------------------

    private int[] runFlatReference() throws Exception {
        SyntheticGrid g = grid();
        for (int z = 0; z < SIZE; z++) {
            for (int x = 0; x < SIZE; x++) {
                if (z < 48) {
                    ocean(g, x, z);
                } else {
                    // Match flatTerrain: emergent dry land under production heightScale (WG3.8).
                    g.setHeightMetres(x, z, 2.0);
                }
            }
        }
        return run(null, g).hist(ShoreBeach.BODY_OPEN_COAST);
    }

    private static SyntheticGrid grid() {
        return new SyntheticGrid(0, 0, SIZE, SIZE, 64, 4);
    }

    private static void ocean(SyntheticGrid g, int x, int z) {
        g.heightDm[(z - g.minZ) * g.width + (x - g.minX)] = (short) -60;
    }

    private static int[] beachDepths(PlannedWorld world, boolean reverse) throws Exception {
        List<int[]> order = new ArrayList<>();
        for (int cz = LO >> 4; cz <= HI >> 4; cz++) {
            for (int cx = LO >> 4; cx <= HI >> 4; cx++) {
                order.add(new int[] {cx, cz});
            }
        }
        if (reverse) {
            java.util.Collections.reverse(order);
        }
        for (int[] c : order) {
            world.sample(c[0] * 16, c[1] * 16);
        }
        int[] out = new int[AREA * AREA];
        for (int z = LO; z <= HI; z++) {
            for (int x = LO; x <= HI; x++) {
                out[(z - LO) * AREA + (x - LO)] = column(world, x, z).beachSandDepth();
            }
        }
        return out;
    }

    private static ChunkTerrainPlanner.ColumnPlan column(PlannedWorld world, int x, int z) {
        ChunkTerrainPlanner.Plan plan = world.plans.get(net.minecraft.world.level.ChunkPos.asLong(x >> 4, z >> 4));
        return plan.columns()[(z & 15) * 16 + (x & 15)];
    }

    private Result run(String name, SyntheticGrid g) throws Exception {
        Path root = g.writeTo(temp.resolve(name == null ? "reference" : name));
        PlannedWorld world = new PlannedWorld(root);
        beachDepths(world, false);
        UkGeoChunkGenerator gen = world.rig.generator();
        Result r = new Result(name);
        for (int z = LO; z <= HI; z++) {
            for (int x = LO; x <= HI; x++) {
                int i = (z - LO) * AREA + (x - LO);
                ChunkTerrainPlanner.ColumnPlan cp = column(world, x, z);
                boolean water = ChunkTerrainPlanner.plannedWaterSurfaceY(cp, 64) != Integer.MIN_VALUE;
                r.depth[i] = cp.beachSandDepth();
                r.steep[i] = cp.steep();
                r.surface[i] = cp.originalSurfaceY();
                r.map[i] = water ? 'W' : !cp.hasHeightData() ? '.' : cp.beachSandDepth() > 0 ? 'S' : cp.steep() ? 'R' : 'G';
                UkGeoChunkGenerator.CombinedWaterField field = gen.debugCombinedWaterField(world.rig.runtimeData(), x, z);
                UkGeoChunkGenerator.CombinedWaterField.BeachGrid grid = field.beachGrid();
                int gi = ((z & 15) + UkGeoChunkGenerator.CombinedWaterField.BEACH_BORDER) * UkGeoChunkGenerator.CombinedWaterField.BEACH_SIZE
                    + (x & 15) + UkGeoChunkGenerator.CombinedWaterField.BEACH_BORDER;
                r.body[i] = grid == null ? ShoreBeach.BODY_NONE : grid.body()[gi];
                r.dist[i] = grid == null ? ShoreBeach.NO_WATER : grid.dist()[gi];
                r.waterY[i] = grid == null ? 0 : grid.waterY()[gi];
            }
        }
        r.measureWidths();
        clearWaterFieldCache(gen);
        int compared = 0;
        int mismatched = 0;
        for (int z = LO; z <= HI; z++) {
            for (int x = LO; x <= HI; x++) {
                int i = (z - LO) * AREA + (x - LO);
                UkGeoChunkGenerator.LodColumnSample lod = gen.sampleLodColumn(x, z);
                if (r.steep[i] || lod.steep() || r.map[i] == 'W' || r.map[i] == '.') {
                    continue;
                }
                compared++;
                if (lod.coastalBeach() != (r.depth[i] > 0)) {
                    mismatched++;
                }
            }
        }
        r.lodCompared = compared;
        r.lodMismatched = mismatched;
        if (name != null) {
            REPORTS.put(name, r.report());
        }
        assertTrue(mismatched <= Math.max(2, compared / 100),
            name + ": LOD beach must follow the planner: " + mismatched + " of " + compared + " differ");
        return r;
    }

    private static void clearWaterFieldCache(UkGeoChunkGenerator generator) throws Exception {
        for (String fieldName : new String[] {"chunkWaterFieldCache", "lodBeachChunkCache"}) {
            Field f = UkGeoChunkGenerator.class.getDeclaredField(fieldName);
            f.setAccessible(true);
            ((BoundedCache<?, ?>) f.get(generator)).clear();
        }
    }

    // ---- invariants -----------------------------------------------------------------------------

    /** Vanilla-style: no sand from riverbank / pond / lake body classes (coast/estuary only). */
    private static void assertNoInlandBeachSand(Result r) {
        assertEquals(0, count(r.hist(ShoreBeach.BODY_RIVERBANK)), r.histLine(ShoreBeach.BODY_RIVERBANK));
        assertEquals(0, count(r.hist(ShoreBeach.BODY_SMALL_POND)), r.histLine(ShoreBeach.BODY_SMALL_POND));
        assertEquals(0, count(r.hist(ShoreBeach.BODY_LARGE_LAKE)), r.histLine(ShoreBeach.BODY_LARGE_LAKE));
        int inlandSand = 0;
        for (int i = 0; i < r.depth.length; i++) {
            if (r.depth[i] <= 0) {
                continue;
            }
            byte b = r.body[i];
            if (b == ShoreBeach.BODY_RIVERBANK || b == ShoreBeach.BODY_SMALL_POND || b == ShoreBeach.BODY_LARGE_LAKE
                || b == ShoreBeach.BODY_NONE) {
                inlandSand++;
            }
        }
        assertEquals(0, inlandSand, r.name + ": inland water must not paint sand columns");
    }

    private static void assertCommon(Result r) {
        int shorelineSand = 0;
        int oneBlock = 0;
        for (int z = LO; z <= HI; z++) {
            for (int x = LO; x <= HI; x++) {
                int i = (z - LO) * AREA + (x - LO);
                if (r.depth[i] <= 0) {
                    continue;
                }
                String at = r.name + " (" + x + "," + z + ")";
                assertTrue(r.map[i] == 'S', at + ": sand on a water or no-data column");
                assertTrue(!r.steep[i], at + ": sand on a steep/cliff column");
                assertTrue(r.body[i] != ShoreBeach.BODY_NONE, at + ": sand without a water body");
                assertTrue(r.dist[i] <= ShoreBeach.MAX_WIDTH + ShoreBeach.CLOSE_GAP + 0.5f, at + ": sand too far from water d=" + r.dist[i]);
                assertTrue(r.depth[i] >= 2 && r.depth[i] <= 4, at + ": sand depth " + r.depth[i]);
                assertTrue(r.surface[i] - r.waterY[i] <= ShoreBeach.maxRise(r.dist[i]) + 1, at + ": sand high above the water");
            }
        }
        for (int[] h : r.hists.values()) {
            shorelineSand += count(h) - h[0];
        }
        oneBlock = r.grassBackedStrips;
        // WG4.2: pond/riverbank minWidth 0 intentionally yields sparse / 1-block banks.
        assertTrue(oneBlock <= Math.max(4, (shorelineSand * 19) / 20), r.name + ": one-block grass-backed sand strips " + oneBlock + " of " + shorelineSand);
        assertTrue(r.tinyGrassIslands() <= 8, r.name + ": tiny grass islands enclosed by sand: " + r.tinyGrassIslands());
    }

    private static void assertMostlyWithin(Result r, int[] h, int lo, int hi, double fraction) {
        int total = count(h);
        int inside = 0;
        for (int w = lo; w <= Math.min(hi, h.length - 1); w++) {
            inside += h[w];
        }
        assertTrue(total > 0 && inside >= fraction * total,
            r.name + ": widths outside [" + lo + "," + hi + "]: " + inside + "/" + total + " " + java.util.Arrays.toString(h));
    }

    private static void assertCoherentAlongRow(Result r, int coastZ) {
        int prev = -1;
        for (int x = LO; x <= HI; x++) {
            int w = 0;
            for (int z = coastZ; z <= HI && r.at(x, z) == 'S'; z++) {
                w++;
            }
            if (prev >= 0) {
                assertTrue(Math.abs(w - prev) <= 3, r.name + ": width jumps " + prev + "->" + w + " at x=" + x);
            }
            prev = w;
        }
    }

    private static int count(int[] h) {
        int n = 0;
        for (int v : h) {
            n += v;
        }
        return n;
    }

    private static int distinct(int[] h) {
        int n = 0;
        for (int w = 1; w < h.length; w++) {
            n += h[w] > 0 ? 1 : 0;
        }
        return n;
    }

    private static double mean(int[] h) {
        long sum = 0;
        int n = 0;
        for (int w = 1; w < h.length; w++) {
            sum += (long) w * h[w];
            n += h[w];
        }
        return n == 0 ? 0.0 : sum / (double) n;
    }

    static final class Result {
        final String name;
        final char[] map = new char[AREA * AREA];
        final int[] depth = new int[AREA * AREA];
        final boolean[] steep = new boolean[AREA * AREA];
        final int[] surface = new int[AREA * AREA];
        final byte[] body = new byte[AREA * AREA];
        final float[] dist = new float[AREA * AREA];
        final int[] waterY = new int[AREA * AREA];
        final Map<Byte, int[]> hists = new TreeMap<>();
        int lodCompared;
        int lodMismatched;

        Result(String name) {
            this.name = name;
        }

        char at(int x, int z) {
            return map[(z - LO) * AREA + (x - LO)];
        }

        byte bodyAt(int x, int z) {
            return body[(z - LO) * AREA + (x - LO)];
        }

        int grassBackedStrips;

        int[] hist(byte body) {
            return hists.computeIfAbsent(body, b -> new int[16]);
        }

        /** Beach width measured inland from every dry column that touches water along an axis. */
        void measureWidths() {
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int z = LO + 1; z < HI; z++) {
                for (int x = LO + 1; x < HI; x++) {
                    char c = at(x, z);
                    if (c == 'W' || c == '.') {
                        continue;
                    }
                    int best = -1;
                    boolean grassBacked = true;
                    for (int[] d : dirs) {
                        if (at(x - d[0], z - d[1]) != 'W') {
                            continue;
                        }
                        int w = 0;
                        int qx = x;
                        int qz = z;
                        float last = 0.0f;
                        while (qx >= LO && qx <= HI && qz >= LO && qz <= HI && at(qx, qz) == 'S') {
                            float qd = dist[(qz - LO) * AREA + (qx - LO)];
                            if (qd <= last) {
                                break;
                            }
                            last = qd;
                            w++;
                            qx += d[0];
                            qz += d[1];
                        }
                        best = Math.max(best, w);
                        char beyond = qx >= LO && qx <= HI && qz >= LO && qz <= HI ? at(qx, qz) : 'G';
                        grassBacked &= w != 1 || beyond == 'G' || beyond == 'R';
                    }
                    if (best >= 0) {
                        hist(body[(z - LO) * AREA + (x - LO)])[Math.min(15, best)]++;
                        grassBackedStrips += best == 1 && grassBacked ? 1 : 0;
                    }
                }
            }
        }

        int sandBeyond(double distance) {
            int n = 0;
            for (int i = 0; i < depth.length; i++) {
                n += depth[i] > 0 && dist[i] > distance + 0.5f ? 1 : 0;
            }
            return n;
        }

        int tinyGrassIslands() {
            boolean[] seen = new boolean[AREA * AREA];
            int islands = 0;
            int[] queue = new int[AREA * AREA];
            for (int start = 0; start < map.length; start++) {
                if (seen[start] || (map[start] != 'G' && map[start] != 'R')) {
                    continue;
                }
                int head = 0;
                int tail = 0;
                queue[tail++] = start;
                seen[start] = true;
                boolean touchesBorder = false;
                boolean touchesSand = false;
                boolean touchesOther = false;
                while (head < tail) {
                    int i = queue[head++];
                    int x = i % AREA;
                    int z = i / AREA;
                    if (x == 0 || z == 0 || x == AREA - 1 || z == AREA - 1) {
                        touchesBorder = true;
                    }
                    int[][] n4 = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                    for (int[] d : n4) {
                        int nx = x + d[0];
                        int nz = z + d[1];
                        if (nx < 0 || nz < 0 || nx >= AREA || nz >= AREA) {
                            continue;
                        }
                        int j = nz * AREA + nx;
                        char c = map[j];
                        if (c == 'G' || c == 'R') {
                            if (!seen[j]) {
                                seen[j] = true;
                                queue[tail++] = j;
                            }
                        } else if (c == 'S') {
                            touchesSand = true;
                        } else if (c != 'W') {
                            touchesOther = true;
                        }
                    }
                }
                if (!touchesBorder && !touchesOther && touchesSand && tail <= 4) {
                    islands++;
                }
            }
            return islands;
        }

        String histLine(byte b) {
            return name + " " + BODY_NAMES[b] + " widths " + java.util.Arrays.toString(hist(b));
        }

        String report() {
            StringBuilder sb = new StringBuilder();
            sb.append("fixture: ").append(name).append('\n');
            sb.append("area: x,z in [").append(LO).append(',').append(HI).append("]; legend W water, S sand, G grass/land, R steep/rocky, . no data\n");
            int sand = 0;
            for (int d : depth) {
                sand += d > 0 ? 1 : 0;
            }
            sb.append("sand columns: ").append(sand).append('\n');
            sb.append("LOD agreement: ").append(lodCompared - lodMismatched).append('/').append(lodCompared).append(" non-steep dry columns\n");
            sb.append("beach width histogram (index = sand run in blocks walking inland from the water edge while distance to water grows, 0 = no sand, 15 = 15+):\n");
            for (Map.Entry<Byte, int[]> e : hists.entrySet()) {
                if (count(e.getValue()) == 0) {
                    continue;
                }
                sb.append(String.format("  %-11s n=%4d mean=%.2f %s%n", BODY_NAMES[e.getKey()], count(e.getValue()), mean(e.getValue()),
                    java.util.Arrays.toString(e.getValue())));
            }
            sb.append("\nmap:\n");
            for (int z = LO; z <= HI; z++) {
                sb.append(String.format("%4d ", z));
                for (int x = LO; x <= HI; x++) {
                    sb.append(at(x, z));
                }
                sb.append('\n');
            }
            return sb.toString();
        }
    }
}
