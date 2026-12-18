package com.ukgeo.worldgen;

import java.nio.file.Files;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.features.TreeFeatures;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;

/**
 * Trees from the {@code trees} data layer (NFI woodland + OSM + CORINE fallback, built by ukgeo-tools
 * {@code trees.py}). Each layer cell is {@code type << 6 | density(0..63)}. Every block column draws a
 * deterministic chance {@code density * TREES_PER_CELL / 16}, so the same column always gets the same tree,
 * whether the chunk is generated fresh or planted later by the one-off ukgeo-treebackfill add-on.
 */
public final class DataTrees {
    public static final boolean ENABLED = !Boolean.getBoolean("ukgeo.disableDataTrees");
    /** Expected trees per 4x4-block cell at full canopy. 0.8 → ~13 trees per chunk in dense woodland. */
    public static final double TREES_PER_CELL = Double.parseDouble(System.getProperty("ukgeo.dataTreesPerCell", "0.8"));
    static final int BROADLEAF = 0, CONIFER = 1, MIXED = 2, PARKLAND = 3;
    private static final long SALT = 0x5452454553L; // "TREES"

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

    /** Blocks a tree's canopy can reach sideways from its trunk. */
    public static int reach(ResourceKey<ConfiguredFeature<?, ?>> key) {
        return key == TreeFeatures.FANCY_OAK ? 5 : 3;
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
        ConfiguredFeature<?, ?> feature = level.registryAccess().registryOrThrow(Registries.CONFIGURED_FEATURE).get(key);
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
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int x = pos.getMinBlockX() + lx, z = pos.getMinBlockZ() + lz;
                ResourceKey<ConfiguredFeature<?, ?>> key = treeAt(trees, x, z);
                if (key == null) {
                    continue;
                }
                BlockPos ground = groundAt(level, chunk, Heightmap.Types.WORLD_SURFACE_WG, x, z);
                if (ground != null) {
                    try {
                        place(level, generator, key, ground);
                    } catch (RuntimeException ex) {
                        UkGeoMod.LOGGER.debug("UKGeo data tree failed at {}: {}", ground, ex.toString());
                    }
                }
            }
        }
    }
}
