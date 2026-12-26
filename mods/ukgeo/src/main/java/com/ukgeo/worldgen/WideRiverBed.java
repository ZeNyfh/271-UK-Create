package com.ukgeo.worldgen;

/**
 * Bed of tidal rivers of any size and of inland rivers wider than about 23 blocks: one profile from bank to
 * bank, whether a column is stored as river or as sea. Narrow tidal rivers get the bowl of
 * {@link RiverChannelForm} that inland rivers of their width have; wider ones get a deeper bed of their own.
 * Small rivers, tidal or not, get the bed of {@link SmallRiverBed}.
 *
 * <p>The sea floor only knows its distance to land and reaches full depth 48 blocks out, which turns a
 * 50-wide tidal river into a V-shaped trench. This rule also knows how wide the water is and how large
 * the river in it is. Water about as wide as its river gets a river bed; as it opens out the bed fades
 * into the unchanged sea floor. Water with no river, or far wider than its river, is left alone.
 *
 * <p>Everything here depends on world coordinates only, so every chunk and LOD query agrees.
 */
final class WideRiverBed {
    /** Blocks per side of one cached region. */
    static final int REGION = 256;
    /** Width and river size vary slowly; they are measured on this world-aligned lattice. */
    static final int CELL = 4;
    /** Half-widths are measured up to here: six times the largest river half-width in the data (20). */
    static final int MAX_HALF_WIDTH = 120;
    /** Beyond the widest circle of water its half-width counts for this much less per block. */
    private static final double WIDTH_FADE = 1.25;
    /** Nodes either way over which the change from river to sea is averaged, twice. */
    private static final int BLUR = 6;
    /** Blocks beyond a region whose width still matters to it: a widest circle fading out, seen through the blur. */
    private static final int WIDTH_REACH = MAX_HALF_WIDTH * 9 / 5 + 2 * BLUR * CELL;
    private static final int NODES = REGION / CELL + 1;
    /** Nodes across a region and the halo its blur reads. */
    private static final int BLUR_NODES = NODES + 4 * BLUR;
    private static final int WIDTH_NODES = (REGION + 2 * WIDTH_REACH) / CELL + 1;
    private static final int WATER_NODES = (REGION + 2 * (WIDTH_REACH + MAX_HALF_WIDTH)) / CELL + 1;
    /** Data gaps in a river's corridor are bridged at full strength up to here, then fade out. */
    private static final double RIVER_REACH = 64.0;
    private static final double RIVER_FADE_PER_BLOCK = 0.25;
    /** Water up to this many river half-widths across (from its middle) is all river ... */
    private static final double RIVER_WIDTH_RATIO = 2.5;
    /** ... and from this many on it is all sea ... */
    private static final double SEA_WIDTH_RATIO = 6.0;
    /** ... but water up to 24 blocks across is river however small the river in it ... */
    private static final double RIVER_HALF_WIDTH = 12.0;
    /** ... and turning into sea takes at least this many blocks of extra half-width, or the bed would drop off. */
    private static final double MIN_SEA_FADE = 30.0;
    /** Smallest mapped half-width. Below it a river is fading out with distance, and the two rules above with it. */
    private static final double SMALLEST_RIVER = 2.0;
    /** Up to this half-width (23 blocks across) a river has the narrow rivers' bowl ... */
    private static final double NARROW_HALF_WIDTH = 11.5;
    /** ... and from this one (28 across) it has the wide bed. Inland both are 6 to 7 deep here, so nothing jumps. */
    private static final double WIDE_HALF_WIDTH = 14.0;
    /** Up to this half-width (16 across) a river has the {@link SmallRiverBed}. From there the narrow rivers' bowl takes over. */
    static final double SMALL_HALF_WIDTH = 8.0;
    /** Largest mapped half-width that counts as narrow. */
    static final int NARROW_MAPPED_HALF_WIDTH = 10;
    /** Blocks over which the bed of a wide mapped river fades into a narrower one joining it. */
    private static final double JUNCTION_FADE = 24.0;
    /** Below this half-width it is measured to the block, because it sets the depth. Wider water needs less. */
    private static final int FINE_HALF_WIDTH = 40;
    /** Blocks around a region in which banks are looked up column by column. */
    private static final int FINE_MARGIN = 3 * FINE_HALF_WIDTH + CELL;

    /** Narrower tidal rivers are level from bank to bank already, because the sea is never far. */
    private static final double MIN_TIDAL_HALF_WIDTH = 10.0;
    /** Blocks up a river over which its level comes down to the tide. */
    private static final int TIDE_REACH = 32;
    private static final byte FAR_FROM_TIDE = 4 * (TIDE_REACH - 1);

    /** Depth gained per block over the shallow margin along each bank, and from there to the bottom. */
    private static final double MARGIN_SLOPE = 0.5;
    private static final double MARGIN_WIDTH = 6.0;
    private static final double BED_SLOPE = 0.75;
    private static final double MIN_BOTTOM = 6.0;
    private static final double MAX_BOTTOM = 19.0;
    /** Bed bumps relative to those of narrower rivers: about one block either way. */
    private static final double ROUGHNESS = 0.55;

    /**
     * Sea straits the river data maps as small rivers. In places they are as narrow as a tidal river, so width cannot
     * tell them apart. Each is a line of {x, z, blocks to either side that keep the plain sea floor}.
     */
    private static final int[][][] SEA_STRAITS = {
        { // Menai Strait, from Abermenai to Conwy Bay
            {-16440, -1650, 90}, {-16323, -1715, 90}, {-16157, -1803, 72}, {-16055, -1918, 66}, {-15912, -2047, 54},
            {-15846, -2078, 42}, {-15775, -2148, 34}, {-15764, -2208, 26}, {-15761, -2287, 28}, {-15720, -2337, 38},
            {-15646, -2381, 28}, {-15571, -2429, 34}, {-15475, -2458, 30}, {-15365, -2551, 46}, {-15279, -2606, 70},
            {-15100, -2640, 150}, {-15000, -2800, 260}
        }
    };
    /** Blocks over which a river running into such a strait takes over from the sea floor. */
    private static final double STRAIT_FADE = 24.0;

    /** Caves stay out of the whole bank up to this many blocks from the water ... */
    private static final double BANK_WIDTH = 12.0;
    /** ... and of less and less of it over this many more ... */
    private static final double BANK_FADE = 9.0;
    /** ... give or take this many, or caves would end along a line that copies the shore. */
    private static final double BANK_SWAY = 3.0;
    private static final double BANK_SWAY_SCALE = 1.0 / 11.0;
    private static final int BANK_SWAY_SEED = 0x62616e6b;
    private static final byte FAR_FROM_WATER = Byte.MAX_VALUE;

    private static final Region NONE = new Region(0, 0, null, null, null, null, null, null, null, null, null);

    private WideRiverBed() {
    }

    /** The world as this rule sees it. */
    interface Cells {
        /** Sea, river or lake water; false for dry land and marsh. */
        boolean wet(int x, int z);

        /** Sea water, which reaches up the middle of tidal rivers. Asked of wet columns only. */
        boolean sea(int x, int z);

        /** Whether the plain sea floor rises toward this column. Asked of dry columns only. */
        boolean shapesSeaFloor(int x, int z);

        /** Half-width of the mapped river covering this column, 0 if none. */
        int riverHalfWidth(int x, int z);

        /** Mid-channel depth of a river of that size on ground this steep. Asked of mapped river columns only. */
        int riverDepth(int x, int z);
    }

    /**
     * @param weight       how far this replaces the old floor: 1 near any mapped river, fading out with distance
     * @param riverShare   1 = river bed, 0 = sea floor, measured from {@code landDistance}
     * @param wideness     0 = the bowl of narrow rivers, 1 = the bed of wide ones
     * @param landDistance blocks to the land the plain sea floor measures from (not small islets), capped the same way
     * @param halfWidth    half-width of the water body here
     * @param tideDistance blocks along the water to where a tidal river is level with the sea, infinite from 31 blocks
     * @param smallDepth   depth that a small river has here, in whole blocks
     */
    record Bed(
        double weight, double riverShare, double wideness, double bankDistance, double landDistance, double halfWidth,
        double tideDistance, double smallDepth
    ) {
        /** Depth below sea level, given what the plain sea floor would be at {@link #landDistance}. */
        double depth(double seaDepth, int x, int z) {
            double river = wideness >= 1.0 ? 0.0 : narrowDepth(tidalBowlDepth(bankDistance, halfWidth, x, z));
            if (wideness > 0.0) {
                river += (wideDepth(bankDistance, halfWidth, x, z) - river) * wideness;
            }
            return seaDepth + (river - seaDepth) * riverShare;
        }

        /** Depth of a river without the wide bed: {@code bowlDepth} in those almost wide enough for it. */
        double narrowDepth(int bowlDepth) {
            double bowl = Math.max(wideness, smoothstep((halfWidth - SMALL_HALF_WIDTH) / (NARROW_HALF_WIDTH - SMALL_HALF_WIDTH)));
            return smallDepth + (bowlDepth - smallDepth) * bowl;
        }

        /** An inland river's depth, given what its own bowl would be. */
        int inlandDepth(int bowlDepth, int x, int z) {
            return (int) Math.round(bowlDepth + (wideDepth(bankDistance, halfWidth, x, z) - bowlDepth) * weight * wideness * riverShare);
        }

        /** 0 at the bank, 1 mid-channel. */
        double across() {
            return Math.clamp((bankDistance - 0.5) / Math.max(1.0, halfWidth - 0.5), 0.0, 1.0);
        }

        /** Share of columns with a river's bed block. It ends sooner than the shape, or patches would dot the open sea. */
        double bedBlockShare() {
            return smoothstep((riverShare - 0.25) / 0.5);
        }

        /** @return this bed counting for {@code factor} as much, or null when that is nothing. */
        Bed scaled(double factor) {
            return factor <= 0.0 ? null : new Bed(
                weight * factor, riverShare, wideness, bankDistance, landDistance, halfWidth, tideDistance, smallDepth);
        }
    }

    static final class Region {
        private final int minX;
        private final int minZ;
        private final short[] bankDistSq;
        private final short[] landDistSq;
        private final float[] halfWidth;
        private final float[] nearRiver;
        private final float[] riverShare;
        private final float[] wideness;
        private final byte[] smallDepths;
        private final byte[] tideDistance;
        private final byte[] waterDistance;

        private Region(
            int minX, int minZ, short[] bankDistSq, short[] landDistSq, float[] halfWidth, float[] nearRiver, float[] riverShare,
            float[] wideness, byte[] smallDepths, byte[] tideDistance, byte[] waterDistance
        ) {
            this.minX = minX;
            this.minZ = minZ;
            this.bankDistSq = bankDistSq;
            this.landDistSq = landDistSq;
            this.halfWidth = halfWidth;
            this.nearRiver = nearRiver;
            this.riverShare = riverShare;
            this.wideness = wideness;
            this.smallDepths = smallDepths;
            this.tideDistance = tideDistance;
            this.waterDistance = waterDistance;
        }

        /** Blocks from a dry column to the water, 0 on water, infinite from 31 blocks. */
        double waterDistance(int x, int z) {
            byte quarters = waterDistance == null ? FAR_FROM_WATER : waterDistance[(z - minZ) * REGION + x - minX];
            return quarters == FAR_FROM_WATER ? Double.POSITIVE_INFINITY : quarters * 0.25;
        }

        /** How far a dry column is a river's bank: 1 beside the water, 0 further inland and along the open sea. */
        double bankShare(int x, int z) {
            double distance = waterDistance(x, z);
            if (distance >= BANK_WIDTH + BANK_FADE + BANK_SWAY) {
                return 0.0;
            }
            double sway = 2.0 * SurfaceExposureNoise.valueNoise2(x * BANK_SWAY_SCALE, z * BANK_SWAY_SCALE, BANK_SWAY_SEED) - 1.0;
            double bank = 1.0 - smoothstep((distance + BANK_SWAY * sway - BANK_WIDTH) / BANK_FADE);
            return bank * interpolate(nearRiver, x - minX, z - minZ) * interpolate(riverShare, x - minX, z - minZ);
        }

        /** @return the bed at a column inside this region, or null where the old rules apply unchanged. */
        Bed at(int x, int z) {
            if (bankDistSq == null) {
                return null;
            }
            int lx = x - minX;
            int lz = z - minZ;
            double weight = interpolate(nearRiver, lx, lz);
            if (weight <= 0.0) {
                return null;
            }
            double share = interpolate(riverShare, lx, lz);
            double bank = Math.sqrt(bankDistSq[lz * REGION + lx]);
            double land = Math.sqrt(landDistSq[lz * REGION + lx]);
            double tide = tideDistance == null || tideDistance[lz * REGION + lx] == FAR_FROM_TIDE
                ? Double.POSITIVE_INFINITY
                : tideDistance[lz * REGION + lx] * 0.25;
            return new Bed(
                weight, share, interpolate(wideness, lx, lz), bank, land, interpolate(halfWidth, lx, lz), tide,
                smallDepths[lz * REGION + lx]);
        }

        private static double interpolate(float[] nodes, int lx, int lz) {
            int i = (lz / CELL) * NODES + lx / CELL;
            double fx = (lx % CELL) / (double) CELL;
            double fz = (lz % CELL) / (double) CELL;
            double north = nodes[i] + (nodes[i + 1] - nodes[i]) * fx;
            double south = nodes[i + NODES] + (nodes[i + NODES + 1] - nodes[i + NODES]) * fx;
            return north + (south - north) * fz;
        }
    }

    /** Builds its region once, on first use, however many planning threads ask for it. */
    static final class LazyRegion {
        private volatile Region region;

        Region get(java.util.function.Supplier<Region> builder) {
            Region built = region;
            if (built == null) {
                synchronized (this) {
                    built = region;
                    if (built == null) {
                        built = builder.get();
                        region = built;
                    }
                }
            }
            return built;
        }
    }

    /** Blocks around a region that {@link #build} reads. */
    static int halo() {
        return WIDTH_REACH + MAX_HALF_WIDTH;
    }

    /** How far a lake column belongs to a river this many blocks away: all of it close by, none of it from 28 blocks. */
    static double lakeWeight(double riverDistance) {
        return 1.0 - smoothstep((riverDistance - 12.0) / 16.0);
    }

    /** 1 where the water is no wider than its river makes it, 0 where it is open sea. */
    static double riverShare(double halfWidth, double riverHalfWidth) {
        if (riverHalfWidth <= 0.0) {
            return 0.0;
        }
        double near = Math.min(1.0, riverHalfWidth / SMALLEST_RIVER);
        double river = Math.max(RIVER_WIDTH_RATIO * riverHalfWidth, RIVER_HALF_WIDTH * near);
        double fade = Math.max((SEA_WIDTH_RATIO - RIVER_WIDTH_RATIO) * riverHalfWidth, MIN_SEA_FADE * near);
        return 1.0 - smoothstep((halfWidth - river) / fade);
    }

    /** 0 for the bowl of narrow rivers, 1 for the bed of wide ones. */
    static double wideness(double halfWidth) {
        return smoothstep((halfWidth - NARROW_HALF_WIDTH) / (WIDE_HALF_WIDTH - NARROW_HALF_WIDTH));
    }

    /** Mid-channel depth: a quarter of the width, from the narrower rivers' 6 up to 19 at about 80 across. */
    static double channelDepth(double halfWidth) {
        return smoothMin(Math.max(MIN_BOTTOM, 0.5 * halfWidth), MAX_BOTTOM, 3.0);
    }

    /** Smooth bank-to-middle depth: 1 1 2 2 3 3 along the bank, a steady slope, then a rounded level bottom. */
    static double profileDepth(double bankDistance, double halfWidth) {
        double slope = 0.25 + MARGIN_SLOPE * Math.min(bankDistance, MARGIN_WIDTH)
            + BED_SLOPE * Math.max(0.0, bankDistance - MARGIN_WIDTH);
        return smoothMin(slope, channelDepth(halfWidth), 2.0);
    }

    /** {@link #profileDepth} with softer versions of the bed bumps narrower rivers have. */
    static double wideDepth(double bankDistance, double halfWidth, int x, int z) {
        double rough = RiverChannelForm.bedRoughnessDelta(bankDistance - 0.5, halfWidth, (int) MIN_BOTTOM, x, z);
        return Math.max(1.0, profileDepth(bankDistance, halfWidth) + ROUGHNESS * rough);
    }

    /** Depth of a narrow tidal river: what an inland river of this width has, bumps included. */
    static int tidalBowlDepth(double bankDistance, double halfWidth, int x, int z) {
        // Mapped half-widths leave out the middle column.
        double mapped = Math.max(1.0, halfWidth - 0.5);
        return RiverChannelForm.bowlDepthBlocks(bankDistance - 0.5, mapped, (int) Math.round(depthForWidth(halfWidth)), x, z);
    }

    /** Mid-channel depth of a narrow river that is known by its width only. */
    static double depthForWidth(double halfWidth) {
        return Math.clamp(1.0 + 0.65 * Math.max(1.0, halfWidth - 0.5), 2.0, MIN_BOTTOM);
    }

    /** The smaller of two values, with the corner where they cross rounded off over {@code width}. */
    static double smoothMin(double a, double b, double width) {
        double overlap = Math.max(0.0, width - Math.abs(a - b)) / width;
        return Math.min(a, b) - overlap * overlap * width * 0.25;
    }

    static Region build(Cells cells, int regionX, int regionZ, int maxBankDistance) {
        int minX = regionX * REGION;
        int minZ = regionZ * REGION;
        int[] mapped = mappedHalfWidths(cells, minX, minZ);
        float[] riverSize = riverSize(mapped);
        if (riverSize == null) {
            return NONE;
        }
        float[] near = nearRiver(riverSize, minX, minZ);
        if (near == null) {
            return NONE;
        }
        float[] share = riverShare(cells, minX, minZ, riverSize);

        int margin = Math.max(FINE_MARGIN, maxBankDistance);
        boolean[] sea = new boolean[(REGION + 2 * margin) * (REGION + 2 * margin)];
        boolean[] dry = dryColumns(cells, minX, minZ, margin, sea);
        int[] toBankSq = distSq(dry, margin);
        // An islet is a bank, but the river does not count as narrower for it.
        int n = REGION + 2 * margin;
        boolean[] shores = HeightTileWindow.keepLargeFourConnectedComponents(
            dry, n, n, HeightTileWindow.OCEAN_FLOOR_MIN_LAND_COMPONENT);
        float[] ownWidth = new float[NODES * NODES];
        float[] radius = shoreRadius(java.util.Arrays.equals(shores, dry) ? toBankSq : distSq(shores, margin), margin);
        float[] halfWidth = widestCircle(radius, NODES + 4 * FINE_HALF_WIDTH / CELL, NODES, 1, FINE_HALF_WIDTH, 1, ownWidth);
        for (int i = 0; i < share.length; i++) {
            // A creek keeps its own bed right up to its mouth, whatever it opens into.
            double creek = near[i] * (1.0 - smoothstep((ownWidth[i] - RIVER_HALF_WIDTH) / RIVER_HALF_WIDTH));
            share[i] = (float) Math.max(share[i], creek);
        }
        byte[] tide = tideDistance(sea, dry, radius, margin);
        short[] bank = regionDistSq(toBankSq, margin, maxBankDistance);
        boolean[] land = seaFloorLand(cells, dry, margin, minX, minZ, maxBankDistance);
        short[] shore = regionDistSq(distSq(land, maxBankDistance), maxBankDistance, maxBankDistance);
        return new Region(
            minX, minZ, bank, shore, halfWidth, near, share, wideness(mapped, halfWidth),
            SmallRiverBed.depths(cells, toBankSq, margin, minX, minZ), tide, waterDistance(dry, margin));
    }

    private static byte[] waterDistance(boolean[] dry, int margin) {
        boolean[] wet = new boolean[dry.length];
        for (int k = 0; k < wet.length; k++) {
            wet[k] = !dry[k];
        }
        short[] distSq = regionDistSq(distSq(wet, margin), margin, FAR_FROM_WATER / 4 + 1);
        byte[] quarters = new byte[distSq.length];
        for (int k = 0; k < quarters.length; k++) {
            quarters[k] = (byte) Math.min(FAR_FROM_WATER, Math.round(4.0 * Math.sqrt(distSq[k])));
        }
        return quarters;
    }

    /**
     * Blocks along the water from each column to tidal water, in quarters: water in one circle with sea in the inner half
     * of it. Sea that is only down the river, or behind land, does not make water tidal.
     *
     * @return null when there is none near this region
     */
    private static byte[] tideDistance(boolean[] sea, boolean[] dry, float[] radius, int margin) {
        int[] toSeaSq = distSq(sea, margin);
        int n = REGION + 2 * margin;
        int w = (int) Math.sqrt(radius.length);
        int nodeInset = (w - NODES) / 2;
        int largest = FINE_HALF_WIDTH + CELL;
        int[] beyond = new int[n * n];
        java.util.Arrays.fill(beyond, HeightTileWindow.INF_DIST_SQ);
        boolean any = false;
        for (int j = 0; j < w; j++) {
            for (int i = 0; i < w; i++) {
                double r = Math.min(FINE_HALF_WIDTH, radius[j * w + i]);
                int k = (margin + (j - nodeInset) * CELL) * n + margin + (i - nodeInset) * CELL;
                if (r >= MIN_TIDAL_HALF_WIDTH && toSeaSq[k] <= 0.25 * r * r) {
                    // Circles of different sizes in one pass: each starts at what it lacks of the largest. Their middles
                    // are known to within a cell.
                    beyond[k] = (int) Math.round(largest * largest - (r + CELL) * (r + CELL));
                    any = true;
                }
            }
        }
        if (!any) {
            return null;
        }
        HeightTileWindow.squaredDistances(beyond, n, n);
        int first = margin - TIDE_REACH;
        int size = REGION + 2 * TIDE_REACH;
        byte[] quarters = new byte[size * size];
        java.util.Arrays.fill(quarters, FAR_FROM_TIDE);
        java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<>();
        for (int k = 0; k < quarters.length; k++) {
            int at = (k / size + first) * n + k % size + first;
            if (!dry[at] && beyond[at] <= largest * largest) {
                quarters[k] = 0;
                queue.add(k);
            }
        }
        while (!queue.isEmpty()) {
            int k = queue.remove();
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int x = k % size + dx;
                    int z = k / size + dz;
                    int next = quarters[k] + (dx != 0 && dz != 0 ? 6 : 4);
                    if (x < 0 || z < 0 || x >= size || z >= size || next >= quarters[z * size + x] || dry[(z + first) * n + x + first]) {
                        continue;
                    }
                    quarters[z * size + x] = (byte) next;
                    queue.add(z * size + x);
                }
            }
        }
        byte[] out = new byte[REGION * REGION];
        for (int z = 0; z < REGION; z++) {
            System.arraycopy(quarters, (z + TIDE_REACH) * size + TIDE_REACH, out, z * REGION, REGION);
        }
        return out;
    }

    /** The land the plain sea floor measures from, so both agree on its depth where one hands over to the other. */
    private static boolean[] seaFloorLand(Cells cells, boolean[] dry, int margin, int minX, int minZ, int maxBankDistance) {
        int n = REGION + 2 * maxBankDistance;
        boolean[] land = new boolean[n * n];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                int inDry = (j + margin - maxBankDistance) * (REGION + 2 * margin) + i + margin - maxBankDistance;
                land[j * n + i] = dry[inDry] && cells.shapesSeaFloor(minX - maxBankDistance + i, minZ - maxBankDistance + j);
            }
        }
        return HeightTileWindow.keepLargeFourConnectedComponents(land, n, n, HeightTileWindow.OCEAN_FLOOR_MIN_LAND_COMPONENT);
    }

    /** 1 around any mapped river, however small, then fading with distance. Null when none is near this region. */
    private static float[] nearRiver(float[] riverSize, int minX, int minZ) {
        float[] near = new float[NODES * NODES];
        boolean any = false;
        for (int j = 0; j < NODES; j++) {
            for (int i = 0; i < NODES; i++) {
                double size = riverSize[(j + 2 * BLUR) * BLUR_NODES + i + 2 * BLUR];
                if (size > 0.0) {
                    double weight = Math.min(1.0, size / SMALLEST_RIVER) * outsideSeaStraits(minX + i * CELL, minZ + j * CELL);
                    near[j * NODES + i] = (float) weight;
                    any |= weight > 0.0;
                }
            }
        }
        return any ? near : null;
    }

    /** 0 in a strait of {@link #SEA_STRAITS}, 1 from {@link #STRAIT_FADE} blocks outside it. */
    static double outsideSeaStraits(int x, int z) {
        double outside = STRAIT_FADE;
        for (int[][] strait : SEA_STRAITS) {
            for (int k = 1; k < strait.length; k++) {
                int[] a = strait[k - 1];
                int[] b = strait[k];
                double dx = b[0] - a[0];
                double dz = b[1] - a[1];
                double t = Math.clamp(((x - a[0]) * dx + (z - a[1]) * dz) / (dx * dx + dz * dz), 0.0, 1.0);
                double reach = a[2] + (b[2] - a[2]) * t;
                outside = Math.min(outside, Math.hypot(x - a[0] - dx * t, z - a[1] - dz * t) - reach);
            }
        }
        return smoothstep(outside / STRAIT_FADE);
    }

    private static int[] mappedHalfWidths(Cells cells, int minX, int minZ) {
        int n = WIDTH_NODES;
        int[] size = new int[n * n];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                size[j * n + i] = cells.riverHalfWidth(minX - WIDTH_REACH + i * CELL, minZ - WIDTH_REACH + j * CELL);
            }
        }
        return size;
    }

    /** Which bed each node has: by the width of the water, and the wide one all along wide mapped rivers. */
    private static float[] wideness(int[] mapped, float[] halfWidth) {
        double[] toWideRiver = blocksToRiver(mapped, NARROW_MAPPED_HALF_WIDTH + 1, NODES);
        float[] out = new float[NODES * NODES];
        for (int i = 0; i < out.length; i++) {
            double junction = 1.0 - smoothstep((toWideRiver[i] - CELL) / JUNCTION_FADE);
            out[i] = (float) Math.max(wideness(halfWidth[i]), junction);
        }
        return out;
    }

    /** Blocks from each of {@code across} nodes, centred on the region, to the nearest mapped river of at least this half-width. */
    private static double[] blocksToRiver(int[] mapped, int minHalfWidth, int across) {
        int n = WIDTH_NODES;
        int[] dist = new int[n * n];
        for (int k = 0; k < dist.length; k++) {
            dist[k] = mapped[k] >= minHalfWidth ? 0 : HeightTileWindow.INF_DIST_SQ;
        }
        HeightTileWindow.squaredDistances(dist, n, n);
        double[] out = new double[across * across];
        int inset = (n - across) / 2;
        for (int j = 0; j < across; j++) {
            for (int i = 0; i < across; i++) {
                out[j * across + i] = blocks(dist[(j + inset) * n + i + inset]);
            }
        }
        return out;
    }

    /** Largest river near each blur node, fading with distance. Null when no river reaches this region. */
    private static float[] riverSize(int[] mapped) {
        float[] out = new float[BLUR_NODES * BLUR_NODES];
        boolean any = false;
        for (int level = nextSmaller(mapped, Integer.MAX_VALUE); level > 0; level = nextSmaller(mapped, level)) {
            double[] toRiver = blocksToRiver(mapped, level, BLUR_NODES);
            for (int i = 0; i < out.length; i++) {
                double faded = level - RIVER_FADE_PER_BLOCK * Math.max(0.0, toRiver[i] - RIVER_REACH);
                if (faded > out[i]) {
                    out[i] = (float) faded;
                    any = true;
                }
            }
        }
        return any ? out : null;
    }

    private static int nextSmaller(int[] values, int below) {
        int best = 0;
        for (int v : values) {
            if (v < below && v > best) {
                best = v;
            }
        }
        return best;
    }

    /**
     * How much of a river the water is at each node, averaged over the water around it. Raw widths come in
     * plateaus and kinks (the edges of circles), which would show as rings and ridges in the bed.
     */
    private static float[] riverShare(Cells cells, int minX, int minZ, float[] riverSize) {
        int w = WATER_NODES;
        int origin = halo();
        int[] toLand = new int[w * w];
        for (int j = 0; j < w; j++) {
            for (int i = 0; i < w; i++) {
                toLand[j * w + i] = cells.wet(minX - origin + i * CELL, minZ - origin + j * CELL) ? HeightTileWindow.INF_DIST_SQ : 0;
            }
        }
        HeightTileWindow.squaredDistances(toLand, w, w);
        float[] radius = new float[w * w];
        for (int k = 0; k < radius.length; k++) {
            radius[k] = (float) blocks(toLand[k]);
        }
        float[] halfWidth = widestCircle(radius, w, BLUR_NODES, CELL, MAX_HALF_WIDTH, CELL, null);

        double[] sum = new double[BLUR_NODES * BLUR_NODES];
        double[] water = new double[BLUR_NODES * BLUR_NODES];
        int inset = (w - BLUR_NODES) / 2;
        for (int j = 0; j < BLUR_NODES; j++) {
            for (int i = 0; i < BLUR_NODES; i++) {
                int k = j * BLUR_NODES + i;
                // Land counts just enough to give an answer where there is no other.
                water[k] = toLand[(j + inset) * w + i + inset] > 0 ? 1.0 : 1.0e-6;
                sum[k] = riverShare(halfWidth[k], riverSize[k]) * water[k];
            }
        }
        for (int pass = 0; pass < 2; pass++) {
            sum = boxSum(sum, BLUR_NODES, BLUR);
            water = boxSum(water, BLUR_NODES, BLUR);
        }
        float[] out = new float[NODES * NODES];
        for (int j = 0; j < NODES; j++) {
            for (int i = 0; i < NODES; i++) {
                int k = (j + 2 * BLUR) * BLUR_NODES + i + 2 * BLUR;
                double share = sum[k] / water[k];
                // Averages never quite reach the ends.
                out[j * NODES + i] = share < 1.0e-4 ? 0.0f : (float) Math.min(1.0, share);
            }
        }
        return out;
    }

    /** Sums over {@code reach} nodes either way, on a grid {@code n} across. Results that near the edge of the grid are not complete. */
    static double[] boxSum(double[] values, int n, int reach) {
        double[] rows = new double[n * n];
        for (int j = 0; j < n; j++) {
            for (int i = reach; i < n - reach; i++) {
                double sum = 0.0;
                for (int d = -reach; d <= reach; d++) {
                    sum += values[j * n + i + d];
                }
                rows[j * n + i] = sum;
            }
        }
        double[] out = new double[n * n];
        for (int j = reach; j < n - reach; j++) {
            for (int d = -reach; d <= reach; d++) {
                for (int i = reach; i < n - reach; i++) {
                    out[j * n + i] += rows[(j + d) * n + i];
                }
            }
        }
        return out;
    }

    /** Distance to the shore on a lattice reaching two {@link #FINE_HALF_WIDTH} beyond the region, exact up to that width. */
    private static float[] shoreRadius(int[] toShoreSq, int margin) {
        int n = REGION + 2 * margin;
        int inset = 2 * FINE_HALF_WIDTH / CELL;
        int w = NODES + 2 * inset;
        float[] radius = new float[w * w];
        for (int j = 0; j < w; j++) {
            for (int i = 0; i < w; i++) {
                int cx = margin + (i - inset) * CELL;
                int cz = margin + (j - inset) * CELL;
                int widest = 0;
                // The middle of the channel usually lies between nodes.
                for (int z = cz - CELL / 2; z <= cz + CELL / 2; z++) {
                    for (int x = cx - CELL / 2; x <= cx + CELL / 2; x++) {
                        widest = Math.max(widest, toShoreSq[z * n + x]);
                    }
                }
                // Distances run from column centre to column centre, so half a block of that is bank.
                radius[j * w + i] = (float) Math.sqrt(widest) - 0.5f;
            }
        }
        return radius;
    }

    /**
     * Half-width of the water body at each node: the radius of the largest all-water circle covering it.
     * Outside a circle its radius counts for less and less, so width never jumps where a river opens out.
     *
     * @param radius distance to land in blocks, on a lattice {@code w} nodes wide
     * @param across nodes to measure, in the middle of that lattice
     * @param covered if not null, gets the same without the fading: only circles that really cover a node count
     */
    private static float[] widestCircle(float[] radius, int w, int across, int from, int to, int step, float[] covered) {
        float[] halfWidth = new float[across * across];
        int inset = (w - across) / 2;
        for (int level = from; level <= to; level += step) {
            // Circles of this size stop counting within two radii, so only look that far.
            int reach = Math.min(inset, (2 * level + CELL - 1) / CELL);
            int n = across + 2 * reach;
            int offset = inset - reach;
            int[] dist = new int[n * n];
            boolean any = false;
            for (int j = 0; j < n; j++) {
                for (int i = 0; i < n; i++) {
                    boolean centre = radius[(j + offset) * w + i + offset] >= level;
                    dist[j * n + i] = centre ? 0 : HeightTileWindow.INF_DIST_SQ;
                    any |= centre;
                }
            }
            if (!any) {
                // Larger circles still need a look: they may lie beyond this level's reach.
                continue;
            }
            HeightTileWindow.squaredDistances(dist, n, n);
            for (int j = 0; j < across; j++) {
                for (int i = 0; i < across; i++) {
                    double beyond = blocks(dist[(j + reach) * n + i + reach]) - level;
                    double half = Math.min(level, level - WIDTH_FADE * beyond);
                    if (half > halfWidth[j * across + i]) {
                        halfWidth[j * across + i] = (float) half;
                    }
                    if (covered != null && beyond <= 0.0) {
                        covered[j * across + i] = level;
                    }
                }
            }
        }
        return halfWidth;
    }

    /** @param sea gets which columns are sea */
    private static boolean[] dryColumns(Cells cells, int minX, int minZ, int margin, boolean[] sea) {
        int n = REGION + 2 * margin;
        boolean[] dry = new boolean[n * n];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                dry[j * n + i] = !cells.wet(minX - margin + i, minZ - margin + j);
                sea[j * n + i] = !dry[j * n + i] && cells.sea(minX - margin + i, minZ - margin + j);
            }
        }
        return dry;
    }

    private static int[] distSq(boolean[] land, int margin) {
        int n = REGION + 2 * margin;
        int[] dist = new int[n * n];
        for (int k = 0; k < dist.length; k++) {
            dist[k] = land[k] ? 0 : HeightTileWindow.INF_DIST_SQ;
        }
        HeightTileWindow.squaredDistances(dist, n, n);
        return dist;
    }

    /** The part of {@code distSq} inside the region, capped at {@code maxDistance}. */
    private static short[] regionDistSq(int[] distSq, int margin, int maxDistance) {
        int n = REGION + 2 * margin;
        short[] out = new short[REGION * REGION];
        int cap = Math.min(Short.MAX_VALUE, maxDistance * maxDistance);
        for (int j = 0; j < REGION; j++) {
            for (int i = 0; i < REGION; i++) {
                out[j * REGION + i] = (short) Math.min(cap, distSq[(j + margin) * n + i + margin]);
            }
        }
        return out;
    }

    private static double blocks(int nodeDistSq) {
        return nodeDistSq >= HeightTileWindow.INF_DIST_SQ ? Double.POSITIVE_INFINITY : CELL * Math.sqrt(nodeDistSq);
    }

    static double smoothstep(double value) {
        double t = Math.clamp(value, 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }
}
