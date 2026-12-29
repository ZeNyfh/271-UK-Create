package com.ukgeo.worldgen;

import java.io.IOException;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.Fluids;

/**
 * Precomputes per-column terrain for one chunk on a background thread, then applies blocks in bulk.
 */
final class ChunkTerrainPlanner {
    private static final int CHUNK_SIZE = 16;
    private static final int BORDER = 4;
    /** How far (blocks) a column looks for lower ground to find its exposed cliff face. Must be <= BORDER. */
    static final int ROCK_FLOOR_RADIUS = 2;
    /** Deepest a cliff face shows its geology before plain stone (blocks below the terrain top). */
    static final int MAX_EXPOSED_GEOLOGY_DEPTH = 96;
    private static final int WATERBED_PROTECTION_DEPTH = 6;
    private static final boolean DEBUG_GEN_TIMINGS = Boolean.getBoolean("ukgeo.debugGenTimings");
    private static final boolean DEBUG_FULL_TIMING_SPAM = Boolean.getBoolean("ukgeo.debugTimingSpam");
    private static final boolean SLOW_PLAN_BREAKDOWN = !Boolean.getBoolean("ukgeo.disableSlowPlanBreakdown");
    private static final long SLOW_PLAN_WARN_MS = Long.getLong("ukgeo.slowPlanWarnMs", 500L);
    private static final boolean DEBUG_CAVES = Boolean.getBoolean("ukgeo.debugCaves");
    private static final boolean FAST_SECTION_WRITES = !Boolean.getBoolean("ukgeo.disableFastSectionWrites");
    private static final int DEBUG_CAVE_X = Integer.getInteger("ukgeo.debugCaveX", 0);
    private static final int DEBUG_CAVE_Z = Integer.getInteger("ukgeo.debugCaveZ", 0);
    private static final int DEBUG_CAVE_RADIUS = Integer.getInteger("ukgeo.debugCaveRadius", 0);
    private static final boolean ENABLE_PARALLEL_CHUNK_PLANNING = Boolean.getBoolean("ukgeo.enableParallelChunkPlanning");
    /**
     * Escape hatch: keep nested within-chunk FJP even under a multi-thread dedicated plan pool.
     * Default off — nested {@code submit().join()} collapses effective planners to
     * {@link #PARALLEL_CHUNK_PLANNING_THREADS} and inflates {@code planQueue} under Chunky.
     */
    private static final boolean FORCE_PARALLEL_CHUNK_PLANNING = Boolean.getBoolean("ukgeo.forceParallelChunkPlanning");
    private static final boolean ASYNC_DEDICATED_PLAN_POOL =
        Boolean.getBoolean("ukgeo.asyncChunkPlanning") && Boolean.getBoolean("ukgeo.useDedicatedPlanPool");
    private static final int CONFIGURED_PLAN_THREADS = Math.max(1, Integer.getInteger(
        "ukgeo.planThreads",
        Math.max(4, Runtime.getRuntime().availableProcessors() - 1)
    ));
    private static final int PARALLEL_CHUNK_PLANNING_THREADS = Math.max(1, Integer.getInteger(
        "ukgeo.parallelChunkPlanningThreads",
        Math.max(1, Runtime.getRuntime().availableProcessors() / 2)
    ));
    private static final int PARALLEL_SURFACE_GRID_THRESHOLD = Integer.getInteger("ukgeo.parallelSurfaceGridThreshold", 256);
    private static final int PARALLEL_COLUMN_THRESHOLD = Integer.getInteger("ukgeo.parallelColumnThreshold", 128);
    private static final int MINERAL_DEPOSIT_SURFACE_DEPTH = Math.max(12, Integer.getInteger("ukgeo.mineralDepositSurfaceDepth", 72));
    private static final boolean NESTED_CHUNK_PARALLELISM = resolveNestedChunkParallelism();
    /**
     * When false ({@code -Dukgeo.floodNeighborChunks=false}), skip a498be cross-chunk neighbor
     * flood / world-queue enqueue. Same-chunk planned-water BFS and dry-neighbor surface-open
     * air seeds still run. Default true preserves current river look.
     */
    /** Far flood stays well inside the CARVERS region (STRUCTURE_STARTS radius 8). */
    private static final int FAR_FLOOD_RADIUS = 6;
    private static final boolean FLOOD_NEIGHBOR_CHUNKS =
        !"false".equalsIgnoreCase(System.getProperty("ukgeo.floodNeighborChunks", "true"));
    private static final ForkJoinPool PLANNING_POOL = NESTED_CHUNK_PARALLELISM
        ? new ForkJoinPool(PARALLEL_CHUNK_PLANNING_THREADS)
        : null;
    private static final AtomicBoolean PARALLEL_MODE_LOGGED = new AtomicBoolean();
    private static final AtomicBoolean FLOOD_NEIGHBOR_CHUNKS_LOGGED = new AtomicBoolean();

    private static boolean resolveNestedChunkParallelism() {
        if (!ENABLE_PARALLEL_CHUNK_PLANNING || PARALLEL_CHUNK_PLANNING_THREADS <= 1) {
            return false;
        }
        if (FORCE_PARALLEL_CHUNK_PLANNING) {
            return true;
        }
        // Dedicated multi-thread plan pool already provides chunk-level concurrency. Nested
        // FJP.submit().join() from those FixedThreadPool workers blocks each plan thread while
        // all plans share PARALLEL_CHUNK_PLANNING_THREADS FJP workers → planQueue explodes.
        if (ASYNC_DEDICATED_PLAN_POOL && CONFIGURED_PLAN_THREADS > 1) {
            return false;
        }
        return true;
    }

    private ChunkTerrainPlanner() {
    }

    static Plan compute(UkGeoChunkGenerator generator, UkGeoChunkGenerator.RuntimeData data, ChunkAccess chunk) throws IOException {
        long startNanos = System.nanoTime();
        boolean detailed = TileIoMetrics.ENABLED;
        ChunkLifecycleMetrics.WaterPlanStats waterStats = detailed ? new ChunkLifecycleMetrics.WaterPlanStats() : null;
        int chunkMinX = chunk.getPos().getMinBlockX();
        int chunkMinZ = chunk.getPos().getMinBlockZ();
        int minBuildY = chunk.getMinBuildHeight();
        int maxBuildY = chunk.getMaxBuildHeight() - 1;
        int margin = Math.max(generator.sampleMargin(), BORDER);
        long windowStartNanos = System.nanoTime();
        HeightTileWindow heightWindow = HeightTileWindow.forChunk(data.height(), data.manifest(), chunkMinX, chunkMinZ, margin);
        heightWindow.setLandSeedPolicy(generator.dryLandSeedPolicy());
        // Build land / ocean-floor EDTs once before surface/water loops so nested (or future)
        // parallel cells do not stampede synchronized(ensure*DistanceField).
        heightWindow.warmDistanceFields();
        long windowElapsedNanos = System.nanoTime() - windowStartNanos;
        logTiming("HeightTileWindow.forChunk", chunk, windowStartNanos);

        logParallelModeOnce();
        UkGeoChunkGenerator.LazyRiverSearchIndex lazyRiverSearchIndex = generator.lazyRiverSearchIndex(data, chunkMinX, chunkMinZ);
        UkGeoChunkGenerator.ChunkLakeWindow chunkLakeWindow = generator.chunkLakeWindow(chunkMinX, chunkMinZ);
        UkGeoChunkGenerator.LazyCombinedWaterField lazyCombinedWaterField = generator.lazyCombinedWaterField(
            data, heightWindow, chunkMinX, chunkMinZ, chunkLakeWindow, lazyRiverSearchIndex
        );

        long surfaceStartNanos = System.nanoTime();
        int gridSize = CHUNK_SIZE + BORDER * 2;
        int[] surfaceGrid = new int[gridSize * gridSize];
        boolean parallelGrid = shouldParallelize(gridSize * gridSize, PARALLEL_SURFACE_GRID_THRESHOLD);
        if (parallelGrid || !detailed) {
            forEachPlanningCell(gridSize * gridSize, PARALLEL_SURFACE_GRID_THRESHOLD, index -> {
                int gz = index / gridSize;
                int gx = index - gz * gridSize;
                int worldX = chunkMinX + gx - BORDER;
                int worldZ = chunkMinZ + gz - BORDER;
                if (detailed) {
                    ChunkLifecycleMetrics.WaterPlanStats localStats = new ChunkLifecycleMetrics.WaterPlanStats();
                    UkGeoChunkGenerator.WaterPlanStatsScope.set(localStats);
                    try {
                        surfaceGrid[index] = generator.computeSurfaceYWithoutRiverBeds(data, heightWindow, worldX, worldZ);
                    } finally {
                        UkGeoChunkGenerator.WaterPlanStatsScope.clear();
                        generator.perf.recordWaterPlanStats(localStats);
                    }
                } else {
                    surfaceGrid[index] = generator.computeSurfaceYWithoutRiverBeds(data, heightWindow, worldX, worldZ);
                }
            });
        } else {
            UkGeoChunkGenerator.WaterPlanStatsScope.set(waterStats);
            try {
                for (int index = 0; index < gridSize * gridSize; index++) {
                    int gz = index / gridSize;
                    int gx = index - gz * gridSize;
                    int worldX = chunkMinX + gx - BORDER;
                    int worldZ = chunkMinZ + gz - BORDER;
                    surfaceGrid[index] = generator.computeSurfaceYWithoutRiverBeds(data, heightWindow, worldX, worldZ);
                }
            } finally {
                UkGeoChunkGenerator.WaterPlanStatsScope.clear();
            }
        }
        int[] undespikedGrid = surfaceGrid.clone();
        int[] wideBedGrid = generator.withRiverBeds(data, heightWindow, undespikedGrid, gridSize, chunkMinX - BORDER, chunkMinZ - BORDER);
        int[] caveCornerSurfaceY = buildCaveCornerSurfaceY(wideBedGrid, gridSize);
        long beachCheckStartNanos = detailed ? System.nanoTime() : 0L;
        // Beach rules read the undespiked surface: despiking skips the grid rim, so only raw
        // heights are identical in every chunk that samples a column.
        int[] rawSurfaceGrid = generator.beachWaterMayExist(data, heightWindow, chunkMinX, chunkMinZ, chunkLakeWindow)
            ? undespikedGrid
            : null;
        long beachCheckNanos = detailed ? System.nanoTime() - beachCheckStartNanos : 0L;
        long despikeStartNanos = detailed ? System.nanoTime() : 0L;
        despikeShoreGrid(surfaceGrid, gridSize, generator.seaLevel());
        if (wideBedGrid != undespikedGrid) {
            for (int index = 0; index < surfaceGrid.length; index++) {
                if (wideBedGrid[index] != undespikedGrid[index]) {
                    surfaceGrid[index] = wideBedGrid[index];
                }
            }
        }
        if (detailed) {
            waterStats.surfaceDespikeNanos += Math.max(0L, System.nanoTime() - despikeStartNanos);
        }
        boolean[] steepFlags = new boolean[CHUNK_SIZE * CHUNK_SIZE];
        int seaLevelY = generator.seaLevel();
        for (int index = 0; index < steepFlags.length; index++) {
            int localZ = index / CHUNK_SIZE;
            int localX = index - localZ * CHUNK_SIZE;
            steepFlags[index] = isSteep(surfaceGrid, gridSize, localX + BORDER, localZ + BORDER, seaLevelY);
        }
        int[] rockFloorY = buildRockFloorY(surfaceGrid, gridSize);
        int[] turfFloorY = data.greennessLayer() == null ? null : buildTurfFloorY(surfaceGrid, gridSize);
        long beachStartNanos = detailed ? System.nanoTime() : 0L;
        int[] beachDepths = rawSurfaceGrid == null
            ? null
            : generator.planBeachSandDepths(lazyCombinedWaterField, chunkMinX, chunkMinZ, rawSurfaceGrid, steepFlags, waterStats);
        if (detailed) {
            waterStats.beachPlanNanos += beachCheckNanos + Math.max(0L, System.nanoTime() - beachStartNanos);
            waterStats.beachChunks++;
            if (rawSurfaceGrid != null) {
                waterStats.beachFieldChunks++;
            }
        }
        long surfaceElapsedNanos = System.nanoTime() - surfaceStartNanos;
        logTiming("ChunkTerrainPlanner.surfaceGrid", chunk, surfaceStartNanos);

        long waterStartNanos = System.nanoTime();
        ColumnPlan[] columns = new ColumnPlan[CHUNK_SIZE * CHUNK_SIZE];
        if (shouldParallelize(CHUNK_SIZE * CHUNK_SIZE, PARALLEL_COLUMN_THRESHOLD)) {
            forEachPlanningCell(CHUNK_SIZE * CHUNK_SIZE, PARALLEL_COLUMN_THRESHOLD, index -> {
                ChunkLifecycleMetrics.WaterPlanStats localStats = detailed ? new ChunkLifecycleMetrics.WaterPlanStats() : null;
                planColumn(generator, data, heightWindow, columns, surfaceGrid, gridSize, chunkMinX, chunkMinZ, minBuildY, maxBuildY, steepFlags, beachDepths, index, new UkGeoChunkGenerator.WaterShapeCache(lazyRiverSearchIndex, chunkLakeWindow, lazyCombinedWaterField, localStats));
                if (localStats != null) {
                    generator.perf.recordWaterPlanStats(localStats);
                }
            });
        } else {
            UkGeoChunkGenerator.WaterShapeCache waterShapeCache = new UkGeoChunkGenerator.WaterShapeCache(lazyRiverSearchIndex, chunkLakeWindow, lazyCombinedWaterField, waterStats);
            for (int index = 0; index < CHUNK_SIZE * CHUNK_SIZE; index++) {
                planColumn(generator, data, heightWindow, columns, surfaceGrid, gridSize, chunkMinX, chunkMinZ, minBuildY, maxBuildY, steepFlags, beachDepths, index, waterShapeCache);
            }
        }
        long waterElapsedNanos = System.nanoTime() - waterStartNanos;
        logTiming("ChunkTerrainPlanner.waterPlanning", chunk, waterStartNanos);
        // Baked station water Y is authoritative. Do not call fitWaterToBanks*
        // or levelGentleReachWater; the local ±1 median smooth softens station noise.
        long finishWaterStartNanos = detailed ? System.nanoTime() : 0L;
        finishWaterPlanning(columns, minBuildY, maxBuildY);
        containWaterBelowDryNeighbors(columns, generator.seaLevel(), minBuildY, maxBuildY);
        if (detailed) {
            waterStats.finishWaterPlanningNanos += Math.max(0L, System.nanoTime() - finishWaterStartNanos);
            lazyRiverSearchIndex.finishChunk(waterStats);
            generator.perf.recordWaterPlanStats(waterStats);
        }
        long oreStartNanos = System.nanoTime();
        Plan plan = new Plan(columns, generator.buildOrePlacements(data, chunk, columns), generator.seaLevel(), caveCornerSurfaceY, rockFloorY, turfFloorY,
            generator.riverBankDepths(data, columns, chunkMinX, chunkMinZ, lazyCombinedWaterField, waterStats));
        long oreElapsedNanos = System.nanoTime() - oreStartNanos;
        logTiming("ChunkTerrainPlanner.orePlanning", chunk, oreStartNanos);
        long totalElapsedNanos = System.nanoTime() - startNanos;
        logTiming("ChunkTerrainPlanner.compute", chunk, startNanos);
        generator.recordPlanStageTimings(
            windowElapsedNanos,
            surfaceElapsedNanos,
            waterElapsedNanos,
            oreElapsedNanos,
            totalElapsedNanos
        );
        logSlowPlanBreakdown(chunk, windowElapsedNanos, surfaceElapsedNanos, waterElapsedNanos, oreElapsedNanos, totalElapsedNanos);
        return plan;
    }

    static void finishWaterPlanning(ColumnPlan[] columns, int minBuildY, int maxBuildY) {
        // Dry banks already have a world-distance profile from RiverStationColumn.
        // Re-cutting per wet neighbour stacks incision; estimating distance from the
        // carved height then raises isolated blocks and depends on chunk boundaries.
        smoothRiverBedsInComponents(columns, minBuildY, maxBuildY);
        smoothRiverWaterSurfacesLocally(columns, minBuildY, maxBuildY);
    }

    // Still water may not top a dry bank, and at a step the upper column's water flows into the lower one
    // at its own height, so it may not top the lower column's banks either (else it spills sideways).
    // shortcut: only in-chunk neighbours are checked, extend via neighbour plans if spills show on chunk borders.
    static void containWaterBelowDryNeighbors(ColumnPlan[] columns, int seaLevelY, int minBuildY, int maxBuildY) {
        int[] dryMin = new int[columns.length];
        boolean[] wet = new boolean[columns.length];
        for (int index = 0; index < columns.length; index++) {
            wet[index] = plannedWaterSurfaceY(columns[index], seaLevelY) != Integer.MIN_VALUE;
        }
        for (int index = 0; index < columns.length; index++) {
            int min = Integer.MAX_VALUE;
            for (int d = 0; d < 4; d++) {
                int n = neighborIndex(index, d);
                if (n >= 0 && !wet[n]) {
                    min = Math.min(min, columns[n].terrainTop());
                }
            }
            dryMin[index] = min;
        }
        for (int index = 0; index < columns.length; index++) {
            ColumnPlan column = columns[index];
            if (!column.river().hasWater()) {
                continue;
            }
            int waterY = column.river().waterSurfaceY();
            long cap = dryMin[index];
            for (int d = 0; d < 4; d++) {
                int n = neighborIndex(index, d);
                if (n >= 0 && wet[n]) {
                    cap = Math.min(cap, dryMin[n]);
                }
            }
            if (cap < waterY && cap > minBuildY + 1) {
                int limit = (int) cap;
                columns[index] = withRiverBedAndWater(
                    column, Math.min(column.terrainTop(), limit - 1), limit, minBuildY, maxBuildY
                );
            }
        }
    }

    private static int neighborIndex(int index, int d) {
        int nx = localX(index) + (d == 0 ? 1 : d == 1 ? -1 : 0);
        int nz = localZ(index) + (d == 2 ? 1 : d == 3 ? -1 : 0);
        return nx < 0 || nz < 0 || nx >= CHUNK_SIZE || nz >= CHUNK_SIZE ? -1 : nz * CHUNK_SIZE + nx;
    }

    private static void logSlowPlanBreakdown(
        ChunkAccess chunk,
        long windowElapsedNanos,
        long surfaceElapsedNanos,
        long waterElapsedNanos,
        long oreElapsedNanos,
        long totalElapsedNanos
    ) {
        if (!SLOW_PLAN_BREAKDOWN || SLOW_PLAN_WARN_MS <= 0L || totalElapsedNanos < SLOW_PLAN_WARN_MS * 1_000_000L) {
            return;
        }
        long accountedNanos = windowElapsedNanos + surfaceElapsedNanos + waterElapsedNanos + oreElapsedNanos;
        long otherNanos = Math.max(0L, totalElapsedNanos - accountedNanos);
        UkGeoMod.LOGGER.warn(
            "UKGeo slow plan breakdown chunk {} heightWindow={}ms surfaceGrid={}ms waterPlanning={}ms orePlanning={}ms other={}ms total={}ms",
            chunk.getPos(),
            nanosToMillis(windowElapsedNanos),
            nanosToMillis(surfaceElapsedNanos),
            nanosToMillis(waterElapsedNanos),
            nanosToMillis(oreElapsedNanos),
            nanosToMillis(otherNanos),
            nanosToMillis(totalElapsedNanos)
        );
    }


    private static void planColumn(
        UkGeoChunkGenerator generator,
        UkGeoChunkGenerator.RuntimeData data,
        HeightTileWindow heightWindow,
        ColumnPlan[] columns,
        int[] surfaceGrid,
        int gridSize,
        int chunkMinX,
        int chunkMinZ,
        int minBuildY,
        int maxBuildY,
        boolean[] steepFlags,
        int[] beachDepths,
        int index,
        UkGeoChunkGenerator.WaterShapeCache waterShapeCache
    ) {
        int localZ = index / CHUNK_SIZE;
        int localX = index - localZ * CHUNK_SIZE;
        int worldX = chunkMinX + localX;
        int worldZ = chunkMinZ + localZ;
        int surfaceY = surfaceGrid[(localZ + BORDER) * gridSize + (localX + BORDER)];
        boolean hasHeightData = generator.hasHeightData(data, heightWindow, worldX, worldZ);
        boolean steep = steepFlags[index];
        int beachSandDepth = beachDepths == null ? 0 : beachDepths[index];
        int vegetationClass = hasHeightData ? generator.sampleVegetationClass(data, worldX, worldZ) : 0;
        UkGeoChunkGenerator.RiverShape river = hasHeightData
            ? generator.computeSurfaceWaterShape(data, heightWindow, worldX, worldZ, surfaceY, minBuildY, vegetationClass, waterShapeCache)
            : UkGeoChunkGenerator.RiverShape.none(surfaceY);
        if (!river.hasWater() && !river.influenced() && river.terrainSurfaceY() < generator.seaLevel()) {
            river = generator.withTidalBed(data, worldX, worldZ, river);
        }
        int terrainTop = river.terrainSurfaceY();
        int top = Math.clamp(surfaceY, minBuildY + 1, maxBuildY);
        int columnTop = Math.clamp(
            Math.max(Math.max(top, generator.seaLevel()), Math.max(terrainTop + 1, river.waterSurfaceY())),
            minBuildY,
            maxBuildY
        );
        BlockState surfaceRock = hasHeightData ? generator.sampleSurfaceRock(data, worldX, worldZ, terrainTop) : generator.defaultBaseRock(terrainTop);
        BlockState exposedSurfaceRock = exposedSurfaceRock(worldX, worldZ, surfaceRock);
        RockCover.Cover cover = hasHeightData ? generator.groundCover(data, heightWindow, worldX, worldZ, vegetationClass) : null;
        if (cover != null) {
            // The real place decides, not the rock type or the in-game slope. Rock and turf are written like a
            // steep column, whose top block is exposedSurfaceRock.
            steep = steep || cover != RockCover.Cover.GRASS;
            exposedSurfaceRock = coverState(cover, surfaceRock);
        }
        columns[index] = new ColumnPlan(top, terrainTop, columnTop, steep, beachSandDepth, river, vegetationClass, surfaceRock, exposedSurfaceRock, hasHeightData);
    }

    private static boolean shouldParallelize(int cells, int threshold) {
        return NESTED_CHUNK_PARALLELISM && cells >= threshold;
    }

    private static void forEachPlanningCell(int cells, int threshold, IntConsumer action) {
        if (!shouldParallelize(cells, threshold) || PLANNING_POOL == null) {
            for (int i = 0; i < cells; i++) {
                action.accept(i);
            }
            return;
        }
        PLANNING_POOL.submit(() -> IntStream.range(0, cells).parallel().forEach(action)).join();
    }

    private static void logParallelModeOnce() {
        if (PARALLEL_MODE_LOGGED.compareAndSet(false, true)) {
            String nestedPolicy;
            if (!ENABLE_PARALLEL_CHUNK_PLANNING) {
                nestedPolicy = "flag_off";
            } else if (FORCE_PARALLEL_CHUNK_PLANNING) {
                nestedPolicy = "forced_on";
            } else if (ASYNC_DEDICATED_PLAN_POOL && CONFIGURED_PLAN_THREADS > 1) {
                nestedPolicy = "suppressed_dedicated_plan_pool";
            } else if (!NESTED_CHUNK_PARALLELISM) {
                nestedPolicy = "disabled";
            } else {
                nestedPolicy = "active";
            }
            UkGeoMod.LOGGER.info(
                "UKGeo planner parallelism: flag={} nested={} policy={} fjpThreads={} planThreads={} surfaceThreshold={} columnThreshold={}",
                ENABLE_PARALLEL_CHUNK_PLANNING,
                NESTED_CHUNK_PARALLELISM,
                nestedPolicy,
                PARALLEL_CHUNK_PLANNING_THREADS,
                CONFIGURED_PLAN_THREADS,
                PARALLEL_SURFACE_GRID_THRESHOLD,
                PARALLEL_COLUMN_THRESHOLD
            );
        }
    }

    static void apply(Plan plan, ChunkAccess chunk, CaveMask caveMask) {
        long startNanos = System.nanoTime();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int minBuildY = chunk.getMinBuildHeight();
        int chunkMinX = chunk.getPos().getMinBlockX();
        int chunkMinZ = chunk.getPos().getMinBlockZ();
        WaterProtection[] waterProtections = waterProtections(plan);
        LevelChunkSection[] sectionCache = FAST_SECTION_WRITES ? new LevelChunkSection[chunk.getSectionsCount()] : null;
        SectionWriteCursor sectionCursor = FAST_SECTION_WRITES ? new SectionWriteCursor() : null;
        long fillNanos = 0L;
        for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
            for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                ColumnPlan column = plan.columns[localZ * CHUNK_SIZE + localX];
                WaterProtection protection = waterProtections[localZ * CHUNK_SIZE + localX];
                int vanillaTop = caveMask.usesDelegate() ? reliableDelegateTop(chunk, cursor, localX, localZ, caveMask.delegateMinY(), caveMask.delegateMaxY()) : minBuildY;
                long fillStartNanos = DEBUG_GEN_TIMINGS ? System.nanoTime() : 0L;
                fillColumn(
                    chunk,
                    cursor,
                    sectionCache,
                    sectionCursor,
                    localX,
                    localZ,
                    chunkMinX + localX,
                    chunkMinZ + localZ,
                    minBuildY,
                    column,
                    protection,
                    plan.seaLevelY(),
                    caveMask,
                    vanillaTop,
                    plan.rockFloorY() == null ? Integer.MAX_VALUE : plan.rockFloorY()[localZ * CHUNK_SIZE + localX],
                    plan.turfFloorY() == null ? Integer.MAX_VALUE : plan.turfFloorY()[localZ * CHUNK_SIZE + localX]
                );
                if (DEBUG_GEN_TIMINGS) {
                    fillNanos += System.nanoTime() - fillStartNanos;
                }
            }
        }
        if (DEBUG_GEN_TIMINGS && DEBUG_FULL_TIMING_SPAM) {
            UkGeoMod.LOGGER.info("UKGeo timing chunk {} ChunkTerrainPlanner.fillColumn total={}ms", chunk.getPos(), nanosToMillis(fillNanos));
        }
        // Ores/mineral deposits must be part of the base terrain, not a late surface/decoration pass.
        // Placing them here means later carvers and structures can cut through or overwrite them,
        // preventing mineral blocks from appearing in the air inside generated structures.
        applyOres(plan, chunk, sectionCache, sectionCursor);
        chunk.setUnsaved(true);
        logTiming("ChunkTerrainPlanner.apply", chunk, startNanos);
    }

    private static int reliableDelegateTop(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        int localX,
        int localZ,
        int delegateMinY,
        int delegateMaxY
    ) {
        for (int y = delegateMaxY; y >= delegateMinY; y--) {
            BlockState state = chunk.getBlockState(cursor.set(localX, y, localZ));
            if (!state.isAir() && !state.is(Blocks.WATER) && !state.is(Blocks.LAVA)) {
                return y;
            }
        }
        return delegateMinY - 1;
    }

    /**
     * The beds and banks of rivers, taken before caves and ravines are carved so that {@link #restoreRiverGround} can
     * close what they open there.
     *
     * @return per column its blocks from {@link ColumnPlan#terrainTop} down, null where there is nothing to keep;
     *         or null if the chunk has no river ground
     */
    static BlockState[][] copyRiverGround(Plan plan, ChunkAccess chunk) {
        BlockState[][] ground = null;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int index = 0; index < plan.columns.length; index++) {
            ColumnPlan column = plan.columns[index];
            // Toward the open sea and in real lakes the kept ground thins out to nothing.
            int bed = Math.round(WATERBED_PROTECTION_DEPTH * column.river().riverShare());
            int bank = plan.riverBankDepths() == null ? 0 : plan.riverBankDepths()[index];
            int kept = Math.min(Math.max(bed, bank), column.terrainTop() - chunk.getMinBuildHeight());
            if (kept <= 0) {
                continue;
            }
            if (bank > 0) {
                // Where the bank thins out over a cave, its last layer must not be loose sand.
                while (kept < column.terrainTop() - chunk.getMinBuildHeight()
                    && chunk.getBlockState(cursor.set(localX(index), column.terrainTop() - kept + 1, localZ(index))).getBlock() instanceof FallingBlock) {
                    kept++;
                }
            }
            BlockState[] states = new BlockState[kept];
            for (int down = 0; down < kept; down++) {
                states[down] = chunk.getBlockState(cursor.set(localX(index), column.terrainTop() - down, localZ(index)));
            }
            if (ground == null) {
                ground = new BlockState[plan.columns.length][];
            }
            ground[index] = states;
        }
        return ground;
    }

    static void restoreRiverGround(Plan plan, ChunkAccess chunk, BlockState[][] ground) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int index = 0; index < ground.length; index++) {
            for (int down = 0; ground[index] != null && down < ground[index].length; down++) {
                BlockState state = ground[index][down];
                int y = plan.columns[index].terrainTop() - down;
                if (!state.isAir() && state.getFluidState().isEmpty()
                    && chunk.getBlockState(cursor.set(localX(index), y, localZ(index))) != state) {
                    setBlock(chunk, cursor, localX(index), y, localZ(index), state);
                }
            }
        }
    }

    static void enforceWaterColumns(Plan plan, ChunkAccess chunk) {
        enforceWaterColumns(plan, chunk, null);
    }

    /**
     * Solid for {@link #enforceWaterColumns} contact search: not air and no fluid
     * (matches the air / water / non-empty-fluid skip in the scan loop).
     */
    private static boolean isSolidContactCandidate(BlockState state) {
        return !state.isAir() && state.getFluidState().isEmpty();
    }

    /** Every column is plain sea (no river, floor below sea level): one flat, already-settled water plane. */
    static boolean isAllOpenOcean(Plan plan) {
        for (ColumnPlan column : plan.columns) {
            if (column.river().hasWater() || column.originalSurfaceY() >= plan.seaLevelY()) {
                return false;
            }
        }
        return true;
    }

    static void enforceWaterColumns(Plan plan, ChunkAccess chunk, WorldGenRegion region) {
        long startNanos = System.nanoTime();
        boolean anyPlannedWater = restoreWaterColumns(plan, chunk);
        if (isAllOpenOcean(plan)) {
            // Open ocean has one flat water plane: fill every cave below it like vanilla aquifers, no BFS.
            fillOpenOceanCaves(chunk, new BlockPos.MutableBlockPos(), chunk.getMinBuildHeight(), plan.seaLevelY());
        } else if (anyPlannedWater || region != null) {
            // No planned water and no neighbor region → flood cannot seed; skip BitSet/BFS entirely.
            floodSurfaceConnectedCaves(plan, chunk, region);
        }
        logTiming("ChunkTerrainPlanner.enforceWaterColumns", chunk, startNanos);
    }

    /**
     * Puts the planned river, lake and sea columns back, caves left alone. Decoration uses this: flooding there again,
     * without the neighbours, refilled pools the carver flood had drained and cut them off at the chunk edge.
     *
     * @return whether any column has planned water
     */
    static boolean restoreWaterColumns(Plan plan, ChunkAccess chunk) {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int minBuildY = chunk.getMinBuildHeight();
        boolean anyPlannedWater = false;
        for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
            for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                ColumnPlan column = plan.columns[localZ * CHUNK_SIZE + localX];
                int waterSurfaceY = plannedWaterSurfaceY(column, plan.seaLevelY());
                if (waterSurfaceY == Integer.MIN_VALUE) {
                    clearUnplannedSurfaceWater(chunk, cursor, localX, localZ, column.terrainTop());
                    continue;
                }
                anyPlannedWater = true;
                int solidContact = Math.max(minBuildY, column.terrainTop());
                boolean foundSolid = false;
                // Scan down for the highest solid at/below the water plane. Skip air-only /
                // fluid-only sections (ocean water columns) without per-block reads.
                for (int y = waterSurfaceY; y >= minBuildY + 1; ) {
                    int sectionIndex = chunk.getSectionIndex(y);
                    LevelChunkSection section = chunk.getSection(sectionIndex);
                    int sectionBottom = y & ~15;
                    int yEnd = Math.max(minBuildY + 1, sectionBottom);
                    if (section.hasOnlyAir() || !section.maybeHas(ChunkTerrainPlanner::isSolidContactCandidate)) {
                        y = sectionBottom - 1;
                        continue;
                    }
                    for (int sy = y; sy >= yEnd; sy--) {
                        BlockState existing = section.getBlockState(localX, sy & 15, localZ);
                        if (existing.isAir() || existing.is(Blocks.WATER) || !existing.getFluidState().isEmpty()) {
                            continue;
                        }
                        solidContact = sy;
                        foundSolid = true;
                        break;
                    }
                    if (foundSolid) {
                        break;
                    }
                    y = sectionBottom - 1;
                }
                if (!foundSolid) {
                    solidContact = minBuildY;
                }
                boolean riverBed = column.river().hasWater() || column.river().tidalBed();
                BlockState floor = riverBed ? column.river().floorMaterial() : Blocks.GRAVEL.defaultBlockState();
                if (floor == null || floor.isAir()) {
                    // Ocean-channel / open-ocean beds must stay solid; AIR would open a dry gap in the water column.
                    floor = Blocks.SAND.defaultBlockState();
                }
                if (riverBed) {
                    floor = keepBedFromFalling(chunk, cursor, localX, solidContact, localZ, minBuildY, floor);
                }
                if (solidContact >= minBuildY) {
                    setBlock(chunk, cursor, localX, solidContact, localZ, floor);
                }
                for (int y = solidContact + 1; y <= waterSurfaceY; y++) {
                    setBlock(chunk, cursor, localX, y, localZ, Blocks.WATER.defaultBlockState());
                }
                clearWaterAboveSurface(chunk, cursor, localX, localZ, waterSurfaceY);
            }
        }
        return anyPlannedWater;
    }

    /** Sand and gravel over a cave would drop into it: the bed's lower layer, then its top, get a block that stays. */
    private static BlockState keepBedFromFalling(
        ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int bedY, int localZ, int minBuildY, BlockState floor
    ) {
        if (bedY - 2 < minBuildY) {
            return floor;
        }
        BlockState below = chunk.getBlockState(cursor.set(localX, bedY - 1, localZ));
        if (!isSolidContactCandidate(below)) {
            return RiverBedBlocks.standing(floor);
        }
        BlockState standing = RiverBedBlocks.standing(below);
        if (standing != below && !isSolidContactCandidate(chunk.getBlockState(cursor.set(localX, bedY - 2, localZ)))) {
            setBlock(chunk, cursor, localX, bedY - 1, localZ, standing);
        }
        return floor;
    }

    static void fillOpenOceanCaves(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int minBuildY, int seaLevelY) {
        BlockState water = Blocks.WATER.defaultBlockState();
        for (int y = minBuildY + 1; y <= seaLevelY; ) {
            LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
            int yEnd = Math.min(seaLevelY, (y & ~15) + 15);
            if (section.maybeHas(BlockState::isAir)) {
                for (int sy = y; sy <= yEnd; sy++) {
                    for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
                        for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                            if (section.getBlockState(localX, sy & 15, localZ).isAir()) {
                                setBlock(chunk, cursor, localX, sy, localZ, water);
                            }
                        }
                    }
                }
            }
            y = yEnd + 1;
        }
    }

    /**
     * BFS-flood AIR connected to planned water so surface-opening caves/ravines intersecting
     * rivers/lakes/oceans fill up to the source water plane instead of staying dry under a water skin.
     * Also seeds surface-open dry columns next to water, and leaps one solid block horizontally.
     * When {@code region} is non-null, also seeds from neighbor-chunk edge water and may write
     * flooded water into loaded adjacent chunks.
     */
    static void floodSurfaceConnectedCaves(Plan plan, ChunkAccess chunk) {
        floodSurfaceConnectedCaves(plan, chunk, null);
    }

    static void floodSurfaceConnectedCaves(Plan plan, ChunkAccess chunk, WorldGenRegion region) {
        if (FLOOD_NEIGHBOR_CHUNKS_LOGGED.compareAndSet(false, true)) {
            UkGeoMod.LOGGER.info(
                "UKGeo floodSurfaceConnectedCaves neighbor flood enabled={}",
                FLOOD_NEIGHBOR_CHUNKS
            );
        }
        // A/B: disable expensive cross-chunk neighbor flood without removing same-chunk BFS.
        if (!FLOOD_NEIGHBOR_CHUNKS) {
            region = null;
        }
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos worldCursor = new BlockPos.MutableBlockPos();
        int minBuildY = chunk.getMinBuildHeight();
        int maxBuildY = chunk.getMaxBuildHeight();
        int chunkMinX = chunk.getPos().getMinBlockX();
        int chunkMinZ = chunk.getPos().getMinBlockZ();
        int originChunkX = chunk.getPos().x;
        int originChunkZ = chunk.getPos().z;
        int[] ceilings = new int[CHUNK_SIZE * CHUNK_SIZE];
        int maxPlannedCeiling = Integer.MIN_VALUE;
        for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
            for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                int ceiling = plannedWaterSurfaceY(
                    plan.columns[localZ * CHUNK_SIZE + localX],
                    plan.seaLevelY()
                );
                ceilings[localZ * CHUNK_SIZE + localX] = ceiling;
                if (ceiling != Integer.MIN_VALUE) {
                    maxPlannedCeiling = maxPlannedCeiling == Integer.MIN_VALUE
                        ? ceiling
                        : Math.max(maxPlannedCeiling, ceiling);
                }
            }
        }
        // No planned water and no neighbor region → nothing to seed.
        if (maxPlannedCeiling == Integer.MIN_VALUE && region == null) {
            return;
        }
        int neighborYHi = Math.min(
            maxBuildY - 1,
            maxPlannedCeiling == Integer.MIN_VALUE ? maxBuildY - 1 : maxPlannedCeiling
        );
        // Dry chunk + region: neighbor-edge seeding is the only work. Palette probe skips BitSet/BFS
        // when no border-band air exists or no loaded neighbor has water (bit-identical).
        if (maxPlannedCeiling == Integer.MIN_VALUE
            && !neighborEdgeMaySeed(chunk, region, minBuildY, maxBuildY, neighborYHi)) {
            return;
        }
        // Neighbor scannedTop can exceed planned ceiling by at most +32; size BitSet to that band.
        int visitMaxY;
        if (maxPlannedCeiling == Integer.MIN_VALUE) {
            visitMaxY = maxBuildY - 1;
        } else if (region == null) {
            visitMaxY = maxPlannedCeiling;
        } else {
            visitMaxY = Math.min(maxBuildY - 1, maxPlannedCeiling + 32);
        }
        BitSet visited = new BitSet(Math.max(1, (visitMaxY - minBuildY + 1) * CHUNK_SIZE * CHUNK_SIZE));
        LongFifo queue = new LongFifo();
        WorldFloodRing worldRing = region == null
            ? null
            : WorldFloodRing.create(region, originChunkX, originChunkZ, minBuildY, visitMaxY);
        // World queue holds (BlockPos.asLong, ceiling) pairs.
        LongFifo worldPosQueue = region == null ? null : new LongFifo();
        // Spill clamp: per-ceiling lowest y where cave water meets open-sky air; placed = (worldPos, ceiling).
        int[] leakY = new int[maxBuildY - minBuildY + 1];
        java.util.Arrays.fill(leakY, Integer.MAX_VALUE);
        LongFifo placed = new LongFifo();

        // Seed planned-water columns; skip sections that cannot contain water.
        if (maxPlannedCeiling != Integer.MIN_VALUE) {
            int sectionsCount = chunk.getSectionsCount();
            LevelChunkSection[] sections = new LevelChunkSection[sectionsCount];
            boolean[] sectionHasWater = new boolean[sectionsCount];
            for (int s = 0; s < sectionsCount; s++) {
                LevelChunkSection sec = chunk.getSection(s);
                sections[s] = sec;
                sectionHasWater[s] = !sec.hasOnlyAir() && sec.maybeHas(ChunkTerrainPlanner::isWaterBlockState);
            }
            for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
                for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                    int ceiling = ceilings[localZ * CHUNK_SIZE + localX];
                    if (ceiling == Integer.MIN_VALUE) {
                        continue;
                    }
                    int yLo = minBuildY + 1;
                    if (yLo > ceiling) {
                        continue;
                    }
                    int minSec = chunk.getSectionIndex(yLo);
                    int maxSec = chunk.getSectionIndex(ceiling);
                    for (int s = minSec; s <= maxSec; s++) {
                        if (!sectionHasWater[s]) {
                            continue;
                        }
                        int secBottom = chunk.getSectionYFromSectionIndex(s) << 4;
                        int yStart = Math.max(yLo, secBottom);
                        int yEnd = Math.min(ceiling, secBottom + 15);
                        LevelChunkSection sec = sections[s];
                        for (int y = yStart; y <= yEnd; y++) {
                            if (!sec.getBlockState(localX, y & 15, localZ).is(Blocks.WATER)) {
                                continue;
                            }
                            int idx = ((y - minBuildY) * CHUNK_SIZE + localZ) * CHUNK_SIZE + localX;
                            if (visited.get(idx)) {
                                continue;
                            }
                            visited.set(idx);
                            queue.add(packFloodNode(localX, y, localZ, ceiling));
                        }
                    }
                }
            }
        }
        // Surface-open air on dry columns next to planned water: seed flood up to neighbor plane.
        if (maxPlannedCeiling != Integer.MIN_VALUE) {
        for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
            for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                int index = localZ * CHUNK_SIZE + localX;
                if (ceilings[index] != Integer.MIN_VALUE) {
                    continue;
                }
                int neighborCeil = Integer.MIN_VALUE;
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dz == 0) {
                            continue;
                        }
                        int nx = localX + dx;
                        int nz = localZ + dz;
                        if (nx < 0 || nx >= CHUNK_SIZE || nz < 0 || nz >= CHUNK_SIZE) {
                            continue;
                        }
                        int nCeil = ceilings[nz * CHUNK_SIZE + nx];
                        if (nCeil != Integer.MIN_VALUE) {
                            neighborCeil = neighborCeil == Integer.MIN_VALUE ? nCeil : Math.max(neighborCeil, nCeil);
                        }
                    }
                }
                if (neighborCeil == Integer.MIN_VALUE) {
                    continue;
                }
                int terrainTop = plan.columns[index].terrainTop();
                for (int y = minBuildY + 1; y <= neighborCeil; y++) {
                    if (!chunk.getBlockState(cursor.set(localX, y, localZ)).isAir()) {
                        continue;
                    }
                    if (!isSurfaceOpenAir(chunk, cursor, localX, y, localZ, terrainTop)) {
                        continue;
                    }
                    int idx = ((y - minBuildY) * CHUNK_SIZE + localZ) * CHUNK_SIZE + localX;
                    if (visited.get(idx)) {
                        continue;
                    }
                    visited.set(idx);
                    setBlock(chunk, cursor, localX, y, localZ, Blocks.WATER.defaultBlockState());
                    queue.add(packFloodNode(localX, y, localZ, neighborCeil));
                }
            }
        }
        }
        // Seed from loaded neighbor-chunk edge water into this chunk's border air.
        if (region != null) {
            seedFloodFromNeighborEdgeWater(
                chunk,
                region,
                cursor,
                worldCursor,
                maxPlannedCeiling,
                minBuildY,
                maxBuildY,
                neighborYHi,
                chunkMinX,
                chunkMinZ,
                visited,
                queue
            );
        }
        // 4 cardinal + up/down + 4 horizontal diagonals so diagonal bank mouths connect.
        final int[] dx = {1, -1, 0, 0, 0, 0, 1, 1, -1, -1};
        final int[] dy = {0, 0, 0, 0, 1, -1, 0, 0, 0, 0};
        final int[] dz = {0, 0, 1, -1, 0, 0, 1, -1, 1, -1};
        while (!queue.isEmpty() || (worldPosQueue != null && !worldPosQueue.isEmpty())) {
            if (!queue.isEmpty()) {
                long node = queue.poll();
                int x = unpackFloodX(node);
                int y = unpackFloodY(node);
                int z = unpackFloodZ(node);
                int ceiling = unpackFloodCeiling(node);
                for (int i = 0; i < dx.length; i++) {
                    int nx = x + dx[i];
                    int ny = y + dy[i];
                    int nz = z + dz[i];
                    if (ny <= minBuildY || ny > ceiling || ny >= maxBuildY) {
                        continue;
                    }
                    if (nx < 0 || nx >= CHUNK_SIZE || nz < 0 || nz >= CHUNK_SIZE) {
                        if (region == null || worldPosQueue == null) {
                            continue;
                        }
                        enqueueWorldFlood(
                            worldRing, worldCursor, worldPosQueue,
                            chunkMinX + nx, ny, chunkMinZ + nz, ceiling, maxBuildY,
                            y <= plan.columns[z * CHUNK_SIZE + x].terrainTop(), leakY, placed
                        );
                        continue;
                    }
                    int idx = ((ny - minBuildY) * CHUNK_SIZE + nz) * CHUNK_SIZE + nx;
                    if (visited.get(idx)) {
                        continue;
                    }
                    BlockState state = chunk.getBlockState(cursor.set(nx, ny, nz));
                    if (state.is(Blocks.WATER)) {
                        visited.set(idx);
                        queue.add(packFloodNode(nx, ny, nz, ceiling));
                        continue;
                    }
                    if (!state.isAir()) {
                        // One-block solid leap (horizontal only): river | stone | air -> flood both.
                        if (dy[i] != 0
                            || state.is(Blocks.BEDROCK)
                            || !state.getFluidState().isEmpty()) {
                            continue;
                        }
                        int ax = x + 2 * dx[i];
                        int ay = y + 2 * dy[i];
                        int az = z + 2 * dz[i];
                        if (ax < 0 || ax >= CHUNK_SIZE || az < 0 || az >= CHUNK_SIZE) {
                            continue;
                        }
                        if (ay <= minBuildY || ay > ceiling || ay >= maxBuildY) {
                            continue;
                        }
                        if (!chunk.getBlockState(cursor.set(ax, ay, az)).isAir()
                            || isOpenSky(plan, ceilings, ax, ay, az)) {
                            continue;
                        }
                        visited.set(idx);
                        setBlock(chunk, cursor, nx, ny, nz, Blocks.WATER.defaultBlockState());
                        queue.add(packFloodNode(nx, ny, nz, ceiling));
                        recordPlaced(placed, chunkMinX + nx, ny, chunkMinZ + nz, ceiling);
                        int aidx = ((ay - minBuildY) * CHUNK_SIZE + az) * CHUNK_SIZE + ax;
                        if (!visited.get(aidx)) {
                            visited.set(aidx);
                            setBlock(chunk, cursor, ax, ay, az, Blocks.WATER.defaultBlockState());
                            queue.add(packFloodNode(ax, ay, az, ceiling));
                            recordPlaced(placed, chunkMinX + ax, ay, chunkMinZ + az, ceiling);
                        }
                        continue;
                    }
                    if (isOpenSky(plan, ceilings, nx, ny, nz)) {
                        if (y <= plan.columns[z * CHUNK_SIZE + x].terrainTop()) {
                            recordLeak(leakY, minBuildY, ceiling, ny); // cave water would spill here
                        }
                        continue;
                    }
                    visited.set(idx);
                    setBlock(chunk, cursor, nx, ny, nz, Blocks.WATER.defaultBlockState());
                    queue.add(packFloodNode(nx, ny, nz, ceiling));
                    recordPlaced(placed, chunkMinX + nx, ny, chunkMinZ + nz, ceiling);
                }
                continue;
            }
            // Drain world-queue (adjacent loaded chunks only).
            long wpos = worldPosQueue.poll();
            int ceiling = (int) worldPosQueue.poll();
            int wx = BlockPos.getX(wpos);
            int wy = BlockPos.getY(wpos);
            int wz = BlockPos.getZ(wpos);
            ChunkAccess srcChunk = worldRing.chunkAt(wx, wz);
            boolean srcCave = srcChunk != null
                && wy <= srcChunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, wx & 15, wz & 15);
            for (int i = 0; i < dx.length; i++) {
                int nx = wx + dx[i];
                int ny = wy + dy[i];
                int nz = wz + dz[i];
                if (ny <= minBuildY || ny > ceiling || ny >= maxBuildY) {
                    continue;
                }
                int localX = nx - chunkMinX;
                int localZ = nz - chunkMinZ;
                if (localX >= 0 && localX < CHUNK_SIZE && localZ >= 0 && localZ < CHUNK_SIZE) {
                    int idx = ((ny - minBuildY) * CHUNK_SIZE + localZ) * CHUNK_SIZE + localX;
                    if (visited.get(idx)) {
                        continue;
                    }
                    BlockState state = chunk.getBlockState(cursor.set(localX, ny, localZ));
                    boolean openSky = state.isAir() && isOpenSky(plan, ceilings, localX, ny, localZ);
                    if (openSky && srcCave) {
                        recordLeak(leakY, minBuildY, ceiling, ny);
                    }
                    if (state.is(Blocks.WATER) || (state.isAir() && !openSky)) {
                        visited.set(idx);
                        if (state.isAir()) {
                            setBlock(chunk, cursor, localX, ny, localZ, Blocks.WATER.defaultBlockState());
                            recordPlaced(placed, nx, ny, nz, ceiling);
                        }
                        queue.add(packFloodNode(localX, ny, localZ, ceiling));
                    }
                    continue;
                }
                enqueueWorldFlood(
                    worldRing, worldCursor, worldPosQueue,
                    nx, ny, nz, ceiling, maxBuildY, srcCave, leakY, placed
                );
            }
        }
        drainAboveSpill(chunk, worldRing, cursor, minBuildY, leakY, placed);
    }

    private static void recordPlaced(LongFifo placed, int wx, int y, int wz, int ceiling) {
        placed.add(BlockPos.asLong(wx, y, wz));
        placed.add(ceiling);
    }

    private static void recordLeak(int[] leakY, int minBuildY, int ceiling, int y) {
        int i = ceiling - minBuildY;
        if (i >= 0 && i < leakY.length && y < leakY[i]) {
            leakY[i] = y;
        }
    }

    /**
     * Flooded caves that open onto lower open-sky terrain would spill: remove flood water at or
     * above the spill height (else ravines show vertical water walls), and seal with stone where
     * the removed cell still touches water (river bed above, other planes beside).
     */
    private static void drainAboveSpill(
        ChunkAccess chunk,
        WorldFloodRing ring,
        BlockPos.MutableBlockPos cursor,
        int minBuildY,
        int[] leakY,
        LongFifo placed
    ) {
        LongFifo removed = new LongFifo();
        while (!placed.isEmpty()) {
            long pos = placed.poll();
            int i = (int) placed.poll() - minBuildY;
            int y = BlockPos.getY(pos);
            if (i < 0 || i >= leakY.length || y < leakY[i]) {
                continue;
            }
            ChunkAccess c = floodChunkAt(chunk, ring, BlockPos.getX(pos), BlockPos.getZ(pos));
            if (c != null) {
                setFloodBlock(c, cursor, BlockPos.getX(pos) & 15, y, BlockPos.getZ(pos) & 15, Blocks.AIR.defaultBlockState());
                removed.add(pos);
            }
        }
        while (!removed.isEmpty()) {
            long pos = removed.poll();
            int x = BlockPos.getX(pos);
            int y = BlockPos.getY(pos);
            int z = BlockPos.getZ(pos);
            if (isFloodWaterAt(chunk, ring, cursor, x, y + 1, z)
                || isFloodWaterAt(chunk, ring, cursor, x + 1, y, z)
                || isFloodWaterAt(chunk, ring, cursor, x - 1, y, z)
                || isFloodWaterAt(chunk, ring, cursor, x, y, z + 1)
                || isFloodWaterAt(chunk, ring, cursor, x, y, z - 1)) {
                setFloodBlock(floodChunkAt(chunk, ring, x, z), cursor, x & 15, y, z & 15, Blocks.STONE.defaultBlockState());
            }
        }
    }

    private static ChunkAccess floodChunkAt(ChunkAccess origin, WorldFloodRing ring, int wx, int wz) {
        if (SectionPos.blockToSectionCoord(wx) == origin.getPos().x
            && SectionPos.blockToSectionCoord(wz) == origin.getPos().z) {
            return origin;
        }
        return ring == null ? null : ring.chunkAt(wx, wz);
    }

    private static boolean isFloodWaterAt(
        ChunkAccess origin, WorldFloodRing ring, BlockPos.MutableBlockPos cursor, int wx, int y, int wz
    ) {
        ChunkAccess c = floodChunkAt(origin, ring, wx, wz);
        return c != null && c.getBlockState(cursor.set(wx & 15, y, wz & 15)).is(Blocks.WATER);
    }

    // Air above a column's own planned land/water is open sky, not a cave: flooding it with an
    // upstream ceiling raises whole chunks to one plane (chunk-square sheets, tall cascade walls).
    private static boolean isOpenSky(Plan plan, int[] ceilings, int lx, int y, int lz) {
        int idx = lz * CHUNK_SIZE + lx;
        return y > Math.max(plan.columns[idx].terrainTop(), ceilings[idx]);
    }

    private static boolean isAirBlockState(BlockState state) {
        return state.isAir();
    }

    /**
     * Cheap palette probe: dry-chunk neighbor-edge flood can only seed when some section in the
     * Y band may contain air and at least one loaded 8-neighbor chunk may contain water.
     * False → bit-identical skip of the full neighbor seed + BitSet allocation.
     */
    private static boolean neighborEdgeMaySeed(
        ChunkAccess chunk,
        WorldGenRegion region,
        int minBuildY,
        int maxBuildY,
        int yHi
    ) {
        int yLo = minBuildY + 1;
        if (region == null || yLo > yHi) {
            return false;
        }
        int minSec = chunk.getSectionIndex(yLo);
        int maxSec = chunk.getSectionIndex(yHi);
        boolean anyAirSection = false;
        for (int s = minSec; s <= maxSec; s++) {
            LevelChunkSection sec = chunk.getSection(s);
            if (sec.hasOnlyAir() || sec.maybeHas(ChunkTerrainPlanner::isAirBlockState)) {
                anyAirSection = true;
                break;
            }
        }
        if (!anyAirSection) {
            return false;
        }
        int originChunkX = chunk.getPos().x;
        int originChunkZ = chunk.getPos().z;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                int ncx = originChunkX + dx;
                int ncz = originChunkZ + dz;
                try {
                    if (!region.hasChunk(ncx, ncz)) {
                        continue;
                    }
                    ChunkAccess neighbor = region.getChunk(ncx, ncz);
                    for (int s = minSec; s <= maxSec; s++) {
                        LevelChunkSection nsec = neighbor.getSection(s);
                        if (!nsec.hasOnlyAir() && nsec.maybeHas(ChunkTerrainPlanner::isWaterBlockState)) {
                            return true;
                        }
                    }
                } catch (RuntimeException ignored) {
                    // Ambiguous region access: keep old path rather than risk a false negative.
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Seed flood from loaded neighbor-chunk edge water into this chunk's border air.
     * Output-preserving vs the prior nested border×height×neighbor scan: section palette skips,
     * cached neighbor chunks, and reuse of scanned water-column tops while Y ascends.
     */
    private static void seedFloodFromNeighborEdgeWater(
        ChunkAccess chunk,
        WorldGenRegion region,
        BlockPos.MutableBlockPos cursor,
        BlockPos.MutableBlockPos worldCursor,
        int maxPlannedCeiling,
        int minBuildY,
        int maxBuildY,
        int yHi,
        int chunkMinX,
        int chunkMinZ,
        BitSet visited,
        LongFifo queue
    ) {
        int yLo = minBuildY + 1;
        if (yLo > yHi) {
            return;
        }
        int sectionsCount = chunk.getSectionsCount();
        int minSec = chunk.getSectionIndex(yLo);
        int maxSec = chunk.getSectionIndex(yHi);
        boolean[] sectionHasAir = new boolean[sectionsCount];
        boolean anyAir = false;
        for (int s = minSec; s <= maxSec; s++) {
            LevelChunkSection sec = chunk.getSection(s);
            boolean hasAir = sec.hasOnlyAir() || sec.maybeHas(ChunkTerrainPlanner::isAirBlockState);
            sectionHasAir[s] = hasAir;
            anyAir |= hasAir;
        }
        if (!anyAir) {
            return;
        }

        int originChunkX = chunk.getPos().x;
        int originChunkZ = chunk.getPos().z;
        ChunkAccess[] neighborChunks = new ChunkAccess[9];
        boolean[][] neighborSectionHasWater = new boolean[9][];
        boolean anyNeighborWater = false;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                int slot = (dz + 1) * 3 + (dx + 1);
                int ncx = originChunkX + dx;
                int ncz = originChunkZ + dz;
                try {
                    if (!region.hasChunk(ncx, ncz)) {
                        continue;
                    }
                    ChunkAccess neighbor = region.getChunk(ncx, ncz);
                    neighborChunks[slot] = neighbor;
                    boolean[] hasWater = new boolean[sectionsCount];
                    for (int s = minSec; s <= maxSec; s++) {
                        LevelChunkSection nsec = neighbor.getSection(s);
                        boolean wet = !nsec.hasOnlyAir() && nsec.maybeHas(ChunkTerrainPlanner::isWaterBlockState);
                        hasWater[s] = wet;
                        anyNeighborWater |= wet;
                    }
                    neighborSectionHasWater[slot] = hasWater;
                } catch (RuntimeException ignored) {
                    // Leave slot null; column loop falls back to region.getBlockState.
                }
            }
        }
        if (!anyNeighborWater) {
            // Still may need fallback path for slots that failed getChunk; only skip when every
            // neighbor either missing or confirmed dry. If any slot is null after hasChunk true
            // failure, keep scanning via region.
            boolean anyUnresolved = false;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    int slot = (dz + 1) * 3 + (dx + 1);
                    int ncx = originChunkX + dx;
                    int ncz = originChunkZ + dz;
                    try {
                        if (region.hasChunk(ncx, ncz) && neighborChunks[slot] == null) {
                            anyUnresolved = true;
                        }
                    } catch (RuntimeException ignored) {
                        anyUnresolved = true;
                    }
                }
            }
            if (!anyUnresolved) {
                return;
            }
        }

        // West/east edges, then north/south interiors (corners already covered).
        for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
            seedNeighborEdgeColumn(
                chunk, region, cursor, worldCursor, neighborChunks, neighborSectionHasWater,
                sectionHasAir, maxPlannedCeiling, minBuildY, maxBuildY, yLo, yHi, minSec, maxSec,
                chunkMinX, chunkMinZ, 0, localZ, visited, queue
            );
            seedNeighborEdgeColumn(
                chunk, region, cursor, worldCursor, neighborChunks, neighborSectionHasWater,
                sectionHasAir, maxPlannedCeiling, minBuildY, maxBuildY, yLo, yHi, minSec, maxSec,
                chunkMinX, chunkMinZ, CHUNK_SIZE - 1, localZ, visited, queue
            );
        }
        for (int localX = 1; localX < CHUNK_SIZE - 1; localX++) {
            seedNeighborEdgeColumn(
                chunk, region, cursor, worldCursor, neighborChunks, neighborSectionHasWater,
                sectionHasAir, maxPlannedCeiling, minBuildY, maxBuildY, yLo, yHi, minSec, maxSec,
                chunkMinX, chunkMinZ, localX, 0, visited, queue
            );
            seedNeighborEdgeColumn(
                chunk, region, cursor, worldCursor, neighborChunks, neighborSectionHasWater,
                sectionHasAir, maxPlannedCeiling, minBuildY, maxBuildY, yLo, yHi, minSec, maxSec,
                chunkMinX, chunkMinZ, localX, CHUNK_SIZE - 1, visited, queue
            );
        }
    }

    private static void seedNeighborEdgeColumn(
        ChunkAccess chunk,
        WorldGenRegion region,
        BlockPos.MutableBlockPos cursor,
        BlockPos.MutableBlockPos worldCursor,
        ChunkAccess[] neighborChunks,
        boolean[][] neighborSectionHasWater,
        boolean[] sectionHasAir,
        int maxPlannedCeiling,
        int minBuildY,
        int maxBuildY,
        int yLo,
        int yHi,
        int minSec,
        int maxSec,
        int chunkMinX,
        int chunkMinZ,
        int localX,
        int localZ,
        BitSet visited,
        LongFifo queue
    ) {
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                int nx = localX + dx;
                int nz = localZ + dz;
                if (nx >= 0 && nx < CHUNK_SIZE && nz >= 0 && nz < CHUNK_SIZE) {
                    continue;
                }
                int wx = chunkMinX + nx;
                int wz = chunkMinZ + nz;
                int nChunkDx = nx < 0 ? -1 : (nx >= CHUNK_SIZE ? 1 : 0);
                int nChunkDz = nz < 0 ? -1 : (nz >= CHUNK_SIZE ? 1 : 0);
                int slot = (nChunkDz + 1) * 3 + (nChunkDx + 1);
                ChunkAccess neighbor = neighborChunks[slot];
                boolean[] nHasWater = neighborSectionHasWater[slot];
                int nlx = wx & 15;
                int nlz = wz & 15;
                // Contiguous neighbor water run: absoluteTop is uncapped; per-y scannedTop is
                // min(absoluteTop, y+32) to match the legacy relative +32 scan bit-identically.
                int cachedRunBottom = Integer.MAX_VALUE;
                int cachedAbsoluteTop = Integer.MIN_VALUE;
                for (int s = minSec; s <= maxSec; s++) {
                    if (!sectionHasAir[s]) {
                        continue;
                    }
                    if (nHasWater != null && !nHasWater[s]) {
                        continue;
                    }
                    int secBottom = chunk.getSectionYFromSectionIndex(s) << 4;
                    int yStart = Math.max(yLo, secBottom);
                    int yEnd = Math.min(yHi, secBottom + 15);
                    LevelChunkSection localSec = chunk.getSection(s);
                    LevelChunkSection neighborSec = neighbor != null ? neighbor.getSection(s) : null;
                    for (int y = yStart; y <= yEnd; y++) {
                        if (!localSec.getBlockState(localX, y & 15, localZ).isAir()) {
                            continue;
                        }
                        BlockState neighborState;
                        if (neighborSec != null) {
                            neighborState = neighborSec.getBlockState(nlx, y & 15, nlz);
                        } else {
                            try {
                                neighborState = region.getBlockState(worldCursor.set(wx, y, wz));
                            } catch (RuntimeException ignored) {
                                continue;
                            }
                        }
                        if (!neighborState.is(Blocks.WATER)) {
                            cachedRunBottom = Integer.MAX_VALUE;
                            cachedAbsoluteTop = Integer.MIN_VALUE;
                            continue;
                        }
                        int absoluteTop;
                        if (y >= cachedRunBottom && y <= cachedAbsoluteTop) {
                            absoluteTop = cachedAbsoluteTop;
                        } else {
                            absoluteTop = y;
                            for (int sy = y + 1; sy < maxBuildY; sy++) {
                                BlockState above;
                                if (neighbor != null) {
                                    above = neighbor.getBlockState(worldCursor.set(nlx, sy, nlz));
                                } else {
                                    try {
                                        above = region.getBlockState(worldCursor.set(wx, sy, wz));
                                    } catch (RuntimeException ignored) {
                                        break;
                                    }
                                }
                                if (!above.is(Blocks.WATER)) {
                                    break;
                                }
                                absoluteTop = sy;
                            }
                            cachedRunBottom = y;
                            cachedAbsoluteTop = absoluteTop;
                        }
                        int scannedTop = Math.min(absoluteTop, y + 32);
                        int ceiling = maxPlannedCeiling == Integer.MIN_VALUE
                            ? scannedTop
                            : Math.max(maxPlannedCeiling, scannedTop);
                        if (y > ceiling) {
                            continue;
                        }
                        int idx = ((y - minBuildY) * CHUNK_SIZE + localZ) * CHUNK_SIZE + localX;
                        if (visited.get(idx)) {
                            continue;
                        }
                        visited.set(idx);
                        setBlock(chunk, cursor, localX, y, localZ, Blocks.WATER.defaultBlockState());
                        queue.add(packFloodNode(localX, y, localZ, ceiling));
                    }
                }
            }
        }
    }

    /**
     * A flood write that may land in another chunk, which can already be saved: without marking it, its half of the
     * pond is dropped on unload and the water ends in a wall at the chunk edge.
     */
    private static void setFloodBlock(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int y, int localZ, BlockState state) {
        setBlock(chunk, cursor, localX, y, localZ, state);
        chunk.setUnsaved(true);
    }

    /**
     * Floods stop at these and drain. Finished chunks are never saved from here and may hold player builds; decorated ones
     * with a structure have their half of it built dry, and water let in there ended in a wall where the next half began.
     */
    private static boolean isBuilt(ChunkAccess chunk) {
        ChunkStatus status = chunk.getPersistedStatus();
        return status.isOrAfter(ChunkStatus.FULL)
            || status.isOrAfter(ChunkStatus.FEATURES) && chunk.hasAnyStructureReferences();
    }

    /** Past the 3×3 ring: air only (placed water is the visited mark), into already-carved chunks. */
    private static void enqueueFarWorldFlood(
        WorldFloodRing ring,
        BlockPos.MutableBlockPos worldCursor,
        LongFifo worldPosQueue,
        int wx,
        int y,
        int wz,
        int ceiling,
        boolean sourceCave,
        int[] leakY,
        LongFifo placed
    ) {
        try {
            ChunkAccess far = ring.chunkAt(wx, wz);
            if (far == null) {
                return;
            }
            int lx = wx & 15;
            int lz = wz & 15;
            if (!far.getBlockState(worldCursor.set(lx, y, lz)).isAir()) {
                return;
            }
            // A cave running on past the limit is a leak like open sky: stopping there left a wall of water at the edge.
            boolean closed = ring.isPastLimit(wx, wz) || isBuilt(far);
            if (closed || y > far.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, lx, lz)) {
                if (closed || sourceCave) {
                    recordLeak(leakY, ring.minBuildY, ceiling, y);
                }
                return;
            }
            setFloodBlock(far, worldCursor, lx, y, lz, Blocks.WATER.defaultBlockState());
            recordPlaced(placed, wx, y, wz, ceiling);
            worldPosQueue.add(BlockPos.asLong(wx, y, wz));
            worldPosQueue.add(ceiling);
        } catch (RuntimeException ignored) {
            // region refused the write (outside write radius): leave it dry
        }
    }

    private static void enqueueWorldFlood(
        WorldFloodRing ring,
        BlockPos.MutableBlockPos worldCursor,
        LongFifo worldPosQueue,
        int wx,
        int y,
        int wz,
        int ceiling,
        int maxBuildY,
        boolean sourceCave,
        int[] leakY,
        LongFifo placed
    ) {
        int minBuildY = ring.minBuildY;
        if (y <= minBuildY || y > ceiling || y >= maxBuildY) {
            return;
        }
        if (ring.isFar(wx, wz)) {
            enqueueFarWorldFlood(ring, worldCursor, worldPosQueue, wx, y, wz, ceiling, sourceCave, leakY, placed);
            return;
        }
        if (!ring.mark(wx, y, wz)) {
            return;
        }
        try {
            ChunkAccess neighbor = ring.chunkAt(wx, wz);
            if (neighbor == null) {
                return; // unloaded stays unloaded for this flood; keep mark to skip retries
            }
            int lx = wx & 15;
            int lz = wz & 15;
            BlockState state = neighbor.getBlockState(worldCursor.set(lx, y, lz));
            if (state.is(Blocks.WATER)) {
                worldPosQueue.add(BlockPos.asLong(wx, y, wz));
                worldPosQueue.add(ceiling);
                return;
            }
            if (!state.isAir()) {
                return; // solid never changes during the world walk (no leap); keep mark to skip retries
            }
            // Open-sky air is not a cave: flooding it with the origin's ceiling made chunk-square water sheets.
            boolean closed = isBuilt(neighbor);
            if (closed || y > neighbor.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, lx, lz)) {
                if (closed || sourceCave) {
                    recordLeak(leakY, minBuildY, ceiling, y);
                }
                return;
            }
            setFloodBlock(neighbor, worldCursor, lx, y, lz, Blocks.WATER.defaultBlockState());
            recordPlaced(placed, wx, y, wz, ceiling);
            worldPosQueue.add(BlockPos.asLong(wx, y, wz));
            worldPosQueue.add(ceiling);
        } catch (RuntimeException ignored) {
            ring.unmark(wx, y, wz);
        }
    }

    /** Unboxed growable FIFO of longs (flood BFS queues; avoids Long boxing). */
    static final class LongFifo {
        private long[] buf = new long[1024];
        private int head;
        private int tail;
        private int size;

        boolean isEmpty() {
            return size == 0;
        }

        void add(long v) {
            if (size == buf.length) {
                long[] grown = new long[buf.length << 1];
                for (int i = 0; i < size; i++) {
                    grown[i] = buf[(head + i) & (buf.length - 1)];
                }
                buf = grown;
                head = 0;
                tail = size;
            }
            buf[tail] = v;
            tail = (tail + 1) & (buf.length - 1);
            size++;
        }

        long poll() {
            long v = buf[head];
            head = (head + 1) & (buf.length - 1);
            size--;
            return v;
        }
    }

    /**
     * Cached 3×3 neighbor ring for a498be world-flood: chunk lookups once + BitSet visit marks
     * (no {@code HashSet<Long>} boxing). Origin chunk slot is unused (local BFS owns that).
     */
    private static final class WorldFloodRing {
        private final ChunkAccess[] chunks;
        private final BitSet[] visited;
        private final int originChunkX;
        private final int originChunkZ;
        final int minBuildY;
        private final int visitMaxY;
        private final WorldGenRegion region;
        private final java.util.HashMap<Long, ChunkAccess> far = new java.util.HashMap<>();

        private WorldFloodRing(
            WorldGenRegion region,
            ChunkAccess[] chunks,
            BitSet[] visited,
            int originChunkX,
            int originChunkZ,
            int minBuildY,
            int visitMaxY
        ) {
            this.region = region;
            this.chunks = chunks;
            this.visited = visited;
            this.originChunkX = originChunkX;
            this.originChunkZ = originChunkZ;
            this.minBuildY = minBuildY;
            this.visitMaxY = visitMaxY;
        }

        static WorldFloodRing create(
            WorldGenRegion region,
            int originChunkX,
            int originChunkZ,
            int minBuildY,
            int visitMaxY
        ) {
            ChunkAccess[] chunks = new ChunkAccess[9];
            BitSet[] visited = new BitSet[9];
            int bits = Math.max(1, (visitMaxY - minBuildY + 1) * CHUNK_SIZE * CHUNK_SIZE);
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int slot = (dz + 1) * 3 + (dx + 1);
                    visited[slot] = new BitSet(bits);
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    int cx = originChunkX + dx;
                    int cz = originChunkZ + dz;
                    if (region.hasChunk(cx, cz)) {
                        ChunkAccess c = region.getChunk(cx, cz);
                        // Pre-noise neighbors are all-air protos: flooding them is wasted, racy work their own pass redoes.
                        if (c.getPersistedStatus().isOrAfter(ChunkStatus.NOISE)) {
                            chunks[slot] = c;
                        }
                    }
                }
            }
            return new WorldFloodRing(region, chunks, visited, originChunkX, originChunkZ, minBuildY, visitMaxY);
        }

        private int slot(int wx, int wz) {
            int dx = SectionPos.blockToSectionCoord(wx) - originChunkX;
            int dz = SectionPos.blockToSectionCoord(wz) - originChunkZ;
            if (Math.abs(dx) > 1 || Math.abs(dz) > 1) {
                return -1;
            }
            return (dz + 1) * 3 + (dx + 1);
        }

        private static int bitIndex(int y, int minBuildY, int lx, int lz) {
            return ((y - minBuildY) * CHUNK_SIZE + lz) * CHUNK_SIZE + lx;
        }

        /** @return false if already marked or outside the 3×3 / Y band */
        boolean mark(int wx, int y, int wz) {
            int s = slot(wx, wz);
            if (s < 0 || y < minBuildY || y > visitMaxY) {
                return false;
            }
            int bit = bitIndex(y, minBuildY, wx & 15, wz & 15);
            BitSet bs = visited[s];
            if (bs.get(bit)) {
                return false;
            }
            bs.set(bit);
            return true;
        }

        void unmark(int wx, int y, int wz) {
            int s = slot(wx, wz);
            if (s < 0 || y < minBuildY || y > visitMaxY) {
                return;
            }
            visited[s].clear(bitIndex(y, minBuildY, wx & 15, wz & 15));
        }

        ChunkAccess chunkAt(int wx, int wz) {
            int s = slot(wx, wz);
            return s < 0 ? farChunkAt(wx, wz) : chunks[s];
        }

        boolean isFar(int wx, int wz) {
            return slot(wx, wz) < 0;
        }

        boolean isPastLimit(int wx, int wz) {
            return Math.abs(SectionPos.blockToSectionCoord(wx) - originChunkX) > FAR_FLOOD_RADIUS
                || Math.abs(SectionPos.blockToSectionCoord(wz) - originChunkZ) > FAR_FLOOD_RADIUS;
        }

        /**
         * Beyond the 3×3 ring: only chunks whose own carver flood already ran (status ≥ CARVERS).
         * Water reaching them now would otherwise stop at the seam (order-dependent chunk walls).
         */
        private ChunkAccess farChunkAt(int wx, int wz) {
            int cx = SectionPos.blockToSectionCoord(wx);
            int cz = SectionPos.blockToSectionCoord(wz);
            // One chunk more than the flood may enter, to see whether the cave goes on.
            if (region == null || Math.abs(cx - originChunkX) > FAR_FLOOD_RADIUS + 1
                || Math.abs(cz - originChunkZ) > FAR_FLOOD_RADIUS + 1) {
                return null;
            }
            long key = ChunkPos.asLong(cx, cz);
            if (far.containsKey(key)) {
                return far.get(key);
            }
            ChunkAccess c = null;
            if (region.hasChunk(cx, cz)) {
                ChunkAccess got = region.getChunk(cx, cz);
                if (got.getPersistedStatus().isOrAfter(ChunkStatus.CARVERS)) {
                    c = got;
                }
            }
            far.put(key, c);
            return c;
        }
    }

    /**
     * True when an air cell can reach the sky or water by walking upward through air
     * (passes {@code terrainTop} still in air, or hits WATER before solid).
     */
    private static boolean isSurfaceOpenAir(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        int x,
        int startY,
        int z,
        int terrainTop
    ) {
        int maxY = chunk.getMaxBuildHeight() - 1;
        for (int y = startY; y <= maxY; y++) {
            BlockState state = chunk.getBlockState(cursor.set(x, y, z));
            if (state.is(Blocks.WATER)) {
                return true;
            }
            if (!state.isAir()) {
                return false;
            }
            if (y > terrainTop) {
                return true;
            }
        }
        return true;
    }

    private static long packFloodNode(int x, int y, int z, int ceiling) {
        return ((long) (x & 15) << 40)
            | ((long) (z & 15) << 36)
            | ((long) ((y + 128) & 0xFFF) << 12)
            | ((long) ((ceiling + 128) & 0xFFF));
    }

    private static int unpackFloodX(long n) {
        return (int) ((n >>> 40) & 15);
    }

    private static int unpackFloodZ(long n) {
        return (int) ((n >>> 36) & 15);
    }

    private static int unpackFloodY(long n) {
        return (int) ((n >>> 12) & 0xFFF) - 128;
    }

    private static int unpackFloodCeiling(long n) {
        return (int) (n & 0xFFF) - 128;
    }


    /**
     * World-coordinate-invariant 5x5 cell-corner surface heights (for 4-block horizontal noise cells)
     * computed from the pure pre-despike surfaceGrid using a symmetric +-2-block cross minimum so
     * steep cliffs and thin ridges pull the cave ceiling down without any chunk-seam discontinuity.
     */
    private static int[] buildCaveCornerSurfaceY(int[] surfaceGrid, int gridSize) {
        int[] corners = new int[25];
        for (int cz = 0; cz <= 4; cz++) {
            int gz = BORDER + (cz << 2);
            for (int cx = 0; cx <= 4; cx++) {
                int gx = BORDER + (cx << 2);
                int center = surfaceGrid[gz * gridSize + gx];
                int west = surfaceGrid[gz * gridSize + (gx - 2)];
                int east = surfaceGrid[gz * gridSize + (gx + 2)];
                int north = surfaceGrid[(gz - 2) * gridSize + gx];
                int south = surfaceGrid[(gz + 2) * gridSize + gx];
                int minNeighbor = Math.min(Math.min(west, east), Math.min(north, south));
                corners[cz * 5 + cx] = Math.min(center, minNeighbor);
            }
        }
        return corners;
    }

    /**
     * Drop 1–2 block shore spikes/comb teeth near water. Uses a snapshot so order does not matter.
     * Skips the outer 3 cells so the 2-cell water probe stays inside the BORDER=4 halo.
     */
    static void despikeShoreGrid(int[] grid, int gridSize, int seaLevelY) {
        int[] snapshot = Arrays.copyOf(grid, grid.length);
        int margin = 3;
        for (int gz = margin; gz < gridSize - margin; gz++) {
            for (int gx = margin; gx < gridSize - margin; gx++) {
                if (!nearWaterInGrid(snapshot, gridSize, gx, gz, seaLevelY, 2)) {
                    continue;
                }
                int index = gz * gridSize + gx;
                int west = snapshot[gz * gridSize + (gx - 1)];
                int east = snapshot[gz * gridSize + (gx + 1)];
                int north = snapshot[(gz - 1) * gridSize + gx];
                int south = snapshot[(gz + 1) * gridSize + gx];
                grid[index] = RiverBankFit.despikeShoreY(snapshot[index], west, east, north, south);
            }
        }
    }

    private static boolean nearWaterInGrid(int[] grid, int gridSize, int gx, int gz, int seaLevelY, int radius) {
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                int x = gx + dx;
                int z = gz + dz;
                if (x < 0 || z < 0 || x >= gridSize || z >= gridSize) {
                    continue;
                }
                if (grid[z * gridSize + x] <= seaLevelY) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Water above the planned surface, or any water on dry land, is stray; caves flooded below a river/lake/sea surface are not. */
    static boolean isStrayCaveWater(int y, int plannedSurfaceY, boolean dryLand) {
        return dryLand || (plannedSurfaceY != Integer.MIN_VALUE && y > plannedSurfaceY);
    }

    /**
     * Like {@link #isStrayCaveWater(int, int, boolean)}, but water at/below a neighbor flood ceiling
     * (river-adjacent dry bank) is not stray.
     */
    static boolean isStrayCaveWater(int y, int plannedSurfaceY, boolean dryLand, int keepThroughY) {
        if (keepThroughY != Integer.MIN_VALUE && y <= keepThroughY) {
            return false;
        }
        return isStrayCaveWater(y, plannedSurfaceY, dryLand);
    }

    /**
     * After noise caves, remove aquifer/cave water outside the planned surface column.
     * QA probes count highest water in a vertical scan — sealed cave pools and pockets above
     * the reach surface inflate top_span even when the channel plane is flat.
     * River-adjacent dry columns keep flooded cave/ravine water up to the neighbor water plane.
     */
    static void stripStrayCaveWaterAfterCarving(Plan plan, ChunkAccess chunk) {
        stripStrayCaveWaterAfterCarving(plan, chunk, null);
    }

    private static boolean isWaterBlockState(BlockState state) {
        return state.is(Blocks.WATER);
    }

    static void stripStrayCaveWaterAfterCarving(Plan plan, ChunkAccess chunk, ChunkLifecycleMetrics perf) {
        stripStrayCaveWaterAfterCarving(plan, chunk, perf, false);
    }

    static void stripStrayCaveWaterAfterCarving(
        Plan plan,
        ChunkAccess chunk,
        ChunkLifecycleMetrics perf,
        boolean preserveUndergroundAquifers
    ) {
        boolean detailed = TileIoMetrics.ENABLED && perf != null;
        long startNanos = (detailed || DEBUG_GEN_TIMINGS) ? System.nanoTime() : 0L;
        int minBuildY = chunk.getMinBuildHeight();
        int maxBuildY = chunk.getMaxBuildHeight() - 1;
        int seaLevelY = plan.seaLevelY();
        int sectionsCount = chunk.getSectionsCount();
        LevelChunkSection[] sections = new LevelChunkSection[sectionsCount];
        boolean[] sectionHasWater = new boolean[sectionsCount];
        long sectionsSkipped = 0L;
        boolean anyWaterSection = false;
        for (int s = 0; s < sectionsCount; s++) {
            LevelChunkSection sec = chunk.getSection(s);
            sections[s] = sec;
            if (!sec.hasOnlyAir() && sec.maybeHas(ChunkTerrainPlanner::isWaterBlockState)) {
                sectionHasWater[s] = true;
                anyWaterSection = true;
            } else {
                sectionsSkipped++;
            }
        }
        if (!anyWaterSection) {
            if (detailed) {
                perf.recordStrayWaterCleanup(Math.max(0L, System.nanoTime() - startNanos), sectionsCount, sectionsSkipped, 0L, 0L, 0L);
            }
            logTiming("ChunkTerrainPlanner.stripStrayCaveWater", chunk, startNanos);
            return;
        }
        int[] floodCeiling = new int[CHUNK_SIZE * CHUNK_SIZE];
        int maxPlannedWaterInChunk = Integer.MIN_VALUE;
        for (int i = 0; i < floodCeiling.length; i++) {
            int planned = plannedWaterSurfaceY(plan.columns[i], seaLevelY);
            floodCeiling[i] = planned;
            if (planned != Integer.MIN_VALUE) {
                maxPlannedWaterInChunk = maxPlannedWaterInChunk == Integer.MIN_VALUE
                    ? planned
                    : Math.max(maxPlannedWaterInChunk, planned);
            }
        }
        // Any dry column in a chunk that has planned water keeps flooded cave water
        // through the chunk's max planned water plane (not just a 2-hop Moore halo).
        if (maxPlannedWaterInChunk != Integer.MIN_VALUE) {
            for (int i = 0; i < floodCeiling.length; i++) {
                if (floodCeiling[i] == Integer.MIN_VALUE) {
                    floodCeiling[i] = maxPlannedWaterInChunk;
                }
            }
        }
        long positions = 0L;
        long reads = 0L;
        long removed = 0L;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
            for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                int index = localZ * CHUNK_SIZE + localX;
                ColumnPlan column = plan.columns[index];
                int plannedSurface = plannedWaterSurfaceY(column, seaLevelY);
                boolean dryLand = plannedSurface == Integer.MIN_VALUE && column.originalSurfaceY() >= seaLevelY;
                int keepThrough = floodCeiling[index];
                if (!dryLand && plannedSurface == Integer.MIN_VALUE && keepThrough == Integer.MIN_VALUE) {
                    continue;
                }
                int minStrayY;
                if (keepThrough != Integer.MIN_VALUE) {
                    minStrayY = keepThrough + 1;
                } else if (dryLand) {
                    minStrayY = preserveUndergroundAquifers
                        ? Math.max(minBuildY, Math.max(seaLevelY + 1, column.terrainTop() - 5))
                        : minBuildY;
                } else {
                    minStrayY = Math.max(minBuildY, plannedSurface + 1);
                }
                if (minStrayY > maxBuildY) {
                    continue;
                }
                for (int s = 0; s < sectionsCount; s++) {
                    if (!sectionHasWater[s]) {
                        continue;
                    }
                    int secBottom = chunk.getSectionYFromSectionIndex(s) << 4;
                    int yEnd = Math.min(maxBuildY, secBottom + 15);
                    if (yEnd < minStrayY) {
                        continue;
                    }
                    int yStart = Math.max(secBottom, minStrayY);
                    LevelChunkSection sec = sections[s];
                    for (int y = yStart; y <= yEnd; y++) {
                        positions++;
                        reads++;
                        if (sec.getBlockState(localX, y & 15, localZ).is(Blocks.WATER)) {
                            setBlock(chunk, cursor, sections, null, localX, y, localZ, Blocks.AIR.defaultBlockState());
                            removed++;
                        }
                    }
                }
            }
        }
        if (detailed) {
            perf.recordStrayWaterCleanup(Math.max(0L, System.nanoTime() - startNanos), sectionsCount, sectionsSkipped, positions, reads, removed);
        }
        logTiming("ChunkTerrainPlanner.stripStrayCaveWater", chunk, startNanos);
    }

    /** Exact unpruned stray-water oracle for P3.4 parity tests. */
    static void stripStrayCaveWaterUnprunedForTest(Plan plan, ChunkAccess chunk) {
        int minBuildY = chunk.getMinBuildHeight();
        int maxBuildY = chunk.getMaxBuildHeight() - 1;
        int seaLevelY = plan.seaLevelY();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
            for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                ColumnPlan column = plan.columns[localZ * CHUNK_SIZE + localX];
                int plannedSurface = plannedWaterSurfaceY(column, seaLevelY);
                boolean dryLand = plannedSurface == Integer.MIN_VALUE && column.originalSurfaceY() >= seaLevelY;
                for (int y = minBuildY; y <= maxBuildY; y++) {
                    if (isStrayCaveWater(y, plannedSurface, dryLand)) {
                        if (chunk.getBlockState(cursor.set(localX, y, localZ)).is(Blocks.WATER)) {
                            setBlock(chunk, cursor, localX, y, localZ, Blocks.AIR.defaultBlockState());
                        }
                    }
                }
            }
        }
    }


    /**
     * Light local smooth of river water surfaces: 3×3 median of neighbour water Y,
     * moving each column by at most 1 toward the median. Never forces a shared plane.
     */
    private static void smoothRiverWaterSurfacesLocally(ColumnPlan[] columns, int minBuildY, int maxBuildY) {
        int[] waterY = new int[columns.length];
        boolean[] hasWater = new boolean[columns.length];
        for (int index = 0; index < columns.length; index++) {
            hasWater[index] = columns[index].river().hasWater();
            waterY[index] = hasWater[index] ? columns[index].river().waterSurfaceY() : Integer.MIN_VALUE;
        }
        int[] scratch = new int[9];
        for (int index = 0; index < columns.length; index++) {
            if (!hasWater[index]) {
                continue;
            }
            int localZ = index / CHUNK_SIZE;
            int localX = index - localZ * CHUNK_SIZE;
            // Keep station Y on chunk seams so per-chunk median smooth cannot open a 2-step gap.
            if (localX <= 0 || localX >= CHUNK_SIZE - 1 || localZ <= 0 || localZ >= CHUNK_SIZE - 1) {
                continue;
            }
            int count = 0;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = localX + dx;
                    int nz = localZ + dz;
                    if (nx < 0 || nz < 0 || nx >= CHUNK_SIZE || nz >= CHUNK_SIZE) {
                        continue;
                    }
                    int neighbor = nz * CHUNK_SIZE + nx;
                    if (!hasWater[neighbor]) {
                        continue;
                    }
                    scratch[count++] = waterY[neighbor];
                }
            }
            if (count == 0) {
                continue;
            }
            java.util.Arrays.sort(scratch, 0, count);
            int median = scratch[count / 2];
            int current = waterY[index];
            int target = current;
            if (median > current) {
                target = Math.min(current + 1, median);
            } else if (median < current) {
                target = Math.max(current - 1, median);
            }
            target = Math.clamp(target, minBuildY + 1, maxBuildY);
            if (target == current) {
                continue;
            }
            ColumnPlan column = columns[index];
            UkGeoChunkGenerator.RiverShape river = column.river();
            int depth = Math.max(1, river.waterSurfaceY() - river.terrainSurfaceY());
            int newBed = RiverBankFit.bedForWater(target, depth, minBuildY);
            columns[index] = withRiverBedAndWater(column, newBed, target, minBuildY, maxBuildY);
        }
    }

    /**
     * Fit each river water column to adjacent dry banks independently.
     * Raise banks by at most {@link RiverBankFit#MAX_BANK_RAISE}, otherwise lower that column's water.
     * Does not force a shared plane across a band or component.
     */
    private static void fitWaterToBanks(ColumnPlan[] columns, int minBuildY, int maxBuildY) {
        fitWaterToBanks(columns, null, 0, minBuildY, maxBuildY);
    }

    /**
     * Per-column bank fit using dry {@link ColumnPlan#originalSurfaceY()} only (carved shelves
     * must not pull water down). Near chunk borders, also samples outward DEM bank tops.
     * Raise banks by at most {@link RiverBankFit#MAX_BANK_RAISE}, otherwise lower that column's water.
     */
    private static void fitWaterToBanks(
        ColumnPlan[] columns,
        int[] surfaceGrid,
        int gridSize,
        int minBuildY,
        int maxBuildY
    ) {
        final int bankRadius = 3;
        int[] bankRaises = new int[columns.length];
        java.util.Arrays.fill(bankRaises, Integer.MIN_VALUE);
        int[] bankScratch = new int[192];

        for (int index = 0; index < columns.length; index++) {
            ColumnPlan column = columns[index];
            if (!column.river().hasWater()) {
                continue;
            }
            int localZ = index / CHUNK_SIZE;
            int localX = index - localZ * CHUNK_SIZE;
            int waterSurface = column.river().waterSurfaceY();
            int bankCount = 0;
            for (int dz = -bankRadius; dz <= bankRadius; dz++) {
                for (int dx = -bankRadius; dx <= bankRadius; dx++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    int nx = localX + dx;
                    int nz = localZ + dz;
                    if (nx < 0 || nz < 0 || nx >= CHUNK_SIZE || nz >= CHUNK_SIZE) {
                        continue;
                    }
                    ColumnPlan neighbor = columns[nz * CHUNK_SIZE + nx];
                    if (neighbor.river().hasWater()) {
                        continue;
                    }
                    if (bankCount < bankScratch.length) {
                        bankScratch[bankCount++] = neighbor.originalSurfaceY();
                    }
                }
            }
            if (surfaceGrid != null && gridSize > 0 && isNearChunkBorder(localX, localZ, 2)) {
                bankCount = appendOutwardBorderBankTops(
                    bankScratch, bankCount, surfaceGrid, gridSize, localX, localZ, waterSurface
                );
            }
            int minBank = robustLowBank(bankScratch, bankCount);
            int fitted = RiverBankFit.resolveWaterSurface(waterSurface, minBank);
            fitted = Math.clamp(fitted, minBuildY + 1, maxBuildY);
            if (fitted != waterSurface) {
                UkGeoChunkGenerator.RiverShape river = column.river();
                // Preserve bowl depth while translating the water plane.
                int depth = Math.max(1, river.waterSurfaceY() - river.terrainSurfaceY());
                int newBed = RiverBankFit.bedForWater(fitted, depth, minBuildY);
                columns[index] = withRiverBedAndWater(column, newBed, fitted, minBuildY, maxBuildY);
                waterSurface = fitted;
            }
            recordBankRaises(columns, bankRaises, localX, localZ, bankRadius, waterSurface, minBank);
        }

        applyBankRaises(columns, bankRaises, minBuildY, maxBuildY);
    }

    /** Robust low bank: true min for tiny samples; else ~10th percentile after sort. */
    private static int robustLowBank(int[] bankHeights, int count) {
        if (count <= 0) {
            return Integer.MAX_VALUE;
        }
        if (count < 4) {
            int min = bankHeights[0];
            for (int i = 1; i < count; i++) {
                min = Math.min(min, bankHeights[i]);
            }
            return min;
        }
        java.util.Arrays.sort(bankHeights, 0, count);
        return bankHeights[Math.max(1, count / 10)];
    }

    /**
     * Flatten gentle (non-cascade) water components to one median water plane.
     * Steep components with span>2 keep stepped surfaces for cascades.
     * Border-touching gentle reaches prefer dry-bank + DEM border consensus so
     * neighbouring chunks agree without cross-chunk plane caches.
     */
    static void levelGentleReachWater(ColumnPlan[] columns, int[] componentOf, int minBuildY, int maxBuildY) {
        levelGentleReachWater(columns, componentOf, null, 0, minBuildY, maxBuildY);
    }

    static void levelGentleReachWater(
        ColumnPlan[] columns,
        int[] componentOf,
        int[] surfaceGrid,
        int gridSize,
        int minBuildY,
        int maxBuildY
    ) {
        int maxId = maxLabel(componentOf);
        if (maxId < 0) {
            return;
        }
        int componentCount = maxId + 1;
        int[] counts = new int[componentCount];
        int[] steepCounts = new int[componentCount];
        int[] minWater = new int[componentCount];
        int[] maxWater = new int[componentCount];
        java.util.Arrays.fill(minWater, Integer.MAX_VALUE);
        java.util.Arrays.fill(maxWater, Integer.MIN_VALUE);

        for (int index = 0; index < columns.length; index++) {
            int id = componentOf[index];
            if (id < 0 || !columns[index].river().hasWater()) {
                continue;
            }
            int waterY = columns[index].river().waterSurfaceY();
            counts[id]++;
            if (columns[index].steep()) {
                steepCounts[id]++;
            }
            minWater[id] = Math.min(minWater[id], waterY);
            maxWater[id] = Math.max(maxWater[id], waterY);
        }

        int[] medianWater = new int[componentCount];
        java.util.Arrays.fill(medianWater, Integer.MIN_VALUE);
        for (int id = 0; id < componentCount; id++) {
            int count = counts[id];
            if (count < 2) {
                continue;
            }
            int span = maxWater[id] - minWater[id];
            boolean mostlySteep = steepCounts[id] * 2 > count;
            // Wide rivers can trip mostlySteep from DEM noise; only skip small cascades.
            if (mostlySteep && span > 2 && count < 32) {
                continue;
            }
            boolean touchesChunkBorder = false;
            for (int index = 0; index < columns.length; index++) {
                if (componentOf[index] != id || !columns[index].river().hasWater()) {
                    continue;
                }
                int localZ = index / CHUNK_SIZE;
                int localX = index - localZ * CHUNK_SIZE;
                if (isNearChunkBorder(localX, localZ, 2)) {
                    touchesChunkBorder = true;
                    break;
                }
            }
            if (span <= 0 && !touchesChunkBorder) {
                continue;
            }

            int[] values = new int[Math.max(count + 128, 160)];
            int filled = 0;
            for (int index = 0; index < columns.length; index++) {
                if (componentOf[index] != id || !columns[index].river().hasWater()) {
                    continue;
                }
                values[filled++] = columns[index].river().waterSurfaceY();
            }
            int waterFilled = filled;
            int anchor = minWater[id];
            int plane;
            if (surfaceGrid != null && gridSize > 0 && touchesChunkBorder && count >= 24) {
                // Wide border reaches (Thames): plane from shared seam IQR only (no in-chunk dry banks),
                // so mid-channel and shore chunks that share an edge agree.
                int seamFilled = appendFullBorderStripBanks(
                    values, waterFilled, surfaceGrid, gridSize, columns, componentOf, id, anchor
                );
                int seamCount = seamFilled - waterFilled;
                if (seamCount >= 2) {
                    java.util.Arrays.sort(values, waterFilled, seamFilled);
                    plane = values[waterFilled + seamCount / 2];
                } else if (span <= 0) {
                    continue;
                } else {
                    java.util.Arrays.sort(values, 0, waterFilled);
                    plane = values[waterFilled / 2];
                }
            } else {
                for (int index = 0; index < columns.length; index++) {
                    if (componentOf[index] != id || !columns[index].river().hasWater()) {
                        continue;
                    }
                    int localZ = index / CHUNK_SIZE;
                    int localX = index - localZ * CHUNK_SIZE;
                    filled = appendInChunkDryBankTops(values, filled, columns, localX, localZ, 3);
                }
                int bankCount = filled - waterFilled;
                if (bankCount >= 2) {
                    java.util.Arrays.sort(values, waterFilled, filled);
                    int minBank = values[waterFilled];
                    int robustMin = bankCount >= 8
                        ? values[waterFilled + Math.max(1, bankCount / 10)]
                        : minBank;
                    int bankMedian = values[waterFilled + bankCount / 2];
                    plane = RiverBankFit.resolveWaterSurface(bankMedian, robustMin);
                } else if (span <= 0) {
                    continue;
                } else {
                    java.util.Arrays.sort(values, 0, waterFilled);
                    plane = span > 4
                        ? values[Math.max(0, waterFilled / 4)]
                        : values[waterFilled / 2];
                }
            }
            medianWater[id] = plane;
        }

        for (int index = 0; index < columns.length; index++) {
            int id = componentOf[index];
            if (id < 0 || medianWater[id] == Integer.MIN_VALUE) {
                continue;
            }
            ColumnPlan column = columns[index];
            if (!column.river().hasWater()) {
                continue;
            }
            int target = Math.clamp(medianWater[id], minBuildY + 1, maxBuildY);
            UkGeoChunkGenerator.RiverShape river = column.river();
            if (target == river.waterSurfaceY()) {
                continue;
            }
            int depth = Math.max(1, river.waterSurfaceY() - river.terrainSurfaceY());
            int newBed = RiverBankFit.bedForWater(target, depth, minBuildY);
            columns[index] = withRiverBedAndWater(column, newBed, target, minBuildY, maxBuildY);
        }
    }


    /**
     * Pull tiny gentle side pools (component count < 8) onto the plane of an adjacent main reach.
     */
    private static void snapSatelliteGentleWater(ColumnPlan[] columns, int[] componentOf, int minBuildY, int maxBuildY) {
        boolean[] steepCascade = steepCascadeWaterComponents(columns, componentOf);
        int maxId = maxLabel(componentOf);
        if (maxId < 0) {
            return;
        }
        int componentCount = maxId + 1;
        int[] counts = new int[componentCount];
        int[] minWater = new int[componentCount];
        int[] maxWater = new int[componentCount];
        java.util.Arrays.fill(minWater, Integer.MAX_VALUE);
        java.util.Arrays.fill(maxWater, Integer.MIN_VALUE);
        for (int index = 0; index < columns.length; index++) {
            int id = componentOf[index];
            if (id < 0 || !columns[index].river().hasWater()) {
                continue;
            }
            int waterY = columns[index].river().waterSurfaceY();
            counts[id]++;
            minWater[id] = Math.min(minWater[id], waterY);
            maxWater[id] = Math.max(maxWater[id], waterY);
        }
        int[] componentPlane = new int[componentCount];
        java.util.Arrays.fill(componentPlane, Integer.MIN_VALUE);
        for (int id = 0; id < componentCount; id++) {
            if (counts[id] < 8 || steepCascade[id]) {
                continue;
            }
            int span = maxWater[id] - minWater[id];
            if (span > 2) {
                continue;
            }
            int[] values = new int[counts[id]];
            int filled = 0;
            for (int index = 0; index < columns.length; index++) {
                if (componentOf[index] == id && columns[index].river().hasWater()) {
                    values[filled++] = columns[index].river().waterSurfaceY();
                }
            }
            java.util.Arrays.sort(values, 0, filled);
            componentPlane[id] = values[filled / 2];
        }

        int[][] neighborOffsets = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
        for (int index = 0; index < columns.length; index++) {
            ColumnPlan column = columns[index];
            if (!column.river().hasWater()) {
                continue;
            }
            int id = componentOf[index];
            if (id < 0 || steepCascade[id] || counts[id] >= 8) {
                continue;
            }
            int waterY = column.river().waterSurfaceY();
            int localZ = index / CHUNK_SIZE;
            int localX = index - localZ * CHUNK_SIZE;
            int hostPlane = Integer.MIN_VALUE;
            for (int[] offset : neighborOffsets) {
                int nx = localX + offset[0];
                int nz = localZ + offset[1];
                if (nx < 0 || nz < 0 || nx >= CHUNK_SIZE || nz >= CHUNK_SIZE) {
                    continue;
                }
                int nIndex = nz * CHUNK_SIZE + nx;
                if (!columns[nIndex].river().hasWater()) {
                    continue;
                }
                int neighborId = componentOf[nIndex];
                if (neighborId < 0 || neighborId == id) {
                    continue;
                }
                int plane = componentPlane[neighborId];
                if (plane == Integer.MIN_VALUE) {
                    continue;
                }
                hostPlane = hostPlane == Integer.MIN_VALUE ? plane : Math.min(hostPlane, plane);
            }
            if (hostPlane == Integer.MIN_VALUE || Math.abs(waterY - hostPlane) <= 1) {
                continue;
            }
            UkGeoChunkGenerator.RiverShape river = column.river();
            int depth = Math.max(1, river.waterSurfaceY() - river.terrainSurfaceY());
            int newBed = RiverBankFit.bedForWater(hostPlane, depth, minBuildY);
            columns[index] = withRiverBedAndWater(column, newBed, hostPlane, minBuildY, maxBuildY);
        }
    }

    private static boolean isNearChunkBorder(int localX, int localZ) {
        return isNearChunkBorder(localX, localZ, 1);
    }

    private static boolean isNearChunkBorder(int localX, int localZ, int margin) {
        int m = Math.max(0, margin);
        return localX <= m || localX >= CHUNK_SIZE - 1 - m || localZ <= m || localZ >= CHUNK_SIZE - 1 - m;
    }

    private static int borderDistance(int localX, int localZ) {
        return Math.min(
            Math.min(localX, CHUNK_SIZE - 1 - localX),
            Math.min(localZ, CHUNK_SIZE - 1 - localZ)
        );
    }

    /**
     * Pull gentle river water near chunk borders onto one shared bank-consensus plane per
     * component (DEM border + dry banks), including a soft interior band.
     */
    private static void alignGentleWaterChunkEdges(
        ColumnPlan[] columns,
        int[] componentOf,
        int[] surfaceGrid,
        int gridSize,
        int minBuildY,
        int maxBuildY
    ) {
        boolean[] steepCascade = steepCascadeWaterComponents(columns, componentOf);
        int maxId = maxLabel(componentOf);
        if (maxId < 0) {
            return;
        }
        int componentCount = maxId + 1;
        final int maxHints = 192;
        int[][] componentHints = new int[componentCount][];
        int[] hintCounts = new int[componentCount];
        boolean[] touchesBorder = new boolean[componentCount];

        for (int index = 0; index < columns.length; index++) {
            ColumnPlan column = columns[index];
            if (!column.river().hasWater()) {
                continue;
            }
            int componentId = componentOf[index];
            if (componentId < 0 || componentId >= componentCount) {
                continue;
            }
            if (steepCascade[componentId]) {
                continue;
            }
            if (column.steep() && componentWaterSpan(columns, componentOf, componentId) > 2
                && componentWaterCount(columns, componentOf, componentId) < 32) {
                continue;
            }
            int localZ = index / CHUNK_SIZE;
            int localX = index - localZ * CHUNK_SIZE;
            if (!isNearChunkBorder(localX, localZ, 3)) {
                continue;
            }
            touchesBorder[componentId] = true;
            if (componentHints[componentId] == null) {
                componentHints[componentId] = new int[maxHints];
            }
            int[] bankHints = componentHints[componentId];
            int hintCount = hintCounts[componentId];
            int waterY = column.river().waterSurfaceY();
            hintCount = appendInChunkDryBankTops(bankHints, hintCount, columns, localX, localZ, 3);
            if (surfaceGrid != null && gridSize > 0) {
                hintCount = appendOutwardBorderBankTops(bankHints, hintCount, surfaceGrid, gridSize, localX, localZ, waterY);
            }
            hintCounts[componentId] = hintCount;
        }

        int[] componentTarget = new int[componentCount];
        java.util.Arrays.fill(componentTarget, Integer.MIN_VALUE);
        for (int id = 0; id < componentCount; id++) {
            if (!touchesBorder[id] || hintCounts[id] < 2) {
                continue;
            }
            int[] bankHints = componentHints[id];
            int hintCount = hintCounts[id];
            java.util.Arrays.sort(bankHints, 0, hintCount);
            int minBank = bankHints[0];
            int robustMin = hintCount >= 8
                ? bankHints[Math.max(1, hintCount / 10)]
                : minBank;
            int medianBank = bankHints[hintCount / 2];
            componentTarget[id] = Math.clamp(
                RiverBankFit.resolveWaterSurface(medianBank, robustMin),
                minBuildY + 1,
                maxBuildY
            );
        }

        for (int index = 0; index < columns.length; index++) {
            ColumnPlan column = columns[index];
            if (!column.river().hasWater()) {
                continue;
            }
            int componentId = componentOf[index];
            if (componentId < 0 || componentId >= componentCount || componentTarget[componentId] == Integer.MIN_VALUE) {
                continue;
            }
            if (borderDistance(localX(index), localZ(index)) > 3) {
                continue;
            }
            int waterY = column.river().waterSurfaceY();
            int target = Math.clamp(componentTarget[componentId], minBuildY + 1, maxBuildY);
            if (target == waterY) {
                continue;
            }
            UkGeoChunkGenerator.RiverShape river = column.river();
            int depth = Math.max(1, river.waterSurfaceY() - river.terrainSurfaceY());
            int newBed = RiverBankFit.bedForWater(target, depth, minBuildY);
            columns[index] = withRiverBedAndWater(column, newBed, target, minBuildY, maxBuildY);
        }
    }

    private static int localX(int index) {
        return index - (index / CHUNK_SIZE) * CHUNK_SIZE;
    }

    private static int localZ(int index) {
        return index / CHUNK_SIZE;
    }

    private static int componentWaterCount(ColumnPlan[] columns, int[] componentOf, int componentId) {
        int count = 0;
        for (int index = 0; index < columns.length; index++) {
            if (componentOf[index] == componentId && columns[index].river().hasWater()) {
                count++;
            }
        }
        return count;
    }

    private static int appendInChunkDryBankTops(
        int[] bankHints,
        int hintCount,
        ColumnPlan[] columns,
        int localX,
        int localZ,
        int radius
    ) {
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                int nx = localX + dx;
                int nz = localZ + dz;
                if (nx < 0 || nz < 0 || nx >= CHUNK_SIZE || nz >= CHUNK_SIZE) {
                    continue;
                }
                ColumnPlan neighbor = columns[nz * CHUNK_SIZE + nx];
                if (neighbor.river().hasWater()) {
                    continue;
                }
                if (hintCount < bankHints.length) {
                    bankHints[hintCount++] = Math.min(neighbor.terrainTop(), neighbor.originalSurfaceY());
                }
            }
        }
        return hintCount;
    }

    private static boolean[] steepCascadeWaterComponents(ColumnPlan[] columns, int[] componentOf) {
        int maxId = maxLabel(componentOf);
        if (maxId < 0) {
            return new boolean[0];
        }
        int componentCount = maxId + 1;
        int[] counts = new int[componentCount];
        int[] steepCounts = new int[componentCount];
        int[] minWater = new int[componentCount];
        int[] maxWater = new int[componentCount];
        java.util.Arrays.fill(minWater, Integer.MAX_VALUE);
        java.util.Arrays.fill(maxWater, Integer.MIN_VALUE);

        for (int index = 0; index < columns.length; index++) {
            int id = componentOf[index];
            if (id < 0 || !columns[index].river().hasWater()) {
                continue;
            }
            int waterY = columns[index].river().waterSurfaceY();
            counts[id]++;
            if (columns[index].steep()) {
                steepCounts[id]++;
            }
            minWater[id] = Math.min(minWater[id], waterY);
            maxWater[id] = Math.max(maxWater[id], waterY);
        }

        boolean[] steepCascade = new boolean[componentCount];
        for (int id = 0; id < componentCount; id++) {
            if (counts[id] < 2) {
                continue;
            }
            int span = maxWater[id] - minWater[id];
            boolean mostlySteep = steepCounts[id] * 2 > counts[id];
            steepCascade[id] = mostlySteep && span > 2 && counts[id] < 32;
        }
        return steepCascade;
    }

    private static int componentWaterSpan(ColumnPlan[] columns, int[] componentOf, int componentId) {
        int minWater = Integer.MAX_VALUE;
        int maxWater = Integer.MIN_VALUE;
        for (int index = 0; index < columns.length; index++) {
            if (componentOf[index] != componentId || !columns[index].river().hasWater()) {
                continue;
            }
            int waterY = columns[index].river().waterSurfaceY();
            minWater = Math.min(minWater, waterY);
            maxWater = Math.max(maxWater, waterY);
        }
        if (minWater == Integer.MAX_VALUE) {
            return 0;
        }
        return maxWater - minWater;
    }

    private static int appendOutwardBorderBankTops(
        int[] bankHints,
        int hintCount,
        int[] surfaceGrid,
        int gridSize,
        int localX,
        int localZ,
        int waterY
    ) {
        int floorY = waterY - RiverBankFit.MAX_BANK_RAISE;
        int gzMin = Math.max(0, localZ - 3);
        int gzMax = Math.min(CHUNK_SIZE - 1, localZ + 3);

        if (localX <= 1) {
            for (int lz = gzMin; lz <= gzMax; lz++) {
                int row = (BORDER + lz) * gridSize;
                for (int gx = 0; gx < BORDER; gx++) {
                    int surface = surfaceGrid[row + gx];
                    if (surface >= floorY && hintCount < bankHints.length) {
                        bankHints[hintCount++] = surface;
                    }
                }
            }
        }
        if (localX >= CHUNK_SIZE - 2) {
            int gxMin = BORDER + CHUNK_SIZE;
            for (int lz = gzMin; lz <= gzMax; lz++) {
                int row = (BORDER + lz) * gridSize;
                for (int gx = gxMin; gx < gridSize; gx++) {
                    int surface = surfaceGrid[row + gx];
                    if (surface >= floorY && hintCount < bankHints.length) {
                        bankHints[hintCount++] = surface;
                    }
                }
            }
        }
        int gxLo = BORDER + localX - 3;
        int gxHi = BORDER + localX + 3;
        if (localZ <= 1) {
            for (int gz = 0; gz < BORDER; gz++) {
                for (int gx = Math.max(0, gxLo); gx <= Math.min(gridSize - 1, gxHi); gx++) {
                    int surface = surfaceGrid[gz * gridSize + gx];
                    if (surface >= floorY && hintCount < bankHints.length) {
                        bankHints[hintCount++] = surface;
                    }
                }
            }
        }
        if (localZ >= CHUNK_SIZE - 2) {
            int gzMinOut = BORDER + CHUNK_SIZE;
            for (int gz = gzMinOut; gz < gridSize; gz++) {
                for (int gx = Math.max(0, gxLo); gx <= Math.min(gridSize - 1, gxHi); gx++) {
                    int surface = surfaceGrid[gz * gridSize + gx];
                    if (surface >= floorY && hintCount < bankHints.length) {
                        bankHints[hintCount++] = surface;
                    }
                }
            }
        }
        return hintCount;
    }

    /**
     * Sample the seam-symmetric DEM strip (outward+inward BORDER) on every edge this
     * component touches. Uses IQR of the strip so neighbouring chunks that share the
     * strip agree without depending on provisional waterY floors.
     */
    private static int appendFullBorderStripBanks(
        int[] bankHints,
        int hintCount,
        int[] surfaceGrid,
        int gridSize,
        ColumnPlan[] columns,
        int[] componentOf,
        int componentId,
        int anchorY
    ) {
        boolean touchW = false;
        boolean touchE = false;
        boolean touchN = false;
        boolean touchS = false;
        for (int index = 0; index < columns.length; index++) {
            if (componentOf[index] != componentId || !columns[index].river().hasWater()) {
                continue;
            }
            int localZ = index / CHUNK_SIZE;
            int localX = index - localZ * CHUNK_SIZE;
            if (localX <= 1) {
                touchW = true;
            }
            if (localX >= CHUNK_SIZE - 2) {
                touchE = true;
            }
            if (localZ <= 1) {
                touchN = true;
            }
            if (localZ >= CHUNK_SIZE - 2) {
                touchS = true;
            }
        }
        int[] seam = new int[512];
        int seamCount = 0;
        if (touchW) {
            for (int lz = 0; lz < CHUNK_SIZE; lz++) {
                int row = (BORDER + lz) * gridSize;
                for (int gx = 0; gx < BORDER * 2; gx++) {
                    if (seamCount < seam.length) {
                        seam[seamCount++] = surfaceGrid[row + gx];
                    }
                }
            }
        }
        if (touchE) {
            int gxMin = gridSize - BORDER * 2;
            for (int lz = 0; lz < CHUNK_SIZE; lz++) {
                int row = (BORDER + lz) * gridSize;
                for (int gx = gxMin; gx < gridSize; gx++) {
                    if (seamCount < seam.length) {
                        seam[seamCount++] = surfaceGrid[row + gx];
                    }
                }
            }
        }
        if (touchN) {
            for (int gz = 0; gz < BORDER * 2; gz++) {
                for (int gx = BORDER; gx < BORDER + CHUNK_SIZE; gx++) {
                    if (seamCount < seam.length) {
                        seam[seamCount++] = surfaceGrid[gz * gridSize + gx];
                    }
                }
            }
        }
        if (touchS) {
            int gzMin = gridSize - BORDER * 2;
            for (int gz = gzMin; gz < gridSize; gz++) {
                for (int gx = BORDER; gx < BORDER + CHUNK_SIZE; gx++) {
                    if (seamCount < seam.length) {
                        seam[seamCount++] = surfaceGrid[gz * gridSize + gx];
                    }
                }
            }
        }
        if (seamCount < 4) {
            return hintCount;
        }
        java.util.Arrays.sort(seam, 0, seamCount);
        // Raw IQR — no waterY/anchor filter so both chunks sharing the strip agree.
        int lo = seamCount / 4;
        int hi = Math.max(lo + 1, (seamCount * 3) / 4);
        for (int i = lo; i < hi && hintCount < bankHints.length; i++) {
            bankHints[hintCount++] = seam[i];
        }
        return hintCount;
    }

    private static int medianOf(int[] values, int count) {
        java.util.Arrays.sort(values, 0, count);
        return values[count / 2];
    }

    /**
     * Fit water to banks: per-column on steep/cascade components, one shared fit on gentle reaches.
     * Raise banks by at most {@link RiverBankFit#MAX_BANK_RAISE}, otherwise lower water.
     *
     * @return true when bank-fit raised dry columns (topology may differ for leveling).
     */
    private static boolean fitWaterToBanksByComponent(ColumnPlan[] columns, int[] componentOf, int minBuildY, int maxBuildY) {
        return fitWaterToBanksByComponent(columns, componentOf, null, 0, minBuildY, maxBuildY);
    }

    /**
     * Fit water to banks by connected component. Gentle reaches share one lowest-bank plane so
     * mid-channel columns (no dry neighbour in radius) inherit edge bank fits. Steep/cascade
     * components stay per-column. Bank samples use {@link ColumnPlan#originalSurfaceY()} only;
     * near chunk borders also samples outward DEM via {@link #appendOutwardBorderBankTops}.
     *
     * @return true when bank-fit raised dry columns (topology may differ for leveling).
     */
    private static boolean fitWaterToBanksByComponent(
        ColumnPlan[] columns,
        int[] componentOf,
        int[] surfaceGrid,
        int gridSize,
        int minBuildY,
        int maxBuildY
    ) {
        final int bankRadius = 3;
        boolean banksConvertedColumns = false;
        int[] bankRaises = new int[columns.length];
        java.util.Arrays.fill(bankRaises, Integer.MIN_VALUE);
        int[] bankScratch = new int[192];

        int maxId = maxLabel(componentOf);
        int componentCount = Math.max(0, maxId + 1);
        int[] componentCounts = new int[componentCount];
        int[] componentSteep = new int[componentCount];
        long[] componentWaterSum = new long[componentCount];
        int[] componentMinWater = new int[componentCount];
        int[] componentMaxWater = new int[componentCount];
        java.util.Arrays.fill(componentMinWater, Integer.MAX_VALUE);
        java.util.Arrays.fill(componentMaxWater, Integer.MIN_VALUE);
        int[][] componentBanks = new int[componentCount][];
        int[] componentBankCounts = new int[componentCount];
        int[] componentMinBank = new int[componentCount];
        java.util.Arrays.fill(componentMinBank, Integer.MAX_VALUE);
        int[] columnMinBank = new int[columns.length];
        java.util.Arrays.fill(columnMinBank, Integer.MAX_VALUE);

        // Pass A: gather per-column bank samples and component stats.
        for (int index = 0; index < columns.length; index++) {
            ColumnPlan column = columns[index];
            if (!column.river().hasWater()) {
                continue;
            }
            int localZ = index / CHUNK_SIZE;
            int localX = index - localZ * CHUNK_SIZE;
            int waterSurface = column.river().waterSurfaceY();
            int bankCount = 0;
            for (int dz = -bankRadius; dz <= bankRadius; dz++) {
                for (int dx = -bankRadius; dx <= bankRadius; dx++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    int nx = localX + dx;
                    int nz = localZ + dz;
                    if (nx < 0 || nz < 0 || nx >= CHUNK_SIZE || nz >= CHUNK_SIZE) {
                        continue;
                    }
                    ColumnPlan neighbor = columns[nz * CHUNK_SIZE + nx];
                    if (neighbor.river().hasWater()) {
                        continue;
                    }
                    if (bankCount < bankScratch.length) {
                        bankScratch[bankCount++] = neighbor.originalSurfaceY();
                    }
                }
            }
            if (surfaceGrid != null && gridSize > 0 && isNearChunkBorder(localX, localZ, 2)) {
                bankCount = appendOutwardBorderBankTops(
                    bankScratch, bankCount, surfaceGrid, gridSize, localX, localZ, waterSurface
                );
            }
            columnMinBank[index] = robustLowBank(bankScratch, bankCount);

            int id = componentOf[index];
            if (id < 0 || id >= componentCount) {
                continue;
            }
            componentCounts[id]++;
            componentWaterSum[id] += waterSurface;
            componentMinWater[id] = Math.min(componentMinWater[id], waterSurface);
            componentMaxWater[id] = Math.max(componentMaxWater[id], waterSurface);
            if (column.steep()) {
                componentSteep[id]++;
            }
            if (bankCount > 0) {
                int[] dest = componentBanks[id];
                int destCount = componentBankCounts[id];
                int needed = destCount + bankCount;
                if (dest == null) {
                    dest = new int[Math.max(64, needed)];
                    componentBanks[id] = dest;
                } else if (needed > dest.length) {
                    dest = java.util.Arrays.copyOf(dest, Math.max(dest.length * 2, needed));
                    componentBanks[id] = dest;
                }
                System.arraycopy(bankScratch, 0, dest, destCount, bankCount);
                componentBankCounts[id] = needed;
            }
        }

        for (int id = 0; id < componentCount; id++) {
            if (componentBankCounts[id] > 0) {
                componentMinBank[id] = robustLowBank(componentBanks[id], componentBankCounts[id]);
            }
        }

        boolean[] mostlySteep = new boolean[componentCount];
        for (int id = 0; id < componentCount; id++) {
            int count = componentCounts[id];
            if (count <= 0) {
                continue;
            }
            int span = componentMaxWater[id] - componentMinWater[id];
            // Wide reaches stay on shared gentle fit even when DEM marks many columns steep.
            mostlySteep[id] = count < 32
                && componentSteep[id] * 2 > count
                && span > 2;
        }

        // Pass B: steep components (or unlabeled) — per-column fit.
        for (int index = 0; index < columns.length; index++) {
            ColumnPlan column = columns[index];
            if (!column.river().hasWater()) {
                continue;
            }
            int id = componentOf[index];
            if (id >= 0 && id < componentCount && !mostlySteep[id]) {
                continue;
            }
            int localZ = index / CHUNK_SIZE;
            int localX = index - localZ * CHUNK_SIZE;
            int waterSurface = column.river().waterSurfaceY();
            int minBank = columnMinBank[index];
            int fitted = RiverBankFit.resolveWaterSurface(waterSurface, minBank);
            fitted = Math.clamp(fitted, minBuildY + 1, maxBuildY);
            if (fitted != waterSurface) {
                UkGeoChunkGenerator.RiverShape river = column.river();
                int depth = Math.max(1, river.waterSurfaceY() - river.terrainSurfaceY());
                int newBed = RiverBankFit.bedForWater(fitted, depth, minBuildY);
                columns[index] = withRiverBedAndWater(column, newBed, fitted, minBuildY, maxBuildY);
                waterSurface = fitted;
            }
            recordBankRaises(columns, bankRaises, localX, localZ, bankRadius, waterSurface, minBank);
        }

        // Pass C: gentle components — water flush with lowest bank; one shared fit for the reach (incl. mid-channel).
        int[] gentleFitted = new int[componentCount];
        java.util.Arrays.fill(gentleFitted, Integer.MIN_VALUE);
        for (int id = 0; id < componentCount; id++) {
            if (componentCounts[id] == 0 || mostlySteep[id]) {
                continue;
            }
            int avgWater = (int) (componentWaterSum[id] / componentCounts[id]);
            // Prefer lowest bank as the shared plane; never seed below banks via min(avg, minWater).
            int fitted = componentMinBank[id] != Integer.MAX_VALUE
                ? componentMinBank[id]
                : avgWater;
            gentleFitted[id] = Math.clamp(fitted, minBuildY + 1, maxBuildY);
        }
        for (int index = 0; index < columns.length; index++) {
            ColumnPlan column = columns[index];
            if (!column.river().hasWater()) {
                continue;
            }
            int id = componentOf[index];
            if (id < 0 || id >= componentCount || mostlySteep[id] || gentleFitted[id] == Integer.MIN_VALUE) {
                continue;
            }
            int localZ = index / CHUNK_SIZE;
            int localX = index - localZ * CHUNK_SIZE;
            int fitted = gentleFitted[id];
            UkGeoChunkGenerator.RiverShape river = column.river();
            if (fitted != river.waterSurfaceY()) {
                int depth = Math.max(1, river.waterSurfaceY() - river.terrainSurfaceY());
                int newBed = RiverBankFit.bedForWater(fitted, depth, minBuildY);
                columns[index] = withRiverBedAndWater(column, newBed, fitted, minBuildY, maxBuildY);
            }
            recordBankRaises(columns, bankRaises, localX, localZ, bankRadius, fitted, componentMinBank[id]);
        }

        // Pass D: apply bank raises to dry columns.
        for (int index = 0; index < columns.length; index++) {
            ColumnPlan column = columns[index];
            if (bankRaises[index] == Integer.MIN_VALUE || column.river().hasWater()) {
                continue;
            }
            int raisedTop = Math.clamp(bankRaises[index], minBuildY + 1, maxBuildY);
            if (raisedTop <= column.terrainTop()) {
                continue;
            }
            UkGeoChunkGenerator.RiverShape river = column.river();
            UkGeoChunkGenerator.RiverShape raisedRiver = new UkGeoChunkGenerator.RiverShape(
                false,
                river.influenced(),
                raisedTop,
                raisedTop,
                river.floorMaterial()
            );
            int columnTop = Math.clamp(Math.max(column.columnTop(), raisedTop), minBuildY, maxBuildY);
            columns[index] = new ColumnPlan(
                column.originalSurfaceY(),
                raisedTop,
                columnTop,
                column.steep(),
                column.beachSandDepth(),
                raisedRiver,
                column.vegetationClass(),
                column.surfaceRock(),
                column.exposedSurfaceRock(),
                column.hasHeightData()
            );
            banksConvertedColumns = true;
        }
        return banksConvertedColumns;
    }


    private static void applyBankRaises(ColumnPlan[] columns, int[] bankRaises, int minBuildY, int maxBuildY) {
        for (int index = 0; index < columns.length; index++) {
            ColumnPlan column = columns[index];
            if (bankRaises[index] == Integer.MIN_VALUE || column.river().hasWater()) {
                continue;
            }
            int raisedTop = Math.clamp(bankRaises[index], minBuildY + 1, maxBuildY);
            if (raisedTop <= column.terrainTop()) {
                continue;
            }
            UkGeoChunkGenerator.RiverShape river = column.river();
            UkGeoChunkGenerator.RiverShape raisedRiver = new UkGeoChunkGenerator.RiverShape(
                false,
                river.influenced(),
                raisedTop,
                raisedTop,
                river.floorMaterial()
            );
            int columnTop = Math.clamp(Math.max(column.columnTop(), raisedTop), minBuildY, maxBuildY);
            columns[index] = new ColumnPlan(
                column.originalSurfaceY(),
                raisedTop,
                columnTop,
                column.steep(),
                column.beachSandDepth(),
                raisedRiver,
                column.vegetationClass(),
                column.surfaceRock(),
                column.exposedSurfaceRock(),
                column.hasHeightData()
            );
        }
    }

    private static void recordBankRaises(
        ColumnPlan[] columns,
        int[] bankRaises,
        int localX,
        int localZ,
        int bankRadius,
        int waterSurface,
        int minBank
    ) {
        if (minBank == Integer.MAX_VALUE || waterSurface - minBank <= 0 || waterSurface - minBank > RiverBankFit.MAX_BANK_RAISE) {
            return;
        }
        for (int dz = -bankRadius; dz <= bankRadius; dz++) {
            for (int dx = -bankRadius; dx <= bankRadius; dx++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                int nx = localX + dx;
                int nz = localZ + dz;
                if (nx < 0 || nz < 0 || nx >= CHUNK_SIZE || nz >= CHUNK_SIZE) {
                    continue;
                }
                int nIndex = nz * CHUNK_SIZE + nx;
                ColumnPlan neighbor = columns[nIndex];
                if (neighbor.river().hasWater()) {
                    continue;
                }
                int bankTop = neighbor.terrainTop();
                int raised = RiverBankFit.raiseBankToward(bankTop, waterSurface);
                if (raised > bankTop) {
                    int prevRaise = bankRaises[nIndex];
                    bankRaises[nIndex] = prevRaise == Integer.MIN_VALUE ? raised : Math.max(prevRaise, raised);
                }
            }
        }
    }


    /**
     * Level high banks to the low-bank water plane, then conform nearby terrain (carve high, light-raise low within reach).
     * Skips steep cascade/waterfall components.
     */
    private static void carveHighBanksTowardWater(ColumnPlan[] columns, int minBuildY, int maxBuildY) {
        int[] componentOf = labelWaterComponents(columns);
        boolean[] steepCascade = steepCascadeWaterComponents(columns, componentOf);
        int reach = (int) Math.round(RiverBankFit.BANK_CARVE_REACH);

        for (int index = 0; index < columns.length; index++) {
            ColumnPlan column = columns[index];
            if (column.river().hasWater()) {
                continue;
            }
            int terrainTop = column.terrainTop();
            int bestWater = Integer.MIN_VALUE;
            double bestDist = Double.MAX_VALUE;
            int localZ = index / CHUNK_SIZE;
            int localX = index - localZ * CHUNK_SIZE;
            for (int dz = -reach; dz <= reach; dz++) {
                for (int dx = -reach; dx <= reach; dx++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    int nx = localX + dx;
                    int nz = localZ + dz;
                    if (nx < 0 || nz < 0 || nx >= CHUNK_SIZE || nz >= CHUNK_SIZE) {
                        continue;
                    }
                    int nIndex = nz * CHUNK_SIZE + nx;
                    ColumnPlan neighbor = columns[nIndex];
                    if (!neighbor.river().hasWater()) {
                        continue;
                    }
                    int id = componentOf[nIndex];
                    if (id >= 0 && steepCascade.length > id && steepCascade[id]) {
                        continue;
                    }
                    double dist = Math.hypot(dx, dz);
                    if (dist > RiverBankFit.BANK_CARVE_REACH) {
                        continue;
                    }
                    int waterY = neighbor.river().waterSurfaceY();
                    if (dist < bestDist || (dist == bestDist && waterY < bestWater)) {
                        bestDist = dist;
                        bestWater = waterY;
                    }
                }
            }
            if (bestWater == Integer.MIN_VALUE) {
                continue;
            }
            int target = RiverBankFit.bankConformTarget(
                column.originalSurfaceY(), bestWater, bestDist, RiverBankFit.BANK_CARVE_REACH
            );
            target = Math.clamp(target, minBuildY + 1, maxBuildY);
            if (target == terrainTop) {
                continue;
            }
            UkGeoChunkGenerator.RiverShape river = column.river();
            UkGeoChunkGenerator.RiverShape carved = new UkGeoChunkGenerator.RiverShape(
                false,
                river.influenced(),
                target,
                bestWater,
                river.floorMaterial()
            );
            int columnTop = Math.clamp(Math.max(column.columnTop(), target), minBuildY, maxBuildY);
            columns[index] = new ColumnPlan(
                column.originalSurfaceY(),
                target,
                columnTop,
                column.steep(),
                column.beachSandDepth(),
                carved,
                column.vegetationClass(),
                column.surfaceRock(),
                column.exposedSurfaceRock(),
                column.hasHeightData()
            );
        }
    }

    private static int maxLabel(int[] labels) {
        int max = -1;
        for (int id : labels) {
            max = Math.max(max, id);
        }
        return max;
    }

    private static final int[][] CARDINAL_OFFSETS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] EIGHT_OFFSETS = {
        {1, 0}, {-1, 0}, {0, 1}, {0, -1},
        {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };
    private static final int RIVER_BED_MAX_NEIGHBOR_STEP = 1;
    private static final int RIVER_BED_SMOOTH_PASSES = 1;

    /** 4-connected flood-fill labels for hasWater columns; -1 = dry / no water. */
    private static int[] labelWaterComponents(ColumnPlan[] columns) {
        int[] componentOf = new int[columns.length];
        java.util.Arrays.fill(componentOf, -1);
        int[] queue = new int[columns.length];
        int nextId = 0;
        for (int seed = 0; seed < columns.length; seed++) {
            if (!columns[seed].river().hasWater() || componentOf[seed] >= 0) {
                continue;
            }
            int head = 0;
            int tail = 0;
            queue[tail++] = seed;
            componentOf[seed] = nextId;
            while (head < tail) {
                int index = queue[head++];
                int localZ = index / CHUNK_SIZE;
                int localX = index - localZ * CHUNK_SIZE;
                for (int[] offset : CARDINAL_OFFSETS) {
                    int nx = localX + offset[0];
                    int nz = localZ + offset[1];
                    if (nx < 0 || nz < 0 || nx >= CHUNK_SIZE || nz >= CHUNK_SIZE) {
                        continue;
                    }
                    int neighbor = nz * CHUNK_SIZE + nx;
                    if (componentOf[neighbor] >= 0 || !columns[neighbor].river().hasWater()) {
                        continue;
                    }
                    componentOf[neighbor] = nextId;
                    queue[tail++] = neighbor;
                }
            }
            nextId++;
        }
        return componentOf;
    }

    private static void smoothRiverBedsInComponents(ColumnPlan[] columns, int minBuildY, int maxBuildY) {
        smoothRiverBedsInComponents(columns, labelWaterComponents(columns), minBuildY, maxBuildY);
    }

    /**
     * Limit |bed[i]-bed[neighbour]| within each water component so mid-channel ridges/stairs vanish.
     */
    private static void smoothRiverBedsInComponents(ColumnPlan[] columns, int[] componentOf, int minBuildY, int maxBuildY) {
        int[] beds = new int[columns.length];
        int componentCount = 0;
        for (int index = 0; index < columns.length; index++) {
            UkGeoChunkGenerator.RiverShape river = columns[index].river();
            // Lakes keep LakeBathymetry beds; do not river-smooth them.
            if (river.hasWater() && !river.lake()) {
                beds[index] = river.terrainSurfaceY();
                componentCount = Math.max(componentCount, componentOf[index] + 1);
            } else {
                beds[index] = Integer.MIN_VALUE;
            }
        }
        int[] waterCounts = new int[componentCount];
        long[] depthSums = new long[componentCount];
        for (int index = 0; index < columns.length; index++) {
            if (beds[index] == Integer.MIN_VALUE) {
                continue;
            }
            int id = componentOf[index];
            if (id < 0 || id >= componentCount) {
                continue;
            }
            UkGeoChunkGenerator.RiverShape river = columns[index].river();
            waterCounts[id]++;
            depthSums[id] += Math.max(1, river.waterSurfaceY() - river.terrainSurfaceY());
        }
        int[] passLimit = new int[componentCount];
        int maxPasses = 1;
        for (int id = 0; id < componentCount; id++) {
            if (waterCounts[id] == 0) {
                passLimit[id] = 0;
                continue;
            }
            double avgDepth = depthSums[id] / (double) waterCounts[id];
            int passes = (waterCounts[id] < 12 || avgDepth <= 2.5) ? 1 : RIVER_BED_SMOOTH_PASSES;
            passLimit[id] = passes;
            maxPasses = Math.max(maxPasses, passes);
        }
        for (int pass = 0; pass < maxPasses; pass++) {
            int[] next = beds.clone();
            for (int index = 0; index < columns.length; index++) {
                if (beds[index] == Integer.MIN_VALUE) {
                    continue;
                }
                int component = componentOf[index];
                if (component < 0 || component >= componentCount || pass >= passLimit[component]) {
                    continue;
                }
                int localZ = index / CHUNK_SIZE;
                int localX = index - localZ * CHUNK_SIZE;
                int bed = beds[index];
                for (int[] offset : CARDINAL_OFFSETS) {
                    int nx = localX + offset[0];
                    int nz = localZ + offset[1];
                    if (nx < 0 || nz < 0 || nx >= CHUNK_SIZE || nz >= CHUNK_SIZE) {
                        continue;
                    }
                    int neighbor = nz * CHUNK_SIZE + nx;
                    if (componentOf[neighbor] != component || beds[neighbor] == Integer.MIN_VALUE) {
                        continue;
                    }
                    int neighborBed = beds[neighbor];
                    if (bed > neighborBed + RIVER_BED_MAX_NEIGHBOR_STEP) {
                        bed = neighborBed + RIVER_BED_MAX_NEIGHBOR_STEP;
                    } else if (bed < neighborBed - RIVER_BED_MAX_NEIGHBOR_STEP) {
                        bed = neighborBed - RIVER_BED_MAX_NEIGHBOR_STEP;
                    }
                }
                next[index] = Math.max(minBuildY + 1, bed);
            }
            beds = next;
        }
        for (int index = 0; index < columns.length; index++) {
            if (beds[index] == Integer.MIN_VALUE) {
                continue;
            }
            ColumnPlan column = columns[index];
            UkGeoChunkGenerator.RiverShape river = column.river();
            int waterY = river.waterSurfaceY();
            int newBed = Math.min(beds[index], waterY - 1);
            newBed = Math.max(minBuildY + 1, newBed);
            // Neighbour smoothing must not undo the channel's mountain budget.
            newBed = RiverBankFit.capBedIncision(column.originalSurfaceY(), newBed);
            if (newBed == river.terrainSurfaceY()) {
                continue;
            }
            // Beds only: copy the baked water Y and never raise it to follow the bed.
            UkGeoChunkGenerator.RiverShape shaped = river.withBedAndWater(newBed, waterY);
            int columnTop = Math.clamp(Math.max(column.columnTop(), waterY), minBuildY, maxBuildY);
            columns[index] = new ColumnPlan(
                column.originalSurfaceY(),
                newBed,
                columnTop,
                column.steep(),
                column.beachSandDepth(),
                shaped,
                column.vegetationClass(),
                column.surfaceRock(),
                column.exposedSurfaceRock(),
                column.hasHeightData()
            );
        }
    }

    /**
     * Move water/bed together while preserving column depth.
     * Callers pass depth from waterSurfaceY - terrainSurfaceY; that depth already encodes the bowl profile.
     */
    private static ColumnPlan withRiverBedAndWater(
        ColumnPlan column,
        int newBed,
        int waterY,
        int minBuildY,
        int maxBuildY
    ) {
        UkGeoChunkGenerator.RiverShape river = column.river();
        waterY = Math.max(waterY, newBed + 1);
        UkGeoChunkGenerator.RiverShape shaped = river.withBedAndWater(newBed, waterY);
        int columnTop = Math.clamp(Math.max(column.columnTop(), waterY), minBuildY, maxBuildY);
        return new ColumnPlan(
            column.originalSurfaceY(),
            newBed,
            columnTop,
            column.steep(),
            column.beachSandDepth(),
            shaped,
            column.vegetationClass(),
            column.surfaceRock(),
            column.exposedSurfaceRock(),
            column.hasHeightData()
        );
    }

    private static void clearUnplannedSurfaceWater(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int localZ, int terrainTop) {
        int fromY = Math.max(chunk.getMinBuildHeight(), terrainTop + 1);
        int toY = Math.min(chunk.getMaxBuildHeight() - 1, terrainTop + 4);
        for (int y = fromY; y <= toY; y++) {
            if (chunk.getBlockState(cursor.set(localX, y, localZ)).is(Blocks.WATER)) {
                setBlock(chunk, cursor, localX, y, localZ, Blocks.AIR.defaultBlockState());
            }
        }
    }

    private static void clearWaterAboveSurface(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int localZ, int waterSurfaceY) {
        int fromY = Math.max(chunk.getMinBuildHeight(), waterSurfaceY + 1);
        int toY = Math.min(chunk.getMaxBuildHeight() - 1, waterSurfaceY + 3);
        for (int y = fromY; y <= toY; y++) {
            if (chunk.getBlockState(cursor.set(localX, y, localZ)).is(Blocks.WATER)) {
                setBlock(chunk, cursor, localX, y, localZ, Blocks.AIR.defaultBlockState());
            }
        }
    }

    private static BlockState enforcedWaterColumnState(int y, ColumnPlan column, int minBuildY, int seaLevelY) {
        int floorY = column.terrainTop();
        if (y > floorY) {
            return Blocks.WATER.defaultBlockState();
        }
        return columnStateFor(
            y,
            floorY,
            minBuildY,
            column.surfaceRock(),
            column.exposedSurfaceRock(),
            column.steep(),
            column.river(),
            column.originalSurfaceY(),
            column.beachSandDepth(),
            column.vegetationClass(),
            seaLevelY
        );
    }

    static void applyOres(Plan plan, ChunkAccess chunk) {
        applyOres(plan, chunk, null, null);
    }

    private static void applyOres(Plan plan, ChunkAccess chunk, LevelChunkSection[] sectionCache, SectionWriteCursor sectionCursor) {
        long startNanos = System.nanoTime();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        LevelChunkSection[] cache = sectionCache;
        SectionWriteCursor writeCursor = sectionCursor;
        if (FAST_SECTION_WRITES && cache == null) {
            cache = new LevelChunkSection[chunk.getSectionsCount()];
            writeCursor = new SectionWriteCursor();
        }
        for (OrePlacement placement : plan.orePlacements) {
            ColumnPlan column = plan.columns[placement.localZ() * CHUNK_SIZE + placement.localX()];
            if (isProtectedWaterColumn(column, placement.y(), plan.seaLevelY())) {
                continue;
            }
            BlockState current = chunk.getBlockState(cursor.set(placement.localX(), placement.y(), placement.localZ()));
            // Veins sit in the host rock too, now that geology runs deep (chalk, limestone, mudstone...).
            boolean hostRock = column.hasHeightData()
                && placement.y() < column.terrainTop() - 4
                && !isLooseGround(column.surfaceRock())
                && current.is(column.surfaceRock().getBlock());
            if (current.is(Blocks.STONE) || current.is(Blocks.DEEPSLATE) || hostRock) {
                if (hasAirOrWaterNeighbor(chunk, cursor, placement.localX(), placement.y(), placement.localZ())) {
                    continue;
                }
                setBlock(chunk, cursor, cache, writeCursor, placement.localX(), placement.y(), placement.localZ(), placement.state());
            }
        }
        logTiming("ChunkTerrainPlanner.applyOres", chunk, startNanos);
    }


    private static boolean hasAirOrWaterNeighbor(ChunkAccess chunk, BlockPos.MutableBlockPos cursor, int localX, int y, int localZ) {
        int[][] offsets = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        int buildMin = chunk.getMinBuildHeight();
        int buildMax = chunk.getMaxBuildHeight();
        for (int[] offset : offsets) {
            int nx = localX + offset[0];
            int ny = y + offset[1];
            int nz = localZ + offset[2];
            if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16 || ny < buildMin || ny >= buildMax) {
                continue;
            }
            BlockState neighbor = chunk.getBlockState(cursor.set(nx, ny, nz));
            if (neighbor.isAir() || neighbor.getFluidState().is(Fluids.WATER)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Subaerial relief only: underwater ocean-floor samples are ignored when the column itself is at
     * or above sea level. Otherwise WG dry-land ocean seeding (deeper shelves where DEM does not
     * emerge) would mark every normal beach as a cliff and suppress sand.
     */
    /**
     * Lowest surface within {@link #ROCK_FLOOR_RADIUS} blocks of each column (pre-river grid). Where a
     * neighbour is much lower, this column's side is a cliff face, and its geology must reach down to
     * that floor or the face shows plain stone under a thin cap (the White Cliffs of Dover, 22 Dec 2026).
     */
    static int[] buildRockFloorY(int[] surfaceGrid, int gridSize) {
        int[] floor = new int[CHUNK_SIZE * CHUNK_SIZE];
        for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
            for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                int min = Integer.MAX_VALUE;
                for (int dz = -ROCK_FLOOR_RADIUS; dz <= ROCK_FLOOR_RADIUS; dz++) {
                    int row = (localZ + BORDER + dz) * gridSize + BORDER + localX;
                    for (int dx = -ROCK_FLOOR_RADIUS; dx <= ROCK_FLOOR_RADIUS; dx++) {
                        min = Math.min(min, surfaceGrid[row + dx]);
                    }
                }
                floor[localZ * CHUNK_SIZE + localX] = min;
            }
        }
        return floor;
    }

    /** Lowest ground directly beside each column (pre-river grid): its sides are open to the air down to there. */
    static int[] buildTurfFloorY(int[] surfaceGrid, int gridSize) {
        int[] floor = new int[CHUNK_SIZE * CHUNK_SIZE];
        for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
            for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                int at = (localZ + BORDER) * gridSize + BORDER + localX;
                floor[localZ * CHUNK_SIZE + localX] = Math.min(
                    Math.min(surfaceGrid[at - 1], surfaceGrid[at + 1]),
                    Math.min(surfaceGrid[at - gridSize], surfaceGrid[at + gridSize]));
            }
        }
        return floor;
    }

    /** A step taller than this is a rock face, not a grassy bank. */
    static final int MAX_TURF_STEP = 5;

    static boolean hasTurfSides(int terrainTop, int turfFloorY) {
        int step = terrainTop - turfFloorY;
        return step >= 2 && step <= MAX_TURF_STEP;
    }

    /**
     * Rock below the shallow geology layer: the column's geology where its side is exposed (down to
     * {@code geologyFloorY}), otherwise stone or deepslate. Loose sand becomes sandstone so cliff
     * faces do not collapse.
     */
    static BlockState deepRockState(int y, int geologyFloorY, BlockState surfaceRock) {
        if (y >= geologyFloorY && !surfaceRock.is(Blocks.STONE) && !surfaceRock.is(Blocks.DEEPSLATE)) {
            if (surfaceRock.is(Blocks.SAND) || surfaceRock.is(Blocks.GRAVEL)) {
                return Blocks.SANDSTONE.defaultBlockState();
            }
            return surfaceRock;
        }
        return y < 0 ? Blocks.DEEPSLATE.defaultBlockState() : Blocks.STONE.defaultBlockState();
    }

    /**
     * Lowest Y the geology reaches in a column: its normal depth below the terrain top, or further
     * down to the foot of an exposed face beside it, never more than MAX_EXPOSED_GEOLOGY_DEPTH.
     */
    static int geologyFloorY(int terrainTop, int rockFloorY, int geologyDepth) {
        return Math.max(terrainTop - MAX_EXPOSED_GEOLOGY_DEPTH, Math.min(terrainTop - geologyDepth, rockFloorY - 2));
    }

    /**
     * How deep a column's geology runs on flat ground. Bedrock geology (chalk, limestone, sandstone,
     * mudstone, granite...) runs MINERAL_DEPOSIT_SURFACE_DEPTH blocks; loose ground (sand, gravel,
     * clay, mud) stays a shallow 12-block skin over stone.
     */
    static int geologyDepth(BlockState surfaceRock) {
        if (surfaceRock.is(Blocks.STONE) || surfaceRock.is(Blocks.DEEPSLATE) || isLooseGround(surfaceRock)) {
            return 12;
        }
        return MINERAL_DEPOSIT_SURFACE_DEPTH;
    }

    private static boolean isLooseGround(BlockState state) {
        return state.is(Blocks.SAND) || state.is(Blocks.GRAVEL) || state.is(Blocks.CLAY) || state.is(Blocks.MUD) || state.is(Blocks.DIRT);
    }

    /** A column with ground at least this much lower within ROCK_FLOOR_RADIUS is a cliff: no soil under its grass. */
    static final int CLIFF_DROP = 5;

    static boolean isCliffColumn(int terrainTop, int rockFloorY) {
        return terrainTop - rockFloorY >= CLIFF_DROP;
    }

    private static boolean isSteep(int[] surfaceGrid, int gridSize, int gx, int gz, int seaLevelY) {
        int center = surfaceGrid[gz * gridSize + gx];
        int max = center;
        int min = center;
        int step = 4;
        int[] offsets = {step, 0, -step, 0, 0, step, 0, -step};
        for (int i = 0; i < offsets.length; i += 2) {
            int nx = gx + offsets[i];
            int nz = gz + offsets[i + 1];
            if (nx < 0 || nz < 0 || nx >= gridSize || nz >= gridSize) {
                continue;
            }
            int sample = surfaceGrid[nz * gridSize + nx];
            // Flat coasts next to a deepened shelf are not land cliffs; beach rise limits still
            // suppress sand on real elevated cliff tops.
            if (center >= seaLevelY && sample < seaLevelY) {
                continue;
            }
            max = Math.max(max, sample);
            min = Math.min(min, sample);
        }
        return max - min >= 6;
    }

    private static double smoothstep(double value) {
        double t = Math.clamp(value, 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    private static void fillColumn(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        LevelChunkSection[] sectionCache,
        SectionWriteCursor sectionCursor,
        int localX,
        int localZ,
        int worldX,
        int worldZ,
        int minBuildY,
        ColumnPlan column,
        WaterProtection protection,
        int seaLevelY,
        CaveMask caveMask,
        int vanillaTop,
        int rockFloorY,
        int turfFloorY
    ) {
        int terrainTop = column.terrainTop();
        int columnTop = column.columnTop();
        int clearTop = caveMask.usesDelegate() ? Math.max(columnTop, Math.min(vanillaTop, caveMask.delegateMaxY())) : columnTop;
        UkGeoChunkGenerator.RiverShape river = column.river();
        BlockState surfaceRock = column.surfaceRock();
        BlockState exposedSurfaceRock = column.exposedSurfaceRock();
        boolean steep = column.steep();
        int originalSurfaceY = column.originalSurfaceY();
        int beachSandDepth = column.beachSandDepth();
        int vegetationClass = column.vegetationClass();

        setBlock(chunk, cursor, sectionCache, sectionCursor, localX, minBuildY, localZ, Blocks.BEDROCK.defaultBlockState());
        int stoneTop = Math.max(minBuildY + 1, terrainTop - 12);
        int geologyFloorY = column.hasHeightData() ? geologyFloorY(terrainTop, rockFloorY, geologyDepth(surfaceRock)) : Integer.MAX_VALUE;
        // Cliff faces show bare rock under the grass edge instead of a dirt band.
        boolean bareCliff = column.hasHeightData() && !river.hasWater() && isCliffColumn(terrainTop, rockFloorY);
        // Grassy slopes stay green down each step, where dirt would show as brown stripes.
        boolean turfSides = column.hasHeightData() && !river.hasWater() && column.beachSandDepth() == 0
            && isGreen(exposedSurfaceRock) && hasTurfSides(terrainTop, turfFloorY);
        for (int y = minBuildY + 1; y < stoneTop; y++) {
            boolean allowCave = !steep || y < terrainTop - 8;
            CaveState caveState = y <= terrainTop && allowCave && caveMask.mayCarveAtY(y, vanillaTop)
                ? caveState(chunk, cursor, caveMask, localX, y, localZ, worldX, worldZ, vanillaTop, terrainTop)
                : CaveState.SOLID;
            if (caveState == CaveState.AIR) {
                if (isProtectedWaterCave(protection, y)) {
                    setBlock(chunk, cursor, sectionCache, sectionCursor, localX, y, localZ, protectedWaterState(column, protection, y, minBuildY, surfaceRock, steep, river, originalSurfaceY, vegetationClass, seaLevelY));
                    continue;
                }
                setBlock(chunk, cursor, sectionCache, sectionCursor, localX, y, localZ, Blocks.AIR.defaultBlockState());
                continue;
            } else if (caveState == CaveState.LAVA) {
                if (isProtectedWaterCave(protection, y)) {
                    setBlock(chunk, cursor, sectionCache, sectionCursor, localX, y, localZ, protectedWaterState(column, protection, y, minBuildY, surfaceRock, steep, river, originalSurfaceY, vegetationClass, seaLevelY));
                    continue;
                }
                setBlock(chunk, cursor, sectionCache, sectionCursor, localX, y, localZ, Blocks.LAVA.defaultBlockState());
                continue;
            }
            setBlock(chunk, cursor, sectionCache, sectionCursor, localX, y, localZ, deepRockState(y, geologyFloorY, surfaceRock));
        }
        for (int y = stoneTop; y <= clearTop; y++) {
            boolean allowCave = !steep || y < terrainTop - 8;
            CaveState caveState = y <= terrainTop && allowCave && caveMask.mayCarveAtY(y, vanillaTop)
                ? caveState(chunk, cursor, caveMask, localX, y, localZ, worldX, worldZ, vanillaTop, terrainTop)
                : CaveState.SOLID;
            if (caveState == CaveState.AIR) {
                if (isProtectedWaterCave(protection, y)) {
                    setBlock(chunk, cursor, sectionCache, sectionCursor, localX, y, localZ, protectedWaterState(column, protection, y, minBuildY, surfaceRock, steep, river, originalSurfaceY, vegetationClass, seaLevelY));
                    continue;
                }
                setBlock(chunk, cursor, sectionCache, sectionCursor, localX, y, localZ, Blocks.AIR.defaultBlockState());
                continue;
            } else if (caveState == CaveState.LAVA) {
                if (isProtectedWaterCave(protection, y)) {
                    setBlock(chunk, cursor, sectionCache, sectionCursor, localX, y, localZ, protectedWaterState(column, protection, y, minBuildY, surfaceRock, steep, river, originalSurfaceY, vegetationClass, seaLevelY));
                    continue;
                }
                setBlock(chunk, cursor, sectionCache, sectionCursor, localX, y, localZ, Blocks.LAVA.defaultBlockState());
                continue;
            }
            BlockState state = columnStateFor(y, terrainTop, minBuildY, surfaceRock, exposedSurfaceRock, steep, river, originalSurfaceY, beachSandDepth, vegetationClass, seaLevelY);
            if (turfSides && y < terrainTop && y > turfFloorY && !state.isAir()) {
                state = Blocks.MOSS_BLOCK.defaultBlockState();
            } else if (bareCliff && y < terrainTop && state.is(Blocks.DIRT)) {
                state = deepRockState(y, Integer.MIN_VALUE, surfaceRock);
            } else if (y < terrainTop - 3 && (state.is(Blocks.STONE) || state.is(Blocks.DEEPSLATE))) {
                state = deepRockState(y, geologyFloorY, surfaceRock);
            }
            setBlock(chunk, cursor, sectionCache, sectionCursor, localX, y, localZ, state);
        }
    }

    private static boolean isProtectedWaterCave(WaterProtection protection, int y) {
        return protection.hasWater() && y <= protection.waterSurfaceY() && y >= protection.floorY() - WATERBED_PROTECTION_DEPTH;
    }

    private static boolean isProtectedWaterColumn(ColumnPlan column, int y, int seaLevelY) {
        int waterSurfaceY = plannedWaterSurfaceY(column, seaLevelY);
        if (waterSurfaceY == Integer.MIN_VALUE || y > waterSurfaceY) {
            return false;
        }
        int floorY = column.terrainTop();
        return y >= floorY - WATERBED_PROTECTION_DEPTH;
    }

    private static BlockState protectedWaterState(
        ColumnPlan column,
        WaterProtection protection,
        int y,
        int minBuildY,
        BlockState surfaceRock,
        boolean steep,
        UkGeoChunkGenerator.RiverShape river,
        int originalSurfaceY,
        int vegetationClass,
        int seaLevelY
    ) {
        BlockState planned = columnStateFor(y, column.terrainTop(), minBuildY, surfaceRock, column.exposedSurfaceRock(), steep, river, originalSurfaceY, column.beachSandDepth(), vegetationClass, seaLevelY);
        if (!planned.isAir()) {
            return planned;
        }
        return y <= protection.waterSurfaceY() ? Blocks.WATER.defaultBlockState() : Blocks.STONE.defaultBlockState();
    }

    private static boolean isPlannedWaterVolume(ColumnPlan column, int y, int seaLevelY) {
        int waterSurfaceY = plannedWaterSurfaceY(column, seaLevelY);
        return waterSurfaceY != Integer.MIN_VALUE && y > column.terrainTop() && y <= waterSurfaceY;
    }

    static int plannedWaterSurfaceY(ColumnPlan column, int seaLevelY) {
        if (column.river().hasWater()) {
            return column.river().waterSurfaceY();
        }
        if (column.originalSurfaceY() < seaLevelY) {
            return seaLevelY;
        }
        return Integer.MIN_VALUE;
    }

    private static WaterProtection[] waterProtections(Plan plan) {
        WaterProtection[] protections = new WaterProtection[CHUNK_SIZE * CHUNK_SIZE];
        for (int localZ = 0; localZ < CHUNK_SIZE; localZ++) {
            for (int localX = 0; localX < CHUNK_SIZE; localX++) {
                ColumnPlan column = plan.columns[localZ * CHUNK_SIZE + localX];
                int ownSurface = plannedWaterSurfaceY(column, plan.seaLevelY());
                boolean ownWater = ownSurface != Integer.MIN_VALUE;
                int waterSurfaceY = ownSurface;
                int floorY = ownWater ? column.terrainTop() : Integer.MIN_VALUE;
                // Do not raise a column's water to a taller neighbour (that created mid-stream humps).
                // Only borrow neighbour water level for dry bank columns that need bed protection.
                if (!ownWater) {
                    for (int dz = -1; dz <= 1; dz++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            int nx = localX + dx;
                            int nz = localZ + dz;
                            if (nx < 0 || nz < 0 || nx >= CHUNK_SIZE || nz >= CHUNK_SIZE || (dx == 0 && dz == 0)) {
                                continue;
                            }
                            ColumnPlan neighbor = plan.columns[nz * CHUNK_SIZE + nx];
                            int neighborSurface = plannedWaterSurfaceY(neighbor, plan.seaLevelY());
                            if (neighborSurface == Integer.MIN_VALUE) {
                                continue;
                            }
                            waterSurfaceY = waterSurfaceY == Integer.MIN_VALUE
                                ? neighborSurface
                                : Math.min(waterSurfaceY, neighborSurface);
                            floorY = floorY == Integer.MIN_VALUE
                                ? neighbor.terrainTop()
                                : Math.min(floorY, neighbor.terrainTop());
                        }
                    }
                }
                boolean foundWater = waterSurfaceY != Integer.MIN_VALUE;
                protections[localZ * CHUNK_SIZE + localX] = foundWater ? new WaterProtection(true, waterSurfaceY, floorY) : WaterProtection.none();
            }
        }
        return protections;
    }

    private static CaveState caveState(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        CaveMask caveMask,
        int localX,
        int y,
        int localZ,
        int worldX,
        int worldZ,
        int vanillaTop,
        int terrainTop
    ) {
        if (y > terrainTop) {
            return CaveState.SOLID;
        }
        if (!caveMask.usesDelegate()) {
            debugCave(worldX, y, worldZ, terrainTop, vanillaTop, caveMask, false);
            return CaveState.SOLID;
        }
        boolean delegateCave = false;
        if (caveMask.canSampleDelegate(y) && y <= vanillaTop) {
            BlockState existing = chunk.getBlockState(cursor.set(localX, y, localZ));
            delegateCave = existing.isAir() || existing.is(Blocks.LAVA);
        }
        debugCave(worldX, y, worldZ, terrainTop, vanillaTop, caveMask, delegateCave);
        return delegateCave ? CaveState.AIR : CaveState.SOLID;
    }

    private static void debugCave(
        int worldX,
        int y,
        int worldZ,
        int terrainTop,
        int vanillaTop,
        CaveMask caveMask,
        boolean delegateCave
    ) {
        if (!DEBUG_CAVES || Math.abs(worldX - DEBUG_CAVE_X) > DEBUG_CAVE_RADIUS || Math.abs(worldZ - DEBUG_CAVE_Z) > DEBUG_CAVE_RADIUS || Math.floorMod(y, 16) != 0) {
            return;
        }
        UkGeoMod.LOGGER.info(
            "UKGeo cave debug x={} y={} z={} terrainTop={} surfaceDepth={} vanillaTop={} delegateRange={}..{} mode={} canDelegate={} delegateCave={}",
            worldX,
            y,
            worldZ,
            terrainTop,
            terrainTop - y,
            vanillaTop,
            caveMask.delegateMinY(),
            caveMask.delegateMaxY(),
            caveMask.mode(y),
            caveMask.canSampleDelegate(y),
            delegateCave
        );
    }

    static BlockState columnStateFor(
        int y,
        int surfaceY,
        int minBuildY,
        BlockState surfaceRock,
        BlockState exposedSurfaceRock,
        boolean steep,
        UkGeoChunkGenerator.RiverShape river,
        int originalSurfaceY,
        int beachSandDepth,
        int vegetationClass,
        int seaLevelY
    ) {
        if (river.hasWater() && y > surfaceY && y <= river.waterSurfaceY()) {
            return Blocks.WATER.defaultBlockState();
        }
        if (river.hasWater() && y > river.waterSurfaceY() && y <= originalSurfaceY) {
            return y <= seaLevelY ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState();
        }
        if (y > surfaceY) {
            return y <= seaLevelY ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState();
        }
        if (river.hasWater() && y >= surfaceY - 1 && y < river.waterSurfaceY()) {
            return river.floorMaterial();
        }
        // Open ocean beds: sand on the top ~3 of the seabed, then dirt/rock below.
        if (!river.hasWater()
            && originalSurfaceY < seaLevelY
            && surfaceY <= seaLevelY + 2
            && y >= surfaceY - 2) {
            return Blocks.SAND.defaultBlockState();
        }
        if (!river.hasWater() && beachSandDepth > 0 && y > surfaceY - beachSandDepth) {
            return Blocks.SAND.defaultBlockState();
        }
        if (steep && y == surfaceY) {
            // Restricted minerals only via coherent patches (exposedSurfaceRock).
            return exposedSurfaceRock;
        }
        if (steep && y >= surfaceY - 4) {
            return steepSubsurfaceState(y, surfaceY, surfaceRock, exposedSurfaceRock);
        }
        if (y == surfaceY) {
            // Rare coherent mineral patches may break the grass cover; otherwise grass.
            if (!exposedSurfaceRock.is(Blocks.GRASS_BLOCK) && isRestrictedSurfaceOre(surfaceRock)) {
                return exposedSurfaceRock;
            }
            return Blocks.GRASS_BLOCK.defaultBlockState();
        }
        if (y >= surfaceY - 3) {
            return Blocks.DIRT.defaultBlockState();
        }
        int rockDepth = isRestrictedSurfaceOre(surfaceRock) ? MINERAL_DEPOSIT_SURFACE_DEPTH : 12;
        if (y >= surfaceY - rockDepth) {
            return surfaceRock;
        }
        return y < 0 ? Blocks.DEEPSLATE.defaultBlockState() : Blocks.STONE.defaultBlockState();
    }

    /**
     * Resolve the shallow subsurface transition on steep terrain.
     *
     * A grass result from exposedSurfaceRock means the geology was kept off the
     * top block at this position. Below a thin soil the slope still shows the
     * column's own rock: steep ground is where real bedrock is exposed, and a
     * plain-stone band here turned chalk and limestone cliffs grey.
     */
    static BlockState steepSubsurfaceState(int y, int surfaceY, BlockState surfaceRock, BlockState exposedSurfaceRock) {
        if (!isGreen(exposedSurfaceRock)) {
            return exposedSurfaceRock;
        }
        if (steepSubsurfaceMaterial(y, surfaceY) == SteepSubsurfaceMaterial.DIRT) {
            return Blocks.DIRT.defaultBlockState();
        }
        return deepRockState(y, Integer.MIN_VALUE, surfaceRock);
    }

    /**
     * Pure material decision for the shallow fallback beneath rejected steep geology.
     * Kept independent of Minecraft registries so it can be tested in plain JUnit.
     */
    static SteepSubsurfaceMaterial steepSubsurfaceMaterial(int y, int surfaceY) {
        return y >= surfaceY - 3 ? SteepSubsurfaceMaterial.DIRT : SteepSubsurfaceMaterial.ROCK;
    }

    enum SteepSubsurfaceMaterial {
        DIRT,
        ROCK
    }

    static BlockState coverState(RockCover.Cover cover, BlockState surfaceRock) {
        return switch (cover) {
            case ROCK -> surfaceRock;
            case TURF -> Blocks.MOSS_BLOCK.defaultBlockState();
            case GRASS -> Blocks.GRASS_BLOCK.defaultBlockState();
        };
    }

    private static boolean isGreen(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.MOSS_BLOCK);
    }

    static BlockState exposedSurfaceRock(int worldX, int worldZ, BlockState surfaceRock) {
        if (!isRestrictedSurfaceOre(surfaceRock) || allowRareExposedSurfaceOre(worldX, worldZ, surfaceRock)) {
            return surfaceRock;
        }
        return Blocks.GRASS_BLOCK.defaultBlockState();
    }

    private static boolean isRestrictedSurfaceOre(BlockState state) {
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        return switch (id) {
            case "minecraft:andesite",
                 "minecraft:diorite",
                 "minecraft:granite",
                 "create:ochrum",
                 "minecraft:calcite",
                 "create:scoria",
                 "minecraft:tuff",
                 "create:crimsite",
                 "create:limestone",
                 "create:asurine",
                 "create:veridium",
                 "minecraft:smooth_basalt" -> true;
            default -> false;
        };
    }

    /**
     * Spatially coherent exposure patches for restricted surface minerals.
     * Uses smooth value noise so exposures form small regions rather than
     * isolated single-column speckles. Threshold keeps coverage near ~5%.
     */
    private static boolean allowRareExposedSurfaceOre(int worldX, int worldZ, BlockState state) {
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        return SurfaceExposureNoise.allowExposure(worldX, worldZ, id.hashCode());
    }


    private static void setBlock(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        int localX,
        int y,
        int localZ,
        BlockState state
    ) {
        setBlock(chunk, cursor, null, null, localX, y, localZ, state);
    }

    private static void setBlock(
        ChunkAccess chunk,
        BlockPos.MutableBlockPos cursor,
        LevelChunkSection[] sectionCache,
        SectionWriteCursor sectionCursor,
        int localX,
        int y,
        int localZ,
        BlockState state
    ) {
        if (FAST_SECTION_WRITES && !chunk.isOutsideBuildHeight(y)) {
            int sectionIndex = chunk.getSectionIndex(y);
            LevelChunkSection section;
            if (sectionCursor != null) {
                section = sectionCursor.sectionFor(chunk, sectionCache, sectionIndex);
            } else if (sectionCache != null) {
                section = sectionCache[sectionIndex];
                if (section == null) {
                    section = chunk.getSection(sectionIndex);
                    sectionCache[sectionIndex] = section;
                }
            } else {
                section = chunk.getSection(sectionIndex);
            }
            section.setBlockState(localX, y & 15, localZ, state, false);
            return;
        }
        chunk.setBlockState(cursor.set(localX, y, localZ), state, false);
    }

    /** Reuses the current LevelChunkSection across consecutive Y writes in a column. */
    private static final class SectionWriteCursor {
        private int sectionIndex = Integer.MIN_VALUE;
        private LevelChunkSection section;

        LevelChunkSection sectionFor(ChunkAccess chunk, LevelChunkSection[] sectionCache, int index) {
            if (index == sectionIndex && section != null) {
                return section;
            }
            sectionIndex = index;
            if (sectionCache != null) {
                section = sectionCache[index];
                if (section == null) {
                    section = chunk.getSection(index);
                    sectionCache[index] = section;
                }
            } else {
                section = chunk.getSection(index);
            }
            return section;
        }
    }

    private static void logTiming(String label, ChunkAccess chunk, long startNanos) {
        if (DEBUG_GEN_TIMINGS && DEBUG_FULL_TIMING_SPAM) {
            UkGeoMod.LOGGER.info("UKGeo timing chunk {} {}={}ms", chunk.getPos(), label, nanosToMillis(System.nanoTime() - startNanos));
        }
    }

    private static double nanosToMillis(long nanos) {
        return nanos / 1_000_000.0;
    }

    record ColumnPlan(
        int originalSurfaceY,
        int terrainTop,
        int columnTop,
        boolean steep,
        int beachSandDepth,
        UkGeoChunkGenerator.RiverShape river,
        int vegetationClass,
        BlockState surfaceRock,
        BlockState exposedSurfaceRock,
        boolean hasHeightData
    ) {
        boolean coastalBeach() {
            return beachSandDepth > 0;
        }
    }

    record OrePlacement(int localX, int y, int localZ, BlockState state) {
    }

    /**
     * @param rockFloorY per column, the lowest ground within {@link #ROCK_FLOOR_RADIUS} blocks: how far
     *     down this column's side is open to the air (a cliff face), or null to use only the shallow layer.
     * @param riverBankDepths per column, how many blocks from the top down are a river's bank, or null if none are
     */
    record Plan(
        ColumnPlan[] columns, OrePlacement[] orePlacements, int seaLevelY, int[] caveCornerSurfaceY, int[] rockFloorY, int[] turfFloorY,
        int[] riverBankDepths
    ) {
        Plan(ColumnPlan[] columns, OrePlacement[] orePlacements, int seaLevelY) {
            this(columns, orePlacements, seaLevelY, null, null, null, null);
        }

        Plan(ColumnPlan[] columns, OrePlacement[] orePlacements, int seaLevelY, int[] caveCornerSurfaceY) {
            this(columns, orePlacements, seaLevelY, caveCornerSurfaceY, null, null, null);
        }
    }

    private record WaterProtection(boolean hasWater, int waterSurfaceY, int floorY) {
        static WaterProtection none() {
            return new WaterProtection(false, Integer.MIN_VALUE, Integer.MIN_VALUE);
        }
    }

    enum CaveState {
        SOLID,
        AIR,
        LAVA
    }

    enum CaveMode {
        DELEGATE,
        SOLID
    }

    record CaveMask(
        boolean usesDelegate,
        int delegateMinY,
        int delegateMaxY
    ) {
        static CaveMask none() {
            return new CaveMask(false, 0, -1);
        }

        boolean canSampleDelegate(int y) {
            return usesDelegate && y >= delegateMinY && y <= delegateMaxY;
        }

        CaveMode mode(int y) {
            return canSampleDelegate(y) ? CaveMode.DELEGATE : CaveMode.SOLID;
        }

        boolean mayCarveAtY(int y, int vanillaTop) {
            return usesDelegate && y <= vanillaTop && canSampleDelegate(y);
        }
    }

}
