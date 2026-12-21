package com.ukgeo.worldgen;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.features.TreeFeatures;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

/**
 * Trees from the {@code trees} data layer (NFI woodland + OSM + CORINE fallback, built by ukgeo-tools
 * {@code trees.py}). Each layer cell is {@code type << 6 | density(0..63)}. Every block column draws a
 * deterministic chance {@code density * TREES_PER_CELL / 16}, so the same column always gets the same tree,
 * whether the chunk is generated fresh or planted later by the one-off ukgeo-treebackfill add-on.
 * <p>The species for a tree is then refined from where it stands ({@link #choose}):
 * <ul>
 *   <li>around old yews from the Woodland Trust Ancient Tree Inventory ({@code trees/yews.json}): dark oak,
 *       pale oak (from the VanillaBackport mod; dark oak when it is missing) and acacia, with a light grove
 *       density even where the layer has no trees;</li>
 *   <li>in fens and lowland wetlands (wetland biome up to about 10 m, shallow fen water and tussocks at or below sea level, or
 *       other land within {@link #WETLAND_MAX_ABOVE_SEA} blocks of sea level): swamp oak and mangrove, with a
 *       light scatter where the layer has none;</li>
 *   <li>in mature conifer forest: about one tree in six is a giant spruce or giant pine, giant pine being
 *       more common north of the Highland line;</li>
 * </ul>
 * Only the species changes for an existing tree position, so untouched woods keep their old trees.
 * <p>Cherry blossom trees grow only at real cherry places ({@code trees/cherries.json}: Sakura Cherry Tree
 * Project plantings, OpenStreetMap ornamental cherries and well-known blossom gardens), each spot planting
 * its own fixed number of cherries ({@link CherrySpots}).
 */
public final class DataTrees {
    public static final boolean ENABLED = !Boolean.getBoolean("ukgeo.disableDataTrees");
    /** Expected trees per 4x4-block cell at full canopy. 0.8 → ~13 trees per chunk in dense woodland. */
    public static final double TREES_PER_CELL = Double.parseDouble(System.getProperty("ukgeo.dataTreesPerCell", "0.8"));
    static final int BROADLEAF = 0, CONIFER = 1, MIXED = 2, PARKLAND = 3;
    private static final long SALT = 0x5452454553L; // "TREES"
    private static final long SPECIES_SALT = SALT ^ 0x5350454349L; // independent draw for the refined species

    /** Pale oak comes from the VanillaBackport mod; when it is not installed dark oak is used instead. */
    static final ResourceKey<ConfiguredFeature<?, ?>> PALE_OAK = ResourceKey.create(
        Registries.CONFIGURED_FEATURE, ResourceLocation.withDefaultNamespace("pale_oak"));
    private static final ResourceKey<Biome> WETLAND_BIOME = ResourceKey.create(
        Registries.BIOME, ResourceLocation.fromNamespaceAndPath(UkGeoMod.MOD_ID, "wetland"));
    private static final ResourceKey<Biome> COASTAL_OCEAN_BIOME = ResourceKey.create(
        Registries.BIOME, ResourceLocation.fromNamespaceAndPath(UkGeoMod.MOD_ID, "coastal_ocean"));
    private static final ResourceKey<Biome> FRESHWATER_BIOME = ResourceKey.create(
        Registries.BIOME, ResourceLocation.fromNamespaceAndPath(UkGeoMod.MOD_ID, "freshwater"));

    static final double GIANT_CONIFER_SHARE = doubleProperty("ukgeo.dataTreesGiantConiferShare", 1.0 / 6.0);
    /** Conifer cells at least this dense count as mature forest (NFI "Conifer" is 0.95, young trees 0.55). */
    static final double MATURE_CONIFER_DENSITY = doubleProperty("ukgeo.dataTreesMatureConiferDensity", 0.75);
    /** BNG northing of the Highland line, roughly; giant pine is more common north of it. */
    static final double HIGHLAND_NORTHING = doubleProperty("ukgeo.dataTreesHighlandNorthing", 700000.0);
    static final double HIGHLAND_GIANT_PINE_SHARE = 0.6;
    static final double LOWLAND_GIANT_PINE_SHARE = 0.25;
    /** Old yew groves: radius in blocks (13 m each, so 24 is about 300 m) and the grove's tree density at a yew. */
    static final int YEW_GROVE_RADIUS = Math.max(1, Math.min(YewGroves.CELL, Integer.getInteger("ukgeo.dataTreesYewGroveRadius", 24)));
    static final double YEW_GROVE_DENSITY = doubleProperty("ukgeo.dataTreesYewGroveDensity", 0.35);
    static final double YEW_DARK_OAK_SHARE = 0.55;
    static final double YEW_PALE_OAK_SHARE = 0.25; // the rest is acacia
    static final double WETLAND_SWAMP_OAK_SHARE = 0.6; // the rest is mangrove
    /** Dry ground this many blocks or less above sea level counts as fen or marsh. */
    static final int WETLAND_MAX_ABOVE_SEA = Integer.getInteger("ukgeo.dataTreesWetlandMaxAboveSea", 1);
    /**
     * Wetland biome counts only this many blocks above sea level (3 is about 10 m): the land cover's wetland
     * class also covers upland peat bog, where swamp trees and mangroves would look wrong.
     */
    static final int WETLAND_BIOME_MAX_ABOVE_SEA = Integer.getInteger("ukgeo.dataTreesWetlandBiomeMaxAboveSea", 3);
    /** Lowland wetland and fen water get at least this density, so marshes have scattered swamp trees. */
    static final double WETLAND_MIN_DENSITY = doubleProperty("ukgeo.dataTreesWetlandMinDensity", 0.08);
    /** Deepest standing water (blocks) a swamp tree or mangrove may root in. */
    static final int MAX_ROOTING_WATER = 2;

    private static volatile YewGroves yews;
    private static volatile CherrySpots cherries;
    private static volatile int highlandZ = Integer.MIN_VALUE;
    private static final AtomicBoolean PALE_OAK_MISSING_LOGGED = new AtomicBoolean();

    private static volatile U8OreTileLayer layer;
    private static volatile TileManifest layerManifest;
    private static volatile boolean active;

    private DataTrees() {
    }

    /** Lazily open the trees layer for this manifest; null when the dataset has none. */
    public static U8OreTileLayer layer(TileManifest manifest) {
        if (!ENABLED || manifest == null) {
            return null;
        }
        if (layerManifest != manifest) {
            synchronized (DataTrees.class) {
                if (layerManifest != manifest) {
                    U8OreTileLayer opened = null;
                    if (Files.isDirectory(manifest.root.resolve("trees"))) {
                        opened = new U8OreTileLayer(manifest, "trees", "trees", 4, manifest.paddedWidth, manifest.paddedDepth);
                        UkGeoMod.LOGGER.info("UKGeo data trees enabled from {} (treesPerCell={})", manifest.root.resolve("trees"), TREES_PER_CELL);
                    } else {
                        UkGeoMod.LOGGER.info("UKGeo data trees off: no trees layer in {}", manifest.root);
                    }
                    yews = opened == null ? null : YewGroves.load(manifest.root.resolve("trees").resolve("yews.json"));
                    cherries = opened == null ? null : CherrySpots.load(manifest.root.resolve("trees").resolve("cherries.json"));
                    highlandZ = highlandZ(manifest);
                    layer = opened;
                    active = opened != null;
                    layerManifest = manifest;
                }
            }
        }
        return layer;
    }

    /** True once a trees layer is loaded: ukgeo's own biomes then stop using CORINE-based vanilla tree features. */
    static boolean replacesBiomeTrees() {
        return active;
    }

    private static double doubleProperty(String name, double fallback) {
        return Double.parseDouble(System.getProperty(name, Double.toString(fallback)));
    }

    /** Minecraft z of {@link #HIGHLAND_NORTHING}; smaller z is further north. */
    static int highlandZ(TileManifest manifest) {
        double span = manifest.bngMaxNorthing - manifest.bngMinNorthing;
        if (Double.isNaN(span) || span <= 0) {
            return Integer.MIN_VALUE;
        }
        return manifest.minecraftMinZ + (int) Math.floor((manifest.bngMaxNorthing - HIGHLAND_NORTHING) / span * manifest.depth);
    }

    static double unitHash(int x, int z, long salt) {
        long v = x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL ^ salt;
        v ^= v >>> 30;
        v *= 0xBF58476D1CE4E5B9L;
        v ^= v >>> 27;
        v *= 0x94D049BB133111EBL;
        v ^= v >>> 31;
        return (v >>> 11) * 0x1.0p-53;
    }

    /** Tree feature for a column, or null for no tree. */
    public static ResourceKey<ConfiguredFeature<?, ?>> treeAt(U8OreTileLayer trees, int x, int z) {
        int value = trees.sampleOrDefault(x, z, 0);
        int density = value & 63;
        if (density == 0) {
            return null;
        }
        double chance = density / 63.0 * TREES_PER_CELL / 16.0;
        if (unitHash(x, z, SALT) >= chance) {
            return null;
        }
        return pick(value >>> 6, unitHash(x, z, SALT ^ 0x7177));
    }

    static ResourceKey<ConfiguredFeature<?, ?>> pick(int type, double r) {
        return switch (type) {
            case CONIFER -> r < 0.7 ? TreeFeatures.SPRUCE : TreeFeatures.PINE;
            case MIXED -> r < 0.4 ? TreeFeatures.OAK : r < 0.6 ? TreeFeatures.BIRCH : r < 0.9 ? TreeFeatures.SPRUCE : TreeFeatures.FANCY_OAK;
            case PARKLAND -> r < 0.55 ? TreeFeatures.FANCY_OAK : r < 0.9 ? TreeFeatures.OAK : TreeFeatures.BIRCH;
            default -> r < 0.6 ? TreeFeatures.OAK : r < 0.85 ? TreeFeatures.BIRCH : TreeFeatures.FANCY_OAK;
        };
    }

    /**
     * Species for a tree at a column, from the layer's type and density and where the column stands.
     *
     * @param yew      0 outside old yew groves, rising to 1 at a yew
     * @param wet      true in fens and wetlands
     * @param northZ   Minecraft z of the Highland line (smaller z is north)
     */
    static ResourceKey<ConfiguredFeature<?, ?>> choose(int type, double density, double yew, boolean wet, int x, int z, int northZ) {
        double s = unitHash(x, z, SPECIES_SALT);
        if (yew > 0) {
            return s < YEW_DARK_OAK_SHARE ? TreeFeatures.DARK_OAK
                : s < YEW_DARK_OAK_SHARE + YEW_PALE_OAK_SHARE ? PALE_OAK : TreeFeatures.ACACIA;
        }
        if (wet) {
            return s < WETLAND_SWAMP_OAK_SHARE ? TreeFeatures.SWAMP_OAK : TreeFeatures.MANGROVE;
        }
        ResourceKey<ConfiguredFeature<?, ?>> base = pick(type, unitHash(x, z, SALT ^ 0x7177));
        if (type == CONIFER && density >= MATURE_CONIFER_DENSITY && s < GIANT_CONIFER_SHARE) {
            double pineShare = z < northZ ? HIGHLAND_GIANT_PINE_SHARE : LOWLAND_GIANT_PINE_SHARE;
            return s / GIANT_CONIFER_SHARE < pineShare ? TreeFeatures.MEGA_PINE : TreeFeatures.MEGA_SPRUCE;
        }
        return base;
    }

    /** Blocks a tree's canopy can reach sideways from its trunk. */
    public static int reach(ResourceKey<ConfiguredFeature<?, ?>> key) {
        if (key == TreeFeatures.MEGA_SPRUCE || key == TreeFeatures.MEGA_PINE || key == TreeFeatures.FANCY_OAK
            || key == TreeFeatures.CHERRY || key == TreeFeatures.MANGROVE || key == TreeFeatures.ACACIA) {
            return 5;
        }
        if (key == TreeFeatures.DARK_OAK || key == PALE_OAK) {
            return 4;
        }
        return 3;
    }

    /**
     * Soil under shallow standing water at or below sea level (fen pools, marsh), or null. Swamp oak and
     * mangrove can root there, because water is replaceable by trees.
     */
    static BlockPos fenFloorAt(WorldGenLevel level, ChunkAccess chunk, int x, int z, int seaLevel) {
        int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x & 15, z & 15);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, top, z);
        if (top > seaLevel || !level.getBlockState(pos.above()).isAir()) {
            return null;
        }
        for (int depth = 0; depth < MAX_ROOTING_WATER; depth++) {
            FluidState fluid = level.getFluidState(pos);
            if (!fluid.is(Fluids.WATER) || !fluid.isSource()) {
                return null;
            }
            pos.move(0, -1, 0);
            if (rootable(level.getBlockState(pos))) {
                return waterBiome(level, pos) ? null : pos.immutable();
            }
        }
        return null;
    }

    /** Pool floors a marsh tree can root in: the trunk placer turns the block under the trunk into dirt. */
    private static boolean rootable(BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(Blocks.GRAVEL) || state.is(Blocks.CLAY);
    }

    /** Sea, estuary and lake biomes: no trees in their shallows, only in fen and marsh water. */
    private static boolean waterBiome(WorldGenLevel level, BlockPos pos) {
        return level.getBiome(pos).is(COASTAL_OCEAN_BIOME) || level.getBiome(pos).is(FRESHWATER_BIOME);
    }

    private static boolean lowlandWetland(WorldGenLevel level, BlockPos pos, int seaLevel) {
        return pos.getY() <= seaLevel + WETLAND_BIOME_MAX_ABOVE_SEA && level.getBiome(pos).is(WETLAND_BIOME);
    }

    /**
     * Ground block for a tree in this column, or null when it is not natural soil with room above
     * (water, paths, buildings and the like are left alone).
     */
    public static BlockPos groundAt(WorldGenLevel level, ChunkAccess chunk, Heightmap.Types heightmap, int x, int z) {
        int y = chunk.getHeight(heightmap, x & 15, z & 15);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, y, z);
        for (int i = 0; i < 3; i++) {
            BlockState state = level.getBlockState(pos);
            if (state.is(BlockTags.DIRT)) {
                BlockState above = level.getBlockState(pos.above());
                return above.getFluidState().isEmpty() && (above.isAir() || above.canBeReplaced()) ? pos.immutable() : null;
            }
            if (!state.getFluidState().isEmpty() || !(state.isAir() || state.canBeReplaced() || state.is(BlockTags.LEAVES))) {
                return null;
            }
            pos.move(0, -1, 0);
        }
        return null;
    }

    public static boolean place(WorldGenLevel level, ChunkGenerator generator, ResourceKey<ConfiguredFeature<?, ?>> key, BlockPos ground) {
        var registry = level.registryAccess().registryOrThrow(Registries.CONFIGURED_FEATURE);
        ConfiguredFeature<?, ?> feature = registry.get(key);
        if (feature == null && key == PALE_OAK) {
            if (PALE_OAK_MISSING_LOGGED.compareAndSet(false, true)) {
                UkGeoMod.LOGGER.warn("UKGeo data trees: no {} feature (VanillaBackport missing?), using dark oak", PALE_OAK.location());
            }
            feature = registry.get(TreeFeatures.DARK_OAK);
        }
        if (feature == null) {
            return false;
        }
        RandomSource random = RandomSource.create(ground.asLong() ^ SALT);
        return feature.place(level, generator, random, ground.above());
    }

    /** Worldgen pass for a fresh chunk (inside applyBiomeDecoration, so neighbours are writable). */
    static void placeWorldgen(WorldGenLevel level, ChunkAccess chunk, ChunkGenerator generator, TileManifest manifest) {
        U8OreTileLayer trees = layer(manifest);
        if (trees == null) {
            return;
        }
        ChunkPos pos = chunk.getPos();
        YewGroves groves = yews;
        int seaLevel = generator.getSeaLevel();
        int northZ = highlandZ;
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int x = pos.getMinBlockX() + lx, z = pos.getMinBlockZ() + lz;
                int value = trees.sampleOrDefault(x, z, 0);
                int type = value >>> 6;
                double density = (value & 63) / 63.0;
                double yew = groves == null ? 0.0 : groves.weight(x, z, YEW_GROVE_RADIUS);
                if (yew > 0) {
                    density = Math.max(density, YEW_GROVE_DENSITY * yew);
                }
                BlockPos fenFloor = null;
                boolean wetBiome = false;
                if (yew == 0 && density < WETLAND_MIN_DENSITY) {
                    // Marshes have few mapped trees: give wetland biome, fen water and fen tussocks at or
                    // below sea level a light scatter.
                    int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, lx, lz);
                    BlockPos topPos = new BlockPos(x, top, z);
                    if (top <= seaLevel) { // fen water and tussocks top out at sea level
                        fenFloor = fenFloorAt(level, chunk, x, z, seaLevel);
                        wetBiome = fenFloor != null || !waterBiome(level, topPos);
                    }
                    wetBiome = wetBiome || lowlandWetland(level, topPos, seaLevel);
                    if (wetBiome) {
                        density = WETLAND_MIN_DENSITY;
                    }
                }
                if (density <= 0 || unitHash(x, z, SALT) >= density * TREES_PER_CELL / 16.0) {
                    continue;
                }
                BlockPos ground = groundAt(level, chunk, Heightmap.Types.WORLD_SURFACE_WG, x, z);
                boolean wet;
                if (ground == null) {
                    ground = fenFloor != null ? fenFloor : fenFloorAt(level, chunk, x, z, seaLevel);
                    if (ground == null) {
                        continue;
                    }
                    wet = true;
                } else {
                    wet = wetBiome || lowlandWetland(level, ground, seaLevel)
                        || (type != PARKLAND && ground.getY() <= seaLevel + WETLAND_MAX_ABOVE_SEA);
                }
                ResourceKey<ConfiguredFeature<?, ?>> key = choose(type, density, yew, wet, x, z, northZ);
                try {
                    place(level, generator, key, ground);
                } catch (RuntimeException ex) {
                    UkGeoMod.LOGGER.debug("UKGeo data tree failed at {}: {}", ground, ex.toString());
                }
            }
        }
        CherrySpots spots = cherries;
        if (spots != null) {
            for (int[] xz : spots.treesIn(pos.getMinBlockX(), pos.getMinBlockZ())) {
                BlockPos ground = cherryGround(level, chunk, xz[0], xz[1]);
                if (ground == null) {
                    continue;
                }
                try {
                    place(level, generator, TreeFeatures.CHERRY, ground);
                } catch (RuntimeException ex) {
                    UkGeoMod.LOGGER.debug("UKGeo cherry tree failed at {}: {}", ground, ex.toString());
                }
            }
        }
    }

    /** Ground for a cherry at or near (x, z), searching outward up to 2 blocks inside the same chunk. */
    private static BlockPos cherryGround(WorldGenLevel level, ChunkAccess chunk, int x, int z) {
        for (int r = 0; r <= 2; r++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int dx = -r; dx <= r; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r || ((x + dx) >> 4) != (x >> 4) || ((z + dz) >> 4) != (z >> 4)) {
                        continue;
                    }
                    BlockPos ground = groundAt(level, chunk, Heightmap.Types.WORLD_SURFACE_WG, x + dx, z + dz);
                    if (ground != null) {
                        return ground;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Cherry blossom spots: each {@code [x, z, radius, trees]} plants {@code trees} cherries spread over a disc of
     * {@code radius} blocks (a sunflower spiral, so they keep apart), at the same spots whichever chunk asks.
     */
    static final class CherrySpots {
        static final int CELL = 64;
        static final long CHERRY_SALT = SALT ^ 0x4348455252L; // "CHERR"
        private static final double GOLDEN_ANGLE = Math.PI * (3 - Math.sqrt(5));
        private final Map<Long, List<int[]>> cells = new HashMap<>();
        final int spots;
        final int trees;

        CherrySpots(List<int[]> points) {
            int total = 0;
            for (int[] p : points) {
                int radius = Math.max(1, Math.min(CELL, p[2]));
                for (int k = 0; k < p[3]; k++) {
                    double turn = unitHash(p[0], p[1], CHERRY_SALT) * 2 * Math.PI;
                    double dist = p[3] == 1 ? 0 : radius * 0.85 * Math.sqrt((k + 0.5) / p[3]);
                    int tx = p[0] + (int) Math.round(dist * Math.cos(turn + k * GOLDEN_ANGLE));
                    int tz = p[1] + (int) Math.round(dist * Math.sin(turn + k * GOLDEN_ANGLE));
                    cells.computeIfAbsent(key(tx >> 4, tz >> 4), c -> new ArrayList<>()).add(new int[] {tx, tz});
                    total++;
                }
            }
            this.spots = points.size();
            this.trees = total;
        }

        private static long key(int cx, int cz) {
            return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
        }

        /** Cherry trunk positions in the chunk whose minimum corner is (minX, minZ). */
        List<int[]> treesIn(int minX, int minZ) {
            return cells.getOrDefault(key(minX >> 4, minZ >> 4), List.of());
        }

        /** Reads {@code cherries.json} ({@code points: [[x, z, radius, trees], ...]}); null when absent or unreadable. */
        static CherrySpots load(Path file) {
            if (!Files.isRegularFile(file)) {
                UkGeoMod.LOGGER.info("UKGeo data trees: no cherry blossom file at {}, so no cherry trees", file);
                return null;
            }
            try (Reader reader = Files.newBufferedReader(file)) {
                JsonArray array = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonArray("points");
                List<int[]> points = new ArrayList<>(array.size());
                for (JsonElement e : array) {
                    JsonArray p = e.getAsJsonArray();
                    points.add(new int[] {p.get(0).getAsInt(), p.get(1).getAsInt(), p.get(2).getAsInt(), p.get(3).getAsInt()});
                }
                CherrySpots spots = new CherrySpots(points);
                UkGeoMod.LOGGER.info("UKGeo data trees: {} cherry blossom trees at {} spots (Sakura Cherry Tree Project, OpenStreetMap)", spots.trees, spots.spots);
                return spots;
            } catch (IOException | RuntimeException ex) {
                UkGeoMod.LOGGER.warn("UKGeo data trees: could not read cherry blossom spots {}: {}", file, ex.toString());
                return null;
            }
        }
    }

    /** Old yew points on a coarse grid, for "how close is the nearest yew" at every column. */
    static final class YewGroves {
        static final int CELL = 64;
        private final Map<Long, int[]> cells;
        final int count;

        YewGroves(List<int[]> points) {
            Map<Long, List<int[]>> grouped = new HashMap<>();
            for (int[] p : points) {
                grouped.computeIfAbsent(key(Math.floorDiv(p[0], CELL), Math.floorDiv(p[1], CELL)), k -> new ArrayList<>()).add(p);
            }
            Map<Long, int[]> packed = new HashMap<>(grouped.size() * 2);
            grouped.forEach((k, list) -> {
                int[] xz = new int[list.size() * 2];
                for (int i = 0; i < list.size(); i++) {
                    xz[i * 2] = list.get(i)[0];
                    xz[i * 2 + 1] = list.get(i)[1];
                }
                packed.put(k, xz);
            });
            this.cells = packed;
            this.count = points.size();
        }

        private static long key(int cx, int cz) {
            return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
        }

        /** 1 at a yew, falling linearly to 0 at {@code radius} blocks (at most {@link #CELL}). */
        double weight(int x, int z, int radius) {
            int cx = Math.floorDiv(x, CELL), cz = Math.floorDiv(z, CELL);
            long r2 = (long) radius * radius;
            long best = Long.MAX_VALUE;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int[] xz = cells.get(key(cx + dx, cz + dz));
                    if (xz == null) {
                        continue;
                    }
                    for (int i = 0; i < xz.length; i += 2) {
                        long ddx = x - xz[i], ddz = z - xz[i + 1];
                        best = Math.min(best, ddx * ddx + ddz * ddz);
                    }
                }
            }
            return best > r2 ? 0.0 : 1.0 - Math.sqrt(best) / radius;
        }

        /** Reads {@code yews.json} ({@code points: [[x, z, ancient], ...]}); null when absent or unreadable. */
        static YewGroves load(Path file) {
            if (!Files.isRegularFile(file)) {
                UkGeoMod.LOGGER.info("UKGeo data trees: no old yew file at {}", file);
                return null;
            }
            try (Reader reader = Files.newBufferedReader(file)) {
                JsonArray array = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonArray("points");
                List<int[]> points = new ArrayList<>(array.size());
                for (JsonElement e : array) {
                    JsonArray p = e.getAsJsonArray();
                    points.add(new int[] {p.get(0).getAsInt(), p.get(1).getAsInt()});
                }
                UkGeoMod.LOGGER.info("UKGeo data trees: {} old yews from the Ancient Tree Inventory (Data reproduced with the permission of The Woodland Trust.)", points.size());
                return new YewGroves(points);
            } catch (IOException | RuntimeException ex) {
                UkGeoMod.LOGGER.warn("UKGeo data trees: could not read old yews {}: {}", file, ex.toString());
                return null;
            }
        }
    }
}
