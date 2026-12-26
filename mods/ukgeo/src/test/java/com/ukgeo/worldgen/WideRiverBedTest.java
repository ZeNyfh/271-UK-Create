package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import com.ukgeo.worldgen.RiverProfileAndLakeIntersectionTest.SyntheticGrid;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Rivers have one river-shaped bed from bank to bank, which opens out into the unchanged sea floor. */
class WideRiverBedTest {
    private static final int MAX_BANK = 48;
    private static final double DEEP_SEA = 100.0;
    /** The sea reaches up the middle of the test river as far as this z. */
    private static final int SEA_REACH = 20;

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

    /** Water along x = 128, {@code halfWidth(z)} blocks either side, with a river of half-width {@code river} in it. */
    private static WideRiverBed.Cells channel(IntUnaryOperator halfWidth, int river) {
        return new WideRiverBed.Cells() {
            @Override
            public boolean wet(int x, int z) {
                return Math.abs(x - 128) <= halfWidth.applyAsInt(z);
            }

            @Override
            public boolean sea(int x, int z) {
                return z < SEA_REACH && Math.abs(x - 128) <= 2;
            }

            @Override
            public boolean shapesSeaFloor(int x, int z) {
                return true;
            }

            @Override
            public int riverHalfWidth(int x, int z) {
                return Math.abs(x - 128) <= river ? river : 0;
            }

            @Override
            public int riverDepth(int x, int z) {
                return riverDepthFor(river);
            }
        };
    }

    private static int riverDepthFor(int halfWidth) {
        return Math.min(6, 1 + Math.round(0.65f * halfWidth));
    }

    /** Depth of the plain sea floor this far from land. */
    private static double seaDepth(double land) {
        double t = Math.min(1.0, land / MAX_BANK);
        return 2.0 + (DEEP_SEA - 2.0) * Math.pow(t * t * (3 - 2 * t), 1.1);
    }

    private static double landDistance(WideRiverBed.Cells cells, int x, int z) {
        int best = MAX_BANK * MAX_BANK;
        for (int dz = -MAX_BANK; dz <= MAX_BANK; dz++) {
            for (int dx = -MAX_BANK; dx <= MAX_BANK; dx++) {
                if (dx * dx + dz * dz < best && !cells.wet(x + dx, z + dz)) {
                    best = dx * dx + dz * dz;
                }
            }
        }
        return Math.sqrt(best);
    }

    private static WideRiverBed.Region region(WideRiverBed.Cells cells, int rx, int rz) {
        return WideRiverBed.build(cells, rx, rz, MAX_BANK);
    }

    private static int[] slice(int width) {
        int[] depths = new int[width];
        for (int i = 0; i < width; i++) {
            depths[i] = (int) Math.round(WideRiverBed.profileDepth(Math.min(i + 1, width - i), width / 2.0));
        }
        return depths;
    }

    /** The shape chosen for the Thames at 8198 12706 and 5537 12475, as drawn, give or take a block of bed bumps. */
    @Test
    void crossSectionsMatchTheChosenDesign() {
        int[] drawn49 = {1, 1, 2, 2, 3, 3, 4, 5, 6, 7, 7, 8, 8, 9, 10, 11, 12, 12, 12, 12, 12, 12, 12, 12, 12};
        int[] drawn41 = {1, 1, 2, 2, 3, 3, 4, 5, 6, 6, 7, 7, 8, 8, 9, 10, 10, 10, 10, 10, 10};
        for (int[] drawn : new int[][] {drawn49, drawn41}) {
            int[] slice = slice(drawn.length * 2 - 1);
            for (int i = 0; i < drawn.length; i++) {
                String message = "column " + i + " of " + java.util.Arrays.toString(slice);
                assertEquals(drawn[i], slice[i], i < 6 ? 0 : 1, message);
                assertEquals(slice[i], slice[slice.length - 1 - i], message);
            }
        }
    }

    @Test
    void everyWidthHasShallowMarginSteadySlopeAndRoundedFloor() {
        for (int width = 24; width <= 160; width++) {
            double half = width / 2.0;
            double middle = WideRiverBed.profileDepth(half, half);
            int floor = 0;
            for (int x = 1; x <= width; x++) {
                double depth = WideRiverBed.profileDepth(Math.min(x, width + 1 - x), half);
                double step = Math.abs(depth - WideRiverBed.profileDepth(Math.min(x, width + 1 - x) - 1, half));
                assertTrue(step <= 0.75 + 1e-9, "steady slope, " + width + " wide at " + x + ": " + step);
                floor += middle - depth < 1.0 ? 1 : 0;
            }
            assertTrue(floor >= width / 4, "rounded floor, not a V: " + floor + " of " + width);
        }
    }

    @Test
    void depthIsAQuarterOfTheWidthUpToACap() {
        assertEquals(6.0, WideRiverBed.channelDepth(11), 0.01, "same as narrower rivers where this rule starts");
        assertEquals(10.25, WideRiverBed.channelDepth(20.5), 0.01);
        assertEquals(12.25, WideRiverBed.channelDepth(24.5), 0.01);
        assertEquals(17.4, WideRiverBed.channelDepth(35), 0.2);
        for (double half = 1; half <= 130; half++) {
            double deeper = WideRiverBed.channelDepth(half + 1) - WideRiverBed.channelDepth(half);
            assertTrue(deeper >= 0.0 && deeper <= 0.5 + 1e-9, "gradual at " + half);
        }
        assertEquals(19.0, WideRiverBed.channelDepth(130), 1e-9);
    }

    @Test
    void widthIsMeasuredToTheBlock() {
        for (int half = 12; half <= 38; half++) {
            int blocks = half;
            WideRiverBed.Bed bed = region(channel(z -> blocks, 20), 0, 0).at(128, 100);
            assertEquals(half + 0.5, bed.halfWidth(), 0.51, "half-width of a river " + (2 * half + 1) + " wide");
        }
    }

    /** A tidal creek has the bowl of an inland river of its width, however small the river mapped in it. */
    @Test
    void narrowTidalRiversHaveTheInlandBowl() {
        int[][] mappedAndDepth = {{2, 2}, {4, 4}, {6, 5}, {10, 6}};
        for (int[] river : mappedAndDepth) {
            int half = river[0];
            WideRiverBed.Region region = region(channel(z -> half, half), 0, 0);
            for (int x = 128 - half; x <= 128 + half; x++) {
                WideRiverBed.Bed bed = region.at(x, 100);
                double edge = half + 0.5 - Math.abs(x - 128);
                assertEquals(1.0, bed.weight(), 1e-9);
                if (half <= 6) {
                    assertEquals(bed.smallDepth(), bed.depth(DEEP_SEA, x, 100), 1e-9, "half-width " + half + " at " + x);
                } else {
                    assertEquals(
                        RiverChannelForm.bowlDepthBlocks(edge, half, river[1], x, 100), bed.depth(DEEP_SEA, x, 100), 1.3,
                        "half-width " + half + " at " + x);
                }
            }
        }
        // 23 wide with only a brook in it is still a river, not an arm of the sea.
        assertTrue(region(channel(z -> 11, 2), 0, 0).at(128, 100).depth(DEEP_SEA, 128, 100) <= 7.0);
    }

    /** From the narrow bowl to the wide bed and on to the sea, nothing shows where one takes over from the other. */
    @Test
    void depthNeverJumpsAsARiverWidens() {
        WideRiverBed.Cells cells = channel(z -> 4 + Math.max(0, z) / 12, 10);
        double previous = Double.NaN;
        for (int z = 0; z < 256; z++) {
            WideRiverBed.Bed bed = region(cells, 0, 0).at(128, z);
            double depth = bed.depth(DEEP_SEA, 128, z);
            if (z > 0) {
                assertEquals(previous, depth, 1.6, "depth at z=" + z);
            }
            previous = depth;
        }
    }

    /** Widths come from circles, and their edges used to show as rings where an estuary opens. */
    @Test
    void estuaryOpensWithoutRings() {
        WideRiverBed.Cells cells = channel(z -> 40 + Math.max(0, z) / 3, 20);
        double[] share = new double[512];
        for (int r = 0; r < 2; r++) {
            WideRiverBed.Region region = region(cells, 0, r);
            for (int z = 0; z < 256; z++) {
                WideRiverBed.Bed bed = region.at(128, r * 256 + z);
                share[r * 256 + z] = bed == null ? 0.0 : bed.riverShare();
            }
        }
        assertEquals(1.0, share[0], 0.06);
        assertEquals(0.0, share[511], 0.02);
        double steepest = 0.0;
        for (int z = 1; z < 512; z++) {
            assertTrue(share[z] <= share[z - 1] + 1e-6, "more river again at z=" + z);
            steepest = Math.max(steepest, share[z - 1] - share[z]);
        }
        // An even fade over the 210 blocks this one takes would be 0.005 per block at most twice over.
        assertTrue(steepest < 0.012, "steepest " + steepest);
    }

    @Test
    void enclosedRiverIsAllRiverBed() {
        WideRiverBed.Region region = region(channel(z -> 24, 20), 0, 0);
        for (int x = 104; x <= 152; x++) {
            WideRiverBed.Bed bed = region.at(x, 100);
            assertNotNull(bed);
            assertEquals(1.0, bed.weight(), 1e-9);
            assertEquals(1.0, bed.riverShare(), 1e-3);
            assertEquals(25 - Math.abs(x - 128), bed.bankDistance(), 1e-6);
            assertTrue(bed.depth(DEEP_SEA, x, 100) < 14.0, "sea depth must not leak in at x=" + x);
        }
    }

    @Test
    void openSeaAndRiverlessInletsAreLeftAlone() {
        // A brook running out onto an open coast, and a narrow inlet without any river.
        WideRiverBed.Region coast = region(channel(z -> z < 0 ? 3 : 5000, 3), 0, 0);
        WideRiverBed.Region inlet = region(channel(z -> 24, 0), 0, 0);
        for (int z = 80; z < 256; z += 5) {
            for (int x = 0; x < 256; x += 5) {
                WideRiverBed.Bed open = coast.at(x, z);
                assertTrue(open == null || open.riverShare() == 0.0, "open coast at " + x + "," + z);
                assertNull(inlet.at(x, z), "inlet at " + x + "," + z);
            }
        }
    }

    @Test
    void bedDeepensIntoTheSeaWithoutAStep() {
        // 24 blocks either side, opening at 45 degrees into water far wider than the river.
        WideRiverBed.Cells cells = channel(z -> z < 0 ? 24 : 24 + z, 20);
        WideRiverBed.Region[] regions = {region(cells, 0, -1), region(cells, 0, 0), region(cells, 0, 1)};
        // Nowhere steeper than the sea floor already is off any coast.
        double steepestCoast = 0.0;
        for (int d = 1; d <= MAX_BANK; d++) {
            steepestCoast = Math.max(steepestCoast, seaDepth(d) - seaDepth(d - 1));
        }
        double previous = Double.NaN;
        double first = Double.NaN;
        for (int z = -200; z < 500; z++) {
            WideRiverBed.Bed bed = regions[Math.floorDiv(z, 256) + 1].at(128, z);
            double land = landDistance(cells, 128, z);
            if (bed != null) {
                assertEquals(land, bed.landDistance(), 1e-6);
            }
            double sea = seaDepth(land);
            double depth = bed == null ? sea : sea + (WideRiverBed.profileDepth(bed.bankDistance(), bed.halfWidth()) - sea) * bed.riverShare();
            if (z == -200) {
                first = depth;
            } else {
                assertTrue(Math.abs(depth - previous) < steepestCoast, "step of " + (depth - previous) + " at z=" + z);
            }
            previous = depth;
        }
        assertTrue(first < 13.0, "river depth upstream, got " + first);
        assertEquals(DEEP_SEA, previous, 1e-6, "plain sea floor offshore");
    }

    @Test
    void neighbouringRegionsAgreeOnTheirBorder() {
        WideRiverBed.Cells cells = channel(z -> 24 + Math.floorMod(z, 97) / 6, 20);
        WideRiverBed.Region north = region(cells, 0, 0);
        WideRiverBed.Region south = region(cells, 0, 1);
        for (int x = 106; x <= 150; x++) {
            WideRiverBed.Bed a = north.at(x, 255);
            WideRiverBed.Bed b = south.at(x, 256);
            assertEquals(a.halfWidth(), b.halfWidth(), 1.01, "width across the border at x=" + x);
            assertEquals(a.bankDistance(), b.bankDistance(), 2.01, "bank distance across the border at x=" + x);
            assertEquals(a.riverShare(), b.riverShare(), 0.05);
        }
    }

    @Test
    void banksReachInlandFromRiversOnlyAndEndWithoutALine() {
        WideRiverBed.Cells river = channel(z -> 20, 9);
        WideRiverBed.Region region = region(river, 0, 0);
        assertEquals(0.0, region.waterDistance(140, 100), "on the water");
        assertEquals(5.0, region.waterDistance(153, 100));
        java.util.Set<Integer> ends = new java.util.HashSet<>();
        for (int z = 0; z < 256; z++) {
            double before = 1.0;
            int end = 0;
            for (int blocks = 1; blocks <= 30; blocks++) {
                double share = region.bankShare(148 + blocks, z);
                assertTrue(share <= before + 0.05 && before - share <= 0.35, "thins out: " + before + " to " + share + " at " + blocks);
                assertTrue(blocks > 9 || share > 0.98, "whole bank at " + blocks + ": " + share);
                assertTrue(blocks < 24 || share == 0.0, "caves further inland stay, " + blocks + ": " + share);
                end = share > 0.1 ? blocks : end;
                before = share;
            }
            ends.add(end);
        }
        assertTrue(ends.size() >= 3, "wavers: " + ends);

        WideRiverBed.Region next = region(river, 0, 1);
        for (int x = 149; x < 175; x++) {
            assertEquals(region.bankShare(x, 255), next.bankShare(x, 256), 0.3, "region border at " + x);
        }
        assertEquals(0.0, region(channel(z -> 20, 0), 0, 0).bankShare(150, 100), "no river");
        assertEquals(0.0, region(channel(z -> 118, 3), 0, 0).bankShare(247, 100), 0.01, "open sea");
    }

    @Test
    void bumpsComeBackAsARiverWidensAndWideOnesKeepThem() {
        assertEquals(SmallRiverBedTest.river(0.0, 5).at(128, 128).smallDepth(), SmallRiverBedTest.river(0.0, 5).at(128, 128).narrowDepth(6));
        WideRiverBed.Bed between = SmallRiverBedTest.river(0.0, 9).at(128, 100);
        assertTrue(between.narrowDepth(9) > between.smallDepth() + 0.5 && between.narrowDepth(9) < 8.5, between.toString());
        assertEquals(6.0, SmallRiverBedTest.river(0.0, 13).at(128, 100).narrowDepth(6), 1e-9);
    }

    @Test
    void smallIsletsDoNotShapeTheSeaFloor() {
        WideRiverBed.Cells water = channel(z -> 60, 20);
        WideRiverBed.Region region = region(new WideRiverBed.Cells() {
            @Override
            public boolean wet(int x, int z) {
                return water.wet(x, z) && !(Math.abs(x - 128) <= 1 && Math.abs(z - 100) <= 1);
            }

            @Override
            public boolean sea(int x, int z) {
                return water.sea(x, z);
            }

            @Override
            public boolean shapesSeaFloor(int x, int z) {
                return true;
            }

            @Override
            public int riverHalfWidth(int x, int z) {
                return water.riverHalfWidth(x, z);
            }

            @Override
            public int riverDepth(int x, int z) {
                return water.riverDepth(x, z);
            }
        }, 0, 0);
        WideRiverBed.Bed beside = region.at(131, 100);
        assertEquals(2.0, beside.bankDistance(), 1e-6);
        assertEquals(MAX_BANK, beside.landDistance(), 1e-6);
    }

    /** Above the tidal limit a wide river has the same bed, so nothing jumps where the tide stops. */
    @Test
    void wideInlandRiverHasTheSameBed() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 512, 256, 64, 4);
        g.fillHeightMetres(30.0);
        g.stampStraightRiverX(4, 508, 128, 20, 7, 101, 90);
        RiverOceanNodataRegressionTest.Harness h =
            new RiverOceanNodataRegressionTest.Harness(g.writeTo(temp.resolve("inland_river")));
        int[] expected = slice(41);
        int[] depths = new int[41];
        for (int z = 108; z <= 148; z++) {
            RiverOceanNodataRegressionTest.Col c = h.col(250, z);
            assertEquals(UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER, c.fieldKind(), "river at z=" + z);
            depths[z - 108] = c.plannedWaterY() - c.terrainTop();
        }
        for (int i = 0; i < depths.length; i++) {
            assertEquals(expected[i], depths[i], 1.6, "column " + i + " of " + java.util.Arrays.toString(depths));
        }
    }

    /** A creek with no height data in its middle, so stored as river, sea, river. */
    @Test
    void narrowTidalCreekLooksLikeAnInlandOne() throws Exception {
        int[][] depths = new int[2][9];
        boolean sea = false;
        for (int tidal = 0; tidal < 2; tidal++) {
            SyntheticGrid g = new SyntheticGrid(0, 0, 512, 256, 64, 4);
            g.fillHeightMetres(tidal == 1 ? 4.5 : 30.0);
            g.stampStraightRiverX(4, 508, 128, 4, 3, 101, tidal == 1 ? 64 : 90);
            for (int x = 0; tidal == 1 && x < 512; x++) {
                for (int z = 127; z <= 129; z++) {
                    g.heightDm[z * 512 + x] = R16HeightTileLayer.NODATA;
                }
            }
            RiverOceanNodataRegressionTest.Harness h =
                new RiverOceanNodataRegressionTest.Harness(g.writeTo(temp.resolve("creek" + tidal)));
            for (int z = 124; z <= 132; z++) {
                RiverOceanNodataRegressionTest.Col c = h.col(250, z);
                sea |= c.fieldKind() == UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN;
                depths[tidal][z - 124] = c.plannedWaterY() - c.terrainTop();
            }
        }
        assertTrue(sea, "the tidal creek must have sea columns");
        String slices = "inland " + java.util.Arrays.toString(depths[0]) + ", tidal " + java.util.Arrays.toString(depths[1]);
        for (int i = 0; i < 9; i++) {
            assertEquals(depths[0][i], depths[1][i], 1, slices);
        }
    }

    /** The Thames at 5537 12475: river columns along each bank, no height data (so sea) down the middle. */
    @Test
    void riverAndSeaColumnsShareOneBedWithoutInnerChannel() throws Exception {
        SyntheticGrid g = new SyntheticGrid(0, 0, 512, 256, 64, 4);
        g.fillHeightMetres(4.5);
        g.stampStraightRiverX(4, 508, 128, 20, 7, 101, 64);
        for (int x = 0; x < 512; x++) {
            for (int z = 119; z <= 136; z++) {
                g.heightDm[z * 512 + x] = R16HeightTileLayer.NODATA;
            }
        }
        Path root = g.writeTo(temp.resolve("split_river"));
        int[] depths = new int[41];
        RiverOceanNodataRegressionTest.Harness h = new RiverOceanNodataRegressionTest.Harness(root);
        boolean river = false;
        boolean sea = false;
        for (int z = 108; z <= 148; z++) {
            RiverOceanNodataRegressionTest.Col c = h.col(250, z);
            river |= c.fieldKind() == UkGeoChunkGenerator.CombinedWaterField.KIND_RIVER;
            sea |= c.fieldKind() == UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN;
            assertEquals(64, c.plannedWaterY(), "water level at z=" + z);
            depths[z - 108] = 64 - c.terrainTop();
        }
        assertTrue(river && sea, "the slice must mix river and sea columns");
        String slice = java.util.Arrays.toString(depths);
        assertTrue(depths[0] <= 2 && depths[40] <= 2 && depths[2] <= 3 && depths[38] <= 3, "shallow margins: " + slice);
        for (int i = 1; i < depths.length; i++) {
            assertTrue(Math.abs(depths[i] - depths[i - 1]) <= 2, "no underwater wall at " + i + ": " + slice);
        }
        for (int i = 14; i <= 26; i++) {
            assertTrue(depths[i] >= 7 && depths[i] <= 12, "one rounded floor, no inner channel: " + slice);
        }

        // Chunks planned in the opposite order, and height queries without a chunk, see the same bed.
        RiverOceanNodataRegressionTest.Harness reversed = new RiverOceanNodataRegressionTest.Harness(root);
        for (int z = 148; z >= 108; z--) {
            for (int x = 258; x >= 254; x--) {
                assertEquals(h.col(x, z).terrainTop(), reversed.col(x, z).terrainTop(), "order dependence at " + x + "," + z);
            }
        }
        for (int z = 122; z <= 133; z++) {
            assertEquals(h.col(250, z).terrainTop(), h.rig.generator().surfaceY(250, z), "chunkless height at z=" + z);
        }
    }

    @Test
    void menaiStraitKeepsTheSeaFloor() {
        // The strait's narrowest reach and its widest, a creek beside it, and the Trent.
        assertEquals(0.0, WideRiverBed.outsideSeaStraits(-15764, -2208));
        assertEquals(0.0, WideRiverBed.outsideSeaStraits(-16157, -1803));
        assertEquals(1.0, WideRiverBed.outsideSeaStraits(-15650, -2250));
        assertEquals(1.0, WideRiverBed.outsideSeaStraits(149, 92));

        // The same small tidal river has its own bed elsewhere, and none of ours in the strait.
        assertNotNull(straightRiverAt(0, 0).at(128, 128));
        int regionX = Math.floorDiv(-15764, WideRiverBed.REGION);
        int regionZ = Math.floorDiv(-2208, WideRiverBed.REGION);
        assertNull(straightRiverAt(regionX, regionZ).at(-15764, -2208));
    }

    /** A north-south tidal river 26 wide with a small mapped river down its middle, through one region. */
    private static WideRiverBed.Region straightRiverAt(int regionX, int regionZ) {
        int middle = regionX == 0 ? 128 : -15764;
        return WideRiverBed.build(new WideRiverBed.Cells() {
            @Override
            public boolean wet(int x, int z) {
                return Math.abs(x - middle) <= 13;
            }

            @Override
            public boolean sea(int x, int z) {
                return false;
            }

            @Override
            public boolean shapesSeaFloor(int x, int z) {
                return true;
            }

            @Override
            public int riverHalfWidth(int x, int z) {
                return Math.abs(x - middle) <= 2 ? 2 : 0;
            }

            @Override
            public int riverDepth(int x, int z) {
                return riverDepthFor(2);
            }
        }, regionX, regionZ, 48);
    }

    @Test
    void tidalRiverIsLevelWithTheSeaMidChannelFromBankToBank() {
        WideRiverBed.Region region = region(channel(z -> 28, 20), 0, 0);
        double before = 0.0;
        for (int z = 0; z < 250; z++) {
            for (int x = 101; x <= 155; x++) {
                double distance = region.at(x, z).tideDistance();
                if (z <= SEA_REACH) {
                    assertEquals(0.0, distance, "beside the sea at " + x + "," + z);
                } else if (z >= SEA_REACH + 80) {
                    assertEquals(Double.POSITIVE_INFINITY, distance, "far above the tide at " + x + "," + z);
                }
            }
            double middle = region.at(128, z).tideDistance();
            assertTrue(middle >= before, "comes down along the river at " + z);
            before = middle;
        }
        // A river too narrow for its sides to be far from the sea is left alone.
        assertEquals(Double.POSITIVE_INFINITY, region(channel(z -> 8, 6), 0, 0).at(128, 4).tideDistance());
    }

    @Test
    void waterDropsToTheTideWithoutHighBanksOrFalls() {
        int sea = 64;
        for (int own = sea + 1; own <= sea + RiverOceanTransition.WATERFALL_ELEV_GAP; own++) {
            int before = 0;
            for (double blocks = 0.0; blocks < 32.0; blocks += 0.25) {
                int level = Math.clamp(
                    RiverOceanTransition.levelTowardSea(own, sea, blocks), own - RiverOceanTransition.maxTidalDrop(blocks), own);
                if (blocks == 0.0) {
                    assertEquals(Math.max(sea, own - 3), level, "level in tidal water, from " + own);
                } else {
                    assertTrue(level >= before && level <= before + 1, own + " rises block by block, at " + blocks);
                }
                if (blocks >= 8.0) {
                    assertTrue(level >= own - 1, own + " is a side stream's own level, at " + blocks);
                }
                before = level;
            }
        }
    }
}
