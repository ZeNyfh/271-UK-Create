package com.ukgeo.worldgen;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.IntBinaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The blocks of river beds, by the rock the river runs over ({@link #MIXES}): one main block, a second along the shallow
 * edges, and here and there a long ribbon of a third in the deepest part. In small rivers that is the local stone. On hard
 * rock, rivers up to about 15 blocks wide also have deposits of loose stone, and upland brooks single mossy boulders.
 *
 * <p>Edges and ribbons follow the river and narrow to nothing instead of stopping, also where the rock changes. Every
 * choice depends only on world position and map data, so chunks agree whatever order they generate in.
 */
final class RiverBedBlocks {
    /** Percentage of the bed of an upland brook that is mossy boulders. */
    private static final int BOULDERS = 8;

    /** Main block, block along the edges, block of the ribbons, and the stone that replaces it in small rivers. */
    private static final Map<String, Mix> MIXES = Stream.of(
        mix("chalk", false, Blocks.GRAVEL, Blocks.CLAY, Blocks.DIRT, Blocks.CALCITE),
        mix("limestone", false, Blocks.GRAVEL, Blocks.CLAY, Blocks.SAND, createLimestone()),
        mix("granite", true, Blocks.GRAVEL, Blocks.COARSE_DIRT, Blocks.SAND, Blocks.GRANITE),
        mix("basalt", true, Blocks.GRAVEL, Blocks.COARSE_DIRT, Blocks.CLAY, Blocks.SMOOTH_BASALT),
        mix("andesite", true, Blocks.GRAVEL, Blocks.COARSE_DIRT, Blocks.SAND, Blocks.ANDESITE),
        mix("diorite", true, Blocks.GRAVEL, Blocks.COARSE_DIRT, Blocks.SAND, Blocks.DIORITE),
        mix("tuff", true, Blocks.GRAVEL, Blocks.CLAY, Blocks.COARSE_DIRT, Blocks.TUFF),
        mix("sandstone", true, Blocks.SAND, Blocks.GRAVEL, Blocks.DIRT, Blocks.SANDSTONE),
        mix("red_sandstone", false, Blocks.SAND, Blocks.CLAY, Blocks.RED_SAND, Blocks.SANDSTONE),
        mix("slate", true, Blocks.GRAVEL, Blocks.CLAY, Blocks.COARSE_DIRT, Blocks.COBBLED_DEEPSLATE),
        mix("sand_gravel", false, Blocks.GRAVEL, Blocks.SAND, Blocks.CLAY, null),
        mix("clay_silt", false, Blocks.CLAY, Blocks.GRAVEL, Blocks.PACKED_MUD, null),
        mix("peat", false, Blocks.MUD, Blocks.DIRT, Blocks.PACKED_MUD, null),
        mix("red_mudstone", false, Blocks.CLAY, Blocks.PACKED_MUD, Blocks.GRAVEL, null),
        mix("grey_mudstone", false, Blocks.CLAY, Blocks.GRAVEL, Blocks.PACKED_MUD, null),
        mix("bedrock_stone", true, Blocks.GRAVEL, Blocks.COARSE_DIRT, Blocks.SAND, Blocks.COBBLESTONE)
    ).collect(Collectors.toUnmodifiableMap(Mix::rock, Function.identity()));
    /** Where no geology class is known nearby. */
    private static final Mix UNKNOWN = mix("default", false, Blocks.GRAVEL, Blocks.CLAY, Blocks.SAND, null);
    /** Main blocks from fine to coarse. Where two meet, the coarser one runs on mid-channel and the finer one along the banks. */
    private static final List<Block> FINE_TO_COARSE = List.of(Blocks.MUD, Blocks.CLAY, Blocks.SAND, Blocks.GRAVEL);

    /** Width of the edges as a share of the way from the bank to mid-channel, and how far it varies along the river. */
    private static final double EDGE = 0.25;
    private static final double EDGE_SWAY = 2.1;
    private static final double MAX_EDGE = 0.5;
    /** Full width of the ribbons, measured from mid-channel. */
    private static final double RIBBON = 0.42;
    /** Noise at which a ribbon starts and at which it has its full width. It widens slowly at first. */
    private static final double RIBBON_START = -0.3;
    private static final double RIBBON_FULL = 0.4;
    /** Width at which ribbons end: narrower ones break up into scraps, in small rivers into lines one block wide. */
    private static final double MIN_RIBBON = 0.12;
    /** From there a ribbon closes to a point: its width beyond that end counts this many times. */
    private static final double RIBBON_POINT = 2.5;
    /** Steep rivers have edges narrower by this much. */
    private static final double STEEP_SHIFT = 0.12;
    /** Edges and ribbons have their full width from this lead of one rock over the next. */
    private static final double FULL_LEAD = 0.5;
    /** Lead made up by the coarser block mid-channel and by the finer one at the banks, about 15 blocks either way. */
    private static final double TONGUE = 0.6;
    private static final double TONGUE_SWAY = 0.2;
    /** Boulders look for upland up to about this far away, so they do not stop in a line. */
    private static final int UPLAND_SWAY = 45;
    /** Blocks over which a ribbon ends where the river turns from small to large, or runs into a larger one. */
    private static final int JUNCTION_REACH = 8;

    /** Boulders lie in two overlaid grids of this cell size, one cluster of 1 to 4 blocks in most cells. */
    private static final int BOULDER_CELL = 7;
    private static final double BOULDER_CHANCE = BOULDERS / 100.0 * BOULDER_CELL * BOULDER_CELL / (2 * 2.5);
    /** Half-width of the widest brook. In wider rivers single boulders look scattered. */
    private static final double BROOK = 3.5;
    /** Clusters with a moss block beside them. */
    private static final double MOSS_CHANCE = 0.2;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** Deposits lie in a grid of this cell size, at most one each: ellipses of about 3 to 10 blocks. */
    private static final int DEPOSIT_CELL = 6;
    private static final int DEPOSIT_REACH = 3;
    /** Share of cells with one, before the factors of {@link Deposit#liesIn}. Brooks have fewer, because they have boulders. */
    private static final double DEPOSIT_CHANCE = 0.72;
    private static final double BROOK_DEPOSITS = 0.65;
    /** Half-width from which there are fewer deposits, and over how much more they stop. */
    private static final double DEPOSIT_HALF_WIDTH = 7.0;
    private static final double DEPOSIT_FADE = 1.5;
    /** Blocks up and down a river between which it counts as bending. */
    private static final int BEND_REACH = 14;
    private static final long SWAY_SALT = 0x5249564552424544L;
    private static final long BOULDER_SALT = 0x424F554C44455253L;
    private static final long DEPOSIT_SALT = 0x4445504F5349545BL;

    private RiverBedBlocks() {
    }

    /** The map data this rule reads. */
    interface Ground {
        Rocks<Mix> rocks(int x, int z);

        /** High or steep ground, where small rivers carry boulders. */
        boolean upland(int x, int z);

        /** Whether this column is the bed of a river that is small enough for stone, or of one that is too large. */
        boolean river(int x, int z, boolean small);

        /** @return null outside the water */
        Channel channel(int x, int z);
    }

    /**
     * @param halfWidth of the river around a column
     * @param across    0 at the bank, 1 mid-channel
     */
    record Channel(double halfWidth, double across) {
    }

    /** @param lead by how much the first rock covers more of the ground around than the second: 0 on the border, up to 1 */
    record Rocks<T>(T most, T second, double lead) {
    }

    record Mix(String rock, boolean upland, BlockState main, BlockState edge, BlockState ribbon, BlockState stone) {
        BlockState ribbon(boolean small) {
            return small && stone != null ? stone : ribbon;
        }
    }

    private static Mix mix(String rock, boolean upland, Block main, Block edge, Block ribbon, Block stone) {
        return new Mix(
            rock, upland, main.defaultBlockState(), edge.defaultBlockState(), ribbon.defaultBlockState(),
            stone == null ? null : stone.defaultBlockState());
    }

    /** Create's limestone where that mod is present. */
    private static Block createLimestone() {
        return BuiltInRegistries.BLOCK.getOptional(ResourceLocation.fromNamespaceAndPath("create", "limestone")).orElse(Blocks.CALCITE);
    }

    /** @return the mix for a geology class name of the manifest, or the default one */
    static Mix mixFor(String rock) {
        return MIXES.getOrDefault(rock, UNKNOWN);
    }

    /**
     * @param across     0 at the bank, 1 mid-channel
     * @param steepness  0 for a slow river, 1 for a steep one
     * @param riverShare how far this place is river bed and not {@code elsewhere}
     * @param small      whether the river is small enough for stone
     */
    static BlockState at(
        Ground ground, int x, int z, double across, double steepness, double riverShare, boolean small, BlockState elsewhere
    ) {
        if (Math.clamp(0.5 + 0.8 * sway(x, z, 36, 11), 0.0, 0.999) >= riverShare) {
            return elsewhere;
        }
        BlockState deposit = deposit(ground, x, z);
        if (deposit != null) {
            return deposit;
        }
        if (small && hasBoulder(x, z) && isUplandBrook(ground, x, z)) {
            return Blocks.MOSSY_COBBLESTONE.defaultBlockState();
        }
        if (small && hasMoss(ground, x, z)) {
            return Blocks.MOSS_BLOCK.defaultBlockState();
        }
        across = Math.clamp(across, 0.0, 1.0);
        Rocks<Mix> rocks = ground.rocks(x, z);
        Mix mix = rocks.most();
        Mix next = rocks.second();
        double lead = rocks.lead();
        int coarser = Integer.signum(coarseness(mix) - coarseness(next));
        if (coarser != 0 && lead + TONGUE * (2.0 * across - 1.0) * coarser + TONGUE_SWAY * sway(x, z, 24, 61) < 0.0) {
            mix = rocks.second();
            next = rocks.most();
            lead = 0.0;
        }

        double edge = Math.min(MAX_EDGE, EDGE * (1.0 + EDGE_SWAY * sway(x, z, 44, 21)));
        if (across + STEEP_SHIFT * Math.clamp(steepness, 0.0, 1.0) < edge * room(mix.edge, next.edge, lead)) {
            return mix.edge;
        }
        double growth = Math.clamp((sway(x, z, 56, 31) - RIBBON_START) / (RIBBON_FULL - RIBBON_START), 0.0, 1.0);
        double ribbon = RIBBON * growth * growth;
        if (across > 1.0 - pointed(ribbon)) {
            BlockState block = mix.ribbon(small);
            double room = room(block, next.ribbon(small), lead) * junctionRoom(ground, x, z, small);
            if (across > 1.0 - pointed(ribbon * room)) {
                return block;
            }
        }
        return mix.main;
    }

    private static double pointed(double ribbon) {
        return Math.clamp((ribbon - MIN_RIBBON) * RIBBON_POINT, 0.0, ribbon);
    }

    /** Share of its width that a strip keeps this near the next rock, where there is something else in its place. */
    private static double room(BlockState block, BlockState next, double lead) {
        return block == next ? 1.0 : smooth(Math.min(1.0, lead / FULL_LEAD));
    }

    /** The same near a river of the other size, where stone would give way to the ribbons of larger rivers. */
    private static double junctionRoom(Ground ground, int x, int z, boolean small) {
        for (int reach = 2; reach <= JUNCTION_REACH; reach += 2) {
            for (int dz = -reach; dz <= reach; dz += reach) {
                for (int dx = -reach; dx <= reach; dx += reach) {
                    if (ground.river(x + dx, z + dz, !small)) {
                        return (reach - 2.0) / JUNCTION_REACH;
                    }
                }
            }
        }
        return 1.0;
    }

    private static int coarseness(Mix mix) {
        return FINE_TO_COARSE.indexOf(mix.main.getBlock());
    }

    /** What to lay instead where nothing solid is below. Other blocks come back unchanged. */
    static BlockState standing(BlockState bed) {
        if (!(bed.getBlock() instanceof FallingBlock)) {
            return bed;
        }
        return (bed.is(Blocks.GRAVEL) ? Blocks.COARSE_DIRT : Blocks.CLAY).defaultBlockState();
    }

    private static boolean hasBoulder(int x, int z) {
        return Cluster.around(x, z, 0).covers(x, z) || Cluster.around(x, z, 1).covers(x, z);
    }

    /** Whether the moss block of a cluster lies here, beside a boulder that is really there. */
    private static boolean hasMoss(Ground ground, int x, int z) {
        for (int grid = 0; grid < 2; grid++) {
            for (int[] side : SIDES) {
                Cluster cluster = Cluster.around(x + side[0], z + side[1], grid);
                if (cluster.mossAt(x, z)
                    && ground.river(cluster.x, cluster.z, true)
                    && isUplandBrook(ground, cluster.x, cluster.z)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Hard rock with a gravel bed at any height. Where the bed is sand, only upland rivers are strong enough for stones. */
    private static boolean isRocky(Ground ground, int x, int z) {
        Mix mix = ground.rocks(x, z).most();
        return mix.upland && (mix.main.is(Blocks.GRAVEL) || isUpland(ground, x, z));
    }

    private static boolean isUplandBrook(Ground ground, int x, int z) {
        Channel channel = ground.channel(x, z);
        return channel != null && channel.halfWidth <= BROOK && isUpland(ground, x, z);
    }

    private static boolean isUpland(Ground ground, int x, int z) {
        return ground.rocks(x, z).most().upland()
            && ground.upland(
                x + (int) Math.round(UPLAND_SWAY * sway(x, z, 40, 41)), z + (int) Math.round(UPLAND_SWAY * sway(x, z, 40, 51)));
    }

    /** @return the stone of a deposit covering this column, or null */
    private static BlockState deposit(Ground ground, int x, int z) {
        for (int cellZ = Math.floorDiv(z - DEPOSIT_REACH, DEPOSIT_CELL); cellZ * DEPOSIT_CELL <= z + DEPOSIT_REACH; cellZ++) {
            for (int cellX = Math.floorDiv(x - DEPOSIT_REACH, DEPOSIT_CELL); cellX * DEPOSIT_CELL <= x + DEPOSIT_REACH; cellX++) {
                Deposit deposit = Deposit.in(cellX, cellZ);
                BlockState block = deposit.blockAt(x, z);
                if (block != null && deposit.liesIn(ground)) {
                    return block;
                }
            }
        }
        return null;
    }

    /** Loose stone in one grid cell: an ellipse of one kind with a second kind at one end. */
    private record Deposit(long hash, int x, int z, double angle, double length, double width) {
        static Deposit in(int cellX, int cellZ) {
            long hash = cellHash(cellX, cellZ, DEPOSIT_SALT);
            double size = unit(hash, 3);
            return new Deposit(
                hash,
                cellX * DEPOSIT_CELL + (int) (unit(hash, 1) * DEPOSIT_CELL), cellZ * DEPOSIT_CELL + (int) (unit(hash, 2) * DEPOSIT_CELL),
                unit(hash, 4) * Math.PI, 1.4 + 0.9 * size, 1.05 + 0.4 * size);
        }

        BlockState blockAt(int px, int pz) {
            double along = ((px - x) * Math.cos(angle) + (pz - z) * Math.sin(angle)) / length;
            double beside = ((pz - z) * Math.cos(angle) - (px - x) * Math.sin(angle)) / width;
            if (along * along + beside * beside > 1.0) {
                return null;
            }
            boolean end = along > 0.35;
            double kind = unit(hash, 5);
            Block block = kind < 0.35 ? end ? Blocks.MOSSY_COBBLESTONE : Blocks.COBBLESTONE
                : kind < 0.6 ? end ? Blocks.COBBLESTONE : Blocks.MOSSY_COBBLESTONE
                : kind < 0.8 ? end ? Blocks.COBBLESTONE : Blocks.STONE
                : end ? Blocks.STONE : Blocks.COBBLESTONE;
            return block.defaultBlockState();
        }

        /** Deposits are more common along the banks, inside bends and in some stretches of a river than in others. */
        boolean liesIn(Ground ground) {
            Channel channel = ground.channel(x, z);
            if (channel == null || channel.halfWidth >= DEPOSIT_HALF_WIDTH + DEPOSIT_FADE) {
                return false;
            }
            double chance = DEPOSIT_CHANCE
                * (1.0 + 0.7 * sway(x, z, 40, 71))
                * (1.35 - 0.7 * channel.across)
                * (channel.halfWidth <= BROOK ? BROOK_DEPOSITS : 1.0)
                * (1.0 - smooth(Math.clamp((channel.halfWidth - DEPOSIT_HALF_WIDTH) / DEPOSIT_FADE, 0.0, 1.0)));
            double drawn = unit(hash, 6);
            // The bend is the costly part, and at most doubles the chance.
            return drawn < 2.0 * chance
                && drawn < chance * (1.0 + insideBend(ground, (1.0 - channel.across) * channel.halfWidth))
                && isRocky(ground, x, z);
        }

        /**
         * 0 on a straight or outside a bend, up to 1 on the bank inside one. Seen from any bank the river up and down stream
         * leans toward its middle, but inside a bend it curves back the other way.
         */
        private double insideBend(Ground ground, double toMiddle) {
            int samples = 24;
            int found = 0;
            double towardX = 0.0;
            double towardZ = 0.0;
            for (int k = 0; k < samples; k++) {
                double dx = Math.cos(k * 2.0 * Math.PI / samples);
                double dz = Math.sin(k * 2.0 * Math.PI / samples);
                int sx = x + (int) Math.round(BEND_REACH * dx);
                int sz = z + (int) Math.round(BEND_REACH * dz);
                if (ground.river(sx, sz, true) || ground.river(sx, sz, false)) {
                    found++;
                    towardX += dx;
                    towardZ += dz;
                }
            }
            double lean = found == 0 ? 1.0 : Math.hypot(towardX, towardZ) / found;
            return Math.clamp((toMiddle / BEND_REACH - lean + 0.02) / 0.1, 0.0, 1.0);
        }
    }

    /** Boulders in one grid cell: the first {@code size} corners of a 2 by 2 square, going round from {@code x, z}. */
    private record Cluster(long hash, int x, int z, int dx, int dz, int size) {
        static Cluster around(int x, int z, int grid) {
            // The second grid is shifted, so cells of the two never line up.
            int cellX = Math.floorDiv(x + 3 * grid, BOULDER_CELL);
            int cellZ = Math.floorDiv(z + 4 * grid, BOULDER_CELL);
            long hash = cellHash(cellX, cellZ, BOULDER_SALT + grid);
            int dx = (hash & 1) == 0 ? 1 : -1;
            int dz = (hash & 2) == 0 ? 1 : -1;
            int spots = BOULDER_CELL - 1;
            int left = cellX * BOULDER_CELL - 3 * grid + (int) (unit(hash, 1) * spots);
            int top = cellZ * BOULDER_CELL - 4 * grid + (int) (unit(hash, 2) * spots);
            int size = unit(hash, 3) < BOULDER_CHANCE ? 1 + (int) (unit(hash, 4) * 4.0) : 0;
            return new Cluster(hash, dx > 0 ? left : left + 1, dz > 0 ? top : top + 1, dx, dz, size);
        }

        boolean covers(int px, int pz) {
            boolean besideX = px == x + dx;
            boolean besideZ = pz == z + dz;
            if (!besideX && px != x || !besideZ && pz != z) {
                return false;
            }
            int corner = besideZ ? besideX ? 2 : 3 : besideX ? 1 : 0;
            return corner < size;
        }

        /** Some clusters have one moss block, on an outer side of their first boulder. */
        boolean mossAt(int px, int pz) {
            if (size == 0 || unit(hash, 5) >= MOSS_CHANCE) {
                return false;
            }
            return (hash & 4) == 0 ? px == x - dx && pz == z : px == x && pz == z - dz;
        }
    }

    /**
     * Rocks and upland test for one {@link #SIZE}-block square, on a grid of {@link #NODE}-block cells. Gaps in the geology
     * data, mostly tidal water, take the nearest known class. Each class then counts by its share of the ground around, so
     * one gives way to the next gradually and scraps of a few blocks vanish.
     */
    static final class Square {
        static final int SIZE = 256;
        private static final int NODE = 8;
        private static final int ACROSS = SIZE / NODE;
        /** How far a gap looks for known rock. */
        private static final int REACH = 128 / NODE;
        /** Ground this high, in decimetres above the sea, is upland ... */
        private static final int HIGH = 2000;
        /** ... and so is ground rising this much, in decimetres, within {@link #RELIEF_REACH} blocks (about 300 m). */
        private static final int STEEP_RELIEF = 600;
        private static final int RELIEF_REACH = 24;

        private final int minX;
        private final int minZ;
        /** Shares are averaged over this many cells either way, twice. */
        private static final int BLEND = 3;
        /** Cells across the shares: one more on each side, to interpolate up to the border. */
        private static final int SHARES = ACROSS + 2;
        private static final int CLASSES = SHARES + 4 * BLEND;

        /** Classes near this square, and the share of each around every cell. */
        private final int[] rocks;
        private final float[][] shares;
        private final boolean[] upland = new boolean[ACROSS * ACROSS];

        /**
         * @param rockClass  geology class id of a column, 0 where unknown
         * @param decimetres height of a column, or {@link R16HeightTileLayer#NODATA}
         */
        Square(int squareX, int squareZ, IntBinaryOperator rockClass, IntBinaryOperator decimetres) {
            minX = squareX * SIZE;
            minZ = squareZ * SIZE;
            int inset = 2 * BLEND + 1;
            int n = CLASSES + 2 * REACH;
            int[] known = new int[n * n];
            for (int j = 0; j < n; j++) {
                for (int i = 0; i < n; i++) {
                    known[j * n + i] = rockClass.applyAsInt(middle(minX, i - REACH - inset), middle(minZ, j - REACH - inset));
                }
            }
            int[] nearest = new int[CLASSES * CLASSES];
            for (int k = 0; k < nearest.length; k++) {
                nearest[k] = nearestKnown(known, n, k % CLASSES + REACH, k / CLASSES + REACH);
            }
            rocks = Arrays.stream(nearest).distinct().sorted().toArray();
            shares = new float[rocks.length][];
            for (int r = 0; r < rocks.length; r++) {
                float[] share = new float[nearest.length];
                for (int k = 0; k < share.length; k++) {
                    share[k] = nearest[k] == rocks[r] ? 1.0f : 0.0f;
                }
                shares[r] = averaged(averaged(share));
            }
            for (int j = 0; j < ACROSS; j++) {
                for (int i = 0; i < ACROSS; i++) {
                    upland[j * ACROSS + i] = isUpland(decimetres, middle(minX, i), middle(minZ, j));
                }
            }
        }

        /** Means over {@link #BLEND} cells either way, for the cells that have them all. */
        private static float[] averaged(float[] values) {
            int n = (int) Math.sqrt(values.length);
            int across = n - 2 * BLEND;
            float[] out = new float[across * across];
            for (int k = 0; k < out.length; k++) {
                float sum = 0.0f;
                for (int dj = 0; dj <= 2 * BLEND; dj++) {
                    for (int di = 0; di <= 2 * BLEND; di++) {
                        sum += values[(k / across + dj) * n + k % across + di];
                    }
                }
                out[k] = sum / ((2 * BLEND + 1) * (2 * BLEND + 1));
            }
            return out;
        }

        private static int middle(int min, int node) {
            return min + node * NODE + NODE / 2;
        }

        private static int nearestKnown(int[] known, int n, int i, int j) {
            int best = known[j * n + i];
            int bestSq = best != 0 ? 0 : REACH * REACH + 1;
            for (int ring = 1; ring * ring < bestSq; ring++) {
                for (int dj = -ring; dj <= ring; dj++) {
                    int step = Math.abs(dj) == ring ? 1 : 2 * ring;
                    for (int di = -ring; di <= ring; di += step) {
                        int distSq = di * di + dj * dj;
                        int found = known[(j + dj) * n + i + di];
                        if (found != 0 && distSq < bestSq) {
                            best = found;
                            bestSq = distSq;
                        }
                    }
                }
            }
            return best;
        }

        private static boolean isUpland(IntBinaryOperator decimetres, int x, int z) {
            int here = decimetres.applyAsInt(x, z);
            if (here == R16HeightTileLayer.NODATA) {
                return false;
            }
            int low = here;
            int high = here;
            for (int k = 0; k < 8; k++) {
                int height = decimetres.applyAsInt(
                    x + (int) Math.round(RELIEF_REACH * Math.cos(k * Math.PI / 4.0)),
                    z + (int) Math.round(RELIEF_REACH * Math.sin(k * Math.PI / 4.0)));
                if (height != R16HeightTileLayer.NODATA) {
                    low = Math.min(low, height);
                    high = Math.max(high, height);
                }
            }
            return here >= HIGH || high - low >= STEEP_RELIEF;
        }

        /** The two main classes around a column, by id: 0 where none is known. */
        Rocks<Integer> rocks(int x, int z) {
            double u = (x - minX + 0.5) / NODE + 0.5;
            double v = (z - minZ + 0.5) / NODE + 0.5;
            int k = (int) v * SHARES + (int) u;
            double fx = u - (int) u;
            double fz = v - (int) v;
            int most = 0;
            int second = 0;
            double mostShare = -1.0;
            double secondShare = -1.0;
            for (int r = 0; r < rocks.length; r++) {
                float[] of = shares[r];
                double share = (of[k] * (1.0 - fx) + of[k + 1] * fx) * (1.0 - fz)
                    + (of[k + SHARES] * (1.0 - fx) + of[k + SHARES + 1] * fx) * fz;
                if (share > mostShare) {
                    second = most;
                    secondShare = mostShare;
                    most = r;
                    mostShare = share;
                } else if (share > secondShare) {
                    second = r;
                    secondShare = share;
                }
            }
            return secondShare <= 0.0
                ? new Rocks<>(rocks[most], rocks[most], 1.0)
                : new Rocks<>(rocks[most], rocks[second], mostShare - secondShare);
        }

        boolean upland(int x, int z) {
            return upland[node(x, z)];
        }

        private int node(int x, int z) {
            return (z - minZ) / NODE * ACROSS + (x - minX) / NODE;
        }
    }

    /** Smooth, slow noise from -1 to 1: features about {@code cell} blocks across with a little finer detail. */
    private static double sway(int x, int z, int cell, long salt) {
        return 0.85 * noise(x, z, cell, SWAY_SALT + salt) + 0.15 * noise(x, z, cell / 3, SWAY_SALT + salt + 1);
    }

    private static double noise(int x, int z, int cell, long salt) {
        int cellX = Math.floorDiv(x, cell);
        int cellZ = Math.floorDiv(z, cell);
        double fx = Math.floorMod(x, cell) / (double) cell;
        double fz = Math.floorMod(z, cell) / (double) cell;
        double sx = smooth(fx);
        double sz = smooth(fz);
        double north = corner(cellX, cellZ, salt) * (1.0 - sx) + corner(cellX + 1, cellZ, salt) * sx;
        double south = corner(cellX, cellZ + 1, salt) * (1.0 - sx) + corner(cellX + 1, cellZ + 1, salt) * sx;
        return north * (1.0 - sz) + south * sz;
    }

    private static double smooth(double t) {
        return t * t * (3.0 - 2.0 * t);
    }

    private static double corner(int cellX, int cellZ, long salt) {
        return unit(cellHash(cellX, cellZ, salt), 7) * 2.0 - 1.0;
    }

    private static long cellHash(int x, int z, long salt) {
        return mix64(salt ^ x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL);
    }

    /** One of several independent numbers from 0 to 1 for a hash. */
    private static double unit(long hash, int which) {
        return (mix64(hash + which * 0x9E3779B97F4A7C15L) >>> 11) * 0x1.0p-53;
    }

    private static long mix64(long value) {
        value = (value ^ value >>> 30) * 0xBF58476D1CE4E5B9L;
        value = (value ^ value >>> 27) * 0x94D049BB133111EBL;
        return value ^ value >>> 31;
    }
}
