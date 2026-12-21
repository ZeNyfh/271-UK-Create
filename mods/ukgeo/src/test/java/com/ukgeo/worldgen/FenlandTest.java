package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import com.ukgeo.worldgen.RiverProfileAndLakeIntersectionTest.SyntheticGrid;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Inland DEM at/below 0 m (Fens, Broads) is shallow marsh: 1–2 blocks of water at sea level with
 * tussocks, never the open-sea bowl. Below-zero ground beside represented open sea keeps the sea rules.
 */
class FenlandTest {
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
    void fenSurfaceIsAtMostTwoBlocksBelowSeaLevel() {
        int sea = 64;
        int tussocks = 0;
        int oneDeep = 0;
        int twoDeep = 0;
        for (int z = -400; z < 400; z++) {
            for (int x = -400; x < 400; x++) {
                int shallow = Fenland.surfaceY(sea, x, z, -3);
                assertTrue(shallow == sea || shallow == sea - 1, "shallow fen (dm -3) must be tussock or 1 deep, got " + shallow);
                int deep = Fenland.surfaceY(sea, x, z, -25);
                assertTrue(deep >= sea - 2 && deep <= sea, "deep fen (dm -25) must be 0..2 deep, got " + deep);
                if (deep == sea) {
                    tussocks++;
                } else if (deep == sea - 1) {
                    oneDeep++;
                } else {
                    twoDeep++;
                }
            }
        }
        int total = 800 * 800;
        double tussockShare = tussocks / (double) total;
        assertEquals(Fenland.TUSSOCK_SHARE, tussockShare, 0.12, "tussock share should track the configured share");
        assertTrue(oneDeep > total / 20, "fens need 1-deep shelving water, got " + oneDeep);
        assertTrue(twoDeep > total / 20, "deep fen DEM needs some 2-deep pools, got " + twoDeep);
    }

    @Test
    void marshNoiseIsDeterministicAndInRange() {
        for (int i = -1000; i < 1000; i += 7) {
            double a = Fenland.marshNoise(i, i * 3 - 11);
            assertEquals(a, Fenland.marshNoise(i, i * 3 - 11));
            assertTrue(a >= 0.0 && a < 1.0, "noise out of range: " + a);
        }
    }

    @Test
    void inlandBelowSeaLevelBecomesShallowMarshButCoastStaysSea() throws Exception {
        // 256x256: NODATA open sea along the west edge, 18 m land elsewhere,
        // a large inland basin at -0.5 m / -1.5 m and a below-sea patch right beside the sea.
        SyntheticGrid g = new SyntheticGrid(0, 0, 256, 256, 64, 4);
        g.fillHeightMetres(18.0);
        for (int z = 0; z < 256; z++) {
            for (int x = 0; x <= 15; x++) {
                setRawDm(g, x, z, R16HeightTileLayer.NODATA);
            }
        }
        fillBox(g, 90, 175, 40, 160, -0.5);
        fillBox(g, 120, 160, 70, 130, -1.5);
        fillBox(g, 16, 30, 70, 100, -0.5);
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(g.writeTo(temp.resolve("fens")));
        UkGeoChunkGenerator gen = rig.generator();
        int sea = gen.seaLevel();

        int tussocks = 0;
        int wet = 0;
        int twoDeep = 0;
        for (int z = 80; z <= 120; z++) {
            for (int x = 100; x <= 170; x++) {
                int y = gen.computeSurfaceY(rig.runtimeData(), null, x, z);
                assertTrue(y >= sea - 2 && y <= sea, "inland fen at " + x + "," + z + " must be at most 2 deep, surface=" + y);
                if (y == sea) {
                    tussocks++;
                } else {
                    wet++;
                }
                if (y == sea - 2) {
                    twoDeep++;
                    assertTrue(x >= 120 && x <= 160 && z >= 70 && z <= 130,
                        "only the -1.5 m basin may hold 2-deep water, got one at " + x + "," + z);
                }
            }
        }
        assertTrue(tussocks > 0, "marsh must have tussocks");
        assertTrue(wet > 0, "marsh must have standing water");
        assertTrue(twoDeep > 0, "the -1.5 m basin should hold some 2-deep pools");

        // Below-zero ground next to open sea keeps the existing sea floor (deeper than fen water).
        int coastal = gen.computeSurfaceY(rig.runtimeData(), null, 22, 85);
        assertTrue(coastal < sea - 2, "below-sea ground beside open sea must stay sea floor, surface=" + coastal);

        // Dry land is untouched.
        int land = gen.computeSurfaceY(rig.runtimeData(), null, 60, 20);
        assertTrue(land > sea, "18 m land must stay above sea level, surface=" + land);

        // Window and windowless queries agree on fen columns.
        HeightTileWindow hw = HeightTileWindow.forChunk(
            rig.runtimeData().height(), rig.runtimeData().manifest(), 128, 96, gen.sampleMargin());
        hw.setLandSeedPolicy(gen.dryLandSeedPolicy());
        for (int z = 96; z < 112; z++) {
            for (int x = 128; x < 144; x++) {
                assertEquals(
                    gen.computeSurfaceY(rig.runtimeData(), null, x, z),
                    gen.computeSurfaceY(rig.runtimeData(), hw, x, z),
                    "window/null fen surface mismatch at " + x + "," + z);
            }
        }
    }

    private static void fillBox(SyntheticGrid g, int x0, int x1, int z0, int z1, double metres) {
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
