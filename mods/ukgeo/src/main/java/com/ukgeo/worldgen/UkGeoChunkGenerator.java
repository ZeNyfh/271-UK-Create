package com.ukgeo.worldgen;

import net.minecraft.util.Mth;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.ukgeo.worldgen.geo.UkGeoReference;
import net.minecraft.CrashReport;
import net.minecraft.ReportedException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.placement.VegetationPlacements;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.material.Fluids;

public final class UkGeoChunkGenerator extends ChunkGenerator {
    private static final int OIL_SCORE_THRESHOLD = 64;
    private static final int OIL_DEPOSIT_MIN_MILLIBUCKETS = 4_250_000;
    private static final int OIL_DEPOSIT_MAX_MILLIBUCKETS = 9_500_000;
    private static final int[] OIL_SAMPLE_OFFSETS = {4, 8, 12};
    private static final ResourceLocation FARMERS_DELIGHT_RICE_ID = ResourceLocation.parse("farmersdelight:rice");
    private static final boolean DEBUG_WATER_PLAN = Boolean.getBoolean("ukgeo.debugWaterPlan");
    private static final boolean DEBUG_GEN_TIMINGS = Boolean.getBoolean("ukgeo.debugGenTimings");
    private static final boolean SLOW_FILL_BREAKDOWN = !Boolean.getBoolean("ukgeo.disableSlowFillBreakdown");
    private static final boolean CLEAN_PLANNED_DELEGATE_FLUIDS = Boolean.getBoolean("ukgeo.cleanPlannedDelegateFluids");
    private static final boolean SCHEDULE_FULL_WATER_COLUMNS = Boolean.getBoolean("ukgeo.scheduleFullWaterColumns");
    private static final boolean ENABLE_CREATE_DIESEL_OIL_INTEGRATION = !Boolean.getBoolean("ukgeo.disableCreateDieselOilIntegration");
    private static final boolean DEBUG_OIL_GEN = Boolean.getBoolean("ukgeo.debugOilGen");
    private static final boolean DEBUG_CAVES = Boolean.getBoolean("ukgeo.debugCaves");
    private static final boolean DEBUG_ORE_HEIGHTS = Boolean.getBoolean("ukgeo.debugOreHeights");
    public enum NoiseCaveMode {
        VANILLA,
        LEGACY,
        BOTH,
        OFF;

        public static NoiseCaveMode resolve(String rawProperty, boolean disableNoiseCavesFlag, NoiseCaveMode defaultWhenUnset) {
            if (rawProperty != null && !rawProperty.isBlank()) {
                return switch (rawProperty.trim().toLowerCase(Locale.ROOT)) {
                    case "vanilla" -> VANILLA;
                    case "legacy" -> LEGACY;
                    case "both" -> BOTH;
                    case "off", "none", "false", "disabled" -> OFF;
                    default -> throw new IllegalArgumentException(
                        "Unknown -Dukgeo.noiseCaveMode='" + rawProperty + "' (expected vanilla, legacy, both, or off)"
                    );
                };
            }
            return disableNoiseCavesFlag ? OFF : defaultWhenUnset;
        }
    }

    private static final boolean ENABLE_NOISE_CAVES = !Boolean.getBoolean("ukgeo.disableNoiseCaves");
    private static final NoiseCaveMode DEFAULT_NOISE_CAVE_MODE = NoiseCaveMode.resolve(
        System.getProperty("ukgeo.noiseCaveMode"),
        !ENABLE_NOISE_CAVES,
        NoiseCaveMode.VANILLA
    );
    private static final boolean PRESERVE_DELEGATE_NOISE_CAVES = Boolean.getBoolean("ukgeo.preserveDelegateNoiseCaves");
    private static final boolean ENABLE_VANILLA_CARVERS = !Boolean.getBoolean("ukgeo.disableVanillaCarvers");
    private static final int UNDERGROUND_BIOME_MAX_Y = Integer.getInteger("ukgeo.undergroundBiomeMaxY", 48);
    private static final int LUSH_CAVES_MAX_Y = Integer.getInteger("ukgeo.lushCavesMaxY", 40);
    private static final int DEEP_DARK_MAX_Y = Integer.getInteger("ukgeo.deepDarkMaxY", 8);
    private static final int MOUNTAIN_BIOME_SOURCE_HEIGHT_DECIMETRES = Integer.getInteger("ukgeo.mountainBiomeSourceHeightDecimetres", 4_200);
    private static final boolean ENABLE_DEEP_CARVERS = Boolean.getBoolean("ukgeo.enableUkGeoDeepCaves");
    private static final boolean REQUEST_BIOME_FEATURE_DECORATION = Boolean.getBoolean("ukgeo.enableBiomeFeatureDecoration");
    private static final boolean ENABLE_BIOME_FEATURE_DECORATION = REQUEST_BIOME_FEATURE_DECORATION
        && !Boolean.getBoolean("ukgeo.disableBiomeFeatureDecoration");
    private static final boolean DEBUG_BIOME_DECORATION = Boolean.getBoolean("ukgeo.debugBiomeDecoration");
    private static final boolean DEBUG_STRUCTURE_CLEANUP = Boolean.getBoolean("ukgeo.debugStructureCleanup");
    private static final boolean DEBUG_FULL_TIMING_SPAM = Boolean.getBoolean("ukgeo.debugTimingSpam");
    private static final boolean DEBUG_PERF_SUMMARY = Boolean.getBoolean("ukgeo.debugPerfSummary");
    private static final boolean FAST_BASE_HEIGHT_QUERIES = !Boolean.getBoolean("ukgeo.disableFastBaseHeightQueries");
    private static final boolean DEBUG_BASE_HEIGHT_QUERIES = Boolean.getBoolean("ukgeo.debugBaseHeightQueries");
    private static final boolean INLINE_CHUNK_PLANNING = Boolean.getBoolean("ukgeo.inlineChunkPlanning");
    private static final boolean ASYNC_CHUNK_PLANNING_FLAG = Boolean.getBoolean("ukgeo.asyncChunkPlanning");
    /** Dedicated plan pool when async is on and inline escape hatch is off — never nest on Worker-Main. */
    private static final boolean USE_ASYNC_CHUNK_PLANNING = ASYNC_CHUNK_PLANNING_FLAG && !INLINE_CHUNK_PLANNING;
    private static final boolean USE_DEDICATED_PLAN_POOL = Boolean.getBoolean("ukgeo.useDedicatedPlanPool");
    private static final int PLAN_THREADS = resolvePlanThreads();
    private static final ExecutorService CHUNK_PLAN_EXECUTOR = createChunkPlanExecutor();
    private static final long[] EMPTY_PLAYER_CHUNK_KEYS = new long[0];
    private static volatile long[] playerChunkKeys = EMPTY_PLAYER_CHUNK_KEYS;
    private static final long SLOW_FILL_FROM_NOISE_WARN_MS = Long.getLong("ukgeo.slowFillFromNoiseWarnMs", 500L);
    private static final long SLOW_APPLY_BIOME_DECORATION_WARN_MS = Long.getLong("ukgeo.slowApplyBiomeDecorationWarnMs", 500L);
    private static final long SLOW_BIOME_DECORATION_WARN_MS = Long.getLong("ukgeo.slowBiomeDecorationWarnMs", 1_000L);
    private static final long SLOW_BASE_HEIGHT_QUERY_WARN_MS = Long.getLong("ukgeo.slowBaseHeightQueryWarnMs", 50L);
    private static final long FULL_BIOME_DECORATION_AUTO_DISABLE_MS = Long.getLong("ukgeo.fullBiomeDecorationAutoDisableMs", 3_000L);
    private static final boolean ENABLE_SAFE_MODDED_PLANTS = !Boolean.getBoolean("ukgeo.disableSafeModdedPlants");
    private static final boolean ENABLE_ANCIENT_CITY_AIR_CLEANUP = !Boolean.getBoolean("ukgeo.disableAncientCityAirCleanup");
    private static final int ANCIENT_CITY_AIR_CLEANUP_MIN_Y = Integer.getInteger("ukgeo.ancientCityAirCleanupMinY", -80);
    private static final int ANCIENT_CITY_AIR_CLEANUP_MAX_Y = Integer.getInteger("ukgeo.ancientCityAirCleanupMaxY", 96);
    private static final int MAX_PENDING_CHUNK_PLANS = Integer.getInteger("ukgeo.maxPendingChunkPlans", 4096);
    private static final int MAX_BASE_COLUMN_CACHE = Integer.getInteger("ukgeo.maxBaseColumnCache", 8192);
    private static final int MAX_TREE_FEATURE_CACHE = Integer.getInteger("ukgeo.maxTreeFeatureCache", 4096);
    private static final int PERF_LOG_INTERVAL_CHUNKS = Integer.getInteger("ukgeo.perfLogIntervalChunks", 200);
    private static final int DEBUG_WATER_X = Integer.getInteger("ukgeo.debugWaterX", 30);
    private static final int DEBUG_WATER_Z = Integer.getInteger("ukgeo.debugWaterZ", 72);
    private static final int DEBUG_WATER_Y = Integer.getInteger("ukgeo.debugWaterY", 67);
    private static final int DEBUG_WATER_RADIUS = Integer.getInteger("ukgeo.debugWaterRadius", 8);
    public static final int VEGETATION_BROADLEAF_WOODLAND = 1;
    public static final int VEGETATION_CONIFER_WOODLAND = 2;
    public static final int VEGETATION_ARABLE = 3;
    public static final int VEGETATION_IMPROVED_GRASSLAND = 4;
    public static final int VEGETATION_NEUTRAL_GRASSLAND = 5;
    public static final int VEGETATION_CALCAREOUS_GRASSLAND = 6;
    public static final int VEGETATION_ACID_GRASSLAND = 7;
    public static final int VEGETATION_WETLAND = 8;
    public static final int VEGETATION_HEATH = 9;
    public static final int VEGETATION_FRESHWATER = 10;
    public static final int VEGETATION_URBAN = 11;
    public static final int VEGETATION_ROCKY = 12;
    private static final int LAKE_EDGE_SEARCH_RADIUS = Integer.getInteger("ukgeo.lakeEdgeSearchRadius", 24);
    private static final int LAKE_BANK_BLEND_RADIUS = 8;
    /** River corridor → lake mouth waterY/depth blend radius (blocks). */
    private static final int RIVER_LAKE_BLEND_RADIUS = 32;
    private static final int LAKE_ARTIFACT_SCAN_RADIUS = 24;
    private static final int LAKE_ARTIFACT_MAX_COMPONENT = 1024;
    private static final double LAKE_ARTIFACT_CORRIDOR_OVERLAP = 0.70;
    private static final int LAKE_ARTIFACT_PREFILTER_RADIUS = Math.max(0, Integer.getInteger("ukgeo.lakeArtifactPrefilterRadius", 4));
    private static final int WATERBED_PROTECTION_DEPTH = 6;
    private static final boolean ENABLE_RIVER_SEARCH_INDEX = Boolean.getBoolean("ukgeo.enableRiverSearchIndex");
    /** Extra blocks beyond channel for dry-bank conform; must match {@link RiverBankFit#BANK_CARVE_REACH}. */
    private static final int RIVER_SHELF_REMOVAL_EXTRA_WIDTH = Integer.getInteger(
        "ukgeo.riverShelfRemovalExtraWidth",
        (int) Math.round(RiverBankFit.BANK_CARVE_REACH)
    );
    /** Minimum half-width (blocks from centerline). Order-1 brooks may be 1 block half-width. */
    private static final int MIN_RIVER_CHANNEL_HALF_WIDTH = Integer.getInteger("ukgeo.minRiverChannelHalfWidth", 1);
    /** Half-width up to which water beside a small mapped river belongs to that river, not to a larger one it joins. */
    private static final int SMALL_RIVER_HALF_WIDTH = 9;
    private static final int SMALL_RIVER_ORDER = 3;
    private static final int MAX_RIVER_SURFACE_STEP = 1;
    private static final int RIVER_REACH_SMOOTHING_RADIUS = 8;
    private static final int RIVER_BANK_STRIP_EXTRA = 3;
    private static final int RIVER_BANK_WIDE_EXTRA = 12;
    private static final double ALLOW_STEEP_RAPIDS_ONLY_ABOVE_SLOPE = 1.8;
    private static final int WATER_EDGE_SMOOTHING_RADIUS = 16;
    private static final int WATER_EDGE_SAMPLE_STEP = 4;
    private static final int SHALLOW_WATER_DEPTH = 2;
    /** Highland river cells at most this far below the DEM are a cascade drop and stay wet; deeper is a mismatched corridor. */
    private static final int MAX_CASCADE_DROP = 24;
    private static final int OCEAN_DEEP_FLOOR_DEPTH = Integer.getInteger("ukgeo.oceanDeepFloorDepth", 100);
    // Longer shelf radius is safe: island-component filter skips small landmasses as ocean-floor seeds.
    static final int OCEAN_FLOOR_SLOPE_RADIUS = Integer.getInteger("ukgeo.oceanFloorSlopeRadius", 48);
    private static final int OCEAN_FLOOR_SLOPE_SAMPLE_STEP = Integer.getInteger("ukgeo.oceanFloorSlopeSampleStep", 8);
    private static final double OCEAN_FLOOR_SLOPE_CURVE = Double.parseDouble(System.getProperty("ukgeo.oceanFloorSlopeCurve", "1.1"));
    private static final double BACKGROUND_ORE_ATTEMPT_MULTIPLIER = 0.1;
    private static final double ORE_AREA_ATTEMPT_MULTIPLIER = 3.0;
    // Cross-chunk worm veins (vanilla-like ellipsoid slices). Tuned for look first; step/length keep cost bounded.
    private static final int MAX_ORE_VEIN_ATTEMPTS_PER_CHUNK = Integer.getInteger("ukgeo.maxOreVeinAttemptsPerChunk", 6);
    private static final int MAX_MINERAL_VEIN_ATTEMPTS_PER_CHUNK = Integer.getInteger("ukgeo.maxMineralVeinAttemptsPerChunk", 8);
    private static final int ORE_VEIN_ORIGIN_RADIUS = Math.max(1, Integer.getInteger("ukgeo.oreVeinOriginRadius", 3));
    private static final int MINERAL_VEIN_ORIGIN_RADIUS = Math.max(1, Integer.getInteger("ukgeo.mineralVeinOriginRadius", 6));
    private static final double MINERAL_VEIN_SIZE_MULTIPLIER = Double.parseDouble(System.getProperty("ukgeo.mineralVeinSizeMultiplier", "8.0"));
    private static final double MINERAL_VEIN_LENGTH_MULTIPLIER = Double.parseDouble(System.getProperty("ukgeo.mineralVeinLengthMultiplier", "3.4"));
    private static final double MINERAL_VEIN_RADIUS_MULTIPLIER = Double.parseDouble(System.getProperty("ukgeo.mineralVeinRadiusMultiplier", "1.15"));
    private static final int MINERAL_VEIN_MIN_BLOCKS = Integer.getInteger("ukgeo.mineralVeinMinBlocks", 96);
    private static final int MINERAL_VEIN_MAX_BLOCKS = Integer.getInteger("ukgeo.mineralVeinMaxBlocks", 420);
    private static final int MAX_ORE_VEIN_LENGTH = 40;
    private static final int MAX_MINERAL_VEIN_LENGTH = 72;
    private static final double ORE_VEIN_STEP = 0.95;
    private static final double MINERAL_VEIN_STEP = 1.55;
    private static final double ORE_VEIN_BRANCH_STEP = 1.25;
    private static final int MAX_ORE_VEIN_PLAN_CACHE = Integer.getInteger("ukgeo.maxOreVeinPlanCache", 131072);
    private static final int MAX_ORE_SLICE_BAG_CACHE = Integer.getInteger("ukgeo.maxOreSliceBagCache", 131072);
    /** 8×8-chunk regions map ore → origins whose SliceBag AABB overlaps the region (safer than dense voxel bags). */
    private static final boolean ENABLE_ORE_REGION_INDEX = !Boolean.getBoolean("ukgeo.disableOreRegionIndex");
    private static final int ORE_REGION_CHUNK_SIZE = Math.max(2, Integer.getInteger("ukgeo.oreRegionChunkSize", 8));
    // FIFO recent empties — keep across watchdog clears; bump further / sharded LRU if CSV still storms.
    private static final int MAX_ORE_EMPTY_ORIGIN_CACHE = Integer.getInteger("ukgeo.maxOreEmptyOriginCache", 262144);
    private static final int MAX_ORE_REGION_INDEX_ENTRIES = Integer.getInteger("ukgeo.maxOreRegionIndexEntries", 65536);
    private static final VeinPlan[] NO_ORE_VEIN_PLANS = new VeinPlan[0];
    private static final OreSliceBag EMPTY_ORE_SLICE_BAG = new OreSliceBag(
        new double[0], new double[0], new double[0],
        new double[0], new double[0], new long[0],
        0, -1, 0, -1, 0
    );
    private static final BoundedCache<OriginOreKey, VeinPlan[]> ORE_VEIN_PLAN_CACHE = new BoundedCache<>(MAX_ORE_VEIN_PLAN_CACHE);
    /** Terrain-independent vein slice centers per origin+ore — walk path once, expand ellipses only for target chunk. */
    private static final BoundedCache<OriginOreKey, OreSliceBag> ORE_SLICE_BAG_CACHE = new BoundedCache<>(MAX_ORE_SLICE_BAG_CACHE);
    /**
     * Recent empty origins (FIFO-bounded). Soft-cap-without-eviction previously stopped remembering
     * once full, which forced rebuild storms as CSV pregen walked new terrain (veinPlanHitRate ~0%).
     */
    private static final BoundedCache<Long, Boolean> ORE_EMPTY_ORIGINS = new BoundedCache<>(MAX_ORE_EMPTY_ORIGIN_CACHE);
    private static final ConcurrentHashMap<String, Integer> ORE_EMPTY_ORIGIN_NAME_IDS = new ConcurrentHashMap<>();
    private static final AtomicInteger ORE_EMPTY_ORIGIN_NEXT_ID = new AtomicInteger();
    /** regionRx/Rz + oreName → packed origin chunk coords that can affect that region. */
    private static final ConcurrentHashMap<OreRegionKey, OriginChunkList> ORE_REGION_INDEX = new ConcurrentHashMap<>();
    private static final int SNOW_ICE_MIN_Y = 501;
    private static final int VANILLA_MIN_Y = -64;
    private static final int VANILLA_MAX_Y = 320;
    private static final int NOISE_CAVE_DEFAULT_MAX_Y = 96;
    private static final int NOISE_CAVE_BOTTOM_MARGIN = Integer.getInteger("ukgeo.noiseCaveBottomMargin", 1);
    private static final int NOISE_CAVE_MIN_Y = Integer.getInteger("ukgeo.noiseCaveMinY", Integer.MIN_VALUE);
    private static final int NOISE_CAVE_MAX_Y = Integer.getInteger("ukgeo.noiseCaveMaxY", NOISE_CAVE_DEFAULT_MAX_Y);
    private static final int NOISE_CAVE_LAVA_LEVEL = Integer.getInteger("ukgeo.noiseCaveLavaLevel", -120);
    private static final int NOISE_CAVE_AQUIFER_MAX_Y = Integer.getInteger("ukgeo.noiseCaveAquiferMaxY", 24);
    private static final int NOISE_CAVE_MAX_BLOCK_EDITS_PER_CHUNK = Integer.getInteger("ukgeo.noiseCaveMaxBlockEditsPerChunk", 5_500);
    private static final int NOISE_CAVE_CELL_SIZE_XZ = Math.max(2, Integer.getInteger("ukgeo.noiseCaveCellSizeXZ", 6));
    private static final int NOISE_CAVE_CELL_SIZE_Y = Math.max(2, Integer.getInteger("ukgeo.noiseCaveCellSizeY", 6));
    private static final double[] NOISE_CAVE_TY_LUT = buildSmoothstepFractionLut(NOISE_CAVE_CELL_SIZE_Y);
    private static final int NOISE_CAVE_MIN_ROOF_THICKNESS = Math.max(0, Integer.getInteger("ukgeo.noiseCaveMinRoofThickness", 8));
    private static final int NOISE_CAVE_EDGE_SMOOTHING_PASSES = Math.max(0, Integer.getInteger("ukgeo.noiseCaveEdgeSmoothingPasses", 1));
    private static final int NOISE_CAVE_MAX_SMOOTHING_EDITS_PER_CHUNK = Math.max(0, Integer.getInteger("ukgeo.noiseCaveMaxSmoothingEditsPerChunk", 384));
    private static final boolean SEAL_NOISE_CAVE_AQUIFERS = !Boolean.getBoolean("ukgeo.disableNoiseCaveAquiferSeals");
    private static final int NOISE_CAVE_AQUIFER_SEAL_PASSES = Math.max(0, Integer.getInteger("ukgeo.noiseCaveAquiferSealPasses", 1));
    private static final int NOISE_CAVE_MAX_AQUIFER_SEAL_EDITS_PER_CHUNK = Math.max(0, Integer.getInteger("ukgeo.noiseCaveMaxAquiferSealEditsPerChunk", 1536));
    private static final int NOISE_CAVE_DENSITY_BINS = 256;
    private static final double NOISE_CAVE_DENSITY_BIN_MAX = Double.parseDouble(System.getProperty("ukgeo.noiseCaveDensityBinMax", "1.0"));
    private static final boolean ENABLE_NOISE_CAVE_LAVA = !Boolean.getBoolean("ukgeo.disableNoiseCaveLava");
    private static final int MAX_CAVE_FLUID_TICKS_PER_CHUNK = Integer.getInteger("ukgeo.maxCaveFluidTicksPerChunk", 2_048);
    private static final boolean ENABLE_CAVE_FLUID_TICKS = !Boolean.getBoolean("ukgeo.disableCaveFluidTicks");
    private static final double NOISE_CAVE_CHEESE_THRESHOLD = Double.parseDouble(System.getProperty("ukgeo.noiseCaveCheeseThreshold", "0.48"));
    private static final double NOISE_CAVE_SPAGHETTI_THICKNESS = Double.parseDouble(System.getProperty("ukgeo.noiseCaveSpaghettiThickness", "0.085"));
    private static final double NOISE_CAVE_NOODLE_THICKNESS = Double.parseDouble(System.getProperty("ukgeo.noiseCaveNoodleThickness", "0.043"));
    private static final double NOISE_CAVE_CHEESE_EARLY_OUT = Double.parseDouble(System.getProperty("ukgeo.noiseCaveCheeseEarlyOut", "0.22"));
    private static final double NOISE_CAVE_SPAGHETTI_EARLY_OUT = Double.parseDouble(System.getProperty("ukgeo.noiseCaveSpaghettiEarlyOut", "0.12"));
    private static final int DEFAULT_EFFECTIVE_ORE_TERRAIN_MAX_Y = Integer.getInteger("ukgeo.effectiveOreTerrainMaxY", 280);
    private static final int DEEP_CAVE_MIN_Y = Integer.getInteger("ukgeo.deepCaveMinY", -120);
    private static final int DEEP_CAVE_MAX_Y = Integer.getInteger("ukgeo.deepCaveMaxY", 72);
    private static final int DEEP_CAVE_BOTTOM_MARGIN = Integer.getInteger("ukgeo.deepCaveBottomMargin", 8);
    private static final int DEEP_CAVE_ORIGIN_CHUNK_RADIUS = Integer.getInteger("ukgeo.deepCaveOriginChunkRadius", 1);
    private static final int DEEP_CAVERN_ORIGIN_CHUNK_RADIUS = Integer.getInteger("ukgeo.deepCavernOriginChunkRadius", 1);
    private static final double DEEP_CAVE_TUNNEL_CHANCE = Double.parseDouble(System.getProperty("ukgeo.deepCaveTunnelChance", "0.22"));
    private static final double DEEP_CAVERN_CHANCE = Double.parseDouble(System.getProperty("ukgeo.deepCavernChance", "0.06"));
    private static final double UNDERGROUND_LAKE_CHANCE = Double.parseDouble(System.getProperty("ukgeo.undergroundLakeChance", "0.03"));
    private static final int DEEP_CAVE_MAX_ELLIPSOIDS_PER_CHUNK = Integer.getInteger("ukgeo.deepCaveMaxEllipsoidsPerChunk", 72);
    private static final int DEEP_CAVE_MAX_BLOCK_EDITS_PER_CHUNK = Integer.getInteger("ukgeo.deepCaveMaxBlockEditsPerChunk", 12_000);
    private static final int UNDERGROUND_LAKE_MIN_Y = Integer.getInteger("ukgeo.undergroundLakeMinY", -64);
    private static final int UNDERGROUND_LAKE_MAX_Y = Integer.getInteger("ukgeo.undergroundLakeMaxY", 24);
    private static final int MAX_DEBUG_CARVER_BIOME_LOGS = 16;
    private static final double FLORA_DENSITY_MULTIPLIER = 0.72D;
    private static final double FLORA_CLUSTER_THRESHOLD = 0.40D;
    private static final double FLORA_CLUSTER_FILL_MULTIPLIER = 0.86D;
    private static final double FLOWER_CHANCE_MULTIPLIER = 1.05D;
    private static final double TALL_FLORA_CHANCE_MULTIPLIER = 0.92D;
    private static final double FERN_CHANCE_MULTIPLIER = 0.82D;
    private static final double AMBIENT_FLORA_CHANCE = 0.050D;
    private static final double AMBIENT_TALL_GRASS_CHANCE = 0.22D;
    private static final double AMBIENT_FLOWER_CHANCE = 0.11D;
    private static final double AMBIENT_FERN_CHANCE = 0.10D;
    private static final int OCEAN_MONUMENT_MIN_LAND_DISTANCE_BLOCKS = Integer.getInteger("ukgeo.oceanMonumentMinLandDistanceBlocks", 384);
    private static final int VILLAGE_MOUNTAIN_AVG_HEIGHT_ABOVE_SEA = 38;
    private static final int VILLAGE_MOUNTAIN_RELIEF = 22;
    private static final int LUSH_CAVE_SURFACE_MARKER_TRIES = Integer.getInteger("ukgeo.lushCaveSurfaceMarkerTries", 10);
    private static final double LUSH_CAVE_MARKER_CHUNK_CHANCE = Double.parseDouble(System.getProperty("ukgeo.lushCaveMarkerChunkChance", "0.08"));
    private static final double LUSH_CAVE_MARKER_NOISE_THRESHOLD = Double.parseDouble(System.getProperty("ukgeo.lushCavesNoiseThreshold", "0.68"));
    private static final boolean ENABLE_LUSH_CAVE_DECORATION = !Boolean.getBoolean("ukgeo.disableLushCaveDecoration");
    private static final boolean ENABLE_SULFUR_CAVE_DECORATION = !Boolean.getBoolean("ukgeo.disableSulfurCaveDecoration");
    // Default 0 = never auto-disable (pregen must match play). Opt-in threshold via -Dukgeo.sulfurCaveAutoDisableMs.
    private static final long SULFUR_CAVE_AUTO_DISABLE_MS = Long.getLong("ukgeo.sulfurCaveAutoDisableMs", 0L);
    private static final AtomicBoolean SULFUR_CAVE_RUNTIME_DISABLED = new AtomicBoolean();
    private static final int LUSH_CAVE_MAX_BLOCK_EDITS_PER_CHUNK = Integer.getInteger("ukgeo.lushCaveMaxBlockEditsPerChunk", 1600);
    private static final int LUSH_CAVE_MAX_AXOLOTLS_PER_CHUNK = Integer.getInteger("ukgeo.lushCaveMaxAxolotlsPerChunk", 2);
    private static final ResourceKey<PlacedFeature> PALE_GARDEN_VEGETATION = ResourceKey.create(
        Registries.PLACED_FEATURE, ResourceLocation.withDefaultNamespace("pale_garden_vegetation"));
    private static final ResourceKey<PlacedFeature> TREES_DAPPLED_FOREST = ResourceKey.create(
        Registries.PLACED_FEATURE, ResourceLocation.withDefaultNamespace("trees_dappled_forest"));
    private static final ResourceKey<PlacedFeature> PALE_MOSS_PATCH = ResourceKey.create(
        Registries.PLACED_FEATURE, ResourceLocation.withDefaultNamespace("pale_moss_patch"));
    private static final ResourceKey<PlacedFeature> ROOTED_SULFUR_SPRING = ResourceKey.create(
        Registries.PLACED_FEATURE, ResourceLocation.fromNamespaceAndPath("ukgeo", "rooted_sulfur_spring"));
    private static final ResourceKey<PlacedFeature> SULFUR_SPIKE_CLUSTER = ResourceKey.create(
        Registries.PLACED_FEATURE, ResourceLocation.fromNamespaceAndPath("ukgeo", "sulfur_spike_cluster"));
    private static final ResourceKey<PlacedFeature> SULFUR_SPIKE = ResourceKey.create(
        Registries.PLACED_FEATURE, ResourceLocation.fromNamespaceAndPath("ukgeo", "sulfur_spike"));
    private static final ResourceKey<PlacedFeature> SULFUR_POOL = ResourceKey.create(
        Registries.PLACED_FEATURE, ResourceLocation.fromNamespaceAndPath("ukgeo", "sulfur_pool"));
    /** Throttled ukgeo placed_feature copies (no biome filter); chunk already gated by sulfur_caves. */
    private static final List<ResourceKey<PlacedFeature>> SULFUR_CAVE_FEATURES = List.of(
        ROOTED_SULFUR_SPRING,
        SULFUR_SPIKE_CLUSTER,
        SULFUR_SPIKE,
        SULFUR_POOL
    );
    private static final boolean DEBUG_FLORA_TIMINGS = Boolean.getBoolean("ukgeo.debugFloraTimings");
    private static final boolean DEBUG_ORE_PLACEMENT = Boolean.getBoolean("ukgeo.debugOrePlacement");
    private static final boolean DEBUG_HEIGHT_BOUNDS = Boolean.getBoolean("ukgeo.debugHeightBounds");
    private static final int MAX_DEBUG_HEIGHT_BOUNDS_LOGS = 32;
    private static volatile boolean caveModeLogged;
    private static final AtomicInteger debugHeightBoundsLogs = new AtomicInteger();
    private static final Set<String> debuggedOreHeights = ConcurrentHashMap.newKeySet();
    private static final Set<String> debuggedCarverBiomes = ConcurrentHashMap.newKeySet();
    static final class WaterPlanStatsScope {
        private static final ThreadLocal<ChunkLifecycleMetrics.WaterPlanStats> CURRENT = new ThreadLocal<>();

        private WaterPlanStatsScope() {
        }

        static void set(ChunkLifecycleMetrics.WaterPlanStats stats) {
            if (stats == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(stats);
            }
        }

        static ChunkLifecycleMetrics.WaterPlanStats current() {
            return CURRENT.get();
        }

        static void clear() {
            CURRENT.remove();
        }
    }

    private enum RiverLookupCaller {
        COMPUTE_RIVER,
        ARTIFACT,
        DEBUG_OR_SAMPLE
    }

    private enum LakeLookupCaller {
        RIVER_MOUTH,
        LAKE_BANK,
        OTHER
    }

    private static final java.util.concurrent.ConcurrentHashMap<Integer, int[]> ASCENDING_DISK_OFFSETS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<Integer, int[]> ASCENDING_NONZERO_DISK_OFFSETS = new java.util.concurrent.ConcurrentHashMap<>();

    private static int[] ascendingDiskOffsets(int radius, boolean includeCenter) {
        var map = includeCenter ? ASCENDING_DISK_OFFSETS : ASCENDING_NONZERO_DISK_OFFSETS;
        return map.computeIfAbsent(radius, r -> {
            if (r < 0) {
                return new int[0];
            }
            int r2 = r * r;
            java.util.ArrayList<int[]> list = new java.util.ArrayList<>();
            for (int dz = -r; dz <= r; dz++) {
                for (int dx = -r; dx <= r; dx++) {
                    int d2 = dx * dx + dz * dz;
                    if (d2 > r2 || (!includeCenter && d2 == 0)) {
                        continue;
                    }
                    list.add(new int[] {dx, dz, d2});
                }
            }
            list.sort((a, b) -> {
                int c = Integer.compare(a[2], b[2]);
                if (c != 0) return c;
                c = Integer.compare(a[1], b[1]);
                if (c != 0) return c;
                return Integer.compare(a[0], b[0]);
            });
            int[] flat = new int[list.size() * 3];
            for (int i = 0; i < list.size(); i++) {
                int[] e = list.get(i);
                flat[i * 3] = e[0];
                flat[i * 3 + 1] = e[1];
                flat[i * 3 + 2] = e[2];
            }
            return flat;
        });
    }
    private static final List<ResourceKey<PlacedFeature>> VANILLA_TREE_FEATURES = List.of(
        VegetationPlacements.TREES_PLAINS,
        VegetationPlacements.TREES_BIRCH_AND_OAK,
        VegetationPlacements.TREES_TAIGA,
        VegetationPlacements.TREES_MEADOW,
        VegetationPlacements.TREES_FLOWER_FOREST,
        VegetationPlacements.TREES_WINDSWEPT_HILLS,
        VegetationPlacements.TREES_SWAMP,
        VegetationPlacements.TREES_SPARSE_JUNGLE,
        VegetationPlacements.TREES_WINDSWEPT_SAVANNA,
        PALE_GARDEN_VEGETATION,
        TREES_DAPPLED_FOREST,
        PALE_MOSS_PATCH
    );

    public static final MapCodec<UkGeoChunkGenerator> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
        BiomeSource.CODEC.fieldOf("biome_source").forGetter(generator -> generator.biomeSource),
        NoiseGeneratorSettings.CODEC.optionalFieldOf("cave_settings").forGetter(generator -> generator.caveSettings),
        Codec.INT.optionalFieldOf("sea_level_y", 64).forGetter(generator -> generator.seaLevelY),
        Codec.DOUBLE.optionalFieldOf("height_scale", 1.0).forGetter(generator -> generator.heightScale),
        Codec.DOUBLE.optionalFieldOf("lowland_extra_scale", 0.0).forGetter(generator -> generator.lowlandExtraScale),
        Codec.DOUBLE.optionalFieldOf("lowland_ceiling_metres", 120.0).forGetter(generator -> generator.lowlandCeilingMetres),
        Codec.DOUBLE.optionalFieldOf("highland_scale", 1.0).forGetter(generator -> generator.highlandScale),
        Codec.DOUBLE.optionalFieldOf("highland_start_metres", 300.0).forGetter(generator -> generator.highlandStartMetres),
        Codec.DOUBLE.optionalFieldOf("highland_full_metres", 900.0).forGetter(generator -> generator.highlandFullMetres),
        Codec.INT.optionalFieldOf("highland_smoothing_radius", 0).forGetter(generator -> generator.highlandSmoothingRadius),
        Codec.INT.optionalFieldOf("nodata_surface_y", 52).forGetter(generator -> generator.nodataSurfaceY),
        Codec.INT.optionalFieldOf("river_widen_radius", 0).forGetter(generator -> generator.riverWidenRadius),
        Codec.INT.optionalFieldOf("river_carve_depth", 2).forGetter(generator -> generator.riverCarveDepth),
        Codec.INT.optionalFieldOf("min_y", -128).forGetter(generator -> generator.minY),
        Codec.INT.optionalFieldOf("gen_depth", 512).forGetter(generator -> generator.genDepth),
        Codec.INT.optionalFieldOf("fallback_height", 72).forGetter(generator -> generator.fallbackHeight)
    ).apply(instance, UkGeoChunkGenerator::new));

    private final int seaLevelY;
    private final double heightScale;
    private final double lowlandExtraScale;
    private final double lowlandCeilingMetres;
    private final double highlandScale;
    private final double highlandStartMetres;
    private final double highlandFullMetres;
    private final int highlandSmoothingRadius;
    private final int nodataSurfaceY;
    private final int riverWidenRadius;
    private final int riverCarveDepth;
    private final int minY;
    private final int genDepth;
    private final int fallbackHeight;
    private final boolean useConfigDataRoot;
    private final Path explicitDataRoot;
    final ChunkLifecycleMetrics perf = new ChunkLifecycleMetrics();
    private final Optional<Holder<NoiseGeneratorSettings>> caveSettings;
    private final Optional<NoiseBasedChunkGenerator> caveDelegate;
    private volatile NoiseCaveMode noiseCaveModeOverride;
    private volatile RuntimeData runtimeData;
    LakeSurface lakeSurface;
    private volatile boolean attemptedDataLoad;
    private final Map<String, Optional<BlockStatePair>> blockStateCache = new ConcurrentHashMap<>();
    private final Map<Integer, BlockState> surfaceBlockCache = new ConcurrentHashMap<>();
    private final Map<String, OptionalBlock> optionalPlantCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, ChunkTerrainPlanner.Plan> chunkPlans = new ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentLinkedDeque<Long> chunkPlanOrder = new java.util.concurrent.ConcurrentLinkedDeque<>();
    private final AtomicInteger chunkPlanOrderCount = new AtomicInteger();
    private static final AtomicBoolean DECORATION_CONFIG_LOGGED = new AtomicBoolean();
    private static final AtomicBoolean BASE_HEIGHT_QUERY_MODE_LOGGED = new AtomicBoolean();
    private static final AtomicBoolean FULL_BIOME_DECORATION_RUNTIME_DISABLED = new AtomicBoolean();
    private static final AtomicInteger ACTIVE_FULL_BIOME_DECORATIONS = new AtomicInteger();
    private final ConcurrentHashMap<Long, ChunkTerrainPlanner.Plan> decorationWaterPlans = new ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentLinkedDeque<Long> decorationWaterPlanOrder = new java.util.concurrent.ConcurrentLinkedDeque<>();
    private final AtomicInteger decorationWaterPlanOrderCount = new AtomicInteger();
    private final BoundedCache<BaseQueryKey, BaseColumnPlan> baseColumnCache = new BoundedCache<>(MAX_BASE_COLUMN_CACHE);
    private final BoundedCache<Long, Boolean> riverArtifactCoarseCache = new BoundedCache<>(65_536);
    private final Fenland.OpenSeaClearance fenlandClearance = new Fenland.OpenSeaClearance();
    // Per coarse cell: (halfWidth << 1) | inCorridor. Each artifact flood revisits up to 512 neighbours,
    // so big lochs re-ran nearestRiver ~500x per cell without this.
    private final BoundedCache<Long, Integer> riverArtifactCellCache = new BoundedCache<>(262_144);
    private final BoundedCache<Long, CombinedWaterField> chunkWaterFieldCache = new BoundedCache<>(2_048);
    /** About 170 KB per region that has such a river, next to nothing for the rest. */
    private final BoundedCache<Long, WideRiverBed.LazyRegion> wideRiverRegions = new BoundedCache<>(64);
    private final BoundedCache<Long, RiverBedBlocks.Square> riverBedSquares = new BoundedCache<>(256);
    private final BoundedCache<Long, Boolean> lodBeachChunkCache = new BoundedCache<>(4_096);
    private static final ThreadLocal<byte[]> BEACH_STATE_SCRATCH = ThreadLocal.withInitial(
        () -> new byte[CombinedWaterField.BEACH_SIZE * CombinedWaterField.BEACH_SIZE]
    );
    private final BoundedCache<Long, Set<ResourceKey<PlacedFeature>>> chunkTreeFeatureCache = new BoundedCache<>(MAX_TREE_FEATURE_CACHE);

    public UkGeoChunkGenerator(
        BiomeSource biomeSource,
        Optional<Holder<NoiseGeneratorSettings>> caveSettings,
        int seaLevelY,
        double heightScale,
        double lowlandExtraScale,
        double lowlandCeilingMetres,
        double highlandScale,
        double highlandStartMetres,
        double highlandFullMetres,
        int highlandSmoothingRadius,
        int nodataSurfaceY,
        int riverWidenRadius,
        int riverCarveDepth,
        int minY,
        int genDepth,
        int fallbackHeight
    ) {
        super(biomeSource, UkGeoChunkGenerator::sanitizeBiomeSettings);
        this.caveSettings = caveSettings;
        this.caveDelegate = caveSettings.map(settings -> new NoiseBasedChunkGenerator(biomeSource, settings));
        this.seaLevelY = seaLevelY;
        this.heightScale = heightScale;
        this.lowlandExtraScale = Math.max(0.0, lowlandExtraScale);
        this.lowlandCeilingMetres = Math.max(1.0, lowlandCeilingMetres);
        this.highlandScale = highlandScale;
        this.highlandStartMetres = highlandStartMetres;
        this.highlandFullMetres = Math.max(highlandStartMetres + 1.0, highlandFullMetres);
        this.highlandSmoothingRadius = Math.max(0, highlandSmoothingRadius);
        this.nodataSurfaceY = nodataSurfaceY;
        this.riverWidenRadius = Math.max(0, riverWidenRadius);
        this.riverCarveDepth = Math.max(1, riverCarveDepth);
        this.minY = minY;
        this.genDepth = genDepth;
        this.fallbackHeight = fallbackHeight;
        this.useConfigDataRoot = true;
        this.explicitDataRoot = null;
    }

    UkGeoChunkGenerator(
        BiomeSource biomeSource,
        Optional<Holder<NoiseGeneratorSettings>> caveSettings,
        int seaLevelY,
        double heightScale,
        double lowlandExtraScale,
        double lowlandCeilingMetres,
        double highlandScale,
        double highlandStartMetres,
        double highlandFullMetres,
        int highlandSmoothingRadius,
        int nodataSurfaceY,
        int riverWidenRadius,
        int riverCarveDepth,
        int minY,
        int genDepth,
        int fallbackHeight,
        Path explicitDataRoot
    ) {
        super(biomeSource, UkGeoChunkGenerator::sanitizeBiomeSettings);
        this.caveSettings = caveSettings;
        this.caveDelegate = caveSettings.map(settings -> new NoiseBasedChunkGenerator(biomeSource, settings));
        this.seaLevelY = seaLevelY;
        this.heightScale = heightScale;
        this.lowlandExtraScale = Math.max(0.0, lowlandExtraScale);
        this.lowlandCeilingMetres = Math.max(1.0, lowlandCeilingMetres);
        this.highlandScale = highlandScale;
        this.highlandStartMetres = highlandStartMetres;
        this.highlandFullMetres = Math.max(highlandStartMetres + 1.0, highlandFullMetres);
        this.highlandSmoothingRadius = Math.max(0, highlandSmoothingRadius);
        this.nodataSurfaceY = nodataSurfaceY;
        this.riverWidenRadius = Math.max(0, riverWidenRadius);
        this.riverCarveDepth = Math.max(1, riverCarveDepth);
        this.minY = minY;
        this.genDepth = genDepth;
        this.fallbackHeight = fallbackHeight;
        this.useConfigDataRoot = explicitDataRoot != null;
        this.explicitDataRoot = explicitDataRoot;
    }

    private static BiomeGenerationSettings sanitizeBiomeSettings(Holder<Biome> biome) {
        Map<GenerationStep.Carving, HolderSet<ConfiguredWorldCarver<?>>> carvers = new HashMap<>();
        BiomeGenerationSettings original = biome.value().getGenerationSettings();
        for (GenerationStep.Carving stage : original.getCarvingStages()) {
            List<Holder<ConfiguredWorldCarver<?>>> stageCarvers = new ArrayList<>();
            for (Holder<ConfiguredWorldCarver<?>> carver : original.getCarvers(stage)) {
                stageCarvers.add(carver);
            }
            carvers.put(stage, HolderSet.direct(stageCarvers));
        }
        if (DEBUG_CAVES) {
            logBiomeCarvers(biome, original);
        }
        List<HolderSet<PlacedFeature>> sanitized = new ArrayList<>();
        for (HolderSet<PlacedFeature> step : original.features()) {
            List<Holder<PlacedFeature>> kept = new ArrayList<>();
            for (Holder<PlacedFeature> feature : step) {
                if (!isExcludedBiomeFeature(feature)) {
                    kept.add(feature);
                }
            }
            sanitized.add(HolderSet.direct(kept));
        }
        int oreStep = GenerationStep.Decoration.UNDERGROUND_ORES.ordinal();
        if (sanitized.size() > oreStep) {
            sanitized.set(oreStep, HolderSet.direct(List.<Holder<PlacedFeature>>of()));
        }
        return new BiomeGenerationSettings(carvers, List.copyOf(sanitized));
    }

    private static void logBiomeCarvers(Holder<Biome> biome, BiomeGenerationSettings settings) {
        String biomeId = biome.unwrapKey()
            .map(key -> key.location().toString())
            .orElse("<unregistered>");
        if (debuggedCarverBiomes.size() >= MAX_DEBUG_CARVER_BIOME_LOGS || !debuggedCarverBiomes.add(biomeId)) {
            return;
        }
        int total = 0;
        StringBuilder stages = new StringBuilder();
        for (GenerationStep.Carving stage : settings.getCarvingStages()) {
            int count = 0;
            for (Holder<ConfiguredWorldCarver<?>> ignored : settings.getCarvers(stage)) {
                count++;
            }
            total += count;
            if (!stages.isEmpty()) {
                stages.append(", ");
            }
            stages.append(stage.getName()).append('=').append(count);
        }
        UkGeoMod.LOGGER.info("UKGeo cave debug biome={} totalCarvers={} stages=[{}]", biomeId, total, stages);
    }

    void setNoiseCaveModeForTest(NoiseCaveMode mode) {
        this.noiseCaveModeOverride = mode;
    }

    NoiseCaveMode effectiveNoiseCaveMode() {
        NoiseCaveMode override = this.noiseCaveModeOverride;
        return override != null ? override : DEFAULT_NOISE_CAVE_MODE;
    }

    private static void logCaveMode(NoiseCaveMode mode, ChunkTerrainPlanner.CaveMask caveMask, int worldMinY, int maxY, int seaLevel) {
        if (!caveModeLogged) {
            caveModeLogged = true;
            UkGeoMod.LOGGER.info(
                "UKGeo cave mode: noiseCaveMode={} noiseCaves={} vanillaCarvers={} preserveDelegateNoiseCaves={} ukgeoDeepCaves={} worldY={}..{} delegateRange={}..{} seaLevel={}",
                mode.name().toLowerCase(Locale.ROOT),
                mode != NoiseCaveMode.OFF,
                ENABLE_VANILLA_CARVERS,
                caveMask.usesDelegate(),
                ENABLE_DEEP_CARVERS,
                worldMinY,
                maxY,
                caveMask.delegateMinY(),
                caveMask.delegateMaxY(),
                seaLevel
            );
        }
    }

    private static boolean isExcludedBiomeFeature(Holder<PlacedFeature> feature) {
        Optional<ResourceKey<PlacedFeature>> key = feature.unwrapKey();
        if (key.isEmpty()) {
            return false;
        }
        String path = key.get().location().getPath().toLowerCase(Locale.ROOT);
        return path.contains("freeze")
            || path.contains("frozen")
            || path.contains("ice")
            || path.contains("snow")
            || path.contains("icicle");
    }

    @Override
    protected MapCodec<? extends ChunkGenerator> codec() {
        return CODEC;
    }

    @Override
    public void createStructures(
        RegistryAccess registryAccess,
        ChunkGeneratorStructureState structureState,
        StructureManager structureManager,
        ChunkAccess chunk,
        StructureTemplateManager structureTemplateManager
    ) {
        long startNanos = System.nanoTime();
        ChunkPos pos = chunk.getPos();
        perf.recordStageStart(pos, ChunkLifecycleMetrics.Stage.STRUCTURE_STARTS, startNanos);
        boolean success = false;
        try {
            super.createStructures(registryAccess, structureState, structureManager, chunk, structureTemplateManager);
            success = true;
        } finally {
            perf.recordStageEnd(pos, ChunkLifecycleMetrics.Stage.STRUCTURE_STARTS, startNanos, System.nanoTime(), success);
        }
    }

    @Override
    public CompletableFuture<ChunkAccess> createBiomes(
        RandomState randomState,
        Blender blender,
        StructureManager structureManager,
        ChunkAccess chunk
    ) {
        long startNanos = System.nanoTime();
        ChunkPos pos = chunk.getPos();
        perf.recordStageStart(pos, ChunkLifecycleMetrics.Stage.BIOMES, startNanos);
        return super.createBiomes(randomState, blender, structureManager, chunk).whenComplete((result, err) ->
            perf.recordStageEnd(pos, ChunkLifecycleMetrics.Stage.BIOMES, startNanos, System.nanoTime(), err == null)
        );
    }

    @Override
    public CompletableFuture<ChunkAccess> fillFromNoise(Blender blender, RandomState randomState, StructureManager structureManager, ChunkAccess chunk) {
        long fillStartNanos = System.nanoTime();
        ChunkPos initialPos = chunk.getPos();
        perf.recordStageStart(initialPos, ChunkLifecycleMetrics.Stage.NOISE, fillStartNanos);
        RuntimeData data = data();
        if (data == null) {
            CompletableFuture<ChunkAccess> fallback = PRESERVE_DELEGATE_NOISE_CAVES ? caveDelegate
                .map(delegate -> delegate.fillFromNoise(blender, randomState, structureManager, chunk))
                .orElseGet(() -> CompletableFuture.completedFuture(chunk)) : CompletableFuture.completedFuture(chunk);
            return fallback.whenComplete((c, err) ->
                perf.recordStageEnd(initialPos, ChunkLifecycleMetrics.Stage.NOISE, fillStartNanos, System.nanoTime(), err == null)
            );
        }
        /*
         * Pipeline: compute UK height/biome data, overlay UK terrain/surface/water, prime
         * heightmaps, then let the carver stage apply the cave systems. The default cave
         * system is UKGeo's bounded 3D noise field (cheese/spaghetti/noodle caves) so it
         * can respect this generator's true build bottom instead of assuming vanilla -64.
         * Delegate noise cave preservation remains available only as an explicit debug path.
         */
        boolean preserveVanillaCaves = PRESERVE_DELEGATE_NOISE_CAVES && caveDelegate.isPresent();
        CompletableFuture<ChunkAccess> baseNoise = preserveVanillaCaves ? caveDelegate
            .map(delegate -> delegate.fillFromNoise(blender, randomState, structureManager, chunk))
            .orElseGet(() -> CompletableFuture.completedFuture(chunk)) : CompletableFuture.completedFuture(chunk);
        int delegateMinY = caveDelegate.map(NoiseBasedChunkGenerator::getMinY).orElse(chunk.getMinBuildHeight());
        int delegateMaxY = caveDelegate.isPresent() ? Math.min(chunk.getMaxBuildHeight() - 1, VANILLA_MAX_Y) : chunk.getMinBuildHeight() - 1;
        ChunkTerrainPlanner.CaveMask caveMask = preserveVanillaCaves ? caveMask(delegateMinY, delegateMaxY, true) : ChunkTerrainPlanner.CaveMask.none();
        logCaveMode(effectiveNoiseCaveMode(), caveMask, chunk.getMinBuildHeight(), chunk.getMaxBuildHeight() - 1, this.seaLevelY);
        if (DEBUG_CAVES) {
            UkGeoMod.LOGGER.info(
                "UKGeo cave debug chunk={} preserveDelegateNoiseCaves={} ranDelegateFillFromNoise={} caveMaskUsesDelegate={} delegateRange={}..{} vanillaCarversEnabled={}",
                chunk.getPos(),
                PRESERVE_DELEGATE_NOISE_CAVES,
                preserveVanillaCaves,
                caveMask.usesDelegate(),
                delegateMinY,
                delegateMaxY,
                ENABLE_VANILLA_CARVERS
            );
        }
        CompletableFuture<ChunkAccess> resultFuture = baseNoise.thenCompose(noiseChunk -> {
            perf.recordFillStarted();
            long chunkKey = noiseChunk.getPos().toLong();
            long planSubmitNanos = System.nanoTime();
            long baseWaitNanos = Math.max(0L, planSubmitNanos - fillStartNanos);
            AtomicLong planStartNanos = new AtomicLong(planSubmitNanos);
            AtomicLong planElapsedNanos = new AtomicLong();
            AtomicLong planDoneNanos = new AtomicLong(planSubmitNanos);
            AtomicBoolean workerStarted = new AtomicBoolean();
            perf.recordPlanSubmitted(chunkKey, planSubmitNanos);
            CompletableFuture<ChunkTerrainPlanner.Plan> planFuture;
            if (USE_ASYNC_CHUNK_PLANNING) {
                Executor planExecutor = (USE_DEDICATED_PLAN_POOL && CHUNK_PLAN_EXECUTOR != null)
                    ? CHUNK_PLAN_EXECUTOR : Util.backgroundExecutor();
                planFuture = CompletableFuture.supplyAsync(
                    Util.wrapThreadWithTaskName("ukgeo_plan", () -> {
                        workerStarted.set(true);
                        long planStart = System.nanoTime();
                        planStartNanos.set(planStart);
                        perf.recordPlanStarted(chunkKey, planStart);
                        TileCache.beginWaitScope();
                        boolean ok = false;
                        try {
                            ChunkTerrainPlanner.Plan plan = ChunkTerrainPlanner.compute(this, data, noiseChunk);
                            long done = System.nanoTime();
                            planElapsedNanos.set(done - planStart);
                            planDoneNanos.set(done);
                            ok = true;
                            return plan;
                        } catch (IOException ex) {
                            throw new RuntimeException("Failed to plan UKGeo chunk " + noiseChunk.getPos(), ex);
                        } finally {
                            long blockedWait = TileCache.endWaitScope();
                            perf.recordPlanFinished(chunkKey, ok, false, blockedWait);
                        }
                    }),
                    planExecutor
                );
                planFuture.whenComplete((plan, err) -> {
                    if (err != null && !workerStarted.get()) {
                        if (err instanceof CancellationException) {
                            perf.recordPlanCancelledBeforeStart(chunkKey);
                        } else {
                            perf.queuedSubmitNanos.remove(chunkKey);
                            perf.planFailed.increment();
                        }
                    }
                });
            } else {
                workerStarted.set(true);
                long planStart = System.nanoTime();
                planStartNanos.set(planStart);
                perf.recordPlanStarted(chunkKey, planStart);
                TileCache.beginWaitScope();
                boolean ok = false;
                try {
                    ChunkTerrainPlanner.Plan plan = ChunkTerrainPlanner.compute(this, data, noiseChunk);
                    long done = System.nanoTime();
                    planElapsedNanos.set(done - planStart);
                    planDoneNanos.set(done);
                    ok = true;
                    planFuture = CompletableFuture.completedFuture(plan);
                } catch (IOException ex) {
                    CompletableFuture<ChunkTerrainPlanner.Plan> failed = new CompletableFuture<>();
                    failed.completeExceptionally(new RuntimeException("Failed to plan UKGeo chunk " + noiseChunk.getPos(), ex));
                    planFuture = failed;
                } finally {
                    long blockedWait = TileCache.endWaitScope();
                    perf.recordPlanFinished(chunkKey, ok, false, blockedWait);
                }
            }
            java.util.function.Function<ChunkTerrainPlanner.Plan, ChunkAccess> applyPlan = plan -> {
                long applyStartNanos = System.nanoTime();
                long applyHandoffNanos = Math.max(0L, applyStartNanos - planDoneNanos.get());
                int trimmed = putAndTrimChunkPlanMap(
                    chunkPlans, chunkPlanOrder, chunkPlanOrderCount,
                    noiseChunk.getPos().toLong(), plan, MAX_PENDING_CHUNK_PLANS
                );
                if (trimmed > 0) {
                    perf.chunkPlansTrimmed.add(trimmed);
                }
                perf.recordPlanMapSizes(chunkPlans.size(), decorationWaterPlans.size());
                ChunkTerrainPlanner.apply(plan, noiseChunk, caveMask);
                long applyEndNanos = System.nanoTime();
                long applyElapsedNanos = applyEndNanos - applyStartNanos;
                logTiming("fillFromNoise.apply", noiseChunk.getPos(), applyStartNanos);
                long elapsedNanos = applyEndNanos - fillStartNanos;
                long planQueueNanos = Math.max(0L, planStartNanos.get() - planSubmitNanos);
                perf.recordFill(
                    noiseChunk.getPos(),
                    elapsedNanos,
                    baseWaitNanos,
                    planQueueNanos,
                    planElapsedNanos.get(),
                    applyHandoffNanos,
                    applyElapsedNanos,
                    chebyshevToNearestPlayer(noiseChunk.getPos())
                );
                perf.maybeLog(noiseChunk.getPos(), DEBUG_PERF_SUMMARY, PERF_LOG_INTERVAL_CHUNKS);
                logTiming("fillFromNoise.total", noiseChunk.getPos(), fillStartNanos);
                logSlowFillBreakdown(
                    noiseChunk.getPos(),
                    fillStartNanos,
                    planSubmitNanos,
                    planStartNanos.get(),
                    planElapsedNanos.get(),
                    applyHandoffNanos,
                    applyElapsedNanos,
                    elapsedNanos
                );
                logSlowTiming("fillFromNoise.total", noiseChunk.getPos(), elapsedNanos, SLOW_FILL_FROM_NOISE_WARN_MS);
                return noiseChunk;
            };
            // Apply inline on the completing plan thread (thenApply). thenApplyAsync on the dedicated
            // plan pool requeues behind new plans (huge applyHandoff); backgroundExecutor starves under Chunky.
            return planFuture.thenApply(applyPlan);
        });
        return resultFuture.whenComplete((c, err) ->
            perf.recordStageEnd(initialPos, ChunkLifecycleMetrics.Stage.NOISE, fillStartNanos, System.nanoTime(), err == null)
        );
    }

    private static ChunkTerrainPlanner.CaveMask caveMask(int delegateMinY, int delegateMaxY, boolean usingDelegate) {
        return new ChunkTerrainPlanner.CaveMask(usingDelegate, delegateMinY, delegateMaxY);
    }

    int sampleMargin() {
        int waterMargin = Math.max(WATER_EDGE_SMOOTHING_RADIUS, OCEAN_FLOOR_SLOPE_RADIUS);
        return Math.max(waterMargin, highlandSmoothingRadius) + riverWidenRadius + BORDER_MARGIN_EXTRA;
    }

    int seaLevel() {
        return seaLevelY;
    }

    int oceanDeepFloorY() {
        return Math.max(minY + 1, seaLevelY - Math.max(SHALLOW_WATER_DEPTH, OCEAN_DEEP_FLOOR_DEPTH));
    }

    private static final int BORDER_MARGIN_EXTRA = 4;

    /**
     * Baked station water Y at this column. Nodata and disabled stations yield empty.
     * Corridor banks read this same cell; DEM bank rings are not sampled.
     */
    private OptionalInt riverWaterSurfaceY(RuntimeData data, int x, int z) {
        if (data == null || !data.riverStationsEnabled) {
            return OptionalInt.empty();
        }
        return RiverStationColumn.bakedWaterY(riverWaterYRaw(data, x, z));
    }

    private int riverWaterYRaw(RuntimeData data, int x, int z) {
        if (data == null || data.riverWaterYLayer == null) {
            return RiverStationColumn.WATER_NODATA;
        }
        return data.riverWaterYLayer.sampleOrNodata(x, z);
    }

    private int riverReachIdAt(RuntimeData data, int x, int z) {
        if (data == null || !data.riverStationsEnabled || data.riverReachIdLayer == null) {
            return 0;
        }
        return data.riverReachIdLayer.sampleOrDefault(x, z, 0);
    }

    private int riverStationIdAt(RuntimeData data, int x, int z) {
        if (data == null || !data.riverStationsEnabled || data.riverStationIdLayer == null) {
            return 0;
        }
        return data.riverStationIdLayer.sampleOrDefault(x, z, 0);
    }

    private int riverAzimuthAt(RuntimeData data, int x, int z) {
        if (data == null || !data.riverStationsEnabled || data.riverFlowAzimuthLayer == null) {
            return 0;
        }
        return data.riverFlowAzimuthLayer.sampleOrDefault(x, z, 0);
    }

    private static int safeClampY(int value, int minY, int maxY) {
        if (minY <= maxY) {
            return Math.clamp(value, minY, maxY);
        }
        if (value <= maxY) {
            return maxY;
        }
        if (value >= minY) {
            return minY;
        }
        return (minY + maxY) >> 1;
    }

    RiverShape computeRiverShape(RuntimeData data, HeightTileWindow heightWindow, int x, int z, int originalSurfaceY, int minBuildY) {
        return computeRiverShape(data, heightWindow, x, z, originalSurfaceY, minBuildY, null);
    }

    RiverShape computeRiverShape(RuntimeData data, HeightTileWindow heightWindow, int x, int z, int originalSurfaceY, int minBuildY, WaterShapeCache cache) {
        if (data == null || !data.riverStationsEnabled) {
            return RiverShape.none(originalSurfaceY);
        }
        if (isEffectiveLakeCell(data, x, z, cache)) {
            return RiverShape.none(originalSurfaceY);
        }
        int vegetationClass = vegetationClassAt(data, x, z, cache);
        RiverShape shape = computeSurfaceWaterShape(data, heightWindow, x, z, originalSurfaceY, minBuildY, vegetationClass, cache);
        return shape.lake() ? RiverShape.none(originalSurfaceY) : shape;
    }

    RiverShape computeSurfaceWaterShape(RuntimeData data, HeightTileWindow heightWindow, int x, int z, int originalSurfaceY, int minBuildY, int vegetationClass) {
        return computeSurfaceWaterShape(data, heightWindow, x, z, originalSurfaceY, minBuildY, vegetationClass, null);
    }

    RiverShape computeSurfaceWaterShape(RuntimeData data, HeightTileWindow heightWindow, int x, int z, int originalSurfaceY, int minBuildY, int vegetationClass, WaterShapeCache cache) {
        if (!hasHeightData(data, heightWindow, x, z, cache)) {
            logHeightBoundsSuppressed(x, z);
            return RiverShape.none(originalSurfaceY);
        }
        long key = cacheKey(x, z);
        if (cache != null) {
            RiverShape cached = cache.shapes.get(key);
            if (cached != null) {
                return cached;
            }
        }
        ChunkLifecycleMetrics.WaterPlanStats stats = activeWaterStats(cache);
        long startNanos = stats != null ? System.nanoTime() : 0L;

        // Fast dry-chunk early exit: avoid building CombinedWaterField when neither lake nor river can influence (x, z).
        if (!mayTouchCombinedWaterOrBank(data, x, z, cache)) {
            RiverShape none = RiverShape.none(originalSurfaceY);
            if (stats != null) {
                stats.waterBranchOtherCount++;
                stats.waterBranchOtherNanos += Math.max(0L, System.nanoTime() - startNanos);
            }
            if (cache != null) {
                cache.shapes.put(key, none);
            }
            return none;
        }

        CombinedWaterField field = obtainCombinedWaterField(data, heightWindow, x, z, cache, stats);
        int localIdx = field.localIndex(x, z);
        byte kind = field.kind(localIdx);
        RiverShape shape;

        if (kind == CombinedWaterField.KIND_OCEAN) {
            // Hard rule: never generate rivers on ocean / NODATA / represented-ocean cells.
            float estuaryW = field.oceanMouthWeight(localIdx);
            if (estuaryW > 0.0f) {
                double shoreDistance = Math.max(0.5, field.channelEdgeDistance(localIdx) - 0.5);
                int shelf = RiverOceanTransition.estuaryShelfY(seaLevelY, shoreDistance);
                int floor = RiverOceanTransition.estuaryOceanFloor(originalSurfaceY, shelf, estuaryW);
                // Near a mapped river originalSurfaceY already meets the river bed; the shelf would only leave a ridge.
                floor = towardRiverBed(floor, originalSurfaceY, wideRiverBed(data, x, z));
                shape = RiverShape.none(floor);
            } else {
                shape = RiverShape.none(originalSurfaceY);
            }
            if (stats != null) {
                stats.waterBranchOtherCount++;
                stats.waterBranchOtherNanos += Math.max(0L, System.nanoTime() - startNanos);
            }
        } else if (kind == CombinedWaterField.KIND_LAKE) {
            int waterSurface = field.waterY(localIdx);
            int depth = LakeBathymetry.depthBlocks(field.channelEdgeDistance(localIdx), x, z);
            int bedY = Math.max(minBuildY + 1, waterSurface - depth);
            float oceanW = field.oceanMouthWeight(localIdx);
            if (oceanW > 0.0f) {
                int oceanBed = waterFloorY(data, heightWindow, x, z, oceanDeepFloorY(), cache);
                bedY = RiverOceanTransition.blendBedTowardOceanFloor(bedY, oceanBed, oceanW);
            } else if (sampleDecimetresOrNodata(heightWindow, x, z) <= 0) {
                bedY = Math.min(bedY, originalSurfaceY);
            }
            double shoreDistance = field.channelEdgeDistance(localIdx);
            double riverShare = riverShareInLake(data, x, z, shoreDistance, cache);
            shape = RiverShape.lakeBody(
                bedY, waterSurface, lakeBedBlock(data, x, z, shoreDistance, depth, riverShare, cache), riverShare);
            if (stats != null) {
                stats.waterBranchLakeCount++;
                stats.waterBranchLakeNanos += Math.max(0L, System.nanoTime() - startNanos);
            }
        } else if (kind == CombinedWaterField.KIND_RIVER || kind == CombinedWaterField.KIND_BRIDGED_MOUTH) {
            int waterForResolve = field.waterY(localIdx);
            double combinedShoreDist = field.shoreOrBankDistance(localIdx);
            double edgeDistance = Math.max(0.5, field.channelEdgeDistance(localIdx) - 0.5);
            double slope = localSurfaceSlope(heightWindow, x, z, originalSurfaceY, cache);
            int halfWidth = resolveLocalRiverHalfWidth(data, x, z, cache);
            int order = resolveLocalRiverOrder(data, x, z, halfWidth, cache);
            float oceanW = field.oceanMouthWeight(localIdx);
            int mouthHw = RiverOceanTransition.mouthHalfWidth(halfWidth, oceanW);
            int maxDepth = riverMaxDepth(slope, order, halfWidth);
            int riverBowlDepth = RiverWaterPlane.smoothBowlDepth(edgeDistance, mouthHw, maxDepth, x, z);
            WideRiverBed.Bed here = wideRiverBed(data, x, z);
            if (here != null) {
                riverBowlDepth = (int) Math.round(here.narrowDepth(riverBowlDepth));
            }
            // Inland only rivers mapped wider than the Trent have the wide bed; tidal ones all have one bed bank to bank.
            WideRiverBed.Bed wideBed = oceanW > 0.0f || halfWidth > WideRiverBed.NARROW_MAPPED_HALF_WIDTH ? here : null;
            if (waterForResolve > seaLevelY && waterForResolve <= seaLevelY + RiverOceanTransition.WATERFALL_ELEV_GAP) {
                // The field lowers a river by its distance to sea cells. In a wide tidal river those are mid-channel, which
                // leaves its sides higher than its middle. The banks are shaped from that level and keep their ground.
                if (here != null && here.tideDistance() < Double.POSITIVE_INFINITY) {
                    int baked = riverWaterSurfaceY(data, x, z).orElse(waterForResolve);
                    waterForResolve = Math.clamp(
                        RiverOceanTransition.levelTowardSea(baked, seaLevelY, here.tideDistance()),
                        waterForResolve - RiverOceanTransition.maxTidalDrop(here.tideDistance()), waterForResolve);
                }
            }
            if (oceanW > 0.0f) {
                int mouthDepth = RiverOceanTransition.mouthChannelDepth(riverBowlDepth, edgeDistance, oceanW);
                riverBowlDepth = towardRiverBed(mouthDepth, riverBowlDepth, wideBed);
            }
            if (wideBed != null) {
                riverBowlDepth = wideBed.inlandDepth(riverBowlDepth, x, z);
            }
            float mouthWeight = field.lakeMouthWeight(localIdx);
            int depthForResolve = mouthWeight > 0.0f
                ? RiverLakeTransition.blendDepth(riverBowlDepth, LakeBathymetry.depthBlocks(field.channelEdgeDistance(localIdx), x, z), mouthWeight)
                : riverBowlDepth;
            if (combinedShoreDist <= 0.25) {
                depthForResolve = 1;
            }
            int rawBed = RiverWaterPlane.bedUnderPlane(waterForResolve, depthForResolve, minBuildY);
            int cappedBed = RiverBankFit.capBedIncision(originalSurfaceY, rawBed);
            if (oceanW > 0.0f) {
                int oceanBed = Math.min(
                    seaFloorY(heightWindow, x, z, oceanDeepFloorY(), cache),
                    RiverOceanTransition.estuaryShelfY(seaLevelY, edgeDistance)
                );
                if (wideBed != null) {
                    oceanBed = towardRiverBed(oceanBed, riverFloorY(wideBed, x, z, oceanDeepFloorY()), wideBed);
                }
                cappedBed = RiverOceanTransition.blendBedTowardOceanFloor(cappedBed, oceanBed, oceanW);
            } else if (sampleDecimetresOrNodata(heightWindow, x, z) <= 0) {
                cappedBed = Math.min(cappedBed, originalSurfaceY);
            }
            if (cappedBed >= waterForResolve) {
                shape = RiverShape.none(originalSurfaceY);
                if (stats != null) {
                    stats.waterBranchOtherCount++;
                    stats.waterBranchOtherNanos += Math.max(0L, System.nanoTime() - startNanos);
                }
            } else {
                int actualDepth = Math.max(1, waterForResolve - cappedBed);
                double inLake = mouthWeight > 0.0f ? riverShareOfLake(edgeDistance, 0.0, halfWidth) : 1.0;
                double riverShare = wideBed == null ? inLake : inLake * (1.0 - wideBed.weight() * (1.0 - wideBed.bedBlockShare()));
                double across = wideBed == null ? edgeDistance / (halfWidth + 0.5) : wideBed.across();
                BlockState floor = riverBedBlock(
                    data, x, z, across, slope, riverShare, isSmallRiver(data, x, z, halfWidth),
                    mouthWeight > 0.0f ? stillWaterFloorMaterial(actualDepth) : Blocks.GRAVEL.defaultBlockState());
                double seaShare = wideBed == null ? 0.0 : wideBed.weight() * (1.0 - wideBed.riverShare());
                shape = new RiverShape(
                    true, true, cappedBed, waterForResolve, floor, false, false, (float) (inLake * (1.0 - seaShare)));
                if (stats != null) {
                    stats.waterBranchRiverCount++;
                    stats.waterBranchRiverNanos += Math.max(0L, System.nanoTime() - startNanos);
                }
            }
        } else {
            // Unified external shoreline around the combined (River U Lake) water body.
            double edtToWet = field.shoreOrBankDistance(localIdx);
            double bankReach = RiverOceanTransition.mouthBankReach(RiverBankFit.BANK_CARVE_REACH, field.oceanMouthWeight(localIdx));
            if (edtToWet > bankReach + 0.35) {
                shape = RiverShape.none(originalSurfaceY);
                if (stats != null) {
                    stats.waterBranchOtherCount++;
                    stats.waterBranchOtherNanos += Math.max(0L, System.nanoTime() - startNanos);
                }
            } else {
                int waterPlane = field.waterY(localIdx);
                byte nearestKind = field.nearestWetKind(localIdx);
                double dOut = Math.max(0.5, edtToWet - 0.5);
                if (nearestKind == CombinedWaterField.KIND_LAKE
                    && originalSurfaceY - waterPlane >= RiverBankFit.SHORE_TALUS_MAX_HEIGHT) {
                    shape = RiverShape.none(originalSurfaceY);
                    if (stats != null) {
                        stats.waterBranchOtherCount++;
                        stats.waterBranchOtherNanos += Math.max(0L, System.nanoTime() - startNanos);
                    }
                } else {
                    int conformedY;
                    if (originalSurfaceY > waterPlane) {
                        conformedY = Math.max(
                            minBuildY + 1,
                            RiverWaterPlane.conformBankTop(originalSurfaceY, waterPlane, dOut, bankReach)
                        );
                    } else if (nearestKind != CombinedWaterField.KIND_LAKE
                        && originalSurfaceY < waterPlane
                        && originalSurfaceY > seaLevelY
                        && dOut <= 2.5) {
                        conformedY = RiverWaterPlane.conformBankTop(originalSurfaceY, waterPlane, dOut, bankReach);
                    } else {
                        conformedY = originalSurfaceY;
                    }
                    if (nearestKind == CombinedWaterField.KIND_LAKE) {
                        if (conformedY >= originalSurfaceY) {
                            shape = RiverShape.none(originalSurfaceY);
                            if (stats != null) {
                                stats.waterBranchOtherCount++;
                                stats.waterBranchOtherNanos += Math.max(0L, System.nanoTime() - startNanos);
                            }
                        } else {
                            shape = new RiverShape(false, true, conformedY, waterPlane, stillWaterFloorMaterial(1));
                            if (stats != null) {
                                stats.waterBranchLakeBankCount++;
                                stats.waterBranchLakeBankNanos += Math.max(0L, System.nanoTime() - startNanos);
                            }
                        }
                    } else {
                        if (conformedY == originalSurfaceY && riverReachIdAt(data, x, z) == 0) {
                            shape = RiverShape.none(originalSurfaceY);
                            if (stats != null) {
                                stats.waterBranchOtherCount++;
                                stats.waterBranchOtherNanos += Math.max(0L, System.nanoTime() - startNanos);
                            }
                        } else {
                            double slope = localSurfaceSlope(heightWindow, x, z, originalSurfaceY, cache);
                            BlockState floor = riverBedBlock(
                                data, x, z, 0.0, slope, 1.0,
                                isSmallRiver(data, x, z, resolveLocalRiverHalfWidth(data, x, z, cache)), Blocks.GRAVEL.defaultBlockState());
                            shape = new RiverShape(false, true, conformedY, waterPlane, floor);
                            if (stats != null) {
                                stats.waterBranchRiverCount++;
                                stats.waterBranchRiverNanos += Math.max(0L, System.nanoTime() - startNanos);
                            }
                        }
                    }
                }
            }
        }

        if (cache != null) {
            cache.shapes.put(key, shape);
        }
        debugWaterPlan(data, heightWindow, x, z, originalSurfaceY, minBuildY, vegetationClass, shape, cache);
        return shape;
    }

    private boolean mayTouchCombinedWaterOrBank(RuntimeData data, int x, int z, WaterShapeCache cache) {
        if (lakeSurface != null) {
            if (cache != null && cache.chunkLakeWindow != null && cache.chunkLakeWindow.covers(x, z, LAKE_BANK_BLEND_RADIUS + 3)) {
                if (cache.chunkLakeWindow.hasAnyLakeInChunkBand()) {
                    return true;
                }
            } else if (isEffectiveLakeCell(data, x, z, cache)
                || hasRawFreshwaterNear(data, x, z, LAKE_BANK_BLEND_RADIUS + 4)) {
                return true;
            }
        }
        if (data != null && data.riverStationsEnabled) {
            int bankCheckRadius = Math.max(1, RIVER_SHELF_REMOVAL_EXTRA_WIDTH) + 2;
            if (riverReachIdAt(data, x, z) != 0) {
                nearestRiver(data, x, z, bankCheckRadius, cache, RiverLookupCaller.COMPUTE_RIVER);
                return true;
            }
            if (data.riverDistanceLayer != null) {
                int code = data.riverDistanceLayer.sampleOrDefault(x, z, 255);
                if (code < 255) {
                    return code * 0.5 <= bankCheckRadius;
                }
                if (data.riverLayer != null) {
                    return hasNearbyRiverMask(data, x, z, bankCheckRadius, cache);
                }
            } else if (data.riverLayer != null) {
                return hasNearbyRiverMask(data, x, z, bankCheckRadius, cache);
            }
        }
        return false;
    }

    private boolean hasRawFreshwaterNear(RuntimeData data, int x, int z, int radius) {
        if (data == null || data.vegetationLayer == null) {
            return false;
        }
        int step = Math.max(1, data.manifest.vegetationCellBlocks);
        for (int dz = -radius; dz <= radius; dz += step) {
            for (int dx = -radius; dx <= radius; dx += step) {
                if (data.vegetationLayer.sampleOrDefault(x + dx, z + dz, 0) == VEGETATION_FRESHWATER) {
                    return true;
                }
            }
        }
        return false;
    }

    private CombinedWaterField obtainCombinedWaterField(
        RuntimeData data,
        HeightTileWindow heightWindow,
        int x,
        int z,
        WaterShapeCache cache,
        ChunkLifecycleMetrics.WaterPlanStats stats
    ) {
        if (cache != null && cache.lazyCombinedWaterField != null && cache.lazyCombinedWaterField.covers(x, z)) {
            return cache.lazyCombinedWaterField.getOrBuild(stats);
        }
        int chunkMinX = x & ~15;
        int chunkMinZ = z & ~15;
        long chunkKey = cacheKey(chunkMinX >> 4, chunkMinZ >> 4);
        CombinedWaterField cached = chunkWaterFieldCache.get(chunkKey);
        if (cached != null) {
            return cached;
        }
        ChunkLakeWindow lakeWin = (cache != null && cache.chunkLakeWindow != null && cache.chunkLakeWindow.covers(chunkMinX + 8, chunkMinZ + 8, 36))
            ? cache.chunkLakeWindow
            : chunkLakeWindow(chunkMinX, chunkMinZ);
        HeightTileWindow fieldHw = (heightWindow != null && heightWindow.coversBox(chunkMinX - 27, chunkMinZ - 27, chunkMinX + 42, chunkMinZ + 42))
            ? heightWindow
            : null;
        CombinedWaterField built = CombinedWaterField.build(this, data, fieldHw, chunkMinX, chunkMinZ, lakeWin, cache != null ? cache.lazyRiverSearchIndex : null, stats);
        chunkWaterFieldCache.putIfAbsent(chunkKey, built);
        return built;
    }

    CombinedWaterField debugCombinedWaterField(RuntimeData data, int x, int z) {
        return obtainCombinedWaterField(data, null, x, z, null, null);
    }

    private int resolveLocalRiverHalfWidth(RuntimeData data, int x, int z, WaterShapeCache cache) {
        int hw = riverHalfWidthValue(data, x, z, cache);
        if (hw <= 0 && data.riverNearestHalfWidthLayer != null) {
            hw = data.riverNearestHalfWidthLayer.sampleOrDefault(x, z, 0);
        }
        if (hw <= 0) {
            RiverDistance dist = nearestRiver(data, x, z, Math.max(8, riverSearchRadius(data)), cache, RiverLookupCaller.COMPUTE_RIVER);
            if (dist.found()) {
                hw = dist.halfWidth();
            }
        }
        return Math.max(MIN_RIVER_CHANNEL_HALF_WIDTH, Math.max(riverWidenRadius, hw));
    }

    private int resolveLocalRiverOrder(RuntimeData data, int x, int z, int halfWidth, WaterShapeCache cache) {
        int ord = riverOrderValue(data, x, z, cache);
        if (ord > 0) {
            return ord;
        }
        if (halfWidth >= 8) {
            return 5;
        }
        if (halfWidth >= 5) {
            return 4;
        }
        if (halfWidth >= 3) {
            return 3;
        }
        if (halfWidth >= 2) {
            return 2;
        }
        return 1;
    }

    private void debugWaterPlan(
        RuntimeData data,
        HeightTileWindow heightWindow,
        int x,
        int z,
        int originalSurfaceY,
        int minBuildY,
        int vegetationClass,
        RiverShape shape,
        WaterShapeCache cache
    ) {
        if (!DEBUG_WATER_PLAN || Math.abs(x - DEBUG_WATER_X) > DEBUG_WATER_RADIUS || Math.abs(z - DEBUG_WATER_Z) > DEBUG_WATER_RADIUS) {
            return;
        }
        RiverDistance river = data.riverLayer == null ? RiverDistance.none() : nearestRiver(data, x, z, riverSearchRadius(data) + 2, cache);
        int riverHalfWidth = Math.max(riverWidenRadius, river.halfWidth());
        boolean isRiverMask = riverLayerValue(data, x, z, cache) > 0;
        boolean isRiverInfluence = river.found() && river.blocks() <= riverHalfWidth + 2.0;
        boolean isFreshwater = vegetationClass == VEGETATION_FRESHWATER;
        boolean discardedLakeArtifact = isFreshwater && isRiverArtifactFreshwater(data, x, z, cache);
        boolean realLake = isFreshwater && !discardedLakeArtifact;
        String owner = !shape.hasWater()
            ? "NONE"
            : originalSurfaceY < seaLevelY
                ? "SEA"
                : realLake
                    ? "REAL_LAKE"
                    : "RIVER";
        String plannedAtY = DEBUG_WATER_Y > shape.terrainSurfaceY() && DEBUG_WATER_Y <= shape.waterSurfaceY()
            ? "WATER"
            : DEBUG_WATER_Y == shape.terrainSurfaceY()
                ? "FLOOR"
                : "OTHER";
        UkGeoMod.LOGGER.info(
            "UKGeo water debug x={} z={} y={} owner={} riverMask={} riverInfluence={} freshwater={} realLake={} discardedLakeArtifact={} riverHalfWidth={} riverOrder={} riverDistance={} finalSurfaceY={} finalFloorY={} floorMaterial={} plannedAtY={} originalSurfaceY={} minBuildY={}",
            x,
            z,
            DEBUG_WATER_Y,
            owner,
            isRiverMask,
            isRiverInfluence,
            isFreshwater,
            realLake,
            discardedLakeArtifact,
            riverHalfWidth,
            riverOrderValue(data, x, z, cache),
            river.found() ? river.blocks() : -1.0,
            shape.waterSurfaceY(),
            shape.terrainSurfaceY(),
            shape.floorMaterial(),
            plannedAtY,
            originalSurfaceY,
            minBuildY
        );
    }

    private int lakeWaterSurfaceY(RuntimeData data, HeightTileWindow heightWindow, int x, int z, int fallbackSurfaceY, WaterShapeCache cache) {
        int water = lakeSurface.waterY(x, z);
        return water == LakeSurface.NODATA ? fallbackSurfaceY : water;
    }


    private boolean isRiverArtifactFreshwater(RuntimeData data, int x, int z, WaterShapeCache cache) {
        if (data.riverLayer == null || vegetationClassAt(data, x, z, cache) != VEGETATION_FRESHWATER) {
            return false;
        }
        int step = Math.max(1, data.manifest.vegetationCellBlocks);
        int cellX0 = Math.floorDiv(x - data.manifest.minecraftMinX, step);
        int cellZ0 = Math.floorDiv(z - data.manifest.minecraftMinZ, step);
        long coarseKey = cacheKey(cellX0, cellZ0);
        Boolean cached = riverArtifactCoarseCache.get(coarseKey);
        if (cached != null) {
            return cached;
        }
        int anchorX = data.manifest.minecraftMinX + cellX0 * step + step / 2;
        int anchorZ = data.manifest.minecraftMinZ + cellZ0 * step + step / 2;
        int prefilterRadius = Math.max(LAKE_ARTIFACT_PREFILTER_RADIUS, step);
        if (prefilterRadius > 0 && !hasNearbyRiverMask(data, anchorX, anchorZ, prefilterRadius, cache)) {
            riverArtifactCoarseCache.putIfAbsent(coarseKey, false);
            return false;
        }
        double corridorMargin = Math.max(2.5, riverWidenRadius + 2.5);
        boolean seedInMask = riverLayerValue(data, anchorX, anchorZ, cache) > 0;
        RiverDistance seedRiver = nearestRiver(data, anchorX, anchorZ, riverSearchRadius(data) + 2, cache, RiverLookupCaller.ARTIFACT);
        boolean seedInCorridor = seedInMask || (seedRiver.found() && seedRiver.blocks() <= corridorMargin + step * 0.5);
        if (!seedInCorridor) {
            riverArtifactCoarseCache.putIfAbsent(coarseKey, false);
            return false;
        }

        int cellRadius = step >= 4 ? 16 : 32;
        int maxVisited = step >= 4 ? 512 : 1024;
        int diameter = cellRadius * 2 + 1;
        boolean[] visited = new boolean[diameter * diameter];
        int[] queueCx = new int[maxVisited + 1];
        int[] queueCz = new int[maxVisited + 1];
        int head = 0;
        int tail = 0;
        int cellArea = step * step;
        int areaBlocks = 0;
        int corridorAreaBlocks = 0;
        int maxHalfWidth = Math.max(1, Math.max(riverWidenRadius, seedRiver.halfWidth()));
        int minCx = cellX0;
        int maxCx = cellX0;
        int minCz = cellZ0;
        int maxCz = cellZ0;
        double minDistSqToOpenLake = Double.POSITIVE_INFINITY;

        queueCx[tail] = cellX0;
        queueCz[tail] = cellZ0;
        tail++;
        visited[cellRadius * diameter + cellRadius] = true;

        int[][] offsets = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        while (head < tail) {
            int cx = queueCx[head];
            int cz = queueCz[head];
            head++;
            int px = data.manifest.minecraftMinX + cx * step + step / 2;
            int pz = data.manifest.minecraftMinZ + cz * step + step / 2;

            areaBlocks += cellArea;
            minCx = Math.min(minCx, cx);
            maxCx = Math.max(maxCx, cx);
            minCz = Math.min(minCz, cz);
            maxCz = Math.max(maxCz, cz);

            long cellKey = cacheKey(cx, cz);
            Integer cellInfo = riverArtifactCellCache.get(cellKey);
            if (cellInfo == null) {
                boolean inMask = riverLayerValue(data, px, pz, cache) > 0;
                RiverDistance river = nearestRiver(data, px, pz, riverSearchRadius(data) + 2, cache, RiverLookupCaller.ARTIFACT);
                int cellHw = Math.max(riverWidenRadius, Math.max(riverHalfWidthValue(data, px, pz, cache), river.halfWidth()));
                boolean cellInCorridor = inMask || (river.found() && river.blocks() <= corridorMargin);
                cellInfo = (cellHw << 1) | (cellInCorridor ? 1 : 0);
                riverArtifactCellCache.putIfAbsent(cellKey, cellInfo);
            }
            int hw = cellInfo >> 1;
            maxHalfWidth = Math.max(maxHalfWidth, hw);
            boolean inCorridor = (cellInfo & 1) != 0;
            if (inCorridor) {
                corridorAreaBlocks += cellArea;
            } else {
                double dx = px - anchorX;
                double dz = pz - anchorZ;
                minDistSqToOpenLake = Math.min(minDistSqToOpenLake, dx * dx + dz * dz);
            }

            if (head >= maxVisited) {
                break;
            }

            for (int[] offset : offsets) {
                int ncx = cx + offset[0];
                int ncz = cz + offset[1];
                int lx = ncx - cellX0 + cellRadius;
                int lz = ncz - cellZ0 + cellRadius;
                if (lx < 0 || lz < 0 || lx >= diameter || lz >= diameter) {
                    continue;
                }
                int vIdx = lz * diameter + lx;
                if (visited[vIdx]) {
                    continue;
                }
                int npx = data.manifest.minecraftMinX + ncx * step + step / 2;
                int npz = data.manifest.minecraftMinZ + ncz * step + step / 2;
                if (vegetationClassAt(data, npx, npz, cache) != VEGETATION_FRESHWATER) {
                    continue;
                }
                visited[vIdx] = true;
                if (tail < queueCx.length) {
                    queueCx[tail] = ncx;
                    queueCz[tail] = ncz;
                    tail++;
                }
            }
        }

        int openLakeAreaBlocks = Math.max(0, areaBlocks - corridorAreaBlocks);
        int localRiverFullWidth = maxHalfWidth * 2 + 1;
        int bboxWidthX = (maxCx - minCx + 1) * step;
        int bboxWidthZ = (maxCz - minCz + 1) * step;
        int componentLength = Math.max(bboxWidthX, bboxWidthZ);
        int componentCrossWidth = Math.min(bboxWidthX, bboxWidthZ);
        double elongation = componentLength / (double) Math.max(1, componentCrossWidth);
        double overlapRatio = areaBlocks == 0 ? 0.0 : corridorAreaBlocks / (double) areaBlocks;

        boolean substantialOpenLake = openLakeAreaBlocks >= Math.max(160, localRiverFullWidth * 8)
            && componentCrossWidth >= Math.max(12, (int) Math.round(localRiverFullWidth * 1.35));
        boolean nearOpenLake = minDistSqToOpenLake < Double.POSITIVE_INFINITY
            && Math.sqrt(minDistSqToOpenLake) <= maxHalfWidth + 14.0;
        boolean realLake = nearOpenLake && (
            substantialOpenLake
                || (openLakeAreaBlocks >= Math.max(96, localRiverFullWidth * 4)
                    && overlapRatio <= 0.55
                    && elongation < 3.5)
        );
        boolean artifact = !realLake && corridorAreaBlocks > 0;
        riverArtifactCoarseCache.putIfAbsent(coarseKey, artifact);
        return artifact;
    }

    private boolean hasNearbyRiverMask(RuntimeData data, int x, int z, int radius, WaterShapeCache cache) {
        NearRiverMaskKey key = new NearRiverMaskKey(x, z, radius);
        if (cache != null) {
            Boolean cached = cache.nearbyRiverMasks.get(key);
            if (cached != null) {
                return cached;
            }
        }
        boolean found;
        if (data.riverDistanceLayer != null) {
            int code = data.riverDistanceLayer.sampleOrDefault(x, z, 255);
            if (code >= 255) {
                found = false;
            } else {
                double blocks = code * 0.5;
                found = blocks <= radius;
            }
        } else {
            int radiusSquared = radius * radius;
            found = false;
            for (int dz = -radius; dz <= radius && !found; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    if (dx * dx + dz * dz > radiusSquared) {
                        continue;
                    }
                    if (riverLayerValue(data, x + dx, z + dz, cache) > 0) {
                        found = true;
                        break;
                    }
                }
            }
        }
        if (cache != null) {
            cache.nearbyRiverMasks.put(key, found);
        }
        return found;
    }

    private int lakeMaxDepth(double edgeDistance) {
        if (edgeDistance <= 3.0) {
            return 2;
        }
        if (edgeDistance <= 5.0) {
            return 4;
        }
        if (edgeDistance <= 8.0) {
            return 6;
        }
        if (edgeDistance <= 11.0) {
            return 8;
        }
        if (edgeDistance <= 14.0) {
            return 10;
        }
        if (edgeDistance <= 17.0) {
            return 12;
        }
        return 14;
    }

    private int lakeDepthForOpenWaterWidth(double openWaterWidth) {
        if (openWaterWidth <= 5.0) {
            return 2;
        }
        if (openWaterWidth <= 10.0) {
            return 4;
        }
        if (openWaterWidth <= 16.0) {
            return 6;
        }
        if (openWaterWidth <= 24.0) {
            return 8;
        }
        if (openWaterWidth <= 36.0) {
            return 10;
        }
        if (openWaterWidth <= 52.0) {
            return 12;
        }
        return 14;
    }

    double nearestLakeEdge(RuntimeData data, int x, int z, int radius) {
        return nearestLakeEdge(data, x, z, radius, null);
    }

    double nearestLakeEdge(RuntimeData data, int x, int z, int radius, WaterShapeCache cache) {
        long key = cacheKey(x, z);
        if (cache != null) {
            Double cached = cache.lakeEdgeDistances.get(key);
            if (cached != null) {
                return cached;
            }
        }
        ChunkLifecycleMetrics.WaterPlanStats stats = activeWaterStats(cache);
        if (stats != null) {
            stats.lakeEdgeSearches++;
        }
        if (!isEffectiveLakeCell(data, x, z, cache)) {
            if (stats != null) {
                stats.lakeEdgeDryCenterExits++;
            }
            if (cache != null) {
                cache.lakeEdgeDistances.put(key, 0.0);
            }
            return 0.0;
        }
        double distance = radius;
        if (radius > 0) {
            int[] offsets = ascendingDiskOffsets(radius, false);
            for (int i = 0; i < offsets.length; i += 3) {
                if (stats != null) {
                    stats.lakeEdgeContainsCalls++;
                }
                if (!isEffectiveLakeCell(data, x + offsets[i], z + offsets[i + 1], cache)) {
                    distance = Math.sqrt(offsets[i + 2]);
                    break;
                }
            }
        } else {
            distance = 0.0;
        }
        if (cache != null) {
            cache.lakeEdgeDistances.put(key, distance);
        }
        return distance;
    }

    boolean isEffectiveLakeCell(RuntimeData data, int x, int z, WaterShapeCache cache) {
        if (lakeSurface == null) {
            return false;
        }
        if (cache != null && cache.chunkLakeWindow != null && cache.chunkLakeWindow.covers(x, z, 0)) {
            return cache.chunkLakeWindow.contains(x, z);
        }
        return lakeSurface.contains(x, z);
    }

    private boolean isLakeSourceCell(RuntimeData data, int x, int z, WaterShapeCache cache) {
        if (vegetationClassAt(data, x, z, cache) != VEGETATION_FRESHWATER) {
            return false;
        }
        if (data.riverLayer == null || LAKE_ARTIFACT_PREFILTER_RADIUS <= 0 || !hasNearbyRiverMask(data, x, z, LAKE_ARTIFACT_PREFILTER_RADIUS, cache)) {
            return true;
        }
        return !isRiverArtifactFreshwater(data, x, z, cache);
    }

    private boolean isRawFreshwaterCell(RuntimeData data, int x, int z, WaterShapeCache cache) {
        return vegetationClassAt(data, x, z, cache) == VEGETATION_FRESHWATER;
    }

    LakeDistance nearestEffectiveLake(RuntimeData data, HeightTileWindow heightWindow, int x, int z, int radius, WaterShapeCache cache) {
        return nearestEffectiveLake(data, heightWindow, x, z, radius, cache, LakeLookupCaller.OTHER);
    }

    private LakeDistance nearestEffectiveLake(RuntimeData data, HeightTileWindow heightWindow, int x, int z, int radius, WaterShapeCache cache, LakeLookupCaller caller) {
        ChunkLifecycleMetrics.WaterPlanStats stats = activeWaterStats(cache);
        if (stats != null) {
            stats.lakeNearestSearches++;
            if (caller == LakeLookupCaller.RIVER_MOUTH) {
                stats.lakeNearestRiverMouthCalls++;
            } else if (caller == LakeLookupCaller.LAKE_BANK) {
                stats.lakeNearestBankCalls++;
            }
        }
        if (lakeSurface == null || radius <= 0) {
            return LakeDistance.none();
        }

        if (cache != null && cache.chunkLakeWindow != null && cache.chunkLakeWindow.covers(x, z, radius)) {
            return cache.chunkLakeWindow.nearestEffectiveLake(this, heightWindow, x, z, radius, stats);
        }

        int[] offsets = ascendingDiskOffsets(radius, false);
        for (int i = 0; i < offsets.length; i += 3) {
            int dx = offsets[i];
            int dz = offsets[i + 1];
            if (stats != null) {
                stats.lakeNearestCandidates++;
                stats.lakeNearestContainsCalls++;
            }
            int sampleX = x + dx;
            int sampleZ = z + dz;
            if (!isEffectiveLakeCell(data, sampleX, sampleZ, cache)) {
                continue;
            }
            int sample = sampleDecimetresOrNodata(heightWindow, sampleX, sampleZ);
            if (sample == R16HeightTileLayer.NODATA) {
                continue;
            }
            int water = lakeSurface.waterY(sampleX, sampleZ);
            int waterSurfaceY = water == LakeSurface.NODATA
                ? rawSurfaceY(heightWindow, sampleX, sampleZ, sample)
                : water;
            return new LakeDistance(Math.sqrt(offsets[i + 2]), waterSurfaceY);
        }
        return LakeDistance.none();
    }

    private double localSurfaceSlope(HeightTileWindow heightWindow, int x, int z, int centerSurfaceY) {
        return localSurfaceSlope(heightWindow, x, z, centerSurfaceY, null);
    }

    private double localSurfaceSlope(HeightTileWindow heightWindow, int x, int z, int centerSurfaceY, WaterShapeCache cache) {
        SurfaceSlopeKey key = new SurfaceSlopeKey(x, z, centerSurfaceY);
        if (cache != null) {
            Double cached = cache.surfaceSlopes.get(key);
            if (cached != null) {
                return cached;
            }
        }
        int maxDelta = 0;
        int step = 4;
        int[][] offsets = {{step, 0}, {-step, 0}, {0, step}, {0, -step}};
        for (int[] offset : offsets) {
            int sample = sampleDecimetresOrNodata(heightWindow, x + offset[0], z + offset[1]);
            if (sample == R16HeightTileLayer.NODATA) {
                continue;
            }
            int surface = rawSurfaceY(heightWindow, x + offset[0], z + offset[1], sample);
            maxDelta = Math.max(maxDelta, Math.abs(surface - centerSurfaceY));
        }
        double slope = maxDelta / (double) step;
        if (cache != null) {
            cache.surfaceSlopes.put(key, slope);
        }
        return slope;
    }

    /**
     * Bed block of any river column, tidal or not ({@link RiverBedBlocks}).
     *
     * @param across     0 at the bank, 1 mid-channel
     * @param riverShare how far this column is river and not the lake or sea it runs into, whose block is {@code elsewhere}
     */
    private BlockState riverBedBlock(
        RuntimeData data, int x, int z, double across, double slope, double riverShare, boolean small, BlockState elsewhere
    ) {
        return RiverBedBlocks.at(
            new RiverBedBlocks.Ground() {
                @Override
                public RiverBedBlocks.Rocks<RiverBedBlocks.Mix> rocks(int rockX, int rockZ) {
                    RiverBedBlocks.Rocks<Integer> classes = riverBedGround(data, rockX, rockZ).rocks(rockX, rockZ);
                    return new RiverBedBlocks.Rocks<>(mix(classes.most()), mix(classes.second()), classes.lead());
                }

                private RiverBedBlocks.Mix mix(int rockClass) {
                    SurfaceGeologyClass known = data.manifest.surfaceGeologyClasses.get(rockClass);
                    return RiverBedBlocks.mixFor(known == null ? "" : known.name());
                }

                @Override
                public boolean upland(int rockX, int rockZ) {
                    return riverBedGround(data, rockX, rockZ).upland(rockX, rockZ);
                }

                @Override
                public boolean river(int riverX, int riverZ, boolean smallOne) {
                    int order = riverOrder(data, riverX, riverZ);
                    return order > 0
                        && order <= SMALL_RIVER_ORDER == smallOne
                        && riverReachIdAt(data, riverX, riverZ) != 0
                        && !isEffectiveLakeCell(data, riverX, riverZ, null)
                        && data.height.sampleDecimetresOrNodata(riverX, riverZ) > 0;
                }

                @Override
                public RiverBedBlocks.Channel channel(int riverX, int riverZ) {
                    WideRiverBed.Bed bed = wideRiverBed(data, riverX, riverZ);
                    return bed == null || bed.bankDistance() <= 0.0 ? null : new RiverBedBlocks.Channel(bed.halfWidth(), bed.across());
                }
            },
            x, z, across, smoothstep((slope - 0.5) / 1.5), riverShare, small, elsewhere);
    }

    /** Lake land cover also marks stretches of rivers. @return how far a lake column is one of those, 0 in a real lake */
    private double riverShareInLake(RuntimeData data, int x, int z, double shoreDistance, WaterShapeCache cache) {
        double riverDistance = data.riverStationsEnabled ? riverDistanceBlocks(data, x, z) : Double.POSITIVE_INFINITY;
        double near = WideRiverBed.lakeWeight(riverDistance);
        if (near <= 0.0) {
            return 0.0;
        }
        int halfWidth = resolveLocalRiverHalfWidth(data, x, z, cache);
        double riverShare = near * riverShareOfLake(Math.max(0.5, shoreDistance - 0.5), riverDistance, halfWidth);
        if (riverShare > 0.0) {
            // Along the edges of a river mapped through a lake the shore can be as close as in a river. A circle wider
            // than the river tells them apart: in a river most of it is land, in a lake most of it is water.
            riverShare *= 1.0 - smoothstep((waterAround(data, x, z, 3.2 * (halfWidth + 1.5)) - 0.4) / 0.15);
        }
        return riverShare;
    }

    /** Stretches of river marked as lake have the river's bed, real lakes their own. */
    private BlockState lakeBedBlock(
        RuntimeData data, int x, int z, double shoreDistance, int depth, double riverShare, WaterShapeCache cache
    ) {
        BlockState lakeBed = stillWaterFloorMaterial(depth);
        if (riverShare <= 0.0) {
            return lakeBed;
        }
        int halfWidth = resolveLocalRiverHalfWidth(data, x, z, cache);
        double edgeDistance = Math.max(0.5, shoreDistance - 0.5);
        return riverBedBlock(
            data, x, z, edgeDistance / (halfWidth + 0.5), 0.0, riverShare,
            isSmallRiver(data, x, z, halfWidth) && edgeDistance + riverDistanceBlocks(data, x, z) <= SMALL_RIVER_HALF_WIDTH, lakeBed);
    }

    /**
     * How far lake-marked water is a river of this mapped half-width: all of it up to about 1.5 times as wide, none of it
     * from about 2. Beside the mapped river its half-width is the way to the shore plus the way to mid-river; on it, at
     * least the way to the shore.
     */
    private static double riverShareOfLake(double edgeDistance, double riverDistance, int halfWidth) {
        double water = riverDistance > 0.0 ? edgeDistance + riverDistance + halfWidth : edgeDistance;
        return 1.0 - smoothstep((water / (halfWidth + 1.5) - 1.5) / 0.6);
    }

    /** Share of a circle around a column that is lake, river or sea. */
    private double waterAround(RuntimeData data, int x, int z, double radius) {
        int samples = 24;
        int water = 0;
        for (int k = 0; k < samples; k++) {
            int sx = x + (int) Math.round(radius * Math.cos(k * 2.0 * Math.PI / samples));
            int sz = z + (int) Math.round(radius * Math.sin(k * 2.0 * Math.PI / samples));
            if (isEffectiveLakeCell(data, sx, sz, null)
                || riverReachIdAt(data, sx, sz) != 0
                || data.height.sampleDecimetresOrNodata(sx, sz) == R16HeightTileLayer.NODATA) {
                water++;
            }
        }
        return water / (double) samples;
    }

    /** A sea column with the bed block of the tidal river it is in, if any ({@link WideRiverBed}). */
    RiverShape withTidalBed(RuntimeData data, int x, int z, RiverShape sea) {
        WideRiverBed.Bed bed = wideRiverBed(data, x, z);
        if (bed == null || bed.bankDistance() <= 0.0) {
            return sea;
        }
        boolean small = bed.halfWidth() <= SMALL_RIVER_HALF_WIDTH
            && isSmallRiver(data, x, z, resolveLocalRiverHalfWidth(data, x, z, null));
        BlockState floor = riverBedBlock(
            data, x, z, bed.across(), 0.0, bed.weight() * bed.bedBlockShare(), small, sea.floorMaterial());
        return RiverShape.tidalBed(sea.terrainSurfaceY(), floor, bed.weight() * bed.riverShare());
    }

    /** Strahler orders 1 to 3, or beside the mapped river the half-widths those have. */
    private static boolean isSmallRiver(RuntimeData data, int x, int z, int halfWidth) {
        int order = riverOrder(data, x, z);
        return order > 0 ? order <= SMALL_RIVER_ORDER : halfWidth > 0 && halfWidth <= 4;
    }

    /** Strahler order of a mapped river column, 0 where there is none. */
    private static int riverOrder(RuntimeData data, int x, int z) {
        return data.riverOrderLayer == null ? 0 : data.riverOrderLayer.sampleOrDefault(x, z, 0);
    }

    private static int surfaceRockClass(RuntimeData data, int x, int z) {
        return data.surfaceLayer == null ? 0 : data.surfaceLayer.sampleOrDefault(x, z, 0);
    }

    private RiverBedBlocks.Square riverBedGround(RuntimeData data, int x, int z) {
        int squareX = Math.floorDiv(x, RiverBedBlocks.Square.SIZE);
        int squareZ = Math.floorDiv(z, RiverBedBlocks.Square.SIZE);
        long key = cacheKey(squareX, squareZ);
        RiverBedBlocks.Square square = riverBedSquares.get(key);
        if (square == null) {
            square = new RiverBedBlocks.Square(
                squareX, squareZ, (cx, cz) -> surfaceRockClass(data, cx, cz), data.height::sampleDecimetresOrNodata);
            riverBedSquares.putIfAbsent(key, square);
        }
        return square;
    }

    private static BlockState stillWaterFloorMaterial(int depth) {
        return depth >= 4 ? Blocks.CLAY.defaultBlockState() : Blocks.DIRT.defaultBlockState();
    }

    private static double valueNoise(int x, int z, double frequency, long salt) {
        int ix = (int) Math.floor(x * frequency);
        int iz = (int) Math.floor(z * frequency);
        double fx = x * frequency - ix;
        double fz = z * frequency - iz;
        double sx = smoothstep(fx);
        double sz = smoothstep(fz);
        double a = hashNoise(ix, iz, salt);
        double b = hashNoise(ix + 1, iz, salt);
        double c = hashNoise(ix, iz + 1, salt);
        double d = hashNoise(ix + 1, iz + 1, salt);
        return lerp(lerp(a, b, sx), lerp(c, d, sx), sz);
    }

    private static double hashNoise(int x, int z, long salt) {
        long value = salt;
        value ^= x * 0x9E3779B97F4A7C15L;
        value ^= z * 0xC2B2AE3D27D4EB4FL;
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        value ^= value >>> 31;
        return ((value >>> 11) * 0x1.0p-53) * 2.0 - 1.0;
    }

    private static double hashUnit(int x, int z, long salt) {
        return (hashNoise(x, z, salt) + 1.0) * 0.5;
    }


    private int riverChannelRadius(RiverDistance distance, double slope, int order) {
        // Station property: centerline halfWidth only (+ MIN). Slope may still affect depth via riverMaxDepth.
        return Math.max(MIN_RIVER_CHANNEL_HALF_WIDTH, Math.max(riverWidenRadius, distance.halfWidth()));
    }

    private int riverDepth(RuntimeData data, HeightTileWindow heightWindow, int x, int z, double edgeDistance, double slope, int halfWidth, int order, WaterShapeCache cache) {
        long key = cacheKey(x, z);
        if (cache != null) {
            Integer cached = cache.riverDepths.get(key);
            if (cached != null) {
                return cached;
            }
        }
        int maxDepth = riverMaxDepth(slope, order, halfWidth);
        int depth = Math.clamp(RiverWaterPlane.smoothBowlDepth(edgeDistance, halfWidth, maxDepth, x, z), 1, maxDepth);
        if (cache != null) {
            cache.riverDepths.put(key, depth);
        }
        return depth;
    }

    private int rawRiverDepth(int x, int z, double edgeDistance, double slope, int halfWidth, int order) {
        int maxDepth = riverMaxDepth(slope, order, halfWidth);
        return RiverWaterPlane.smoothBowlDepth(edgeDistance, halfWidth, maxDepth, x, z);
    }

    /**
     * Width- and order-proportional thalweg depth so narrow brooks stay gentle
     * streams (~2 blocks) and wider rivers form natural bowls (~4–6 blocks)
     * rather than deep flat-bottomed trenches.
     */
    private int riverMaxDepth(double slope, int order, int halfWidth) {
        int ord = Math.max(1, order);
        int orderDepth = switch (ord) {
            case 1 -> 2;
            case 2 -> 3;
            case 3 -> 4;
            case 4 -> 5;
            default -> 6;
        };
        double presetScale = Math.clamp(riverCarveDepth, 1, 8) / 4.0;
        int scaled = Math.max(1, (int) Math.round(orderDepth * presetScale));
        int widthCap = Math.max(2, 1 + (int) Math.round(Math.max(1, halfWidth) * 0.65));
        int depth = Math.min(Math.min(scaled, widthCap), 7);
        if (ord <= 2 && slope >= 2.0) {
            depth = Math.min(depth, 2);
        } else if (ord <= 3 && slope >= 1.0) {
            depth = Math.max(1, depth - 1);
        }
        return Math.max(1, depth);
    }

    private double nearestRiverBank(RuntimeData data, int x, int z, int radius, WaterShapeCache cache) {
        long key = cacheKey(x, z);
        if (cache != null) {
            Double cached = cache.riverBankDistances.get(key);
            if (cached != null) {
                return cached;
            }
        }
        double bestDistanceSquared = Double.POSITIVE_INFINITY;
        int radiusSquared = radius * radius;
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                int distanceSquared = dx * dx + dz * dz;
                if (distanceSquared > radiusSquared) {
                    continue;
                }
                if (riverLayerValue(data, x + dx, z + dz, cache) > 0) {
                    continue;
                }
                bestDistanceSquared = Math.min(bestDistanceSquared, distanceSquared);
            }
        }
        double distance = Double.isInfinite(bestDistanceSquared) ? radius : Math.sqrt(bestDistanceSquared);
        if (cache != null) {
            cache.riverBankDistances.put(key, distance);
        }
        return distance;
    }

    private int riverSearchRadius(RuntimeData data) {
        return Math.max(riverWidenRadius, data.manifest.maxRiverHalfWidth) + 2;
    }

    LazyRiverSearchIndex lazyRiverSearchIndex(RuntimeData data, int chunkMinX, int chunkMinZ) {
        return new LazyRiverSearchIndex(data, chunkMinX, chunkMinZ, ENABLE_RIVER_SEARCH_INDEX);
    }

    LazyRiverSearchIndex lazyRiverSearchIndex(RuntimeData data, int chunkMinX, int chunkMinZ, boolean enabled) {
        return new LazyRiverSearchIndex(data, chunkMinX, chunkMinZ, enabled);
    }

    RiverSearchIndex buildRiverSearchIndex(RuntimeData data, int chunkMinX, int chunkMinZ) {
        return buildRiverSearchIndex(data, chunkMinX, chunkMinZ, null, ENABLE_RIVER_SEARCH_INDEX);
    }

    RiverSearchIndex buildRiverSearchIndex(RuntimeData data, int chunkMinX, int chunkMinZ, ChunkLifecycleMetrics.WaterPlanStats stats) {
        return buildRiverSearchIndex(data, chunkMinX, chunkMinZ, stats, ENABLE_RIVER_SEARCH_INDEX);
    }

    RiverSearchIndex buildRiverSearchIndex(RuntimeData data, int chunkMinX, int chunkMinZ, ChunkLifecycleMetrics.WaterPlanStats stats, boolean enabled) {
        if (stats != null) {
            stats.riverIndexRequests++;
        }
        if (!enabled || data == null || data.riverLayer == null) {
            if (stats != null) {
                stats.riverIndexSkipped++;
            }
            return RiverSearchIndex.empty();
        }
        long startNanos = stats != null ? System.nanoTime() : 0L;
        int radius = LAKE_ARTIFACT_SCAN_RADIUS + riverSearchRadius(data) + 2;
        int minX = chunkMinX - radius;
        int maxX = chunkMinX + 15 + radius;
        int minZ = chunkMinZ - radius;
        int maxZ = chunkMinZ + 15 + radius;
        long probes = 0L;
        ArrayList<RiverSample> samples = new ArrayList<>();
        for (int z = minZ; z <= maxZ; z++) {
            for (int x = minX; x <= maxX; x++) {
                probes++;
                int score = data.riverLayer.sampleOrDefault(x, z, 0);
                if (score <= 0) {
                    continue;
                }
                int halfWidth = data.riverHalfWidthLayer == null ? riverWidenRadius : data.riverHalfWidthLayer.sampleOrDefault(x, z, riverWidenRadius);
                samples.add(new RiverSample(x, z, score, halfWidth));
            }
        }
        if (stats != null) {
            stats.riverIndexBuilt++;
            if (!samples.isEmpty()) {
                stats.riverIndexNonEmpty++;
            }
            stats.riverIndexMaskProbes += probes;
            stats.riverIndexSamples += samples.size();
            stats.riverIndexNanos += Math.max(0L, System.nanoTime() - startNanos);
        }
        return samples.isEmpty() ? RiverSearchIndex.empty() : new RiverSearchIndex(minX, maxX, minZ, maxZ, samples);
    }

    private static ChunkLifecycleMetrics.WaterPlanStats activeWaterStats(WaterShapeCache cache) {
        if (!TileIoMetrics.ENABLED) {
            return null;
        }
        if (cache != null && cache.stats != null) {
            return cache.stats;
        }
        return WaterPlanStatsScope.current();
    }

    private int riverHalfWidthValue(RuntimeData data, int x, int z, WaterShapeCache cache) {
        if (data.riverHalfWidthLayer == null) {
            return riverWidenRadius;
        }
        long key = cacheKey(x, z);
        if (cache != null) {
            Integer cached = cache.riverHalfWidths.get(key);
            if (cached != null) {
                return cached;
            }
        }
        int value = data.riverHalfWidthLayer.sampleOrDefault(x, z, 0);
        if (cache != null) {
            cache.riverHalfWidths.put(key, value);
        }
        return value;
    }

    private int riverOrderValue(RuntimeData data, int x, int z, WaterShapeCache cache) {
        if (data.riverOrderLayer == null) {
            return 3;
        }
        long key = cacheKey(x, z);
        if (cache != null) {
            Integer cached = cache.riverOrders.get(key);
            if (cached != null) {
                return cached;
            }
        }
        int value = Math.max(1, data.riverOrderLayer.sampleOrDefault(x, z, 1));
        if (cache != null) {
            cache.riverOrders.put(key, value);
        }
        return value;
    }

    private boolean supportedRiverWater(RuntimeData data, int x, int z, WaterShapeCache cache) {
        int support = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (riverLayerValue(data, x + dx, z + dz, cache) > 0) {
                    support++;
                }
            }
        }
        return support >= 3;
    }

    private int riverLayerValue(RuntimeData data, int x, int z) {
        return riverLayerValue(data, x, z, null);
    }

    private int riverLayerValue(RuntimeData data, int x, int z, WaterShapeCache cache) {
        if (data.riverLayer == null) {
            return 0;
        }
        long key = cacheKey(x, z);
        if (cache != null) {
            Integer cached = cache.riverValues.get(key);
            if (cached != null) {
                return cached;
            }
        }
        int value = data.riverLayer.sampleOrDefault(x, z, 0);
        if (cache != null) {
            cache.riverValues.put(key, value);
        }
        return value;
    }

    private int vegetationClassAt(RuntimeData data, int x, int z, WaterShapeCache cache) {
        long key = cacheKey(x, z);
        if (cache != null) {
            Integer cached = cache.vegetationValues.get(key);
            if (cached != null) {
                return cached;
            }
        }
        int value = sampleVegetationClass(data, x, z);
        if (cache != null) {
            cache.vegetationValues.put(key, value);
        }
        return value;
    }

    private static long cacheKey(int x, int z) {
        long key = (((long) x) << 32) ^ (z & 0xffffffffL);
        key ^= key >>> 33;
        key *= 0xff51afd7ed558ccdL;
        key ^= key >>> 33;
        key *= 0xc4ceb9fe1a85ec53L;
        key ^= key >>> 33;
        return key;
    }

    ChunkLakeWindow chunkLakeWindow(int chunkMinX, int chunkMinZ) {
        if (lakeSurface == null) {
            return null;
        }
        int halo = Math.max(42, Math.max(RIVER_LAKE_BLEND_RADIUS + 10, Math.max(LAKE_BANK_BLEND_RADIUS, LAKE_EDGE_SEARCH_RADIUS)));
        return new ChunkLakeWindow(lakeSurface, chunkMinX, chunkMinZ, halo);
    }

    LazyCombinedWaterField lazyCombinedWaterField(
        RuntimeData data,
        HeightTileWindow heightWindow,
        int chunkMinX,
        int chunkMinZ,
        ChunkLakeWindow chunkLakeWindow,
        LazyRiverSearchIndex lazyRiverSearchIndex
    ) {
        return new LazyCombinedWaterField(this, data, heightWindow, chunkMinX, chunkMinZ, chunkLakeWindow, lazyRiverSearchIndex);
    }

    static final class WaterShapeCache {
        private final RiverSearchIndex riverSearchIndex;
        private final LazyRiverSearchIndex lazyRiverSearchIndex;
        private final ChunkLakeWindow chunkLakeWindow;
        private final LazyCombinedWaterField lazyCombinedWaterField;
        private final ChunkLifecycleMetrics.WaterPlanStats stats;
        private final Map<Long, RiverShape> shapes = new HashMap<>();
        private final Map<Long, Integer> riverDepths = new HashMap<>();
        private final Map<Long, Integer> vegetationValues = new HashMap<>();
        private final Map<Long, Integer> riverValues = new HashMap<>();
        private final Map<Long, Integer> riverHalfWidths = new HashMap<>();
        private final Map<Long, Integer> riverOrders = new HashMap<>();
        private final Map<Long, Boolean> heightData = new HashMap<>();
        private final Map<Long, Boolean> riverArtifactFreshwater = new HashMap<>();
        private final Map<Long, Double> lakeEdgeDistances = new HashMap<>();
        private final Map<Long, Double> riverBankDistances = new HashMap<>();
        private final Map<NearRiverMaskKey, Boolean> nearbyRiverMasks = new HashMap<>();
        private final Map<NearestRiverKey, RiverDistance> nearestRivers = new HashMap<>();
        private final Map<SurfaceSlopeKey, Double> surfaceSlopes = new HashMap<>();
        private final Map<HeightDistanceKey, Optional<DistanceSample>> heightDistances = new HashMap<>();

        WaterShapeCache() {
            this(RiverSearchIndex.empty());
        }

        WaterShapeCache(RiverSearchIndex riverSearchIndex) {
            this(riverSearchIndex, null);
        }

        WaterShapeCache(RiverSearchIndex riverSearchIndex, ChunkLifecycleMetrics.WaterPlanStats stats) {
            this.riverSearchIndex = riverSearchIndex == null ? RiverSearchIndex.empty() : riverSearchIndex;
            this.lazyRiverSearchIndex = null;
            this.chunkLakeWindow = null;
            this.lazyCombinedWaterField = null;
            this.stats = stats;
        }

        WaterShapeCache(LazyRiverSearchIndex lazyRiverSearchIndex, ChunkLifecycleMetrics.WaterPlanStats stats) {
            this(lazyRiverSearchIndex, null, null, stats);
        }

        WaterShapeCache(LazyRiverSearchIndex lazyRiverSearchIndex, ChunkLakeWindow chunkLakeWindow, ChunkLifecycleMetrics.WaterPlanStats stats) {
            this(lazyRiverSearchIndex, chunkLakeWindow, null, stats);
        }

        WaterShapeCache(
            LazyRiverSearchIndex lazyRiverSearchIndex,
            ChunkLakeWindow chunkLakeWindow,
            LazyCombinedWaterField lazyCombinedWaterField,
            ChunkLifecycleMetrics.WaterPlanStats stats
        ) {
            this.riverSearchIndex = RiverSearchIndex.empty();
            this.lazyRiverSearchIndex = lazyRiverSearchIndex;
            this.chunkLakeWindow = chunkLakeWindow;
            this.lazyCombinedWaterField = lazyCombinedWaterField;
            this.stats = stats;
        }
    }

    static final class ChunkLakeWindow {
        private static final java.util.concurrent.ConcurrentHashMap<Long, int[]> COARSE_OFFSETS = new java.util.concurrent.ConcurrentHashMap<>();

        private final LakeSurface lakeSurface;
        private final int minBlockX;
        private final int maxBlockX;
        private final int minBlockZ;
        private final int maxBlockZ;
        private final int originX;
        private final int originZ;
        private final int cellBlocks;
        private final int cxMin;
        private final int czMin;
        private final int coarseW;
        private final int coarseH;
        private final java.util.concurrent.atomic.AtomicReferenceArray<LakeSurface.ShoreCell> cells;
        private final int chunkMinX;
        private final int chunkMinZ;
        private volatile byte anyLakeBandState;

        ChunkLakeWindow(LakeSurface lakeSurface, int chunkMinX, int chunkMinZ, int halo) {
            this.lakeSurface = lakeSurface;
            this.chunkMinX = chunkMinX;
            this.chunkMinZ = chunkMinZ;
            this.minBlockX = chunkMinX - halo;
            this.maxBlockX = chunkMinX + 15 + halo;
            this.minBlockZ = chunkMinZ - halo;
            this.maxBlockZ = chunkMinZ + 15 + halo;
            this.originX = lakeSurface.originX();
            this.originZ = lakeSurface.originZ();
            this.cellBlocks = lakeSurface.cellBlocks();
            this.cxMin = Math.floorDiv(this.minBlockX - this.originX, this.cellBlocks);
            int cxMax = Math.floorDiv(this.maxBlockX - this.originX, this.cellBlocks);
            this.czMin = Math.floorDiv(this.minBlockZ - this.originZ, this.cellBlocks);
            int czMax = Math.floorDiv(this.maxBlockZ - this.originZ, this.cellBlocks);
            this.coarseW = cxMax - this.cxMin + 1;
            this.coarseH = czMax - this.czMin + 1;
            this.cells = new java.util.concurrent.atomic.AtomicReferenceArray<>(this.coarseW * this.coarseH);
        }

        boolean covers(int x, int z, int radius) {
            return x - radius >= minBlockX && x + radius <= maxBlockX
                && z - radius >= minBlockZ && z + radius <= maxBlockZ;
        }

        boolean hasAnyLakeInChunkBand() {
            byte state = anyLakeBandState;
            if (state != 0) {
                return state > 0;
            }
            int band = LAKE_BANK_BLEND_RADIUS + 4;
            int bx0 = chunkMinX - band;
            int bx1 = chunkMinX + 15 + band;
            int bz0 = chunkMinZ - band;
            int bz1 = chunkMinZ + 15 + band;
            int c0x = Math.floorDiv(bx0 - originX, cellBlocks);
            int c1x = Math.floorDiv(bx1 - originX, cellBlocks);
            int c0z = Math.floorDiv(bz0 - originZ, cellBlocks);
            int c1z = Math.floorDiv(bz1 - originZ, cellBlocks);
            boolean found = false;
            outer:
            for (int cz = c0z; cz <= c1z; cz++) {
                for (int cx = c0x; cx <= c1x; cx++) {
                    if (!cell(cx, cz).isDry()) {
                        found = true;
                        break outer;
                    }
                }
            }
            anyLakeBandState = (byte) (found ? 1 : -1);
            return found;
        }

        LakeSurface.ShoreCell cell(int cx, int cz) {
            int lx = cx - cxMin;
            int lz = cz - czMin;
            if (lx < 0 || lz < 0 || lx >= coarseW || lz >= coarseH) {
                return lakeSurface.blockCell(cx, cz);
            }
            int idx = lz * coarseW + lx;
            LakeSurface.ShoreCell cached = cells.get(idx);
            if (cached != null) {
                return cached;
            }
            LakeSurface.ShoreCell loaded = lakeSurface.blockCell(cx, cz);
            cells.compareAndSet(idx, null, loaded);
            return loaded;
        }

        boolean contains(int x, int z) {
            int cx = Math.floorDiv(x - originX, cellBlocks);
            int cz = Math.floorDiv(z - originZ, cellBlocks);
            LakeSurface.ShoreCell cell = cell(cx, cz);
            if (cell.isDry()) {
                return false;
            }
            if (cell.isUniformWet()) {
                return true;
            }
            int localIdx = Math.floorMod(z - originZ, cellBlocks) * cellBlocks + Math.floorMod(x - originX, cellBlocks);
            return cell.isWet(localIdx);
        }

        LakeDistance nearestEffectiveLake(
            UkGeoChunkGenerator generator,
            HeightTileWindow heightWindow,
            int x,
            int z,
            int radius,
            ChunkLifecycleMetrics.WaterPlanStats stats
        ) {
            int radiusSquared = radius * radius;
            int bx0 = x - radius;
            int bx1 = x + radius;
            int bz0 = z - radius;
            int bz1 = z + radius;
            int centerCx = Math.floorDiv(x - originX, cellBlocks);
            int centerCz = Math.floorDiv(z - originZ, cellBlocks);
            int[] coarseOffsets = coarseCellOffsets(radius, cellBlocks);

            int bestDistanceSquared = Integer.MAX_VALUE;
            int bestDx = Integer.MAX_VALUE;
            int bestDz = Integer.MAX_VALUE;
            int bestX = Integer.MIN_VALUE;
            int bestZ = Integer.MIN_VALUE;
            int bestSample = 0;

            for (int i = 0; i < coarseOffsets.length; i += 3) {
                int minBoundSq = coarseOffsets[i + 2];
                if (minBoundSq > radiusSquared || minBoundSq > bestDistanceSquared) {
                    break;
                }
                int cx = centerCx + coarseOffsets[i];
                int cz = centerCz + coarseOffsets[i + 1];
                int cellMinX = originX + cx * cellBlocks;
                int cellMaxX = cellMinX + cellBlocks - 1;
                int cellMinZ = originZ + cz * cellBlocks;
                int cellMaxZ = cellMinZ + cellBlocks - 1;

                int xLo = Math.max(cellMinX, bx0);
                int xHi = Math.min(cellMaxX, bx1);
                int zLo = Math.max(cellMinZ, bz0);
                int zHi = Math.min(cellMaxZ, bz1);
                if (xLo > xHi || zLo > zHi) {
                    continue;
                }

                int nearDx = (x < xLo ? xLo : (x > xHi ? xHi : x)) - x;
                int nearDz = (z < zLo ? zLo : (z > zHi ? zHi : z)) - z;
                int cellMinDistSq = nearDx * nearDx + nearDz * nearDz;
                if (cellMinDistSq > radiusSquared || cellMinDistSq > bestDistanceSquared) {
                    continue;
                }
                if (cellMinDistSq == bestDistanceSquared && (zLo - z) > bestDz) {
                    continue;
                }

                LakeSurface.ShoreCell cell = cell(cx, cz);
                if (cell.isDry()) {
                    if (stats != null) {
                        stats.lakeNearestCoarseCellsSkipped++;
                    }
                    continue;
                }

                boolean uniformWet = cell.isUniformWet();
                for (int bz = zLo; bz <= zHi; bz++) {
                    int dz = bz - z;
                    int dzSq = dz * dz;
                    if (dzSq > radiusSquared || dzSq > bestDistanceSquared) {
                        continue;
                    }
                    int rowOffset = (bz - cellMinZ) * cellBlocks - cellMinX;
                    for (int bx = xLo; bx <= xHi; bx++) {
                        int dx = bx - x;
                        int distanceSquared = dx * dx + dzSq;
                        if (distanceSquared == 0 || distanceSquared > radiusSquared) {
                            continue;
                        }
                        if (stats != null) {
                            stats.lakeNearestCandidates++;
                        }
                        if (distanceSquared > bestDistanceSquared
                            || (distanceSquared == bestDistanceSquared && (dz > bestDz || (dz == bestDz && dx >= bestDx)))) {
                            if (stats != null) {
                                stats.lakeNearestPrunedBeforeContains++;
                            }
                            continue;
                        }
                        if (stats != null) {
                            stats.lakeNearestContainsCalls++;
                        }
                        if (!uniformWet && !cell.isWet(rowOffset + bx)) {
                            continue;
                        }
                        int sample = generator.sampleDecimetresOrNodata(heightWindow, bx, bz);
                        if (sample == R16HeightTileLayer.NODATA) {
                            continue;
                        }
                        bestDistanceSquared = distanceSquared;
                        bestDx = dx;
                        bestDz = dz;
                        bestX = bx;
                        bestZ = bz;
                        bestSample = sample;
                    }
                }
            }

            if (bestX == Integer.MIN_VALUE) {
                return LakeDistance.none();
            }
            int water = lakeSurface.waterY(bestX, bestZ);
            int waterSurfaceY = water == LakeSurface.NODATA
                ? generator.rawSurfaceY(heightWindow, bestX, bestZ, bestSample)
                : water;
            return new LakeDistance(Math.sqrt(bestDistanceSquared), waterSurfaceY);
        }

        private static int[] coarseCellOffsets(int radius, int cellBlocks) {
            long key = ((long) radius << 32) | (cellBlocks & 0xFFFFFFFFL);
            return COARSE_OFFSETS.computeIfAbsent(key, ignored -> {
                int cellSpan = (radius + cellBlocks - 1) / cellBlocks + 1;
                java.util.ArrayList<int[]> list = new java.util.ArrayList<>();
                int r2 = radius * radius;
                for (int dcz = -cellSpan; dcz <= cellSpan; dcz++) {
                    int minDz = minAxisDist(dcz, cellBlocks);
                    for (int dcx = -cellSpan; dcx <= cellSpan; dcx++) {
                        int minDx = minAxisDist(dcx, cellBlocks);
                        int boundSq = minDx * minDx + minDz * minDz;
                        if (boundSq <= r2) {
                            list.add(new int[] {dcx, dcz, boundSq});
                        }
                    }
                }
                list.sort((a, b) -> Integer.compare(a[2], b[2]));
                int[] flat = new int[list.size() * 3];
                for (int i = 0; i < list.size(); i++) {
                    int[] e = list.get(i);
                    flat[i * 3] = e[0];
                    flat[i * 3 + 1] = e[1];
                    flat[i * 3 + 2] = e[2];
                }
                return flat;
            });
        }

        private static int minAxisDist(int dc, int cellBlocks) {
            if (dc == 0) {
                return 0;
            }
            return (Math.abs(dc) - 1) * cellBlocks + 1;
        }
    }

    final class LazyRiverSearchIndex {
        private final RuntimeData data;
        private final int chunkMinX;
        private final int chunkMinZ;
        private final boolean enabled;
        private final int minX;
        private final int maxX;
        private final int minZ;
        private final int maxZ;
        private volatile RiverSearchIndex built;
        private boolean skipRecorded;

        LazyRiverSearchIndex(RuntimeData data, int chunkMinX, int chunkMinZ, boolean enabled) {
            this.data = data;
            this.chunkMinX = chunkMinX;
            this.chunkMinZ = chunkMinZ;
            this.enabled = enabled && data != null && data.riverLayer != null;
            if (this.enabled) {
                int radius = LAKE_ARTIFACT_SCAN_RADIUS + riverSearchRadius(data) + 2;
                this.minX = chunkMinX - radius;
                this.maxX = chunkMinX + 15 + radius;
                this.minZ = chunkMinZ - radius;
                this.maxZ = chunkMinZ + 15 + radius;
            } else {
                this.minX = 1;
                this.maxX = 0;
                this.minZ = 1;
                this.maxZ = 0;
            }
        }

        boolean isEnabled() {
            return enabled;
        }

        boolean covers(int x, int z, int radius) {
            return enabled && x - radius >= minX && x + radius <= maxX && z - radius >= minZ && z + radius <= maxZ;
        }

        boolean wasBuilt() {
            return built != null;
        }

        RiverSearchIndex getOrBuild(ChunkLifecycleMetrics.WaterPlanStats stats) {
            RiverSearchIndex current = built;
            if (current != null) {
                return current;
            }
            if (!enabled) {
                return RiverSearchIndex.empty();
            }
            synchronized (this) {
                current = built;
                if (current == null) {
                    current = buildRiverSearchIndex(data, chunkMinX, chunkMinZ, stats, true);
                    built = current;
                }
                return current;
            }
        }

        void finishChunk(ChunkLifecycleMetrics.WaterPlanStats stats) {
            if (stats != null && built == null && !skipRecorded) {
                skipRecorded = true;
                stats.riverIndexSkipped++;
            }
        }
    }

    static final class RiverSearchIndex {
        private static final RiverSearchIndex EMPTY = new RiverSearchIndex(1, 0, 1, 0, List.of());

        private final int minX;
        private final int maxX;
        private final int minZ;
        private final int maxZ;
        private final List<RiverSample> samples;

        private RiverSearchIndex(int minX, int maxX, int minZ, int maxZ, List<RiverSample> samples) {
            this.minX = minX;
            this.maxX = maxX;
            this.minZ = minZ;
            this.maxZ = maxZ;
            this.samples = samples;
        }

        static RiverSearchIndex empty() {
            return EMPTY;
        }

        boolean covers(int x, int z, int radius) {
            return x - radius >= minX && x + radius <= maxX && z - radius >= minZ && z + radius <= maxZ;
        }

        int sampleCount() {
            return samples.size();
        }

        boolean isEmpty() {
            return samples.isEmpty();
        }
    }

    private record RiverSample(int x, int z, int score, int halfWidth) {
    }

    private record NearestRiverKey(int x, int z, int radius) {
    }

    private record NearRiverMaskKey(int x, int z, int radius) {
    }

    private record SurfaceSlopeKey(int x, int z, int centerSurfaceY) {
    }

    private record HeightDistanceKey(int x, int z, int radius, int step, boolean water, boolean refine) {
    }

    private record BaseQueryKey(int x, int z, int minBuildY) {
    }

    private record BaseColumnPlan(int surfaceY, int vegetationClass, RiverShape river, BlockState surfaceRock, BlockState exposedSurfaceRock) {
    }

    int sampleVegetationClass(RuntimeData data, int x, int z) {
        if (data.vegetationLayer == null) {
            return 0;
        }
        return data.vegetationLayer.sampleOrDefault(x, z, 0);
    }

    /**
     * What covers this land column, see {@link RockCover}. Null when the dataset has no greenness
     * layer: the caller then keeps the older rule based on in-game steepness and rock type.
     */
    RockCover.Cover groundCover(RuntimeData data, HeightTileWindow heightWindow, int x, int z, int vegetationClass) {
        if (data.greennessLayer == null) {
            return null;
        }
        int step = RockCover.SLOPE_STEP;
        double slope = RockCover.slopeDegrees(
            landMetres(data, heightWindow, x - step, z), landMetres(data, heightWindow, x + step, z),
            landMetres(data, heightWindow, x, z - step), landMetres(data, heightWindow, x, z + step));
        return RockCover.cover(x, z, data.greennessLayer.sampleOrDefault(x, z, 0), slope,
            landMetres(data, heightWindow, x, z), vegetationClass, isNearSea(data, heightWindow, x, z));
    }

    /** Real height in metres; sea counts as 0. */
    private static double landMetres(RuntimeData data, HeightTileWindow heightWindow, int x, int z) {
        return Math.max(0, HeightTileWindow.sampleDecimetresOrNodata(heightWindow, data.height, x, z)) / 10.0;
    }

    private static boolean isNearSea(RuntimeData data, HeightTileWindow heightWindow, int x, int z) {
        int step = RockCover.COAST_REACH / 2;
        for (int dz = -RockCover.COAST_REACH; dz <= RockCover.COAST_REACH; dz += step) {
            for (int dx = -RockCover.COAST_REACH; dx <= RockCover.COAST_REACH; dx += step) {
                if (HeightTileWindow.sampleDecimetresOrNodata(heightWindow, data.height, x + dx, z + dz) <= 0) {
                    return true;
                }
            }
        }
        return false;
    }

    boolean hasHeightData(RuntimeData data, HeightTileWindow heightWindow, int x, int z) {
        return hasHeightData(data, heightWindow, x, z, null);
    }

    static final class LazyCombinedWaterField {
        private final UkGeoChunkGenerator generator;
        private final RuntimeData data;
        private final HeightTileWindow heightWindow;
        private final int chunkMinX;
        private final int chunkMinZ;
        private final ChunkLakeWindow chunkLakeWindow;
        private final LazyRiverSearchIndex lazyRiverSearchIndex;
        private volatile CombinedWaterField built;

        LazyCombinedWaterField(
            UkGeoChunkGenerator generator,
            RuntimeData data,
            HeightTileWindow heightWindow,
            int chunkMinX,
            int chunkMinZ,
            ChunkLakeWindow chunkLakeWindow,
            LazyRiverSearchIndex lazyRiverSearchIndex
        ) {
            this.generator = generator;
            this.data = data;
            this.heightWindow = heightWindow;
            this.chunkMinX = chunkMinX;
            this.chunkMinZ = chunkMinZ;
            this.chunkLakeWindow = chunkLakeWindow;
            this.lazyRiverSearchIndex = lazyRiverSearchIndex;
        }

        boolean covers(int x, int z) {
            return x >= chunkMinX && x < chunkMinX + 16 && z >= chunkMinZ && z < chunkMinZ + 16;
        }

        CombinedWaterField getOrBuild(ChunkLifecycleMetrics.WaterPlanStats stats) {
            CombinedWaterField existing = built;
            if (existing != null) {
                return existing;
            }
            long chunkKey = cacheKey(chunkMinX >> 4, chunkMinZ >> 4);
            CombinedWaterField fromGlobal = generator.chunkWaterFieldCache.get(chunkKey);
            if (fromGlobal != null) {
                built = fromGlobal;
                return fromGlobal;
            }
            synchronized (this) {
                existing = built;
                if (existing != null) {
                    return existing;
                }
                HeightTileWindow fieldHw = (heightWindow != null
                    && heightWindow.coversBox(chunkMinX - CombinedWaterField.OUTER_HALO, chunkMinZ - CombinedWaterField.OUTER_HALO,
                        chunkMinX + 15 + CombinedWaterField.OUTER_HALO, chunkMinZ + 15 + CombinedWaterField.OUTER_HALO))
                    ? heightWindow
                    : null;
                CombinedWaterField created = CombinedWaterField.build(
                    generator, data, fieldHw, chunkMinX, chunkMinZ, chunkLakeWindow, lazyRiverSearchIndex, stats
                );
                generator.chunkWaterFieldCache.putIfAbsent(chunkKey, created);
                built = created;
                return created;
            }
        }
    }

    /**
     * Reusable per-chunk combined (River U Lake) water and shoreline field.
     *
     * <p>Evaluates base lake and river masks on a 70x70 world window (chunk +/- 27),
     * bridges 1..3-block GIS seams where rivers meet lakes on the inner 64x64 window
     * (chunk +/- 24), resolves coherent water-surface elevations across junctions,
     * and computes exact 2-pass 2D Euclidean distance transforms for both wet-basin
     * bathymetry and the single unified external shoreline.
     */
    static final class CombinedWaterField {
        static final byte KIND_DRY = 0;
        static final byte KIND_LAKE = 1;
        static final byte KIND_RIVER = 2;
        static final byte KIND_BRIDGED_MOUTH = 3;
        static final byte KIND_OCEAN = 4;

        static final int INNER_HALO = 24;
        static final int GAP_BRIDGE_RADIUS = 3;
        static final int OUTER_HALO = INNER_HALO + GAP_BRIDGE_RADIUS; // 27
        private static final int INNER_SIZE = 16 + INNER_HALO * 2; // 64
        private static final int OUTER_SIZE = 16 + OUTER_HALO * 2; // 70
        private static final int INF_DIST_SQ = 1_000_000;
        private static final double OCEAN_MOUTH_BLEND_RADIUS = RiverOceanTransition.DEFAULT_BLEND_RADIUS;
        private static final int OCEAN_DIST_INF = 1_000_000;
        /**
         * Scaled distance cutoff for ocean-mouth BFS (blocks × 1000).
         * Must stay ≥ {@link RiverOceanTransition#mouthBlendSpan} max (40.0) so wide tidal
         * mouths keep full estuary weight; do not lower to 15k — that clipped wide mouths.
         * BFS already stops at this cutoff; further pruning would change blend reach.
         */
        private static final int OCEAN_DIST_CUTOFF = 40_000;
        private static final int SEED_DRY = 0;
        private static final int SEED_SHAPED_WATER = 1;
        private static final int SEED_ANY_WATER = 3;
        /** Beach inputs cover the chunk plus this border, matching the planner's surface grid. */
        static final int BEACH_BORDER = 4;
        static final int BEACH_SIZE = 16 + BEACH_BORDER * 2;
        private static final int BEACH_BOX_RADIUS = 8;
        private static final int BEACH_ESTUARY_CELLS = 6;
        // Unused: vanilla-style beaches are coast-only (no lake/pond/riverbank sand).
        private static final int BEACH_LAKE_LARGE_CELLS = 250;
        private static final int BEACH_LAKE_POND_CELLS = 25;
        private static final int BEACH_RIVER_MIN_CELLS = 8;
        private static final int SAT_SIZE = INNER_SIZE + 1;

        private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

        private static final class Scratch {
            final byte[] kindOuter = new byte[OUTER_SIZE * OUTER_SIZE];
            final short[] waterOuter = new short[OUTER_SIZE * OUTER_SIZE];
            final byte[] kindInner = new byte[INNER_SIZE * INNER_SIZE];
            final short[] waterInner = new short[INNER_SIZE * INNER_SIZE];
            final float[] mouthWeightInner = new float[INNER_SIZE * INNER_SIZE];
            final float[] oceanWeightInner = new float[INNER_SIZE * INNER_SIZE];
            final int[] oceanDistScaled = new int[INNER_SIZE * INNER_SIZE];
            final int[] bfsQueue = new int[INNER_SIZE * INNER_SIZE * 2];
            final boolean[] inQueue = new boolean[INNER_SIZE * INNER_SIZE];
            final int[] colDistSq = new int[INNER_SIZE * INNER_SIZE];
            final int[] colBestZ = new int[INNER_SIZE * INNER_SIZE];
            final int[] outDistSq = new int[INNER_SIZE * INNER_SIZE];
            final int[] outBestIdx = new int[INNER_SIZE * INNER_SIZE];
            final int[] satOcean = new int[SAT_SIZE * SAT_SIZE];
            final int[] satLake = new int[SAT_SIZE * SAT_SIZE];
            final int[] satRiver = new int[SAT_SIZE * SAT_SIZE];
            final int[] lakeCompId = new int[INNER_SIZE * INNER_SIZE];
            final int[] lakeCompSize = new int[INNER_SIZE * INNER_SIZE];
            final int[] envV = new int[INNER_SIZE];
            final double[] envZ = new double[INNER_SIZE + 1];
        }

        private final int chunkMinX;
        private final int chunkMinZ;
        private final byte[] kind;
        private final short[] waterY;
        private final byte[] nearestWetKind;
        private final float[] shoreOrBankDist;
        private final float[] lakeMouthWeight;
        private final float[] oceanMouthWeight;
        // Beach inputs on the chunk +/- BEACH_BORDER grid: distance to the nearest water cell of any
        // kind, that water body's class, surface elevation and size factor. Null when the window has no water.
        private final BeachGrid beach;

        record BeachGrid(float[] dist, byte[] body, short[] waterY, byte[] scalePct) {
        }

        private CombinedWaterField(
            int chunkMinX,
            int chunkMinZ,
            byte[] kind,
            short[] waterY,
            byte[] nearestWetKind,
            float[] shoreOrBankDist,
            float[] lakeMouthWeight,
            float[] oceanMouthWeight,
            BeachGrid beach
        ) {
            this.chunkMinX = chunkMinX;
            this.chunkMinZ = chunkMinZ;
            this.kind = kind;
            this.waterY = waterY;
            this.nearestWetKind = nearestWetKind;
            this.shoreOrBankDist = shoreOrBankDist;
            this.lakeMouthWeight = lakeMouthWeight;
            this.oceanMouthWeight = oceanMouthWeight;
            this.beach = beach;
        }

        BeachGrid beachGrid() {
            return beach;
        }

        int localIndex(int worldX, int worldZ) {
            return (worldZ - chunkMinZ) * 16 + (worldX - chunkMinX);
        }

        byte kind(int localIdx) {
            return kind[localIdx];
        }

        int waterY(int localIdx) {
            return waterY[localIdx];
        }

        byte nearestWetKind(int localIdx) {
            return nearestWetKind[localIdx];
        }

        float shoreOrBankDistance(int localIdx) {
            return shoreOrBankDist[localIdx];
        }

        float lakeMouthWeight(int localIdx) {
            return lakeMouthWeight[localIdx];
        }

        float oceanMouthWeight(int localIdx) {
            return oceanMouthWeight[localIdx];
        }

        /** Bowl edge distance; equals the unified shore/bank distance. */
        float channelEdgeDistance(int localIdx) {
            return shoreOrBankDist[localIdx];
        }

        static CombinedWaterField build(
            UkGeoChunkGenerator generator,
            RuntimeData data,
            HeightTileWindow heightWindow,
            int chunkMinX,
            int chunkMinZ,
            ChunkLakeWindow chunkLakeWindow,
            LazyRiverSearchIndex lazyRiverSearchIndex,
            ChunkLifecycleMetrics.WaterPlanStats stats
        ) {
            Scratch s = SCRATCH.get();
            byte[] kind70 = s.kindOuter;
            short[] water70 = s.waterOuter;
            int minOuterX = chunkMinX - OUTER_HALO;
            int minOuterZ = chunkMinZ - OUTER_HALO;

            boolean hasAnyLake = false;
            boolean hasAnyRiver = false;
            boolean hasAnyOcean = false;
            boolean lakeCouldExist = generator.lakeSurface != null
                && (chunkLakeWindow == null || hasAnyWetInLakeWindow(chunkLakeWindow, minOuterX, minOuterZ, OUTER_SIZE));

            WaterShapeCache helperCache = lazyRiverSearchIndex != null
                ? new WaterShapeCache(lazyRiverSearchIndex, chunkLakeWindow, null, stats)
                : null;

            // Pass 1: Evaluate represented ocean, lake, and river masks on 70x70 world window.
            for (int oz = 0; oz < OUTER_SIZE; oz++) {
                int wz = minOuterZ + oz;
                int row = oz * OUTER_SIZE;
                for (int ox = 0; ox < OUTER_SIZE; ox++) {
                    int wx = minOuterX + ox;
                    int idx = row + ox;
                    kind70[idx] = KIND_DRY;
                    water70[idx] = 0;

                    R16HeightTileLayer.HeightSampleState hState = sampleHeightStateSafe(heightWindow, data, wx, wz);
                    if (hState.isRepresentedOcean()) {
                        kind70[idx] = KIND_OCEAN;
                        water70[idx] = (short) generator.seaLevelY;
                        hasAnyOcean = true;
                        continue;
                    }
                    if (hState != R16HeightTileLayer.HeightSampleState.VALID) {
                        // Missing, empty, corrupt, or out-of-bounds height data must never silently become valid ocean.
                        continue;
                    }

                    int dm = sampleDecimetresSafe(heightWindow, data, wx, wz);
                    if (dm == R16HeightTileLayer.NODATA) {
                        continue;
                    }

                    if (lakeCouldExist) {
                        boolean isLake = chunkLakeWindow != null && chunkLakeWindow.covers(wx, wz, 0)
                            ? chunkLakeWindow.contains(wx, wz)
                            : generator.lakeSurface.contains(wx, wz);
                        if (isLake) {
                            int wy = generator.lakeSurface.waterY(wx, wz);
                            if (wy == LakeSurface.NODATA) {
                                wy = generator.rawSurfaceY(wx, wz, dm);
                            }
                            kind70[idx] = KIND_LAKE;
                            water70[idx] = (short) wy;
                            hasAnyLake = true;
                            continue;
                        }
                    }

                    // WG3.8 refined: non-emergent DEM is ocean only when dm<=0, river-claimed, or
                    // near true NODATA open sea (micro-heights in ocean). Inland positive
                    // non-emergent floodplain shelves stay KIND_DRY (flat dry at sea level).
                    if (!generator.isEffectiveDryLand(heightWindow, data, wx, wz)) {
                        if (dm <= 0
                            || generator.hasActiveRiverWetClaim(data, wx, wz, helperCache)
                            || generator.nearOpenOceanNodata(heightWindow, data, wx, wz)) {
                            kind70[idx] = KIND_OCEAN;
                            water70[idx] = (short) generator.seaLevelY;
                            hasAnyOcean = true;
                        }
                        continue;
                    }

                    if (data != null && data.riverStationsEnabled) {
                        int reachId = generator.riverReachIdAt(data, wx, wz);
                        if (reachId != 0) {
                            int rawWater = generator.riverWaterYRaw(data, wx, wz);
                            if (rawWater != RiverStationColumn.WATER_NODATA
                                && isBaseWetRiverCell(generator, data, wx, wz, helperCache)) {
                                // Highland canyon safeguard. A short drop (baked plane falls faster than the cliff) stays
                                // wet with water following the capped bed, so the cascade has no dry gap; deeper is a
                                // mismatched corridor and stays dry.
                                if (dm >= 1350 || rawWater >= RiverBankFit.MOUNTAIN_SURFACE_MIN - 8) {
                                    int surfY = generator.computeSurfaceY(data, heightWindow, wx, wz);
                                    if (surfY >= RiverBankFit.MOUNTAIN_SURFACE_MIN
                                        && RiverBankFit.capBedIncision(surfY, rawWater - 1) >= rawWater) {
                                        if (surfY - rawWater > MAX_CASCADE_DROP) {
                                            continue;
                                        }
                                        rawWater = surfY - RiverBankFit.MOUNTAIN_TOTAL_INCISION + 1;
                                    }
                                }
                                kind70[idx] = KIND_RIVER;
                                water70[idx] = (short) rawWater;
                                hasAnyRiver = true;
                            }
                        }
                    }
                }
            }

            // Pass 2: Copy onto 64x64 inner window and bridge 1..3-block GIS gaps between rivers and lakes.
            byte[] kind64 = s.kindInner;
            short[] water64 = s.waterInner;
            float[] mouthW64 = s.mouthWeightInner;
            float[] oceanW64 = s.oceanWeightInner;
            java.util.Arrays.fill(mouthW64, 0.0f);
            java.util.Arrays.fill(oceanW64, 0.0f);
            int minInnerX = chunkMinX - INNER_HALO;
            int minInnerZ = chunkMinZ - INNER_HALO;
            boolean hasAnyShapedWater = false;
            boolean hasAnyDry = false;

            for (int iz = 0; iz < INNER_SIZE; iz++) {
                int oz = iz + GAP_BRIDGE_RADIUS;
                int row64 = iz * INNER_SIZE;
                int row70 = oz * OUTER_SIZE;
                for (int ix = 0; ix < INNER_SIZE; ix++) {
                    int ox = ix + GAP_BRIDGE_RADIUS;
                    int i64 = row64 + ix;
                    int i70 = row70 + ox;
                    byte k = kind70[i70];
                    if (k != KIND_DRY) {
                        kind64[i64] = k;
                        short resolvedW = water70[i70];
                        if (k == KIND_RIVER) {
                            boolean touchesDry = kind70[i70 - 1] == KIND_DRY || kind70[i70 + 1] == KIND_DRY
                                || kind70[i70 - OUTER_SIZE] == KIND_DRY || kind70[i70 + OUTER_SIZE] == KIND_DRY;
                            if (touchesDry) {
                                int lowerCount = 0;
                                int minLowerW = resolvedW;
                                for (int dz = -1; dz <= 1; dz++) {
                                    int r70 = (oz + dz) * OUTER_SIZE + ox;
                                    for (int dx = -1; dx <= 1; dx++) {
                                        if (dx == 0 && dz == 0) {
                                            continue;
                                        }
                                        if (kind70[r70 + dx] != KIND_DRY && water70[r70 + dx] < resolvedW - 1) {
                                            lowerCount++;
                                            minLowerW = Math.min(minLowerW, water70[r70 + dx]);
                                        }
                                    }
                                }
                                if (lowerCount >= 2) {
                                    int wx = minInnerX + ix;
                                    int wz = minInnerZ + iz;
                                    int dmHere = sampleDecimetresSafe(heightWindow, data, wx, wz);
                                    int dmWest = sampleDecimetresSafe(heightWindow, data, wx - 1, wz);
                                    if (dmHere != R16HeightTileLayer.NODATA && dmWest != R16HeightTileLayer.NODATA
                                        && Math.abs(dmHere - dmWest) <= 20) {
                                        resolvedW = (short) (minLowerW + 1);
                                    }
                                }
                            }
                        }
                        water64[i64] = resolvedW;
                        if (k != KIND_OCEAN) {
                            hasAnyShapedWater = true;
                        }
                        continue;
                    }
                    if (hasAnyRiver && hasAnyLake) {
                        int minLakeD2 = INF_DIST_SQ;
                        int nearestLakeY = 0;
                        int minRiverD2 = INF_DIST_SQ;
                        int nearestRiverY = 0;
                        for (int dz = -GAP_BRIDGE_RADIUS; dz <= GAP_BRIDGE_RADIUS; dz++) {
                            int r70 = (oz + dz) * OUTER_SIZE + ox;
                            for (int dx = -GAP_BRIDGE_RADIUS; dx <= GAP_BRIDGE_RADIUS; dx++) {
                                int d2 = dx * dx + dz * dz;
                                if (d2 == 0 || d2 > GAP_BRIDGE_RADIUS * GAP_BRIDGE_RADIUS) {
                                    continue;
                                }
                                byte nk = kind70[r70 + dx];
                                if (nk == KIND_LAKE && d2 < minLakeD2) {
                                    minLakeD2 = d2;
                                    nearestLakeY = water70[r70 + dx];
                                } else if (nk == KIND_RIVER && d2 < minRiverD2) {
                                    minRiverD2 = d2;
                                    nearestRiverY = water70[r70 + dx];
                                }
                            }
                        }
                        if (minRiverD2 <= 9 && minLakeD2 <= 9) {
                            double dL = Math.sqrt(minLakeD2);
                            double dR = Math.sqrt(minRiverD2);
                            if (dL + dR <= 4.5) {
                                int wx = minInnerX + ix;
                                int wz = minInnerZ + iz;
                                if (sampleHeightStateSafe(heightWindow, data, wx, wz) == R16HeightTileLayer.HeightSampleState.VALID) {
                                    int surfY = generator.computeSurfaceY(data, heightWindow, wx, wz);
                                    int maxRefWater = Math.max(nearestLakeY, nearestRiverY);
                                    if (generator.riverReachIdAt(data, wx, wz) != 0 || surfY <= maxRefWater + 3) {
                                        kind64[i64] = KIND_BRIDGED_MOUTH;
                                        water64[i64] = (short) nearestLakeY;
                                        mouthW64[i64] = 1.0f;
                                        hasAnyShapedWater = true;
                                        continue;
                                    }
                                }
                            }
                        }
                    }
                    kind64[i64] = KIND_DRY;
                    water64[i64] = 0;
                    hasAnyDry = true;
                }
            }

            // Pass 4d: beach inputs from Pass 2 water (before mouth/ocean level blending, which is
            // only provably chunk-independent nearer the chunk than beach seeds can lie).
            BeachGrid beach = hasAnyShapedWater || hasAnyOcean
                ? computeBeachGrid(generator, data, heightWindow, generator.seaLevelY, kind64, water64, minInnerX, minInnerZ, s)
                : null;

            byte[] outKind = new byte[256];
            short[] outWaterY = new short[256];
            byte[] outNearestWetKind = new byte[256];
            float[] outDist = new float[256];
            float[] outMouthWeight = new float[256];
            float[] outOceanWeight = new float[256];

            if (!hasAnyShapedWater) {
                for (int lz = 0; lz < 16; lz++) {
                    int row64 = (INNER_HALO + lz) * INNER_SIZE;
                    for (int lx = 0; lx < 16; lx++) {
                        int outIdx = lz * 16 + lx;
                        int i64 = row64 + INNER_HALO + lx;
                        byte k = kind64[i64];
                        outKind[outIdx] = k;
                        if (k == KIND_OCEAN) {
                            outWaterY[outIdx] = water64[i64];
                            outNearestWetKind[outIdx] = KIND_OCEAN;
                        } else {
                            outNearestWetKind[outIdx] = KIND_DRY;
                        }
                        outDist[outIdx] = 32.0f;
                    }
                }
                return new CombinedWaterField(
                    chunkMinX, chunkMinZ, outKind, outWaterY, outNearestWetKind, outDist, outMouthWeight, outOceanWeight,
                    beach
                );
            }

            // Pass 3a: Resolve coherent water-surface elevation on wet river cells near lakes
            // across [chunkMinX - 9 .. chunkMinX + 24] (all cells reachable by chunk + 8-block bank Voronoi).
            if (generator.lakeSurface != null && hasAnyRiver
                && (hasAnyLake || (chunkLakeWindow != null && hasAnyWetInLakeWindow(chunkLakeWindow, chunkMinX - 41, chunkMinZ - 41, 16 + 82)))) {
                int rMin = INNER_HALO - 9;
                int rMax = INNER_HALO + 15 + 9;
                for (int iz = rMin; iz <= rMax; iz++) {
                    int wz = minInnerZ + iz;
                    int row64 = iz * INNER_SIZE;
                    for (int ix = rMin; ix <= rMax; ix++) {
                        int i64 = row64 + ix;
                        if (kind64[i64] != KIND_RIVER) {
                            continue;
                        }
                        int wx = minInnerX + ix;
                        resolveRiverMouthWaterAndWeight(
                            generator, data, heightWindow, chunkLakeWindow, wx, wz, water64[i64], water64, mouthW64, i64
                        );
                    }
                }
            }

            // Pass 3b: Smoothly transition ocean-connected rivers and tidal estuary lakes to seaLevelY.
            // Evaluated on [1..62] with cutoff 15.0 blocks so all cells in [15..48] (chunk + 8-block bank reach)
            // are provably world-coordinate deterministic across chunk and tile boundaries.
            if (hasAnyOcean) {
                blendOceanConnectedWaterToSeaLevel(generator.seaLevelY, kind64, water64, oceanW64, s);
            }

            // Pass 4a: Exact 2D EDT to DRY land cells (Mask B: wet-cell bathymetry; KIND_OCEAN is wet, never a dry bank).
            int[] dryDistSq = s.outDistSq;
            if (hasAnyDry) {
                computeExactVoronoiEdt(kind64, SEED_DRY, minInnerX, minInnerZ, s, dryDistSq, s.outBestIdx);
            } else {
                java.util.Arrays.fill(dryDistSq, INNER_HALO * INNER_HALO);
            }

            for (int lz = 0; lz < 16; lz++) {
                int iz = INNER_HALO + lz;
                int row64 = iz * INNER_SIZE;
                for (int lx = 0; lx < 16; lx++) {
                    int ix = INNER_HALO + lx;
                    int i64 = row64 + ix;
                    int outIdx = lz * 16 + lx;
                    byte k = kind64[i64];
                    outKind[outIdx] = k;
                    if (k != KIND_DRY) {
                        outWaterY[outIdx] = water64[i64];
                        outNearestWetKind[outIdx] = k;
                        double d = Math.min(INNER_HALO, Math.sqrt(dryDistSq[i64]));
                        outDist[outIdx] = (float) d;
                        outMouthWeight[outIdx] = mouthW64[i64];
                        outOceanWeight[outIdx] = oceanW64[i64];
                    }
                }
            }

            // Pass 4b: Exact 2D Voronoi EDT to shaped surface water (Mask C: KIND_LAKE, KIND_RIVER, KIND_BRIDGED_MOUTH;
            // excludes KIND_OCEAN so dry coastal cliffs and normal beaches remain owned by shoreSurfaceY).
            if (hasAnyDry) {
                int[] wetDistSq = s.outDistSq;
                int[] nearestWetIdx = s.outBestIdx;
                computeExactVoronoiEdt(kind64, SEED_SHAPED_WATER, minInnerX, minInnerZ, s, wetDistSq, nearestWetIdx);
                for (int lz = 0; lz < 16; lz++) {
                    int iz = INNER_HALO + lz;
                    int row64 = iz * INNER_SIZE;
                    for (int lx = 0; lx < 16; lx++) {
                        int outIdx = lz * 16 + lx;
                        if (outKind[outIdx] != KIND_DRY) {
                            continue;
                        }
                        int i64 = row64 + INNER_HALO + lx;
                        int d2 = wetDistSq[i64];
                        int wIdx = nearestWetIdx[i64];
                        outDist[outIdx] = d2 >= INF_DIST_SQ ? 32.0f : (float) Math.sqrt(d2);
                        if (wIdx >= 0) {
                            outWaterY[outIdx] = water64[wIdx];
                            outNearestWetKind[outIdx] = kind64[wIdx];
                            outOceanWeight[outIdx] = oceanW64[wIdx];
                        }
                    }
                }
            }

            return new CombinedWaterField(
                chunkMinX, chunkMinZ, outKind, outWaterY, outNearestWetKind, outDist, outMouthWeight, outOceanWeight,
                beach
            );
        }

        private static BeachGrid computeBeachGrid(
            UkGeoChunkGenerator generator,
            RuntimeData data,
            HeightTileWindow heightWindow,
            int seaLevelY,
            byte[] kind64,
            short[] water64,
            int minInnerX,
            int minInnerZ,
            Scratch s
        ) {
            int[] satO = s.satOcean;
            int[] satL = s.satLake;
            int[] satR = s.satRiver;
            for (int iz = 0; iz < INNER_SIZE; iz++) {
                int rowO = 0;
                int rowL = 0;
                int rowR = 0;
                for (int ix = 0; ix < INNER_SIZE; ix++) {
                    byte k = kind64[iz * INNER_SIZE + ix];
                    rowO += k == KIND_OCEAN ? 1 : 0;
                    rowL += k == KIND_LAKE ? 1 : 0;
                    rowR += k == KIND_RIVER || k == KIND_BRIDGED_MOUTH ? 1 : 0;
                    int si = (iz + 1) * SAT_SIZE + ix + 1;
                    satO[si] = satO[si - SAT_SIZE] + rowO;
                    satL[si] = satL[si - SAT_SIZE] + rowL;
                    satR[si] = satR[si - SAT_SIZE] + rowR;
                }
            }
            float reach = ShoreBeach.MAX_WIDTH + ShoreBeach.CLOSE_GAP + 0.5f;
            int base = INNER_HALO - BEACH_BORDER;
            int reachCells = (int) Math.ceil(reach);
            int r0 = Math.max(0, base - reachCells);
            int r1 = Math.min(INNER_SIZE, base + BEACH_SIZE + reachCells);
            int wetNear = boxSum(satO, r0, r0, r1, r1) + boxSum(satL, r0, r0, r1, r1) + boxSum(satR, r0, r0, r1, r1);
            int w1 = base + BEACH_SIZE;
            int wetInWindow = boxSum(satO, base, base, w1, w1) + boxSum(satL, base, base, w1, w1)
                + boxSum(satR, base, base, w1, w1);
            if (wetNear == 0 || wetInWindow == BEACH_SIZE * BEACH_SIZE) {
                // No water within beach reach, or no dry column to sand: the grid could only say "no beach".
                return null;
            }
            labelLakeComponents(kind64, s);
            int[] distSq = s.outDistSq;
            int[] bestIdx = s.outBestIdx;
            computeExactVoronoiEdt(kind64, SEED_ANY_WATER, minInnerX, minInnerZ, s, distSq, bestIdx);
            int cells = BEACH_SIZE * BEACH_SIZE;
            float[] dist = new float[cells];
            byte[] body = new byte[cells];
            short[] waterY = new short[cells];
            byte[] scalePct = new byte[cells];
            for (int gz = 0; gz < BEACH_SIZE; gz++) {
                for (int gx = 0; gx < BEACH_SIZE; gx++) {
                    int gi = gz * BEACH_SIZE + gx;
                    int i64 = (base + gz) * INNER_SIZE + base + gx;
                    int d2 = distSq[i64];
                    float d = d2 >= INF_DIST_SQ ? ShoreBeach.NO_WATER : (float) Math.sqrt(d2);
                    dist[gi] = d;
                    int seed = bestIdx[i64];
                    if (d > reach || seed < 0) {
                        continue;
                    }
                    int sz = seed / INNER_SIZE;
                    int sx = seed - sz * INNER_SIZE;
                    int x0 = Math.max(0, sx - BEACH_BOX_RADIUS);
                    int x1 = Math.min(INNER_SIZE, sx + BEACH_BOX_RADIUS + 1);
                    int z0 = Math.max(0, sz - BEACH_BOX_RADIUS);
                    int z1 = Math.min(INNER_SIZE, sz + BEACH_BOX_RADIUS + 1);
                    int ocean = boxSum(satO, x0, z0, x1, z1);
                    int lake = boxSum(satL, x0, z0, x1, z1);
                    int river = boxSum(satR, x0, z0, x1, z1);
                    int total = ocean + lake + river;
                    byte k = kind64[seed];
                    byte b;
                    double scale;
                    if (k == KIND_OCEAN) {
                        // Flooded micro-heights / non-emergent positive DEM are KIND_OCEAN but must
                        // not grow open-coast/estuary sand inland along contour ridges.
                        int seedWx = minInnerX + sx;
                        int seedWz = minInnerZ + sz;
                        R16HeightTileLayer.HeightSampleState seedState = sampleHeightStateSafe(heightWindow, data, seedWx, seedWz);
                        int seedDm = sampleDecimetresSafe(heightWindow, data, seedWx, seedWz);
                        if ((seedState == R16HeightTileLayer.HeightSampleState.VALID && seedDm > 0)
                            || generator.isFenlandColumn(heightWindow, data, seedWx, seedWz,
                                rawDecimetresSafe(heightWindow, data, seedWx, seedWz), null)) {
                            // Positive micro-heights and inland fen pools: no open-coast/estuary sand.
                            b = ShoreBeach.BODY_NONE;
                            scale = 0.0;
                        } else {
                            // dm == NODATA or dm <= 0: true sea / zero DEM (OPEN_COAST or ESTUARY)
                            b = river >= BEACH_ESTUARY_CELLS ? ShoreBeach.BODY_ESTUARY : ShoreBeach.BODY_OPEN_COAST;
                            scale = (total - 40) / 100.0;
                        }
                    } else if (ocean >= BEACH_ESTUARY_CELLS) {
                        b = ShoreBeach.BODY_ESTUARY;
                        scale = (total - 40) / 100.0;
                    } else {
                        // Vanilla: BEACH only on continentalness coasts; rivers/lakes stay grass/dirt.
                        b = ShoreBeach.BODY_NONE;
                        scale = 0.0;
                    }
                    body[gi] = b;
                    waterY[gi] = k == KIND_OCEAN ? (short) seaLevelY : water64[seed];
                    scalePct[gi] = (byte) Math.round(Math.clamp(scale, 0.0, 1.0) * 100.0);
                }
            }
            return new BeachGrid(dist, body, waterY, scalePct);
        }

        private static final int[][] LAKE_COMP_CARDINALS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

        /** 4-connected flood-fill of KIND_LAKE cells; writes component id and size onto every lake cell. */
        private static void labelLakeComponents(byte[] kind64, Scratch s) {
            int[] compId = s.lakeCompId;
            int[] compSize = s.lakeCompSize;
            int[] queue = s.bfsQueue;
            boolean[] inQueue = s.inQueue;
            java.util.Arrays.fill(compId, -1);
            java.util.Arrays.fill(compSize, 0);
            java.util.Arrays.fill(inQueue, false);
            int nextId = 0;
            for (int start = 0; start < kind64.length; start++) {
                if (kind64[start] != KIND_LAKE || compId[start] >= 0) {
                    continue;
                }
                int head = 0;
                int tail = 0;
                queue[tail++] = start;
                inQueue[start] = true;
                int count = 0;
                while (head < tail) {
                    int idx = queue[head++];
                    compId[idx] = nextId;
                    count++;
                    int z = idx / INNER_SIZE;
                    int x = idx - z * INNER_SIZE;
                    for (int[] off : LAKE_COMP_CARDINALS) {
                        int nx = x + off[0];
                        int nz = z + off[1];
                        if (nx < 0 || nz < 0 || nx >= INNER_SIZE || nz >= INNER_SIZE) {
                            continue;
                        }
                        int nidx = nz * INNER_SIZE + nx;
                        if (kind64[nidx] != KIND_LAKE || inQueue[nidx] || compId[nidx] >= 0) {
                            continue;
                        }
                        inQueue[nidx] = true;
                        queue[tail++] = nidx;
                    }
                }
                for (int i = 0; i < tail; i++) {
                    int idx = queue[i];
                    compSize[idx] = count;
                    inQueue[idx] = false;
                }
                nextId++;
            }
        }

        private static int boxSum(int[] sat, int x0, int z0, int x1, int z1) {
            return sat[z1 * SAT_SIZE + x1] - sat[z0 * SAT_SIZE + x1] - sat[z1 * SAT_SIZE + x0] + sat[z0 * SAT_SIZE + x0];
        }

        private static void blendOceanConnectedWaterToSeaLevel(
            int seaLevelY,
            byte[] kind64,
            short[] water64,
            float[] oceanW64,
            Scratch s
        ) {
            int[] dist = s.oceanDistScaled;
            int[] queue = s.bfsQueue;
            boolean[] inQueue = s.inQueue;
            java.util.Arrays.fill(dist, OCEAN_DIST_INF);
            java.util.Arrays.fill(inQueue, false);
            int qMask = queue.length - 1;
            int head = 0;
            int tail = 0;

            for (int iz = 1; iz < INNER_SIZE - 1; iz++) {
                int row = iz * INNER_SIZE;
                for (int ix = 1; ix < INNER_SIZE - 1; ix++) {
                    int idx = row + ix;
                    if (kind64[idx] != KIND_OCEAN) {
                        continue;
                    }
                    dist[idx] = 0;
                    boolean touchesShapedWater = false;
                    outerNbr:
                    for (int dz = -1; dz <= 1; dz++) {
                        int nr = (iz + dz) * INNER_SIZE + ix;
                        for (int dx = -1; dx <= 1; dx++) {
                            if (dx == 0 && dz == 0) {
                                continue;
                            }
                            int nIdx = nr + dx;
                            if (canPropagateOceanBlend(kind64[nIdx], water64[nIdx], seaLevelY)) {
                                touchesShapedWater = true;
                                break outerNbr;
                            }
                        }
                    }
                    if (touchesShapedWater) {
                        queue[tail] = idx;
                        tail = (tail + 1) & qMask;
                        inQueue[idx] = true;
                    }
                }
            }

            if (head == tail) {
                return;
            }

            while (head != tail) {
                int u = queue[head];
                head = (head + 1) & qMask;
                inQueue[u] = false;
                int uz = u / INNER_SIZE;
                int ux = u - uz * INNER_SIZE;
                int du = dist[u];
                for (int dz = -1; dz <= 1; dz++) {
                    int vz = uz + dz;
                    if (vz < 1 || vz >= INNER_SIZE - 1) {
                        continue;
                    }
                    int vr = vz * INNER_SIZE;
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dz == 0) {
                            continue;
                        }
                        int vx = ux + dx;
                        if (vx < 1 || vx >= INNER_SIZE - 1) {
                            continue;
                        }
                        int v = vr + vx;
                        if (!canPropagateOceanBlend(kind64[v], water64[v], seaLevelY)) {
                            continue;
                        }
                        int step = (dx != 0 && dz != 0) ? 1414 : 1000;
                        int nd = du + step;
                        if (nd < OCEAN_DIST_CUTOFF && nd < dist[v]) {
                            dist[v] = nd;
                            if (!inQueue[v]) {
                                queue[tail] = v;
                                tail = (tail + 1) & qMask;
                                inQueue[v] = true;
                            }
                        }
                    }
                }
            }

            int rMin = INNER_HALO - 9;
            int rMax = INNER_HALO + 15 + 9;
            for (int iz = rMin; iz <= rMax; iz++) {
                int row = iz * INNER_SIZE;
                for (int ix = rMin; ix <= rMax; ix++) {
                    int i64 = row + ix;
                    int dScaled = dist[i64];
                    if (dScaled <= 0 || dScaled >= OCEAN_DIST_CUTOFF) {
                        continue;
                    }
                    byte k = kind64[i64];
                    if (k != KIND_RIVER && k != KIND_BRIDGED_MOUTH && k != KIND_LAKE) {
                        continue;
                    }
                    double dOcean = dScaled / 1000.0;
                    int rawW = water64[i64];
                    double span = RiverOceanTransition.mouthBlendSpan(rawW, seaLevelY, 4);
                    if (dOcean >= span) {
                        continue;
                    }
                    float oceanW = RiverOceanTransition.oceanMouthWeight(dOcean, span);
                    water64[i64] = (short) RiverOceanTransition.levelTowardSea(rawW, seaLevelY, dOcean);
                    if (oceanW > oceanW64[i64]) {
                        oceanW64[i64] = oceanW;
                    }
                }
            }

            // Second BFS: estuary weight into open ocean from river/ocean interface cells.
            java.util.Arrays.fill(dist, OCEAN_DIST_INF);
            java.util.Arrays.fill(inQueue, false);
            head = 0;
            tail = 0;
            for (int iz = 1; iz < INNER_SIZE - 1; iz++) {
                int row = iz * INNER_SIZE;
                for (int ix = 1; ix < INNER_SIZE - 1; ix++) {
                    int idx = row + ix;
                    if (kind64[idx] != KIND_OCEAN) {
                        continue;
                    }
                    boolean touchesShapedWater = false;
                    outerNbr2:
                    for (int dz = -1; dz <= 1; dz++) {
                        int nr = (iz + dz) * INNER_SIZE + ix;
                        for (int dx = -1; dx <= 1; dx++) {
                            if (dx == 0 && dz == 0) {
                                continue;
                            }
                            int nIdx = nr + dx;
                            if (canPropagateOceanBlend(kind64[nIdx], water64[nIdx], seaLevelY)) {
                                touchesShapedWater = true;
                                break outerNbr2;
                            }
                        }
                    }
                    if (touchesShapedWater) {
                        dist[idx] = 0;
                        queue[tail] = idx;
                        tail = (tail + 1) & qMask;
                        inQueue[idx] = true;
                    }
                }
            }
            while (head != tail) {
                int u = queue[head];
                head = (head + 1) & qMask;
                inQueue[u] = false;
                int uz = u / INNER_SIZE;
                int ux = u - uz * INNER_SIZE;
                int du = dist[u];
                for (int dz = -1; dz <= 1; dz++) {
                    int vz = uz + dz;
                    if (vz < 1 || vz >= INNER_SIZE - 1) {
                        continue;
                    }
                    int vr = vz * INNER_SIZE;
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dz == 0) {
                            continue;
                        }
                        int vx = ux + dx;
                        if (vx < 1 || vx >= INNER_SIZE - 1) {
                            continue;
                        }
                        int v = vr + vx;
                        if (kind64[v] != KIND_OCEAN) {
                            continue;
                        }
                        int step = (dx != 0 && dz != 0) ? 1414 : 1000;
                        int nd = du + step;
                        double estuaryCutoff = RiverOceanTransition.ESTUARY_INTO_OCEAN_RADIUS * 1000.0;
                        if (nd < estuaryCutoff && nd < dist[v]) {
                            dist[v] = nd;
                            if (!inQueue[v]) {
                                queue[tail] = v;
                                tail = (tail + 1) & qMask;
                                inQueue[v] = true;
                            }
                        }
                    }
                }
            }
            for (int iz = rMin; iz <= rMax; iz++) {
                int row = iz * INNER_SIZE;
                for (int ix = rMin; ix <= rMax; ix++) {
                    int i64 = row + ix;
                    if (kind64[i64] != KIND_OCEAN) {
                        continue;
                    }
                    int dScaled = dist[i64];
                    if (dScaled >= OCEAN_DIST_INF) {
                        continue;
                    }
                    double dOcean = dScaled / 1000.0;
                    float oceanW = RiverOceanTransition.oceanMouthWeight(
                        dOcean, RiverOceanTransition.ESTUARY_INTO_OCEAN_RADIUS);
                    if (oceanW > oceanW64[i64]) {
                        oceanW64[i64] = oceanW;
                    }
                }
            }
        }

        private static boolean canPropagateOceanBlend(byte kind, short waterY, int seaLevelY) {
            if (kind == KIND_RIVER || kind == KIND_BRIDGED_MOUTH) {
                return true;
            }
            return kind == KIND_LAKE && Math.abs(waterY - seaLevelY) <= 3;
        }

        private static boolean hasAnyWetInLakeWindow(ChunkLakeWindow win, int minX, int minZ, int size) {
            int c0x = Math.floorDiv(minX - win.originX, win.cellBlocks);
            int c1x = Math.floorDiv(minX + size - 1 - win.originX, win.cellBlocks);
            int c0z = Math.floorDiv(minZ - win.originZ, win.cellBlocks);
            int c1z = Math.floorDiv(minZ + size - 1 - win.originZ, win.cellBlocks);
            for (int cz = c0z; cz <= c1z; cz++) {
                for (int cx = c0x; cx <= c1x; cx++) {
                    if (!win.cell(cx, cz).isDry()) {
                        return true;
                    }
                }
            }
            return false;
        }

        static R16HeightTileLayer.HeightSampleState sampleHeightStateSafe(
            HeightTileWindow heightWindow,
            RuntimeData data,
            int wx,
            int wz
        ) {
            if (heightWindow != null && heightWindow.coversBox(wx, wz, wx, wz)) {
                return heightWindow.sampleState(wx, wz);
            }
            return data == null || data.height == null
                ? R16HeightTileLayer.HeightSampleState.OUT_OF_BOUNDS
                : data.height.sampleState(wx, wz);
        }

        private static int sampleDecimetresSafe(HeightTileWindow heightWindow, RuntimeData data, int wx, int wz) {
            if (heightWindow != null && heightWindow.coversBox(wx, wz, wx, wz)) {
                return heightWindow.decimetresOrNodata(wx, wz);
            }
            return data == null || data.height == null
                ? R16HeightTileLayer.NODATA
                : data.height.sampleDecimetresOrNodata(wx, wz);
        }

        static boolean isBaseWetRiverCell(
            UkGeoChunkGenerator generator,
            RuntimeData data,
            int wx,
            int wz,
            WaterShapeCache helperCache
        ) {
            if (data.riverLayer != null) {
                if (generator.riverLayerValue(data, wx, wz, null) > 0) {
                    return true;
                }
                if (generator.riverWidenRadius > 0) {
                    RiverDistance d = generator.nearestRiver(data, wx, wz, generator.riverWidenRadius + 2, helperCache);
                    return d.found() && d.blocks() <= generator.riverWidenRadius;
                }
                return false;
            }
            int searchR = generator.riverSearchRadius(data) + 2;
            RiverDistance d = generator.nearestRiver(data, wx, wz, searchR, helperCache);
            if (!d.found()) {
                return false;
            }
            int hw = Math.max(MIN_RIVER_CHANNEL_HALF_WIDTH, Math.max(generator.riverWidenRadius, d.halfWidth()));
            return d.blocks() <= hw;
        }

        private static void resolveRiverMouthWaterAndWeight(
            UkGeoChunkGenerator generator,
            RuntimeData data,
            HeightTileWindow heightWindow,
            ChunkLakeWindow chunkLakeWindow,
            int wx,
            int wz,
            int rawRiverY,
            short[] waterOut,
            float[] mouthWeightOut,
            int slot
        ) {
            int radius = RIVER_LAKE_BLEND_RADIUS;
            int radiusSq = radius * radius;
            double bestD1Sq = Double.POSITIVE_INFINITY;
            int lakeY1 = Integer.MIN_VALUE;
            double bestD2Sq = Double.POSITIVE_INFINITY;
            int lakeY2 = Integer.MIN_VALUE;

            if (chunkLakeWindow != null && chunkLakeWindow.covers(wx, wz, radius)) {
                int c0x = Math.floorDiv(wx - radius - chunkLakeWindow.originX, chunkLakeWindow.cellBlocks);
                int c1x = Math.floorDiv(wx + radius - chunkLakeWindow.originX, chunkLakeWindow.cellBlocks);
                int c0z = Math.floorDiv(wz - radius - chunkLakeWindow.originZ, chunkLakeWindow.cellBlocks);
                int c1z = Math.floorDiv(wz + radius - chunkLakeWindow.originZ, chunkLakeWindow.cellBlocks);
                int cb = chunkLakeWindow.cellBlocks;
                for (int cz = c0z; cz <= c1z; cz++) {
                    for (int cx = c0x; cx <= c1x; cx++) {
                        LakeSurface.ShoreCell cell = chunkLakeWindow.cell(cx, cz);
                        if (cell.isDry()) {
                            continue;
                        }
                        int cellMinX = chunkLakeWindow.originX + cx * cb;
                        int cellMinZ = chunkLakeWindow.originZ + cz * cb;
                        int clampX = Math.clamp(wx, cellMinX, cellMinX + cb - 1);
                        int clampZ = Math.clamp(wz, cellMinZ, cellMinZ + cb - 1);
                        int minCellD2 = (wx - clampX) * (wx - clampX) + (wz - clampZ) * (wz - clampZ);
                        if (minCellD2 > radiusSq || minCellD2 >= bestD2Sq) {
                            continue;
                        }
                        for (int lz = 0; lz < cb; lz++) {
                            int pz = cellMinZ + lz;
                            int dz = pz - wz;
                            for (int lx = 0; lx < cb; lx++) {
                                if (!cell.isUniformWet() && !cell.isWet(lz * cb + lx)) {
                                    continue;
                                }
                                int px = cellMinX + lx;
                                int dx = px - wx;
                                int d2 = dx * dx + dz * dz;
                                if (d2 == 0 || d2 > radiusSq || d2 >= bestD2Sq) {
                                    continue;
                                }
                                int dm = sampleDecimetresSafe(heightWindow, data, px, pz);
                                if (dm == R16HeightTileLayer.NODATA) {
                                    continue;
                                }
                                int wy = generator.lakeSurface.waterY(px, pz);
                                if (wy == LakeSurface.NODATA) {
                                    wy = generator.rawSurfaceY(px, pz, dm);
                                }
                                if (lakeY1 == Integer.MIN_VALUE) {
                                    bestD1Sq = d2;
                                    lakeY1 = wy;
                                } else if (wy == lakeY1) {
                                    if (d2 < bestD1Sq) {
                                        bestD1Sq = d2;
                                    }
                                } else if (d2 < bestD1Sq) {
                                    bestD2Sq = bestD1Sq;
                                    lakeY2 = lakeY1;
                                    bestD1Sq = d2;
                                    lakeY1 = wy;
                                } else if (d2 < bestD2Sq) {
                                    bestD2Sq = d2;
                                    lakeY2 = wy;
                                }
                            }
                        }
                    }
                }
            } else {
                LakeDistance nearest = generator.nearestEffectiveLake(data, heightWindow, wx, wz, radius, null);
                if (nearest.found()) {
                    bestD1Sq = nearest.blocks() * nearest.blocks();
                    lakeY1 = nearest.waterSurfaceY();
                }
            }

            if (lakeY1 == Integer.MIN_VALUE) {
                return;
            }
            double d1 = Math.sqrt(bestD1Sq);
            double effRadius = Math.max(1.0, radius - 1.0);
            double t1 = RiverLakeTransition.mouthWeight(Math.max(0.0, d1 - 1.0), effRadius);
            if (lakeY2 == Integer.MIN_VALUE) {
                waterOut[slot] = (short) RiverLakeTransition.blendWaterY(rawRiverY, lakeY1, t1);
                mouthWeightOut[slot] = (float) t1;
            } else {
                double d2 = Math.sqrt(bestD2Sq);
                double t2 = RiverLakeTransition.mouthWeight(Math.max(0.0, d2 - 1.0), effRadius);
                double w1 = t1 / Math.max(0.25, d1 - 0.75);
                double w2 = t2 / Math.max(0.25, d2 - 0.75);
                double wRiver = Math.max(0.0, 1.0 - Math.max(t1, t2));
                double sum = w1 + w2 + wRiver;
                int blended = sum > 0.0
                    ? (int) Math.round((w1 * lakeY1 + w2 * lakeY2 + wRiver * rawRiverY) / sum)
                    : lakeY1;
                waterOut[slot] = (short) blended;
                mouthWeightOut[slot] = (float) Math.max(t1, t2);
            }
        }

        private static boolean isEdtSeed(byte kind, int seedMode) {
            if (seedMode == SEED_DRY) {
                return kind == KIND_DRY;
            }
            if (seedMode == SEED_ANY_WATER) {
                return kind != KIND_DRY;
            }
            return kind == KIND_LAKE || kind == KIND_RIVER || kind == KIND_BRIDGED_MOUTH;
        }

        /**
         * Exact 2-pass separable parabola-envelope Voronoi Euclidean distance transform
         * on the 64x64 grid, breaking ties deterministically in world coordinates
         * (smallest world Z, then smallest world X).
         */
        private static void computeExactVoronoiEdt(
            byte[] kind64,
            int seedMode,
            int minInnerX,
            int minInnerZ,
            Scratch s,
            int[] outDistSq,
            int[] outBestIdx
        ) {
            int[] colD2 = s.colDistSq;
            int[] colZ = s.colBestZ;

            for (int x = 0; x < INNER_SIZE; x++) {
                int bestZ = -1;
                for (int z = 0; z < INNER_SIZE; z++) {
                    int idx = z * INNER_SIZE + x;
                    if (isEdtSeed(kind64[idx], seedMode)) {
                        bestZ = z;
                        colD2[idx] = 0;
                        colZ[idx] = z;
                    } else if (bestZ >= 0) {
                        int dz = z - bestZ;
                        colD2[idx] = dz * dz;
                        colZ[idx] = bestZ;
                    } else {
                        colD2[idx] = INF_DIST_SQ;
                        colZ[idx] = -1;
                    }
                }
                bestZ = -1;
                for (int z = INNER_SIZE - 1; z >= 0; z--) {
                    int idx = z * INNER_SIZE + x;
                    if (isEdtSeed(kind64[idx], seedMode)) {
                        bestZ = z;
                    } else if (bestZ >= 0) {
                        int dz = bestZ - z;
                        int d2 = dz * dz;
                        if (d2 < colD2[idx]) {
                            colD2[idx] = d2;
                            colZ[idx] = bestZ;
                        }
                    }
                }
            }

            int[] v = s.envV;
            double[] zb = s.envZ;
            for (int z = 0; z < INNER_SIZE; z++) {
                int row = z * INNER_SIZE;
                int k = -1;
                for (int q = 0; q < INNER_SIZE; q++) {
                    int fq = colD2[row + q];
                    if (fq >= INF_DIST_SQ) {
                        continue;
                    }
                    if (k < 0) {
                        k = 0;
                        v[0] = q;
                        zb[0] = -1e20;
                        zb[1] = 1e20;
                        continue;
                    }
                    while (k >= 0) {
                        int vk = v[k];
                        int fvk = colD2[row + vk];
                        double inter = ((fq + q * q) - (fvk + vk * vk)) / (2.0 * (q - vk));
                        if (inter < zb[k]) {
                            k--;
                        } else {
                            break;
                        }
                    }
                    k++;
                    v[k] = q;
                    if (k == 0) {
                        zb[0] = -1e20;
                    } else {
                        int vkp = v[k - 1];
                        int fp = colD2[row + vkp];
                        zb[k] = ((fq + q * q) - (fp + vkp * vkp)) / (2.0 * (q - vkp));
                    }
                    zb[k + 1] = 1e20;
                }

                if (k < 0) {
                    for (int x = 0; x < INNER_SIZE; x++) {
                        outDistSq[row + x] = INF_DIST_SQ;
                        outBestIdx[row + x] = -1;
                    }
                    continue;
                }

                int cur = 0;
                for (int x = 0; x < INNER_SIZE; x++) {
                    while (cur < k && zb[cur + 1] < x) {
                        cur++;
                    }
                    int bestQ = v[cur];
                    int bestVal = (x - bestQ) * (x - bestQ) + colD2[row + bestQ];
                    int bestWorldZ = minInnerZ + colZ[row + bestQ];

                    for (int t = cur - 1; t >= 0; t--) {
                        int qt = v[t];
                        int vt = (x - qt) * (x - qt) + colD2[row + qt];
                        if (vt > bestVal) {
                            break;
                        }
                        int wzT = minInnerZ + colZ[row + qt];
                        if (vt < bestVal || wzT < bestWorldZ || (wzT == bestWorldZ && (minInnerX + qt) < (minInnerX + bestQ))) {
                            bestQ = qt;
                            bestVal = vt;
                            bestWorldZ = wzT;
                        }
                    }
                    for (int t = cur + 1; t <= k; t++) {
                        int qt = v[t];
                        int vt = (x - qt) * (x - qt) + colD2[row + qt];
                        if (vt > bestVal) {
                            break;
                        }
                        int wzT = minInnerZ + colZ[row + qt];
                        if (vt < bestVal || wzT < bestWorldZ || (wzT == bestWorldZ && (minInnerX + qt) < (minInnerX + bestQ))) {
                            bestQ = qt;
                            bestVal = vt;
                            bestWorldZ = wzT;
                        }
                    }
                    outDistSq[row + x] = bestVal;
                    outBestIdx[row + x] = colZ[row + bestQ] * INNER_SIZE + bestQ;
                }
            }
        }
    }

    private boolean hasHeightData(RuntimeData data, HeightTileWindow heightWindow, int x, int z, WaterShapeCache cache) {
        if (data == null || data.height == null) {
            return false;
        }
        long key = cacheKey(x, z);
        if (cache != null) {
            Boolean cached = cache.heightData.get(key);
            if (cached != null) {
                return cached;
            }
        }
        boolean valid = heightWindow != null
            ? heightWindow.decimetresOrNodata(x, z) != HeightTileWindow.NODATA
            : data.height.sampleDecimetresOrNodata(x, z) != R16HeightTileLayer.NODATA;
        if (!valid) {
            logHeightBoundsSuppressed(x, z);
        }
        if (cache != null) {
            cache.heightData.put(key, valid);
        }
        return valid;
    }

    private static void logHeightBoundsSuppressed(int x, int z) {
        if (!DEBUG_HEIGHT_BOUNDS || debugHeightBoundsLogs.getAndIncrement() >= MAX_DEBUG_HEIGHT_BOUNDS_LOGS) {
            return;
        }
        UkGeoMod.LOGGER.info("UKGeo height-bounds debug x={} z={}: height=NODATA/ocean, surface/vegetation/river disabled, ores still allowed", x, z);
    }

    BlockState sampleSurfaceRock(RuntimeData data, int x, int z, int y) {
        if (data.surfaceLayer == null) {
            return defaultBaseRock(y);
        }
        int classId = data.surfaceLayer.sampleOrDefault(x, z, 0);
        if (classId == 0) {
            return defaultBaseRock(y);
        }
        return surfaceBlockCache.computeIfAbsent(classId, id -> resolveSurfaceBlock(data, id, y));
    }

    BlockState defaultBaseRock(int y) {
        return y < 0 ? Blocks.DEEPSLATE.defaultBlockState() : Blocks.STONE.defaultBlockState();
    }

    ChunkTerrainPlanner.OrePlacement[] buildOrePlacements(RuntimeData data, ChunkAccess chunk, ChunkTerrainPlanner.ColumnPlan[] columns) {
        ChunkPos pos = chunk.getPos();
        List<ChunkTerrainPlanner.OrePlacement> placements = new ArrayList<>(256);
        for (OreDefinition ore : data.ores) {
            U8OreTileLayer scoreLayer = ore.hasScoreLayer() ? data.oreLayers.get(ore.scoreLayer()) : null;
            Optional<BlockStatePair> states = resolveOreBlocks(ore);
            if (states.isEmpty()) {
                continue;
            }
            int bandMin = scaledVanillaYFloor(ore.vanillaMinY(), chunk);
            int bandMax = scaledVanillaYCeil(ore.vanillaMaxY(), chunk);
            int scaledPeakY = switch (ore.heightProfile()) {
                case UNIFORM, DEEP_BIASED -> Integer.MIN_VALUE;
                case TRIANGLE, TWO_PEAKS -> scaledVanillaY(ore.vanillaPeakY(), chunk);
            };
            boolean mineralVeinOre = isMineralVeinOre(ore);
            int maxTravelBlocks = mineralVeinOre
                ? (int) Math.ceil(MAX_MINERAL_VEIN_LENGTH * MINERAL_VEIN_STEP + (MAX_MINERAL_VEIN_LENGTH / 3.0) * ORE_VEIN_BRANCH_STEP + 8.0)
                : (int) Math.ceil(MAX_ORE_VEIN_LENGTH * ORE_VEIN_STEP + 6.0);
            // Cap configured origin radius by how far a vein can actually travel (keeps continuity, shrinks empty work).
            int configuredReach = mineralVeinOre ? MINERAL_VEIN_ORIGIN_RADIUS : ORE_VEIN_ORIGIN_RADIUS;
            int reach = Math.min(configuredReach, Math.max(1, (int) Math.ceil(maxTravelBlocks / 16.0)));
            int score = scoreLayer == null ? 0 : scoreLayer.sampleOrDefault(pos.getMinBlockX() + 8, pos.getMinBlockZ() + 8, 0);
            double normalAttempts = normalOreAttempts(ore, score);
            logOreHeightProfile(ore, chunk, normalAttempts, score > 0);
            int acceptedCenters = 0;
            int plannedPlacements = 0;
            int minTerrainTop = Integer.MAX_VALUE;
            int maxTerrainTop = Integer.MIN_VALUE;
            for (ChunkTerrainPlanner.ColumnPlan column : columns) {
                int top = column.terrainTop();
                minTerrainTop = Math.min(minTerrainTop, top);
                maxTerrainTop = Math.max(maxTerrainTop, top);
            }
            // One seen-set per ore: veins from neighbouring origins share the chunk and must not double-place.
            OreSeenSet seen = new OreSeenSet(chunk.getMinBuildHeight(), chunk.getMaxBuildHeight() - 1);
            BlockStatePair oreStates = states.get();
            int placementsBefore = placements.size();
            // Origins already applied this chunk (index path) — reach fallback must not double-place.
            BitSet processedOrigins = new BitSet((reach * 2 + 1) * (reach * 2 + 1));
            if (ENABLE_ORE_REGION_INDEX) {
                int regionRx = Math.floorDiv(pos.x, ORE_REGION_CHUNK_SIZE);
                int regionRz = Math.floorDiv(pos.z, ORE_REGION_CHUNK_SIZE);
                OriginChunkList indexed = ORE_REGION_INDEX.get(new OreRegionKey(regionRx, regionRz, ore.name()));
                if (indexed != null) {
                    perf.recordOreIndexHit();
                    long[] origins = indexed.snapshot();
                    for (long packed : origins) {
                        int originChunkX = unpackOriginChunkX(packed);
                        int originChunkZ = unpackOriginChunkZ(packed);
                        int dx = originChunkX - pos.x;
                        int dz = originChunkZ - pos.z;
                        if (dx < -reach || dx > reach || dz < -reach || dz > reach) {
                            continue;
                        }
                        if (!originCanReachChunk(chunk, originChunkX, originChunkZ, maxTravelBlocks)) {
                            continue;
                        }
                        markProcessedOrigin(processedOrigins, dx, dz, reach);
                        acceptedCenters += placeOreVeinsFromOrigin(
                            placements,
                            ore,
                            oreStates,
                            scoreLayer,
                            chunk,
                            columns,
                            seen,
                            originChunkX,
                            originChunkZ,
                            bandMin,
                            bandMax,
                            mineralVeinOre,
                            perf
                        );
                    }
                } else {
                    perf.recordOreIndexMiss();
                }
            }
            for (int dz = -reach; dz <= reach; dz++) {
                for (int dx = -reach; dx <= reach; dx++) {
                    if (isProcessedOrigin(processedOrigins, dx, dz, reach)) {
                        continue;
                    }
                    int originChunkX = pos.x + dx;
                    int originChunkZ = pos.z + dz;
                    // Skip empty origins without per-probe counters (neighbour fills re-hit same keys).
                    if (isRememberedEmptyOrigin(originChunkX, originChunkZ, ore.name())) {
                        continue;
                    }
                    if (!originCanReachChunk(chunk, originChunkX, originChunkZ, maxTravelBlocks)) {
                        continue;
                    }
                    // baseAttempts=0 + score 0 ⇒ scaled attempts always 0 (minerals, gold, …) — skip bag rebuild.
                    if (originIsDeterministicallyEmpty(ore, scoreLayer, originChunkX, originChunkZ)) {
                        rememberEmptyOrigin(originChunkX, originChunkZ, ore.name());
                        continue;
                    }
                    acceptedCenters += placeOreVeinsFromOrigin(
                        placements,
                        ore,
                        oreStates,
                        scoreLayer,
                        chunk,
                        columns,
                        seen,
                        originChunkX,
                        originChunkZ,
                        bandMin,
                        bandMax,
                        mineralVeinOre,
                        perf
                    );
                }
            }
            plannedPlacements = placements.size() - placementsBefore;
            int attempts = mineralVeinOre
                ? Math.min(MAX_MINERAL_VEIN_ATTEMPTS_PER_CHUNK, (int) Math.ceil(normalAttempts * (score > 0 ? ORE_AREA_ATTEMPT_MULTIPLIER : BACKGROUND_ORE_ATTEMPT_MULTIPLIER)))
                : Math.min(MAX_ORE_VEIN_ATTEMPTS_PER_CHUNK, (int) Math.ceil(normalAttempts * (score > 0 ? ORE_AREA_ATTEMPT_MULTIPLIER : BACKGROUND_ORE_ATTEMPT_MULTIPLIER)));
            logOrePlacementDebug(ore, chunk, score, normalAttempts, attempts, bandMin, bandMax, scaledPeakY, 0, acceptedCenters, plannedPlacements, minTerrainTop, maxTerrainTop);
        }
        return placements.toArray(ChunkTerrainPlanner.OrePlacement[]::new);
    }

    private static boolean isMineralVeinOre(OreDefinition ore) {
        return switch (ore.name()) {
            case "andesite",
                 "diorite",
                 "granite",
                 "ochrum",
                 "calcite",
                 "scoria",
                 "tuff",
                 "crimsite",
                 "limestone",
                 "asurine",
                 "veridium",
                 "smooth_basalt" -> true;
            default -> false;
        };
    }

    /**
     * Replays every vein that starts in {@code originChunkX/Z}. Neighbouring chunks use the same
     * seed, so a vein continues through chunk borders instead of clipping into a blob.
     *
     * @return accepted vein starts from this origin that survived height checks
     */
    private static int placeOreVeinsFromOrigin(
        List<ChunkTerrainPlanner.OrePlacement> placements,
        OreDefinition ore,
        BlockStatePair states,
        U8OreTileLayer scoreLayer,
        ChunkAccess chunk,
        ChunkTerrainPlanner.ColumnPlan[] columns,
        OreSeenSet seen,
        int originChunkX,
        int originChunkZ,
        int bandMin,
        int bandMax,
        boolean mineralVein,
        ChunkLifecycleMetrics perf
    ) {
        OreSliceBag bag = oreSliceBagForOrigin(ore, scoreLayer, chunk, originChunkX, originChunkZ, bandMin, bandMax, mineralVein, perf);
        if (bag.isEmpty()) {
            return 0;
        }
        int chunkMinX = chunk.getPos().getMinBlockX();
        int chunkMinZ = chunk.getPos().getMinBlockZ();
        if (!bag.mayOverlapChunk(chunkMinX, chunkMinZ)) {
            return bag.veinCount();
        }
        int minY = chunk.getMinBuildHeight() + 1;
        int maxY = chunk.getMaxBuildHeight() - 1;
        boolean uniformHeight = ore.heightProfile() == OreDefinition.OreHeightProfile.UNIFORM;
        double[] cx = bag.centerX();
        double[] cy = bag.centerY();
        double[] cz = bag.centerZ();
        double[] hr = bag.horizontalRadius();
        double[] vr = bag.verticalRadius();
        long[] salts = bag.salt();
        for (int i = 0; i < cx.length; i++) {
            if (!veinSliceMayHitChunk(chunk, cx[i], cz[i], hr[i])) {
                continue;
            }
            addOreVeinSlice(
                placements, ore, states, chunk, columns, seen,
                cx[i], cy[i], cz[i], hr[i], vr[i], salts[i],
                bandMin, bandMax, minY, maxY, uniformHeight
            );
        }
        return bag.veinCount();
    }

    private static OreSliceBag oreSliceBagForOrigin(
        OreDefinition ore,
        U8OreTileLayer scoreLayer,
        LevelHeightAccessor level,
        int originChunkX,
        int originChunkZ,
        int bandMin,
        int bandMax,
        boolean mineralVein,
        ChunkLifecycleMetrics perf
    ) {
        if (isRememberedEmptyOrigin(originChunkX, originChunkZ, ore.name())) {
            if (perf != null) perf.recordSliceBagHit();
            return EMPTY_ORE_SLICE_BAG;
        }
        // Cheap tile read beats vein/slice rebuild when score guarantees zero attempts.
        if (originIsDeterministicallyEmpty(ore, scoreLayer, originChunkX, originChunkZ)) {
            rememberEmptyOrigin(originChunkX, originChunkZ, ore.name());
            if (perf != null) perf.recordSliceBagHit();
            return EMPTY_ORE_SLICE_BAG;
        }
        OriginOreKey key = new OriginOreKey(originChunkX, originChunkZ, ore.name());
        OreSliceBag cached = ORE_SLICE_BAG_CACHE.get(key);
        if (cached != null) {
            if (perf != null) perf.recordSliceBagHit();
            return cached;
        }
        if (perf != null) perf.recordSliceBagMiss();
        OreSliceBag built = buildOreSliceBag(ore, scoreLayer, level, originChunkX, originChunkZ, bandMin, bandMax, mineralVein, perf);
        if (built.isEmpty()) {
            registerOreSliceBagOrigin(key, built, perf);
            return EMPTY_ORE_SLICE_BAG;
        }
        OreSliceBag existing = ORE_SLICE_BAG_CACHE.putIfAbsent(key, built);
        if (existing == null) {
            registerOreSliceBagOrigin(key, built, perf);
            return built;
        }
        return existing;
    }

    /** score-layer ore with baseAttempts=0 and tile score 0 can never roll a vein at this origin. */
    private static boolean originIsDeterministicallyEmpty(
        OreDefinition ore,
        U8OreTileLayer scoreLayer,
        int originChunkX,
        int originChunkZ
    ) {
        if (scoreLayer == null || ore.baseAttempts() != 0.0) {
            return false;
        }
        return scoreLayer.sampleOrDefault(originChunkX * 16 + 8, originChunkZ * 16 + 8, 0) == 0;
    }

    private static OreSliceBag buildOreSliceBag(
        OreDefinition ore,
        U8OreTileLayer scoreLayer,
        LevelHeightAccessor level,
        int originChunkX,
        int originChunkZ,
        int bandMin,
        int bandMax,
        boolean mineralVein,
        ChunkLifecycleMetrics perf
    ) {
        VeinPlan[] plans = oreVeinPlansForOrigin(ore, scoreLayer, level, originChunkX, originChunkZ, bandMin, bandMax, mineralVein, perf);
        if (plans.length == 0) {
            return EMPTY_ORE_SLICE_BAG;
        }
        int minY = level.getMinBuildHeight() + 1;
        int maxY = level.getMaxBuildHeight() - 1;
        if (minY > maxY) {
            return EMPTY_ORE_SLICE_BAG;
        }
        OreSliceCollector collector = new OreSliceCollector();
        for (VeinPlan plan : plans) {
            collectOreVeinSlices(collector, ore.name(), plan, mineralVein, minY, maxY);
        }
        return collector.toBag(plans.length);
    }

    private static VeinPlan[] oreVeinPlansForOrigin(
        OreDefinition ore,
        U8OreTileLayer scoreLayer,
        LevelHeightAccessor level,
        int originChunkX,
        int originChunkZ,
        int bandMin,
        int bandMax,
        boolean mineralVein,
        ChunkLifecycleMetrics perf
    ) {
        if (isRememberedEmptyOrigin(originChunkX, originChunkZ, ore.name())) {
            if (perf != null) perf.recordVeinPlanHit();
            return NO_ORE_VEIN_PLANS;
        }
        OriginOreKey key = new OriginOreKey(originChunkX, originChunkZ, ore.name());
        VeinPlan[] cached = ORE_VEIN_PLAN_CACHE.get(key);
        if (cached != null) {
            if (perf != null) perf.recordVeinPlanHit();
            return cached;
        }
        if (perf != null) perf.recordVeinPlanMiss();
        VeinPlan[] built = buildOreVeinPlans(ore, scoreLayer, level, originChunkX, originChunkZ, bandMin, bandMax, mineralVein);
        // Empty plans share the sticky set with SliceBag — do not fill BoundedCache with NO_ORE_VEIN_PLANS.
        if (built.length == 0) {
            rememberEmptyOrigin(originChunkX, originChunkZ, ore.name());
            return NO_ORE_VEIN_PLANS;
        }
        VeinPlan[] existing = ORE_VEIN_PLAN_CACHE.putIfAbsent(key, built);
        return existing == null ? built : existing;
    }

    private static VeinPlan[] buildOreVeinPlans(
        OreDefinition ore,
        U8OreTileLayer scoreLayer,
        LevelHeightAccessor level,
        int originChunkX,
        int originChunkZ,
        int bandMin,
        int bandMax,
        boolean mineralVein
    ) {
        int originX = originChunkX * 16 + 8;
        int originZ = originChunkZ * 16 + 8;
        int score = scoreLayer == null ? 0 : scoreLayer.sampleOrDefault(originX, originZ, 0);
        java.util.Random random = new java.util.Random(oreVeinOriginSeed(originChunkX, originChunkZ, ore.name()));
        int attempts = scaledOreAttempts(normalOreAttempts(ore, score), score > 0, random);
        attempts = Math.min(attempts, mineralVein ? MAX_MINERAL_VEIN_ATTEMPTS_PER_CHUNK : MAX_ORE_VEIN_ATTEMPTS_PER_CHUNK);
        if (attempts <= 0) {
            return NO_ORE_VEIN_PLANS;
        }
        int minY = Math.max(level.getMinBuildHeight() + 1, bandMin);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, bandMax);
        if (minY > maxY) {
            return NO_ORE_VEIN_PLANS;
        }
        List<VeinPlan> plans = new ArrayList<>(attempts);
        for (int attempt = 0; attempt < attempts; attempt++) {
            double startX = originChunkX * 16.0 + random.nextDouble() * 16.0;
            double startZ = originChunkZ * 16.0 + random.nextDouble() * 16.0;
            int startY = minY + random.nextInt(maxY - minY + 1);
            if (!acceptOreHeight(ore, startY, bandMin, bandMax, level, random)) {
                continue;
            }
            double angle = random.nextDouble() * Math.PI * 2.0;
            double pitch = (random.nextDouble() - 0.5) * (mineralVein ? 0.28 : 0.62);
            double phase = random.nextDouble() * Math.PI * 2.0;
            int veinScore = scoreLayer == null ? score : scoreLayer.sampleOrDefault((int) Math.floor(startX), (int) Math.floor(startZ), score);
            int length = veinLength(ore, mineralVein, random, veinScore);
            double radiusScale = veinRadiusScale(ore, mineralVein, length, veinScore);
            boolean branch = mineralVein && random.nextDouble() < 0.42;
            int branchAt = branch ? length / 5 + random.nextInt(Math.max(1, length / 2)) : -1;
            double branchAngle = angle + (random.nextDouble() - 0.5) * 1.6;
            double branchPitch = clamp(pitch * 0.4 + (random.nextDouble() - 0.5) * 0.2, -0.35, 0.35);
            int branchLength = branch ? Math.max(8, length / 3) : 0;
            plans.add(new VeinPlan(
                startX, startY + 0.5, startZ,
                angle, pitch, phase, length, radiusScale,
                branchAt, branchAngle, branchPitch, branchLength
            ));
        }
        if (plans.isEmpty()) {
            return NO_ORE_VEIN_PLANS;
        }
        return plans.toArray(VeinPlan[]::new);
    }

    private static boolean veinPlanMayReachChunk(ChunkAccess chunk, VeinPlan plan, double stepDistance) {
        double mainTravel = plan.length() * stepDistance;
        double maxTravel = mainTravel;
        if (plan.branchLength() > 0) {
            double toBranch = Math.min(plan.branchAt(), plan.length()) * stepDistance;
            maxTravel = Math.max(maxTravel, toBranch + plan.branchLength() * ORE_VEIN_BRANCH_STEP);
        }
        double radiusMargin = Math.max(2.5, plan.radiusScale() * 2.0) + 1.0;
        return distancePointToChunkAabbXZ(chunk, plan.startX(), plan.startZ()) <= maxTravel + radiusMargin;
    }

    private static boolean originCanReachChunk(ChunkAccess chunk, int originChunkX, int originChunkZ, int maxTravelBlocks) {
        int chunkMinX = chunk.getPos().getMinBlockX();
        int chunkMinZ = chunk.getPos().getMinBlockZ();
        int chunkMaxX = chunkMinX + 15;
        int chunkMaxZ = chunkMinZ + 15;
        int originMinX = originChunkX << 4;
        int originMinZ = originChunkZ << 4;
        int originMaxX = originMinX + 15;
        int originMaxZ = originMinZ + 15;
        int dx = 0;
        if (chunkMaxX < originMinX) {
            dx = originMinX - chunkMaxX;
        } else if (originMaxX < chunkMinX) {
            dx = chunkMinX - originMaxX;
        }
        int dz = 0;
        if (chunkMaxZ < originMinZ) {
            dz = originMinZ - chunkMaxZ;
        } else if (originMaxZ < chunkMinZ) {
            dz = chunkMinZ - originMaxZ;
        }
        int limit = maxTravelBlocks + 16;
        return (long) dx * dx + (long) dz * dz <= (long) limit * limit;
    }

    private static void registerOreSliceBagOrigin(OriginOreKey key, OreSliceBag bag, ChunkLifecycleMetrics perf) {
        if (bag.isEmpty()) {
            if (rememberEmptyOrigin(key.originChunkX(), key.originChunkZ(), key.oreName())) {
                if (perf != null) perf.recordOreIndexNegHit(); // once per newly remembered empty origin
            }
            return;
        }
        if (!ENABLE_ORE_REGION_INDEX) {
            return;
        }
        int minChunkX = Math.floorDiv(bag.minX(), 16);
        int maxChunkX = Math.floorDiv(bag.maxX(), 16);
        int minChunkZ = Math.floorDiv(bag.minZ(), 16);
        int maxChunkZ = Math.floorDiv(bag.maxZ(), 16);
        int minRx = Math.floorDiv(minChunkX, ORE_REGION_CHUNK_SIZE);
        int maxRx = Math.floorDiv(maxChunkX, ORE_REGION_CHUNK_SIZE);
        int minRz = Math.floorDiv(minChunkZ, ORE_REGION_CHUNK_SIZE);
        int maxRz = Math.floorDiv(maxChunkZ, ORE_REGION_CHUNK_SIZE);
        long packed = packOriginChunk(key.originChunkX(), key.originChunkZ());
        for (int rz = minRz; rz <= maxRz; rz++) {
            for (int rx = minRx; rx <= maxRx; rx++) {
                OreRegionKey regionKey = new OreRegionKey(rx, rz, key.oreName());
                ORE_REGION_INDEX.compute(regionKey, (k, list) -> {
                    OriginChunkList target = list == null ? new OriginChunkList() : list;
                    target.add(packed);
                    return target;
                });
            }
        }
        if (ORE_REGION_INDEX.size() > MAX_ORE_REGION_INDEX_ENTRIES) {
            trimOreRegionIndex();
        }
    }

    private static void trimOreRegionIndex() {
        int excess = ORE_REGION_INDEX.size() - MAX_ORE_REGION_INDEX_ENTRIES;
        if (excess <= 0) {
            return;
        }
        for (OreRegionKey key : ORE_REGION_INDEX.keySet()) {
            ORE_REGION_INDEX.remove(key);
            if (--excess <= 0) {
                return;
            }
        }
    }

    private static long packOriginChunk(int originChunkX, int originChunkZ) {
        return (((long) originChunkX) << 32) | (originChunkZ & 0xffffffffL);
    }

    private static int oreEmptyOriginNameId(String oreName) {
        return ORE_EMPTY_ORIGIN_NAME_IDS.computeIfAbsent(oreName, n -> ORE_EMPTY_ORIGIN_NEXT_ID.getAndIncrement());
    }

    /**
     * Collision-free pack: oreId (16) | chunkX (24) | chunkZ (24). XOR with full packOriginChunk
     * overlapped oreId into chunkX bits and could alias distinct (ore, origin) pairs.
     */
    private static long packEmptyOriginKey(int originChunkX, int originChunkZ, String oreName) {
        int oreId = oreEmptyOriginNameId(oreName);
        return ((long) (oreId & 0xffff) << 48)
            | ((long) (originChunkX & 0xffffff) << 24)
            | ((long) (originChunkZ & 0xffffff));
    }

    private static boolean isRememberedEmptyOrigin(int ox, int oz, String oreName) {
        return ORE_EMPTY_ORIGINS.get(packEmptyOriginKey(ox, oz, oreName)) != null;
    }

    /** @return true if newly remembered */
    private static boolean rememberEmptyOrigin(int ox, int oz, String oreName) {
        return ORE_EMPTY_ORIGINS.putIfAbsent(packEmptyOriginKey(ox, oz, oreName), Boolean.TRUE) == null;
    }

    private static int unpackOriginChunkX(long packed) {
        return (int) (packed >> 32);
    }

    private static int unpackOriginChunkZ(long packed) {
        return (int) packed;
    }

    private static int processedOriginIndex(int dx, int dz, int reach) {
        int width = reach * 2 + 1;
        return (dz + reach) * width + (dx + reach);
    }

    private static void markProcessedOrigin(BitSet processed, int dx, int dz, int reach) {
        processed.set(processedOriginIndex(dx, dz, reach));
    }

    private static boolean isProcessedOrigin(BitSet processed, int dx, int dz, int reach) {
        return processed.get(processedOriginIndex(dx, dz, reach));
    }

    private static double distancePointToChunkAabbXZ(ChunkAccess chunk, double x, double z) {
        int chunkMinX = chunk.getPos().getMinBlockX();
        int chunkMinZ = chunk.getPos().getMinBlockZ();
        double closestX = Math.clamp(x, chunkMinX, chunkMinX + 15);
        double closestZ = Math.clamp(z, chunkMinZ, chunkMinZ + 15);
        double dx = x - closestX;
        double dz = z - closestZ;
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** 0..1 from u8 score. No score layer → mid abundance (1.0). */
    private static double veinAbundanceUnit(OreDefinition ore, int score) {
        if (!ore.hasScoreLayer()) {
            return 1.0;
        }
        return Math.clamp(score, 0, 255) / 255.0;
    }

    /** Radius multiplier: thin in sparse regions, thick in rich. */
    private static double veinThicknessFactor(OreDefinition ore, int score) {
        double u = veinAbundanceUnit(ore, score);
        return lerp(0.55, 1.75, u); // score 0 → 0.55x, score 255 → 1.75x
    }

    private static double veinLengthFactor(OreDefinition ore, int score) {
        double u = veinAbundanceUnit(ore, score);
        return lerp(0.85, 1.30, u); // milder length swing
    }

    private static int veinLength(OreDefinition ore, boolean mineralVein, java.util.Random random, int score) {
        double lengthFactor = veinLengthFactor(ore, score);
        if (mineralVein) {
            int length = (int) Math.round((ore.veinSize() * MINERAL_VEIN_LENGTH_MULTIPLIER + random.nextInt(Math.max(1, ore.veinSize()))) * lengthFactor);
            return Math.clamp(Math.max(32, length), 32, MAX_MINERAL_VEIN_LENGTH);
        }
        int length = (int) Math.round((ore.veinSize() + 8 + random.nextInt(Math.max(1, ore.veinSize() / 2 + 1))) * lengthFactor);
        return Math.clamp(length, 12, MAX_ORE_VEIN_LENGTH);
    }

    private static double veinRadiusScale(OreDefinition ore, boolean mineralVein, int length, int score) {
        double target = mineralVein
            ? Math.clamp(ore.veinSize() * MINERAL_VEIN_SIZE_MULTIPLIER, MINERAL_VEIN_MIN_BLOCKS, MINERAL_VEIN_MAX_BLOCKS)
            : Math.max(ore.veinSize(), ore.veinSize() * 1.8);
        // Thicker baseline than before (was 1.15 / 0.72)
        double baseRadius = mineralVein ? 1.45 * MINERAL_VEIN_RADIUS_MULTIPLIER : 1.05 + ore.veinSize() / 40.0;
        double estimated = length * Math.PI * baseRadius * baseRadius * (mineralVein ? 0.62 : 0.78);
        double scale = Math.sqrt(Math.clamp(target / Math.max(1.0, estimated), 0.65, 1.55));
        return baseRadius * scale * veinThicknessFactor(ore, score);
    }

    /** Walk vein path and record slice centers only — no per-voxel ellipse expansion. */
    private static void collectOreVeinSlices(
        OreSliceCollector collector,
        String oreName,
        VeinPlan plan,
        boolean mineralVein,
        int minY,
        int maxY
    ) {
        double x = plan.startX();
        double y = plan.startY();
        double z = plan.startZ();
        double angle = plan.angle();
        double pitch = plan.pitch();
        double phase = plan.phase();
        int length = plan.length();
        double radiusScale = plan.radiusScale();
        int branchAt = plan.branchAt();
        double branchAngle = plan.branchAngle();
        double branchPitch = plan.branchPitch();
        int branchLength = plan.branchLength();
        double branchX = x;
        double branchY = y;
        double branchZ = z;
        boolean branchCaptured = branchLength <= 0;
        long salt = oreVeinOriginSeed((int) Math.floor(plan.startX()) >> 4, (int) Math.floor(plan.startZ()) >> 4, oreName);
        double stepDistance = mineralVein ? MINERAL_VEIN_STEP : ORE_VEIN_STEP;
        for (int step = 0; step < length; step++) {
            double progress = (double) step / Math.max(1, length - 1);
            double taper = Math.sin(Math.PI * progress);
            double bulge = 0.62 + 0.38 * Math.sin(progress * Math.PI * (mineralVein ? 2.5 : 3.5) + phase);
            double heading = angle + Math.sin(step * 0.17 + phase) * (mineralVein ? 0.22 : 0.36);
            double slope = clamp(pitch + Math.sin(step * 0.11 + phase * 1.7) * (mineralVein ? 0.06 : 0.12), mineralVein ? -0.28 : -0.5, mineralVein ? 0.28 : 0.5);
            double horizontalRadius = Math.max(0.7, radiusScale * (0.45 + taper * bulge));
            double verticalRadius = Math.max(0.55, horizontalRadius * (mineralVein ? 0.58 : 0.82));
            if (step == branchAt) {
                branchX = x;
                branchY = y;
                branchZ = z;
                branchCaptured = true;
            }
            collector.add(x, y, z, horizontalRadius, verticalRadius, salt);
            double cosSlope = Math.cos(slope);
            x += Math.cos(heading) * cosSlope * stepDistance;
            z += Math.sin(heading) * cosSlope * stepDistance;
            y += Math.sin(slope) * (mineralVein ? 0.55 : 0.7);
            if (y < minY + 1 || y > maxY - 1) {
                y = clamp(y, minY + 1, maxY - 1);
            }
        }
        if (branchLength > 0 && branchCaptured) {
            double x2 = branchX;
            double y2 = branchY;
            double z2 = branchZ;
            long branchSalt = salt ^ 0xBEEFL;
            for (int step = 0; step < branchLength; step++) {
                double progress = (double) step / Math.max(1, branchLength - 1);
                double taper = Math.sin(Math.PI * progress);
                double heading = branchAngle + Math.sin(step * 0.23 + phase) * 0.28;
                double slope = clamp(branchPitch + Math.sin(step * 0.13 + phase) * 0.05, -0.3, 0.3);
                double horizontalRadius = Math.max(0.45, radiusScale * 0.72 * (0.4 + taper));
                double verticalRadius = Math.max(0.4, horizontalRadius * 0.56);
                collector.add(x2, y2, z2, horizontalRadius, verticalRadius, branchSalt);
                double cosSlope = Math.cos(slope);
                x2 += Math.cos(heading) * cosSlope * ORE_VEIN_BRANCH_STEP;
                z2 += Math.sin(heading) * cosSlope * ORE_VEIN_BRANCH_STEP;
                y2 = clamp(y2 + Math.sin(slope) * 0.45, minY + 1, maxY - 1);
            }
        }
    }

    private static boolean veinSliceMayHitChunk(ChunkAccess chunk, double centerX, double centerZ, double horizontalRadius) {
        int chunkMinX = chunk.getPos().getMinBlockX();
        int chunkMinZ = chunk.getPos().getMinBlockZ();
        double margin = horizontalRadius + 1.0;
        return centerX >= chunkMinX - margin && centerX <= chunkMinX + 16.0 + margin
            && centerZ >= chunkMinZ - margin && centerZ <= chunkMinZ + 16.0 + margin;
    }

    private static void addOreVeinSlice(
        List<ChunkTerrainPlanner.OrePlacement> placements,
        OreDefinition ore,
        BlockStatePair states,
        ChunkAccess chunk,
        ChunkTerrainPlanner.ColumnPlan[] columns,
        OreSeenSet seen,
        double centerX,
        double centerY,
        double centerZ,
        double horizontalRadius,
        double verticalRadius,
        long salt,
        int bandMin,
        int bandMax,
        int minY,
        int maxY,
        boolean uniformHeight
    ) {
        ChunkPos chunkPos = chunk.getPos();
        int chunkMinX = chunkPos.getMinBlockX();
        int chunkMinZ = chunkPos.getMinBlockZ();
        int minWorldX = Math.max(chunkMinX, (int) Math.floor(centerX - horizontalRadius));
        int maxWorldX = Math.min(chunkMinX + 15, (int) Math.ceil(centerX + horizontalRadius));
        int minWorldZ = Math.max(chunkMinZ, (int) Math.floor(centerZ - horizontalRadius));
        int maxWorldZ = Math.min(chunkMinZ + 15, (int) Math.ceil(centerZ + horizontalRadius));
        int minBlobY = Math.max(minY, (int) Math.floor(centerY - verticalRadius));
        int maxBlobY = Math.min(maxY, (int) Math.ceil(centerY + verticalRadius));
        if (minWorldX > maxWorldX || minWorldZ > maxWorldZ || minBlobY > maxBlobY) {
            return;
        }
        double invH = 1.0 / Math.max(0.001, horizontalRadius);
        double invV = 1.0 / Math.max(0.001, verticalRadius);
        for (int worldX = minWorldX; worldX <= maxWorldX; worldX++) {
            double dx = (worldX + 0.5 - centerX) * invH;
            double dx2 = dx * dx;
            if (dx2 > 1.0) {
                continue;
            }
            int localX = worldX - chunkMinX;
            for (int worldZ = minWorldZ; worldZ <= maxWorldZ; worldZ++) {
                double dz = (worldZ + 0.5 - centerZ) * invH;
                double horiz = dx2 + dz * dz;
                if (horiz > 1.0) {
                    continue;
                }
                int localZ = worldZ - chunkMinZ;
                ChunkTerrainPlanner.ColumnPlan column = columns[localZ * 16 + localX];
                int terrainTop = column.terrainTop();
                for (int py = minBlobY; py <= maxBlobY; py++) {
                    if (py >= terrainTop) {
                        continue;
                    }
                    double dy = (py + 0.5 - centerY) * invV;
                    double density = horiz + dy * dy;
                    if (density > 1.0) {
                        continue;
                    }
                    // Deterministic edge discard (vanilla OreFeature-style), no Random in the hot voxel loop.
                    if (oreVeinHash(worldX, py, worldZ, salt) < density * 0.22) {
                        continue;
                    }
                    if (uniformHeight) {
                        if (py < bandMin || py > bandMax) {
                            continue;
                        }
                    } else if (oreHeightWeight(ore, py, bandMin, bandMax, chunk) <= 0.0) {
                        continue;
                    }
                    if (!seen.add(localX, py, localZ)) {
                        continue;
                    }
                    placements.add(new ChunkTerrainPlanner.OrePlacement(localX, py, localZ, py < 0 ? states.deepslate : states.normal));
                }
            }
        }
    }

    private static long oreVeinOriginSeed(int chunkX, int chunkZ, String oreName) {
        return deepCaveSeed((oreName.hashCode() * 0x9E3779B97F4A7C15L) ^ 0x4f52455645494e4cL, chunkX, chunkZ);
    }

    private static double oreVeinHash(int x, int y, int z, long salt) {
        long hash = salt ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xC2B2AE3D27D4EB4FL) ^ (z * 0x165667B19E3779F9L);
        hash ^= hash >>> 33;
        hash *= 0xff51afd7ed558ccdL;
        hash ^= hash >>> 33;
        return (hash & 0xffffffL) / (double) 0x1000000L;
    }

    RiverDistance nearestRiver(RuntimeData data, int x, int z, int radius) {
        return nearestRiver(data, x, z, radius, null, RiverLookupCaller.DEBUG_OR_SAMPLE);
    }

    RiverDistance nearestRiver(RuntimeData data, int x, int z, int radius, WaterShapeCache cache) {
        return nearestRiver(data, x, z, radius, cache, RiverLookupCaller.DEBUG_OR_SAMPLE);
    }

    private RiverDistance nearestRiver(RuntimeData data, int x, int z, int radius, WaterShapeCache cache, RiverLookupCaller caller) {
        NearestRiverKey key = new NearestRiverKey(x, z, radius);
        if (cache != null) {
            RiverDistance cached = cache.nearestRivers.get(key);
            if (cached != null) {
                return cached;
            }
        }
        ChunkLifecycleMetrics.WaterPlanStats stats = activeWaterStats(cache);
        boolean missingLayers = data.riverDistanceLayer == null || data.riverNearestHalfWidthLayer == null;
        if (!missingLayers) {
            int code = data.riverDistanceLayer.sampleOrDefault(x, z, 255);
            if (code < 255) {
                double blocks = code * 0.5;
                if (stats != null) {
                    stats.riverFiniteHits++;
                }
                RiverDistance result;
                if (blocks > radius) {
                    if (stats != null) {
                        stats.riverFiniteOutOfRadius++;
                    }
                    result = RiverDistance.none();
                } else {
                    int nearestHw = data.riverNearestHalfWidthLayer.sampleOrDefault(x, z, 0);
                    result = new RiverDistance(blocks, 255, nearestHw, 0, 0);
                }
                if (cache != null) {
                    cache.nearestRivers.put(key, result);
                }
                return result;
            }
            // code >= 255 / out-of-range: fall through to mask scan so outer bank columns still conform.
        }
        if (stats != null) {
            stats.riverFallbackCalls++;
            if (missingLayers) {
                stats.riverFallbackMissingLayers++;
            } else {
                stats.riverFallbackSentinel255++;
            }
            if (caller == RiverLookupCaller.COMPUTE_RIVER) {
                stats.riverFallbackCallerComputeRiver++;
            } else if (caller == RiverLookupCaller.ARTIFACT) {
                stats.riverFallbackCallerArtifact++;
            } else {
                stats.riverFallbackCallerDebugOrSample++;
            }
        }
        int bestDistanceSquared = Integer.MAX_VALUE;
        int bestScore = 0;
        int bestHalfWidth = 0;
        int bestX = 0;
        int bestZ = 0;
        RiverSearchIndex riverSearchIndex = RiverSearchIndex.empty();
        if (cache != null) {
            if (cache.lazyRiverSearchIndex != null) {
                if (cache.lazyRiverSearchIndex.covers(x, z, radius)) {
                    riverSearchIndex = cache.lazyRiverSearchIndex.getOrBuild(stats);
                }
            } else {
                riverSearchIndex = cache.riverSearchIndex;
            }
        }
        int radiusSquared = radius * radius;
        int directScanCost = Math.max(1, radius * radius * 3);
        if (!riverSearchIndex.isEmpty() && riverSearchIndex.covers(x, z, radius) && riverSearchIndex.sampleCount() <= directScanCost) {
            if (stats != null) {
                stats.riverFallbackIndexUsed++;
            }
            for (RiverSample sample : riverSearchIndex.samples) {
                int dx = sample.x() - x;
                int dz = sample.z() - z;
                int distanceSquared = dx * dx + dz * dz;
                if (distanceSquared > radiusSquared) {
                    continue;
                }
                if (distanceSquared < bestDistanceSquared || (distanceSquared == bestDistanceSquared && sample.score() > bestScore)) {
                    bestDistanceSquared = distanceSquared;
                    bestScore = sample.score();
                    bestHalfWidth = sample.halfWidth();
                    bestX = sample.x();
                    bestZ = sample.z();
                }
            }
            RiverDistance result = bestScore <= 0
                ? RiverDistance.none()
                : new RiverDistance(Math.sqrt(bestDistanceSquared), bestScore, bestHalfWidth, bestX, bestZ);
            if (cache != null) {
                cache.nearestRivers.put(key, result);
            }
            return result;
        }
        if (stats != null) {
            stats.riverFallbackDirectScan++;
        }
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                int distanceSquared = dx * dx + dz * dz;
                if (distanceSquared > radiusSquared) {
                    continue;
                }
                int score = riverLayerValue(data, x + dx, z + dz, cache);
                if (score <= 0) {
                    continue;
                }
                if (distanceSquared < bestDistanceSquared || (distanceSquared == bestDistanceSquared && score > bestScore)) {
                    bestDistanceSquared = distanceSquared;
                    bestScore = score;
                    bestHalfWidth = riverHalfWidthValue(data, x + dx, z + dz, cache);
                    bestX = x + dx;
                    bestZ = z + dz;
                }
            }
        }
        RiverDistance result = bestScore <= 0
            ? RiverDistance.none()
            : new RiverDistance(Math.sqrt(bestDistanceSquared), bestScore, bestHalfWidth, bestX, bestZ);
        if (cache != null) {
            cache.nearestRivers.put(key, result);
        }
        return result;
    }

    private int riverChannelDepth(double distance, int waterRadius) {
        int minimumWaterDepth = 2;
        int maximumDepth = riverCarveDepth;
        if (waterRadius > 0) {
            maximumDepth = Math.max(maximumDepth, minimumWaterDepth + 1);
        }
        if (maximumDepth <= minimumWaterDepth) {
            return minimumWaterDepth;
        }
        double radius = Math.max(1.0, waterRadius + 0.5);
        double edge = smoothstep(distance / radius);
        return minimumWaterDepth + (int) Math.round((maximumDepth - minimumWaterDepth) * (1.0 - edge));
    }

    private int riverBankDrop(double distance, int waterRadius, int bankRadius) {
        double dOut = distance - waterRadius;
        if (dOut <= 0.0 || distance > bankRadius) {
            return 0;
        }
        double reach = Math.max(1.0, bankRadius - waterRadius);
        int maxDrop = Math.min(2, Math.max(1, riverCarveDepth - 1));
        double talusDrop = maxDrop - RiverChannelForm.bankRise(dOut, maxDrop, reach, 0.55);
        return Math.max(0, (int) Math.round(Math.clamp(talusDrop, 0.0, maxDrop)));
    }

    private BlockState surfaceGeologyBlock(int x, int z, int y) {
        RuntimeData data = data();
        if (data == null || data.surfaceLayer == null) {
            return y < 0 ? Blocks.DEEPSLATE.defaultBlockState() : Blocks.STONE.defaultBlockState();
        }
        int classId = data.surfaceLayer.sampleOrDefault(x, z, 0);
        if (classId == 0) {
            return y < 0 ? Blocks.DEEPSLATE.defaultBlockState() : Blocks.STONE.defaultBlockState();
        }
        return surfaceBlockCache.computeIfAbsent(classId, id -> resolveSurfaceBlock(data, id, y));
    }

    private BlockState resolveSurfaceBlock(RuntimeData data, int classId, int y) {
        SurfaceGeologyClass surfaceClass = data.manifest.surfaceGeologyClasses.get(classId);
        if (surfaceClass == null || classId == 0) {
            return y < 0 ? Blocks.DEEPSLATE.defaultBlockState() : Blocks.STONE.defaultBlockState();
        }
        OptionalBlock primary = blockState(surfaceClass.block());
        if (primary.state != null) {
            return primary.state;
        }
        OptionalBlock fallback = blockState(surfaceClass.fallbackBlock());
        if (fallback.state != null) {
            UkGeoMod.LOGGER.warn("Surface geology class {} uses fallback block {} because {} is missing", surfaceClass.name(), surfaceClass.fallbackBlock(), surfaceClass.block());
            return fallback.state;
        }
        UkGeoMod.LOGGER.warn("Surface geology class {} has no resolvable block; using stone", surfaceClass.name());
        return Blocks.STONE.defaultBlockState();
    }

    public int surfaceY(int x, int z) {
        RuntimeData data = data();
        if (data == null) {
            return fallbackHeight;
        }
        int decimetres = data.height.sampleDecimetresOrNodata(x, z);
        if (decimetres == R16HeightTileLayer.NODATA) {
            return waterFloorY(data, x, z, oceanDeepFloorY());
        }
        int rawSurfaceY = rawSurfaceY(x, z, decimetres);
        return waterSmoothedSurfaceY(data, null, x, z, decimetres, rawSurfaceY, null);
    }

    /**
     * Lightweight column snapshot for Distant Horizons LOD generation.
     * Reuses {@link #surfaceY(int, int)} / vegetation / river distance — no ores, caves, or full river shaping.
     */
    public LodColumnSample sampleLodColumn(int x, int z) {
        int surface = surfaceY(x, z);
        RuntimeData runtime = data();
        boolean hasHeight = runtime != null && hasHeightData(runtime, null, x, z);
        BlockState surfaceRock = hasHeight ? sampleSurfaceRock(runtime, x, z, surface) : defaultBaseRock(surface);
        BlockState exposedSurfaceRock = ChunkTerrainPlanner.exposedSurfaceRock(x, z, surfaceRock);
        int maxY = minY + genDepth;

        int vegetationClass = 0;
        boolean riverWater = false;
        int waterSurfaceY = surface;
        int terrainFloorY = surface;
        BlockState floorMaterial = Blocks.DIRT.defaultBlockState();
        int canopyTopY = 0;
        boolean steep = false;
        boolean coastalBeach = false;

        if (runtime != null) {
            vegetationClass = sampleVegetationClass(runtime, x, z);

            // Share water geometry with full generation; independent LOD lake/river
            // approximations can reintroduce raised planes and square shore corners.
            if (hasHeight && (vegetationClass == VEGETATION_FRESHWATER || riverReachIdAt(runtime, x, z) != 0)) {
                RiverShape shape = computeSurfaceWaterShape(runtime, null, x, z, surface, minY, vegetationClass);
                riverWater = shape.hasWater();
                waterSurfaceY = shape.waterSurfaceY();
                terrainFloorY = shape.terrainSurfaceY();
                floorMaterial = shape.floorMaterial();
            }

            // canopyTopY stays 0 — custom DH LODs omit woodland leaf canopy cubes.

            // Cheap steep / coastal flags (mirror ChunkTerrainPlanner; no full height grids).
            if (hasHeight) {
                steep = isLodSteep(x, z, surface);
                coastalBeach = lodBeachSandDepth(runtime, x, z, steep) > 0;
                RockCover.Cover cover = groundCover(runtime, null, x, z, vegetationClass);
                if (cover != null) {
                    // Covered rocky ground goes through the steep path too, which shows its grass.
                    steep = steep || cover != RockCover.Cover.GRASS || vegetationClass == VEGETATION_ROCKY;
                    exposedSurfaceRock = ChunkTerrainPlanner.coverState(cover, surfaceRock);
                }
            }
        }

        return new LodColumnSample(
            surface,
            seaLevelY,
            minY,
            maxY,
            hasHeight,
            surfaceRock,
            exposedSurfaceRock,
            vegetationClass,
            riverWater,
            waterSurfaceY,
            terrainFloorY,
            floorMaterial,
            canopyTopY,
            steep,
            coastalBeach
        );
    }

    /** Cheap steep check: 4-neighbor step=4, delta >= 6 (same as ChunkTerrainPlanner). */
    private boolean isLodSteep(int x, int z, int surface) {
        int max = surface;
        int min = surface;
        int step = 4;
        int[] offsets = {step, 0, -step, 0, 0, step, 0, -step};
        for (int i = 0; i < offsets.length; i += 2) {
            int neighbor = surfaceY(x + offsets[i], z + offsets[i + 1]);
            max = Math.max(max, neighbor);
            min = Math.min(min, neighbor);
        }
        return max - min >= 6;
    }

    /**
     * Beach sand for one LOD column, using the same water field and {@link ShoreBeach} rules as
     * {@link ChunkTerrainPlanner}; neighbour states are evaluated on demand from raw surface heights.
     */
    private int lodBeachSandDepth(RuntimeData runtime, int x, int z, boolean steep) {
        if (steep) {
            return 0;
        }
        int chunkMinX = x & ~15;
        int chunkMinZ = z & ~15;
        long chunkKey = cacheKey(chunkMinX >> 4, chunkMinZ >> 4);
        Boolean mayExist = lodBeachChunkCache.get(chunkKey);
        if (mayExist == null) {
            ChunkLakeWindow lakeWindow = lakeSurface != null ? chunkLakeWindow(chunkMinX, chunkMinZ) : null;
            mayExist = beachWaterMayExist(runtime, null, chunkMinX, chunkMinZ, lakeWindow);
            lodBeachChunkCache.putIfAbsent(chunkKey, mayExist);
        }
        if (!mayExist) {
            return 0;
        }
        CombinedWaterField.BeachGrid grid = obtainCombinedWaterField(runtime, null, x, z, null, null).beachGrid();
        if (grid == null) {
            return 0;
        }
        int originX = chunkMinX - CombinedWaterField.BEACH_BORDER;
        int originZ = chunkMinZ - CombinedWaterField.BEACH_BORDER;
        int span = 2 * ShoreBeach.NEIGHBOURHOOD + 1;
        byte[] states = new byte[span * span];
        java.util.Arrays.fill(states, (byte) -1);
        ShoreBeach.Cells cells = new ShoreBeach.Cells() {
            @Override
            public byte state(int qx, int qz) {
                int si = (qz - z + ShoreBeach.NEIGHBOURHOOD) * span + (qx - x + ShoreBeach.NEIGHBOURHOOD);
                byte cached = states[si];
                if (cached < 0) {
                    int gi = (qz - originZ) * CombinedWaterField.BEACH_SIZE + (qx - originX);
                    cached = ShoreBeach.baseState(grid.body()[gi], grid.dist()[gi], grid.scalePct()[gi] / 100.0f,
                        surfaceY(qx, qz) - grid.waterY()[gi], qx, qz);
                    states[si] = cached;
                }
                return cached;
            }

            @Override
            public float dist(int qx, int qz) {
                return grid.dist()[(qz - originZ) * CombinedWaterField.BEACH_SIZE + (qx - originX)];
            }

            @Override
            public byte body(int qx, int qz) {
                return grid.body()[(qz - originZ) * CombinedWaterField.BEACH_SIZE + (qx - originX)];
            }
        };
        return ShoreBeach.isSand(x, z, cells, false) ? ShoreBeach.sandDepth(x, z) : 0;
    }

    /**
     * Conservative chunk test for {@link ShoreBeach}: false only when no water of any kind lies within
     * {@link ShoreBeach#WATER_REACH} of the chunk, so skipping the water field cannot change a column.
     */
    boolean beachWaterMayExist(RuntimeData data, HeightTileWindow heightWindow, int chunkMinX, int chunkMinZ, ChunkLakeWindow chunkLakeWindow) {
        int reach = ShoreBeach.WATER_REACH;
        if (heightWindow != null) {
            if (heightWindow.mayHaveWaterNearChunk(reach)) {
                return true;
            }
        } else {
            for (int z = chunkMinZ - reach; z <= chunkMinZ + 15 + reach; z++) {
                for (int x = chunkMinX - reach; x <= chunkMinX + 15 + reach; x++) {
                    if (sampleDecimetresOrNodata(null, x, z) <= 0) {
                        return true;
                    }
                }
            }
        }
        if (lakeSurface != null && (chunkLakeWindow == null
            || CombinedWaterField.hasAnyWetInLakeWindow(chunkLakeWindow, chunkMinX - reach, chunkMinZ - reach, 16 + 2 * reach))) {
            return true;
        }
        if (data != null && data.riverStationsEnabled) {
            int radius = (int) Math.ceil(Math.sqrt(2.0) * (8 + reach)) + 1;
            if (data.riverDistanceLayer != null) {
                int code = data.riverDistanceLayer.sampleOrDefault(chunkMinX + 8, chunkMinZ + 8, 255);
                if (code < 255) {
                    return code * 0.5 <= radius;
                }
            }
            if (data.riverLayer != null) {
                return hasNearbyRiverMask(data, chunkMinX + 8, chunkMinZ + 8, radius, null);
            }
            if (data.riverDistanceLayer == null) {
                for (int z = chunkMinZ - reach; z <= chunkMinZ + 15 + reach; z++) {
                    for (int x = chunkMinX - reach; x <= chunkMinX + 15 + reach; x++) {
                        if (riverReachIdAt(data, x, z) != 0) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /** Sand depth per chunk column (0 = none), or null when the chunk has no beach. */
    int[] planBeachSandDepths(
        LazyCombinedWaterField lazyField,
        int chunkMinX,
        int chunkMinZ,
        int[] rawSurfaceGrid,
        boolean[] steepFlags,
        ChunkLifecycleMetrics.WaterPlanStats stats
    ) {
        CombinedWaterField.BeachGrid grid = lazyField.getOrBuild(stats).beachGrid();
        if (grid == null) {
            return null;
        }
        int[] depths = new int[256];
        ShoreBeach.planChunk(
            chunkMinX, chunkMinZ, CombinedWaterField.BEACH_BORDER,
            grid.dist(), grid.body(), grid.waterY(), grid.scalePct(),
            rawSurfaceGrid, steepFlags, BEACH_STATE_SCRATCH.get(), depths
        );
        return depths;
    }

    /** DH-free LOD column inputs (see {@link #sampleLodColumn(int, int)}). */
    public record LodColumnSample(
        int surfaceY,
        int seaLevelY,
        int minY,
        int maxY,
        boolean hasHeightData,
        BlockState surfaceRock,
        BlockState exposedSurfaceRock,
        int vegetationClass,
        boolean riverWater,
        int waterSurfaceY,
        int terrainFloorY,
        BlockState floorMaterial,
        int canopyTopY,
        boolean steep,
        boolean coastalBeach
    ) {
    }

    int computeSurfaceY(RuntimeData data, HeightTileWindow heightWindow, int x, int z) {
        return computeSurfaceY(data, heightWindow, x, z, null);
    }

    int computeSurfaceY(RuntimeData data, HeightTileWindow heightWindow, int x, int z, WaterShapeCache cache) {
        return computeSurfaceY(data, heightWindow, x, z, cache, true);
    }

    /** Surface with the plain sea floor under tidal rivers. Bank and beach rules read this one, so river beds never move them. */
    int computeSurfaceYWithoutRiverBeds(RuntimeData data, HeightTileWindow heightWindow, int x, int z) {
        return computeSurfaceY(data, heightWindow, x, z, null, false);
    }

    /** @return {@code surfaces} with the beds of tidal rivers put in, or the same array when there are none. */
    int[] withRiverBeds(RuntimeData data, HeightTileWindow heightWindow, int[] surfaces, int gridSize, int minX, int minZ) {
        int[] result = surfaces;
        for (int index = 0; index < surfaces.length; index++) {
            int x = minX + index % gridSize;
            int z = minZ + index / gridSize;
            if (surfaces[index] >= seaLevelY || wideRiverBed(data, x, z) == null) {
                continue;
            }
            int surfaceY = computeSurfaceY(data, heightWindow, x, z);
            if (surfaceY != surfaces[index]) {
                if (result == surfaces) {
                    result = surfaces.clone();
                }
                result[index] = surfaceY;
            }
        }
        return result;
    }

    private int computeSurfaceY(RuntimeData data, HeightTileWindow heightWindow, int x, int z, WaterShapeCache cache, boolean riverBeds) {
        // Structure/base-height queries have no chunk window; use the cached dataset then.
        int decimetres = sampleDecimetresOrNodata(heightWindow, x, z);
        // NODATA / dm<=0 / river-claimed or near-NODATA micro-heights → open-ocean floor.
        // Inland positive non-emergent floodplain (fails DryLandSeedPolicy) → flat dry at sea level.
        if (decimetres == HeightTileWindow.NODATA) {
            // Negative DEM reads as NODATA here; inland 0..-5 m (Fens, Broads) is shallow marsh, not sea floor.
            int rawDecimetres = rawDecimetresSafe(heightWindow, data, x, z);
            if (rawDecimetres != HeightTileWindow.NODATA && isFenlandColumn(heightWindow, data, x, z, rawDecimetres, cache)) {
                return Fenland.surfaceY(seaLevelY, x, z, rawDecimetres);
            }
            return waterFloorY(riverBeds ? data : null, heightWindow, x, z, oceanDeepFloorY(), cache);
        }
        if (!isEffectiveDryLand(heightWindow, data, x, z)) {
            // DEM exactly 0 m inland: same shallow marsh.
            if (isFenlandColumn(heightWindow, data, x, z, decimetres, cache)) {
                return Fenland.surfaceY(seaLevelY, x, z, decimetres);
            }
            if (decimetres <= 0
                || hasActiveRiverWetClaim(data, x, z, cache)
                || nearOpenOceanNodata(heightWindow, data, x, z)) {
                return waterFloorY(riverBeds ? data : null, heightWindow, x, z, oceanDeepFloorY(), cache);
            }
            return seaLevelY;
        }
        int rawSurfaceY = rawSurfaceY(heightWindow, x, z, decimetres);
        return waterSmoothedSurfaceY(data, heightWindow, x, z, decimetres, rawSurfaceY, cache);
    }

    private int rawSurfaceY(int x, int z, int decimetres) {
        return seaLevelY + Math.round((float) shapedHeightMetres(null, x, z, decimetres / 10.0));
    }

    private int rawSurfaceY(HeightTileWindow heightWindow, int x, int z, int decimetres) {
        return seaLevelY + Math.round((float) shapedHeightMetres(heightWindow, x, z, decimetres / 10.0));
    }

    private int waterSmoothedSurfaceY(RuntimeData data, HeightTileWindow heightWindow, int x, int z, int decimetres, int rawSurfaceY, WaterShapeCache cache) {
        if (decimetres <= 0) {
            // DEM at/below sea: bowl toward open-ocean depth. Do NOT cap deepFloor at sea-2
            // (that froze every sea column as a depth-2 shelf / upside-down sombrero).
            return waterFloorY(data, heightWindow, x, z, oceanDeepFloorY(), cache);
        }
        if (rawSurfaceY <= seaLevelY) {
            return rawSurfaceY;
        }
        ChunkLifecycleMetrics.WaterPlanStats stats = activeWaterStats(cache);
        // Identity for all water distances: h<=1 (beach target sea+1) and h>=39 (talus fade).
        if (RiverBankFit.shoreSurfaceYAlwaysIdentity(rawSurfaceY, seaLevelY)) {
            if (stats != null) {
                stats.shoreSmoothEarlyOuts++;
            }
            return rawSurfaceY;
        }
        long startNanos = stats != null ? System.nanoTime() : 0L;
        Optional<WaterDistance> nearestWater = nearestHeightWater(heightWindow, x, z, WATER_EDGE_SMOOTHING_RADIUS, cache);
        if (stats != null) {
            stats.shoreSmoothNanos += Math.max(0L, System.nanoTime() - startNanos);
        }
        if (nearestWater.isEmpty()) {
            return rawSurfaceY;
        }
        return RiverBankFit.shoreSurfaceY(rawSurfaceY, seaLevelY, nearestWater.get().blocks(), WATER_EDGE_SMOOTHING_RADIUS);
    }

    private int waterFloorY(RuntimeData data, HeightTileWindow heightWindow, int x, int z, int deepFloorY) {
        return waterFloorY(data, heightWindow, x, z, deepFloorY, null);
    }

    /**
     * Floor of a sea column: the sea floor, or a river bed where the water is a tidal river ({@link WideRiverBed}).
     * Without {@code data} it is always the plain sea floor.
     */
    private int waterFloorY(RuntimeData data, HeightTileWindow heightWindow, int x, int z, int deepFloorY, WaterShapeCache cache) {
        WideRiverBed.Bed bed = wideRiverBed(data, x, z);
        int seaFloor = seaFloorY(heightWindow, x, z, deepFloorY, cache);
        return bed == null ? seaFloor : towardRiverBed(seaFloor, riverFloorY(bed, x, z, deepFloorY), bed);
    }

    /** @return null where {@link WideRiverBed} does not apply */
    private WideRiverBed.Region wideRiverRegion(RuntimeData data, int x, int z) {
        if (data == null || !data.riverStationsEnabled || data.riverHalfWidthLayer == null || data.height == null) {
            return null;
        }
        int regionX = Math.floorDiv(x, WideRiverBed.REGION);
        int regionZ = Math.floorDiv(z, WideRiverBed.REGION);
        long key = cacheKey(regionX, regionZ);
        WideRiverBed.LazyRegion region = wideRiverRegions.get(key);
        if (region == null) {
            WideRiverBed.LazyRegion created = new WideRiverBed.LazyRegion();
            WideRiverBed.LazyRegion existing = wideRiverRegions.putIfAbsent(key, created);
            region = existing == null ? created : existing;
        }
        return region.get(() -> buildWideRiverRegion(data, regionX, regionZ));
    }

    /**
     * How many blocks from the top down of each column are a river's bank, which caves must not break: near the water all
     * of it down to {@link #WATERBED_PROTECTION_DEPTH} blocks below the water level, as deep as they stay out of the bed.
     *
     * @return null if the chunk has no such bank
     */
    int[] riverBankDepths(
        RuntimeData data, ChunkTerrainPlanner.ColumnPlan[] columns, int chunkMinX, int chunkMinZ,
        LazyCombinedWaterField waterField, ChunkLifecycleMetrics.WaterPlanStats stats
    ) {
        WideRiverBed.Region region = wideRiverRegion(data, chunkMinX, chunkMinZ);
        int[] depths = null;
        for (int index = 0; region != null && index < columns.length; index++) {
            int x = chunkMinX + index % 16;
            int z = chunkMinZ + index / 16;
            double share = region.bankShare(x, z);
            if (share <= 0.0 || ChunkTerrainPlanner.plannedWaterSurfaceY(columns[index], seaLevelY) != Integer.MIN_VALUE) {
                continue;
            }
            CombinedWaterField field = waterField.getOrBuild(stats);
            // The field measures to rivers and lakes only; where the sea in a tidal river is nearer, that is the water.
            int waterY = field.shoreOrBankDistance(index) > region.waterDistance(x, z) + 1.0 ? seaLevelY : field.waterY(index);
            if (depths == null) {
                depths = new int[columns.length];
            }
            depths[index] = (int) Math.round(share * (WATERBED_PROTECTION_DEPTH + Math.max(0, columns[index].terrainTop() - waterY)));
        }
        return depths;
    }

    private WideRiverBed.Bed wideRiverBed(RuntimeData data, int x, int z) {
        WideRiverBed.Region region = wideRiverRegion(data, x, z);
        WideRiverBed.Bed bed = region == null ? null : region.at(x, z);
        if (bed != null && isEffectiveLakeCell(data, x, z, null)
            && data.height.sampleState(x, z) == R16HeightTileLayer.HeightSampleState.VALID) {
            // Land cover marks parts of the river itself as lake. Those are river; lagoons further off stay lakes.
            return bed.scaled(WideRiverBed.lakeWeight(riverDistanceBlocks(data, x, z)));
        }
        return bed;
    }

    /** Blocks to the mapped river, or infinity beyond the dataset's search radius. */
    private double riverDistanceBlocks(RuntimeData data, int x, int z) {
        if (riverReachIdAt(data, x, z) != 0) {
            return 0.0;
        }
        int halfBlocks = data.riverDistanceLayer == null ? 255 : data.riverDistanceLayer.sampleOrDefault(x, z, 255);
        return halfBlocks >= 255 ? Double.POSITIVE_INFINITY : halfBlocks * 0.5;
    }

    private WideRiverBed.Region buildWideRiverRegion(RuntimeData data, int regionX, int regionZ) {
        return WideRiverBed.build(new WideRiverBed.Cells() {
            private final DryLandSeedPolicy landPolicy = dryLandSeedPolicy();
            private HeightTileWindow heights;

            /** Asked of wet columns only. Same rules as {@link CombinedWaterField#KIND_OCEAN}: missing height data is no sea. */
            @Override
            public boolean sea(int x, int z) {
                R16HeightTileLayer.HeightSampleState state = heights.sampleState(x, z);
                if (state != R16HeightTileLayer.HeightSampleState.VALID) {
                    return state.isRepresentedOcean();
                }
                return !isDryLandSeedAt(heights, landPolicy, x, z)
                    && (data.vegetationLayer == null || data.vegetationLayer.sampleOrDefault(x, z, 0) != VEGETATION_FRESHWATER)
                    && (heights.rawDecimetresOrNodata(x, z) <= 0
                        || hasActiveRiverWetClaim(data, x, z, null)
                        || nearOpenOceanNodata(heights, data, x, z));
            }

            @Override
            public boolean wet(int x, int z) {
                loadHeights();
                // Lagoons and fen marsh are banks: their shallow water must not be dug out to river depth.
                if (!isDryLandSeedAt(heights, landPolicy, x, z)
                    && !(Fenland.ENABLED
                        && Fenland.isFenDecimetres(heights.rawDecimetresOrNodata(x, z))
                        && farFromOpenSea(heights, data, x, z))) {
                    return true;
                }
                return hasActiveRiverWetClaim(data, x, z, null)
                    // Raw land cover, not LakeSurface: its shared cache would be flushed by a scan this wide.
                    || data.vegetationLayer != null
                        && data.vegetationLayer.sampleOrDefault(x, z, 0) == VEGETATION_FRESHWATER
                        && WideRiverBed.lakeWeight(riverDistanceBlocks(data, x, z)) >= 0.5;
            }

            @Override
            public boolean shapesSeaFloor(int x, int z) {
                // Column by column: the window's own land map would cover everything it holds.
                return HeightTileWindow.isOceanFloorLandSeedSample(
                    landPolicy,
                    heights.decimetresOrNodata(x, z),
                    heights.decimetresOrNodata(x - 1, z),
                    heights.decimetresOrNodata(x + 1, z),
                    heights.decimetresOrNodata(x, z - 1),
                    heights.decimetresOrNodata(x, z + 1),
                    heights.decimetresOrNodata(x - 1, z - 1),
                    heights.decimetresOrNodata(x + 1, z - 1),
                    heights.decimetresOrNodata(x - 1, z + 1),
                    heights.decimetresOrNodata(x + 1, z + 1));
            }

            @Override
            public int riverHalfWidth(int x, int z) {
                return data.riverHalfWidthLayer.sampleOrDefault(x, z, 0);
            }

            @Override
            public int riverDepth(int x, int z) {
                loadHeights();
                int halfWidth = resolveLocalRiverHalfWidth(data, x, z, null);
                int surfaceY = rawSurfaceY(heights, x, z, Math.max(0, sampleDecimetresOrNodata(heights, x, z)));
                return riverMaxDepth(
                    localSurfaceSlope(heights, x, z, surfaceY), resolveLocalRiverOrder(data, x, z, halfWidth, null), halfWidth);
            }

            private void loadHeights() {
                if (heights == null) {
                    heights = wideRegionHeights(data, regionX, regionZ);
                }
            }
        }, regionX, regionZ, OCEAN_FLOOR_SLOPE_RADIUS);
    }

    private HeightTileWindow wideRegionHeights(RuntimeData data, int regionX, int regionZ) {
        // forChunk windows are a 16-block centre plus a margin; centre one on the region.
        int inset = (WideRiverBed.REGION - 16) / 2;
        int minX = regionX * WideRiverBed.REGION + inset;
        int minZ = regionZ * WideRiverBed.REGION + inset;
        try {
            HeightTileWindow heights = HeightTileWindow.forChunk(data.height, data.manifest, minX, minZ, inset + WideRiverBed.halo() + 2);
            // Same land test as the chunk planner's own window.
            heights.setLandSeedPolicy(dryLandSeedPolicy());
            return heights;
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private int riverFloorY(WideRiverBed.Bed bed, int x, int z, int deepFloorY) {
        double seaDepth = seaLevelY - seaFloorAt(bed.landDistance(), Math.min(deepFloorY, oceanDeepFloorY()));
        return seaLevelY - (int) Math.round(bed.depth(seaDepth, x, z));
    }

    private static int towardRiverBed(int value, int riverValue, WideRiverBed.Bed bed) {
        return bed == null ? value : (int) Math.round(lerp(value, riverValue, bed.weight()));
    }

    private int seaFloorY(HeightTileWindow heightWindow, int x, int z, int deepFloorY, WaterShapeCache cache) {
        ChunkLifecycleMetrics.WaterPlanStats stats = activeWaterStats(cache);
        long startNanos = stats != null ? System.nanoTime() : 0L;
        int targetDeepFloorY = Math.min(deepFloorY, oceanDeepFloorY());
        Optional<LandDistance> nearestLand = nearestHeightLand(heightWindow, x, z, OCEAN_FLOOR_SLOPE_RADIUS, OCEAN_FLOOR_SLOPE_SAMPLE_STEP, true, cache);
        if (stats != null) {
            stats.oceanFloorSlopeNanos += Math.max(0L, System.nanoTime() - startNanos);
        }
        if (nearestLand.isEmpty() || nearestLand.get().blocks() >= OCEAN_FLOOR_SLOPE_RADIUS) {
            return targetDeepFloorY;
        }

        return Math.round((float) seaFloorAt(nearestLand.get().blocks(), targetDeepFloorY));
    }

    private double seaFloorAt(double landBlocks, int targetDeepFloorY) {
        double distanceFraction = Math.clamp(landBlocks / Math.max(1.0, OCEAN_FLOOR_SLOPE_RADIUS), 0.0, 1.0);
        // curve < 1 deepens sooner from shore (less long flat shelf); avoid vertical rim cliff.
        double slopeWeight = Math.pow(smoothstep(distanceFraction), Math.max(0.2D, OCEAN_FLOOR_SLOPE_CURVE));
        int shoreFloorY = seaLevelY - SHALLOW_WATER_DEPTH;
        return lerp(shoreFloorY, targetDeepFloorY, slopeWeight);
    }

    private int waterFloorY(RuntimeData data, int x, int z, int deepFloorY) {
        return waterFloorY(data, null, x, z, deepFloorY);
    }

    private Optional<WaterDistance> nearestHeightWater(HeightTileWindow heightWindow, int x, int z, int radius) {
        return nearestHeightWater(heightWindow, x, z, radius, null);
    }

    private Optional<WaterDistance> nearestHeightWater(HeightTileWindow heightWindow, int x, int z, int radius, WaterShapeCache cache) {
        Optional<DistanceSample> sample = nearestHeightSample(heightWindow, x, z, radius, WATER_EDGE_SAMPLE_STEP, true, true, cache);
        return sample.map(distance -> new WaterDistance(distance.blocks()));
    }

    private Optional<LandDistance> nearestHeightLand(HeightTileWindow heightWindow, int x, int z, int radius) {
        return nearestHeightLand(heightWindow, x, z, radius, WATER_EDGE_SAMPLE_STEP, true, null);
    }

    private Optional<LandDistance> nearestHeightLand(HeightTileWindow heightWindow, int x, int z, int radius, int step, boolean refine) {
        return nearestHeightLand(heightWindow, x, z, radius, step, refine, null);
    }

    private Optional<LandDistance> nearestHeightLand(HeightTileWindow heightWindow, int x, int z, int radius, int step, boolean refine, WaterShapeCache cache) {
        Optional<DistanceSample> sample = nearestHeightSample(heightWindow, x, z, radius, Math.max(1, step), false, refine, cache);
        return sample.map(distance -> new LandDistance(distance.blocks()));
    }

    private Optional<DistanceSample> nearestHeightSample(HeightTileWindow heightWindow, int x, int z, int radius, int step, boolean water, boolean refine, WaterShapeCache cache) {
        HeightDistanceKey cacheKey = cache != null ? new HeightDistanceKey(x, z, radius, Math.max(1, step), water, refine) : null;
        if (cacheKey != null) {
            Optional<DistanceSample> cached = cache.heightDistances.get(cacheKey);
            if (cached != null) {
                return cached;
            }
        }
        ChunkLifecycleMetrics.WaterPlanStats stats = activeWaterStats(cache);
        if (heightWindow != null) {
            if (!water && heightWindow.coversBox(x - radius, z - radius, x + radius, z + radius) && !heightWindow.containsAnyLand()) {
                if (stats != null) {
                    stats.oceanSlopeEarlyOuts++;
                }
                Optional<DistanceSample> empty = Optional.empty();
                if (cacheKey != null) {
                    cache.heightDistances.put(cacheKey, empty);
                }
                return empty;
            }
            if (water && !heightWindow.mayHaveWaterInDisk(x, z, radius, 4)) {
                if (stats != null) {
                    stats.shoreSmoothEarlyOuts++;
                }
                Optional<DistanceSample> empty = Optional.empty();
                if (cacheKey != null) {
                    cache.heightDistances.put(cacheKey, empty);
                }
                return empty;
            }
        }

        // WG3.5 production ocean-floor path: amortized exact land EDT when the window covers the search disk.
        if (!water && refine && step > 1
            && heightWindow != null
            && heightWindow.coversBox(x - radius, z - radius, x + radius, z + radius)) {
            if (stats != null) {
                stats.oceanSlopeRefines++;
            }
            double landBlocks = heightWindow.nearestOceanFloorLandBlocksOrNeg(x, z, radius);
            Optional<DistanceSample> result = landBlocks < 0.0
                ? Optional.empty()
                : Optional.of(new DistanceSample(landBlocks));
            if (cacheKey != null) {
                cache.heightDistances.put(cacheKey, result);
            }
            return result;
        }

        double bestDistanceSquared = Double.POSITIVE_INFINITY;
        int bestDx = 0;
        int bestDz = 0;
        int radiusSquared = radius * radius;
        long probes = 0L;

        // Land refine without a covering HeightTileWindow (unit tests / null-window callers):
        // exact Chebyshev shells from the origin so step-8 refined matches step-1.
        if (!water && refine && step > 1) {
            if (stats != null) {
                stats.oceanSlopeRefines++;
            }
            DryLandSeedPolicy landPolicy = heightWindow != null
                ? heightWindow.landSeedPolicy()
                : dryLandSeedPolicy();
            for (int shell = 0; shell <= radius; shell++) {
                int shellSq = shell * shell;
                for (int dz = -shell; dz <= shell; dz++) {
                    for (int dx = -shell; dx <= shell; dx++) {
                        if (shell > 0 && Math.max(Math.abs(dx), Math.abs(dz)) != shell) {
                            continue;
                        }
                        int distanceSquared = dx * dx + dz * dz;
                        if (distanceSquared > radiusSquared) {
                            continue;
                        }
                        probes++;
                        if (!isOceanFloorLandSeedAt(heightWindow, landPolicy, x + dx, z + dz)) {
                            continue;
                        }
                        if ((double) distanceSquared < bestDistanceSquared) {
                            bestDistanceSquared = distanceSquared;
                        }
                    }
                }
                if (bestDistanceSquared <= (double) shellSq) {
                    break;
                }
            }
            if (stats != null) {
                stats.oceanSlopeProbes += probes;
            }
            Optional<DistanceSample> result = Double.isInfinite(bestDistanceSquared)
                ? Optional.empty()
                : Optional.of(new DistanceSample(Math.sqrt(bestDistanceSquared)));
            if (cacheKey != null) {
                cache.heightDistances.put(cacheKey, result);
            }
            return result;
        }

        // Shore-smooth water stays on stepped lattice + local box refine.
        // A lattice+refine-equivalent window field was measured: synth/GB warm up, but estuary
        // landMs ~2× baseline (coarse EDT×step phases per window) → >5% estuary regression.
        // Exact Euclidean water EDT is also forbidden — it changes RiverBankFit.shoreSurfaceY.

        // Water path and land without refine: original stepped lattice (+ local box refine).
        DryLandSeedPolicy landPolicy = water
            ? null
            : (heightWindow != null ? heightWindow.landSeedPolicy() : dryLandSeedPolicy());
        for (int dz = -radius; dz <= radius; dz += step) {
            for (int dx = -radius; dx <= radius; dx += step) {
                int distanceSquared = dx * dx + dz * dz;
                if (distanceSquared > radiusSquared) {
                    continue;
                }
                probes++;
                int sample = sampleDecimetresOrNodata(heightWindow, x + dx, z + dz);
                boolean matches = water
                    ? (sample == R16HeightTileLayer.NODATA || sample <= 0)
                    : isOceanFloorLandSeedAt(heightWindow, landPolicy, x + dx, z + dz);
                if (!matches) {
                    continue;
                }
                if ((double) distanceSquared < bestDistanceSquared) {
                    bestDistanceSquared = distanceSquared;
                    bestDx = dx;
                    bestDz = dz;
                }
            }
        }

        if (Double.isInfinite(bestDistanceSquared)) {
            if (stats != null) {
                if (water) {
                    stats.shoreSmoothProbes += probes;
                } else {
                    stats.oceanSlopeProbes += probes;
                }
            }
            Optional<DistanceSample> result = Optional.empty();
            if (cacheKey != null) {
                cache.heightDistances.put(cacheKey, result);
            }
            return result;
        }

        long refineProbes = 0L;
        if (refine && step > 1) {
            if (stats != null) {
                if (water) {
                    stats.shoreSmoothRefines++;
                } else {
                    stats.oceanSlopeRefines++;
                }
            }
            int minDx = Math.max(-radius, bestDx - step);
            int maxDx = Math.min(radius, bestDx + step);
            int minDz = Math.max(-radius, bestDz - step);
            int maxDz = Math.min(radius, bestDz + step);
            for (int dz = minDz; dz <= maxDz; dz++) {
                for (int dx = minDx; dx <= maxDx; dx++) {
                    int distanceSquared = dx * dx + dz * dz;
                    if (distanceSquared > radiusSquared) {
                        continue;
                    }
                    refineProbes++;
                    int sample = sampleDecimetresOrNodata(heightWindow, x + dx, z + dz);
                    boolean matches = water
                        ? (sample == R16HeightTileLayer.NODATA || sample <= 0)
                        : isOceanFloorLandSeedAt(heightWindow, landPolicy, x + dx, z + dz);
                    if (!matches) {
                        continue;
                    }
                    if ((double) distanceSquared < bestDistanceSquared) {
                        bestDistanceSquared = distanceSquared;
                    }
                }
            }
        }

        if (stats != null) {
            if (water) {
                stats.shoreSmoothProbes += probes + refineProbes;
            } else {
                stats.oceanSlopeProbes += probes + refineProbes;
            }
        }

        Optional<DistanceSample> result = Optional.of(new DistanceSample(Math.sqrt(bestDistanceSquared)));
        if (cacheKey != null) {
            cache.heightDistances.put(cacheKey, result);
        }
        return result;
    }

    DryLandSeedPolicy dryLandSeedPolicy() {
        return new DryLandSeedPolicy(heightScale, lowlandExtraScale, lowlandCeilingMetres);
    }

    /**
     * Shared effective dry-land predicate used by CombinedWaterField Pass 1, beaches / dry shelves,
     * and {@link #computeSurfaceY}. Matches HeightTileWindow dry-land EDT / {@link HeightTileWindow#isDryLandSeedSample}
     * (emerge-above-sea after lowland scaling + 4-neighbour / ≥2-block islet rule). Ocean-floor slope
     * uses the stricter {@link HeightTileWindow#isOceanFloorLandSeedSample} instead.
     */
    boolean isEffectiveDryLand(HeightTileWindow heightWindow, RuntimeData data, int x, int z) {
        if (heightWindow != null && heightWindow.coversBox(x - 1, z - 1, x + 1, z + 1)) {
            return heightWindow.isDryLandSeedAt(x, z);
        }
        DryLandSeedPolicy policy = heightWindow != null ? heightWindow.landSeedPolicy() : dryLandSeedPolicy();
        return isDryLandSeedAt(heightWindow, data, policy, x, z);
    }

    /**
     * Inland fen column: DEM between {@link Fenland#MIN_FEN_DM} and 0 m that is not a lake or active
     * river claim and has no open sea within {@link Fenland#OPEN_SEA_CLEARANCE}. Such columns get a shallow
     * marsh surface ({@link Fenland#surfaceY}) instead of the open-sea floor; everything else keeps
     * the existing sea, lake and river rules.
     */
    boolean isFenlandColumn(HeightTileWindow heightWindow, RuntimeData data, int x, int z, int decimetres, WaterShapeCache cache) {
        if (!Fenland.ENABLED || !Fenland.isFenDecimetres(decimetres)) {
            return false;
        }
        R16HeightTileLayer.HeightSampleState state = CombinedWaterField.sampleHeightStateSafe(heightWindow, data, x, z);
        if (state != R16HeightTileLayer.HeightSampleState.VALID && state != R16HeightTileLayer.HeightSampleState.NEGATIVE_BATHY) {
            return false;
        }
        if (!farFromOpenSea(heightWindow, data, x, z)) {
            return false;
        }
        return !isEffectiveLakeCell(data, x, z, cache) && !hasActiveRiverWetClaim(data, x, z, cache);
    }

    private boolean farFromOpenSea(HeightTileWindow heightWindow, RuntimeData data, int x, int z) {
        return fenlandClearance.farFromOpenSea(x, z, (px, pz) -> Fenland.isOpenSea(
            CombinedWaterField.sampleHeightStateSafe(heightWindow, data, px, pz),
            rawDecimetresSafe(heightWindow, data, px, pz)));
    }

    /** Raw DEM decimetres (negative samples kept) from the chunk window when it covers (x, z), else the dataset. */
    static int rawDecimetresSafe(HeightTileWindow heightWindow, RuntimeData data, int x, int z) {
        if (heightWindow != null && heightWindow.coversBox(x, z, x, z)) {
            return heightWindow.rawDecimetresOrNodata(x, z);
        }
        return data == null || data.height == null ? HeightTileWindow.NODATA : data.height.sampleRawDecimetresOrNodata(x, z);
    }

    /** Chebyshev radius for treating positive non-emergent DEM as open-sea micro-heights. */
    private static final int OPEN_OCEAN_NODATA_RADIUS = 12;

    /**
     * True when (x,z) sits in or beside true NODATA ocean — isolated micro-heights in open sea
     * must stay ocean floor, not inland dry shelves.
     */
    boolean nearOpenOceanNodata(HeightTileWindow heightWindow, RuntimeData data, int x, int z) {
        int r = OPEN_OCEAN_NODATA_RADIUS;
        for (int dz = -r; dz <= r; dz++) {
            for (int dx = -r; dx <= r; dx++) {
                if (CombinedWaterField.sampleHeightStateSafe(heightWindow, data, x + dx, z + dz)
                    == R16HeightTileLayer.HeightSampleState.NODATA) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Active river wet claim matching CombinedWaterField Pass 1 (reach id + raw water + base wet cell).
     */
    boolean hasActiveRiverWetClaim(RuntimeData data, int x, int z, WaterShapeCache cache) {
        if (data == null || !data.riverStationsEnabled) {
            return false;
        }
        if (riverReachIdAt(data, x, z) == 0) {
            return false;
        }
        if (riverWaterYRaw(data, x, z) == RiverStationColumn.WATER_NODATA) {
            return false;
        }
        return CombinedWaterField.isBaseWetRiverCell(this, data, x, z, cache);
    }

    private boolean isDryLandSeedAt(HeightTileWindow heightWindow, DryLandSeedPolicy policy, int wx, int wz) {
        return isDryLandSeedAt(heightWindow, null, policy, wx, wz);
    }

    private boolean isDryLandSeedAt(
        HeightTileWindow heightWindow,
        RuntimeData data,
        DryLandSeedPolicy policy,
        int wx,
        int wz
    ) {
        return HeightTileWindow.isDryLandSeedSample(
            policy,
            sampleDecimetresForDryLand(heightWindow, data, wx, wz),
            sampleDecimetresForDryLand(heightWindow, data, wx - 1, wz),
            sampleDecimetresForDryLand(heightWindow, data, wx + 1, wz),
            sampleDecimetresForDryLand(heightWindow, data, wx, wz - 1),
            sampleDecimetresForDryLand(heightWindow, data, wx, wz + 1)
        );
    }

    private boolean isOceanFloorLandSeedAt(HeightTileWindow heightWindow, DryLandSeedPolicy policy, int wx, int wz) {
        return isOceanFloorLandSeedAt(heightWindow, null, policy, wx, wz);
    }

    private boolean isOceanFloorLandSeedAt(
        HeightTileWindow heightWindow,
        RuntimeData data,
        DryLandSeedPolicy policy,
        int wx,
        int wz
    ) {
        if (heightWindow != null && heightWindow.coversBox(wx - 1, wz - 1, wx + 1, wz + 1)) {
            return heightWindow.isOceanFloorLandSeedAt(wx, wz);
        }
        return HeightTileWindow.isOceanFloorLandSeedSample(
            policy,
            sampleDecimetresForDryLand(heightWindow, data, wx, wz),
            sampleDecimetresForDryLand(heightWindow, data, wx - 1, wz),
            sampleDecimetresForDryLand(heightWindow, data, wx + 1, wz),
            sampleDecimetresForDryLand(heightWindow, data, wx, wz - 1),
            sampleDecimetresForDryLand(heightWindow, data, wx, wz + 1),
            sampleDecimetresForDryLand(heightWindow, data, wx - 1, wz - 1),
            sampleDecimetresForDryLand(heightWindow, data, wx + 1, wz - 1),
            sampleDecimetresForDryLand(heightWindow, data, wx - 1, wz + 1),
            sampleDecimetresForDryLand(heightWindow, data, wx + 1, wz + 1)
        );
    }

    private int sampleDecimetresForDryLand(HeightTileWindow heightWindow, RuntimeData data, int x, int z) {
        if (heightWindow != null && heightWindow.coversBox(x, z, x, z)) {
            return heightWindow.decimetresOrNodata(x, z);
        }
        if (data != null && data.height != null) {
            return data.height.sampleDecimetresOrNodata(x, z);
        }
        return sampleDecimetresOrNodata(heightWindow, x, z);
    }

    private int sampleDecimetresOrNodata(HeightTileWindow heightWindow, int x, int z) {
        RuntimeData data = heightWindow == null ? data() : null;
        return HeightTileWindow.sampleDecimetresOrNodata(heightWindow, data == null ? null : data.height, x, z);
    }

    private double shapedHeightMetres(HeightTileWindow heightWindow, int x, int z, double metres) {
        double highlandWeight = smoothstep((metres - highlandStartMetres) / (highlandFullMetres - highlandStartMetres));
        if (highlandWeight > 0.0 && highlandSmoothingRadius > 0) {
            double smoothed = smoothedMetres(heightWindow, x, z, highlandSmoothingRadius).orElse(metres);
            RuntimeData data = runtimeData;
            if (smoothed > metres && data != null && data.riverStationsEnabled
                && data.riverDistanceLayer != null && data.riverNearestHalfWidthLayer != null) {
                int code = data.riverDistanceLayer.sampleOrDefault(x, z, 255);
                if (code < 255 && riverReachIdAt(data, x, z) != 0) {
                    int radius = data.riverLayer != null
                        ? Math.max(0, riverWidenRadius)
                        : Math.max(MIN_RIVER_CHANNEL_HALF_WIDTH,
                            Math.max(riverWidenRadius, data.riverNearestHalfWidthLayer.sampleOrDefault(x, z, 0)));
                    // Stations were baked from the source DEM; river_distance is distance outside the wet mask.
                    smoothed = RiverBankFit.preserveValleyMetres(metres, smoothed, code * 0.5, radius);
                }
            }
            metres = lerp(metres, smoothed, highlandWeight);
        }
        double lowlandWeight = metres <= 0.0 ? 1.0 : 1.0 - Math.clamp(metres / lowlandCeilingMetres, 0.0, 1.0);
        double scale = heightScale + lowlandExtraScale * lowlandWeight;
        scale = lerp(scale, highlandScale, highlandWeight);
        return metres * scale;
    }

    private Optional<Double> smoothedMetres(HeightTileWindow heightWindow, int x, int z, int radius) {
        double total = 0.0;
        int count = 0;
        int step = Math.max(1, radius / 2);
        for (int dz = -radius; dz <= radius; dz += step) {
            for (int dx = -radius; dx <= radius; dx += step) {
                int sample = sampleDecimetresOrNodata(heightWindow, x + dx, z + dz);
                if (sample != R16HeightTileLayer.NODATA) {
                    total += sample / 10.0;
                    count++;
                }
            }
        }
        return count == 0 ? Optional.empty() : Optional.of(total / count);
    }

    private OptionalInt smoothedSurfaceY(HeightTileWindow heightWindow, int x, int z, int radius) {
        int total = 0;
        int count = 0;
        int step = Math.max(1, radius / 2);
        for (int dz = -radius; dz <= radius; dz += step) {
            for (int dx = -radius; dx <= radius; dx += step) {
                int sample = sampleDecimetresOrNodata(heightWindow, x + dx, z + dz);
                if (sample != R16HeightTileLayer.NODATA) {
                    total += seaLevelY + Math.round((float) shapedHeightMetres(heightWindow, x + dx, z + dz, sample / 10.0));
                    count++;
                }
            }
        }
        return count == 0 ? OptionalInt.empty() : OptionalInt.of(Math.round((float) total / count));
    }

    private static double smoothstep(double value) {
        double t = Math.clamp(value, 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    private static double lerp(double start, double end, double amount) {
        return start + (end - start) * amount;
    }

    private static double normalOreAttempts(OreDefinition ore, int score) {
        if (ore.hasScoreLayer()) {
            return ore.baseAttempts() + Math.round(ore.maxBonusAttempts() * (Math.clamp(score, 0, 255) / 255.0f));
        }
        return ore.baseAttempts() + ore.maxBonusAttempts();
    }

    private static int scaledOreAttempts(double normalAttempts, boolean inOreArea, java.util.Random random) {
        double multiplier = inOreArea ? ORE_AREA_ATTEMPT_MULTIPLIER : BACKGROUND_ORE_ATTEMPT_MULTIPLIER;
        double scaled = normalAttempts * multiplier;
        int wholeAttempts = (int) scaled;
        double fractionalAttempt = scaled - wholeAttempts;
        if (fractionalAttempt <= 0.0) {
            return wholeAttempts;
        }
        return wholeAttempts + (random.nextDouble() < fractionalAttempt ? 1 : 0);
    }

    private static boolean acceptOreHeight(OreDefinition ore, int y, int minY, int maxY, LevelHeightAccessor level, java.util.Random random) {
        double weight = oreHeightWeight(ore, y, minY, maxY, level);
        return weight > 0.0 && random.nextDouble() < weight;
    }

    private static double oreHeightWeight(OreDefinition ore, int y, int minY, int maxY, LevelHeightAccessor level) {
        return switch (ore.heightProfile()) {
            case UNIFORM -> y >= minY && y <= maxY ? 1.0 : 0.0;
            case TRIANGLE -> triangularHeightWeight(y, minY, scaledVanillaY(ore.vanillaPeakY(), level), maxY);
            case DEEP_BIASED -> deepOreWeight(y, minY, maxY);
            case TWO_PEAKS -> twoPeakHeightWeight(ore, y, minY, maxY, level);
        };
    }

    private static double triangularHeightWeight(int y, int minY, int peakY, int maxY) {
        if (y < minY || y > maxY) {
            return 0.0;
        }
        if (y == peakY) {
            return 1.0;
        }
        if (y < peakY) {
            return (double) (y - minY) / Math.max(1, peakY - minY);
        }
        return (double) (maxY - y) / Math.max(1, maxY - peakY);
    }

    private static double deepOreWeight(int y, int minY, int maxY) {
        if (y < minY || y > maxY) {
            return 0.0;
        }
        return 1.0 - (double) (y - minY) / Math.max(1, maxY - minY);
    }

    private static double twoPeakHeightWeight(OreDefinition ore, int y, int minY, int maxY, LevelHeightAccessor level) {
        int firstPeak = scaledVanillaY(ore.vanillaPeakY(), level);
        int secondPeak = scaledVanillaY(ore.vanillaSecondPeakY(), level);
        int valley = (firstPeak + secondPeak) >> 1;
        double lowPeak = triangularHeightWeight(y, minY, firstPeak, valley);
        double highPeak = triangularHeightWeight(y, valley, secondPeak, maxY);
        return Math.max(lowPeak, highPeak);
    }

    private static void logOreHeightProfile(OreDefinition ore, LevelHeightAccessor level, double normalAttempts, boolean inOreArea) {
        if (!DEBUG_ORE_HEIGHTS || !debuggedOreHeights.add(ore.name())) {
            return;
        }
        double multiplier = inOreArea ? ORE_AREA_ATTEMPT_MULTIPLIER : BACKGROUND_ORE_ATTEMPT_MULTIPLIER;
        int minY = scaledVanillaYFloor(ore.vanillaMinY(), level);
        int maxY = scaledVanillaYCeil(ore.vanillaMaxY(), level);
        int effectiveTerrainMaxY = effectiveOreTerrainMaxY(level);
        String peaks = switch (ore.heightProfile()) {
            case UNIFORM, DEEP_BIASED -> "-";
            case TRIANGLE -> "%s->%d".formatted(ore.vanillaPeakY(), scaledVanillaY(ore.vanillaPeakY(), level));
            case TWO_PEAKS -> "%s->%d, %s->%d".formatted(
                ore.vanillaPeakY(),
                scaledVanillaY(ore.vanillaPeakY(), level),
                ore.vanillaSecondPeakY(),
                scaledVanillaY(ore.vanillaSecondPeakY(), level)
            );
        };
        UkGeoMod.LOGGER.info(
            "Ore height profile ore={} vanillaRange={}..{} scaledRange={}..{} attemptsBeforeMultiplier={} effectiveAttempts={} profile={} peaks={} effectiveTerrainMaxY={} worldMinY={} worldMaxBuildY={} worldHeight={}",
            ore.name(),
            ore.vanillaMinY(),
            ore.vanillaMaxY(),
            minY,
            maxY,
            normalAttempts,
            normalAttempts * multiplier,
            ore.heightProfile(),
            peaks,
            effectiveTerrainMaxY,
            level.getMinBuildHeight(),
            level.getMaxBuildHeight(),
            level.getHeight()
        );
    }

    private static void logOrePlacementDebug(
        OreDefinition ore,
        LevelHeightAccessor level,
        int score,
        double normalAttempts,
        int attempts,
        int bandMin,
        int bandMax,
        int scaledPeakY,
        int skippedBandMisses,
        int acceptedCenters,
        int plannedPlacements,
        int minTerrainTop,
        int maxTerrainTop
    ) {
        if (!DEBUG_ORE_PLACEMENT || !"coal".equals(ore.name())) {
            return;
        }
        int effectiveTerrainMaxY = effectiveOreTerrainMaxY(level);
        String peak = scaledPeakY == Integer.MIN_VALUE ? "-" : Integer.toString(scaledPeakY);
        String terrainTopRange = attempts == 0 ? "-" : "%d..%d".formatted(minTerrainTop, maxTerrainTop);
        boolean intersectsAttemptedTerrain = attempts > 0 && bandMin <= maxTerrainTop - 1 && bandMax >= level.getMinBuildHeight() + 1;
        UkGeoMod.LOGGER.info(
            "Ore placement debug ore={} chunk={} score={} attemptsBeforeMultiplier={} attempts={} vanillaBand={}..{} vanillaPeak={} scaledBand={}..{} scaledPeak={} effectiveTerrainMaxY={} worldMinY={} worldMaxBuildY={} worldHeight={} attemptedTerrainTop={} bandIntersectsAttemptedTerrain={} skippedBandMisses={} acceptedCenters={} plannedPlacements={}",
            ore.name(),
            level instanceof ChunkAccess chunk ? chunk.getPos() : "?",
            score,
            normalAttempts,
            attempts,
            ore.vanillaMinY(),
            ore.vanillaMaxY(),
            ore.vanillaPeakY(),
            bandMin,
            bandMax,
            peak,
            effectiveTerrainMaxY,
            level.getMinBuildHeight(),
            level.getMaxBuildHeight(),
            level.getHeight(),
            terrainTopRange,
            intersectsAttemptedTerrain,
            skippedBandMisses,
            acceptedCenters,
            plannedPlacements
        );
    }

    private Optional<BlockStatePair> resolveOreBlocks(OreDefinition ore) {
        return blockStateCache.computeIfAbsent(ore.name(), ignored -> {
            OptionalBlock normal = blockState(ore.block());
            OptionalBlock deep = blockState(ore.deepslateBlock());
            if (normal.state == null || deep.state == null) {
                UkGeoMod.LOGGER.warn("Skipping geology layer {} because block {} or {} is missing", ore.name(), ore.block(), ore.deepslateBlock());
                return Optional.empty();
            }
            return Optional.of(new BlockStatePair(normal.state, deep.state));
        });
    }

    private OptionalBlock blockState(String id) {
        Block block = BuiltInRegistries.BLOCK.get(ResourceLocation.parse(id));
        if (block == Blocks.AIR && !"minecraft:air".equals(id)) {
            // Once per id (the result is cached): a mod is missing or renamed the block.
            UkGeoMod.LOGGER.warn("UKGeo optional plant {} is not a registered block; it will not generate", id);
            return new OptionalBlock(null);
        }
        return new OptionalBlock(block.defaultBlockState());
    }

    public TileManifest manifestOrNull() {
        RuntimeData current = data();
        return current == null ? null : current.manifest();
    }

    RuntimeData data() {
        RuntimeData current = runtimeData;
        if (current != null || attemptedDataLoad || !useConfigDataRoot) {
            return current;
        }
        synchronized (this) {
            if (runtimeData != null) {
                return runtimeData;
            }
            if (attemptedDataLoad) {
                return null;
            }
            attemptedDataLoad = true;
            Path root = explicitDataRoot != null
                ? explicitDataRoot
                : UkGeoConfig.dataRoot(Path.of(".").toAbsolutePath().normalize());
            try {
                TileManifest manifest = TileManifest.load(root);
                Map<String, U8OreTileLayer> layers = new HashMap<>();
                for (Map.Entry<String, String> entry : manifest.orePaths.entrySet()) {
                    layers.put(entry.getKey(), new U8OreTileLayer(manifest, entry.getKey(), entry.getValue()));
                }
                U8OreTileLayer surfaceLayer = manifest.surfaceGeologyPath == null ? null : new U8OreTileLayer(manifest, "surface_geology", manifest.surfaceGeologyPath);
                U8OreTileLayer vegetationLayer = manifest.vegetationPath == null
                    ? null
                    : new U8OreTileLayer(manifest, "vegetation", manifest.vegetationPath, manifest.vegetationCellBlocks, manifest.paddedWidth, manifest.paddedDepth);
                U8OreTileLayer greennessLayer = manifest.greennessPath == null
                    ? null
                    : new U8OreTileLayer(manifest, "greenness", manifest.greennessPath, manifest.greennessCellBlocks, manifest.paddedWidth, manifest.paddedDepth);
                U8OreTileLayer biomeRegionLayer = manifest.biomeRegionsPath == null
                    ? null
                    : new U8OreTileLayer(manifest, "biome_regions", manifest.biomeRegionsPath, manifest.biomeRegionsCellBlocks, manifest.paddedWidth, manifest.paddedDepth);
                U8OreTileLayer riverLayer = manifest.riversPath == null ? null : new U8OreTileLayer(manifest, "rivers", manifest.riversPath);
                U8OreTileLayer riverOrderLayer = manifest.riverOrderPath == null ? null : new U8OreTileLayer(manifest, "river_order", manifest.riverOrderPath);
                U8OreTileLayer riverHalfWidthLayer = manifest.riverHalfWidthPath == null ? null : new U8OreTileLayer(manifest, "river_half_width", manifest.riverHalfWidthPath);
                U8OreTileLayer riverDistanceLayer = manifest.riverDistancePath == null ? null : new U8OreTileLayer(manifest, "river_distance", manifest.riverDistancePath);
                U8OreTileLayer riverNearestHalfWidthLayer = manifest.riverNearestHalfWidthPath == null ? null : new U8OreTileLayer(manifest, "river_nearest_half_width", manifest.riverNearestHalfWidthPath);
                List<String> stationProblems = manifest.riverStationProblems();
                boolean riverStationsEnabled = stationProblems.isEmpty();
                U32TileLayer riverReachIdLayer = null;
                U16TileLayer riverStationIdLayer = null;
                R16IntTileLayer riverWaterYLayer = null;
                U8OreTileLayer riverFlowAzimuthLayer = null;
                if (!riverStationsEnabled) {
                    UkGeoMod.LOGGER.error(RiverStationColumn.disabledMessage(stationProblems));
                } else {
                    riverReachIdLayer = new U32TileLayer(manifest, "river_reach_id", manifest.riverReachIdStorage);
                    riverStationIdLayer = new U16TileLayer(manifest, "river_station_id", manifest.riverStationIdStorage);
                    riverWaterYLayer = new R16IntTileLayer(manifest, "river_water_y", manifest.riverWaterYStorage);
                    riverFlowAzimuthLayer = new U8OreTileLayer(manifest, "river_flow_azimuth", manifest.riverFlowAzimuthPath);
                    UkGeoMod.LOGGER.info("UKGeo river stations enabled schema={}", manifest.stationSchemaVersion);
                }
                RuntimeData loaded = new RuntimeData(manifest, new R16HeightTileLayer(manifest), surfaceLayer, vegetationLayer, greennessLayer, biomeRegionLayer, riverLayer, riverOrderLayer, riverHalfWidthLayer, riverDistanceLayer, riverNearestHalfWidthLayer, riverReachIdLayer, riverStationIdLayer, riverWaterYLayer, riverFlowAzimuthLayer, riverStationsEnabled, layers, OreSettings.defaults());
                lakeSurface = new LakeSurface(manifest.minecraftMinX, manifest.minecraftMinZ,
                    manifest.vegetationCellBlocks, manifest.width, manifest.depth, (x, z) -> {
                        if (!isLakeSourceCell(loaded, x, z, null)) {
                            return LakeSurface.NODATA;
                        }
                        int dm = loaded.height.sampleDecimetresOrNodata(x, z);
                        return dm == R16HeightTileLayer.NODATA ? LakeSurface.NODATA : rawSurfaceY(x, z, dm);
                    });
                riverArtifactCoarseCache.clear();
                riverArtifactCellCache.clear();
                chunkWaterFieldCache.clear();
                wideRiverRegions.clear();
                riverBedSquares.clear();
                // Publish the lake model before another generation thread can see the data.
                runtimeData = loaded;
                UkGeoMod.LOGGER.info("Loaded ukgeo manifest at {} with {}x{} tiles", root, manifest.tilesX(), manifest.tilesZ());
            } catch (IOException | RuntimeException ex) {
                UkGeoMod.LOGGER.warn("UK world data is missing or invalid at {}; using fallback terrain: {}", root, ex.getMessage());
                runtimeData = null;
            }
            return runtimeData;
        }
    }

    public String status() {
        RuntimeData data = data();
        if (data == null) {
            return "uk_world_data unavailable; fallback terrain active";
        }
        return "tiles=%dx%d tileSize=%d bounds=x %d..%d z %d..%d origin=%s axisScale=%.2fx%.2f heightScale=%.3f lowExtra=%.3f highScale=%.3f nodataY=%d riverRadius=%d riverDepth=%d vegetation=%s biomeRegions=%s heightCache=%s".formatted(
            data.manifest.tilesX(),
            data.manifest.tilesZ(),
            data.manifest.tileSize,
            data.manifest.minecraftMinX,
            data.manifest.minecraftMaxX,
            data.manifest.minecraftMinZ,
            data.manifest.minecraftMaxZ,
            data.manifest.originSummary(),
            data.manifest.axisScaleX,
            data.manifest.axisScaleZ,
            heightScale,
            lowlandExtraScale,
            highlandScale,
            nodataSurfaceY,
            riverWidenRadius,
            riverCarveDepth,
            data.vegetationLayer == null ? "none" : "loaded",
            data.biomeRegionLayer == null ? "none" : "loaded",
            data.height.cacheStats()
        );
    }

    private static int resolvePlanThreads() {
        int defaultThreads = Math.max(4, Runtime.getRuntime().availableProcessors() - 1);
        int configured = Integer.getInteger("ukgeo.planThreads", defaultThreads);
        // Cap raised from 12: dedicated Chunky pregen with async plan pool benefits from more
        // chunk-level planners once nested within-chunk FJP is suppressed.
        return Math.max(1, Math.min(32, configured));
    }

    private static ExecutorService createChunkPlanExecutor() {
        if (!USE_ASYNC_CHUNK_PLANNING) {
            UkGeoMod.LOGGER.info(
                "UKGeo chunk planning: mode=sync (asyncChunkPlanning={} inlineChunkPlanning={})",
                ASYNC_CHUNK_PLANNING_FLAG,
                INLINE_CHUNK_PLANNING
            );
            return null;
        }
        if (!USE_DEDICATED_PLAN_POOL) {
            UkGeoMod.LOGGER.info(
                "UKGeo chunk planning: mode=async backgroundExecutor (asyncChunkPlanning=true useDedicatedPlanPool=false)"
            );
            return null;
        }
        AtomicInteger seq = new AtomicInteger();
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "ukgeo-plan-" + seq.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        ExecutorService executor = Executors.newFixedThreadPool(PLAN_THREADS, factory);
        UkGeoMod.LOGGER.info(
            "UKGeo chunk planning: mode=async dedicatedPool threads={} names=ukgeo-plan-* (asyncChunkPlanning=true useDedicatedPlanPool=true)",
            PLAN_THREADS
        );
        return executor;
    }

    /** Snapshot player chunk positions for near/far fill counters (server tick). */
    static void refreshPlayerChunkSnapshot(MinecraftServer server) {
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) {
            playerChunkKeys = EMPTY_PLAYER_CHUNK_KEYS;
            return;
        }
        long[] keys = new long[players.size()];
        int i = 0;
        for (ServerPlayer player : players) {
            ChunkPos pos = player.chunkPosition();
            keys[i++] = ChunkPos.asLong(pos.x, pos.z);
        }
        playerChunkKeys = keys;
    }

    private static int chebyshevToNearestPlayer(ChunkPos chunkPos) {
        long[] keys = playerChunkKeys;
        if (keys.length == 0) {
            return -1;
        }
        int best = Integer.MAX_VALUE;
        for (long key : keys) {
            int dx = Math.abs(ChunkPos.getX(key) - chunkPos.x);
            int dz = Math.abs(ChunkPos.getZ(key) - chunkPos.z);
            int dist = Math.max(dx, dz);
            if (dist < best) {
                best = dist;
            }
        }
        return best;
    }

    String dumpPerfSummary() {
        perf.updateRates(System.nanoTime());
        UkGeoVegetationBiomeSource ukBiome = biomeSource instanceof UkGeoVegetationBiomeSource b ? b : null;
        return perf.dumpCompact(
            ORE_EMPTY_ORIGINS.size(),
            MAX_ORE_EMPTY_ORIGIN_CACHE,
            CHUNK_PLAN_EXECUTOR,
            null,
            ukBiome,
            FULL_BIOME_DECORATION_RUNTIME_DISABLED.get(),
            USE_ASYNC_CHUNK_PLANNING,
            USE_DEDICATED_PLAN_POOL,
            TileIoMetrics.ENABLED
        );
    }

    String dumpLifecycleSummary() {
        return perf.dumpLifecycle();
    }

    String dumpDetailedPerfSummary() {
        UkGeoVegetationBiomeSource ukBiome = biomeSource instanceof UkGeoVegetationBiomeSource b ? b : null;
        return perf.dumpDetailed(ukBiome, lakeSurface, tileCacheSummary());
    }

    void resetPerfMetrics() {
        perf.reset();
        TileIoMetrics.reset();
        if (lakeSurface != null) {
            lakeSurface.resetMetrics();
        }
        if (biomeSource instanceof UkGeoVegetationBiomeSource b) {
            b.resetPerfMetrics();
        }
        RuntimeData d = runtimeData;
        if (d != null) {
            if (d.height != null) d.height.resetCacheStats();
            if (d.surfaceLayer != null) d.surfaceLayer.resetCacheStats();
            if (d.vegetationLayer != null) d.vegetationLayer.resetCacheStats();
            if (d.greennessLayer != null) d.greennessLayer.resetCacheStats();
            if (d.biomeRegionLayer != null) d.biomeRegionLayer.resetCacheStats();
            if (d.riverLayer != null) d.riverLayer.resetCacheStats();
            if (d.riverOrderLayer != null) d.riverOrderLayer.resetCacheStats();
            if (d.riverHalfWidthLayer != null) d.riverHalfWidthLayer.resetCacheStats();
            if (d.riverDistanceLayer != null) d.riverDistanceLayer.resetCacheStats();
            if (d.riverNearestHalfWidthLayer != null) d.riverNearestHalfWidthLayer.resetCacheStats();
            if (d.riverReachIdLayer != null) d.riverReachIdLayer.resetCacheStats();
            if (d.riverStationIdLayer != null) d.riverStationIdLayer.resetCacheStats();
            if (d.riverWaterYLayer != null) d.riverWaterYLayer.resetCacheStats();
            if (d.riverFlowAzimuthLayer != null) d.riverFlowAzimuthLayer.resetCacheStats();
            for (U8OreTileLayer layer : d.oreLayers.values()) {
                layer.resetCacheStats();
            }
        }
    }

    void samplePerfTick(long nowNanos) {
        perf.sampleQueueState(nowNanos);
    }

    void recordPrefetchTicket(ChunkPos pos, long nowNanos) {
        perf.recordPrefetchTicket(pos, nowNanos);
    }

    void recordChunkFullPromotion(ChunkPos pos, long nowNanos) {
        perf.recordInstantStage(pos, ChunkLifecycleMetrics.Stage.FULL, nowNanos);
    }

    void recordChunkPacketQueued(ChunkPos pos, long nowNanos) {
        perf.recordInstantStage(pos, ChunkLifecycleMetrics.Stage.PACKET_QUEUED, nowNanos);
    }

    void recordChunkPacketSent(ChunkPos pos, long nowNanos) {
        perf.recordInstantStage(pos, ChunkLifecycleMetrics.Stage.PACKET_SENT, nowNanos);
    }

    private String tileCacheSummary() {
        RuntimeData d = runtimeData;
        if (d == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        appendCacheSnapshot(sb, "height", d.height == null ? null : d.height.cacheSnapshot());
        appendCacheSnapshot(sb, "surface", d.surfaceLayer == null ? null : d.surfaceLayer.cacheSnapshot());
        appendCacheSnapshot(sb, "veg", d.vegetationLayer == null ? null : d.vegetationLayer.cacheSnapshot());
        appendCacheSnapshot(sb, "green", d.greennessLayer == null ? null : d.greennessLayer.cacheSnapshot());
        appendCacheSnapshot(sb, "biomeReg", d.biomeRegionLayer == null ? null : d.biomeRegionLayer.cacheSnapshot());
        appendCacheSnapshot(sb, "rivers", d.riverLayer == null ? null : d.riverLayer.cacheSnapshot());
        appendCacheSnapshot(sb, "riverDist", d.riverDistanceLayer == null ? null : d.riverDistanceLayer.cacheSnapshot());
        appendCacheSnapshot(sb, "riverNearHw", d.riverNearestHalfWidthLayer == null ? null : d.riverNearestHalfWidthLayer.cacheSnapshot());
        appendCacheSnapshot(sb, "riverHw", d.riverHalfWidthLayer == null ? null : d.riverHalfWidthLayer.cacheSnapshot());
        appendCacheSnapshot(sb, "riverOrd", d.riverOrderLayer == null ? null : d.riverOrderLayer.cacheSnapshot());
        appendCacheSnapshot(sb, "riverReach", d.riverReachIdLayer == null ? null : d.riverReachIdLayer.cacheSnapshot());
        appendCacheSnapshot(sb, "riverStat", d.riverStationIdLayer == null ? null : d.riverStationIdLayer.cacheSnapshot());
        appendCacheSnapshot(sb, "riverWy", d.riverWaterYLayer == null ? null : d.riverWaterYLayer.cacheSnapshot());
        appendCacheSnapshot(sb, "riverAz", d.riverFlowAzimuthLayer == null ? null : d.riverFlowAzimuthLayer.cacheSnapshot());
        if (!d.oreLayers.isEmpty()) {
            long oreHits = 0L;
            long oreMisses = 0L;
            long oreWaits = 0L;
            long oreWaitNanos = 0L;
            long oreLoadNanos = 0L;
            int oreEntries = 0;
            for (U8OreTileLayer layer : d.oreLayers.values()) {
                TileCache.Snapshot s = layer.cacheSnapshot();
                oreHits += s.hits();
                oreMisses += s.misses();
                oreWaits += s.inFlightWaits();
                oreWaitNanos += s.inFlightWaitNanos();
                oreLoadNanos += s.loadNanos();
                oreEntries += s.entries();
            }
            if (!sb.isEmpty()) sb.append(", ");
            sb.append("ores={entries=").append(oreEntries)
              .append(",hits=").append(oreHits)
              .append(",misses=").append(oreMisses)
              .append(",waits=").append(oreWaits)
              .append(",waitMs=").append(String.format("%.3f", oreWaitNanos / 1_000_000.0))
              .append(",loadMs=").append(String.format("%.3f", oreLoadNanos / 1_000_000.0))
              .append("}");
        }
        return sb.toString();
    }

    private static void appendCacheSnapshot(StringBuilder sb, String name, TileCache.Snapshot s) {
        if (s == null) {
            return;
        }
        if (!sb.isEmpty()) {
            sb.append(", ");
        }
        sb.append(name).append("={sz=").append(s.entries()).append("/").append(s.maxEntries())
          .append(",hits=").append(s.hits())
          .append(",miss=").append(s.misses())
          .append(",waits=").append(s.inFlightWaits())
          .append(",waitMs=").append(String.format("%.3f", s.inFlightWaitNanos() / 1_000_000.0))
          .append(",loadMs=").append(String.format("%.3f", s.loadNanos() / 1_000_000.0))
          .append(",evict=").append(s.evictions()).append("}");
    }

    /**
     * Clears vein/slice/region-index caches used during bulk pregen. Safe mid-run after Chunky pause.
     * Keeps empty-origin negatives: they are deterministic from tiles+defs, and clearing them under the
     * Chunky watchdog caused rebuild storms (emptyOriginsCached≈0, avgOre dominated plan).
     */
    public static void clearPregenCaches() {
        ORE_VEIN_PLAN_CACHE.clear();
        ORE_SLICE_BAG_CACHE.clear();
        // Do NOT clear ORE_EMPTY_ORIGINS or ORE_EMPTY_ORIGIN_NAME_IDS.
        ORE_REGION_INDEX.clear();
        UkGeoMod.LOGGER.info(
            "UKGeo cleared pregen caches (vein plans, slice bags, region index; empty origins kept size={})",
            ORE_EMPTY_ORIGINS.size()
        );
    }

    public static int pregenEmptyOriginCacheSize() {
        return ORE_EMPTY_ORIGINS.size();
    }

    public static int pregenEmptyOriginCacheMax() {
        return MAX_ORE_EMPTY_ORIGIN_CACHE;
    }

    /** Aggregates plan-stage timings for continuous `/ukgeo perf` and interval logs. */
    void recordPlanStageTimings(
        long heightWindowNanos,
        long surfaceGridNanos,
        long waterPlanningNanos,
        long orePlanningNanos,
        long totalPlanNanos
    ) {
        perf.recordPlanStages(heightWindowNanos, surfaceGridNanos, waterPlanningNanos, orePlanningNanos, totalPlanNanos);
    }

    public int sampleRiverHalfWidth(int x, int z) {
        RuntimeData data = data();
        if (data == null || data.riverHalfWidthLayer == null) {
            return 0;
        }
        if (!hasHeightData(data, null, x, z)) {
            return 0;
        }
        return data.riverHalfWidthLayer.sampleOrDefault(x, z, 0);
    }

    public int sampleRiverOrder(int x, int z) {
        RuntimeData data = data();
        if (data == null || data.riverOrderLayer == null) {
            return 0;
        }
        if (!hasHeightData(data, null, x, z)) {
            return 0;
        }
        return Math.max(1, data.riverOrderLayer.sampleOrDefault(x, z, 1));
    }

    public String sampleWaterPlanLine(int x, int z) {
        RuntimeData data = data();
        if (data == null) {
            return "x=" + x + " z=" + z + " no_runtime_data";
        }
        try {
            HeightTileWindow heightWindow = HeightTileWindow.forChunk(data.height(), data.manifest(), x, z, sampleMargin());
            heightWindow.setLandSeedPolicy(dryLandSeedPolicy());
            int originalSurfaceY = computeSurfaceY(data, heightWindow, x, z);
            int vegetation = sampleVegetationClass(data, x, z);
            RiverShape shape = computeSurfaceWaterShape(data, heightWindow, x, z, originalSurfaceY, minY, vegetation);
            RiverDistance river = data.riverLayer == null ? RiverDistance.none() : nearestRiver(data, x, z, riverSearchRadius(data) + 2, null);
            int reachId = riverReachIdAt(data, x, z);
            int stationId = riverStationIdAt(data, x, z);
            int azimuth = riverAzimuthAt(data, x, z);
            OptionalInt baked = riverWaterSurfaceY(data, x, z);
            String bakedWaterY = baked.isPresent() ? Integer.toString(baked.getAsInt()) : "nodata";
            return ("x=%d z=%d riverDist=%.2f halfWidth=%d order=%d hasWater=%s bed=%d surface=%d floor=%s originalSurfaceY=%d vegetation=%d reachId=%d stationId=%d bakedWaterY=%s azimuth=%d"
                ).formatted(
                    x,
                    z,
                    river.found() ? river.blocks() : -1.0,
                    Math.max(riverWidenRadius, river.halfWidth()),
                    riverOrderValue(data, x, z, null),
                    shape.hasWater(),
                    shape.terrainSurfaceY(),
                    shape.waterSurfaceY(),
                    BuiltInRegistries.BLOCK.getKey(shape.floorMaterial().getBlock()),
                    originalSurfaceY,
                    vegetation,
                    reachId,
                    stationId,
                    bakedWaterY,
                    azimuth
                );
        } catch (IOException e) {
            return "x=" + x + " z=" + z + " error=" + e.getMessage();
        }
    }

    public String describeWhere(int x, int z) {
        RuntimeData data = data();
        if (data == null) {
            return "mc=(" + x + "," + z + ") no_runtime_data";
        }
        TileManifest m = data.manifest;
        boolean inside = x >= m.minecraftMinX && x <= m.minecraftMaxX && z >= m.minecraftMinZ && z <= m.minecraftMaxZ;
        String bng = reference()
            .flatMap(ref -> ref.minecraftToBng(x, z))
            .map(c -> "BNG E %.0f N %.0f".formatted(c.easting(), c.northing()))
            .orElse("BNG unavailable");
        String scaleNote = m.axisScaleX >= 1.5 || m.axisScaleZ >= 1.5
            ? "axis_scale~2 (website-style); if comparing to server 1x use serverXZ≈websiteXZ/2"
            : "axis_scale~1 (server-style); website hover_manifest is often 2x so serverXZ≈websiteXZ/2";
        return ("mc=(%d,%d) insideBounds=%s bounds=x %d..%d z %d..%d axisScale=%.2fx%.2f %s note=%s"
            ).formatted(
                x,
                z,
                inside,
                m.minecraftMinX,
                m.minecraftMaxX,
                m.minecraftMinZ,
                m.minecraftMaxZ,
                m.axisScaleX,
                m.axisScaleZ,
                bng,
                scaleNote
            );
    }

    public Optional<UkGeoReference> reference() {
        RuntimeData data = data();
        return data == null ? Optional.empty() : Optional.of(data.manifest.toReference());
    }

    public Map<String, Integer> sampleOres(int x, int z) {
        RuntimeData data = data();
        Map<String, Integer> result = new HashMap<>();
        if (data == null) {
            return result;
        }
        for (Map.Entry<String, U8OreTileLayer> entry : data.oreLayers.entrySet()) {
            result.put(entry.getKey(), entry.getValue().sampleOrDefault(x, z, 0));
        }
        return result;
    }

    public String sampleSurface(int x, int z) {
        RuntimeData data = data();
        if (data == null || data.surfaceLayer == null) {
            return "none";
        }
        if (!hasHeightData(data, null, x, z)) {
            return "none (no height data)";
        }
        int classId = data.surfaceLayer.sampleOrDefault(x, z, 0);
        SurfaceGeologyClass surfaceClass = data.manifest.surfaceGeologyClasses.get(classId);
        return surfaceClass == null ? Integer.toString(classId) : surfaceClass.name() + "(" + classId + ")";
    }

    public String sampleHeightData(int x, int z) {
        RuntimeData data = data();
        if (data == null) {
            return "none";
        }
        int decimetres = data.height.sampleDecimetresOrNodata(x, z);
        if (decimetres == R16HeightTileLayer.NODATA) {
            return "NODATA / ocean / outside bounds";
        }
        return "%.1fm".formatted(decimetres / 10.0);
    }

    public String sampleVegetation(int x, int z) {
        RuntimeData data = data();
        if (data == null || data.vegetationLayer == null) {
            return "none";
        }
        if (!hasHeightData(data, null, x, z)) {
            return "none (no height data)";
        }
        int classId = data.vegetationLayer.sampleOrDefault(x, z, 0);
        VegetationClass vegetationClass = data.manifest.vegetationClasses.get(classId);
        return vegetationClass == null ? Integer.toString(classId) : vegetationClass.name() + "(" + classId + ")";
    }

    public String sampleBiomeRegion(int x, int z) {
        RuntimeData data = data();
        if (data == null || data.biomeRegionLayer == null) {
            return "none";
        }
        if (!hasHeightData(data, null, x, z)) {
            return "none (no height data)";
        }
        int classId = data.biomeRegionLayer.sampleOrDefault(x, z, 0);
        VegetationClass biomeRegionClass = data.manifest.biomeRegionClasses.get(classId);
        if (biomeRegionClass == null) {
            biomeRegionClass = data.manifest.vegetationClasses.get(classId);
        }
        return biomeRegionClass == null ? Integer.toString(classId) : biomeRegionClass.name() + "(" + classId + ")";
    }

    public int sampleRiver(int x, int z) {
        RuntimeData data = data();
        if (data == null || data.riverLayer == null) {
            return 0;
        }
        if (!hasHeightData(data, null, x, z)) {
            return 0;
        }
        return data.riverLayer.sampleOrDefault(x, z, 0);
    }

    public int sampleOilAmount(long seed, int x, int z) {
        RuntimeData data = data();
        if (data == null) {
            return 0;
        }
        return oilAmountForChunk(data, seed, new ChunkPos(Math.floorDiv(x, 16), Math.floorDiv(z, 16)));
    }

    private int vegetationClass(int x, int z) {
        RuntimeData data = data();
        if (data == null || data.vegetationLayer == null) {
            return 0;
        }
        return data.vegetationLayer.sampleOrDefault(x, z, 0);
    }

    @Override
    public void buildSurface(WorldGenRegion level, StructureManager structureManager, RandomState random, ChunkAccess chunk) {
        long startNanos = System.nanoTime();
        ChunkPos pos = chunk.getPos();
        perf.recordStageStart(pos, ChunkLifecycleMetrics.Stage.SURFACE, startNanos);
        boolean detailed = TileIoMetrics.ENABLED;
        boolean success = false;
        try {
            ChunkTerrainPlanner.Plan plan = chunkPlans.remove(pos.toLong());
            if (plan != null) {
                perf.surfacePlanHits.increment();
                int trimmed = putAndTrimChunkPlanMap(
                    decorationWaterPlans, decorationWaterPlanOrder, decorationWaterPlanOrderCount,
                    pos.toLong(), plan, MAX_PENDING_CHUNK_PLANS
                );
                if (trimmed > 0) {
                    perf.decorationPlansTrimmed.add(trimmed);
                }
                perf.recordPlanMapSizes(chunkPlans.size(), decorationWaterPlans.size());
                if (CLEAN_PLANNED_DELEGATE_FLUIDS) {
                    long removeFluidsStartNanos = System.nanoTime();
                    removeDelegateCaveFluids(chunk, plan, false);
                    logTiming("removeDelegateCaveFluids(plan)", pos, removeFluidsStartNanos);
                }
                long waterTicksStartNanos = System.nanoTime();
                // Settled open ocean needs no ticks; ~2.3k saved ticks per chunk filled the heap during pregen.
                if (!ChunkTerrainPlanner.isAllOpenOcean(plan)) scheduleWaterTicks(level, chunk, plan);
                if (detailed) perf.surfaceWaterTicksNanos.add(Math.max(0L, System.nanoTime() - waterTicksStartNanos));
                logTiming("scheduleWaterTicks(plan)", pos, waterTicksStartNanos);
                long primeStartNanos = System.nanoTime();
                primeGenerationHeightmaps(chunk);
                if (detailed) perf.surfaceHeightmapPrimeNanos.add(Math.max(0L, System.nanoTime() - primeStartNanos));
                logTiming("primeGenerationHeightmaps.beforeSurfaceFeatures", pos, primeStartNanos);
            } else {
                perf.surfacePlanMisses.increment();
                long removeFluidsStartNanos = System.nanoTime();
                removeDelegateCaveFluids(chunk);
                logTiming("removeDelegateCaveFluids(fallback)", pos, removeFluidsStartNanos);
                long primeStartNanos = System.nanoTime();
                primeGenerationHeightmaps(chunk);
                if (detailed) perf.surfaceHeightmapPrimeNanos.add(Math.max(0L, System.nanoTime() - primeStartNanos));
                logTiming("primeGenerationHeightmaps.afterFallbackFluids", pos, primeStartNanos);
                long waterTicksStartNanos = System.nanoTime();
                scheduleWaterTicks(level, chunk);
                if (detailed) perf.surfaceWaterTicksNanos.add(Math.max(0L, System.nanoTime() - waterTicksStartNanos));
                logTiming("scheduleWaterTicks(fallback)", pos, waterTicksStartNanos);
            }
            long snowPlaceStartNanos = System.nanoTime();
            placeHighAltitudeSnowAndIce(chunk);
            if (detailed) perf.surfaceSnowIceNanos.add(Math.max(0L, System.nanoTime() - snowPlaceStartNanos));
            logTiming("placeHighAltitudeSnowAndIce", pos, snowPlaceStartNanos);
            long snowRemoveStartNanos = System.nanoTime();
            removeSnowAndIceBelowMinY(chunk);
            if (detailed) perf.surfaceSnowIceNanos.add(Math.max(0L, System.nanoTime() - snowRemoveStartNanos));
            logTiming("removeSnowAndIceBelowMinY", pos, snowRemoveStartNanos);
            if (plan != null) {
                long enforceStart = detailed ? System.nanoTime() : 0L;
                ChunkTerrainPlanner.enforceWaterColumns(plan, chunk, level);
                if (detailed) perf.surfaceEnforceWaterNanos.add(Math.max(0L, System.nanoTime() - enforceStart));
            }
            long caveFluidTickStartNanos = System.nanoTime();
            if (plan == null || !ChunkTerrainPlanner.isAllOpenOcean(plan)) scheduleChunkFluidBoundaryTicks(level, chunk);
            logTiming("scheduleChunkFluidBoundaryTicks", pos, caveFluidTickStartNanos);
            long primeStartNanos = System.nanoTime();
            primeGenerationHeightmaps(chunk);
            if (detailed) perf.surfaceHeightmapPrimeNanos.add(Math.max(0L, System.nanoTime() - primeStartNanos));
            logTiming("primeGenerationHeightmaps.finalBuildSurface", pos, primeStartNanos);
            long oilStartNanos = System.nanoTime();
            planCreateDieselGeneratorsOil(level.getLevel(), pos);
            logTiming("planCreateDieselGeneratorsOil", pos, oilStartNanos);
            logTiming("buildSurface.total", pos, startNanos);
            success = true;
        } finally {
            perf.recordStageEnd(pos, ChunkLifecycleMetrics.Stage.SURFACE, startNanos, System.nanoTime(), success);
        }
    }

    @Override
    public void applyBiomeDecoration(WorldGenLevel level, ChunkAccess chunk, StructureManager structureManager) {
        long startNanos = System.nanoTime();
        ChunkPos chunkPos = chunk.getPos();
        perf.recordStageStart(chunkPos, ChunkLifecycleMetrics.Stage.FEATURES, startNanos);
        boolean success = false;
        try {
        logDecorationConfigOnce();

        /*
         * Keep UKGeo's own post-noise repairs and local vegetation before the delegated
         * vanilla/modded decoration pass. This lets structure placement overwrite local
         * grass/trees/water fixes where it needs to, instead of letting UKGeo features end
         * up on top of structures.
         */
        ChunkTerrainPlanner.Plan plan = decorationWaterPlans.remove(chunkPos.toLong());
        if (plan != null) {
            perf.decorationPlanHits.increment();
            ChunkTerrainPlanner.restoreWaterColumns(plan, chunk);
            long primeStartNanos = System.nanoTime();
            primeGenerationHeightmaps(chunk);
            logTiming("primeGenerationHeightmaps.preDecoration", chunk.getPos(), primeStartNanos);
            long vegetationStartNanos = System.nanoTime();
            placeVegetation(chunk, plan);
            logTiming("placeVegetation(plan.preDecoration)", chunk.getPos(), vegetationStartNanos);
        } else {
            perf.decorationPlanMisses.increment();
            long vegetationStartNanos = System.nanoTime();
            placeVegetation(chunk);
            logTiming("placeVegetation(fallback.preDecoration)", chunk.getPos(), vegetationStartNanos);
        }
        long treeStartNanos = System.nanoTime();
        DataTrees.layer(manifestOrNull()); // opens the trees layer so CORINE biome trees are switched off first
        placeSafeVanillaTrees(level, chunk);
        DataTrees.placeWorldgen(level, chunk, this, manifestOrNull());
        placeLushCaveFeatures(level, chunk);
        placeSulfurCaveFeatures(level, chunk);
        placeAzaleaMarkersAboveLushCaves(chunk, plan);
        logTiming("placeSafeVanillaTreesAndAzaleaMarkers", chunk.getPos(), treeStartNanos);

        boolean ranFullBiomeDecoration = false;
        if (ENABLE_BIOME_FEATURE_DECORATION && !FULL_BIOME_DECORATION_RUNTIME_DISABLED.get()) {
            long biomeFeatureStartNanos = System.nanoTime();
            int active = ACTIVE_FULL_BIOME_DECORATIONS.incrementAndGet();
            if (DEBUG_BIOME_DECORATION) {
                UkGeoMod.LOGGER.info(
                    "UKGeo full biome decoration ENTER chunk={} thread={} active={} level={} disableFlag={} safeModdedPlants={}",
                    chunk.getPos(),
                    Thread.currentThread().getName(),
                    active,
                    level.getClass().getName(),
                    Boolean.getBoolean("ukgeo.disableBiomeFeatureDecoration"),
                    ENABLE_SAFE_MODDED_PLANTS
                );
            }
            try {
                super.applyBiomeDecoration(level, chunk, structureManager);
                ranFullBiomeDecoration = true;
            } catch (Throwable throwable) {
                UkGeoMod.LOGGER.error(
                    "UKGeo full biome decoration FAILED chunk={} thread={} active={} after={}ms",
                    chunk.getPos(),
                    Thread.currentThread().getName(),
                    active,
                    (System.nanoTime() - biomeFeatureStartNanos) / 1_000_000.0,
                    throwable
                );
                throw throwable;
            } finally {
                int remaining = ACTIVE_FULL_BIOME_DECORATIONS.decrementAndGet();
                long elapsedNanos = System.nanoTime() - biomeFeatureStartNanos;
                long elapsedMs = elapsedNanos / 1_000_000L;
                perf.recordFullDecoration(elapsedNanos);
                if (elapsedMs >= SLOW_BIOME_DECORATION_WARN_MS) {
                    UkGeoMod.LOGGER.warn(
                        "UKGeo full biome decoration SLOW chunk={} elapsed={}ms thread={} remainingActive={} threshold={}ms",
                        chunk.getPos(), elapsedMs, Thread.currentThread().getName(), remaining, SLOW_BIOME_DECORATION_WARN_MS
                    );
                }
                if (FULL_BIOME_DECORATION_AUTO_DISABLE_MS > 0
                    && elapsedMs >= FULL_BIOME_DECORATION_AUTO_DISABLE_MS
                    && FULL_BIOME_DECORATION_RUNTIME_DISABLED.compareAndSet(false, true)) {
                    UkGeoMod.LOGGER.warn(
                        "UKGeo full biome decoration auto-disabled after slow chunk={} elapsed={}ms threshold={}ms. "
                            + "Safe local UKGeo flora and structures will continue; set -Dukgeo.fullBiomeDecorationAutoDisableMs=0 to disable this circuit breaker.",
                        chunk.getPos(), elapsedMs, FULL_BIOME_DECORATION_AUTO_DISABLE_MS
                    );
                } else if (DEBUG_BIOME_DECORATION) {
                    UkGeoMod.LOGGER.info(
                        "UKGeo full biome decoration EXIT chunk={} elapsed={}ms thread={} remainingActive={}",
                        chunk.getPos(), elapsedMs, Thread.currentThread().getName(), remaining
                    );
                }
            }
            logTiming("applyBiomeDecoration.biomeFeatures", chunk.getPos(), biomeFeatureStartNanos);
        } else if (DEBUG_BIOME_DECORATION) {
            UkGeoMod.LOGGER.info(
                "UKGeo full biome decoration SKIP chunk={} thread={} enableFlag={} disableFlag={}",
                chunk.getPos(),
                Thread.currentThread().getName(),
                REQUEST_BIOME_FEATURE_DECORATION,
                Boolean.getBoolean("ukgeo.disableBiomeFeatureDecoration")
            );
        }
        if (!ranFullBiomeDecoration) {
            long structureStartNanos = System.nanoTime();
            placeStructurePieces(level, chunk, structureManager);
            logTiming("placeStructurePieces", chunk.getPos(), structureStartNanos);
        }
        if (ranFullBiomeDecoration) {
            long ancientCityCleanupStartNanos = System.nanoTime();
            cleanupBuriedAncientCityAir(chunk);
            long ancientElapsed = System.nanoTime() - ancientCityCleanupStartNanos;
            perf.recordAncientCleanup(ancientElapsed);
            logTiming("cleanupBuriedAncientCityAir", chunk.getPos(), ancientCityCleanupStartNanos);
            long unsafeDecorationCleanupStartNanos = System.nanoTime();
            cleanupUnsafeDecoratedWaterAndRice(chunk, plan);
            long riceElapsed = System.nanoTime() - unsafeDecorationCleanupStartNanos;
            perf.recordRiceCleanup(riceElapsed);
            logTiming("cleanupUnsafeDecoratedWaterAndRice", chunk.getPos(), unsafeDecorationCleanupStartNanos);
        }
        long snowRemoveStartNanos = System.nanoTime();
        removeSnowAndIceBelowMinY(chunk);
        logTiming("removeSnowAndIceBelowMinY.decoration", chunk.getPos(), snowRemoveStartNanos);
        // Water repair belongs before decoration: structures may replace water with
        // paths, walls, or dry interiors, and may place water outside the terrain plan.
        long primeStartNanos = System.nanoTime();
        primeGenerationHeightmaps(chunk);
        logTiming("primeGenerationHeightmaps.postDecoration", chunk.getPos(), primeStartNanos);
        long elapsedNanos = System.nanoTime() - startNanos;
        perf.recordApplyDecoration(elapsedNanos);
        logTiming("applyBiomeDecoration.total", chunk.getPos(), startNanos);
        logSlowTiming("applyBiomeDecoration.total", chunk.getPos(), elapsedNanos, SLOW_APPLY_BIOME_DECORATION_WARN_MS);
        perf.maybeLog(chunk.getPos(), DEBUG_PERF_SUMMARY, PERF_LOG_INTERVAL_CHUNKS);
        success = true;
        } finally {
            perf.recordStageEnd(chunkPos, ChunkLifecycleMetrics.Stage.FEATURES, startNanos, System.nanoTime(), success);
        }
    }

    private void placeStructurePieces(WorldGenLevel level, ChunkAccess chunk, StructureManager structureManager) {
        ChunkPos chunkPos = chunk.getPos();
        if (!structureManager.shouldGenerateStructures()) {
            return;
        }
        SectionPos sectionPos = SectionPos.of(chunkPos, level.getMinSection());
        BlockPos origin = sectionPos.origin();
        Registry<Structure> registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        Map<Integer, List<Structure>> structuresByStep = registry.stream().collect(Collectors.groupingBy(structure -> structure.step().ordinal()));
        WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(RandomSupport.generateUniqueSeed()));
        long decorationSeed = random.setDecorationSeed(level.getSeed(), origin.getX(), origin.getZ());
        int maxSteps = GenerationStep.Decoration.values().length;
        try {
            for (int step = 0; step < maxSteps; step++) {
                int structureIndex = 0;
                for (Structure structure : structuresByStep.getOrDefault(step, Collections.emptyList())) {
                    random.setFeatureSeed(decorationSeed, structureIndex, step);
                    Supplier<String> generating = () -> registry.getResourceKey(structure).map(Object::toString).orElseGet(structure::toString);
                    try {
                        level.setCurrentlyGenerating(generating);
                        structureManager.startsForStructure(sectionPos, structure)
                            .forEach(start -> {
                                if (shouldPlaceStructureStart(level, chunk, registry.getResourceKey(structure).orElse(null))) {
                                    start.placeInChunk(level, structureManager, this, random, writableArea(chunk), chunkPos);
                                    StructureFoundation.stretchUnderStart(level, chunk, start);
                                }
                            });
                    } catch (Exception exception) {
                        CrashReport crashReport = CrashReport.forThrowable(exception, "Structure placement");
                        crashReport.addCategory("Structure").setDetail("Description", generating::get);
                        throw new ReportedException(crashReport);
                    }
                    structureIndex++;
                }
            }
            level.setCurrentlyGenerating(null);
        } catch (Exception exception) {
            CrashReport crashReport = CrashReport.forThrowable(exception, "UKGeo structure placement");
            crashReport.addCategory("Generation")
                .setDetail("CenterX", chunkPos.x)
                .setDetail("CenterZ", chunkPos.z)
                .setDetail("Decoration Seed", decorationSeed);
            throw new ReportedException(crashReport);
        }
    }

    private boolean shouldPlaceStructureStart(WorldGenLevel level, ChunkAccess chunk, ResourceKey<Structure> structureKey) {
        if (structureKey == null) {
            return true;
        }
        ResourceLocation id = structureKey.location();
        String path = id.getPath();
        if (path.contains("village") && isMountainVillageChunk(chunk)) {
            return false;
        }
        if (path.contains("ocean_monument") && isChunkTooCloseToLandForMonument(chunk.getPos())) {
            return false;
        }
        return true;
    }

    private boolean isMountainVillageChunk(ChunkAccess chunk) {
        Heightmap surface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        int total = 0;
        int samples = 0;
        for (int localX = 0; localX < 16; localX++) {
            for (int localZ = 0; localZ < 16; localZ++) {
                int top = surface.getHighestTaken(localX, localZ);
                if (top < chunk.getMinBuildHeight()) {
                    continue;
                }
                min = Math.min(min, top);
                max = Math.max(max, top);
                total += top;
                samples++;
            }
        }
        if (samples == 0) {
            return false;
        }
        int mean = Math.round(total / (float) samples);
        return mean >= seaLevelY + VILLAGE_MOUNTAIN_AVG_HEIGHT_ABOVE_SEA || max - min >= VILLAGE_MOUNTAIN_RELIEF;
    }

    private boolean isChunkTooCloseToLandForMonument(ChunkPos chunkPos) {
        RuntimeData data = data();
        if (data == null || data.height == null) {
            return false;
        }
        int centerX = chunkPos.getMiddleBlockX();
        int centerZ = chunkPos.getMiddleBlockZ();
        int radius = OCEAN_MONUMENT_MIN_LAND_DISTANCE_BLOCKS;
        int radiusSquared = radius * radius;
        for (int dz = -radius; dz <= radius; dz += 8) {
            for (int dx = -radius; dx <= radius; dx += 8) {
                if (dx * dx + dz * dz > radiusSquared) {
                    continue;
                }
                int decimetres = data.height.sampleDecimetresOrNodata(centerX + dx, centerZ + dz);
                if (decimetres == R16HeightTileLayer.NODATA) {
                    continue;
                }
                if (rawSurfaceY(centerX + dx, centerZ + dz, decimetres) > seaLevelY + 1) {
                    return true;
                }
            }
        }
        return false;
    }

    private static BoundingBox writableArea(ChunkAccess chunk) {
        ChunkPos chunkPos = chunk.getPos();
        LevelHeightAccessor height = chunk.getHeightAccessorForGeneration();
        return new BoundingBox(
            chunkPos.getMinBlockX(),
            height.getMinBuildHeight() + 1,
            chunkPos.getMinBlockZ(),
            chunkPos.getMaxBlockX(),
            height.getMaxBuildHeight() - 1,
            chunkPos.getMaxBlockZ()
        );
    }

    private void placeSafeVanillaTrees(WorldGenLevel level, ChunkAccess chunk) {
        Set<ResourceKey<PlacedFeature>> treeFeatures = vanillaTreeFeaturesForChunk(chunk);
        if (treeFeatures.isEmpty()) {
            return;
        }
        Registry<PlacedFeature> registry = level.registryAccess().registryOrThrow(Registries.PLACED_FEATURE);
        ChunkPos chunkPos = chunk.getPos();
        SectionPos sectionPos = SectionPos.of(chunkPos, level.getMinSection());
        BlockPos origin = sectionPos.origin();
        WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(RandomSupport.generateUniqueSeed()));
        long decorationSeed = random.setDecorationSeed(level.getSeed(), origin.getX(), origin.getZ());
        int featureIndex = 0;
        for (ResourceKey<PlacedFeature> key : treeFeatures) {
            PlacedFeature feature = registry.get(key);
            if (feature == null) {
                continue;
            }
            Supplier<String> generating = () -> key.location().toString();
            try {
                level.setCurrentlyGenerating(generating);
                random.setFeatureSeed(decorationSeed, featureIndex, GenerationStep.Decoration.VEGETAL_DECORATION.ordinal());
                feature.placeWithBiomeCheck(level, this, random, origin);
            } catch (Exception exception) {
                CrashReport crashReport = CrashReport.forThrowable(exception, "Safe UKGeo tree placement");
                crashReport.addCategory("Feature").setDetail("Description", generating::get);
                throw new ReportedException(crashReport);
            } finally {
                level.setCurrentlyGenerating(null);
            }
            featureIndex++;
        }
    }

    private void placeSulfurCaveFeatures(WorldGenLevel level, ChunkAccess chunk) {
        if (!ENABLE_SULFUR_CAVE_DECORATION || SULFUR_CAVE_RUNTIME_DISABLED.get()) {
            return;
        }
        if (!chunkHasSulfurCaves(chunk)) {
            return;
        }
        long startNanos = System.nanoTime();
        Registry<PlacedFeature> registry = level.registryAccess().registryOrThrow(Registries.PLACED_FEATURE);
        ChunkPos chunkPos = chunk.getPos();
        SectionPos sectionPos = SectionPos.of(chunkPos, level.getMinSection());
        BlockPos origin = sectionPos.origin();
        WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(RandomSupport.generateUniqueSeed()));
        long decorationSeed = random.setDecorationSeed(level.getSeed(), origin.getX(), origin.getZ());
        int featureIndex = 0;
        for (ResourceKey<PlacedFeature> key : SULFUR_CAVE_FEATURES) {
            PlacedFeature feature = registry.get(key);
            if (feature == null) {
                // VanillaBackport absent or feature not registered — skip silently.
                featureIndex++;
                continue;
            }
            Supplier<String> generating = () -> key.location().toString();
            try {
                level.setCurrentlyGenerating(generating);
                random.setFeatureSeed(decorationSeed, featureIndex, GenerationStep.Decoration.UNDERGROUND_DECORATION.ordinal());
                // ukgeo placed_feature copies omit biome filters; chunk already gated by chunkHasSulfurCaves.
                feature.place(level, this, random, origin);
            } catch (Exception exception) {
                UkGeoMod.LOGGER.warn(
                    "UKGeo sulfur cave feature failed feature={} chunk={}: {}",
                    key.location(),
                    chunkPos,
                    exception.toString());
            } finally {
                level.setCurrentlyGenerating(null);
            }
            featureIndex++;
        }
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        if (SULFUR_CAVE_AUTO_DISABLE_MS > 0L
            && elapsedMs >= SULFUR_CAVE_AUTO_DISABLE_MS
            && SULFUR_CAVE_RUNTIME_DISABLED.compareAndSet(false, true)) {
            UkGeoMod.LOGGER.warn(
                "UKGeo sulfur cave decoration auto-disabled after slow chunk={} elapsed={}ms threshold={}ms. "
                    + "Default threshold is 0 (never). Emergency only: -Dukgeo.disableSulfurCaveDecoration=true.",
                chunkPos,
                elapsedMs,
                SULFUR_CAVE_AUTO_DISABLE_MS
            );
        }
    }

    private static boolean chunkHasSulfurCaves(ChunkAccess chunk) {
        boolean[] found = {false};
        for (var section : chunk.getSections()) {
            if (found[0]) {
                break;
            }
            section.getBiomes().getAll(biome -> {
                if (found[0]) {
                    return;
                }
                biome.unwrapKey().ifPresent(key -> {
                    String path = key.location().getPath();
                    if (path.equals("sulfur_caves") || path.contains("sulfur_caves")) {
                        found[0] = true;
                    }
                });
            });
        }
        return found[0];
    }


    private void cleanupBuriedAncientCityAir(ChunkAccess chunk) {
        if (!ENABLE_ANCIENT_CITY_AIR_CLEANUP) {
            return;
        }
        if (!mayContainAncientCityCleanupTarget(chunk)) {
            return;
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        ChunkPos pos = chunk.getPos();
        int minY = Math.max(chunk.getMinBuildHeight(), ANCIENT_CITY_AIR_CLEANUP_MIN_Y);
        int maxY = Math.min(chunk.getMaxBuildHeight() - 1, ANCIENT_CITY_AIR_CLEANUP_MAX_Y);
        if (minY > maxY) {
            return;
        }
        int cleared = 0;
        for (int localX = 0; localX < 16; localX++) {
            int worldX = pos.getMinBlockX() + localX;
            for (int localZ = 0; localZ < 16; localZ++) {
                int worldZ = pos.getMinBlockZ() + localZ;
                for (int y = minY; y <= maxY; y++) {
                    BlockState state = chunk.getBlockState(cursor.set(localX, y, localZ));
                    if (!isAncientCityAnchor(state)) {
                        continue;
                    }
                    cleared += clearAncientCityPocket(chunk, cursor, localX, y, localZ, worldX, worldZ);
                }
            }
        }
        if (DEBUG_STRUCTURE_CLEANUP && cleared > 0) {
            UkGeoMod.LOGGER.info("UKGeo ancient city air cleanup chunk={} cleared={} blocks", chunk.getPos(), cleared);
        }
    }

    private static boolean mayContainAncientCityCleanupTarget(ChunkAccess chunk) {
        boolean[] found = {false};
        for (var section : chunk.getSections()) {
            section.getBiomes().getAll(biome -> {
                if (!found[0] && isAncientCityCandidateBiome(biome)) {
                    found[0] = true;
                }
            });
            if (found[0]) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAncientCityCandidateBiome(Holder<Biome> biome) {
        return biome.unwrapKey().map(key -> {
            ResourceLocation id = key.location();
            if (!"ukgeo".equals(id.getNamespace())) {
                return false;
            }
            String path = id.getPath();
            return path.equals("mountains") || path.equals("rocky") || path.contains("deep_dark");
        }).orElse(false);
    }

    private int clearAncientCityPocket(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int anchorX, int anchorY, int anchorZ, int worldX, int worldZ) {
        int cleared = 0;
        int minY = Math.max(chunk.getMinBuildHeight(), anchorY - 1);
        int maxY = Math.min(chunk.getMaxBuildHeight() - 1, anchorY + 5);
        for (int dx = -2; dx <= 2; dx++) {
            int localX = anchorX + dx;
            if (localX < 0 || localX > 15) {
                continue;
            }
            for (int dz = -2; dz <= 2; dz++) {
                int localZ = anchorZ + dz;
                if (localZ < 0 || localZ > 15) {
                    continue;
                }
                for (int y = minY; y <= maxY; y++) {
                    if (localX == anchorX && localZ == anchorZ && y == anchorY) {
                        continue;
                    }
                    cursor.set(localX, y, localZ);
                    BlockState state = chunk.getBlockState(cursor);
                    if (isAncientCityTerrainFill(state)) {
                        chunk.setBlockState(cursor, Blocks.AIR.defaultBlockState(), false);
                        cleared++;
                    }
                }
            }
        }
        return cleared;
    }

    private static boolean isAncientCityAnchor(BlockState state) {
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (key == null) {
            return false;
        }
        String path = key.getPath();
        return path.startsWith("sculk")
            || path.equals("reinforced_deepslate")
            || path.startsWith("deepslate_brick")
            || path.startsWith("deepslate_tile")
            || path.equals("soul_lantern")
            || path.endsWith("_wool");
    }

    private static boolean isAncientCityTerrainFill(BlockState state) {
        if (state.isAir() || !state.getFluidState().isEmpty() || isAncientCityAnchor(state)) {
            return false;
        }
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (key == null) {
            return false;
        }
        String path = key.getPath();
        if (path.contains("brick") || path.contains("tile") || path.contains("lantern") || path.endsWith("_wool")) {
            return false;
        }
        return state.is(Blocks.STONE)
            || state.is(Blocks.DEEPSLATE)
            || state.is(Blocks.TUFF)
            || state.is(Blocks.CALCITE)
            || state.is(Blocks.GRANITE)
            || state.is(Blocks.DIORITE)
            || state.is(Blocks.ANDESITE)
            || state.is(Blocks.DIRT)
            || state.is(Blocks.GRAVEL)
            || path.contains("ore")
            || path.contains("stone")
            || path.contains("slate")
            || path.contains("tuff")
            || path.contains("rock")
            || path.contains("limestone")
            || path.contains("shale")
            || path.contains("gravel")
            || path.contains("dirt");
    }

    private void cleanupUnsafeDecoratedWaterAndRice(ChunkAccess chunk, ChunkTerrainPlanner.Plan plan) {
        if (!BuiltInRegistries.BLOCK.containsKey(FARMERS_DELIGHT_RICE_ID)) {
            return;
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        Heightmap surfaceMap = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        ChunkPos pos = chunk.getPos();
        int maxY = chunk.getMaxBuildHeight() - 1;
        for (int localX = 0; localX < 16; localX++) {
            int worldX = pos.getMinBlockX() + localX;
            for (int localZ = 0; localZ < 16; localZ++) {
                int worldZ = pos.getMinBlockZ() + localZ;
                int top = surfaceMap.getHighestTaken(localX, localZ);
                if (top <= seaLevelY || top >= maxY) {
                    continue;
                }
                RiverShape river = plan == null ? RiverShape.none(top) : plan.columns()[localZ * 16 + localX].river();
                if (river.hasWater()) {
                    continue;
                }
                int fromY = Math.max(chunk.getMinBuildHeight(), top - 1);
                int toY = Math.min(maxY, top + 4);
                boolean foundUnsafeRice = false;
                for (int y = fromY; y <= toY; y++) {
                    BlockState state = chunk.getBlockState(cursor.set(localX, y, localZ));
                    if (isFarmersDelightRice(state) && !hasAdjacentWater(chunk, cursor, localX, y - 1, localZ)) {
                        chunk.setBlockState(cursor, Blocks.AIR.defaultBlockState(), false);
                        foundUnsafeRice = true;
                    }
                }
                if (foundUnsafeRice) {
                    for (int y = fromY; y <= toY; y++) {
                        cursor.set(localX, y, localZ);
                        if (chunk.getBlockState(cursor).is(Blocks.WATER)) {
                            chunk.setBlockState(cursor, Blocks.AIR.defaultBlockState(), false);
                        }
                    }
                }
            }
        }
    }

    private static boolean isFarmersDelightRice(BlockState state) {
        return FARMERS_DELIGHT_RICE_ID.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()));
    }

    private Set<ResourceKey<PlacedFeature>> vanillaTreeFeaturesForChunk(ChunkAccess chunk) {
        /*
         * Keep decoration local to the chunk currently being decorated. The previous neighbour scan
         * called WorldGenLevel#getChunk for surrounding chunks from inside applyBiomeDecoration; during
         * parallel worldgen that can recursively request more chunks and make new-world creation stall.
         * Reading the current ChunkAccess sections is enough to discover this chunk's biome-style tree
         * feature set without causing extra chunk loads.
         */
        Set<ResourceKey<PlacedFeature>> discovered = vanillaTreeFeaturesInChunk(chunk);
        Set<ResourceKey<PlacedFeature>> ordered = new LinkedHashSet<>();
        for (ResourceKey<PlacedFeature> key : VANILLA_TREE_FEATURES) {
            if (discovered.contains(key)) {
                ordered.add(key);
            }
        }
        return ordered;
    }

    private Set<ResourceKey<PlacedFeature>> vanillaTreeFeaturesInChunk(ChunkAccess chunk) {
        long key = chunk.getPos().toLong();
        Set<ResourceKey<PlacedFeature>> cached = chunkTreeFeatureCache.get(key);
        if (cached != null) {
            return cached;
        }
        Set<ResourceKey<PlacedFeature>> discovered = new LinkedHashSet<>();
        for (var section : chunk.getSections()) {
            section.getBiomes().getAll(biome -> addVanillaTreeFeaturesForBiome(discovered, biome));
        }
        Set<ResourceKey<PlacedFeature>> immutable = Set.copyOf(discovered);
        Set<ResourceKey<PlacedFeature>> existing = chunkTreeFeatureCache.putIfAbsent(key, immutable);
        return existing == null ? immutable : existing;
    }

    private static void addVanillaTreeFeaturesForBiome(Set<ResourceKey<PlacedFeature>> features, Holder<Biome> biome) {
        biome.unwrapKey().ifPresent(key -> {
            if (DataTrees.replacesBiomeTrees() && UkGeoMod.MOD_ID.equals(key.location().getNamespace())) {
                return; // the trees data layer places trees for ukgeo's own land-cover biomes
            }
            for (String featurePath : SafeVegetalFeatureMapping.featurePathsForBiome(key.location().getPath())) {
                features.add(ResourceKey.create(Registries.PLACED_FEATURE, ResourceLocation.withDefaultNamespace(featurePath)));
            }
        });
    }

    private static int scaleVanillaY(int vanillaY, LevelHeightAccessor level) {
        return scaledVanillaY(vanillaY, level);
    }

    private static int scaledVanillaY(double vanillaY, LevelHeightAccessor level) {
        return clampBuildY((int) Math.round(scaledVanillaYRaw(vanillaY, level)), level);
    }

    private static int scaledVanillaYFloor(double vanillaY, LevelHeightAccessor level) {
        return clampBuildY((int) Math.floor(scaledVanillaYRaw(vanillaY, level)), level);
    }

    private static int scaledVanillaYCeil(double vanillaY, LevelHeightAccessor level) {
        return clampBuildY((int) Math.ceil(scaledVanillaYRaw(vanillaY, level)), level);
    }

    private static double scaledVanillaYRaw(double vanillaY, LevelHeightAccessor level) {
        int effectiveMinY = level.getMinBuildHeight();
        int effectiveMaxY = effectiveOreTerrainMaxY(level);
        double scale = (double) (effectiveMaxY - effectiveMinY) / (VANILLA_MAX_Y - VANILLA_MIN_Y);
        return effectiveMinY + (vanillaY - VANILLA_MIN_Y) * scale;
    }

    private static int effectiveOreTerrainMaxY(LevelHeightAccessor level) {
        return Math.clamp(DEFAULT_EFFECTIVE_ORE_TERRAIN_MAX_Y, level.getMinBuildHeight() + 1, level.getMaxBuildHeight() - 1);
    }

    private static int clampBuildY(int y, LevelHeightAccessor level) {
        return Math.clamp(y, level.getMinBuildHeight(), level.getMaxBuildHeight() - 1);
    }

    private void placeVegetation(ChunkAccess chunk, ChunkTerrainPlanner.Plan plan) {
        long startNanos = DEBUG_FLORA_TIMINGS ? System.nanoTime() : 0L;
        int candidateCount = 0;
        int placedCount = 0;
        int skippedCount = 0;
        RuntimeData data = data();
        if (data == null || data.vegetationLayer == null) {
            return;
        }
        ChunkPos pos = chunk.getPos();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int minBuildY = chunk.getMinBuildHeight();
        int maxY = chunk.getMaxBuildHeight() - 1;
        Heightmap surfaceMap = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        for (int localX = 0; localX < 16; localX++) {
            int worldX = pos.getMinBlockX() + localX;
            for (int localZ = 0; localZ < 16; localZ++) {
                int worldZ = pos.getMinBlockZ() + localZ;
                ChunkTerrainPlanner.ColumnPlan column = plan.columns()[localZ * 16 + localX];
                if (!column.hasHeightData()) {
                    continue;
                }
                if (column.coastalBeach()) {
                    // Ground flora skips beaches; they only get the odd sandy shrub.
                    if (placeBeachShrub(chunk, cursor, column, surfaceMap, localX, localZ, worldX, worldZ)) {
                        placedCount++;
                    }
                    continue;
                }
                int vegetationClass = column.vegetationClass();
                if (vegetationClass == 0 || vegetationClass == VEGETATION_FRESHWATER) {
                    continue;
                }
                double baseDensity = floraBaseDensity(vegetationClass);
                if (baseDensity <= 0.0) {
                    continue;
                }
                double cluster = floraCluster(worldX, worldZ);
                double clusterRoll = floraClusterRoll(pos, worldX, worldZ);
                double ambientRoll = hashUnit(worldX, worldZ, pos.toLong() ^ 0x414d42464c4f5241L);
                if (!shouldEvaluateFloraColumn(vegetationClass, baseDensity, cluster, clusterRoll, ambientRoll)) {
                    continue;
                }
                candidateCount++;
                int top = surfaceMap.getHighestTaken(localX, localZ);
                if (top < minBuildY + 1 || top >= maxY) {
                    skippedCount++;
                    continue;
                }
                UkGeoChunkGenerator.RiverShape river = column.river();
                if (river.hasWater() || top <= seaLevelY || river.terrainSurfaceY() != top) {
                    skippedCount++;
                    continue;
                }
                if (column.steep() || column.coastalBeach()) {
                    skippedCount++;
                    continue;
                }
                BlockState ground = chunk.getBlockState(cursor.set(localX, top, localZ));
                if (!isFloraGround(ground)) {
                    skippedCount++;
                    continue;
                }
                int y = top + 1;
                if (y >= maxY || !chunk.getBlockState(cursor.set(localX, y, localZ)).isAir()) {
                    skippedCount++;
                    continue;
                }
                if (placePlannedGroundFlora(chunk, cursor, pos, vegetationClass, localX, y, localZ, worldX, worldZ, baseDensity, cluster, clusterRoll, ambientRoll)) {
                    placedCount++;
                } else {
                    skippedCount++;
                }
            }
        }
        placeAquaticFlora(chunk, plan);
        if (DEBUG_FLORA_TIMINGS) {
            UkGeoMod.LOGGER.info(
                "UKGeo flora timings chunk={} mode=planned elapsed={}ms candidates={} placed={} skipped={}",
                chunk.getPos(),
                (System.nanoTime() - startNanos) / 1_000_000.0,
                candidateCount,
                placedCount,
                skippedCount
            );
        }
    }

    private void placeVegetation(ChunkAccess chunk) {
        long startNanos = DEBUG_FLORA_TIMINGS ? System.nanoTime() : 0L;
        int candidateCount = 0;
        int placedCount = 0;
        int skippedCount = 0;
        RuntimeData data = data();
        if (data == null || data.vegetationLayer == null) {
            return;
        }
        ChunkPos pos = chunk.getPos();
        long seed = (((long) pos.x) << 32) ^ (pos.z & 0xffffffffL) ^ 0x564547554b47454fL;
        java.util.Random random = new java.util.Random(seed);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int minBuildY = chunk.getMinBuildHeight();
        int maxY = chunk.getMaxBuildHeight() - 1;
        Heightmap surfaceMap = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        RuntimeData runtime = data;
        int cellBlocks = data.manifest.vegetationCellBlocks;
        for (int localX = 0; localX < 16; localX++) {
            int worldX = pos.getMinBlockX() + localX;
            for (int localZ = 0; localZ < 16; localZ++) {
                int worldZ = pos.getMinBlockZ() + localZ;
                if (Math.floorMod(worldX, cellBlocks) != 0 || Math.floorMod(worldZ, cellBlocks) != 0) {
                    continue;
                }
                if (!hasHeightData(data, null, worldX, worldZ)) {
                    continue;
                }
                int vegetationClass = data.vegetationLayer.sampleOrDefault(worldX, worldZ, 0);
                if (vegetationClass == VEGETATION_URBAN || vegetationClass == VEGETATION_FRESHWATER) {
                    continue;
                }
                if (hashUnit(worldX, worldZ, pos.toLong() ^ 0x46414c4c4241434bL) > legacyVegetationCandidateChance(vegetationClass)) {
                    continue;
                }
                candidateCount++;
                int top = surfaceMap.getHighestTaken(localX, localZ);
                if (top < minBuildY + 1 || top >= maxY) {
                    skippedCount++;
                    continue;
                }
                RiverShape river = runtime == null ? RiverShape.none(top) : computeRiverShape(runtime, null, worldX, worldZ, top, minBuildY);
                if (river.hasWater() || top <= seaLevelY || river.terrainSurfaceY() != top) {
                    skippedCount++;
                    continue;
                }
                BlockState ground = chunk.getBlockState(cursor.set(localX, top, localZ));
                if (!ground.is(Blocks.GRASS_BLOCK) && !ground.is(Blocks.DIRT)) {
                    skippedCount++;
                    continue;
                }
                int y = top + 1;
                if (y >= maxY || !chunk.getBlockState(cursor.set(localX, y, localZ)).isAir()) {
                    skippedCount++;
                    continue;
                }
                if (placeVegetationForClass(chunk, cursor, random, vegetationClass, localX, y, localZ)) {
                    placedCount++;
                } else {
                    skippedCount++;
                }
            }
        }
        placeAquaticFlora(chunk, null);
        if (DEBUG_FLORA_TIMINGS) {
            UkGeoMod.LOGGER.info(
                "UKGeo flora timings chunk={} mode=fallback elapsed={}ms candidates={} placed={} skipped={}",
                chunk.getPos(),
                (System.nanoTime() - startNanos) / 1_000_000.0,
                candidateCount,
                placedCount,
                skippedCount
            );
        }
    }

    private void placeLushCaveFeatures(WorldGenLevel level, ChunkAccess chunk) {
        RuntimeData data = data();
        if (!ENABLE_LUSH_CAVE_DECORATION || data == null || LUSH_CAVE_MAX_BLOCK_EDITS_PER_CHUNK <= 0) {
            return;
        }
        ChunkPos pos = chunk.getPos();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int minY = Math.max(chunk.getMinBuildHeight() + 1, level.getMinBuildHeight() + 1);
        int maxY = Math.min(Math.min(chunk.getMaxBuildHeight() - 2, LUSH_CAVES_MAX_Y), UNDERGROUND_BIOME_MAX_Y - 1);
        if (maxY < minY) {
            return;
        }
        int edits = 0;
        int axolotls = 0;
        for (int localX = 0; localX < 16 && edits < LUSH_CAVE_MAX_BLOCK_EDITS_PER_CHUNK; localX++) {
            int worldX = pos.getMinBlockX() + localX;
            for (int localZ = 0; localZ < 16 && edits < LUSH_CAVE_MAX_BLOCK_EDITS_PER_CHUNK; localZ++) {
                int worldZ = pos.getMinBlockZ() + localZ;
                if (!isLushCaveBiomeAt(data, worldX, maxY, worldZ)) {
                    continue;
                }
                for (int y = minY; y <= maxY && edits < LUSH_CAVE_MAX_BLOCK_EDITS_PER_CHUNK; y++) {
                    if (!isLushCaveBiomeAt(data, worldX, y, worldZ)) {
                        continue;
                    }
                    cursor.set(localX, y, localZ);
                    BlockState state = chunk.getBlockState(cursor);
                    if (!isOpenCaveSpace(state)) {
                        continue;
                    }
                    double floorRoll = hashUnit(worldX, worldZ, y * 31L + 0x4c555348464c4f52L);
                    if (decorateLushCaveFloor(chunk, cursor, localX, y, localZ, floorRoll)) {
                        edits++;
                    }
                    double ceilingRoll = hashUnit(worldX, worldZ, y * 37L + 0x4c5553484345494cL);
                    if (decorateLushCaveCeiling(chunk, cursor, localX, y, localZ, ceilingRoll)) {
                        edits++;
                    }
                    BlockState updatedState = chunk.getBlockState(cursor.set(localX, y, localZ));
                    if (axolotls < LUSH_CAVE_MAX_AXOLOTLS_PER_CHUNK
                        && updatedState.getFluidState().isSource()
                        && hashUnit(worldX, worldZ, y * 41L + 0x41584f4c4f544cL) < 0.012D
                        && spawnAxolotl(level, worldX, y, worldZ)) {
                        axolotls++;
                    }
                }
            }
        }
    }

    private static boolean decorateLushCaveFloor(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        int localX,
        int y,
        int localZ,
        double roll
    ) {
        if (y <= chunk.getMinBuildHeight() + 1) {
            return false;
        }
        BlockState below = chunk.getBlockState(cursor.set(localX, y - 1, localZ));
        if (!isLushCaveReplaceableGround(below)) {
            return false;
        }
        if (roll < 0.46D) {
            chunk.setBlockState(cursor.set(localX, y - 1, localZ), Blocks.MOSS_BLOCK.defaultBlockState(), false);
            if (roll < 0.08D && chunk.getBlockState(cursor.set(localX, y, localZ)).isAir()) {
                chunk.setBlockState(cursor, Blocks.MOSS_CARPET.defaultBlockState(), false);
            } else if (roll >= 0.08D && roll < 0.14D && chunk.getBlockState(cursor.set(localX, y, localZ)).isAir()) {
                chunk.setBlockState(cursor, Blocks.AZALEA.defaultBlockState(), false);
            } else if (roll >= 0.14D && roll < 0.19D && chunk.getBlockState(cursor.set(localX, y, localZ)).isAir()) {
                chunk.setBlockState(cursor, Blocks.FLOWERING_AZALEA.defaultBlockState(), false);
            }
            return true;
        }
        if (roll < 0.56D) {
            chunk.setBlockState(cursor.set(localX, y - 1, localZ), Blocks.CLAY.defaultBlockState(), false);
            if (chunk.getBlockState(cursor.set(localX, y, localZ)).isAir()) {
                chunk.setBlockState(cursor, Blocks.WATER.defaultBlockState(), false);
            }
            return true;
        }
        if (roll < 0.62D && chunk.getBlockState(cursor.set(localX, y, localZ)).isAir()) {
            chunk.setBlockState(cursor.set(localX, y - 1, localZ), Blocks.CLAY.defaultBlockState(), false);
            chunk.setBlockState(cursor.set(localX, y, localZ), Blocks.SMALL_DRIPLEAF.defaultBlockState(), false);
            return true;
        }
        if (roll < 0.68D && y + 1 < chunk.getMaxBuildHeight() && chunk.getBlockState(cursor.set(localX, y, localZ)).isAir() && chunk.getBlockState(cursor.set(localX, y + 1, localZ)).isAir()) {
            chunk.setBlockState(cursor.set(localX, y - 1, localZ), Blocks.MOSS_BLOCK.defaultBlockState(), false);
            chunk.setBlockState(cursor.set(localX, y, localZ), Blocks.BIG_DRIPLEAF_STEM.defaultBlockState(), false);
            chunk.setBlockState(cursor.set(localX, y + 1, localZ), Blocks.BIG_DRIPLEAF.defaultBlockState(), false);
            return true;
        }
        return false;
    }

    private static boolean decorateLushCaveCeiling(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        int localX,
        int y,
        int localZ,
        double roll
    ) {
        if (y + 1 >= chunk.getMaxBuildHeight()) {
            return false;
        }
        if (!chunk.getBlockState(cursor.set(localX, y, localZ)).isAir()) {
            return false;
        }
        BlockState above = chunk.getBlockState(cursor.set(localX, y + 1, localZ));
        if (!isLushCaveReplaceableGround(above)) {
            return false;
        }
        if (roll < 0.025D) {
            chunk.setBlockState(cursor.set(localX, y, localZ), Blocks.SPORE_BLOSSOM.defaultBlockState(), false);
            return true;
        }
        if (roll < 0.12D) {
            chunk.setBlockState(cursor.set(localX, y, localZ), Blocks.HANGING_ROOTS.defaultBlockState(), false);
            return true;
        }
        if (roll < 0.20D) {
            int length = 1 + (int) Math.floor(hashUnit(localX, localZ, y * 43L + 0x56494e45L) * 4.0D);
            for (int i = 0; i < length && y - i > chunk.getMinBuildHeight(); i++) {
                cursor.set(localX, y - i, localZ);
                if (!chunk.getBlockState(cursor).isAir()) {
                    break;
                }
                chunk.setBlockState(cursor, i == 0 ? Blocks.CAVE_VINES.defaultBlockState() : Blocks.CAVE_VINES_PLANT.defaultBlockState(), false);
            }
            return true;
        }
        return false;
    }

    private static boolean isLushCaveReplaceableGround(BlockState state) {
        return state.is(Blocks.STONE)
            || state.is(Blocks.DEEPSLATE)
            || state.is(Blocks.TUFF)
            || state.is(Blocks.GRANITE)
            || state.is(Blocks.DIORITE)
            || state.is(Blocks.ANDESITE)
            || state.is(Blocks.DIRT)
            || state.is(Blocks.ROOTED_DIRT)
            || state.is(Blocks.GRASS_BLOCK)
            || state.is(Blocks.MOSS_BLOCK)
            || state.is(Blocks.CLAY);
    }

    private static boolean spawnAxolotl(WorldGenLevel level, int worldX, int y, int worldZ) {
        Axolotl axolotl = EntityType.AXOLOTL.create(level.getLevel());
        if (axolotl == null) {
            return false;
        }
        axolotl.moveTo(worldX + 0.5D, y + 0.1D, worldZ + 0.5D, level.getRandom().nextFloat() * 360.0F, 0.0F);
        return level.addFreshEntity(axolotl);
    }

    private void placeAzaleaMarkersAboveLushCaves(ChunkAccess chunk, ChunkTerrainPlanner.Plan plan) {
        RuntimeData data = data();
        if (data == null || LUSH_CAVE_SURFACE_MARKER_TRIES <= 0) {
            return;
        }
        ChunkPos pos = chunk.getPos();
        long seed = (((long) pos.x) << 32) ^ (pos.z & 0xffffffffL) ^ 0x415a414c4541554bL;
        java.util.Random random = new java.util.Random(seed);
        if (random.nextDouble() >= LUSH_CAVE_MARKER_CHUNK_CHANCE) {
            return;
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        Heightmap surfaceMap = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        int maxY = chunk.getMaxBuildHeight() - 1;
        for (int attempt = 0; attempt < LUSH_CAVE_SURFACE_MARKER_TRIES; attempt++) {
            int localX = random.nextInt(16);
            int localZ = random.nextInt(16);
            int worldX = pos.getMinBlockX() + localX;
            int worldZ = pos.getMinBlockZ() + localZ;
            if (plan != null) {
                ChunkTerrainPlanner.ColumnPlan column = plan.columns()[localZ * 16 + localX];
                if (!column.hasHeightData() || column.river().hasWater() || column.coastalBeach()) {
                    continue;
                }
            } else if (!hasHeightData(data, null, worldX, worldZ)) {
                continue;
            }
            int top = surfaceMap.getHighestTaken(localX, localZ);
            if (top <= seaLevelY || top + 8 >= maxY) {
                continue;
            }
            if (!hasOpenLushCaveBelow(chunk, cursor, data, localX, top, localZ, worldX, worldZ)) {
                continue;
            }
            BlockState ground = chunk.getBlockState(cursor.set(localX, top, localZ));
            if (!isAzaleaGround(ground)) {
                continue;
            }
            if (!chunk.getBlockState(cursor.set(localX, top + 1, localZ)).isAir()) {
                continue;
            }
            if (placeSmallAzaleaTree(chunk, cursor, localX, top + 1, localZ, random)) {
                chunk.setBlockState(cursor.set(localX, top, localZ), Blocks.ROOTED_DIRT.defaultBlockState(), false);
                return;
            }
        }
    }

    private boolean hasOpenLushCaveBelow(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        RuntimeData data,
        int localX,
        int surfaceY,
        int localZ,
        int worldX,
        int worldZ
    ) {
        int maxY = Math.min(Math.min(surfaceY - 8, LUSH_CAVES_MAX_Y), UNDERGROUND_BIOME_MAX_Y - 1);
        int minY = chunk.getMinBuildHeight() + 1;
        if (maxY < minY) {
            return false;
        }
        for (int y = maxY; y >= minY; y--) {
            if (!isLushCaveBiomeAt(data, worldX, y, worldZ)) {
                continue;
            }
            BlockState state = chunk.getBlockState(cursor.set(localX, y, localZ));
            if (isOpenCaveSpace(state)) {
                return true;
            }
        }
        return false;
    }

    private boolean isLushCaveBiomeAt(RuntimeData data, int worldX, int blockY, int worldZ) {
        if (blockY >= UNDERGROUND_BIOME_MAX_Y || blockY > LUSH_CAVES_MAX_Y) {
            return false;
        }
        int sourceHeightDecimetres = data.height.sampleDecimetresOrNodata(worldX, worldZ);
        if (sourceHeightDecimetres == R16HeightTileLayer.NODATA) {
            return false;
        }
        if (sourceHeightDecimetres >= MOUNTAIN_BIOME_SOURCE_HEIGHT_DECIMETRES && blockY <= DEEP_DARK_MAX_Y) {
            return false;
        }
        return valueNoise(worldX, worldZ, 0.0045, 0x4341564542494f4dL) > LUSH_CAVE_MARKER_NOISE_THRESHOLD;
    }

    private static boolean isOpenCaveSpace(BlockState state) {
        return state.isAir() || state.getFluidState().isSource();
    }

    private static boolean isAzaleaGround(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK)
            || state.is(Blocks.DIRT)
            || state.is(Blocks.ROOTED_DIRT)
            || state.is(Blocks.MOSS_BLOCK);
    }

    private static boolean placeSmallAzaleaTree(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int baseY, int localZ, java.util.Random random) {
        int height = 4 + random.nextInt(2);
        if (baseY + height + 2 >= chunk.getMaxBuildHeight()) {
            return false;
        }
        for (int y = baseY; y <= baseY + height + 2; y++) {
            if (!chunk.getBlockState(cursor.set(localX, y, localZ)).isAir()) {
                return false;
            }
        }
        for (int y = baseY; y < baseY + height; y++) {
            chunk.setBlockState(cursor.set(localX, y, localZ), Blocks.OAK_LOG.defaultBlockState(), false);
        }
        int crownY = baseY + height;
        for (int dy = -1; dy <= 2; dy++) {
            int radius = dy <= 0 ? 2 : 1;
            for (int dx = -radius; dx <= radius; dx++) {
                int px = localX + dx;
                if (px < 0 || px > 15) {
                    continue;
                }
                for (int dz = -radius; dz <= radius; dz++) {
                    int pz = localZ + dz;
                    if (pz < 0 || pz > 15) {
                        continue;
                    }
                    if (Math.abs(dx) == radius && Math.abs(dz) == radius && random.nextBoolean()) {
                        continue;
                    }
                    int py = crownY + dy;
                    if (py <= baseY || py >= chunk.getMaxBuildHeight()) {
                        continue;
                    }
                    cursor.set(px, py, pz);
                    if (chunk.getBlockState(cursor).isAir()) {
                        BlockState leaves = random.nextInt(5) == 0 ? Blocks.FLOWERING_AZALEA_LEAVES.defaultBlockState() : Blocks.AZALEA_LEAVES.defaultBlockState();
                        chunk.setBlockState(cursor, leaves, false);
                    }
                }
            }
        }
        if (baseY + height + 2 < chunk.getMaxBuildHeight() && chunk.getBlockState(cursor.set(localX, baseY + height + 2, localZ)).isAir()) {
            chunk.setBlockState(cursor, Blocks.AZALEA.defaultBlockState(), false);
        }
        return true;
    }

    private void placeHighAltitudeSnowAndIce(ChunkAccess chunk) {
        ChunkPos pos = chunk.getPos();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        Heightmap surfaceMap = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        int maxY = chunk.getMaxBuildHeight() - 1;
        for (int localX = 0; localX < 16; localX++) {
            for (int localZ = 0; localZ < 16; localZ++) {
                int top = surfaceMap.getHighestTaken(localX, localZ);
                if (top < SNOW_ICE_MIN_Y) {
                    continue;
                }
                BlockState surface = chunk.getBlockState(cursor.set(localX, top, localZ));
                if (surface.is(Blocks.WATER) && top + 1 < maxY && chunk.getBlockState(cursor.set(localX, top + 1, localZ)).isAir()) {
                    chunk.setBlockState(cursor, Blocks.ICE.defaultBlockState(), false);
                    continue;
                }
                if ((surface.is(Blocks.GRASS_BLOCK) || surface.is(Blocks.DIRT) || surface.is(Blocks.STONE))
                    && top + 1 < maxY
                    && chunk.getBlockState(cursor.set(localX, top + 1, localZ)).isAir()) {
                    chunk.setBlockState(cursor, Blocks.SNOW.defaultBlockState(), false);
                }
            }
        }
    }

    private static void removeSnowAndIceBelowMinY(ChunkAccess chunk) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        Heightmap surfaceMap = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        int minY = chunk.getMinBuildHeight();
        for (int localX = 0; localX < 16; localX++) {
            for (int localZ = 0; localZ < 16; localZ++) {
                int top = surfaceMap.getHighestTaken(localX, localZ);
                if (top >= SNOW_ICE_MIN_Y) {
                    continue;
                }
                int fromY = Math.max(minY, top - 3);
                int toY = Math.min(SNOW_ICE_MIN_Y - 1, top + 3);
                for (int y = fromY; y <= toY; y++) {
                    BlockState state = chunk.getBlockState(cursor.set(localX, y, localZ));
                    if (state.is(Blocks.SNOW) || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.ICE) || state.is(Blocks.FROSTED_ICE) || state.is(Blocks.POWDER_SNOW)) {
                        chunk.setBlockState(cursor, Blocks.AIR.defaultBlockState(), false);
                    }
                }
            }
        }
    }

    private static void primeGenerationHeightmaps(ChunkAccess chunk) {
        Heightmap.primeHeightmaps(
            chunk,
            EnumSet.of(
                Heightmap.Types.WORLD_SURFACE_WG,
                Heightmap.Types.OCEAN_FLOOR_WG,
                Heightmap.Types.MOTION_BLOCKING,
                Heightmap.Types.MOTION_BLOCKING_NO_LEAVES
            )
        );
    }

    private static void removeDelegateCaveFluids(ChunkAccess chunk, ChunkTerrainPlanner.Plan plan, boolean removeLava) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int localZ = 0; localZ < 16; localZ++) {
            for (int localX = 0; localX < 16; localX++) {
                ChunkTerrainPlanner.ColumnPlan column = plan.columns()[localZ * 16 + localX];
                removeDelegateCaveFluids(chunk, cursor, localX, localZ, column.terrainTop(), removeLava, column, plan.seaLevelY());
            }
        }
    }

    private void removeDelegateCaveFluids(ChunkAccess chunk) {
        RuntimeData runtime = data();
        if (runtime == null) {
            return;
        }
        ChunkPos pos = chunk.getPos();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int minBuildY = chunk.getMinBuildHeight();
        for (int localZ = 0; localZ < 16; localZ++) {
            int worldZ = pos.getMinBlockZ() + localZ;
            for (int localX = 0; localX < 16; localX++) {
                int worldX = pos.getMinBlockX() + localX;
                int surface = surfaceY(worldX, worldZ);
                boolean hasHeightData = hasHeightData(runtime, null, worldX, worldZ);
                int vegetationClass = hasHeightData ? sampleVegetationClass(runtime, worldX, worldZ) : 0;
                RiverShape river = hasHeightData
                    ? computeSurfaceWaterShape(runtime, null, worldX, worldZ, surface, minBuildY, vegetationClass)
                    : RiverShape.none(surface);
                removeDelegateCaveFluids(chunk, cursor, localX, localZ, river.terrainSurfaceY(), true, river, surface, seaLevelY);
            }
        }
    }

    private static void removeDelegateCaveFluids(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        int localX,
        int localZ,
        int terrainTop,
        boolean removeLava
    ) {
        removeDelegateCaveFluids(chunk, cursor, localX, localZ, terrainTop, removeLava, (ChunkTerrainPlanner.ColumnPlan) null, 0);
    }

    private static void removeDelegateCaveFluids(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        int localX,
        int localZ,
        int terrainTop,
        boolean removeLava,
        ChunkTerrainPlanner.ColumnPlan column,
        int seaLevelY
    ) {
        // Delegate/carver fluids below the custom terrain surface are not final world fluids.
        // Surface oceans and rivers are placed by columnStateFor above terrainTop.
        int scanTop = delegateFluidScanTop(chunk, terrainTop);
        for (int y = chunk.getMinBuildHeight(); y <= scanTop; y++) {
            BlockState state = chunk.getBlockState(cursor.set(localX, y, localZ));
            if (state.is(Blocks.WATER) || (removeLava && state.is(Blocks.LAVA))) {
                if (column != null && isProtectedWaterCave(column, y, seaLevelY)) {
                    continue;
                }
                chunk.setBlockState(cursor, Blocks.AIR.defaultBlockState(), false);
            }
        }
    }

    private static void removeDelegateCaveFluids(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        int localX,
        int localZ,
        int terrainTop,
        boolean removeLava,
        RiverShape river,
        int originalSurfaceY,
        int seaLevelY
    ) {
        int scanTop = delegateFluidScanTop(chunk, terrainTop);
        for (int y = chunk.getMinBuildHeight(); y <= scanTop; y++) {
            BlockState state = chunk.getBlockState(cursor.set(localX, y, localZ));
            if (state.is(Blocks.WATER) || (removeLava && state.is(Blocks.LAVA))) {
                if (isProtectedWaterCave(river, originalSurfaceY, terrainTop, y, seaLevelY)) {
                    continue;
                }
                chunk.setBlockState(cursor, Blocks.AIR.defaultBlockState(), false);
            }
        }
    }

    private static int delegateFluidScanTop(ChunkAccess chunk, int terrainTop) {
        return Math.min(Math.min(terrainTop, VANILLA_MAX_Y), chunk.getMaxBuildHeight() - 1);
    }

    private static boolean isProtectedWaterCave(ChunkTerrainPlanner.ColumnPlan column, int y, int seaLevelY) {
        return isProtectedWaterCave(column.river(), column.originalSurfaceY(), column.terrainTop(), y, seaLevelY);
    }

    private static boolean isProtectedWaterCave(RiverShape river, int originalSurfaceY, int terrainTop, int y, int seaLevelY) {
        int waterSurfaceY;
        if (river.hasWater()) {
            waterSurfaceY = river.waterSurfaceY();
        } else if (originalSurfaceY < seaLevelY) {
            waterSurfaceY = seaLevelY;
        } else {
            return false;
        }
        return y <= waterSurfaceY && y >= terrainTop - WATERBED_PROTECTION_DEPTH;
    }

    private boolean placePlannedGroundFlora(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        ChunkPos chunkPos,
        int vegetationClass,
        int localX,
        int y,
        int localZ,
        int worldX,
        int worldZ,
        double baseDensity,
        double cluster,
        double clusterRoll,
        double ambientRoll
    ) {
        double choice = clusterFloraChoice(chunkPos, baseDensity, cluster, clusterRoll, worldX, worldZ);
        if (Double.isNaN(choice)) {
            return placeAmbientGroundFlora(chunk, cursor, chunkPos, vegetationClass, localX, y, localZ, worldX, worldZ, ambientRoll);
        }
        BlockState plant = plannedGroundFloraState(vegetationClass, worldX, worldZ, choice);
        if (plant == null) {
            return false;
        }
        double tallChance = tallFloraChance(vegetationClass, cluster);
        if (isTallGrassClass(vegetationClass) && choice < tallChance) {
            return placeDoublePlant(chunk, cursor, localX, y, localZ, Blocks.TALL_GRASS.defaultBlockState());
        }
        if (isFernClass(vegetationClass) && choice < tallChance) {
            return placeDoublePlant(chunk, cursor, localX, y, localZ, Blocks.LARGE_FERN.defaultBlockState());
        }
        return placePlant(chunk, cursor, localX, y, localZ, plant);
    }

    private static double floraCluster(int worldX, int worldZ) {
        double patch = (valueNoise(worldX, worldZ, 0.045, 0x464c4f5241504154L) + 1.0) * 0.5;
        return patch < FLORA_CLUSTER_THRESHOLD ? 0.0 : smoothstep((patch - FLORA_CLUSTER_THRESHOLD) / (1.0 - FLORA_CLUSTER_THRESHOLD));
    }

    private static double floraClusterRoll(ChunkPos chunkPos, int worldX, int worldZ) {
        return hashUnit(worldX, worldZ, chunkPos.toLong() ^ 0x464c4f52414d4943L);
    }

    /** The cluster-path plant choice for a flora column, or NaN when it takes the ambient path. */
    private static double clusterFloraChoice(ChunkPos chunkPos, double baseDensity, double cluster, double clusterRoll, int worldX, int worldZ) {
        if (cluster <= 0.0) {
            return Double.NaN;
        }
        double density = Math.clamp(baseDensity * FLORA_DENSITY_MULTIPLIER * lerp(0.35, 1.0, cluster) * FLORA_CLUSTER_FILL_MULTIPLIER, 0.0, 0.48);
        if (clusterRoll > density) {
            return Double.NaN;
        }
        return hashUnit(worldX, worldZ, chunkPos.toLong() ^ 0x464c4f524143484fL);
    }

    private boolean placeAmbientGroundFlora(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        ChunkPos chunkPos,
        int vegetationClass,
        int localX,
        int y,
        int localZ,
        int worldX,
        int worldZ,
        double ambientRoll
    ) {
        double ambientChance = AMBIENT_FLORA_CHANCE * ambientFloraMultiplier(vegetationClass);
        if (ambientRoll > ambientChance) {
            return false;
        }
        double choice = hashUnit(worldX, worldZ, chunkPos.toLong() ^ 0x414d4243484f4943L);
        if (isFernClass(vegetationClass) && choice < AMBIENT_FERN_CHANCE) {
            return placePlant(chunk, cursor, localX, y, localZ, Blocks.FERN.defaultBlockState());
        }
        if (isTallGrassClass(vegetationClass) && choice < AMBIENT_FERN_CHANCE + AMBIENT_TALL_GRASS_CHANCE) {
            return placeDoublePlant(chunk, cursor, localX, y, localZ, Blocks.TALL_GRASS.defaultBlockState());
        }
        if (choice > 1.0 - AMBIENT_FLOWER_CHANCE) {
            return placePlant(chunk, cursor, localX, y, localZ, flowerForClass(vegetationClass, worldX, worldZ));
        }
        return placePlant(chunk, cursor, localX, y, localZ, Blocks.SHORT_GRASS.defaultBlockState());
    }

    private static boolean shouldEvaluateFloraColumn(int vegetationClass, double baseDensity, double cluster, double clusterRoll, double ambientRoll) {
        double ambientChance = AMBIENT_FLORA_CHANCE * ambientFloraMultiplier(vegetationClass);
        if (ambientRoll <= ambientChance) {
            return true;
        }
        if (cluster <= 0.0) {
            return false;
        }
        double density = Math.clamp(baseDensity * FLORA_DENSITY_MULTIPLIER * lerp(0.35, 1.0, cluster) * FLORA_CLUSTER_FILL_MULTIPLIER, 0.0, 0.48);
        return clusterRoll <= density;
    }

    private static double legacyVegetationCandidateChance(int vegetationClass) {
        return switch (vegetationClass) {
            case VEGETATION_BROADLEAF_WOODLAND, VEGETATION_CONIFER_WOODLAND, VEGETATION_WETLAND -> 0.28;
            case VEGETATION_IMPROVED_GRASSLAND, VEGETATION_NEUTRAL_GRASSLAND, VEGETATION_CALCAREOUS_GRASSLAND -> 0.30;
            case VEGETATION_ACID_GRASSLAND, VEGETATION_HEATH -> 0.24;
            case VEGETATION_ARABLE -> 0.08;
            case VEGETATION_ROCKY -> 0.12;
            default -> 0.0;
        };
    }

    private static double ambientFloraMultiplier(int vegetationClass) {
        return switch (vegetationClass) {
            case VEGETATION_BROADLEAF_WOODLAND, VEGETATION_CONIFER_WOODLAND -> 1.10;
            case VEGETATION_IMPROVED_GRASSLAND, VEGETATION_NEUTRAL_GRASSLAND -> 1.20;
            case VEGETATION_CALCAREOUS_GRASSLAND -> 1.00;
            case VEGETATION_ACID_GRASSLAND, VEGETATION_WETLAND -> 0.95;
            case VEGETATION_HEATH -> 0.70;
            case VEGETATION_ARABLE -> 0.45;
            case VEGETATION_URBAN -> 0.65;
            case VEGETATION_ROCKY -> 0.35;
            default -> 0.0;
        };
    }

    private static double floraBaseDensity(int vegetationClass) {
        return switch (vegetationClass) {
            case VEGETATION_BROADLEAF_WOODLAND -> 0.34;
            case VEGETATION_CONIFER_WOODLAND -> 0.32;
            case VEGETATION_ARABLE -> 0.08;
            case VEGETATION_IMPROVED_GRASSLAND -> 0.48;
            case VEGETATION_NEUTRAL_GRASSLAND -> 0.46;
            case VEGETATION_CALCAREOUS_GRASSLAND -> 0.42;
            case VEGETATION_ACID_GRASSLAND -> 0.34;
            case VEGETATION_WETLAND -> 0.38;
            case VEGETATION_HEATH -> 0.30;
            case VEGETATION_URBAN -> 0.22;
            case VEGETATION_ROCKY -> 0.14;
            default -> 0.0;
        };
    }

    private static double tallFloraChance(int vegetationClass, double cluster) {
        double patchBoost = cluster > 0.45 ? 0.08 : 0.0;
        double baseChance = switch (vegetationClass) {
            case VEGETATION_BROADLEAF_WOODLAND -> 0.08 + patchBoost;
            case VEGETATION_CONIFER_WOODLAND -> 0.13 + patchBoost;
            case VEGETATION_IMPROVED_GRASSLAND, VEGETATION_NEUTRAL_GRASSLAND -> 0.10 + patchBoost;
            case VEGETATION_CALCAREOUS_GRASSLAND -> 0.06 + patchBoost * 0.5;
            case VEGETATION_ACID_GRASSLAND, VEGETATION_WETLAND -> 0.12 + patchBoost;
            case VEGETATION_HEATH -> 0.05;
            case VEGETATION_URBAN -> 0.04;
            case VEGETATION_ROCKY -> 0.03;
            default -> 0.0;
        };
        return baseChance * TALL_FLORA_CHANCE_MULTIPLIER;
    }

    private static boolean isTallGrassClass(int vegetationClass) {
        return vegetationClass == VEGETATION_IMPROVED_GRASSLAND
            || vegetationClass == VEGETATION_NEUTRAL_GRASSLAND
            || vegetationClass == VEGETATION_CALCAREOUS_GRASSLAND
            || vegetationClass == VEGETATION_URBAN;
    }

    private static boolean isFernClass(int vegetationClass) {
        return vegetationClass == VEGETATION_BROADLEAF_WOODLAND
            || vegetationClass == VEGETATION_CONIFER_WOODLAND
            || vegetationClass == VEGETATION_ACID_GRASSLAND
            || vegetationClass == VEGETATION_WETLAND;
    }

    private BlockState plannedGroundFloraState(int vegetationClass, int worldX, int worldZ, double choice) {
        BlockState moddedPlant = moddedPlantForClass(vegetationClass, worldX, worldZ);
        if (moddedPlant != null) {
            return moddedPlant;
        }
        double flowerPatch = (valueNoise(worldX, worldZ, 0.028, 0x464c4f5745525041L) + 1.0) * 0.5;
        double flowerChance = switch (vegetationClass) {
            case VEGETATION_CALCAREOUS_GRASSLAND -> 0.28;
            case VEGETATION_NEUTRAL_GRASSLAND -> 0.20;
            case VEGETATION_IMPROVED_GRASSLAND -> 0.12;
            case VEGETATION_ARABLE -> 0.16;
            case VEGETATION_URBAN -> 0.08;
            case VEGETATION_HEATH -> 0.04;
            case VEGETATION_ROCKY -> 0.03;
            default -> 0.08;
        };
        flowerChance *= FLOWER_CHANCE_MULTIPLIER * lerp(0.20, 1.15, flowerPatch);
        double flowerRoll = hashUnit(worldX, worldZ, 0x464c4f5745524f4cL);
        if (flowerRoll < flowerChance) {
            return flowerForClass(vegetationClass, worldX, worldZ);
        }
        return switch (vegetationClass) {
            case VEGETATION_BROADLEAF_WOODLAND -> choice < 0.30 * FERN_CHANCE_MULTIPLIER ? Blocks.FERN.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState();
            case VEGETATION_CONIFER_WOODLAND -> choice < 0.72 * FERN_CHANCE_MULTIPLIER ? Blocks.FERN.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState();
            case VEGETATION_ACID_GRASSLAND -> choice < 0.45 * FERN_CHANCE_MULTIPLIER ? Blocks.FERN.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState();
            case VEGETATION_WETLAND -> choice < 0.50 * FERN_CHANCE_MULTIPLIER ? Blocks.FERN.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState();
            case VEGETATION_HEATH -> choice < 0.22 * FERN_CHANCE_MULTIPLIER ? Blocks.FERN.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState();
            case VEGETATION_ROCKY -> choice < 0.18 * FERN_CHANCE_MULTIPLIER ? Blocks.FERN.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState();
            default -> Blocks.SHORT_GRASS.defaultBlockState();
        };
    }

    private static BlockState flowerForClass(int vegetationClass, int worldX, int worldZ) {
        int variant = (int) Math.floor(hashUnit(worldX, worldZ, 0x464c4f5745524944L) * 8.0);
        return switch (vegetationClass) {
            case VEGETATION_CALCAREOUS_GRASSLAND -> switch (variant % 5) {
                case 0 -> Blocks.OXEYE_DAISY.defaultBlockState();
                case 1 -> Blocks.AZURE_BLUET.defaultBlockState();
                case 2 -> Blocks.CORNFLOWER.defaultBlockState();
                case 3 -> Blocks.WHITE_TULIP.defaultBlockState();
                default -> Blocks.DANDELION.defaultBlockState();
            };
            case VEGETATION_NEUTRAL_GRASSLAND, VEGETATION_IMPROVED_GRASSLAND, VEGETATION_URBAN -> switch (variant % 8) {
                case 0 -> Blocks.POPPY.defaultBlockState();
                case 1 -> Blocks.DANDELION.defaultBlockState();
                case 2 -> Blocks.ALLIUM.defaultBlockState();
                case 3 -> Blocks.OXEYE_DAISY.defaultBlockState();
                case 4 -> Blocks.CORNFLOWER.defaultBlockState();
                case 5 -> Blocks.PINK_TULIP.defaultBlockState();
                case 6 -> Blocks.RED_TULIP.defaultBlockState();
                default -> Blocks.ORANGE_TULIP.defaultBlockState();
            };
            case VEGETATION_WETLAND -> variant % 3 == 0 ? Blocks.BLUE_ORCHID.defaultBlockState() : Blocks.DANDELION.defaultBlockState();
            default -> variant % 2 == 0 ? Blocks.DANDELION.defaultBlockState() : Blocks.POPPY.defaultBlockState();
        };
    }

    private BlockState moddedPlantForClass(int vegetationClass, int worldX, int worldZ) {
        if (!ENABLE_SAFE_MODDED_PLANTS) {
            return null;
        }
        double roll = hashUnit(worldX, worldZ, 0x4d4f44444544504cL);
        double chance = switch (vegetationClass) {
            case VEGETATION_ARABLE -> 0.18;
            case VEGETATION_IMPROVED_GRASSLAND, VEGETATION_NEUTRAL_GRASSLAND -> 0.08;
            case VEGETATION_CALCAREOUS_GRASSLAND -> 0.07;
            case VEGETATION_BROADLEAF_WOODLAND, VEGETATION_CONIFER_WOODLAND -> 0.06;
            default -> 0.0;
        };
        if (roll >= chance) {
            return null;
        }

        String[] candidates = switch (vegetationClass) {
            case VEGETATION_ARABLE -> ModdedFlora.ARABLE;
            case VEGETATION_IMPROVED_GRASSLAND, VEGETATION_NEUTRAL_GRASSLAND, VEGETATION_CALCAREOUS_GRASSLAND -> ModdedFlora.GRASSLAND;
            case VEGETATION_BROADLEAF_WOODLAND -> ModdedFlora.BROADLEAF;
            case VEGETATION_CONIFER_WOODLAND -> ModdedFlora.CONIFER;
            default -> null;
        };
        if (candidates == null || candidates.length == 0) {
            return null;
        }
        int start = (int) Math.floor(hashUnit(worldX, worldZ, 0x4d4f4446494e4458L) * candidates.length);
        for (int i = 0; i < candidates.length; i++) {
            String id = candidates[(start + i) % candidates.length];
            BlockState state = optionalPlantState(id);
            if (state != null) {
                if (ModdedFlora.HAZELNUT_BUSH.equals(id)) {
                    return withAge(state, ModdedFlora.hazelAge(hashUnit(worldX, worldZ, 0x48415a454c414745L)));
                }
                return state;
            }
        }
        return null;
    }

    private static BlockState withAge(BlockState state, int age) {
        if (state.getBlock().getStateDefinition().getProperty("age") instanceof IntegerProperty ageProperty
            && ageProperty.getPossibleValues().contains(age)) {
            return state.setValue(ageProperty, age);
        }
        return state;
    }

    private static boolean beachShrubRoll(int worldX, int worldZ) {
        double patch = (valueNoise(worldX, worldZ, 0.06, 0x5348525542504154L) + 1.0) * 0.5;
        return ModdedFlora.beachShrubAt(patch, hashUnit(worldX, worldZ, 0x5348525542524f4cL));
    }

    /**
     * Flora backfill for a chunk generated before {@link ModdedFlora}: puts hazel and sandy shrub in the
     * columns new generation would, on undisturbed ground, replacing at most a short plant. Column checks
     * use {@link #sampleLodColumn}, which mirrors the chunk planner. Returns the number of blocks placed.
     */
    public int backfillModdedFlora(ServerLevel level, LevelChunk chunk) {
        RuntimeData data = data();
        if (!ENABLE_SAFE_MODDED_PLANTS || data == null || data.vegetationLayer == null) {
            return 0;
        }
        ChunkPos pos = chunk.getPos();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int maxY = chunk.getMaxBuildHeight() - 2;
        int placed = 0;
        for (int localZ = 0; localZ < 16; localZ++) {
            for (int localX = 0; localX < 16; localX++) {
                int worldX = pos.getMinBlockX() + localX;
                int worldZ = pos.getMinBlockZ() + localZ;
                int top = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, localX, localZ);
                if (top <= seaLevelY || top + 1 >= maxY) {
                    continue;
                }
                BlockState ground = chunk.getBlockState(cursor.set(localX, top, localZ));
                BlockState want;
                if (ground.is(BlockTags.SAND)) {
                    want = backfillBeachShrub(worldX, worldZ, top);
                } else if (isFloraGround(ground)) {
                    want = backfillHazel(data, pos, worldX, worldZ, top);
                } else {
                    continue;
                }
                if (want == null) {
                    continue;
                }
                BlockState spot = chunk.getBlockState(cursor.set(localX, top + 1, localZ));
                if (spot.is(want.getBlock()) || !backfillReplaceable(spot)) {
                    continue;
                }
                level.setBlock(cursor.set(worldX, top + 1, worldZ), want, Block.UPDATE_CLIENTS);
                placed++;
            }
        }
        return placed;
    }

    private BlockState backfillHazel(RuntimeData data, ChunkPos pos, int worldX, int worldZ, int top) {
        int vegetationClass = sampleVegetationClass(data, worldX, worldZ);
        if (vegetationClass != VEGETATION_BROADLEAF_WOODLAND) {
            return null;
        }
        double choice = clusterFloraChoice(pos, floraBaseDensity(vegetationClass), floraCluster(worldX, worldZ),
            floraClusterRoll(pos, worldX, worldZ), worldX, worldZ);
        if (Double.isNaN(choice) || choice < tallFloraChance(vegetationClass, floraCluster(worldX, worldZ))) {
            return null; // ambient flora, or a large fern takes the column
        }
        BlockState plant = moddedPlantForClass(vegetationClass, worldX, worldZ);
        BlockState hazel = optionalPlantState(ModdedFlora.HAZELNUT_BUSH);
        if (plant == null || hazel == null || !plant.is(hazel.getBlock())) {
            return null;
        }
        LodColumnSample column = sampleLodColumn(worldX, worldZ);
        if (column.steep() || column.coastalBeach() || column.riverWater() || column.terrainFloorY() != top) {
            return null;
        }
        return plant;
    }

    private BlockState backfillBeachShrub(int worldX, int worldZ, int top) {
        if (!beachShrubRoll(worldX, worldZ)) {
            return null;
        }
        BlockState shrub = optionalPlantState(ModdedFlora.SANDY_SHRUB);
        if (shrub == null) {
            return null;
        }
        LodColumnSample column = sampleLodColumn(worldX, worldZ);
        if (!column.coastalBeach() || column.steep() || column.riverWater()) {
            return null;
        }
        return shrub;
    }

    /** Air or a short plant ground flora could have placed; never a double plant or anything built. */
    private boolean backfillReplaceable(BlockState spot) {
        if (spot.isAir() || spot.is(Blocks.SHORT_GRASS) || spot.is(Blocks.FERN) || spot.is(Blocks.DEAD_BUSH) || spot.is(BlockTags.SMALL_FLOWERS)) {
            return true;
        }
        for (String id : ModdedFlora.CONIFER) { // the mushroom colonies
            BlockState colony = optionalPlantState(id);
            if (colony != null && spot.is(colony.getBlock())) {
                return true;
            }
        }
        return false;
    }

    /** Sandy shrub on dry coastal beach sand, in clumps (ground flora never runs on beaches). */
    private boolean placeBeachShrub(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        ChunkTerrainPlanner.ColumnPlan column,
        Heightmap surfaceMap,
        int localX,
        int localZ,
        int worldX,
        int worldZ
    ) {
        if (!ENABLE_SAFE_MODDED_PLANTS || column.steep() || column.river().hasWater()) {
            return false;
        }
        if (!beachShrubRoll(worldX, worldZ)) {
            return false;
        }
        BlockState shrub = optionalPlantState(ModdedFlora.SANDY_SHRUB);
        if (shrub == null) {
            return false;
        }
        int top = surfaceMap.getHighestTaken(localX, localZ);
        if (top <= seaLevelY || top < chunk.getMinBuildHeight() + 1 || top >= chunk.getMaxBuildHeight() - 2) {
            return false;
        }
        if (!chunk.getBlockState(cursor.set(localX, top, localZ)).is(BlockTags.SAND)) {
            return false;
        }
        return placePlant(chunk, cursor, localX, top + 1, localZ, shrub);
    }

    private BlockState optionalPlantState(String id) {
        return optionalPlantCache.computeIfAbsent(id, this::blockState).state();
    }

    private static boolean isFloraGround(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT);
    }

    private static boolean placeAquaticPlant(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int y, int localZ, BlockState state) {
        if (y >= chunk.getMaxBuildHeight() || !chunk.getBlockState(cursor.set(localX, y, localZ)).is(Blocks.WATER)) {
            return false;
        }
        chunk.setBlockState(cursor, state, false);
        return true;
    }

    private static boolean placeTallSeagrass(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int y, int localZ) {
        if (y + 1 >= chunk.getMaxBuildHeight()) {
            return false;
        }
        if (!chunk.getBlockState(cursor.set(localX, y, localZ)).is(Blocks.WATER) || !chunk.getBlockState(cursor.set(localX, y + 1, localZ)).is(Blocks.WATER)) {
            return false;
        }
        chunk.setBlockState(cursor.set(localX, y, localZ), Blocks.TALL_SEAGRASS.defaultBlockState().setValue(DoublePlantBlock.HALF, DoubleBlockHalf.LOWER), false);
        chunk.setBlockState(cursor.set(localX, y + 1, localZ), Blocks.TALL_SEAGRASS.defaultBlockState().setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER), false);
        return true;
    }

    static double aquaticSeagrassChance(int vegetationClass) {
        return AquaticFloraChance.aquaticSeagrassChance(vegetationClass);
    }

    static double aquaticTallSeagrassChance(int vegetationClass) {
        return AquaticFloraChance.aquaticTallSeagrassChance(vegetationClass);
    }

    static double aquaticKelpChance(int vegetationClass, int depth, boolean coastal, boolean steep) {
        return AquaticFloraChance.aquaticKelpChance(vegetationClass, depth, coastal, steep);
    }

    private void placeAquaticFlora(ChunkAccess chunk, ChunkTerrainPlanner.Plan plan) {
        ChunkPos pos = chunk.getPos();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        Heightmap surfaceMap = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        int minY = chunk.getMinBuildHeight();
        int maxY = chunk.getMaxBuildHeight() - 1;
        RuntimeData data = data();
        for (int localX = 0; localX < 16; localX++) {
            int worldX = pos.getMinBlockX() + localX;
            for (int localZ = 0; localZ < 16; localZ++) {
                int worldZ = pos.getMinBlockZ() + localZ;
                int top = surfaceMap.getHighestTaken(localX, localZ);
                ChunkTerrainPlanner.ColumnPlan column = plan == null ? null : plan.columns()[localZ * 16 + localX];
                boolean plannedWater = column != null && column.river().hasWater();
                boolean surfaceWater = top > minY && top < maxY && chunk.getBlockState(cursor.set(localX, top, localZ)).is(Blocks.WATER);
                if (!plannedWater && !surfaceWater) {
                    continue;
                }
                int waterFloorY;
                int waterSurfaceY;
                if (plannedWater) {
                    waterFloorY = column.river().terrainSurfaceY();
                    waterSurfaceY = column.river().waterSurfaceY();
                } else {
                    int floorY = top;
                    while (floorY > minY && chunk.getBlockState(cursor.set(localX, floorY, localZ)).is(Blocks.WATER)) {
                        floorY--;
                    }
                    waterFloorY = floorY;
                    waterSurfaceY = top;
                }
                int depth = waterSurfaceY - waterFloorY;
                if (depth < 1 || !chunk.getBlockState(cursor.set(localX, waterFloorY, localZ)).isSolid()) {
                    continue;
                }
                int vegetationClass = 0;
                boolean coastal = waterSurfaceY <= seaLevelY + 1;
                boolean steep = false;
                if (column != null) {
                    vegetationClass = column.vegetationClass();
                    coastal = coastal || column.coastalBeach();
                    steep = column.steep();
                } else if (data != null && data.vegetationLayer != null) {
                    vegetationClass = data.vegetationLayer.sampleOrDefault(worldX, worldZ, 0);
                }
                double grassRoll = hashUnit(worldX, worldZ, pos.toLong() ^ 0x4151554154494346L);
                if (grassRoll < aquaticSeagrassChance(vegetationClass)) {
                    if (depth >= 2 && grassRoll < aquaticTallSeagrassChance(vegetationClass)) {
                        if (placeTallSeagrass(chunk, cursor, localX, waterFloorY + 1, localZ)) {
                            continue;
                        }
                    }
                    placeAquaticPlant(chunk, cursor, localX, waterFloorY + 1, localZ, Blocks.SEAGRASS.defaultBlockState());
                }
                double kelpChance = aquaticKelpChance(vegetationClass, depth, coastal, steep);
                if (kelpChance > 0.0D && hashUnit(worldX, worldZ, pos.toLong() ^ 0x4b454c5041555146L) < kelpChance) {
                    int kelpTop = Math.min(waterSurfaceY, waterFloorY + Math.min(depth - 1, 1 + (int) Math.floor(hashUnit(worldX, worldZ, 0x4b454c5048454947L) * Math.max(1, depth - 2))));
                    for (int y = waterFloorY + 1; y <= kelpTop; y++) {
                        cursor.set(localX, y, localZ);
                        if (!chunk.getBlockState(cursor).is(Blocks.WATER)) {
                            break;
                        }
                        chunk.setBlockState(cursor, y == kelpTop ? Blocks.KELP.defaultBlockState() : Blocks.KELP_PLANT.defaultBlockState(), false);
                    }
                }
            }
        }
    }

    private boolean placeVegetationForClass(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, java.util.Random random, int vegetationClass, int localX, int y, int localZ) {
        switch (vegetationClass) {
            case VEGETATION_BROADLEAF_WOODLAND -> {
                if (random.nextInt(6) == 0) {
                    return placePlant(chunk, cursor, localX, y, localZ, randomGrassOrFlower(random, vegetationClass));
                }
            }
            case VEGETATION_CONIFER_WOODLAND -> {
                if (random.nextInt(5) == 0) {
                    if (random.nextInt(5) == 0) {
                        return placeDoublePlant(chunk, cursor, localX, y, localZ, Blocks.LARGE_FERN.defaultBlockState());
                    } else {
                        return placePlant(chunk, cursor, localX, y, localZ, Blocks.FERN.defaultBlockState());
                    }
                }
            }
            case VEGETATION_WETLAND -> {
                if (hasAdjacentWater(chunk, cursor, localX, y - 1, localZ) && random.nextInt(3) == 0) {
                    return placeSugarCane(chunk, cursor, random, localX, y, localZ);
                } else if (hasAdjacentWater(chunk, cursor, localX, y - 1, localZ) && random.nextInt(8) == 0) {
                    return placeLilyPadNearWater(chunk, cursor, localX, y - 1, localZ);
                } else if (random.nextInt(4) == 0) {
                    return placePlant(chunk, cursor, localX, y, localZ, randomWetlandPlant(random));
                } else if (random.nextInt(12) == 0) {
                    return placeDoublePlant(chunk, cursor, localX, y, localZ, Blocks.LARGE_FERN.defaultBlockState());
                }
            }
            case VEGETATION_HEATH -> {
                if (random.nextInt(5) == 0) {
                    return placePlant(chunk, cursor, localX, y, localZ, random.nextInt(3) == 0 ? Blocks.DEAD_BUSH.defaultBlockState() : Blocks.FERN.defaultBlockState());
                }
            }
            case VEGETATION_ARABLE -> {
                if (random.nextInt(18) == 0) {
                    return placePlant(chunk, cursor, localX, y, localZ, randomGrassOrFlower(random, vegetationClass));
                }
            }
            case VEGETATION_IMPROVED_GRASSLAND -> {
                if (random.nextInt(5) == 0) {
                    return placePlant(chunk, cursor, localX, y, localZ, randomGrassOrFlower(random, vegetationClass));
                } else if (random.nextInt(35) == 0) {
                    return placeDoublePlant(chunk, cursor, localX, y, localZ, Blocks.TALL_GRASS.defaultBlockState());
                }
            }
            case VEGETATION_NEUTRAL_GRASSLAND, VEGETATION_CALCAREOUS_GRASSLAND -> {
                if (random.nextInt(4) == 0) {
                    return placePlant(chunk, cursor, localX, y, localZ, randomGrassOrFlower(random, vegetationClass));
                } else if (random.nextInt(30) == 0) {
                    return placeDoublePlant(chunk, cursor, localX, y, localZ, Blocks.TALL_GRASS.defaultBlockState());
                }
            }
            case VEGETATION_ACID_GRASSLAND -> {
                if (random.nextInt(5) == 0) {
                    return placePlant(chunk, cursor, localX, y, localZ, random.nextBoolean() ? Blocks.FERN.defaultBlockState() : Blocks.SHORT_GRASS.defaultBlockState());
                } else if (random.nextInt(45) == 0) {
                    return placeDoublePlant(chunk, cursor, localX, y, localZ, Blocks.LARGE_FERN.defaultBlockState());
                }
            }
            case 0, VEGETATION_ROCKY -> {
                if (random.nextInt(10) == 0) {
                    return placePlant(chunk, cursor, localX, y, localZ, Blocks.SHORT_GRASS.defaultBlockState());
                }
            }
            default -> {
            }
        }
        return false;
    }

    private static boolean placePlant(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int y, int localZ, BlockState state) {
        if (y < chunk.getMaxBuildHeight() && chunk.getBlockState(cursor.set(localX, y, localZ)).isAir()) {
            chunk.setBlockState(cursor, state, false);
            return true;
        }
        return false;
    }

    private static boolean placeDoublePlant(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int y, int localZ, BlockState state) {
        if (y + 1 >= chunk.getMaxBuildHeight()) {
            return false;
        }
        if (!chunk.getBlockState(cursor.set(localX, y, localZ)).isAir() || !chunk.getBlockState(cursor.set(localX, y + 1, localZ)).isAir()) {
            return false;
        }
        chunk.setBlockState(cursor.set(localX, y, localZ), state.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.LOWER), false);
        chunk.setBlockState(cursor.set(localX, y + 1, localZ), state.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER), false);
        return true;
    }

    private static boolean placeSugarCane(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, java.util.Random random, int localX, int y, int localZ) {
        int height = 1 + random.nextInt(3);
        for (int dy = 0; dy < height; dy++) {
            int py = y + dy;
            if (py >= chunk.getMaxBuildHeight() || !chunk.getBlockState(cursor.set(localX, py, localZ)).isAir()) {
                return false;
            }
        }
        BlockState state = Blocks.SUGAR_CANE.defaultBlockState();
        for (int dy = 0; dy < height; dy++) {
            chunk.setBlockState(cursor.set(localX, y + dy, localZ), state, false);
        }
        return true;
    }

    private static boolean placeLilyPadNearWater(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int waterY, int localZ) {
        int[][] offsets = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] offset : offsets) {
            int px = localX + offset[0];
            int pz = localZ + offset[1];
            int py = waterY + 1;
            if (px < 0 || px > 15 || pz < 0 || pz > 15 || py >= chunk.getMaxBuildHeight()) {
                continue;
            }
            if (chunk.getBlockState(cursor.set(px, waterY, pz)).is(Blocks.WATER) && chunk.getBlockState(cursor.set(px, py, pz)).isAir()) {
                chunk.setBlockState(cursor, Blocks.LILY_PAD.defaultBlockState(), false);
                return true;
            }
        }
        return false;
    }

    private static BlockState randomGrassOrFlower(java.util.Random random, int vegetationClass) {
        if (random.nextInt(5) != 0) {
            return Blocks.SHORT_GRASS.defaultBlockState();
        }
        return switch (vegetationClass) {
            case VEGETATION_CALCAREOUS_GRASSLAND -> switch (random.nextInt(4)) {
                case 0 -> Blocks.OXEYE_DAISY.defaultBlockState();
                case 1 -> Blocks.AZURE_BLUET.defaultBlockState();
                case 2 -> Blocks.CORNFLOWER.defaultBlockState();
                default -> Blocks.DANDELION.defaultBlockState();
            };
            case VEGETATION_NEUTRAL_GRASSLAND -> switch (random.nextInt(5)) {
                case 0 -> Blocks.POPPY.defaultBlockState();
                case 1 -> Blocks.DANDELION.defaultBlockState();
                case 2 -> Blocks.ALLIUM.defaultBlockState();
                case 3 -> Blocks.OXEYE_DAISY.defaultBlockState();
                default -> Blocks.CORNFLOWER.defaultBlockState();
            };
            default -> random.nextBoolean() ? Blocks.DANDELION.defaultBlockState() : Blocks.POPPY.defaultBlockState();
        };
    }

    private static BlockState randomWetlandPlant(java.util.Random random) {
        return switch (random.nextInt(5)) {
            case 0 -> Blocks.BLUE_ORCHID.defaultBlockState();
            case 1 -> Blocks.FERN.defaultBlockState();
            default -> Blocks.SHORT_GRASS.defaultBlockState();
        };
    }

    private static boolean hasAdjacentWater(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int y, int localZ) {
        if (y < chunk.getMinBuildHeight() || y >= chunk.getMaxBuildHeight()) {
            return false;
        }
        int[][] offsets = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] offset : offsets) {
            int px = localX + offset[0];
            int pz = localZ + offset[1];
            if (px < 0 || px > 15 || pz < 0 || pz > 15) {
                continue;
            }
            if (chunk.getBlockState(cursor.set(px, y, pz)).is(Blocks.WATER)) {
                return true;
            }
        }
        return false;
    }

    private static final int[][] CAVE_CARDINAL_OFFSETS = {
        {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };

    private static boolean isAirOrFluidState(BlockState state) {
        return state.isAir() || !state.getFluidState().isEmpty();
    }

    private static boolean isWaterOrLavaFluidState(BlockState state) {
        var fluid = state.getFluidState();
        return fluid.is(Fluids.WATER) || fluid.is(Fluids.LAVA);
    }

    @FunctionalInterface
    interface FluidBoundaryTickSink {
        void accept(int worldX, int y, int worldZ, boolean water);
    }

    private void scheduleChunkFluidBoundaryTicks(WorldGenRegion level, ChunkAccess chunk) {
        if (!ENABLE_CAVE_FLUID_TICKS || MAX_CAVE_FLUID_TICKS_PER_CHUNK <= 0) {
            return;
        }
        int minY = chunk.getMinBuildHeight();
        int configuredCaveMaxY = effectiveNoiseCaveMode() == NoiseCaveMode.LEGACY
            ? NOISE_CAVE_MAX_Y
            : Math.max(NOISE_CAVE_MAX_Y, VANILLA_MAX_Y);
        int maxY = Math.min(chunk.getMaxBuildHeight() - 1, Math.max(seaLevelY + 4, configuredCaveMaxY));
        if (minY > maxY) {
            return;
        }
        int waterDelay = Fluids.WATER.getTickDelay(level);
        int lavaDelay = Fluids.LAVA.getTickDelay(level);
        int scheduled = collectFluidBoundaryTicks(
            chunk,
            minY,
            maxY,
            MAX_CAVE_FLUID_TICKS_PER_CHUNK,
            TileIoMetrics.ENABLED ? perf : null,
            (worldX, y, worldZ, water) -> level.scheduleTick(
                new BlockPos(worldX, y, worldZ),
                water ? Fluids.WATER : Fluids.LAVA,
                water ? waterDelay : lavaDelay
            )
        );
        if (DEBUG_CAVES && scheduled > 0) {
            UkGeoMod.LOGGER.info("UKGeo cave fluid ticks chunk={} scheduled={} limit={}", chunk.getPos(), scheduled, MAX_CAVE_FLUID_TICKS_PER_CHUNK);
        }
    }

    static int collectFluidBoundaryTicks(
        ChunkAccess chunk,
        int minY,
        int maxY,
        int maxTicks,
        ChunkLifecycleMetrics perf,
        FluidBoundaryTickSink sink
    ) {
        if (minY > maxY || maxTicks <= 0) {
            return 0;
        }
        boolean detailed = TileIoMetrics.ENABLED && perf != null;
        long startNanos = detailed ? System.nanoTime() : 0L;
        int minSec = chunk.getSectionIndex(minY);
        int maxSec = chunk.getSectionIndex(maxY);
        int secCount = maxSec - minSec + 1;
        boolean[] sectionHasFluid = new boolean[secCount];
        LevelChunkSection[] sections = new LevelChunkSection[secCount];
        long sectionsSkipped = 0L;
        boolean anyFluidSection = false;
        for (int i = 0; i < secCount; i++) {
            LevelChunkSection sec = chunk.getSection(minSec + i);
            sections[i] = sec;
            if (!sec.hasOnlyAir() && sec.maybeHas(UkGeoChunkGenerator::isWaterOrLavaFluidState)) {
                sectionHasFluid[i] = true;
                anyFluidSection = true;
            } else {
                sectionsSkipped++;
            }
        }
        if (!anyFluidSection) {
            if (detailed) {
                perf.recordSurfaceFluidBoundary(Math.max(0L, System.nanoTime() - startNanos), secCount, sectionsSkipped, 0L, 0L, 0L);
            }
            return 0;
        }
        long positions = 0L;
        long reads = 0L;
        ChunkPos chunkPos = chunk.getPos();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int scheduled = 0;
        for (int localZ = 0; localZ < 16 && scheduled < maxTicks; localZ++) {
            int worldZ = chunkPos.getMinBlockZ() + localZ;
            for (int localX = 0; localX < 16 && scheduled < maxTicks; localX++) {
                int worldX = chunkPos.getMinBlockX() + localX;
                for (int i = 0; i < secCount && scheduled < maxTicks; i++) {
                    if (!sectionHasFluid[i]) {
                        continue;
                    }
                    int secBottom = chunk.getSectionYFromSectionIndex(minSec + i) << 4;
                    int yStart = Math.max(minY, secBottom);
                    int yEnd = Math.min(maxY, secBottom + 15);
                    LevelChunkSection sec = sections[i];
                    for (int y = yStart; y <= yEnd && scheduled < maxTicks; y++) {
                        positions++;
                        reads++;
                        BlockState state = sec.getBlockState(localX, y & 15, localZ);
                        boolean water = state.getFluidState().is(Fluids.WATER);
                        boolean lava = !water && state.getFluidState().is(Fluids.LAVA);
                        if (!water && !lava) {
                            continue;
                        }
                        reads += 6L;
                        if (!isFluidBoundary(chunk, cursor, localX, y, localZ, water)) {
                            continue;
                        }
                        sink.accept(worldX, y, worldZ, water);
                        scheduled++;
                    }
                }
            }
        }
        if (detailed) {
            perf.recordSurfaceFluidBoundary(Math.max(0L, System.nanoTime() - startNanos), secCount, sectionsSkipped, positions, reads, scheduled);
        }
        return scheduled;
    }

    /** Exact unpruned fluid-boundary scan oracle for P3.4 parity tests. */
    static int collectFluidBoundaryTicksUnprunedForTest(
        ChunkAccess chunk,
        int minY,
        int maxY,
        int maxTicks,
        FluidBoundaryTickSink sink
    ) {
        if (minY > maxY || maxTicks <= 0) {
            return 0;
        }
        ChunkPos chunkPos = chunk.getPos();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int scheduled = 0;
        for (int localZ = 0; localZ < 16 && scheduled < maxTicks; localZ++) {
            int worldZ = chunkPos.getMinBlockZ() + localZ;
            for (int localX = 0; localX < 16 && scheduled < maxTicks; localX++) {
                int worldX = chunkPos.getMinBlockX() + localX;
                for (int y = minY; y <= maxY && scheduled < maxTicks; y++) {
                    BlockState state = chunk.getBlockState(cursor.set(localX, y, localZ));
                    boolean water = state.getFluidState().is(Fluids.WATER);
                    boolean lava = !water && state.getFluidState().is(Fluids.LAVA);
                    if (!water && !lava) {
                        continue;
                    }
                    if (!isFluidBoundary(chunk, cursor, localX, y, localZ, water)) {
                        continue;
                    }
                    sink.accept(worldX, y, worldZ, water);
                    scheduled++;
                }
            }
        }
        return scheduled;
    }

    private static boolean isFluidBoundary(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int y, int localZ, boolean sourceIsWater) {
        for (int[] offset : CAVE_CARDINAL_OFFSETS) {
            int nx = localX + offset[0];
            int ny = y + offset[1];
            int nz = localZ + offset[2];
            if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16 || ny < chunk.getMinBuildHeight() || ny >= chunk.getMaxBuildHeight()) {
                return true;
            }
            BlockState neighbor = chunk.getBlockState(cursor.set(nx, ny, nz));
            boolean neighborWater = neighbor.getFluidState().is(Fluids.WATER);
            boolean neighborLava = neighbor.getFluidState().is(Fluids.LAVA);
            if (neighbor.isAir()) {
                return true;
            }
            if (sourceIsWater && neighborLava) {
                return true;
            }
            if (!sourceIsWater && neighborWater) {
                return true;
            }
        }
        return false;
    }

    private void scheduleWaterTicks(WorldGenRegion level, ChunkAccess chunk, ChunkTerrainPlanner.Plan plan) {
        ChunkPos chunkPos = chunk.getPos();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int waterTickDelay = Fluids.WATER.getTickDelay(level);
        for (int localX = 0; localX < 16; localX++) {
            int worldX = chunkPos.getMinBlockX() + localX;
            for (int localZ = 0; localZ < 16; localZ++) {
                ChunkTerrainPlanner.ColumnPlan column = plan.columns()[localZ * 16 + localX];
                UkGeoChunkGenerator.RiverShape river = column.river();
                if (river.hasWater()) {
                    scheduleWaterColumn(level, chunk, cursor, worldX, chunkPos.getMinBlockZ() + localZ, river.terrainSurfaceY() + 1, Math.max(river.waterSurfaceY(), seaLevelY), waterTickDelay);
                } else if (column.originalSurfaceY() < seaLevelY) {
                    scheduleWaterColumn(level, chunk, cursor, worldX, chunkPos.getMinBlockZ() + localZ, column.originalSurfaceY() + 1, seaLevelY, waterTickDelay);
                }
            }
        }
    }

    private void scheduleWaterTicks(WorldGenRegion level, ChunkAccess chunk) {
        ChunkPos chunkPos = chunk.getPos();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int minBuildY = chunk.getMinBuildHeight();
        int maxY = chunk.getMaxBuildHeight() - 1;
        int waterTickDelay = Fluids.WATER.getTickDelay(level);
        for (int localX = 0; localX < 16; localX++) {
            int worldX = chunkPos.getMinBlockX() + localX;
            for (int localZ = 0; localZ < 16; localZ++) {
                int worldZ = chunkPos.getMinBlockZ() + localZ;
                int top = Math.clamp(surfaceY(worldX, worldZ), minBuildY + 1, maxY);
                RuntimeData runtime = data();
                boolean hasHeightData = runtime != null && hasHeightData(runtime, null, worldX, worldZ);
                int vegetationClass = hasHeightData ? sampleVegetationClass(runtime, worldX, worldZ) : 0;
                RiverShape river = hasHeightData
                    ? computeSurfaceWaterShape(runtime, null, worldX, worldZ, top, minBuildY, vegetationClass)
                    : RiverShape.none(top);
                if (river.hasWater()) {
                    scheduleWaterColumn(level, chunk, cursor, worldX, worldZ, river.terrainSurfaceY() + 1, Math.max(river.waterSurfaceY(), seaLevelY), waterTickDelay);
                } else if (top < seaLevelY) {
                    scheduleWaterColumn(level, chunk, cursor, worldX, worldZ, top + 1, seaLevelY, waterTickDelay);
                }
            }
        }
    }

    private static void scheduleWaterColumn(WorldGenRegion level, ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int worldX, int worldZ, int minY, int maxY, int tickDelay) {
        int fromY = Math.max(minY, chunk.getMinBuildHeight());
        int toY = Math.min(maxY, chunk.getMaxBuildHeight() - 1);
        if (!SCHEDULE_FULL_WATER_COLUMNS) {
            if (fromY <= toY) {
                cursor.set(worldX, toY, worldZ);
                if (chunk.getBlockState(cursor).getFluidState().is(Fluids.WATER)) {
                    level.scheduleTick(cursor.immutable(), Fluids.WATER, tickDelay);
                }
            }
            return;
        }
        for (int y = fromY; y <= toY; y++) {
            cursor.set(worldX, y, worldZ);
            if (chunk.getBlockState(cursor).getFluidState().is(Fluids.WATER)) {
                level.scheduleTick(cursor.immutable(), Fluids.WATER, tickDelay);
            }
        }
    }

    private void planCreateDieselGeneratorsOil(ServerLevel level, ChunkPos chunkPos) {
        if (!ENABLE_CREATE_DIESEL_OIL_INTEGRATION) {
            return;
        }
        RuntimeData data = data();
        if (data == null) {
            return;
        }
        int amount = oilAmountForChunk(data, level.getSeed(), chunkPos);
        UkGeoOilIntegration.enqueue(level, chunkPos, amount);
        if (DEBUG_OIL_GEN) {
            UkGeoMod.LOGGER.info("UKGeo oil planned chunk={} amount={}mB", chunkPos, amount);
        }
    }

    private int oilAmountForChunk(RuntimeData data, long seed, ChunkPos chunkPos) {
        int score = oilScoreForChunk(data, chunkPos);
        if (score < OIL_SCORE_THRESHOLD) {
            return 0;
        }
        double richness = (score - OIL_SCORE_THRESHOLD) / (double) (255 - OIL_SCORE_THRESHOLD);
        long mixedSeed = seed ^ (((long) chunkPos.x) << 32) ^ (chunkPos.z & 0xffffffffL) ^ 0x4f494c554b47454fL;
        java.util.Random random = new java.util.Random(mixedSeed);
        double variation = 0.85 + random.nextDouble() * 0.3;
        int amount = (int) Math.round(lerp(OIL_DEPOSIT_MIN_MILLIBUCKETS, OIL_DEPOSIT_MAX_MILLIBUCKETS, richness) * variation);
        return Math.clamp(amount, OIL_DEPOSIT_MIN_MILLIBUCKETS, OIL_DEPOSIT_MAX_MILLIBUCKETS);
    }

    private int oilScoreForChunk(RuntimeData data, ChunkPos chunkPos) {
        int score = 0;
        for (int localZ : OIL_SAMPLE_OFFSETS) {
            int z = chunkPos.getMinBlockZ() + localZ;
            for (int localX : OIL_SAMPLE_OFFSETS) {
                int x = chunkPos.getMinBlockX() + localX;
                score = Math.max(score, oilScoreAt(data, x, z));
            }
        }
        return score;
    }

    private int oilScoreAt(RuntimeData data, int x, int z) {
        int score = Math.max(oreLayerScore(data, "limestone", x, z), oreLayerScore(data, "calcite", x, z));
        return Math.max(score, surfaceOilScore(data, x, z));
    }

    private static int oreLayerScore(RuntimeData data, String layerName, int x, int z) {
        U8OreTileLayer layer = data.oreLayers.get(layerName);
        return layer == null ? 0 : layer.sampleOrDefault(x, z, 0);
    }

    private static int surfaceOilScore(RuntimeData data, int x, int z) {
        if (data.surfaceLayer == null) {
            return 0;
        }
        int classId = data.surfaceLayer.sampleOrDefault(x, z, 0);
        SurfaceGeologyClass surfaceClass = data.manifest.surfaceGeologyClasses.get(classId);
        if (surfaceClass == null) {
            return 0;
        }
        return isOilBearingSurface(surfaceClass) ? 220 : 0;
    }

    private static boolean isOilBearingSurface(SurfaceGeologyClass surfaceClass) {
        return isOilBearingText(surfaceClass.name())
            || isOilBearingText(surfaceClass.block())
            || isOilBearingText(surfaceClass.fallbackBlock());
    }

    private static boolean isOilBearingText(String value) {
        if (value == null) {
            return false;
        }
        String lower = value.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("limestone")
            || lower.contains("calcite")
            || lower.contains("chalk")
            || lower.contains("dolomite")
            || lower.contains("dolostone")
            || lower.contains("calcareous");
    }


    private static void logDecorationConfigOnce() {
        if (DECORATION_CONFIG_LOGGED.compareAndSet(false, true)) {
            UkGeoMod.LOGGER.warn(
                "UKGeo biome feature decoration config: fullDecorationEnabled={} enableFlag={} disableFlag={} debugDecoration={} slowWarnMs={} safeModdedPlants={}. "
                    + "Delegated vanilla/modded biome features are opt-in because some feature graphs can recursively wait for chunks during teleport/worldgen. "
                    + "Enable with -Dukgeo.enableBiomeFeatureDecoration=true; force-disable with -Dukgeo.disableBiomeFeatureDecoration=true. "
                    + "Auto-disable slow delegated decoration with ukgeo.fullBiomeDecorationAutoDisableMs={}ms after a slow call returns.",
                ENABLE_BIOME_FEATURE_DECORATION,
                REQUEST_BIOME_FEATURE_DECORATION,
                Boolean.getBoolean("ukgeo.disableBiomeFeatureDecoration"),
                DEBUG_BIOME_DECORATION,
                SLOW_BIOME_DECORATION_WARN_MS,
                ENABLE_SAFE_MODDED_PLANTS,
                FULL_BIOME_DECORATION_AUTO_DISABLE_MS
            );
        }
    }

    private static void logTiming(String label, ChunkPos chunkPos, long startNanos) {
        if (DEBUG_GEN_TIMINGS && DEBUG_FULL_TIMING_SPAM) {
            UkGeoMod.LOGGER.info("UKGeo timing chunk {} {}={}ms", chunkPos, label, (System.nanoTime() - startNanos) / 1_000_000.0);
        }
    }

    private static void logSlowTiming(String label, ChunkPos chunkPos, long elapsedNanos, long thresholdMs) {
        if (thresholdMs > 0L && elapsedNanos >= thresholdMs * 1_000_000L) {
            UkGeoMod.LOGGER.warn("UKGeo slow operation chunk {} {}={}ms threshold={}ms", chunkPos, label, elapsedNanos / 1_000_000.0, thresholdMs);
        }
    }

    private static void logSlowFillBreakdown(
        ChunkPos chunkPos,
        long fillStartNanos,
        long planSubmitNanos,
        long planStartNanos,
        long planElapsedNanos,
        long applyHandoffNanos,
        long applyElapsedNanos,
        long totalElapsedNanos
    ) {
        if (!SLOW_FILL_BREAKDOWN || SLOW_FILL_FROM_NOISE_WARN_MS <= 0L || totalElapsedNanos < SLOW_FILL_FROM_NOISE_WARN_MS * 1_000_000L) {
            return;
        }
        long baseWaitNanos = Math.max(0L, planSubmitNanos - fillStartNanos);
        long planQueueNanos = Math.max(0L, planStartNanos - planSubmitNanos);
        long accountedNanos = baseWaitNanos + planQueueNanos + planElapsedNanos + applyHandoffNanos + applyElapsedNanos;
        long otherNanos = Math.max(0L, totalElapsedNanos - accountedNanos);
        UkGeoMod.LOGGER.warn(
            "UKGeo slow fill breakdown chunk {} baseWait={}ms planQueue={}ms plan={}ms applyHandoff={}ms apply={}ms other={}ms total={}ms",
            chunkPos,
            baseWaitNanos / 1_000_000.0,
            planQueueNanos / 1_000_000.0,
            planElapsedNanos / 1_000_000.0,
            applyHandoffNanos / 1_000_000.0,
            applyElapsedNanos / 1_000_000.0,
            otherNanos / 1_000_000.0,
            totalElapsedNanos / 1_000_000.0
        );
    }

    static int putAndTrimChunkPlanMap(
        ConcurrentHashMap<Long, ChunkTerrainPlanner.Plan> plans,
        java.util.concurrent.ConcurrentLinkedDeque<Long> order,
        AtomicInteger orderCount,
        long key,
        ChunkTerrainPlanner.Plan plan,
        int maxPendingPlans
    ) {
        if (plans.put(key, plan) == null) {
            order.addLast(key);
            orderCount.incrementAndGet();
        }
        for (int i = 0; i < 4; i++) {
            Long head = order.peekFirst();
            if (head == null || plans.containsKey(head)) {
                break;
            }
            if (order.pollFirst() != null) {
                orderCount.decrementAndGet();
            }
        }
        int approxOrderSize = orderCount.get();
        if (approxOrderSize > maxPendingPlans * 2 + 256 && orderCount.compareAndSet(approxOrderSize, 0)) {
            order.removeIf(k -> !plans.containsKey(k));
            orderCount.addAndGet(order.size());
        }
        if (plans.size() <= maxPendingPlans) {
            return 0;
        }
        int trimmed = 0;
        while (plans.size() > maxPendingPlans) {
            Long oldest = order.pollFirst();
            if (oldest == null) {
                break;
            }
            orderCount.decrementAndGet();
            if (plans.remove(oldest) != null) {
                trimmed++;
            }
        }
        return trimmed;
    }

    @Override
    public void spawnOriginalMobs(WorldGenRegion level) {
        long startNanos = System.nanoTime();
        ChunkPos chunkPos = level.getCenter();
        perf.recordStageStart(chunkPos, ChunkLifecycleMetrics.Stage.SPAWN, startNanos);
        boolean success = false;
        try {
            Holder<Biome> biome = level.getBiome(chunkPos.getWorldPosition().atY(level.getMaxBuildHeight() - 1));
            WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(RandomSupport.generateUniqueSeed()));
            random.setDecorationSeed(level.getSeed(), chunkPos.getMinBlockX(), chunkPos.getMinBlockZ());
            NaturalSpawner.spawnMobsForChunkGeneration(level, biome, chunkPos, random);
            success = true;
        } finally {
            perf.recordStageEnd(chunkPos, ChunkLifecycleMetrics.Stage.SPAWN, startNanos, System.nanoTime(), success);
        }
    }

    @Override
    public void applyCarvers(
        WorldGenRegion level,
        long seed,
        RandomState random,
        BiomeManager biomeManager,
        StructureManager structureManager,
        ChunkAccess chunk,
        GenerationStep.Carving carving
    ) {
        long startNanos = System.nanoTime();
        ChunkPos chunkPos = chunk.getPos();
        perf.recordStageStart(chunkPos, ChunkLifecycleMetrics.Stage.CARVERS, startNanos);
        boolean detailed = TileIoMetrics.ENABLED;
        boolean success = false;
        try {
            NoiseCaveMode activeCaveMode = effectiveNoiseCaveMode();
            long planKey = chunkPos.toLong();
            ChunkTerrainPlanner.Plan plan = decorationWaterPlans.get(planKey);
            if (plan == null) {
                plan = chunkPlans.get(planKey);
            }
            BlockState[][] riverGround = plan == null ? null : ChunkTerrainPlanner.copyRiverGround(plan, chunk);
            if (ENABLE_VANILLA_CARVERS) {
                if (DEBUG_CAVES) {
                    UkGeoMod.LOGGER.info(
                        "UKGeo cave debug applying vanilla delegate carvers chunk={} step={} chunkY={}..{} noiseCaveMode={} preserveDelegateNoiseCaves={} ukgeoDeepCavesEnabled={}",
                        chunkPos,
                        carving,
                        chunk.getMinBuildHeight(),
                        chunk.getMaxBuildHeight() - 1,
                        activeCaveMode.name().toLowerCase(Locale.ROOT),
                        PRESERVE_DELEGATE_NOISE_CAVES,
                        ENABLE_DEEP_CARVERS
                    );
                }
                if (level != null && random != null && biomeManager != null) {
                    long vanillaStart = detailed ? System.nanoTime() : 0L;
                    caveDelegate.ifPresent(delegate -> delegate.applyCarvers(level, seed, random, biomeManager, structureManager, chunk, carving));
                    if (detailed) {
                        perf.vanillaCarverNanos.add(Math.max(0L, System.nanoTime() - vanillaStart));
                    }
                }
            } else if (DEBUG_CAVES) {
                UkGeoMod.LOGGER.info("UKGeo cave debug skipped vanilla delegate carvers chunk={} step={}", chunkPos, carving);
            }
            if (activeCaveMode != NoiseCaveMode.OFF && carving == GenerationStep.Carving.AIR) {
                applyNoiseCaves(level, seed, random, chunk, plan, activeCaveMode);
            }
            if (ENABLE_DEEP_CARVERS && carving == GenerationStep.Carving.AIR) {
                long deepStart = detailed ? System.nanoTime() : 0L;
                applyDeepCaves(seed, chunk);
                if (detailed) {
                    perf.deepCaveNanos.add(Math.max(0L, System.nanoTime() - deepStart));
                }
            }
            if (riverGround != null) {
                ChunkTerrainPlanner.restoreRiverGround(plan, chunk, riverGround);
            }
            if (carving == GenerationStep.Carving.AIR) {
                ChunkLifecycleMetrics.VeinScanStats vein2 = stripFloatingCaveVeins(chunk, chunk.getMinBuildHeight(), chunk.getMaxBuildHeight() - 1, detailed, hostRocks(plan));
                if (vein2 != null) {
                    perf.recordVeinScan2(vein2);
                }
                if (plan != null) {
                    // Strip first, then flood last so strip cannot undo surface-connected cave water.
                    boolean preserveAquifers = activeCaveMode == NoiseCaveMode.VANILLA
                        || activeCaveMode == NoiseCaveMode.BOTH;
                    ChunkTerrainPlanner.stripStrayCaveWaterAfterCarving(plan, chunk, perf, preserveAquifers);
                    long enforceStart = detailed ? System.nanoTime() : 0L;
                    ChunkTerrainPlanner.enforceWaterColumns(plan, chunk, level);
                    if (detailed) {
                        perf.carverEnforceWaterNanos.add(Math.max(0L, System.nanoTime() - enforceStart));
                    }
                }
            }
            success = true;
        } finally {
            perf.recordStageEnd(chunkPos, ChunkLifecycleMetrics.Stage.CARVERS, startNanos, System.nanoTime(), success);
        }
    }

    private void applyNoiseCaves(
        WorldGenRegion level,
        long seed,
        RandomState random,
        ChunkAccess chunk,
        ChunkTerrainPlanner.Plan plan,
        NoiseCaveMode mode
    ) {
        switch (mode) {
            case OFF -> {
            }
            case LEGACY -> applyLegacyNoiseCaves(seed, chunk, plan);
            case VANILLA -> applyVanillaNoiseCaves(seed, random, chunk, plan, null);
            case BOTH -> applyBothNoiseCaves(seed, random, chunk, plan);
        }
    }

    /**
     * Diagnostic comparison mode ({@code -Dukgeo.noiseCaveMode=both}):
     * evaluates the legacy cave mask without mutating blocks to record exact overlap metrics
     * against vanilla Caves & Cliffs, then applies authoritative vanilla carving across
     * {@code [-64..319]} without uncontrolled double carving.
     */
    private void applyBothNoiseCaves(
        long seed,
        RandomState random,
        ChunkAccess chunk,
        ChunkTerrainPlanner.Plan plan
    ) {
        java.util.BitSet legacyMask = computeLegacyCaveComparisonMask(seed, chunk, plan);
        int legacyMinY = Math.max(chunk.getMinBuildHeight() + NOISE_CAVE_BOTTOM_MARGIN, NOISE_CAVE_MIN_Y);
        int legacyMaxY = Math.min(chunk.getMaxBuildHeight() - 1, NOISE_CAVE_MAX_Y);
        applyVanillaNoiseCaves(seed, random, chunk, plan, new LegacyComparisonMask(legacyMask, legacyMinY, legacyMaxY));
    }

    private record LegacyComparisonMask(java.util.BitSet mask, int minY, int maxY) {
        boolean isCarved(int localX, int y, int localZ) {
            if (mask == null || y < minY || y > maxY) {
                return false;
            }
            int idx = ((y - minY) << 8) | (localZ << 4) | localX;
            return mask.get(idx);
        }
    }

    private java.util.BitSet computeLegacyCaveComparisonMask(long seed, ChunkAccess chunk, ChunkTerrainPlanner.Plan plan) {
        int minY = Math.max(chunk.getMinBuildHeight() + NOISE_CAVE_BOTTOM_MARGIN, NOISE_CAVE_MIN_Y);
        int maxY = Math.min(chunk.getMaxBuildHeight() - 1, NOISE_CAVE_MAX_Y);
        if (minY > maxY || NOISE_CAVE_MAX_BLOCK_EDITS_PER_CHUNK <= 0) {
            return new java.util.BitSet(0);
        }
        int[] solidTops = noiseCaveSolidTops(chunk, maxY);
        int height = maxY - minY + 1;
        int cellCount = 16 * height * 16;
        int cellXZ = NOISE_CAVE_CELL_SIZE_XZ;
        int cellY = NOISE_CAVE_CELL_SIZE_Y;
        int gridX = 15 / cellXZ + 2;
        int gridZ = 15 / cellXZ + 2;
        int gridY = (height - 1) / cellY + 2;
        double[] densityGrid = new double[gridX * gridY * gridZ];
        long caveSeed = seed ^ 0x4e4f495345554b47L;
        ChunkPos pos = chunk.getPos();
        buildNoiseCaveDensityGrid(caveSeed, pos.getMinBlockX(), pos.getMinBlockZ(), minY, maxY, solidTops, null, densityGrid);

        int[] histogram = new int[NOISE_CAVE_DENSITY_BINS];
        int[] candidateIndices = new int[Math.min(cellCount, 16_384)];
        byte[] candidateBins = new byte[candidateIndices.length];
        int candidateCount = 0;
        int maxGy0 = gridY - 2;
        int maxGx0 = gridX - 2;
        int maxGz0 = gridZ - 2;

        for (int localZ = 0; localZ < 16; localZ++) {
            int gz0 = Math.min(maxGz0, localZ / cellXZ);
            double tz = smoothstep01((localZ - gz0 * cellXZ) / (double) cellXZ);
            int baseZ0 = (gz0 * gridY) * gridX;
            int baseZ1 = ((gz0 + 1) * gridY) * gridX;
            for (int localX = 0; localX < 16; localX++) {
                int colIdx = (localZ << 4) + localX;
                int solidTop = solidTops[colIdx];
                if (solidTop < minY || solidTop < seaLevelY) {
                    continue;
                }
                int gx0 = Math.min(maxGx0, localX / cellXZ);
                double tx = smoothstep01((localX - gx0 * cellXZ) / (double) cellXZ);
                int base00 = baseZ0 + gx0;
                int base10 = baseZ0 + gx0 + 1;
                int base01 = baseZ1 + gx0;
                int base11 = baseZ1 + gx0 + 1;
                int columnMaxY = Math.min(maxY, solidTop - 1);
                for (int y = minY; y <= columnMaxY; y++) {
                    int relY = y - minY;
                    int gy0 = Math.min(maxGy0, relY / cellY);
                    int row0 = gy0 * gridX;
                    int row1 = row0 + gridX;
                    double x00 = lerp(densityGrid[base00 + row0], densityGrid[base10 + row0], tx);
                    double x10 = lerp(densityGrid[base00 + row1], densityGrid[base10 + row1], tx);
                    double x01 = lerp(densityGrid[base01 + row0], densityGrid[base11 + row0], tx);
                    double x11 = lerp(densityGrid[base01 + row1], densityGrid[base11 + row1], tx);
                    int remY = relY - gy0 * cellY;
                    double ty = remY < NOISE_CAVE_TY_LUT.length ? NOISE_CAVE_TY_LUT[remY] : smoothstep01(remY / (double) cellY);
                    double density = lerp(lerp(x00, x10, ty), lerp(x01, x11, ty), tz);
                    if ((solidTop - y) < NOISE_CAVE_MIN_ROOF_THICKNESS && density < 0.38) {
                        continue;
                    }
                    if (density <= 0.0) {
                        continue;
                    }
                    int bin = noiseCaveDensityBin(density);
                    if (candidateCount == candidateIndices.length) {
                        candidateIndices = java.util.Arrays.copyOf(candidateIndices, Math.min(cellCount, candidateIndices.length << 1));
                        candidateBins = java.util.Arrays.copyOf(candidateBins, candidateIndices.length);
                    }
                    int index = (relY << 8) | colIdx;
                    candidateIndices[candidateCount] = index;
                    candidateBins[candidateCount] = (byte) bin;
                    histogram[bin]++;
                    candidateCount++;
                }
            }
        }
        NoiseCaveThreshold threshold = noiseCaveThreshold(histogram, candidateCount, NOISE_CAVE_MAX_BLOCK_EDITS_PER_CHUNK);
        java.util.BitSet out = new java.util.BitSet(cellCount);
        for (int c = 0; c < candidateCount; c++) {
            int bin = candidateBins[c] & 0xff;
            if (!threshold.selects(bin)) {
                continue;
            }
            int index = candidateIndices[c];
            if (bin == threshold.bin() && !selectNoiseCaveThresholdCell(caveSeed, index, threshold.allowedAtThreshold(), threshold.countAtThreshold())) {
                continue;
            }
            out.set(index);
        }
        return out;
    }

    private static final int[] OCEAN_PRELIM_RING_RADII = {12, 24, 36, 48, 64, 80, 96};

    /**
     * World-coordinate-deterministic preliminary surface elevation for {@link VanillaCaveAquifer}.
     *
     * <p>Never consults chunk-local {@link ChunkTerrainPlanner.Plan} or active chunk bounds so every
     * shared 16x12x16 aquifer cell resolves identical fluid metadata regardless of which chunk computes it.
     */
    int aquiferPreliminarySurfaceY(
        RuntimeData runtime,
        VanillaCaveSampler.ChunkCaveScratch scratch,
        int worldX,
        int worldZ
    ) {
        if (runtime == null || runtime.height == null) {
            return seaLevelY;
        }
        long datasetToken = (((long) System.identityHashCode(runtime)) << 32) | (seaLevelY & 0xFFFFFFFFL);
        scratch.ensureWorldSurfToken(datasetToken);
        long key = (((long) worldX) << 32) | (worldZ & 0xFFFFFFFFL);
        int hash = worldX * 0x9E3779B9 ^ (worldZ * 0x85EBCA6B);
        int slot = (hash ^ (hash >>> 16)) & VanillaCaveSampler.ChunkCaveScratch.WORLD_SURF_CACHE_MASK;
        int epoch = scratch.worldSurfEpoch;
        if (scratch.worldSurfEpochs[slot] == epoch && scratch.worldSurfKeys[slot] == key) {
            return scratch.worldSurfVals[slot];
        }

        int resolved;
        int dm = runtime.height.sampleDecimetresOrNodataFast(worldX, worldZ, scratch);
        if (dm == R16HeightTileLayer.NODATA) {
            R16HeightTileLayer.HeightSampleState state = runtime.height.sampleState(worldX, worldZ);
            resolved = state.isRepresentedOcean()
                ? deterministicOceanPrelimY(runtime, scratch, worldX, worldZ, epoch)
                : seaLevelY;
        } else if (dm <= 0) {
            resolved = deterministicOceanPrelimY(runtime, scratch, worldX, worldZ, epoch);
        } else {
            double metres = dm / 10.0;
            double highlandWeight = smoothstep((metres - highlandStartMetres) / (highlandFullMetres - highlandStartMetres));
            double lowlandWeight = 1.0 - Math.clamp(metres / lowlandCeilingMetres, 0.0, 1.0);
            double scale = lerp(heightScale + lowlandExtraScale * lowlandWeight, highlandScale, highlandWeight);
            int surfY = seaLevelY + Math.round((float) (metres * scale));
            if (runtime.vegetationLayer != null && runtime.vegetationLayer.sampleOrDefault(worldX, worldZ, 0) == 10) {
                surfY -= SHALLOW_WATER_DEPTH;
            } else if (runtime.riverStationsEnabled) {
                boolean wetRiver = runtime.riverLayer != null
                    ? runtime.riverLayer.sampleOrDefault(worldX, worldZ, 0) > 0
                    : (runtime.riverDistanceLayer != null && runtime.riverDistanceLayer.sampleOrDefault(worldX, worldZ, 255) == 0);
                if (wetRiver) {
                    int rawWater = riverWaterYRaw(runtime, worldX, worldZ);
                    if (rawWater != RiverStationColumn.WATER_NODATA) {
                        surfY = Math.min(surfY, rawWater - SHALLOW_WATER_DEPTH);
                    } else {
                        surfY -= SHALLOW_WATER_DEPTH;
                    }
                }
            }
            resolved = surfY;
        }

        scratch.worldSurfKeys[slot] = key;
        scratch.worldSurfVals[slot] = resolved;
        scratch.worldSurfEpochs[slot] = epoch;
        return resolved;
    }

    private int deterministicOceanPrelimY(
        RuntimeData runtime,
        VanillaCaveSampler.ChunkCaveScratch scratch,
        int worldX,
        int worldZ,
        int epoch
    ) {
        int qx = (worldX & ~3) + 2;
        int qz = (worldZ & ~3) + 2;
        long qKey = (((long) qx) << 32) | (qz & 0xFFFFFFFFL);
        int qHash = (qx >> 2) * 0x9E3779B9 ^ ((qz >> 2) * 0x85EBCA6B);
        int qSlot = (qHash ^ (qHash >>> 16)) & VanillaCaveSampler.ChunkCaveScratch.OCEAN_FLOOR_CACHE_MASK;
        if (scratch.oceanFloorEpochs[qSlot] == epoch && scratch.oceanFloorKeys[qSlot] == qKey) {
            return scratch.oceanFloorVals[qSlot];
        }

        double foundDist = -1.0;
        DryLandSeedPolicy landPolicy = dryLandSeedPolicy();
        for (int r : OCEAN_PRELIM_RING_RADII) {
            if (r > OCEAN_FLOOR_SLOPE_RADIUS) {
                break;
            }
            int diag = (r * 181) >> 8; // ~ r * 0.70703125
            if (landPolicy.emergesAboveSea(runtime.height.sampleDecimetresOrNodataFast(qx + r, qz, scratch))
                || landPolicy.emergesAboveSea(runtime.height.sampleDecimetresOrNodataFast(qx - r, qz, scratch))
                || landPolicy.emergesAboveSea(runtime.height.sampleDecimetresOrNodataFast(qx, qz + r, scratch))
                || landPolicy.emergesAboveSea(runtime.height.sampleDecimetresOrNodataFast(qx, qz - r, scratch))
                || landPolicy.emergesAboveSea(runtime.height.sampleDecimetresOrNodataFast(qx + diag, qz + diag, scratch))
                || landPolicy.emergesAboveSea(runtime.height.sampleDecimetresOrNodataFast(qx + diag, qz - diag, scratch))
                || landPolicy.emergesAboveSea(runtime.height.sampleDecimetresOrNodataFast(qx - diag, qz + diag, scratch))
                || landPolicy.emergesAboveSea(runtime.height.sampleDecimetresOrNodataFast(qx - diag, qz - diag, scratch))) {
                foundDist = r;
                break;
            }
        }

        double distFraction = foundDist < 0.0
            ? 1.0
            : Math.clamp(foundDist / Math.max(1.0, OCEAN_FLOOR_SLOPE_RADIUS), 0.0, 1.0);
        double slopeWeight = Math.pow(smoothstep(distFraction), Math.max(0.2D, OCEAN_FLOOR_SLOPE_CURVE));
        int approxFloorY = Math.round((float) lerp(seaLevelY - SHALLOW_WATER_DEPTH, oceanDeepFloorY(), slopeWeight));
        // Keep nearshore ocean <= seaLevelY - 14 so all sea-band aquifer cells (cy >= seaLevelY - 17)
        // satisfy nearTop (cy + 12 > surfY + 8) just like vanilla Overworld oceans.
        int prelimY = Math.min(seaLevelY - 14, approxFloorY);

        scratch.oceanFloorKeys[qSlot] = qKey;
        scratch.oceanFloorVals[qSlot] = prelimY;
        scratch.oceanFloorEpochs[qSlot] = epoch;
        return prelimY;
    }

    int fastApproximatePreliminarySurfaceY(
        RuntimeData runtime,
        ChunkTerrainPlanner.Plan plan,
        VanillaCaveSampler.ChunkCaveScratch scratch,
        int chunkMinX,
        int chunkMinZ,
        int worldX,
        int worldZ
    ) {
        return aquiferPreliminarySurfaceY(runtime, scratch, worldX, worldZ);
    }

    private void applyVanillaNoiseCaves(
        long seed,
        RandomState random,
        ChunkAccess chunk,
        ChunkTerrainPlanner.Plan plan,
        LegacyComparisonMask bothComparison
    ) {
        boolean detailed = TileIoMetrics.ENABLED;
        long startNanos = System.nanoTime();
        ChunkPos chunkPos = chunk.getPos();
        int chunkMinX = chunkPos.getMinBlockX();
        int chunkMinZ = chunkPos.getMinBlockZ();

        NoiseGeneratorSettings settings = caveSettings
            .map(Holder::value)
            .orElseGet(VanillaCaveSampler.BuiltInWorldgenLookup::overworldSettings);
        VanillaCaveSampler.SeedBoundCaveRouter router = VanillaCaveSampler.getOrCompileRouter(settings, seed, random);

        int minCaveY = Math.max(chunk.getMinBuildHeight() + 1, router.minCaveY);
        int maxCaveY = Math.min(chunk.getMaxBuildHeight() - 1, router.maxCaveY);
        if (minCaveY > maxCaveY) {
            perf.recordNoiseCaveSample(System.nanoTime() - startNanos);
            return;
        }

        long t0 = detailed ? System.nanoTime() : 0L;
        int[] solidTops = noiseCaveSolidTops(chunk, maxCaveY);
        long t1 = detailed ? System.nanoTime() : 0L;

        VanillaCaveSampler.ChunkCaveScratch scratch = VanillaCaveSampler.threadScratch();
        int[] columnMaxCarveY = scratch.columnMaxCarveY;
        int[] columnDryGuardY = scratch.columnDryGuardY;
        int[] columnOceanFloorGuardY = scratch.columnOceanFloorGuardY;
        int[] columnSurfaceTop = scratch.columnSurfaceTop;
        boolean[] columnSteep = scratch.columnSteep;

        int highestCarveY = minCaveY - 1;
        long eligibleColumns = 0L;
        ChunkTerrainPlanner.ColumnPlan[] planCols = plan != null ? plan.columns() : null;
        int planSeaLevel = plan != null ? plan.seaLevelY() : seaLevelY;

        for (int i = 0; i < 256; i++) {
            int rawSolidTop = solidTops[i];
            ChunkTerrainPlanner.ColumnPlan col = planCols != null ? planCols[i] : null;
            int plannedWater = col != null
                ? ChunkTerrainPlanner.plannedWaterSurfaceY(col, planSeaLevel)
                : Integer.MIN_VALUE;

            int maxColY;
            if (plannedWater != Integer.MIN_VALUE) {
                int floorY = col.terrainTop();
                columnSurfaceTop[i] = floorY;
                // Ocean, river, and lake beds all keep a solid 6-block roof — never open cheese-cave
                // mouths through the waterbed (which produced ring/target patterns on the seabed).
                maxColY = Math.min(maxCaveY, floorY - WATERBED_PROTECTION_DEPTH);
                columnOceanFloorGuardY[i] = Integer.MAX_VALUE;
                columnDryGuardY[i] = Integer.MAX_VALUE;
                columnSteep[i] = false;
            } else {
                int surfTop = col != null ? Math.min(rawSolidTop, col.terrainTop()) : rawSolidTop;
                columnSurfaceTop[i] = surfTop;
                maxColY = Math.min(maxCaveY, surfTop);
                columnDryGuardY[i] = Math.max(planSeaLevel, surfTop - 6);
                columnOceanFloorGuardY[i] = Integer.MAX_VALUE;
                columnSteep[i] = col != null && col.steep();
            }
            columnMaxCarveY[i] = maxColY;
            if (maxColY >= minCaveY) {
                eligibleColumns++;
                if (maxColY > highestCarveY) {
                    highestCarveY = maxColY;
                }
            }
        }

        if (highestCarveY < minCaveY) {
            long caveNanos = System.nanoTime() - startNanos;
            if (detailed) {
                perf.recordNoiseCaveDetails(
                    caveNanos, Math.max(0L, t1 - t0),
                    0L, 0, 0, 0L, 0L, 0L, 0L,
                    0L, 0L, 0L, 0L, 0L, 0L, 0L,
                    0L, 0L, 0L, 0L, null
                );
            } else {
                perf.recordNoiseCaveSample(caveNanos);
            }
            if (bothComparison != null && bothComparison.mask() != null) {
                perf.caveBothLegacyCarved.add(bothComparison.mask().cardinality());
            }
            return;
        }

        int cellWidth = router.cellWidth;
        int cellHeight = router.cellHeight;
        int cellCountX = 16 / cellWidth;
        int cellCountZ = 16 / cellWidth;
        int gridCountX = cellCountX + 1;
        int gridCountZ = cellCountZ + 1;

        RuntimeData runtime = data();
        int[] cornerSurfaceY;
        if (plan != null && plan.caveCornerSurfaceY() != null && gridCountX == 5 && gridCountZ == 5) {
            cornerSurfaceY = plan.caveCornerSurfaceY();
        } else {
            int requiredCorners = gridCountX * gridCountZ;
            if (scratch.cornerSurfaceScratch.length < requiredCorners) {
                scratch.cornerSurfaceScratch = new int[requiredCorners];
            }
            cornerSurfaceY = scratch.cornerSurfaceScratch;
            for (int gz = 0; gz < gridCountZ; gz++) {
                int wz = chunkMinZ + gz * cellWidth;
                for (int gx = 0; gx < gridCountX; gx++) {
                    int wx = chunkMinX + gx * cellWidth;
                    if (runtime != null && runtime.height != null) {
                        cornerSurfaceY[gz * gridCountX + gx] = aquiferPreliminarySurfaceY(runtime, scratch, wx, wz);
                    } else {
                        int lx = Math.min(15, gx * cellWidth);
                        int lz = Math.min(15, gz * cellWidth);
                        cornerSurfaceY[gz * gridCountX + gx] = columnSurfaceTop[(lz << 4) + lx];
                    }
                }
            }
        }

        int minCellY = Math.floorDiv(minCaveY, cellHeight);
        int maxCellY = Math.floorDiv(highestCarveY, cellHeight);
        int activeCellCountY = maxCellY - minCellY + 1;
        int activeGridCountY = activeCellCountY + 1;

        int requiredCornerMax = gridCountX * gridCountZ;
        if (scratch.cornerMaxGridY.length < requiredCornerMax) {
            scratch.cornerMaxGridY = new int[requiredCornerMax];
        }
        int[] cornerMaxGridY = scratch.cornerMaxGridY;
        java.util.Arrays.fill(cornerMaxGridY, 0, requiredCornerMax, -1);
        for (int cx = 0; cx < cellCountX; cx++) {
            int baseLx = cx * cellWidth;
            for (int cz = 0; cz < cellCountZ; cz++) {
                int baseLz = cz * cellWidth;
                int cellMaxColY = Integer.MIN_VALUE;
                for (int dx = 0; dx < cellWidth; dx++) {
                    int lx = baseLx + dx;
                    for (int dz = 0; dz < cellWidth; dz++) {
                        int m = columnMaxCarveY[((baseLz + dz) << 4) + lx];
                        if (m > cellMaxColY) {
                            cellMaxColY = m;
                        }
                    }
                }
                if (cellMaxColY >= minCaveY) {
                    int cellMaxIdxY = Math.min(activeCellCountY - 1, Math.floorDiv(cellMaxColY, cellHeight) - minCellY);
                    int reqGridY = cellMaxIdxY + 1;
                    int i00 = cz * gridCountX + cx;
                    int i10 = cz * gridCountX + (cx + 1);
                    int i01 = (cz + 1) * gridCountX + cx;
                    int i11 = (cz + 1) * gridCountX + (cx + 1);
                    if (reqGridY > cornerMaxGridY[i00]) cornerMaxGridY[i00] = reqGridY;
                    if (reqGridY > cornerMaxGridY[i10]) cornerMaxGridY[i10] = reqGridY;
                    if (reqGridY > cornerMaxGridY[i01]) cornerMaxGridY[i01] = reqGridY;
                    if (reqGridY > cornerMaxGridY[i11]) cornerMaxGridY[i11] = reqGridY;
                }
            }
        }

        int gridNodes = VanillaCaveSampler.sampleChunkCornerGrid(
            router,
            scratch,
            chunkMinX,
            chunkMinZ,
            minCellY,
            activeCellCountY,
            cornerSurfaceY,
            cornerMaxGridY,
            gridCountX,
            gridCountZ
        );
        long t2 = detailed ? System.nanoTime() : 0L;

        VanillaCaveAquifer aquifer = settings.isAquifersEnabled()
            ? new VanillaCaveAquifer(
                router,
                scratch,
                chunkMinX,
                chunkMinZ,
                router.minCaveY,
                router.maxCaveY - router.minCaveY + 1,
                seaLevelY,
                (wx, wz) -> aquiferPreliminarySurfaceY(runtime, scratch, wx, wz)
            )
            : null;

        LevelChunkSection[] allSections = chunk.getSections();
        int minSectionY = chunk.getMinSection();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockState airState = Blocks.AIR.defaultBlockState();
        BlockState waterState = Blocks.WATER.defaultBlockState();
        BlockState lavaState = Blocks.LAVA.defaultBlockState();

        double[] grid = scratch.cornerGrid;
        int numSlots = router.interpolatedFunctions.length;
        int colStride = activeGridCountY * numSlots;
        int gxStride = gridCountZ * colStride;
        double invCellW = 1.0 / cellWidth;
        double invCellH = 1.0 / cellHeight;

        long totalCells = 0L;
        long skippedSolidCells = 0L;
        long interpolatedPositions = 0L;
        long candidateNegatives = 0L;
        long blocksWritten = 0L;
        long carvedAir = 0L;
        long carvedWater = 0L;
        long carvedLava = 0L;
        long aquiferDecisions = 0L;
        long aquiferBarrierSeals = 0L;
        long aquiferFluidTicks = 0L;
        long bothOverlap = 0L;

        for (int cx = 0; cx < cellCountX; cx++) {
            int baseLocalX = cx * cellWidth;
            for (int cz = 0; cz < cellCountZ; cz++) {
                int baseLocalZ = cz * cellWidth;

                int cellMaxColY = minCaveY - 1;
                for (int dz = 0; dz < cellWidth; dz++) {
                    int row = (baseLocalZ + dz) << 4;
                    for (int dx = 0; dx < cellWidth; dx++) {
                        int cy = columnMaxCarveY[row + baseLocalX + dx];
                        if (cy > cellMaxColY) {
                            cellMaxColY = cy;
                        }
                    }
                }
                if (cellMaxColY < minCaveY) {
                    continue;
                }
                int cellMaxIdxY = Math.min(
                    activeCellCountY - 1,
                    Math.floorDiv(Math.min(maxCaveY, cellMaxColY), cellHeight) - minCellY
                );

                int c00Col = cx * gxStride + cz * colStride;
                int c01Col = cx * gxStride + (cz + 1) * colStride;
                int c10Col = (cx + 1) * gxStride + cz * colStride;
                int c11Col = (cx + 1) * gxStride + (cz + 1) * colStride;

                for (int cyLocal = 0; cyLocal <= cellMaxIdxY; cyLocal++) {
                    totalCells++;
                    int yOff0 = cyLocal * numSlots;
                    int yOff1 = (cyLocal + 1) * numSlots;

                    int i000 = c00Col + yOff0;
                    int i100 = c00Col + yOff1;
                    int i001 = c01Col + yOff0;
                    int i101 = c01Col + yOff1;
                    int i010 = c10Col + yOff0;
                    int i110 = c10Col + yOff1;
                    int i011 = c11Col + yOff0;
                    int i111 = c11Col + yOff1;

                    boolean noodleCanCarve = true;
                    double m000 = grid[i000], m100 = grid[i100], m001 = grid[i001], m101 = grid[i101];
                    double m010 = grid[i010], m110 = grid[i110], m011 = grid[i011], m111 = grid[i111];

                    if (router.standardOverworld5Slot) {
                        boolean mainCanCarve = (m000 <= 0.0 || m100 <= 0.0 || m001 <= 0.0 || m101 <= 0.0
                            || m010 <= 0.0 || m110 <= 0.0 || m011 <= 0.0 || m111 <= 0.0);
                        noodleCanCarve = VanillaCaveSampler.canNoodleCarveCell(
                            grid, i000, i100, i001, i101, i010, i110, i011, i111
                        );
                        if (!mainCanCarve && !noodleCanCarve) {
                            skippedSolidCells++;
                            continue;
                        }
                    }

                    int cellBaseY = (minCellY + cyLocal) * cellHeight;
                    for (int dy = 0; dy < cellHeight; dy++) {
                        int blockY = cellBaseY + dy;
                        if (blockY < minCaveY) {
                            continue;
                        }
                        if (blockY > maxCaveY) {
                            break;
                        }

                        LevelChunkSection section = allSections[(blockY >> 4) - minSectionY];
                        if (section.hasOnlyAir()) {
                            continue;
                        }
                        int inSecY = blockY & 15;
                        double fy = dy * invCellH;

                        if (router.standardOverworld5Slot && !noodleCanCarve) {
                            double mx00 = Mth.lerp(fy, m000, m100);
                            double mx10 = Mth.lerp(fy, m010, m110);
                            double mx01 = Mth.lerp(fy, m001, m101);
                            double mx11 = Mth.lerp(fy, m011, m111);

                            for (int dx = 0; dx < cellWidth; dx++) {
                                double fx = dx * invCellW;
                                double mz0 = Mth.lerp(fx, mx00, mx10);
                                double mz1 = Mth.lerp(fx, mx01, mx11);
                                int localX = baseLocalX + dx;
                                int worldX = chunkMinX + localX;

                                for (int dz = 0; dz < cellWidth; dz++) {
                                    int localZ = baseLocalZ + dz;
                                    int colIdx = (localZ << 4) + localX;
                                    if (blockY > columnMaxCarveY[colIdx]) {
                                        continue;
                                    }
                                    interpolatedPositions++;
                                    double rawMain = Mth.lerp(dz * invCellW, mz0, mz1);
                                    if (rawMain > 0.0) {
                                        continue;
                                    }
                                    double finalDensity = VanillaCaveSampler.postProcessSqueeze(rawMain);
                                    if (finalDensity > 0.0) {
                                        continue;
                                    }
                                    candidateNegatives++;
                                    if (!isNoiseCarverReplaceable(section.getBlockState(localX, inSecY, localZ))) {
                                        continue;
                                    }

                                    int worldZ = chunkMinZ + localZ;
                                    BlockState targetState;
                                    boolean scheduleFluid = false;
                                    if (blockY > columnDryGuardY[colIdx]) {
                                        targetState = airState;
                                    } else if (aquifer != null) {
                                        aquiferDecisions++;
                                        targetState = aquifer.computeSubstance(worldX, blockY, worldZ, finalDensity);
                                        if (targetState == null) {
                                            if (aquifer.wasSealedByBarrier()) {
                                                aquiferBarrierSeals++;
                                            }
                                            continue;
                                        }
                                        if (!ENABLE_NOISE_CAVE_LAVA && targetState == lavaState) {
                                            targetState = airState;
                                        } else {
                                            scheduleFluid = aquifer.shouldScheduleFluidUpdate()
                                                && (targetState == waterState || targetState == lavaState);
                                        }
                                    } else {
                                        targetState = blockY < Math.min(-54, seaLevelY) && ENABLE_NOISE_CAVE_LAVA
                                            ? lavaState
                                            : airState;
                                    }

                                    if (blockY > columnOceanFloorGuardY[colIdx] && targetState != waterState) {
                                        continue;
                                    }
                                    if (blockY >= columnSurfaceTop[colIdx]) {
                                        chunk.setBlockState(cursor.set(localX, blockY, localZ), targetState, false);
                                    } else {
                                        section.setBlockState(localX, inSecY, localZ, targetState, false);
                                    }
                                    if (scheduleFluid) {
                                        chunk.markPosForPostprocessing(cursor.set(localX, blockY, localZ));
                                        aquiferFluidTicks++;
                                    }
                                    blocksWritten++;
                                    if (targetState == waterState) {
                                        carvedWater++;
                                    } else if (targetState == lavaState) {
                                        carvedLava++;
                                    } else {
                                        carvedAir++;
                                    }
                                    if (bothComparison != null && bothComparison.isCarved(localX, blockY, localZ)) {
                                        bothOverlap++;
                                    }
                                }
                            }
                        } else if (router.standardOverworld5Slot) {
                            // Main density first; noodle slots are evaluated lazily only when main > 0
                            // (Math.min(main, noodle) == main whenever main <= 0 — bit-exact short-circuit).
                            double mx00 = Mth.lerp(fy, m000, m100);
                            double mx10 = Mth.lerp(fy, m010, m110);
                            double mx01 = Mth.lerp(fy, m001, m101);
                            double mx11 = Mth.lerp(fy, m011, m111);

                            boolean noodleYReady = false;
                            double tx00 = 0, tx10 = 0, tx01 = 0, tx11 = 0;
                            double thx00 = 0, thx10 = 0, thx01 = 0, thx11 = 0;
                            double rax00 = 0, rax10 = 0, rax01 = 0, rax11 = 0;
                            double rbx00 = 0, rbx10 = 0, rbx01 = 0, rbx11 = 0;

                            for (int dx = 0; dx < cellWidth; dx++) {
                                double fx = dx * invCellW;
                                double mz0 = Mth.lerp(fx, mx00, mx10);
                                double mz1 = Mth.lerp(fx, mx01, mx11);

                                boolean noodleXReady = false;
                                double tz0 = 0, tz1 = 0, thz0 = 0, thz1 = 0;
                                double raz0 = 0, raz1 = 0, rbz0 = 0, rbz1 = 0;

                                int localX = baseLocalX + dx;
                                int worldX = chunkMinX + localX;

                                for (int dz = 0; dz < cellWidth; dz++) {
                                    int localZ = baseLocalZ + dz;
                                    int colIdx = (localZ << 4) + localX;
                                    if (blockY > columnMaxCarveY[colIdx]) {
                                        continue;
                                    }
                                    interpolatedPositions++;
                                    double fz = dz * invCellW;
                                    double mainVal = VanillaCaveSampler.postProcessSqueeze(Mth.lerp(fz, mz0, mz1));

                                    double finalDensity;
                                    boolean steepSuppressNoodle = columnSteep[colIdx] && blockY > columnSurfaceTop[colIdx] - 3;
                                    if (mainVal <= 0.0 || steepSuppressNoodle) {
                                        // main already carves, or cliff pinhole suppression ignores noodle
                                        finalDensity = mainVal;
                                    } else {
                                        if (!noodleYReady) {
                                            tx00 = Mth.lerp(fy, grid[i000 + 1], grid[i100 + 1]);
                                            tx10 = Mth.lerp(fy, grid[i010 + 1], grid[i110 + 1]);
                                            tx01 = Mth.lerp(fy, grid[i001 + 1], grid[i101 + 1]);
                                            tx11 = Mth.lerp(fy, grid[i011 + 1], grid[i111 + 1]);
                                            thx00 = Mth.lerp(fy, grid[i000 + 2], grid[i100 + 2]);
                                            thx10 = Mth.lerp(fy, grid[i010 + 2], grid[i110 + 2]);
                                            thx01 = Mth.lerp(fy, grid[i001 + 2], grid[i101 + 2]);
                                            thx11 = Mth.lerp(fy, grid[i011 + 2], grid[i111 + 2]);
                                            rax00 = Mth.lerp(fy, grid[i000 + 3], grid[i100 + 3]);
                                            rax10 = Mth.lerp(fy, grid[i010 + 3], grid[i110 + 3]);
                                            rax01 = Mth.lerp(fy, grid[i001 + 3], grid[i101 + 3]);
                                            rax11 = Mth.lerp(fy, grid[i011 + 3], grid[i111 + 3]);
                                            rbx00 = Mth.lerp(fy, grid[i000 + 4], grid[i100 + 4]);
                                            rbx10 = Mth.lerp(fy, grid[i010 + 4], grid[i110 + 4]);
                                            rbx01 = Mth.lerp(fy, grid[i001 + 4], grid[i101 + 4]);
                                            rbx11 = Mth.lerp(fy, grid[i011 + 4], grid[i111 + 4]);
                                            noodleYReady = true;
                                        }
                                        if (!noodleXReady) {
                                            tz0 = Mth.lerp(fx, tx00, tx10);
                                            tz1 = Mth.lerp(fx, tx01, tx11);
                                            thz0 = Mth.lerp(fx, thx00, thx10);
                                            thz1 = Mth.lerp(fx, thx01, thx11);
                                            raz0 = Mth.lerp(fx, rax00, rax10);
                                            raz1 = Mth.lerp(fx, rax01, rax11);
                                            rbz0 = Mth.lerp(fx, rbx00, rbx10);
                                            rbz1 = Mth.lerp(fx, rbx01, rbx11);
                                            noodleXReady = true;
                                        }
                                        double toggle = Mth.lerp(fz, tz0, tz1);
                                        double noodleVal;
                                        if (toggle >= -1000000.0 && toggle < 0.0) {
                                            noodleVal = 64.0;
                                        } else {
                                            double thick = Mth.lerp(fz, thz0, thz1);
                                            double ra = Math.abs(Mth.lerp(fz, raz0, raz1));
                                            double rb = Math.abs(Mth.lerp(fz, rbz0, rbz1));
                                            noodleVal = thick + 1.5 * Math.max(ra, rb);
                                        }
                                        finalDensity = Math.min(mainVal, noodleVal);
                                    }
                                    if (finalDensity > 0.0) {
                                        continue;
                                    }
                                    candidateNegatives++;
                                    if (!isNoiseCarverReplaceable(section.getBlockState(localX, inSecY, localZ))) {
                                        continue;
                                    }

                                    int worldZ = chunkMinZ + localZ;
                                    BlockState targetState;
                                    boolean scheduleFluid = false;
                                    if (blockY > columnDryGuardY[colIdx]) {
                                        targetState = airState;
                                    } else if (aquifer != null) {
                                        aquiferDecisions++;
                                        targetState = aquifer.computeSubstance(worldX, blockY, worldZ, finalDensity);
                                        if (targetState == null) {
                                            if (aquifer.wasSealedByBarrier()) {
                                                aquiferBarrierSeals++;
                                            }
                                            continue;
                                        }
                                        if (!ENABLE_NOISE_CAVE_LAVA && targetState == lavaState) {
                                            targetState = airState;
                                        } else {
                                            scheduleFluid = aquifer.shouldScheduleFluidUpdate()
                                                && (targetState == waterState || targetState == lavaState);
                                        }
                                    } else {
                                        targetState = blockY < Math.min(-54, seaLevelY) && ENABLE_NOISE_CAVE_LAVA
                                            ? lavaState
                                            : airState;
                                    }

                                    if (blockY > columnOceanFloorGuardY[colIdx] && targetState != waterState) {
                                        continue;
                                    }
                                    if (blockY >= columnSurfaceTop[colIdx]) {
                                        chunk.setBlockState(cursor.set(localX, blockY, localZ), targetState, false);
                                    } else {
                                        section.setBlockState(localX, inSecY, localZ, targetState, false);
                                    }
                                    if (scheduleFluid) {
                                        chunk.markPosForPostprocessing(cursor.set(localX, blockY, localZ));
                                        aquiferFluidTicks++;
                                    }
                                    blocksWritten++;
                                    if (targetState == waterState) {
                                        carvedWater++;
                                    } else if (targetState == lavaState) {
                                        carvedLava++;
                                    } else {
                                        carvedAir++;
                                    }
                                    if (bothComparison != null && bothComparison.isCarved(localX, blockY, localZ)) {
                                        bothOverlap++;
                                    }
                                }
                            }
                        } else {
                            for (int dx = 0; dx < cellWidth; dx++) {
                                double fx = dx * invCellW;
                                int localX = baseLocalX + dx;
                                int worldX = chunkMinX + localX;
                                for (int dz = 0; dz < cellWidth; dz++) {
                                    int localZ = baseLocalZ + dz;
                                    int colIdx = (localZ << 4) + localX;
                                    if (blockY > columnMaxCarveY[colIdx]) {
                                        continue;
                                    }
                                    interpolatedPositions++;
                                    double fz = dz * invCellW;
                                    for (int s = 0; s < numSlots; s++) {
                                        scratch.interpolatedValues[s] = VanillaCaveSampler.trilinearYxz(
                                            fy, fx, fz,
                                            grid[i000 + s], grid[i100 + s],
                                            grid[i010 + s], grid[i110 + s],
                                            grid[i001 + s], grid[i101 + s],
                                            grid[i011 + s], grid[i111 + s]
                                        );
                                    }
                                    int worldZ = chunkMinZ + localZ;
                                    scratch.beginBlockEval(worldX, blockY, worldZ);
                                    double finalDensity = router.compiledFinalDensity.compute(scratch);
                                    if (finalDensity > 0.0) {
                                        continue;
                                    }
                                    candidateNegatives++;
                                    if (!isNoiseCarverReplaceable(section.getBlockState(localX, inSecY, localZ))) {
                                        continue;
                                    }

                                    BlockState targetState;
                                    boolean scheduleFluid = false;
                                    if (blockY > columnDryGuardY[colIdx]) {
                                        targetState = airState;
                                    } else if (aquifer != null) {
                                        aquiferDecisions++;
                                        targetState = aquifer.computeSubstance(worldX, blockY, worldZ, finalDensity);
                                        if (targetState == null) {
                                            if (aquifer.wasSealedByBarrier()) {
                                                aquiferBarrierSeals++;
                                            }
                                            continue;
                                        }
                                        if (!ENABLE_NOISE_CAVE_LAVA && targetState == lavaState) {
                                            targetState = airState;
                                        } else {
                                            scheduleFluid = aquifer.shouldScheduleFluidUpdate()
                                                && (targetState == waterState || targetState == lavaState);
                                        }
                                    } else {
                                        targetState = blockY < Math.min(-54, seaLevelY) && ENABLE_NOISE_CAVE_LAVA
                                            ? lavaState
                                            : airState;
                                    }

                                    if (blockY > columnOceanFloorGuardY[colIdx] && targetState != waterState) {
                                        continue;
                                    }
                                    if (blockY >= columnSurfaceTop[colIdx]) {
                                        chunk.setBlockState(cursor.set(localX, blockY, localZ), targetState, false);
                                    } else {
                                        section.setBlockState(localX, inSecY, localZ, targetState, false);
                                    }
                                    if (scheduleFluid) {
                                        chunk.markPosForPostprocessing(cursor.set(localX, blockY, localZ));
                                        aquiferFluidTicks++;
                                    }
                                    blocksWritten++;
                                    if (targetState == waterState) {
                                        carvedWater++;
                                    } else if (targetState == lavaState) {
                                        carvedLava++;
                                    } else {
                                        carvedAir++;
                                    }
                                    if (bothComparison != null && bothComparison.isCarved(localX, blockY, localZ)) {
                                        bothOverlap++;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        scratch.clearHeightTileRefs();
        long tEnd = System.nanoTime();
        long caveNanos = tEnd - startNanos;
        if (detailed) {
            perf.recordNoiseCaveDetails(
                caveNanos,
                Math.max(0L, t1 - t0),
                Math.max(0L, t2 - t1),
                gridNodes,
                gridNodes * numSlots,
                Math.max(0L, tEnd - t2),
                interpolatedPositions,
                eligibleColumns,
                candidateNegatives,
                0L,
                0L,
                blocksWritten,
                blocksWritten,
                0L,
                0L,
                0L,
                0L,
                aquiferBarrierSeals,
                0L,
                blocksWritten,
                null
            );
        } else {
            perf.recordNoiseCaveSample(caveNanos);
        }
        perf.recordCaveFluidAndCellStats(
            totalCells,
            skippedSolidCells,
            carvedAir,
            carvedWater,
            carvedLava,
            aquiferDecisions,
            aquiferBarrierSeals,
            aquiferFluidTicks
        );
        if (bothComparison != null && bothComparison.mask() != null) {
            perf.caveBothLegacyCarved.add(bothComparison.mask().cardinality());
            perf.caveBothVanillaCarved.add(blocksWritten);
            perf.caveBothOverlap.add(bothOverlap);
        }
        logTiming("applyVanillaNoiseCaves", chunkPos, startNanos);
    }

    private void applyLegacyNoiseCaves(long seed, ChunkAccess chunk, ChunkTerrainPlanner.Plan plan) {
        int minY = Math.max(chunk.getMinBuildHeight() + NOISE_CAVE_BOTTOM_MARGIN, NOISE_CAVE_MIN_Y);
        int maxY = Math.min(chunk.getMaxBuildHeight() - 1, NOISE_CAVE_MAX_Y);
        if (minY > maxY || NOISE_CAVE_MAX_BLOCK_EDITS_PER_CHUNK <= 0) {
            return;
        }
        boolean detailed = TileIoMetrics.ENABLED;
        long startNanos = System.nanoTime();
        ChunkPos chunkPos = chunk.getPos();
        int chunkMinX = chunkPos.getMinBlockX();
        int chunkMinZ = chunkPos.getMinBlockZ();
        long t0 = detailed ? System.nanoTime() : 0L;
        int[] solidTops = noiseCaveSolidTops(chunk, maxY);
        long t1 = detailed ? System.nanoTime() : 0L;
        int eligibleColumnCount = 0;
        for (int i = 0; i < 256; i++) {
            int st = solidTops[i];
            if (st >= minY && st >= seaLevelY) {
                eligibleColumnCount++;
            }
        }
        if (eligibleColumnCount == 0) {
            long tEarly = detailed ? System.nanoTime() : 0L;
            ChunkLifecycleMetrics.VeinScanStats vein1 = stripFloatingCaveVeins(chunk, minY, maxY, detailed, hostRocks(plan));
            long caveNanos = System.nanoTime() - startNanos;
            if (detailed) {
                perf.recordNoiseCaveDetails(
                    caveNanos,
                    Math.max(0L, t1 - t0),
                    0L, 0, 0,
                    Math.max(0L, tEarly - t1),
                    0L, 0L, 0,
                    0L, 0L, 0L, 0L,
                    0L, 0L, 0,
                    0L, 0,
                    0L, 0L,
                    vein1
                );
            } else {
                perf.recordNoiseCaveSample(caveNanos);
            }
            logTiming("applyNoiseCaves", chunkPos, startNanos);
            return;
        }
        int height = maxY - minY + 1;
        int cellCount = 16 * height * 16;
        int maxRecordedEdits = Math.min(cellCount, Math.max(0, NOISE_CAVE_MAX_BLOCK_EDITS_PER_CHUNK) + Math.max(0, NOISE_CAVE_MAX_SMOOTHING_EDITS_PER_CHUNK));
        int cellXZ = NOISE_CAVE_CELL_SIZE_XZ;
        int cellY = NOISE_CAVE_CELL_SIZE_Y;
        int gridX = 15 / cellXZ + 2;
        int gridZ = 15 / cellXZ + 2;
        int gridY = (height - 1) / cellY + 2;
        int gridLen = gridX * gridY * gridZ;

        NoiseCaveScratch pooledScratch = NoiseCaveScratch.acquire();
        NoiseCaveScratch scratch = pooledScratch != null ? pooledScratch : new NoiseCaveScratch(false);
        try {
            scratch.prepare(cellCount, maxRecordedEdits, gridLen);
            byte[] caveTypes = scratch.caveTypes;
            int[] histogram = scratch.histogram;
            int[] gridStats = detailed ? scratch.gridStats : null;
            if (gridStats != null) {
                gridStats[0] = 0;
                gridStats[1] = 0;
            }
            long caveSeed = seed ^ 0x4e4f495345554b47L;
            double[] densityGrid = scratch.densityGrid;
            buildNoiseCaveDensityGrid(caveSeed, chunkMinX, chunkMinZ, minY, maxY, solidTops, gridStats, densityGrid);
            long t2 = detailed ? System.nanoTime() : 0L;
            BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
            int edits = 0;
            int smoothingEdits = 0;
            int airCount = 0;
            int waterCount = 0;
            int lavaCount = 0;

            int maxGy0 = gridY - 2;
            int maxGx0 = gridX - 2;
            int maxGz0 = gridZ - 2;
            int[] candidateIndices = scratch.candidateIndices;
            byte[] candidateBins = scratch.candidateBins;

            int candidateCount = 0;
            long interpPositions = 0L;
            long eligibleColumns = 0L;
            for (int localZ = 0; localZ < 16; localZ++) {
                int gz0 = Math.min(maxGz0, localZ / cellXZ);
                int gz1 = gz0 + 1;
                double tz = smoothstep01((localZ - gz0 * cellXZ) / (double) cellXZ);
                int baseZ0 = (gz0 * gridY) * gridX;
                int baseZ1 = (gz1 * gridY) * gridX;
                for (int localX = 0; localX < 16; localX++) {
                    int colIdx = localZ * 16 + localX;
                    int solidTop = solidTops[colIdx];
                    // Skip open-ocean / submerged columns so cheese caves cannot swiss-cheese coastal cliffs.
                    if (solidTop < minY || solidTop < seaLevelY) {
                        continue;
                    }
                    eligibleColumns++;
                    int gx0 = Math.min(maxGx0, localX / cellXZ);
                    int gx1 = gx0 + 1;
                    double tx = smoothstep01((localX - gx0 * cellXZ) / (double) cellXZ);
                    int base00 = baseZ0 + gx0;
                    int base10 = baseZ0 + gx1;
                    int base01 = baseZ1 + gx0;
                    int base11 = baseZ1 + gx1;
                    int lastGy0 = -1;
                    double x00 = 0.0;
                    double x10 = 0.0;
                    double x01 = 0.0;
                    double x11 = 0.0;
                    int columnMaxY = Math.min(maxY, solidTop - 1);
                    for (int y = minY; y <= columnMaxY; y++) {
                        interpPositions++;
                        int relY = y - minY;
                        int gy0 = Math.min(maxGy0, relY / cellY);
                        if (gy0 != lastGy0) {
                            lastGy0 = gy0;
                            int row0 = gy0 * gridX;
                            int row1 = row0 + gridX;
                            x00 = lerp(densityGrid[base00 + row0], densityGrid[base10 + row0], tx);
                            x10 = lerp(densityGrid[base00 + row1], densityGrid[base10 + row1], tx);
                            x01 = lerp(densityGrid[base01 + row0], densityGrid[base11 + row0], tx);
                            x11 = lerp(densityGrid[base01 + row1], densityGrid[base11 + row1], tx);
                        }
                        int remY = relY - gy0 * cellY;
                        double ty = remY < NOISE_CAVE_TY_LUT.length
                            ? NOISE_CAVE_TY_LUT[remY]
                            : smoothstep01(remY / (double) cellY);
                        double y0v = lerp(x00, x10, ty);
                        double y1v = lerp(x01, x11, ty);
                        double density = lerp(y0v, y1v, tz);
                        int depthBelowSurface = solidTop - y;
                        if (depthBelowSurface < NOISE_CAVE_MIN_ROOF_THICKNESS && density < 0.38) {
                            continue;
                        }
                        if (density <= 0.0) {
                            continue;
                        }
                        int bin = noiseCaveDensityBin(density);
                        int index = (relY << 8) | colIdx;
                        if (candidateCount == candidateIndices.length) {
                            int newCap = Math.min(cellCount, candidateIndices.length << 1);
                            candidateIndices = java.util.Arrays.copyOf(candidateIndices, newCap);
                            candidateBins = java.util.Arrays.copyOf(candidateBins, newCap);
                            if (newCap <= NoiseCaveScratch.MAX_RETAINED_CELLS) {
                                scratch.candidateIndices = candidateIndices;
                                scratch.candidateBins = candidateBins;
                            }
                        }
                        candidateIndices[candidateCount] = index;
                        candidateBins[candidateCount] = (byte) bin;
                        histogram[bin]++;
                        candidateCount++;
                    }
                }
            }
            long t3 = detailed ? System.nanoTime() : 0L;

            NoiseCaveThreshold threshold = noiseCaveThreshold(histogram, candidateCount, NOISE_CAVE_MAX_BLOCK_EDITS_PER_CHUNK);
            long t4 = detailed ? System.nanoTime() : 0L;
            int[] carvedIndices = scratch.carvedIndices;
            int carvedCount = 0;
            long selectedCells = 0L;
            int minSecIdx = chunk.getSectionIndex(minY);
            int maxSecIdx = chunk.getSectionIndex(maxY);
            LevelChunkSection[] caveSections = new LevelChunkSection[maxSecIdx - minSecIdx + 1];
            for (int s = 0; s < caveSections.length; s++) {
                caveSections[s] = chunk.getSection(minSecIdx + s);
            }
            double[] regionalAquifer = scratch.regionalAquifer;
            for (int c = 0; c < candidateCount; c++) {
                int bin = candidateBins[c] & 0xff;
                if (!threshold.selects(bin)) {
                    continue;
                }
                int index = candidateIndices[c];
                if (bin == threshold.bin() && !selectNoiseCaveThresholdCell(caveSeed, index, threshold.allowedAtThreshold(), threshold.countAtThreshold())) {
                    continue;
                }
                selectedCells++;
                int relY = index >>> 8;
                int colIdx = index & 255;
                int localZ = colIdx >>> 4;
                int localX = colIdx & 15;
                int y = minY + relY;
                BlockState existing = caveSections[chunk.getSectionIndex(y) - minSecIdx].getBlockState(localX, y & 15, localZ);
                if (!isNoiseCarverReplaceable(existing)) {
                    continue;
                }
                int worldX = chunkMinX + localX;
                int worldZ = chunkMinZ + localZ;
                caveTypes[index] = plannedNoiseCaveFluid(
                    caveSeed, worldX, y, worldZ, minY, maxY,
                    NOISE_CAVE_LAVA_LEVEL, NOISE_CAVE_AQUIFER_MAX_Y, ENABLE_NOISE_CAVE_LAVA,
                    regionalAquifer, colIdx
                );
                if (carvedCount < carvedIndices.length) {
                    carvedIndices[carvedCount++] = index;
                }
                edits++;
            }
            long t5 = detailed ? System.nanoTime() : 0L;
            long recordedBeforeSmoothing = carvedCount;

            int[] smoothVisitOut = detailed ? scratch.smoothVisitOut : null;
            if (smoothVisitOut != null) {
                smoothVisitOut[0] = 0;
            }
            int afterSmoothingCount = smoothNoiseCaveMask(
                caveSeed, chunk, caveTypes, carvedIndices, carvedCount,
                minY, maxY, height, solidTops, chunkMinX, chunkMinZ,
                smoothVisitOut, scratch.queued, scratch.smoothCarve, regionalAquifer
            );
            smoothingEdits = afterSmoothingCount - carvedCount;
            carvedCount = afterSmoothingCount;
            edits += smoothingEdits;
            long t6 = detailed ? System.nanoTime() : 0L;
            // Caves carved under planned river/lake/sea water flood like vanilla instead of staying dry.
            if (plan != null) {
                for (int i = 0; i < carvedCount; i++) {
                    int index = carvedIndices[i];
                    int relY = index >>> 8;
                    int column = index & 255;
                    int plannedSurface = ChunkTerrainPlanner.plannedWaterSurfaceY(plan.columns()[column], plan.seaLevelY());
                    if (plannedSurface != Integer.MIN_VALUE && minY + relY <= plannedSurface) {
                        caveTypes[index] = CAVE_TYPE_FLOOD;
                    }
                }
            }
            long t7 = detailed ? System.nanoTime() : 0L;
            int aquiferDemoteEdits = demoteExposedAquifers(caveTypes, carvedIndices, carvedCount, minY, height);
            long t8 = detailed ? System.nanoTime() : 0L;

            LevelChunkSection[] allSections = chunk.getSections();
            for (int i = 0; i < carvedCount; i++) {
                int index = carvedIndices[i];
                int relY = index >>> 8;
                int localZ = (index >>> 4) & 15;
                int localX = index & 15;
                int y = minY + relY;
                byte type = caveTypes[index];
                if (type == CAVE_TYPE_SOLID) {
                    continue;
                }
                cursor.set(localX, y, localZ);
                if (type == CAVE_TYPE_FLOOD) {
                    chunk.setBlockState(cursor, Blocks.WATER.defaultBlockState(), false);
                    waterCount++;
                } else if (type == CAVE_TYPE_WATER) {
                    boolean exposed = hasDryCaveNeighbor(caveTypes, localX, y, localZ, minY, height)
                        || hasExistingDryAirNeighbor(chunk, allSections, localX, y, localZ);
                    if (exposed) {
                        chunk.setBlockState(cursor, Blocks.AIR.defaultBlockState(), false);
                        airCount++;
                    } else {
                        chunk.setBlockState(cursor, Blocks.WATER.defaultBlockState(), false);
                        waterCount++;
                    }
                } else if (type == CAVE_TYPE_LAVA) {
                    boolean touchesWater = hasWaterNeighbor(caveTypes, localX, y, localZ, minY, height)
                        || hasExistingWaterNeighbor(chunk, allSections, localX, y, localZ);
                    if (touchesWater) {
                        chunk.setBlockState(cursor, Blocks.AIR.defaultBlockState(), false);
                        airCount++;
                        continue;
                    }
                    chunk.setBlockState(cursor, Blocks.LAVA.defaultBlockState(), false);
                    lavaCount++;
                } else {
                    chunk.setBlockState(cursor, Blocks.AIR.defaultBlockState(), false);
                    airCount++;
                }
            }
            long t9 = detailed ? System.nanoTime() : 0L;
            ChunkLifecycleMetrics.VeinScanStats vein1 = stripFloatingCaveVeins(chunk, minY, maxY, detailed, hostRocks(plan));
        if (DEBUG_CAVES) {
            UkGeoMod.LOGGER.info(
                "UKGeo cave debug applied demoted fast smoothed 3D noise caves chunk={} range={}..{} edits={} smoothingEdits={} aquiferDemoteEdits={} candidates={} thresholdBin={} thresholdKeep={}/{} budget={} air={} water={} lava={} bottom={} cellXZ={} cellY={} aquiferMax={} cheeseThreshold={} spaghettiThickness={} noodleThickness={}",
                chunkPos,
                minY,
                maxY,
                edits,
                smoothingEdits,
                aquiferDemoteEdits,
                candidateCount,
                threshold.bin(),
                threshold.allowedAtThreshold(),
                threshold.countAtThreshold(),
                NOISE_CAVE_MAX_BLOCK_EDITS_PER_CHUNK,
                airCount,
                waterCount,
                lavaCount,
                chunk.getMinBuildHeight(),
                NOISE_CAVE_CELL_SIZE_XZ,
                NOISE_CAVE_CELL_SIZE_Y,
                NOISE_CAVE_AQUIFER_MAX_Y,
                NOISE_CAVE_CHEESE_THRESHOLD,
                NOISE_CAVE_SPAGHETTI_THICKNESS,
                NOISE_CAVE_NOODLE_THICKNESS
            );
        }
            long caveNanos = System.nanoTime() - startNanos;
            if (detailed) {
                perf.recordNoiseCaveDetails(
                    caveNanos,
                    Math.max(0L, t1 - t0),
                    Math.max(0L, t2 - t1),
                    gridStats[0],
                    gridStats[1],
                    Math.max(0L, t3 - t2),
                    interpPositions,
                    eligibleColumns,
                    candidateCount,
                    Math.max(0L, t4 - t3),
                    Math.max(0L, t5 - t4),
                    selectedCells,
                    recordedBeforeSmoothing,
                    Math.max(0L, t6 - t5),
                    smoothVisitOut[0],
                    smoothingEdits,
                    Math.max(0L, t8 - t7),
                    aquiferDemoteEdits,
                    Math.max(0L, t9 - t8),
                    (long) airCount + waterCount + lavaCount,
                    vein1
                );
                perf.recordCaveFluidAndCellStats(
                    gridLen,
                    0L,
                    airCount,
                    waterCount,
                    lavaCount,
                    candidateCount,
                    0L,
                    0L
                );
            } else {
                perf.recordNoiseCaveSample(caveNanos);
            }
            logTiming("applyNoiseCaves", chunkPos, startNanos);
        } finally {
            if (pooledScratch != null) {
                pooledScratch.release();
            }
        }
    }

    private static final byte CAVE_TYPE_SOLID = 0;
    private static final byte CAVE_TYPE_AIR = 1;
    private static final byte CAVE_TYPE_WATER = 2;
    private static final byte CAVE_TYPE_LAVA = 3;
    /** Cave cell under planned surface water: always water, never demoted or stripped. */
    private static final byte CAVE_TYPE_FLOOD = 4;

    private static int caveIndex(int localX, int y, int localZ, int minY, int height) {
        return ((y - minY) * 16 + localZ) * 16 + localX;
    }

    private record NoiseCaveThreshold(int bin, int allowedAtThreshold, int countAtThreshold) {
        boolean selects(int candidateBin) {
            return candidateBin > bin || candidateBin == bin;
        }
    }

    private static int noiseCaveDensityBin(double density) {
        double scaled = Math.clamp(density / Math.max(0.0001, NOISE_CAVE_DENSITY_BIN_MAX), 0.0, 1.0);
        return Math.max(1, Math.min(NOISE_CAVE_DENSITY_BINS - 1, (int) Math.ceil(scaled * (NOISE_CAVE_DENSITY_BINS - 1))));
    }

    private static NoiseCaveThreshold noiseCaveThreshold(int[] histogram, int candidateCount, int budget) {
        if (candidateCount <= 0) {
            return new NoiseCaveThreshold(NOISE_CAVE_DENSITY_BINS - 1, 0, 0);
        }
        if (candidateCount <= budget) {
            return new NoiseCaveThreshold(1, histogram[1], histogram[1]);
        }
        int above = 0;
        for (int bin = NOISE_CAVE_DENSITY_BINS - 1; bin >= 1; bin--) {
            int count = histogram[bin];
            if (count <= 0) {
                continue;
            }
            if (above + count >= budget) {
                return new NoiseCaveThreshold(bin, Math.max(0, budget - above), count);
            }
            above += count;
        }
        return new NoiseCaveThreshold(1, Math.min(budget, histogram[1]), histogram[1]);
    }

    private static boolean selectNoiseCaveThresholdCell(long seed, int index, int allowed, int total) {
        if (allowed <= 0 || total <= 0) {
            return false;
        }
        if (allowed >= total) {
            return true;
        }
        long hash = avalanche(seed ^ ((long) index * 0x9e3779b97f4a7c15L) ^ 0x5448524553434156L);
        return Long.remainderUnsigned(hash, total) < allowed;
    }


    private static int demoteExposedAquifers(byte[] caveTypes, int[] carvedIndices, int carvedCount, int minY, int height) {
        int demotedTotal = 0;
        for (int pass = 0; pass < 12; pass++) {
            int demoted = 0;
            for (int i = 0; i < carvedCount; i++) {
                int index = carvedIndices[i];
                if (caveTypes[index] != CAVE_TYPE_WATER) {
                    continue;
                }
                int relY = index >>> 8;
                int localZ = (index >>> 4) & 15;
                int localX = index & 15;
                int y = minY + relY;
                if (hasDryCaveNeighbor(caveTypes, localX, y, localZ, minY, height)) {
                    caveTypes[index] = CAVE_TYPE_AIR;
                    demoted++;
                }
            }
            demotedTotal += demoted;
            if (demoted == 0) {
                break;
            }
        }
        return demotedTotal;
    }

    static ChunkLifecycleMetrics.VeinScanStats stripFloatingCaveVeins(ChunkAccess chunk, int minY, int maxY, boolean detailed) {
        return stripFloatingCaveVeins(chunk, minY, maxY, detailed, null);
    }

    /**
     * Each column's geology rock, which is the host rock and never a floating vein. Without this,
     * a deep chalk, limestone or granite column touching a cave was eaten upwards block by block.
     */
    static Block[] hostRocks(ChunkTerrainPlanner.Plan plan) {
        if (plan == null || plan.columns() == null) {
            return null;
        }
        Block[] rocks = new Block[256];
        ChunkTerrainPlanner.ColumnPlan[] columns = plan.columns();
        for (int i = 0; i < 256 && i < columns.length; i++) {
            rocks[i] = columns[i] == null || columns[i].surfaceRock() == null ? null : columns[i].surfaceRock().getBlock();
        }
        return rocks;
    }

    static ChunkLifecycleMetrics.VeinScanStats stripFloatingCaveVeins(ChunkAccess chunk, int minY, int maxY, boolean detailed, Block[] hostRocks) {
        if (minY > maxY) {
            return detailed ? new ChunkLifecycleMetrics.VeinScanStats() : null;
        }
        long startNanos = detailed ? System.nanoTime() : 0L;
        ChunkLifecycleMetrics.VeinScanStats stats = detailed ? new ChunkLifecycleMetrics.VeinScanStats() : null;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int buildMin = chunk.getMinBuildHeight();
        int buildMax = chunk.getMaxBuildHeight();
        int sectionsCount = chunk.getSectionsCount();
        Block lastFalseBlock = null;
        IdentityHashMap<Block, Boolean> stripableCache = null;

        for (int y = minY; y <= maxY; ) {
            int sectionIndex = chunk.getSectionIndex(y);
            LevelChunkSection section = chunk.getSection(sectionIndex);
            int sectionBottom = y & ~15;
            int sectionTop = sectionBottom + 15;
            int sectionEndY = Math.min(maxY, sectionTop);
            if (stats != null) {
                stats.sectionsExamined++;
            }
            if (section.hasOnlyAir()) {
                if (stats != null) {
                    stats.sectionsSkippedAir++;
                }
                y = sectionEndY + 1;
                continue;
            }
            if (!section.maybeHas(UkGeoChunkGenerator::isStripableCaveVeinBlock)) {
                if (stats != null) {
                    stats.sectionsSkippedPalette++;
                }
                y = sectionEndY + 1;
                continue;
            }
            if (!section.maybeHas(UkGeoChunkGenerator::isAirOrFluidState)) {
                boolean belowHas = sectionIndex > 0 && chunk.getSection(sectionIndex - 1).maybeHas(UkGeoChunkGenerator::isAirOrFluidState);
                boolean aboveHas = (sectionIndex + 1) < sectionsCount && chunk.getSection(sectionIndex + 1).maybeHas(UkGeoChunkGenerator::isAirOrFluidState);
                if (!belowHas && !aboveHas) {
                    if (stats != null) {
                        stats.sectionsSkippedPalette++;
                    }
                    y = sectionEndY + 1;
                    continue;
                }
            }
            if (stripableCache == null) {
                stripableCache = new IdentityHashMap<>(16);
            }
            for (int sy = y; sy <= sectionEndY; sy++) {
                int localY = sy & 15;
                for (int localZ = 0; localZ < 16; localZ++) {
                    for (int localX = 0; localX < 16; localX++) {
                        if (stats != null) {
                            stats.positions++;
                            stats.reads++;
                        }
                        BlockState state = section.getBlockState(localX, localY, localZ);
                        Block block = state.getBlock();
                        if (block == lastFalseBlock) {
                            continue;
                        }
                        Boolean cached = stripableCache.get(block);
                        boolean stripable;
                        if (cached != null) {
                            stripable = cached;
                        } else {
                            stripable = isStripableCaveVeinBlock(state);
                            stripableCache.put(block, stripable);
                        }
                        if (!stripable) {
                            lastFalseBlock = block;
                            continue;
                        }
                        if (hostRocks != null && hostRocks[localZ * 16 + localX] == block) {
                            continue;
                        }
                        if (stats != null) {
                            stats.predicateMatches++;
                        }
                        boolean touchesAirOrFluid = false;
                        for (int[] offset : CAVE_CARDINAL_OFFSETS) {
                            int nx = localX + offset[0];
                            int ny = sy + offset[1];
                            int nz = localZ + offset[2];
                            if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16 || ny < buildMin || ny >= buildMax) {
                                continue;
                            }
                            if (stats != null) {
                                stats.reads++;
                            }
                            BlockState neighbor = (ny >= sectionBottom && ny <= sectionTop)
                                ? section.getBlockState(nx, ny & 15, nz)
                                : chunk.getBlockState(cursor.set(nx, ny, nz));
                            if (neighbor.isAir() || !neighbor.getFluidState().isEmpty()) {
                                touchesAirOrFluid = true;
                                break;
                            }
                        }
                        if (touchesAirOrFluid) {
                            chunk.setBlockState(cursor.set(localX, sy, localZ), Blocks.AIR.defaultBlockState(), false);
                            if (stats != null) {
                                stats.removed++;
                            }
                        }
                    }
                }
            }
            y = sectionEndY + 1;
        }
        if (stats != null) {
            stats.nanos = Math.max(0L, System.nanoTime() - startNanos);
        }
        return stats;
    }

    /** Exact unpruned oracle for P3.4 parity tests. */
    static void stripFloatingCaveVeinsUnprunedForTest(ChunkAccess chunk, int minY, int maxY) {
        if (minY > maxY) {
            return;
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int buildMin = chunk.getMinBuildHeight();
        int buildMax = chunk.getMaxBuildHeight();
        for (int y = minY; y <= maxY; y++) {
            for (int localZ = 0; localZ < 16; localZ++) {
                for (int localX = 0; localX < 16; localX++) {
                    BlockState state = chunk.getBlockState(cursor.set(localX, y, localZ));
                    if (!isStripableCaveVeinBlock(state)) {
                        continue;
                    }
                    boolean touchesAirOrFluid = false;
                    for (int[] offset : CAVE_CARDINAL_OFFSETS) {
                        int nx = localX + offset[0];
                        int ny = y + offset[1];
                        int nz = localZ + offset[2];
                        if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16 || ny < buildMin || ny >= buildMax) {
                            continue;
                        }
                        BlockState neighbor = chunk.getBlockState(cursor.set(nx, ny, nz));
                        if (neighbor.isAir() || !neighbor.getFluidState().isEmpty()) {
                            touchesAirOrFluid = true;
                            break;
                        }
                    }
                    if (touchesAirOrFluid) {
                        chunk.setBlockState(cursor.set(localX, y, localZ), Blocks.AIR.defaultBlockState(), false);
                    }
                }
            }
        }
    }

    private static boolean isStripableCaveVeinBlock(BlockState state) {
        if (state.is(Blocks.CALCITE) || state.is(Blocks.SMOOTH_BASALT)) {
            return true;
        }
        if (state.is(BlockTags.COAL_ORES)
            || state.is(BlockTags.IRON_ORES)
            || state.is(BlockTags.COPPER_ORES)
            || state.is(BlockTags.GOLD_ORES)
            || state.is(BlockTags.REDSTONE_ORES)
            || state.is(BlockTags.LAPIS_ORES)
            || state.is(BlockTags.DIAMOND_ORES)
            || state.is(BlockTags.EMERALD_ORES)) {
            return true;
        }
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        if (path.endsWith("_ore") || path.contains("_ore_")) {
            return true;
        }
        // Create mineral veins / filler rocks that float in caves/water voids.
        return path.equals("crimsite")
            || path.equals("ochrum")
            || path.equals("asurine")
            || path.equals("veridium")
            || path.equals("scoria")
            || path.equals("limestone")
            || path.equals("andesite")
            || path.equals("diorite")
            || path.equals("granite")
            || path.equals("smooth_basalt");
    }

    private static int sealNoiseCaveAquiferContacts(byte[] caveTypes, int[] carvedIndices, int carvedCount, int minY, int height) {
        if (!SEAL_NOISE_CAVE_AQUIFERS
                || NOISE_CAVE_AQUIFER_SEAL_PASSES <= 0
                || NOISE_CAVE_MAX_AQUIFER_SEAL_EDITS_PER_CHUNK <= 0
                || carvedCount <= 0) {
            return 0;
        }
        int sealedTotal = 0;
        boolean[] queued = new boolean[caveTypes.length];
        int[] toSeal = new int[Math.min(NOISE_CAVE_MAX_AQUIFER_SEAL_EDITS_PER_CHUNK, caveTypes.length)];
        for (int pass = 0; pass < NOISE_CAVE_AQUIFER_SEAL_PASSES && sealedTotal < NOISE_CAVE_MAX_AQUIFER_SEAL_EDITS_PER_CHUNK; pass++) {
            int count = 0;
            int limit = Math.min(toSeal.length, NOISE_CAVE_MAX_AQUIFER_SEAL_EDITS_PER_CHUNK - sealedTotal);
            for (int i = 0; i < carvedCount && count < limit; i++) {
                int index = carvedIndices[i];
                if (caveTypes[index] != CAVE_TYPE_AIR || queued[index]) {
                    continue;
                }
                int relY = index / 256;
                int rem = index - relY * 256;
                int localZ = rem / 16;
                int localX = rem - localZ * 16;
                int y = minY + relY;
                if (!hasWaterNeighbor(caveTypes, localX, y, localZ, minY, height)) {
                    continue;
                }
                queued[index] = true;
                toSeal[count++] = index;
            }
            if (count == 0) {
                break;
            }
            for (int i = 0; i < count; i++) {
                caveTypes[toSeal[i]] = CAVE_TYPE_SOLID;
            }
            sealedTotal += count;
        }
        return sealedTotal;
    }

    private static int smoothNoiseCaveMask(
        long caveSeed,
        ChunkAccess chunk,
        byte[] caveTypes,
        int[] carvedIndices,
        int carvedCount,
        int minY,
        int maxY,
        int height,
        int[] solidTops,
        int chunkMinX,
        int chunkMinZ,
        int[] visitsOut,
        boolean[] queued,
        int[] carve,
        double[] regionalAquifer
    ) {
        if (NOISE_CAVE_EDGE_SMOOTHING_PASSES <= 0 || NOISE_CAVE_MAX_SMOOTHING_EDITS_PER_CHUNK <= 0 || carvedCount <= 0) {
            return carvedCount;
        }
        LevelChunkSection[] allSections = chunk.getSections();
        int total = 0;
        int currentCount = carvedCount;
        for (int pass = 0; pass < NOISE_CAVE_EDGE_SMOOTHING_PASSES && total < NOISE_CAVE_MAX_SMOOTHING_EDITS_PER_CHUNK; pass++) {
            int carveCount = 0;
            int remaining = Math.min(NOISE_CAVE_MAX_SMOOTHING_EDITS_PER_CHUNK - total, carvedIndices.length - currentCount);
            if (remaining <= 0) {
                break;
            }
            int scanCount = currentCount;
            for (int i = 0; i < scanCount && carveCount < remaining; i++) {
                int openIndex = carvedIndices[i];
                int relY = openIndex >>> 8;
                int localZ = (openIndex >>> 4) & 15;
                int localX = openIndex & 15;
                int y = minY + relY;
                for (int[] offset : CAVE_CARDINAL_OFFSETS) {
                    if (carveCount >= remaining) {
                        break;
                    }
                    if (visitsOut != null) {
                        visitsOut[0]++;
                    }
                    int nx = localX + offset[0];
                    int ny = y + offset[1];
                    int nz = localZ + offset[2];
                    if (nx <= 0 || nx >= 15 || nz <= 0 || nz >= 15 || ny <= minY || ny >= maxY) {
                        continue;
                    }
                    int solidTop = solidTops[nz * 16 + nx];
                    if (solidTop < minY || ny > Math.min(maxY - 1, solidTop - NOISE_CAVE_MIN_ROOF_THICKNESS)) {
                        continue;
                    }
                    int index = caveIndex(nx, ny, nz, minY, height);
                    if (queued[index] || caveTypes[index] != CAVE_TYPE_SOLID) {
                        continue;
                    }
                    if (!shouldSmoothNoiseCaveCell(caveTypes, nx, ny, nz, minY, height)) {
                        continue;
                    }
                    if (!isNoiseCarverReplaceable(allSections[chunk.getSectionIndex(ny)].getBlockState(nx, ny & 15, nz))) {
                        continue;
                    }
                    queued[index] = true;
                    carve[carveCount++] = index;
                }
            }
            if (carveCount == 0) {
                break;
            }
            for (int i = 0; i < carveCount && currentCount < carvedIndices.length; i++) {
                int index = carve[i];
                int relY = index >>> 8;
                int colIdx = index & 255;
                int localZ = colIdx >>> 4;
                int localX = colIdx & 15;
                int y = minY + relY;
                caveTypes[index] = dominantNoiseCaveFluidOrPlanned(
                    caveSeed, caveTypes, localX, y, localZ, minY, height,
                    chunkMinX + localX, chunkMinZ + localZ, maxY,
                    regionalAquifer, colIdx
                );
                carvedIndices[currentCount++] = index;
            }
            total += carveCount;
        }
        return currentCount;
    }

    private static boolean shouldSmoothNoiseCaveCell(byte[] caveTypes, int localX, int y, int localZ, int minY, int height) {
        int caves = 0;
        boolean xPair = isNoiseCaveOpen(caveTypes, localX - 1, y, localZ, minY, height) && isNoiseCaveOpen(caveTypes, localX + 1, y, localZ, minY, height);
        boolean yPair = isNoiseCaveOpen(caveTypes, localX, y - 1, localZ, minY, height) && isNoiseCaveOpen(caveTypes, localX, y + 1, localZ, minY, height);
        boolean zPair = isNoiseCaveOpen(caveTypes, localX, y, localZ - 1, minY, height) && isNoiseCaveOpen(caveTypes, localX, y, localZ + 1, minY, height);
        if (isNoiseCaveOpen(caveTypes, localX - 1, y, localZ, minY, height)) caves++;
        if (isNoiseCaveOpen(caveTypes, localX + 1, y, localZ, minY, height)) caves++;
        if (isNoiseCaveOpen(caveTypes, localX, y - 1, localZ, minY, height)) caves++;
        if (isNoiseCaveOpen(caveTypes, localX, y + 1, localZ, minY, height)) caves++;
        if (isNoiseCaveOpen(caveTypes, localX, y, localZ - 1, minY, height)) caves++;
        if (isNoiseCaveOpen(caveTypes, localX, y, localZ + 1, minY, height)) caves++;
        int oppositePairs = (xPair ? 1 : 0) + (yPair ? 1 : 0) + (zPair ? 1 : 0);
        return caves >= 5 || oppositePairs >= 2;
    }

    private static boolean isNoiseCaveOpen(byte[] caveTypes, int localX, int y, int localZ, int minY, int height) {
        if (localX < 0 || localX >= 16 || localZ < 0 || localZ >= 16 || y < minY || y >= minY + height) {
            return false;
        }
        return caveTypes[caveIndex(localX, y, localZ, minY, height)] != CAVE_TYPE_SOLID;
    }

    private static byte dominantNoiseCaveFluidOrPlanned(
        long caveSeed,
        byte[] caveTypes,
        int localX,
        int y,
        int localZ,
        int minY,
        int height,
        int worldX,
        int worldZ,
        int maxY,
        double[] regionalAquifer,
        int colIdx
    ) {
        int water = 0;
        int lava = 0;
        for (int[] offset : CAVE_CARDINAL_OFFSETS) {
            int nx = localX + offset[0];
            int ny = y + offset[1];
            int nz = localZ + offset[2];
            if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16 || ny < minY || ny >= minY + height) {
                continue;
            }
            byte type = caveTypes[caveIndex(nx, ny, nz, minY, height)];
            if (type == CAVE_TYPE_WATER) {
                water++;
            } else if (type == CAVE_TYPE_LAVA) {
                lava++;
            }
        }
        if (water >= 2) {
            return CAVE_TYPE_WATER;
        }
        if (lava >= 3 && water == 0) {
            return CAVE_TYPE_LAVA;
        }
        return plannedNoiseCaveFluid(
            caveSeed, worldX, y, worldZ, minY, maxY,
            NOISE_CAVE_LAVA_LEVEL, NOISE_CAVE_AQUIFER_MAX_Y, ENABLE_NOISE_CAVE_LAVA,
            regionalAquifer, colIdx
        );
    }

    private static boolean isSolidTopBlockState(BlockState state) {
        return !state.isAir() && !state.is(Blocks.WATER) && !state.is(Blocks.LAVA);
    }

    static int[] noiseCaveSolidTops(ChunkAccess chunk, int maxY) {
        int[] tops = new int[16 * 16];
        int minBuildY = chunk.getMinBuildHeight();
        int topScanY = Math.min(chunk.getMaxBuildHeight() - 1, maxY + 48);
        if (topScanY < minBuildY) {
            java.util.Arrays.fill(tops, minBuildY - 1);
            return tops;
        }
        int minSec = chunk.getSectionIndex(minBuildY);
        int maxSec = chunk.getSectionIndex(topScanY);
        int secCount = maxSec - minSec + 1;
        LevelChunkSection[] sections = new LevelChunkSection[secCount];
        boolean[] secMayHaveSolid = new boolean[secCount];
        boolean anySolidSection = false;
        for (int i = 0; i < secCount; i++) {
            LevelChunkSection sec = chunk.getSection(minSec + i);
            sections[i] = sec;
            if (!sec.hasOnlyAir() && sec.maybeHas(UkGeoChunkGenerator::isSolidTopBlockState)) {
                secMayHaveSolid[i] = true;
                anySolidSection = true;
            }
        }
        if (!anySolidSection) {
            java.util.Arrays.fill(tops, minBuildY - 1);
            return tops;
        }
        for (int localZ = 0; localZ < 16; localZ++) {
            for (int localX = 0; localX < 16; localX++) {
                int top = minBuildY - 1;
                outer:
                for (int i = secCount - 1; i >= 0; i--) {
                    if (!secMayHaveSolid[i]) {
                        continue;
                    }
                    int secBottom = chunk.getSectionYFromSectionIndex(minSec + i) << 4;
                    int yTop = Math.min(topScanY, secBottom + 15);
                    int yBot = Math.max(minBuildY, secBottom);
                    LevelChunkSection sec = sections[i];
                    for (int y = yTop; y >= yBot; y--) {
                        BlockState state = sec.getBlockState(localX, y & 15, localZ);
                        if (isSolidTopBlockState(state)) {
                            top = y;
                            break outer;
                        }
                    }
                }
                tops[localZ * 16 + localX] = top;
            }
        }
        return tops;
    }

    /** Exact unpruned solid-top oracle for P3.5 parity tests. */
    static int[] noiseCaveSolidTopsUnprunedForTest(ChunkAccess chunk, int maxY) {
        int[] tops = new int[16 * 16];
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int topScanY = Math.min(chunk.getMaxBuildHeight() - 1, maxY + 48);
        for (int localZ = 0; localZ < 16; localZ++) {
            for (int localX = 0; localX < 16; localX++) {
                int top = chunk.getMinBuildHeight() - 1;
                for (int y = topScanY; y >= chunk.getMinBuildHeight(); y--) {
                    BlockState state = chunk.getBlockState(cursor.set(localX, y, localZ));
                    if (!state.isAir() && !state.is(Blocks.WATER) && !state.is(Blocks.LAVA)) {
                        top = y;
                        break;
                    }
                }
                tops[localZ * 16 + localX] = top;
            }
        }
        return tops;
    }

    private static double[] buildSmoothstepFractionLut(int size) {
        double[] lut = new double[size];
        for (int i = 0; i < size; i++) {
            lut[i] = smoothstep01(i / (double) size);
        }
        return lut;
    }

    private static void buildNoiseCaveDensityGrid(long seed, int chunkMinX, int chunkMinZ, int minY, int maxY, int[] solidTops, int[] gridStatsOut, double[] values) {
        int height = maxY - minY + 1;
        int gridX = 15 / NOISE_CAVE_CELL_SIZE_XZ + 2;
        int gridZ = 15 / NOISE_CAVE_CELL_SIZE_XZ + 2;
        int gridY = (height - 1) / NOISE_CAVE_CELL_SIZE_Y + 2;
        if (gridStatsOut != null) {
            gridStatsOut[0] = values.length;
        }
        for (int gz = 0; gz < gridZ; gz++) {
            int localZ = Math.min(15, gz * NOISE_CAVE_CELL_SIZE_XZ);
            int worldZ = chunkMinZ + gz * NOISE_CAVE_CELL_SIZE_XZ;
            for (int gy = 0; gy < gridY; gy++) {
                int y = Math.min(maxY, minY + gy * NOISE_CAVE_CELL_SIZE_Y);
                for (int gx = 0; gx < gridX; gx++) {
                    int localX = Math.min(15, gx * NOISE_CAVE_CELL_SIZE_XZ);
                    int worldX = chunkMinX + gx * NOISE_CAVE_CELL_SIZE_XZ;
                    int solidTop = solidTops[localZ * 16 + localX];
                    values[noiseCaveGridIndex(gx, gy, gz, gridX, gridY)] = sampleNoiseCaveDensity(seed, worldX, y, worldZ, solidTop, minY, maxY, gridStatsOut);
                }
            }
        }
    }

    private static int noiseCaveGridIndex(int gx, int gy, int gz, int gridX, int gridY) {
        return (gz * gridY + gy) * gridX + gx;
    }

    static double interpolatedNoiseCaveDensity(double[] grid, int localX, int y, int localZ, int minY, int height) {
        int gridX = 15 / NOISE_CAVE_CELL_SIZE_XZ + 2;
        int gridY = (height - 1) / NOISE_CAVE_CELL_SIZE_Y + 2;
        int gx0 = Math.min(gridX - 2, localX / NOISE_CAVE_CELL_SIZE_XZ);
        int gz0 = Math.min((15 / NOISE_CAVE_CELL_SIZE_XZ), localZ / NOISE_CAVE_CELL_SIZE_XZ);
        int gy0 = Math.min(gridY - 2, (y - minY) / NOISE_CAVE_CELL_SIZE_Y);
        int gx1 = gx0 + 1;
        int gy1 = gy0 + 1;
        int gz1 = gz0 + 1;
        double tx = (localX - gx0 * NOISE_CAVE_CELL_SIZE_XZ) / (double) NOISE_CAVE_CELL_SIZE_XZ;
        double ty = (y - minY - gy0 * NOISE_CAVE_CELL_SIZE_Y) / (double) NOISE_CAVE_CELL_SIZE_Y;
        double tz = (localZ - gz0 * NOISE_CAVE_CELL_SIZE_XZ) / (double) NOISE_CAVE_CELL_SIZE_XZ;
        tx = smoothstep01(tx);
        ty = smoothstep01(ty);
        tz = smoothstep01(tz);
        double c000 = grid[noiseCaveGridIndex(gx0, gy0, gz0, gridX, gridY)];
        double c100 = grid[noiseCaveGridIndex(gx1, gy0, gz0, gridX, gridY)];
        double c010 = grid[noiseCaveGridIndex(gx0, gy1, gz0, gridX, gridY)];
        double c110 = grid[noiseCaveGridIndex(gx1, gy1, gz0, gridX, gridY)];
        double c001 = grid[noiseCaveGridIndex(gx0, gy0, gz1, gridX, gridY)];
        double c101 = grid[noiseCaveGridIndex(gx1, gy0, gz1, gridX, gridY)];
        double c011 = grid[noiseCaveGridIndex(gx0, gy1, gz1, gridX, gridY)];
        double c111 = grid[noiseCaveGridIndex(gx1, gy1, gz1, gridX, gridY)];
        double x00 = lerp(c000, c100, tx);
        double x10 = lerp(c010, c110, tx);
        double x01 = lerp(c001, c101, tx);
        double x11 = lerp(c011, c111, tx);
        double y0v = lerp(x00, x10, ty);
        double y1v = lerp(x01, x11, ty);
        return lerp(y0v, y1v, tz);
    }

    private static double sampleNoiseCaveDensity(long seed, int worldX, int y, int worldZ, int solidTop, int minY, int maxY, int[] gridStatsOut) {
        int depthBelowSurface = solidTop - y;
        if (depthBelowSurface < 0) {
            return -1.0;
        }
        double bottomFade = smoothstep01((double) (y - minY) / 10.0);
        double topFade = depthBelowSurface >= 22 ? 1.0 : smoothstep01((double) Math.max(0, depthBelowSurface - 2) / 20.0);
        double heightFade = bottomFade * Math.max(0.16, topFade);

        if (gridStatsOut != null) {
            gridStatsOut[1] += 3;
        }
        double cheese = fbm3(seed ^ 0x434845455345554bL, worldX * 0.014, y * 0.018, worldZ * 0.014, 2);
        double cheeseWarp = valueNoise3(seed ^ 0x5741525043484545L, worldX * 0.0045, y * 0.0075, worldZ * 0.0045) * 0.24;
        double cheeseDensity = cheese + cheeseWarp - NOISE_CAVE_CHEESE_THRESHOLD - (1.0 - heightFade) * 0.30;
        if (cheeseDensity >= NOISE_CAVE_CHEESE_EARLY_OUT) {
            return cheeseDensity;
        }

        if (gridStatsOut != null) {
            gridStatsOut[1] += 2;
        }
        double spaghettiA = Math.abs(valueNoise3(seed ^ 0x5350414748455454L, worldX * 0.025, y * 0.020, worldZ * 0.025));
        double spaghettiB = Math.abs(valueNoise3(seed ^ 0x54554e4e454c554bL, worldX * 0.025, y * 0.020, worldZ * 0.025));
        double spaghettiWidth = NOISE_CAVE_SPAGHETTI_THICKNESS * (0.82 + 0.48 * smoothstep01((double) depthBelowSurface / 56.0));
        double spaghettiDensity = (spaghettiWidth - Math.max(spaghettiA, spaghettiB)) * 3.4 - (1.0 - heightFade) * 0.14;
        double best = Math.max(cheeseDensity, spaghettiDensity);
        if (best >= NOISE_CAVE_SPAGHETTI_EARLY_OUT) {
            return best;
        }

        if (gridStatsOut != null) {
            gridStatsOut[1] += 3;
        }
        double noodleA = Math.abs(valueNoise3(seed ^ 0x4e4f4f444c455531L, worldX * 0.047, y * 0.041, worldZ * 0.047));
        double noodleB = Math.abs(valueNoise3(seed ^ 0x4e4f4f444c455532L, worldX * 0.047, y * 0.041, worldZ * 0.047));
        double squeeze = valueNoise3(seed ^ 0x53515545455a4555L, worldX * 0.018, y * 0.026, worldZ * 0.018);
        double noodleDensity = (NOISE_CAVE_NOODLE_THICKNESS * (0.72 + 0.34 * Math.max(0.0, squeeze)) - Math.max(noodleA, noodleB)) * 3.8 - (1.0 - heightFade) * 0.16;
        best = Math.max(best, noodleDensity);

        if (depthBelowSurface <= 16) {
            if (gridStatsOut != null) {
                gridStatsOut[1] += 1;
            }
            double openingNoise = valueNoise3(seed ^ 0x535552464f50454eL, worldX * 0.020, y * 0.026, worldZ * 0.020);
            if (openingNoise > 0.72) {
                best = Math.max(best, openingNoise - 0.72);
            }
        }
        return best;
    }

    static byte plannedNoiseCaveFluid(
        long seed,
        int worldX,
        int y,
        int worldZ,
        int minY,
        int maxY,
        int lavaLevel,
        int aquiferMaxY,
        boolean enableLava,
        double[] regionalAquifer,
        int colIdx
    ) {
        int floorLimit = Math.max(minY + 8, lavaLevel + 8);
        int ceilingLimit = Math.min(maxY, aquiferMaxY);
        if (floorLimit <= ceilingLimit) {
            if (y <= floorLimit) {
                return CAVE_TYPE_WATER;
            }
            if (y <= ceilingLimit) {
                double regional = regionalAquifer[colIdx];
                if (Double.isNaN(regional)) {
                    regional = fbm2(seed ^ 0x4151554946455253L, worldX * 0.0045, worldZ * 0.0045, 3);
                    regionalAquifer[colIdx] = regional;
                }
                double local = valueNoise3(seed ^ 0x5741544552544142L, worldX * 0.014, y * 0.010, worldZ * 0.014);
                int base = (int) Math.round(-34.0 + regional * 34.0 + local * 10.0);
                int aquiferSurface = Math.clamp(base, floorLimit, ceilingLimit);
                if (y <= aquiferSurface) {
                    return CAVE_TYPE_WATER;
                }
            }
        }
        if (enableLava && y <= lavaLevel) {
            double lavaPocket = valueNoise3(seed ^ 0x4c415641504f434bL, worldX * 0.026, y * 0.026, worldZ * 0.026);
            if (lavaPocket > 0.42) {
                return CAVE_TYPE_LAVA;
            }
        }
        return CAVE_TYPE_AIR;
    }

    /** Exact uncached fluid classification oracle for P3.6 parity tests. */
    static byte plannedNoiseCaveFluidUnprunedForTest(
        long seed,
        int worldX,
        int y,
        int worldZ,
        int minY,
        int maxY,
        int lavaLevel,
        int aquiferMaxY,
        boolean enableLava
    ) {
        int floorLimit = Math.max(minY + 8, lavaLevel + 8);
        int ceilingLimit = Math.min(maxY, aquiferMaxY);
        int aquiferSurface = Integer.MIN_VALUE;
        if (floorLimit <= ceilingLimit) {
            double regional = fbm2(seed ^ 0x4151554946455253L, worldX * 0.0045, worldZ * 0.0045, 3);
            double local = valueNoise3(seed ^ 0x5741544552544142L, worldX * 0.014, y * 0.010, worldZ * 0.014);
            int base = (int) Math.round(-34.0 + regional * 34.0 + local * 10.0);
            aquiferSurface = Math.clamp(base, floorLimit, ceilingLimit);
        }
        if (aquiferSurface != Integer.MIN_VALUE && y <= aquiferSurface) {
            return CAVE_TYPE_WATER;
        }
        if (enableLava && y <= lavaLevel) {
            double lavaPocket = valueNoise3(seed ^ 0x4c415641504f434bL, worldX * 0.026, y * 0.026, worldZ * 0.026);
            if (lavaPocket > 0.42) {
                return CAVE_TYPE_LAVA;
            }
        }
        return CAVE_TYPE_AIR;
    }

    private static final class NoiseCaveScratch {
        static final int MAX_RETAINED_CELLS = 16 * 256 * 16;
        static final int MAX_RETAINED_EDITS = 8192;
        static final int MAX_RETAINED_GRID = 4096;
        private static final ThreadLocal<NoiseCaveScratch> THREAD_LOCAL = ThreadLocal.withInitial(() -> new NoiseCaveScratch(true));

        private final boolean pooled;
        private boolean inUse;
        byte[] caveTypes = new byte[0];
        boolean[] queued = new boolean[0];
        int[] candidateIndices = new int[0];
        byte[] candidateBins = new byte[0];
        int[] carvedIndices = new int[0];
        int[] smoothCarve = new int[0];
        double[] densityGrid = new double[0];
        final int[] histogram = new int[NOISE_CAVE_DENSITY_BINS];
        final double[] regionalAquifer = new double[256];
        final int[] gridStats = new int[2];
        final int[] smoothVisitOut = new int[1];

        NoiseCaveScratch(boolean pooled) {
            this.pooled = pooled;
        }

        static NoiseCaveScratch acquire() {
            NoiseCaveScratch s = THREAD_LOCAL.get();
            if (s.inUse) {
                return null;
            }
            s.inUse = true;
            return s;
        }

        void prepare(int cellCount, int maxRecordedEdits, int gridLen) {
            if (caveTypes.length < cellCount) {
                caveTypes = new byte[cellCount];
            } else {
                java.util.Arrays.fill(caveTypes, 0, cellCount, (byte) 0);
            }
            if (queued.length < cellCount) {
                queued = new boolean[cellCount];
            } else {
                java.util.Arrays.fill(queued, 0, cellCount, false);
            }
            int initCand = Math.min(cellCount, 16384);
            if (candidateIndices.length < initCand) {
                candidateIndices = new int[initCand];
                candidateBins = new byte[initCand];
            }
            if (carvedIndices.length < maxRecordedEdits) {
                carvedIndices = new int[maxRecordedEdits];
            }
            int smoothCap = Math.min(NOISE_CAVE_MAX_SMOOTHING_EDITS_PER_CHUNK, cellCount);
            if (smoothCarve.length < smoothCap) {
                smoothCarve = new int[smoothCap];
            }
            if (densityGrid.length < gridLen) {
                densityGrid = new double[gridLen];
            }
            java.util.Arrays.fill(histogram, 0);
            java.util.Arrays.fill(regionalAquifer, Double.NaN);
        }

        void release() {
            if (!pooled) {
                return;
            }
            // Enforce retained-size caps so oversized heights do not permanently inflate worker heaps.
            if (caveTypes.length > MAX_RETAINED_CELLS) {
                caveTypes = new byte[0];
            }
            if (queued.length > MAX_RETAINED_CELLS) {
                queued = new boolean[0];
            }
            if (candidateIndices.length > MAX_RETAINED_CELLS) {
                candidateIndices = new int[0];
                candidateBins = new byte[0];
            }
            if (carvedIndices.length > MAX_RETAINED_EDITS) {
                carvedIndices = new int[0];
            }
            if (smoothCarve.length > MAX_RETAINED_EDITS) {
                smoothCarve = new int[0];
            }
            if (densityGrid.length > MAX_RETAINED_GRID) {
                densityGrid = new double[0];
            }
            inUse = false;
        }
    }

    private static boolean hasDryCaveNeighbor(byte[] caveTypes, int localX, int y, int localZ, int minY, int height) {
        for (int[] offset : CAVE_CARDINAL_OFFSETS) {
            int nx = localX + offset[0];
            int ny = y + offset[1];
            int nz = localZ + offset[2];
            if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16 || ny < minY || ny >= minY + height) {
                continue;
            }
            if (caveTypes[caveIndex(nx, ny, nz, minY, height)] == CAVE_TYPE_AIR) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasExistingDryAirNeighbor(ChunkAccess chunk, LevelChunkSection[] allSections, int localX, int y, int localZ) {
        int minBuild = chunk.getMinBuildHeight();
        int maxBuild = chunk.getMaxBuildHeight();
        for (int[] offset : CAVE_CARDINAL_OFFSETS) {
            int nx = localX + offset[0];
            int ny = y + offset[1];
            int nz = localZ + offset[2];
            if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16 || ny < minBuild || ny >= maxBuild) {
                continue;
            }
            if (allSections[chunk.getSectionIndex(ny)].getBlockState(nx, ny & 15, nz).isAir()) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasWaterNeighbor(byte[] caveTypes, int localX, int y, int localZ, int minY, int height) {
        for (int[] offset : CAVE_CARDINAL_OFFSETS) {
            int nx = localX + offset[0];
            int ny = y + offset[1];
            int nz = localZ + offset[2];
            if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16 || ny < minY || ny >= minY + height) {
                continue;
            }
            byte type = caveTypes[caveIndex(nx, ny, nz, minY, height)];
            if (type == CAVE_TYPE_WATER || type == CAVE_TYPE_FLOOD) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasExistingWaterNeighbor(ChunkAccess chunk, LevelChunkSection[] allSections, int localX, int y, int localZ) {
        int minBuild = chunk.getMinBuildHeight();
        int maxBuild = chunk.getMaxBuildHeight();
        for (int[] offset : CAVE_CARDINAL_OFFSETS) {
            int nx = localX + offset[0];
            int ny = y + offset[1];
            int nz = localZ + offset[2];
            if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16 || ny < minBuild || ny >= maxBuild) {
                continue;
            }
            if (allSections[chunk.getSectionIndex(ny)].getBlockState(nx, ny & 15, nz).getFluidState().is(Fluids.WATER)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNoiseCarverReplaceable(BlockState state) {
        return !state.isAir()
            && !state.is(Blocks.WATER)
            && !state.is(Blocks.LAVA)
            && !state.is(Blocks.BEDROCK);
    }

    private static double fbm3(long seed, double x, double y, double z, int octaves) {
        double sum = 0.0;
        double amplitude = 1.0;
        double frequency = 1.0;
        double norm = 0.0;
        for (int octave = 0; octave < octaves; octave++) {
            sum += valueNoise3(seed + octave * 0x9e3779b97f4a7c15L, x * frequency, y * frequency, z * frequency) * amplitude;
            norm += amplitude;
            amplitude *= 0.5;
            frequency *= 2.0;
        }
        return norm == 0.0 ? 0.0 : sum / norm;
    }

    private static double fbm2(long seed, double x, double z, int octaves) {
        return fbm3(seed, x, 0.0, z, octaves);
    }

    private static double valueNoise3(long seed, double x, double y, double z) {
        long x0 = fastFloor(x);
        long y0 = fastFloor(y);
        long z0 = fastFloor(z);
        double tx = x - x0;
        double ty = y - y0;
        double tz = z - z0;
        double sx = smoothstep01(tx);
        double sy = smoothstep01(ty);
        double sz = smoothstep01(tz);

        double n000 = randomSigned(seed, x0, y0, z0);
        double n100 = randomSigned(seed, x0 + 1, y0, z0);
        double n010 = randomSigned(seed, x0, y0 + 1, z0);
        double n110 = randomSigned(seed, x0 + 1, y0 + 1, z0);
        double n001 = randomSigned(seed, x0, y0, z0 + 1);
        double n101 = randomSigned(seed, x0 + 1, y0, z0 + 1);
        double n011 = randomSigned(seed, x0, y0 + 1, z0 + 1);
        double n111 = randomSigned(seed, x0 + 1, y0 + 1, z0 + 1);

        double x00 = lerp(n000, n100, sx);
        double x10 = lerp(n010, n110, sx);
        double x01 = lerp(n001, n101, sx);
        double x11 = lerp(n011, n111, sx);
        double y0v = lerp(x00, x10, sy);
        double y1v = lerp(x01, x11, sy);
        return lerp(y0v, y1v, sz);
    }

    private static long fastFloor(double value) {
        long i = (long) value;
        return value < i ? i - 1L : i;
    }

    private static double smoothstep01(double value) {
        double t = Math.clamp(value, 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    private static double randomSigned(long seed, long x, long y, long z) {
        long hash = seed;
        hash ^= x * 0x9e3779b97f4a7c15L;
        hash ^= y * 0xbf58476d1ce4e5b9L;
        hash ^= z * 0x94d049bb133111ebL;
        hash = avalanche(hash);
        return ((hash >>> 11) * 0x1.0p-53) * 2.0 - 1.0;
    }

    private static long avalanche(long value) {
        value ^= value >>> 30;
        value *= 0xbf58476d1ce4e5b9L;
        value ^= value >>> 27;
        value *= 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    private static void applyDeepCaves(long seed, ChunkAccess chunk) {
        int minY = Math.max(chunk.getMinBuildHeight() + DEEP_CAVE_BOTTOM_MARGIN, DEEP_CAVE_MIN_Y);
        int maxY = Math.min(chunk.getMaxBuildHeight() - 1, DEEP_CAVE_MAX_Y);
        if (minY > maxY) {
            return;
        }
        ChunkPos chunkPos = chunk.getPos();
        long startNanos = DEBUG_GEN_TIMINGS ? System.nanoTime() : 0L;
        CaveCarveBudget budget = new CaveCarveBudget(DEEP_CAVE_MAX_ELLIPSOIDS_PER_CHUNK, DEEP_CAVE_MAX_BLOCK_EDITS_PER_CHUNK);
        outerTunnels:
        for (int dz = -DEEP_CAVE_ORIGIN_CHUNK_RADIUS; dz <= DEEP_CAVE_ORIGIN_CHUNK_RADIUS; dz++) {
            for (int dx = -DEEP_CAVE_ORIGIN_CHUNK_RADIUS; dx <= DEEP_CAVE_ORIGIN_CHUNK_RADIUS; dx++) {
                carveDeepCavesFromOrigin(seed, chunk, chunkPos.x + dx, chunkPos.z + dz, minY, maxY, budget);
                if (budget.exhausted()) {
                    break outerTunnels;
                }
            }
        }
        outerCaverns:
        for (int dz = -DEEP_CAVERN_ORIGIN_CHUNK_RADIUS; dz <= DEEP_CAVERN_ORIGIN_CHUNK_RADIUS; dz++) {
            for (int dx = -DEEP_CAVERN_ORIGIN_CHUNK_RADIUS; dx <= DEEP_CAVERN_ORIGIN_CHUNK_RADIUS; dx++) {
                carveDeepCavernsFromOrigin(seed, chunk, chunkPos.x + dx, chunkPos.z + dz, minY, maxY, budget);
                if (budget.exhausted()) {
                    break outerCaverns;
                }
                carveUndergroundLakesFromOrigin(seed, chunk, chunkPos.x + dx, chunkPos.z + dz, minY, maxY, budget);
                if (budget.exhausted()) {
                    break outerCaverns;
                }
            }
        }
        if (DEBUG_CAVES) {
            UkGeoMod.LOGGER.info(
                "UKGeo cave debug applied bounded deep carvers chunk={} range={}..{} delegateNoisePreserved={}",
                chunkPos,
                minY,
                maxY,
                PRESERVE_DELEGATE_NOISE_CAVES
            );
        }
        logTiming("applyDeepCaves", chunkPos, startNanos);
    }

    private static void carveDeepCavesFromOrigin(long seed, ChunkAccess targetChunk, int originChunkX, int originChunkZ, int minY, int maxY, CaveCarveBudget budget) {
        WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(deepCaveSeed(seed, originChunkX, originChunkZ)));
        if (budget.exhausted() || random.nextDouble() > DEEP_CAVE_TUNNEL_CHANCE) {
            return;
        }
        int tunnelCount = 1 + (random.nextDouble() < 0.12 ? 1 : 0);
        for (int tunnel = 0; tunnel < tunnelCount; tunnel++) {
            double x = originChunkX * 16.0 + random.nextDouble() * 16.0;
            double y = minY + random.nextDouble() * Math.max(1, maxY - minY + 1);
            double z = originChunkZ * 16.0 + random.nextDouble() * 16.0;
            double yaw = random.nextDouble() * Math.PI * 2.0;
            double pitch = (random.nextDouble() - 0.5) * 0.34;
            int length = 28 + random.nextInt(36);
            double baseRadius = 1.75 + random.nextDouble() * 1.65;
            for (int step = 0; step < length && !budget.exhausted(); step++) {
                double progress = (double) step / Math.max(1, length - 1);
                double taper = Math.sin(Math.PI * progress);
                double wobble = Math.sin(progress * Math.PI * 3.0 + random.nextDouble() * 0.25) * 0.25;
                double horizontalRadius = Math.max(0.75, baseRadius * (0.65 + taper * 0.75) + wobble);
                double verticalRadius = Math.max(0.90, horizontalRadius * (0.58 + random.nextDouble() * 0.26));
                carveDeepCaveEllipsoid(targetChunk, x, y, z, horizontalRadius, verticalRadius, minY, maxY, budget);
                yaw += (random.nextDouble() - 0.5) * 0.22;
                pitch = pitch * 0.72 + (random.nextDouble() - 0.5) * 0.12;
                pitch = clamp(pitch, -0.45, 0.45);
                x += Math.cos(yaw) * Math.cos(pitch) * 1.6;
                z += Math.sin(yaw) * Math.cos(pitch) * 1.6;
                y += Math.sin(pitch) * 1.1;
                if (y < minY + 1 || y > maxY - 1) {
                    pitch = -pitch * 0.65;
                    y = clamp(y, minY + 1, maxY - 1);
                }
            }
        }
    }

    private static void carveDeepCavernsFromOrigin(long seed, ChunkAccess targetChunk, int originChunkX, int originChunkZ, int minY, int maxY, CaveCarveBudget budget) {
        WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(deepCaveSeed(seed ^ 0x43415645524e4cL, originChunkX, originChunkZ)));
        if (budget.exhausted() || random.nextDouble() > DEEP_CAVERN_CHANCE) {
            return;
        }
        int usableMinY = Math.max(minY + 6, targetChunk.getMinBuildHeight() + 12);
        int usableMaxY = Math.min(maxY - 8, targetChunk.getMaxBuildHeight() - 16);
        if (usableMinY > usableMaxY) {
            return;
        }
        double centerX = originChunkX * 16.0 + 4.0 + random.nextDouble() * 8.0;
        double centerY = usableMinY + random.nextDouble() * Math.max(1, usableMaxY - usableMinY + 1);
        double centerZ = originChunkZ * 16.0 + 4.0 + random.nextDouble() * 8.0;
        int chamberCount = 1 + random.nextInt(3);
        double yaw = random.nextDouble() * Math.PI * 2.0;
        for (int i = 0; i < chamberCount && !budget.exhausted(); i++) {
            double progress = chamberCount == 1 ? 0.0 : (double) i / (double) (chamberCount - 1);
            double horizontalRadius = 5.5 + random.nextDouble() * 7.5 + Math.sin(progress * Math.PI) * 2.5;
            double verticalRadius = 2.8 + random.nextDouble() * 4.2;
            carveDeepCaveEllipsoid(targetChunk, centerX, centerY, centerZ, horizontalRadius, verticalRadius, minY, maxY, budget);
            centerX += Math.cos(yaw) * (6.0 + random.nextDouble() * 10.0);
            centerZ += Math.sin(yaw) * (6.0 + random.nextDouble() * 10.0);
            centerY = clamp(centerY + (random.nextDouble() - 0.5) * 6.0, usableMinY, usableMaxY);
            yaw += (random.nextDouble() - 0.5) * 0.95;
        }
    }

    private static void carveUndergroundLakesFromOrigin(long seed, ChunkAccess targetChunk, int originChunkX, int originChunkZ, int minY, int maxY, CaveCarveBudget budget) {
        WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(deepCaveSeed(seed ^ 0x4c414b45554e4447L, originChunkX, originChunkZ)));
        if (budget.exhausted() || random.nextDouble() > UNDERGROUND_LAKE_CHANCE) {
            return;
        }
        int lakeMinY = Math.max(minY + 4, UNDERGROUND_LAKE_MIN_Y);
        int lakeMaxY = Math.min(maxY - 6, UNDERGROUND_LAKE_MAX_Y);
        if (lakeMinY > lakeMaxY) {
            return;
        }
        double centerX = originChunkX * 16.0 + 4.0 + random.nextDouble() * 8.0;
        double centerY = lakeMinY + random.nextDouble() * Math.max(1, lakeMaxY - lakeMinY + 1);
        double centerZ = originChunkZ * 16.0 + 4.0 + random.nextDouble() * 8.0;
        double horizontalRadius = 5.0 + random.nextDouble() * 7.0;
        double verticalRadius = 2.2 + random.nextDouble() * 3.6;
        int lakeSurfaceY = (int) Math.floor(centerY - verticalRadius * 0.15);
        carveUndergroundLakeEllipsoid(targetChunk, centerX, centerY, centerZ, horizontalRadius, verticalRadius, lakeSurfaceY, minY, maxY, budget);
    }

    private static long deepCaveSeed(long seed, int chunkX, int chunkZ) {
        long hash = seed ^ 0x6a09e667f3bcc909L;
        hash ^= (long) chunkX * 0xbf58476d1ce4e5b9L;
        hash ^= (long) chunkZ * 0x94d049bb133111ebL;
        hash ^= hash >>> 30;
        hash *= 0xbf58476d1ce4e5b9L;
        hash ^= hash >>> 27;
        hash *= 0x94d049bb133111ebL;
        return hash ^ (hash >>> 31);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void carveDeepCaveEllipsoid(
        ChunkAccess chunk,
        double centerX,
        double centerY,
        double centerZ,
        double horizontalRadius,
        double verticalRadius,
        int minY,
        int maxY,
        CaveCarveBudget budget
    ) {
        if (!budget.tryStartEllipsoid()) {
            return;
        }
        ChunkPos chunkPos = chunk.getPos();
        int chunkMinX = chunkPos.getMinBlockX();
        int chunkMinZ = chunkPos.getMinBlockZ();
        int minWorldX = Math.max(chunkMinX, (int) Math.floor(centerX - horizontalRadius - 1.0));
        int maxWorldX = Math.min(chunkMinX + 15, (int) Math.ceil(centerX + horizontalRadius + 1.0));
        int minWorldZ = Math.max(chunkMinZ, (int) Math.floor(centerZ - horizontalRadius - 1.0));
        int maxWorldZ = Math.min(chunkMinZ + 15, (int) Math.ceil(centerZ + horizontalRadius + 1.0));
        int minCarveY = Math.max(minY, (int) Math.floor(centerY - verticalRadius - 1.0));
        int maxCarveY = Math.min(maxY, (int) Math.ceil(centerY + verticalRadius + 1.0));
        if (minWorldX > maxWorldX || minWorldZ > maxWorldZ || minCarveY > maxCarveY) {
            return;
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        double invHorizontal = 1.0 / Math.max(0.001, horizontalRadius);
        double invVertical = 1.0 / Math.max(0.001, verticalRadius);
        for (int worldZ = minWorldZ; worldZ <= maxWorldZ; worldZ++) {
            double dz = (worldZ + 0.5 - centerZ) * invHorizontal;
            double dz2 = dz * dz;
            for (int worldX = minWorldX; worldX <= maxWorldX; worldX++) {
                double dx = (worldX + 0.5 - centerX) * invHorizontal;
                double horizontal = dx * dx + dz2;
                if (horizontal >= 1.0) {
                    continue;
                }
                int localX = worldX - chunkMinX;
                int localZ = worldZ - chunkMinZ;
                for (int y = minCarveY; y <= maxCarveY; y++) {
                    double dy = (y + 0.5 - centerY) * invVertical;
                    if (horizontal + dy * dy >= 1.0) {
                        continue;
                    }
                    cursor.set(localX, y, localZ);
                    BlockState existing = chunk.getBlockState(cursor);
                    if (isDeepCarverReplaceable(existing)) {
                        if (!budget.tryEdit()) {
                            return;
                        }
                        chunk.setBlockState(cursor, Blocks.AIR.defaultBlockState(), false);
                    }
                }
            }
        }
    }

    private static void carveUndergroundLakeEllipsoid(
        ChunkAccess chunk,
        double centerX,
        double centerY,
        double centerZ,
        double horizontalRadius,
        double verticalRadius,
        int lakeSurfaceY,
        int minY,
        int maxY,
        CaveCarveBudget budget
    ) {
        if (!budget.tryStartEllipsoid()) {
            return;
        }
        ChunkPos chunkPos = chunk.getPos();
        int chunkMinX = chunkPos.getMinBlockX();
        int chunkMinZ = chunkPos.getMinBlockZ();
        int minWorldX = Math.max(chunkMinX, (int) Math.floor(centerX - horizontalRadius - 1.0));
        int maxWorldX = Math.min(chunkMinX + 15, (int) Math.ceil(centerX + horizontalRadius + 1.0));
        int minWorldZ = Math.max(chunkMinZ, (int) Math.floor(centerZ - horizontalRadius - 1.0));
        int maxWorldZ = Math.min(chunkMinZ + 15, (int) Math.ceil(centerZ + horizontalRadius + 1.0));
        int minCarveY = Math.max(minY, (int) Math.floor(centerY - verticalRadius - 1.0));
        int maxCarveY = Math.min(maxY, (int) Math.ceil(centerY + verticalRadius + 1.0));
        if (minWorldX > maxWorldX || minWorldZ > maxWorldZ || minCarveY > maxCarveY) {
            return;
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        double invHorizontal = 1.0 / Math.max(0.001, horizontalRadius);
        double invVertical = 1.0 / Math.max(0.001, verticalRadius);
        for (int worldZ = minWorldZ; worldZ <= maxWorldZ; worldZ++) {
            double dz = (worldZ + 0.5 - centerZ) * invHorizontal;
            double dz2 = dz * dz;
            for (int worldX = minWorldX; worldX <= maxWorldX; worldX++) {
                double dx = (worldX + 0.5 - centerX) * invHorizontal;
                double horizontal = dx * dx + dz2;
                if (horizontal >= 1.0) {
                    continue;
                }
                int localX = worldX - chunkMinX;
                int localZ = worldZ - chunkMinZ;
                for (int y = minCarveY; y <= maxCarveY; y++) {
                    double dy = (y + 0.5 - centerY) * invVertical;
                    if (horizontal + dy * dy >= 1.0) {
                        continue;
                    }
                    cursor.set(localX, y, localZ);
                    BlockState existing = chunk.getBlockState(cursor);
                    if (!isDeepCarverReplaceable(existing)) {
                        continue;
                    }
                    if (!budget.tryEdit()) {
                        return;
                    }
                    chunk.setBlockState(cursor, y <= lakeSurfaceY ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState(), false);
                }
            }
        }
    }

    private static boolean isDeepCarverReplaceable(BlockState state) {
        return !state.isAir()
            && !state.is(Blocks.WATER)
            && !state.is(Blocks.LAVA)
            && !state.is(Blocks.BEDROCK);
    }


    private static final class CaveCarveBudget {
        private final int maxEllipsoids;
        private final int maxBlockEdits;
        private int ellipsoids;
        private int blockEdits;

        CaveCarveBudget(int maxEllipsoids, int maxBlockEdits) {
            this.maxEllipsoids = Math.max(0, maxEllipsoids);
            this.maxBlockEdits = Math.max(0, maxBlockEdits);
        }

        boolean tryStartEllipsoid() {
            if (ellipsoids >= maxEllipsoids || blockEdits >= maxBlockEdits) {
                return false;
            }
            ellipsoids++;
            return true;
        }

        boolean tryEdit() {
            if (blockEdits >= maxBlockEdits) {
                return false;
            }
            blockEdits++;
            return true;
        }

        boolean exhausted() {
            return ellipsoids >= maxEllipsoids || blockEdits >= maxBlockEdits;
        }
    }

    @Override
    public int getSeaLevel() {
        return seaLevelY;
    }

    @Override
    public int getMinY() {
        return minY;
    }

    @Override
    public int getGenDepth() {
        return genDepth;
    }

    @Override
    public int getBaseHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState random) {
        long startNanos = System.nanoTime();
        BaseColumnPlan plan = baseColumnPlan(x, z, level.getMinBuildHeight());
        boolean oceanFloor = type == Heightmap.Types.OCEAN_FLOOR || type == Heightmap.Types.OCEAN_FLOOR_WG;
        int top = !oceanFloor && plan.river().hasWater() ? plan.river().waterSurfaceY() : plan.river().terrainSurfaceY();
        int result = Math.clamp(top + 1, level.getMinBuildHeight(), level.getMaxBuildHeight());
        logTiming("getBaseHeight", new ChunkPos(Math.floorDiv(x, 16), Math.floorDiv(z, 16)), startNanos);
        return result;
    }

    @Override
    public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor height, RandomState random) {
        long startNanos = System.nanoTime();
        int minBuildY = height.getMinBuildHeight();
        BaseColumnPlan plan = baseColumnPlan(x, z, minBuildY);
        boolean steep = false;
        BlockState[] states = new BlockState[height.getHeight()];
        for (int i = 0; i < states.length; i++) {
            int y = minBuildY + i;
            states[i] = ChunkTerrainPlanner.columnStateFor(y, plan.river().terrainSurfaceY(), minBuildY, plan.surfaceRock(), plan.exposedSurfaceRock(), steep, plan.river(), plan.surfaceY(), 0, plan.vegetationClass(), seaLevelY);
        }
        logTiming("getBaseColumn", new ChunkPos(Math.floorDiv(x, 16), Math.floorDiv(z, 16)), startNanos);
        return new NoiseColumn(minBuildY, states);
    }

    private BaseColumnPlan baseColumnPlan(int x, int z, int minBuildY) {
        BaseQueryKey key = new BaseQueryKey(x, z, minBuildY);
        BaseColumnPlan cached = baseColumnCache.get(key);
        if (cached != null) {
            return cached;
        }
        long startNanos = System.nanoTime();
        RuntimeData runtime = data();
        BaseColumnPlan plan;
        if (FAST_BASE_HEIGHT_QUERIES && runtime != null) {
            plan = fastBaseColumnPlan(runtime, x, z, minBuildY);
            logBaseHeightQueryModeOnce("fast");
            logSlowBaseHeightQuery(x, z, startNanos, "fastBaseColumnPlan");
            BaseColumnPlan existing = baseColumnCache.putIfAbsent(key, plan);
            return existing == null ? plan : existing;
        }
        int surface = surfaceY(x, z);
        boolean hasHeightData = runtime != null && hasHeightData(runtime, null, x, z);
        int vegetation = hasHeightData ? sampleVegetationClass(runtime, x, z) : 0;
        RiverShape river = hasHeightData
            ? computeSurfaceWaterShape(runtime, null, x, z, surface, minBuildY, vegetation)
            : RiverShape.none(surface);
        BlockState surfaceRock = hasHeightData ? sampleSurfaceRock(runtime, x, z, surface) : defaultBaseRock(surface);
        BlockState exposedSurfaceRock = ChunkTerrainPlanner.exposedSurfaceRock(x, z, surfaceRock);
        plan = new BaseColumnPlan(surface, vegetation, river, surfaceRock, exposedSurfaceRock);
        logBaseHeightQueryModeOnce(runtime == null ? "fallback" : "full");
        logSlowBaseHeightQuery(x, z, startNanos, runtime == null ? "fallbackBaseColumnPlan" : "fullBaseColumnPlan");
        BaseColumnPlan existing = baseColumnCache.putIfAbsent(key, plan);
        return existing == null ? plan : existing;
    }

    private BaseColumnPlan fastBaseColumnPlan(RuntimeData data, int x, int z, int minBuildY) {
        int decimetres = data.height.sampleDecimetresOrNodata(x, z);
        BlockState surfaceRock = defaultBaseRock(seaLevelY);
        BlockState exposedSurfaceRock = ChunkTerrainPlanner.exposedSurfaceRock(x, z, surfaceRock);
        if (decimetres == R16HeightTileLayer.NODATA || decimetres <= 0) {
            int floorY = Math.max(minBuildY + 1, waterFloorY(data, null, x, z, oceanDeepFloorY()));
            RiverShape water = new RiverShape(true, true, floorY, seaLevelY, Blocks.GRAVEL.defaultBlockState());
            return new BaseColumnPlan(seaLevelY, 0, water, surfaceRock, exposedSurfaceRock);
        }
        int vegetation = sampleVegetationClass(data, x, z);
        if (vegetation == VEGETATION_FRESHWATER || riverReachIdAt(data, x, z) != 0) {
            int surface = computeSurfaceY(data, null, x, z);
            RiverShape water = computeSurfaceWaterShape(data, null, x, z, surface, minBuildY, vegetation);
            return new BaseColumnPlan(surface, vegetation, water, surfaceRock, exposedSurfaceRock);
        }
        int surface = seaLevelY + Math.round((float) fastShapedHeightMetres(decimetres / 10.0));
        return new BaseColumnPlan(surface, 0, RiverShape.none(surface), defaultBaseRock(surface), ChunkTerrainPlanner.exposedSurfaceRock(x, z, defaultBaseRock(surface)));
    }

    private double fastShapedHeightMetres(double metres) {
        double highlandWeight = smoothstep((metres - highlandStartMetres) / (highlandFullMetres - highlandStartMetres));
        double lowlandWeight = metres <= 0.0 ? 1.0 : 1.0 - Math.clamp(metres / lowlandCeilingMetres, 0.0, 1.0);
        double scale = heightScale + lowlandExtraScale * lowlandWeight;
        scale = lerp(scale, highlandScale, highlandWeight);
        return metres * scale;
    }

    private static void logBaseHeightQueryModeOnce(String mode) {
        if (!DEBUG_BASE_HEIGHT_QUERIES && !BASE_HEIGHT_QUERY_MODE_LOGGED.compareAndSet(false, true)) {
            return;
        }
        if (DEBUG_BASE_HEIGHT_QUERIES || BASE_HEIGHT_QUERY_MODE_LOGGED.get()) {
            UkGeoMod.LOGGER.info(
                "UKGeo base height query mode={} fastEnabled={} slowWarnMs={} cacheEntries={}",
                mode,
                FAST_BASE_HEIGHT_QUERIES,
                SLOW_BASE_HEIGHT_QUERY_WARN_MS,
                MAX_BASE_COLUMN_CACHE
            );
        }
    }

    private static void logSlowBaseHeightQuery(int x, int z, long startNanos, String label) {
        long elapsedNanos = System.nanoTime() - startNanos;
        if (SLOW_BASE_HEIGHT_QUERY_WARN_MS > 0L && elapsedNanos >= SLOW_BASE_HEIGHT_QUERY_WARN_MS * 1_000_000L) {
            UkGeoMod.LOGGER.warn(
                "UKGeo slow base height query {} x={} z={} elapsed={}ms threshold={}ms",
                label,
                x,
                z,
                elapsedNanos / 1_000_000.0,
                SLOW_BASE_HEIGHT_QUERY_WARN_MS
            );
        }
    }

    @Override
    public void addDebugScreenInfo(List<String> info, RandomState random, BlockPos pos) {
        info.add("UKGeo surface: " + surfaceY(pos.getX(), pos.getZ()));
    }

    record RuntimeData(
        TileManifest manifest,
        R16HeightTileLayer height,
        U8OreTileLayer surfaceLayer,
        U8OreTileLayer vegetationLayer,
        U8OreTileLayer greennessLayer,
        U8OreTileLayer biomeRegionLayer,
        U8OreTileLayer riverLayer,
        U8OreTileLayer riverOrderLayer,
        U8OreTileLayer riverHalfWidthLayer,
        U8OreTileLayer riverDistanceLayer,
        U8OreTileLayer riverNearestHalfWidthLayer,
        U32TileLayer riverReachIdLayer,
        U16TileLayer riverStationIdLayer,
        R16IntTileLayer riverWaterYLayer,
        U8OreTileLayer riverFlowAzimuthLayer,
        boolean riverStationsEnabled,
        Map<String, U8OreTileLayer> oreLayers,
        List<OreDefinition> ores
    ) {
    }

    /**
     * @param tidalBed   sea water in a tidal river: planned like the sea, on a river's bed block
     * @param riverShare how far this water is a river: 0 in real lakes and the open sea. Caves stay out of that much of the
     *                   ground right below the bed.
     */
    public record RiverShape(
        boolean hasWater,
        boolean influenced,
        int terrainSurfaceY,
        int waterSurfaceY,
        BlockState floorMaterial,
        boolean lake,
        boolean tidalBed,
        float riverShare
    ) {
        public RiverShape(boolean hasWater, boolean influenced, int terrainSurfaceY, int waterSurfaceY, BlockState floorMaterial) {
            this(hasWater, influenced, terrainSurfaceY, waterSurfaceY, floorMaterial, false);
        }

        public RiverShape(boolean hasWater, boolean influenced, int terrainSurfaceY, int waterSurfaceY, BlockState floorMaterial, boolean lake) {
            this(hasWater, influenced, terrainSurfaceY, waterSurfaceY, floorMaterial, lake, false, hasWater && !lake ? 1.0f : 0.0f);
        }

        static RiverShape tidalBed(int surfaceY, BlockState floor, double riverShare) {
            return new RiverShape(false, false, surfaceY, surfaceY, floor, false, true, (float) riverShare);
        }

        static RiverShape none(int surfaceY) {
            return new RiverShape(false, false, surfaceY, surfaceY, Blocks.GRAVEL.defaultBlockState(), false);
        }

        static RiverShape lakeBody(int bedY, int waterY, BlockState floor, double riverShare) {
            return new RiverShape(true, true, bedY, waterY, floor, true, false, (float) riverShare);
        }

        RiverShape withBedAndWater(int bedY, int waterY) {
            return new RiverShape(true, influenced, bedY, waterY, floorMaterial, lake, tidalBed, riverShare);
        }
    }

    record RiverDistance(double blocks, int score, int halfWidth, int nearestX, int nearestZ) {
        static RiverDistance none() {
            return new RiverDistance(Double.POSITIVE_INFINITY, 0, 0, 0, 0);
        }

        boolean found() {
            return score > 0;
        }
    }

    record LakeDistance(double blocks, int waterSurfaceY) {
        static LakeDistance none() {
            return new LakeDistance(Double.POSITIVE_INFINITY, Integer.MIN_VALUE);
        }

        boolean found() {
            return waterSurfaceY != Integer.MIN_VALUE;
        }
    }

    private record WaterDistance(double blocks) {
    }

    private record LandDistance(double blocks) {
    }

    private record DistanceSample(double blocks) {
    }

    private record BlockStatePair(BlockState normal, BlockState deepslate) {
    }

    private record OptionalBlock(BlockState state) {
    }

    private record OriginOreKey(int originChunkX, int originChunkZ, String oreName) {
    }

    private record OreRegionKey(int regionRx, int regionRz, String oreName) {
    }

    /** Compact packed origin-chunk list for one region+ore bucket. */
    private static final class OriginChunkList {
        private long[] packed = new long[4];
        private int size;

        synchronized void add(long originPacked) {
            for (int i = 0; i < size; i++) {
                if (packed[i] == originPacked) {
                    return;
                }
            }
            if (size == packed.length) {
                packed = java.util.Arrays.copyOf(packed, size << 1);
            }
            packed[size++] = originPacked;
        }

        synchronized long[] snapshot() {
            return size == 0 ? new long[0] : java.util.Arrays.copyOf(packed, size);
        }
    }

    private record VeinPlan(
        double startX,
        double startY,
        double startZ,
        double angle,
        double pitch,
        double phase,
        int length,
        double radiusScale,
        int branchAt,
        double branchAngle,
        double branchPitch,
        int branchLength
    ) {
    }

    /**
     * Terrain-independent vein slice centers for one origin chunk + ore.
     * Parallel arrays of ellipsoid slices; XZ AABB enables cheap target-chunk reject.
     */
    private record OreSliceBag(
        double[] centerX,
        double[] centerY,
        double[] centerZ,
        double[] horizontalRadius,
        double[] verticalRadius,
        long[] salt,
        int minX,
        int maxX,
        int minZ,
        int maxZ,
        int veinCount
    ) {
        boolean isEmpty() {
            return centerX.length == 0;
        }

        boolean mayOverlapChunk(int chunkMinX, int chunkMinZ) {
            return maxX >= chunkMinX && minX <= chunkMinX + 15
                && maxZ >= chunkMinZ && minZ <= chunkMinZ + 15;
        }
    }

    /** Grows slice parallel arrays while walking vein paths (no voxel expansion). */
    private static final class OreSliceCollector {
        private double[] centerX = new double[64];
        private double[] centerY = new double[64];
        private double[] centerZ = new double[64];
        private double[] horizontalRadius = new double[64];
        private double[] verticalRadius = new double[64];
        private long[] salt = new long[64];
        private int size;
        private int minX = Integer.MAX_VALUE;
        private int maxX = Integer.MIN_VALUE;
        private int minZ = Integer.MAX_VALUE;
        private int maxZ = Integer.MIN_VALUE;

        void add(double x, double y, double z, double hRadius, double vRadius, long sliceSalt) {
            if (size == centerX.length) {
                int n = size << 1;
                centerX = java.util.Arrays.copyOf(centerX, n);
                centerY = java.util.Arrays.copyOf(centerY, n);
                centerZ = java.util.Arrays.copyOf(centerZ, n);
                horizontalRadius = java.util.Arrays.copyOf(horizontalRadius, n);
                verticalRadius = java.util.Arrays.copyOf(verticalRadius, n);
                salt = java.util.Arrays.copyOf(salt, n);
            }
            centerX[size] = x;
            centerY[size] = y;
            centerZ[size] = z;
            horizontalRadius[size] = hRadius;
            verticalRadius[size] = vRadius;
            salt[size] = sliceSalt;
            size++;
            int sliceMinX = (int) Math.floor(x - hRadius);
            int sliceMaxX = (int) Math.ceil(x + hRadius);
            int sliceMinZ = (int) Math.floor(z - hRadius);
            int sliceMaxZ = (int) Math.ceil(z + hRadius);
            if (sliceMinX < minX) minX = sliceMinX;
            if (sliceMaxX > maxX) maxX = sliceMaxX;
            if (sliceMinZ < minZ) minZ = sliceMinZ;
            if (sliceMaxZ > maxZ) maxZ = sliceMaxZ;
        }

        OreSliceBag toBag(int veinCount) {
            if (size == 0) {
                return EMPTY_ORE_SLICE_BAG;
            }
            return new OreSliceBag(
                java.util.Arrays.copyOf(centerX, size),
                java.util.Arrays.copyOf(centerY, size),
                java.util.Arrays.copyOf(centerZ, size),
                java.util.Arrays.copyOf(horizontalRadius, size),
                java.util.Arrays.copyOf(verticalRadius, size),
                java.util.Arrays.copyOf(salt, size),
                minX, maxX, minZ, maxZ,
                veinCount
            );
        }
    }

    /** Chunk-local ore occupancy: BitSet over packed localX/localZ/y — cheaper than HashSet<Long> under dense mineral fills. */
    private static final class OreSeenSet {
        private final int minY;
        private final BitSet bits;

        OreSeenSet(int minY, int maxY) {
            this.minY = minY;
            int ySpan = Math.max(1, maxY - minY + 1);
            this.bits = new BitSet(ySpan << 8);
        }

        boolean add(int localX, int y, int localZ) {
            int yi = y - minY;
            if (yi < 0) {
                return false;
            }
            int index = (yi << 8) | (localX << 4) | localZ;
            if (bits.get(index)) {
                return false;
            }
            bits.set(index);
            return true;
        }
    }
}
