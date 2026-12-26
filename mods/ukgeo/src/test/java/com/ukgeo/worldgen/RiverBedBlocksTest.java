package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntBinaryOperator;
import java.util.stream.IntStream;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** River beds have one main block, a second along the edges and ribbons of a third. Only small rivers have stone and deposits. */
class RiverBedBlocksTest {
    private static final List<String> ROCKS = List.of(
        "chalk", "limestone", "granite", "basalt", "andesite", "diorite", "tuff", "sandstone", "red_sandstone", "slate",
        "sand_gravel", "clay_silt", "peat", "red_mudstone", "grey_mudstone", "bedrock_stone", "default");
    /** Set once Minecraft's blocks are loaded. */
    private static BlockState sea;
    /** The stones that deposits are made of. */
    private static Set<Block> loose;
    /** Width of the test river, and a length with dozens of ribbons. */
    private static final int WIDTH = 40;
    private static final int LENGTH = 12000;
    /** Half-width that the test river gives as its own: too wide for deposits, an ordinary small river, a brook. */
    private static final double WIDE = 12.0;
    private static final double SMALL = 5.0;
    private static final double BROOK = 3.0;
    /** Blocks from a border between two rocks to where only one is left. */
    private static final double BLEND = 48.0;

    @BeforeAll
    static void bootstrapMinecraft() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        sea = Blocks.BEDROCK.defaultBlockState();
        loose = Set.of(Blocks.STONE, Blocks.COBBLESTONE, Blocks.MOSSY_COBBLESTONE);
    }

    /** A river along the x axis. The rock changes at x = 0, and from {@code largeFrom} on the river is too large for stone. */
    private static RiverBedBlocks.Ground river(String west, String east, boolean upland, int largeFrom) {
        return river(west, east, upland, largeFrom, WIDE);
    }

    private static RiverBedBlocks.Ground river(String west, String east, boolean upland, int largeFrom, double halfWidth) {
        return new RiverBedBlocks.Ground() {
            @Override
            public RiverBedBlocks.Rocks<RiverBedBlocks.Mix> rocks(int x, int z) {
                double lead = west.equals(east) ? 1.0 : Math.min(1.0, Math.abs(x + 0.5) / BLEND);
                return new RiverBedBlocks.Rocks<>(
                    RiverBedBlocks.mixFor(x < 0 ? west : east), RiverBedBlocks.mixFor(x < 0 ? east : west), lead);
            }

            @Override
            public boolean upland(int x, int z) {
                return upland;
            }

            @Override
            public boolean river(int x, int z, boolean small) {
                return z >= 0 && z < WIDTH && x < largeFrom == small;
            }

            @Override
            public RiverBedBlocks.Channel channel(int x, int z) {
                return z >= 0 && z < WIDTH ? new RiverBedBlocks.Channel(halfWidth, across(z)) : null;
            }
        };
    }

    private static Block bed(RiverBedBlocks.Ground ground, int x, int z, boolean small) {
        return RiverBedBlocks.at(ground, x, z, across(z), 0.0, 1.0, small, sea).getBlock();
    }

    private static double across(int z) {
        return 1.0 - Math.abs(z + 0.5 - WIDTH / 2.0) / (WIDTH / 2.0);
    }

    private static Map<Block, Double> shares(String rock, boolean small, boolean upland) {
        return shares(rock, small, upland, WIDE);
    }

    private static Map<Block, Double> shares(String rock, boolean small, boolean upland, double halfWidth) {
        RiverBedBlocks.Ground ground = river(rock, rock, upland, small ? LENGTH : -100, halfWidth);
        Map<Block, Double> shares = new HashMap<>();
        for (int x = 0; x < LENGTH; x++) {
            for (int z = 0; z < WIDTH; z++) {
                shares.merge(bed(ground, x, z, small), 100.0 / (LENGTH * WIDTH), Double::sum);
            }
        }
        return shares;
    }

    private static void assertShare(double least, double most, Block block, Map<Block, Double> shares) {
        double share = shares.getOrDefault(block, 0.0);
        assertTrue(share >= least && share <= most, block + " in " + shares);
    }

    @Test
    void oneBlockCoversMostOfTheBedAndAThirdIsRare() {
        for (String rock : ROCKS) {
            RiverBedBlocks.Mix mix = RiverBedBlocks.mixFor(rock);
            assertEquals("default".equals(rock), mix == RiverBedBlocks.mixFor("unheard of"), rock);
            for (boolean small : new boolean[]{false, true}) {
                Map<Block, Double> shares = shares(rock, small, false);
                Block third = (small && mix.stone() != null ? mix.stone() : mix.ribbon()).getBlock();
                assertEquals(Set.of(mix.main().getBlock(), mix.edge().getBlock(), third), shares.keySet(), rock);
                assertShare(55, 70, mix.main().getBlock(), shares);
                assertShare(20, 30, mix.edge().getBlock(), shares);
                assertShare(8, 16, third, shares);
            }
        }
    }

    @Test
    void largeRiversHaveNoStone() {
        Set<Block> soft = Set.of(
            Blocks.GRAVEL, Blocks.SAND, Blocks.RED_SAND, Blocks.CLAY, Blocks.MUD, Blocks.PACKED_MUD, Blocks.DIRT, Blocks.COARSE_DIRT);
        for (String rock : ROCKS) {
            Map<Block, Double> large = shares(rock, false, true);
            assertTrue(soft.containsAll(large.keySet()), rock + " " + large);
        }
    }

    @Test
    void uplandBrooksOnHardRockHaveMossyBouldersAndDeposits() {
        Map<Block, Double> brook = shares("granite", true, true, BROOK);
        assertShare(7, 13, Blocks.MOSSY_COBBLESTONE, brook);
        assertShare(0.2, 1.5, Blocks.MOSS_BLOCK, brook);
        assertTrue(looseShare(brook) > looseShare(shares("granite", true, true, SMALL)), "wider rivers have less stone");
        assertEquals(0.0, looseShare(shares("chalk", true, true, BROOK)), "chalk brooks have no stones");
        assertNull(shares("granite", true, true, SMALL).get(Blocks.MOSS_BLOCK), "only brooks have single boulders");
    }

    private static double looseShare(Map<Block, Double> shares) {
        return loose.stream().mapToDouble(block -> shares.getOrDefault(block, 0.0)).sum();
    }

    @Test
    void smallRiversOnHardRockHaveDeposits() {
        for (String rock : List.of("granite", "basalt", "slate")) {
            double share = looseShare(shares(rock, true, false, SMALL));
            assertTrue(share >= 9 && share <= 16, rock + " " + share);
        }
        for (String rock : List.of("chalk", "clay_silt", "sandstone")) {
            assertEquals(0.0, looseShare(shares(rock, true, false, SMALL)), rock);
        }
        assertTrue(looseShare(shares("sandstone", true, true, SMALL)) > 9, "upland rivers with a sand bed");
        assertEquals(0.0, looseShare(shares("granite", true, true, 9.0)), "too wide");
    }

    @Test
    void depositsAreSmallGroupsOfAtMostTwoKinds() {
        RiverBedBlocks.Ground ground = river("granite", "granite", false, LENGTH, SMALL);
        int length = 3000;
        Block[][] stones = new Block[length][WIDTH];
        for (int x = 0; x < length; x++) {
            for (int z = 0; z < WIDTH; z++) {
                Block block = bed(ground, x, z, true);
                stones[x][z] = loose.contains(block) ? block : null;
            }
        }
        int groups = 0;
        int usual = 0;
        int alone = 0;
        int blocks = 0;
        for (int x = 0; x < length; x++) {
            for (int z = 0; z < WIDTH; z++) {
                if (stones[x][z] != null) {
                    int size = takeGroup(stones, x, z);
                    groups++;
                    blocks += size;
                    usual += size >= 3 && size <= 10 ? 1 : 0;
                    alone += size < 3 ? size : 0;
                }
            }
        }
        assertTrue(groups > 500, "groups " + groups);
        assertTrue(usual > 0.6 * groups, usual + " of " + groups + " groups have 3 to 10 blocks");
        assertTrue(alone < 0.03 * blocks, alone + " of " + blocks + " blocks in groups of 1 or 2");
    }

    /** Clears the group of stones around a column. @return its size */
    private static int takeGroup(Block[][] stones, int x, int z) {
        if (x < 0 || z < 0 || x >= stones.length || z >= WIDTH || stones[x][z] == null) {
            return 0;
        }
        stones[x][z] = null;
        int size = 1;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                size += takeGroup(stones, x + dx, z + dz);
            }
        }
        return size;
    }

    /** Rivers 11 wide in circles 24 blocks from their middle: the inside of the bend is the side toward the middle. */
    @Test
    void depositsGatherInsideBends() {
        int spacing = 200;
        RiverBedBlocks.Ground ground = new RiverBedBlocks.Ground() {
            private double fromMidChannel(int x, int z) {
                return Math.hypot(Math.floorMod(x, spacing) - 100, Math.floorMod(z, spacing) - 100) - 24.0;
            }

            @Override
            public RiverBedBlocks.Rocks<RiverBedBlocks.Mix> rocks(int x, int z) {
                return new RiverBedBlocks.Rocks<>(RiverBedBlocks.mixFor("granite"), RiverBedBlocks.mixFor("granite"), 1.0);
            }

            @Override
            public boolean upland(int x, int z) {
                return false;
            }

            @Override
            public boolean river(int x, int z, boolean small) {
                return small && Math.abs(fromMidChannel(x, z)) <= 5.5;
            }

            @Override
            public RiverBedBlocks.Channel channel(int x, int z) {
                double off = Math.abs(fromMidChannel(x, z));
                return off <= 5.5 ? new RiverBedBlocks.Channel(SMALL, 1.0 - off / 5.5) : null;
            }
        };
        double[] stones = new double[2];
        double[] columns = new double[2];
        for (int z = 0; z < 20 * spacing; z++) {
            for (int x = 0; x < 20 * spacing; x++) {
                RiverBedBlocks.Channel channel = ground.channel(x, z);
                if (channel != null) {
                    int side = Math.hypot(Math.floorMod(x, spacing) - 100, Math.floorMod(z, spacing) - 100) < 24.0 ? 0 : 1;
                    columns[side]++;
                    stones[side] += loose.contains(
                        RiverBedBlocks.at(ground, x, z, channel.across(), 0.0, 1.0, true, sea).getBlock()) ? 1 : 0;
                }
            }
        }
        double inside = stones[0] / columns[0];
        double outside = stones[1] / columns[1];
        assertTrue(inside > 1.15 * outside, "inside " + inside + ", outside " + outside);
    }

    @Test
    void mossOnlyLiesBesideStones() {
        RiverBedBlocks.Ground ground = river("slate", "slate", true, LENGTH, BROOK);
        int moss = 0;
        for (int x = 0; x < LENGTH; x++) {
            for (int z = 0; z < WIDTH; z++) {
                if (bed(ground, x, z, true) != Blocks.MOSS_BLOCK) {
                    continue;
                }
                moss++;
                boolean touches = false;
                for (int[] side : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    touches |= z + side[1] >= 0 && z + side[1] < WIDTH
                        && loose.contains(bed(ground, x + side[0], z + side[1], true));
                }
                assertTrue(touches, "moss alone at " + x + "," + z);
            }
        }
        assertTrue(moss > 100, "moss " + moss);
    }

    @Test
    void ribbonsLieMidChannelAndEndInPoints() {
        RiverBedBlocks.Ground ground = river("chalk", "chalk", false, 0);
        int[] widths = new int[LENGTH];
        for (int x = 0; x < LENGTH; x++) {
            for (int z = 0; z < WIDTH; z++) {
                Block block = bed(ground, x, z, false);
                assertFalse(block == Blocks.DIRT && across(z) < 0.5, "ribbon near the bank at " + x + "," + z);
                assertFalse(block == Blocks.CLAY && across(z) > 0.5, "edge mid-channel at " + x + "," + z);
                widths[x] += block == Blocks.DIRT ? 1 : 0;
            }
        }
        int widest = IntStream.of(widths).max().orElseThrow();
        assertTrue(widest >= 14, "widest " + widest);
        for (int x = 1; x < LENGTH; x++) {
            assertTrue(Math.abs(widths[x] - widths[x - 1]) <= 6, "cut from " + widths[x - 1] + " to " + widths[x] + " at " + x);
        }
    }

    @Test
    void stoneEndsBeforeALargerRiverAndItsRibbonBeforeASmallOne() {
        RiverBedBlocks.Ground ground = river("granite", "granite", false, 0);
        int stone = 0;
        for (int row = 0; row < 400; row++) {
            for (int x = -400; x < 0; x++) {
                // Moving the river sideways gives new ribbons at the same junction.
                Block block = RiverBedBlocks.at(shifted(ground, row * 100), x, row * 100, 1.0, 0.0, 1.0, true, sea).getBlock();
                stone += block == Blocks.GRANITE ? 1 : 0;
                assertFalse(block == Blocks.GRANITE && x >= -2, "stone up to the larger river at " + row);
            }
            for (int x = 0; x < 2; x++) {
                Block block = RiverBedBlocks.at(shifted(ground, row * 100), x, row * 100, 1.0, 0.0, 1.0, false, sea).getBlock();
                assertNotEquals(Blocks.SAND, block, "ribbon up to the small river at " + row);
            }
        }
        assertTrue(stone > 1000, "stone " + stone);
    }

    private static RiverBedBlocks.Ground shifted(RiverBedBlocks.Ground ground, int south) {
        return new RiverBedBlocks.Ground() {
            @Override
            public RiverBedBlocks.Rocks<RiverBedBlocks.Mix> rocks(int x, int z) {
                return ground.rocks(x, z - south);
            }

            @Override
            public boolean upland(int x, int z) {
                return ground.upland(x, z - south);
            }

            @Override
            public boolean river(int x, int z, boolean small) {
                return ground.river(x, z - south, small);
            }

            @Override
            public RiverBedBlocks.Channel channel(int x, int z) {
                return ground.channel(x, z - south);
            }
        };
    }

    @Test
    void whereRocksMeetTheCoarserBlockRunsOnMidChannel() {
        // Sand and clay edges in the west, gravel and coarse dirt edges in the east.
        RiverBedBlocks.Ground ground = river("red_sandstone", "granite", false, -1000);
        int[] east = new int[WIDTH];
        for (int z = 0; z < WIDTH; z++) {
            int x = -200;
            while (!Set.of(Blocks.GRAVEL, Blocks.COARSE_DIRT).contains(bed(ground, x, z, false)) && x < 200) {
                x++;
            }
            east[z] = x;
            for (int dx = -3; dx < 3; dx++) {
                Block block = bed(ground, dx, z, false);
                assertTrue(block == Blocks.SAND || block == Blocks.GRAVEL, block + " on the border at " + dx + "," + z);
            }
        }
        int middle = east[WIDTH / 2];
        assertTrue(middle < -10 && middle > -60, "mid-channel from " + middle);
        assertTrue(east[0] > middle + 25 && east[WIDTH - 1] > middle + 25,
            "banks from " + east[0] + " and " + east[WIDTH - 1] + ", mid-channel from " + middle);
        for (int z = 1; z < WIDTH; z++) {
            assertTrue(Math.abs(east[z] - east[z - 1]) <= 8, "step at " + z + " in " + Arrays.toString(east));
        }
    }

    @Test
    void riverGivesWayToTheSeaGradually() {
        RiverBedBlocks.Ground ground = river("chalk", "chalk", false, 0);
        int[] seaColumns = new int[3];
        for (int x = 0; x < LENGTH; x++) {
            for (int z = 0; z < WIDTH; z++) {
                for (int k = 0; k < 3; k++) {
                    seaColumns[k] += RiverBedBlocks.at(ground, x, z, 0.5, 0.0, 1.0 - k * 0.5, false, sea) == sea ? 1 : 0;
                }
            }
        }
        assertEquals(0, seaColumns[0]);
        assertEquals(0.5, seaColumns[1] / (double) (LENGTH * WIDTH), 0.05);
        assertEquals(LENGTH * WIDTH, seaColumns[2]);
    }

    @Test
    void gapsInTheGeologyTakeTheNearestRockAndHighOrSteepGroundIsUpland() {
        // Class 3 west of x = 40, class 8 east of x = 200, nothing known between; ground rises 3 m a block beyond z = 160.
        IntBinaryOperator rock = (x, z) -> x < 40 ? 3 : x >= 200 ? 8 : 0;
        RiverBedBlocks.Square low = new RiverBedBlocks.Square(0, 0, rock, (x, z) -> 100 + 30 * Math.max(0, z - 160));
        assertEquals(3, low.rocks(100, 50).most());
        assertEquals(8, low.rocks(150, 50).most());
        assertFalse(low.upland(100, 50));
        assertTrue(low.upland(100, 200));
        RiverBedBlocks.Square high = new RiverBedBlocks.Square(0, 0, (x, z) -> 0, (x, z) -> 2100);
        assertEquals(new RiverBedBlocks.Rocks<>(0, 0, 1.0), high.rocks(100, 50));
        assertTrue(high.upland(100, 50));
    }

    @Test
    void rocksChangeGraduallyAlsoAcrossSquaresAndScrapsVanish() {
        // Class 3 meets class 8 along a slanted line through a corner of four squares. One 16-block scrap of class 5 lies off it.
        IntBinaryOperator rock = (x, z) -> Math.floorDiv(x, 16) == 5 && Math.floorDiv(z, 16) == 2 ? 5 : x + 2 * z < 700 ? 3 : 8;
        Map<Long, RiverBedBlocks.Square> squares = new HashMap<>();
        for (int z = 0; z < 512; z++) {
            double before = Double.NaN;
            for (int x = 0; x < 512; x++) {
                int squareX = x / 256;
                int squareZ = z / 256;
                RiverBedBlocks.Rocks<Integer> rocks = squares.computeIfAbsent(squareX * 2L + squareZ,
                    key -> new RiverBedBlocks.Square(squareX, squareZ, rock, (px, pz) -> 100)).rocks(x, z);
                assertNotEquals(5, rocks.most(), "scrap at " + x + "," + z);
                if (rocks.most() + rocks.second() == 11) {
                    double lead = rocks.most() == 3 ? rocks.lead() : -rocks.lead();
                    assertFalse(Math.abs(lead - before) > 0.08, "jump at " + x + "," + z);
                    before = lead;
                }
            }
        }
        assertEquals(new RiverBedBlocks.Rocks<>(3, 3, 1.0), squares.get(0L).rocks(200, 20));
        assertEquals(new RiverBedBlocks.Rocks<>(8, 8, 1.0), squares.get(3L).rocks(400, 400));
    }
}
