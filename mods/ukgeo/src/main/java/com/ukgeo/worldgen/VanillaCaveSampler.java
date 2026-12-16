package com.ukgeo.worldgen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.NoiseData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouterData;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

/**
 * Fast, deterministic evaluator of the actual Minecraft 1.21.1 Overworld Caves & Cliffs
 * density-function graph composed onto UKGeo's authoritative heightmap terrain.
 *
 * <p>Architecture:
 * <ul>
 *   <li>Uses the registry-backed {@link NoiseGeneratorSettings#noiseRouter()} {@code finalDensity}
 *       graph (cheese caverns, cave_layer, spaghetti 2D + thickness modulator + elevation,
 *       spaghetti 3D + roughness, cave entrances, cave pillars, and noodle ridges/thickness/toggle).</li>
 *   <li>Replaces only {@code minecraft:overworld/sloped_cheese} (vanilla's 3D terrain surface shape)
 *       with {@link UkTerrainContextFunction} driven by UKGeo's world-coordinate-invariant terrain
 *       surface height, and neutralises {@code slideOverworld}'s sky-ceiling gradient above Y=240
 *       so tall UKGeo mountain peaks up to Y=319 are never scalped while preserving bit-for-bit
 *       0.0-ULP agreement with vanilla {@code NoiseChunk} underground (depth &ge; 17, Y &le; 240).</li>
 *   <li>Derives cell width, cell height, and vertical cave bounds directly from the active
 *       {@link NoiseSettings} (standard Overworld: 4x8x4 cells across Y=-64..319; never extrapolates
 *       outside the configured noise vertical range).</li>
 *   <li>Uses stateless indexed {@code CacheOnce}, {@code Cache2D}, and {@code Interpolated} AST
 *       nodes backed by {@link ThreadLocal} {@link ChunkCaveScratch} buffers for zero cross-thread
 *       sharing and zero per-chunk heap allocation once warmed up.</li>
 * </ul>
 */
final class VanillaCaveSampler {
    /** Minimum positive terrain density at/above UKGeo surface so non-entrance cells never scalp terrain. */
    static final double MIN_TERRAIN_SOLID_DENSITY = 0.125;
    /** Matches vanilla Overworld sloped_cheese vertical gradient (~9/64 = 0.140625 density per block of depth). */
    static final double TERRAIN_DENSITY_PER_BLOCK = 18.0 / 128.0;
    /** Deep-underground sentinel (>= 2.34375) where clamp(1.5 - 0.64 * d, 0, 0.5) == 0.0 identically. */
    static final double DEEP_TERRAIN_DENSITY = 64.0;

    static final ResourceKey<DensityFunction> KEY_SLOPED_CHEESE = createDfKey("overworld/sloped_cheese");
    static final ResourceKey<DensityFunction> KEY_ENTRANCES = createDfKey("overworld/caves/entrances");
    static final ResourceKey<DensityFunction> KEY_SPAGHETTI_ROUGHNESS = createDfKey("overworld/caves/spaghetti_roughness_function");
    static final ResourceKey<DensityFunction> KEY_SPAGHETTI_2D_THICKNESS = createDfKey("overworld/caves/spaghetti_2d_thickness_modulator");
    static final ResourceKey<DensityFunction> KEY_SPAGHETTI_2D = createDfKey("overworld/caves/spaghetti_2d");
    static final ResourceKey<DensityFunction> KEY_PILLARS = createDfKey("overworld/caves/pillars");
    static final ResourceKey<DensityFunction> KEY_NOODLE = createDfKey("overworld/caves/noodle");

    private static final DensityFunction TOP_SLIDE_OVERWORLD = DensityFunctions.yClampedGradient(240, 256, 1.0, 0.0);
    private static final DensityFunction TOP_SLIDE_AMPLIFIED = DensityFunctions.yClampedGradient(304, 320, 1.0, 0.0);

    private static final ThreadLocal<ChunkCaveScratch> THREAD_SCRATCH = ThreadLocal.withInitial(ChunkCaveScratch::new);
    private static final ConcurrentHashMap<RouterCacheKey, SeedBoundCaveRouter> ROUTER_CACHE = new ConcurrentHashMap<>();

    private VanillaCaveSampler() {
    }

    private static ResourceKey<DensityFunction> createDfKey(String path) {
        return ResourceKey.create(Registries.DENSITY_FUNCTION, ResourceLocation.withDefaultNamespace(path));
    }

    static double computeUkTerrainDensity(int cornerSurfaceY, int blockY) {
        return Math.max(MIN_TERRAIN_SOLID_DENSITY, (cornerSurfaceY - blockY) * TERRAIN_DENSITY_PER_BLOCK);
    }

    static ChunkCaveScratch threadScratch() {
        return THREAD_SCRATCH.get();
    }

    static SeedBoundCaveRouter getOrCompileRouter(NoiseGeneratorSettings settings, long seed, RandomState liveRandomState) {
        NoiseGeneratorSettings effectiveSettings = settings != null ? settings : BuiltInWorldgenLookup.overworldSettings();
        // liveRandomState is deliberately unused: servers build it from NoiseGeneratorSettings.dummy() for non-noise
        // generators, so its all-zero router would silently disable aquifer barrier/floodedness/spread noise.
        RouterCacheKey seedKey = new RouterCacheKey(effectiveSettings, seed, null);
        SeedBoundCaveRouter existing = ROUTER_CACHE.get(seedKey);
        if (existing != null) {
            return existing;
        }
        if (ROUTER_CACHE.size() > 32) {
            ROUTER_CACHE.clear();
        }
        return ROUTER_CACHE.computeIfAbsent(seedKey, k -> compileSeedBoundRouter(effectiveSettings, seed));
    }

    private static SeedBoundCaveRouter compileSeedBoundRouter(NoiseGeneratorSettings settings, long seed) {
        SeedBoundCaveRouter router = compileRouter(settings, RandomState.create(settings, BuiltInWorldgenLookup.noises(), seed));
        NoiseGeneratorSettings canonical = BuiltInWorldgenLookup.overworldSettings();
        if (!router.slopedCheeseReplaced && settings != canonical) {
            // Datapack-registry settings hold noise Holder.References that never equal the built-in lookup's, so the
            // structural sloped_cheese match fails and caves would carve against vanilla terrain height.
            router = compileRouter(canonical, RandomState.create(canonical, BuiltInWorldgenLookup.noises(), seed));
        }
        return router;
    }

    private static SeedBoundCaveRouter compileRouter(NoiseGeneratorSettings settings, RandomState randomState) {
        HolderGetter<DensityFunction> dfRegistry = BuiltInWorldgenLookup.densityFunctions();
        HolderGetter<NormalNoise.NoiseParameters> noiseRegistry = BuiltInWorldgenLookup.noises();

        DensityFunction refSlopedCheese = unwrapHolders(dfRegistry.getOrThrow(KEY_SLOPED_CHEESE).value());
        DensityFunction refEntrances = unwrapHolders(dfRegistry.getOrThrow(KEY_ENTRANCES).value());
        DensityFunction refSpaghettiRoughness = unwrapHolders(dfRegistry.getOrThrow(KEY_SPAGHETTI_ROUGHNESS).value());
        DensityFunction refSpaghetti2dThickness = unwrapHolders(dfRegistry.getOrThrow(KEY_SPAGHETTI_2D_THICKNESS).value());
        DensityFunction refSpaghetti2d = unwrapHolders(dfRegistry.getOrThrow(KEY_SPAGHETTI_2D).value());
        DensityFunction refPillars = unwrapHolders(dfRegistry.getOrThrow(KEY_PILLARS).value());
        DensityFunction refNoodle = unwrapHolders(dfRegistry.getOrThrow(KEY_NOODLE).value());

        DensityFunction refPillarRareness2d = DensityFunctions.noise(noiseRegistry.getOrThrow(Noises.PILLAR_RARENESS), 1.0, 0.0);
        DensityFunction refPillarThickness2d = DensityFunctions.noise(noiseRegistry.getOrThrow(Noises.PILLAR_THICKNESS), 1.0, 0.0);
        DensityFunction refSpaghetti2dElevation = DensityFunctions.noise(noiseRegistry.getOrThrow(Noises.SPAGHETTI_2D_ELEVATION), 1.0, 0.0);

        Set<ResourceKey<DensityFunction>> matchedFunctions = new LinkedHashSet<>();
        boolean[] flags = new boolean[3]; // [0]=slopedCheeseReplaced, [1]=topSlideNeutralised, [2]=noodleMatched

        DensityFunction unwrappedFinal = unwrapHoldersWithCaveMemo(settings.noiseRouter().finalDensity());

        // Verify exact presence of vanilla registry cave subgraphs before unwrapping HolderHolders
        // (note: Clamp.mapAll / Mapped.mapAll do not invoke visitor.apply on themselves, so inspecting
        // unwrapped HolderHolder targets captures root Clamp/Mapped functions like spaghetti_2d).
        settings.noiseRouter().finalDensity().mapAll(fn -> {
            DensityFunction candidate = fn instanceof DensityFunctions.HolderHolder hh ? hh.function().value() : fn;
            if (candidate.equals(refSlopedCheese)) {
                matchedFunctions.add(KEY_SLOPED_CHEESE);
            } else if (candidate.equals(refEntrances)) {
                matchedFunctions.add(KEY_ENTRANCES);
            } else if (candidate.equals(refSpaghettiRoughness)) {
                matchedFunctions.add(KEY_SPAGHETTI_ROUGHNESS);
            } else if (candidate.equals(refSpaghetti2dThickness)) {
                matchedFunctions.add(KEY_SPAGHETTI_2D_THICKNESS);
            } else if (candidate.equals(refSpaghetti2d)) {
                matchedFunctions.add(KEY_SPAGHETTI_2D);
            } else if (candidate.equals(refPillars)) {
                matchedFunctions.add(KEY_PILLARS);
            } else if (candidate.equals(refNoodle)) {
                matchedFunctions.add(KEY_NOODLE);
                flags[2] = true;
            }
            return candidate;
        });

        // Pass 1: Structural composition on pure unwrapped AST before noise seeding.
        Map<DensityFunction, DensityFunction> pass1Memo = new HashMap<>();
        DensityFunction composed = unwrappedFinal.mapAll(new DensityFunction.Visitor() {
            @Override
            public DensityFunction apply(DensityFunction fn) {
                return pass1Memo.computeIfAbsent(fn, this::transform);
            }

            private DensityFunction transform(DensityFunction fn) {
                if (fn.equals(refSlopedCheese)) {
                    flags[0] = true;
                    return UkTerrainContextFunction.INSTANCE;
                }
                if (fn.equals(TOP_SLIDE_OVERWORLD) || fn.equals(TOP_SLIDE_AMPLIFIED)) {
                    flags[1] = true;
                    return DensityFunctions.constant(1.0);
                }
                if (fn.equals(refPillarRareness2d) || fn.equals(refPillarThickness2d) || fn.equals(refSpaghetti2dElevation)) {
                    return DensityFunctions.cache2d(fn);
                }
                return fn;
            }
        });

        // Pass 2: Seed noise instances via RandomState and compile CacheOnce / Cache2D / Interpolated slots.
        Set<ResourceKey<NormalNoise.NoiseParameters>> boundNoises = new LinkedHashSet<>();
        List<DensityFunction> cacheOnceFunctions = new ArrayList<>();
        List<DensityFunction> cache2dFunctions = new ArrayList<>();
        List<DensityFunction> interpolatedFunctions = new ArrayList<>();
        Map<DensityFunction, DensityFunction> pass2Memo = new HashMap<>();

        DensityFunction compiledFinal = composed.mapAll(new DensityFunction.Visitor() {
            @Override
            public DensityFunction.NoiseHolder visitNoise(DensityFunction.NoiseHolder noiseHolder) {
                Holder<NormalNoise.NoiseParameters> holder = noiseHolder.noiseData();
                ResourceKey<NormalNoise.NoiseParameters> key = holder.unwrapKey().orElse(null);
                if (key != null) {
                    boundNoises.add(key);
                    NormalNoise seeded = randomState.getOrCreateNoise(key);
                    return new DensityFunction.NoiseHolder(holder, seeded);
                }
                return noiseHolder;
            }

            @Override
            public DensityFunction apply(DensityFunction fn) {
                return pass2Memo.computeIfAbsent(fn, this::wrapNode);
            }

            private DensityFunction wrapNode(DensityFunction fn) {
                if (fn instanceof DensityFunctions.MarkerOrMarked marker) {
                    DensityFunction inner = marker.wrapped();
                    if (DensityFunctions.cacheOnce(inner).equals(marker)) {
                        int slot = cacheOnceFunctions.size();
                        cacheOnceFunctions.add(inner);
                        return new IndexedCacheOnceNode(slot, inner);
                    }
                    if (DensityFunctions.cache2d(inner).equals(marker)) {
                        int slot = cache2dFunctions.size();
                        cache2dFunctions.add(inner);
                        return new IndexedCache2DNode(slot, inner);
                    }
                    if (DensityFunctions.interpolated(inner).equals(marker)) {
                        int slot = interpolatedFunctions.size();
                        interpolatedFunctions.add(inner);
                        return new IndexedInterpolatedNode(slot, inner);
                    }
                    return inner;
                }
                return fn;
            }
        });

        NoiseSettings ns = settings.noiseSettings();
        int cellWidth = ns.getCellWidth();
        int cellHeight = ns.getCellHeight();
        int minCaveY = ns.minY();
        int maxCaveY = ns.minY() + ns.height() - 1;
        boolean standardOverworld5Slot = flags[0] && flags[2] && interpolatedFunctions.size() == 5;
        DensityFunction[] interpArr = interpolatedFunctions.toArray(DensityFunction[]::new);
        StandardOverworldFastKernel fastKernel = null;
        if (standardOverworld5Slot && flags[1]) {
            fastKernel = StandardOverworldFastKernel.tryBuildAndVerify(
                randomState, interpArr, cacheOnceFunctions.size(), cache2dFunctions.size()
            );
        }

        return new SeedBoundCaveRouter(
            settings,
            randomState,
            compiledFinal,
            interpArr,
            cacheOnceFunctions.size(),
            cache2dFunctions.size(),
            cellWidth,
            cellHeight,
            minCaveY,
            maxCaveY,
            standardOverworld5Slot,
            fastKernel,
            Collections.unmodifiableSet(matchedFunctions),
            Collections.unmodifiableSet(boundNoises),
            flags[0],
            flags[1]
        );
    }

    private static DensityFunction unwrapHolders(DensityFunction root) {
        Map<DensityFunction, DensityFunction> memo = new HashMap<>();
        return root.mapAll(fn -> memo.computeIfAbsent(fn, d -> {
            if (d instanceof DensityFunctions.HolderHolder hh) {
                return hh.function().value();
            }
            return d;
        }));
    }

    private static DensityFunction unwrapHoldersWithCaveMemo(DensityFunction root) {
        Map<DensityFunction, DensityFunction> memo = new HashMap<>();
        return root.mapAll(fn -> memo.computeIfAbsent(fn, d -> {
            if (d instanceof DensityFunctions.HolderHolder hh) {
                ResourceKey<DensityFunction> key = hh.function().unwrapKey().orElse(null);
                DensityFunction val = hh.function().value();
                if (KEY_SPAGHETTI_2D.equals(key)
                    || KEY_ENTRANCES.equals(key)
                    || KEY_SPAGHETTI_ROUGHNESS.equals(key)
                    || KEY_SPAGHETTI_2D_THICKNESS.equals(key)
                    || KEY_PILLARS.equals(key)) {
                    return DensityFunctions.cacheOnce(val);
                }
                return val;
            }
            return d;
        }));
    }

    /**
     * Populates the grid corners in {@code scratch} for chunk {@code (chunkMinX, chunkMinZ)} across
     * cell Y indices {@code [minCellY .. maxCellYInclusive]} (grid Y indices {@code 0 .. activeCellCountY}).
     *
     * @return number of grid corner nodes sampled
     */
    static int sampleChunkCornerGrid(
        SeedBoundCaveRouter router,
        ChunkCaveScratch scratch,
        int chunkMinX,
        int chunkMinZ,
        int minCellY,
        int activeCellCountY,
        int[] cornerSurfaceY,
        int gridCountX,
        int gridCountZ
    ) {
        return sampleChunkCornerGrid(
            router, scratch, chunkMinX, chunkMinZ, minCellY, activeCellCountY, cornerSurfaceY, null, gridCountX, gridCountZ
        );
    }

    static int sampleChunkCornerGrid(
        SeedBoundCaveRouter router,
        ChunkCaveScratch scratch,
        int chunkMinX,
        int chunkMinZ,
        int minCellY,
        int activeCellCountY,
        int[] cornerSurfaceY,
        int[] cornerMaxGridY,
        int gridCountX,
        int gridCountZ
    ) {
        int cellWidth = router.cellWidth;
        int cellHeight = router.cellHeight;
        int activeGridCountY = activeCellCountY + 1;
        int numSlots = router.interpolatedFunctions.length;
        DensityFunction[] slotFns = router.interpolatedFunctions;

        scratch.prepareForChunk(
            router.cacheOnceSlotCount,
            router.cache2dSlotCount,
            numSlots,
            gridCountX,
            gridCountZ,
            activeGridCountY
        );

        double[] grid = scratch.cornerGrid;
        int sampledNodes = 0;

        if (!router.standardOverworld5Slot) {
            for (int gx = 0; gx < gridCountX; gx++) {
                int wx = chunkMinX + gx * cellWidth;
                for (int gz = 0; gz < gridCountZ; gz++) {
                    int wz = chunkMinZ + gz * cellWidth;
                    int surfaceY = cornerSurfaceY[gz * gridCountX + gx];
                    int maxGy = cornerMaxGridY != null ? cornerMaxGridY[gz * gridCountX + gx] : (activeGridCountY - 1);
                    if (maxGy < 0) {
                        continue;
                    }
                    scratch.beginColumn(wx, wz);
                    int colBase = ((gx * gridCountZ) + gz) * activeGridCountY * numSlots;
                    for (int gyLocal = 0; gyLocal <= maxGy; gyLocal++) {
                        int wy = (minCellY + gyLocal) * cellHeight;
                        double terrainDensity = surfaceY == Integer.MAX_VALUE
                            ? DEEP_TERRAIN_DENSITY
                            : computeUkTerrainDensity(surfaceY, wy);
                        scratch.beginCornerSample(wx, wy, wz, terrainDensity);
                        int base = colBase + gyLocal * numSlots;
                        for (int s = 0; s < numSlots; s++) {
                            grid[base + s] = slotFns[s].compute(scratch);
                        }
                        sampledNodes++;
                    }
                }
            }
            return sampledNodes;
        }

        // Standard Overworld 5-slot fast path:
        // Phase A: evaluate Slot 0 (mainCave) and Slot 1 (noodleToggle) up to each corner's active maxGridY.
        StandardOverworldFastKernel fastKernel = router.fastKernel;
        DensityFunction mainFn = slotFns[0];
        DensityFunction toggleFn = slotFns[1];
        DensityFunction thickFn = slotFns[2];
        DensityFunction ridgeAFn = slotFns[3];
        DensityFunction ridgeBFn = slotFns[4];

        if (fastKernel != null) {
            sampledNodes = fastKernel.samplePhaseAColumns(
                grid, gridCountX, gridCountZ, activeGridCountY, minCellY, cellWidth, cellHeight,
                chunkMinX, chunkMinZ, cornerSurfaceY, cornerMaxGridY
            );
        } else {
            for (int gx = 0; gx < gridCountX; gx++) {
                int wx = chunkMinX + gx * cellWidth;
                for (int gz = 0; gz < gridCountZ; gz++) {
                    int maxGy = cornerMaxGridY != null ? cornerMaxGridY[gz * gridCountX + gx] : (activeGridCountY - 1);
                    if (maxGy < 0) {
                        continue;
                    }
                    int wz = chunkMinZ + gz * cellWidth;
                    int surfaceY = cornerSurfaceY[gz * gridCountX + gx];
                    scratch.beginColumn(wx, wz);

                    int colBase = ((gx * gridCountZ) + gz) * activeGridCountY * 5;
                    for (int gyLocal = 0; gyLocal <= maxGy; gyLocal++) {
                        int wy = (minCellY + gyLocal) * cellHeight;
                        double terrainDensity = surfaceY == Integer.MAX_VALUE
                            ? DEEP_TERRAIN_DENSITY
                            : computeUkTerrainDensity(surfaceY, wy);
                        scratch.beginCornerSample(wx, wy, wz, terrainDensity);

                        int base = colBase + gyLocal * 5;
                        grid[base] = mainFn.compute(scratch);
                        grid[base + 1] = toggleFn.compute(scratch);
                        sampledNodes++;
                    }
                }
            }
        }

        // Phase B: mark ONLY corners belonging to at least one cell where noodleToggle can reach >= 0.0
        int totalCorners = gridCountX * gridCountZ * activeGridCountY;
        if (scratch.cornerNeedsNoodleDetail.length < totalCorners) {
            scratch.cornerNeedsNoodleDetail = new boolean[totalCorners];
        }
        boolean[] needsDetail = scratch.cornerNeedsNoodleDetail;
        java.util.Arrays.fill(needsDetail, 0, totalCorners, false);

        int cellCountX = gridCountX - 1;
        int cellCountZ = gridCountZ - 1;
        int colCornerStride = activeGridCountY;
        int gxCornerStride = gridCountZ * colCornerStride;
        int colSlotStride = activeGridCountY * 5;
        int gxSlotStride = gridCountZ * colSlotStride;
        boolean anyNoodleCell = false;

        for (int cx = 0; cx < cellCountX; cx++) {
            for (int cz = 0; cz < cellCountZ; cz++) {
                int maxCorner00 = cornerMaxGridY != null ? cornerMaxGridY[cz * gridCountX + cx] : (activeGridCountY - 1);
                int maxCorner10 = cornerMaxGridY != null ? cornerMaxGridY[cz * gridCountX + (cx + 1)] : (activeGridCountY - 1);
                int maxCorner01 = cornerMaxGridY != null ? cornerMaxGridY[(cz + 1) * gridCountX + cx] : (activeGridCountY - 1);
                int maxCorner11 = cornerMaxGridY != null ? cornerMaxGridY[(cz + 1) * gridCountX + (cx + 1)] : (activeGridCountY - 1);
                int cellMaxGy = Math.min(Math.min(maxCorner00, maxCorner10), Math.min(maxCorner01, maxCorner11)) - 1;
                if (cellMaxGy < 0) {
                    continue;
                }

                int s00 = cx * gxSlotStride + cz * colSlotStride;
                int s01 = cx * gxSlotStride + (cz + 1) * colSlotStride;
                int s10 = (cx + 1) * gxSlotStride + cz * colSlotStride;
                int s11 = (cx + 1) * gxSlotStride + (cz + 1) * colSlotStride;

                int n00 = cx * gxCornerStride + cz * colCornerStride;
                int n01 = cx * gxCornerStride + (cz + 1) * colCornerStride;
                int n10 = (cx + 1) * gxCornerStride + cz * colCornerStride;
                int n11 = (cx + 1) * gxCornerStride + (cz + 1) * colCornerStride;

                for (int cy = 0; cy <= cellMaxGy; cy++) {
                    int y0 = cy * 5 + 1;
                    int y1 = (cy + 1) * 5 + 1;
                    double t000 = grid[s00 + y0], t100 = grid[s00 + y1];
                    double t001 = grid[s01 + y0], t101 = grid[s01 + y1];
                    double t010 = grid[s10 + y0], t110 = grid[s10 + y1];
                    double t011 = grid[s11 + y0], t111 = grid[s11 + y1];
                    double maxT = max8(t000, t100, t001, t101, t010, t110, t011, t111);
                    double minT = min8(t000, t100, t001, t101, t010, t110, t011, t111);
                    if (!(maxT < 0.0 && minT >= -1000000.0)) {
                        anyNoodleCell = true;
                        needsDetail[n00 + cy] = true;
                        needsDetail[n00 + cy + 1] = true;
                        needsDetail[n01 + cy] = true;
                        needsDetail[n01 + cy + 1] = true;
                        needsDetail[n10 + cy] = true;
                        needsDetail[n10 + cy + 1] = true;
                        needsDetail[n11 + cy] = true;
                        needsDetail[n11 + cy + 1] = true;
                    }
                }
            }
        }

        if (anyNoodleCell) {
            if (fastKernel != null) {
                fastKernel.samplePhaseCNoodleDetails(
                    grid, needsDetail, gridCountX, gridCountZ, activeGridCountY,
                    minCellY, cellWidth, cellHeight, chunkMinX, chunkMinZ, cornerMaxGridY
                );
            } else {
                for (int gx = 0; gx < gridCountX; gx++) {
                    int wx = chunkMinX + gx * cellWidth;
                    for (int gz = 0; gz < gridCountZ; gz++) {
                        int maxGy = cornerMaxGridY != null ? cornerMaxGridY[gz * gridCountX + gx] : (activeGridCountY - 1);
                        if (maxGy < 0) {
                            continue;
                        }
                        int wz = chunkMinZ + gz * cellWidth;
                        int nCol = ((gx * gridCountZ) + gz) * activeGridCountY;
                        int sCol = nCol * 5;
                        for (int gyLocal = 0; gyLocal <= maxGy; gyLocal++) {
                            if (!needsDetail[nCol + gyLocal]) {
                                continue;
                            }
                            int wy = (minCellY + gyLocal) * cellHeight;
                            scratch.blockX = wx;
                            scratch.blockY = wy;
                            scratch.blockZ = wz;
                            int base = sCol + gyLocal * 5;
                            grid[base + 2] = thickFn.compute(scratch);
                            grid[base + 3] = ridgeAFn.compute(scratch);
                            grid[base + 4] = ridgeBFn.compute(scratch);
                        }
                    }
                }
            }
        }

        return sampledNodes;
    }

    /**
     * Standalone sampling pass (no chunk block writes) used for isolated density-sampling benchmarks
     * and correctness oracle comparisons against {@code NoiseChunk}.
     */
    static SamplingSummary sampleChunkMaskOnly(
        SeedBoundCaveRouter router,
        int chunkMinX,
        int chunkMinZ,
        int[] cornerSurfaceY,
        int[] columnMaxCarveY
    ) {
        int cellWidth = router.cellWidth;
        int cellHeight = router.cellHeight;
        int cellCountX = 16 / cellWidth;
        int cellCountZ = 16 / cellWidth;
        int gridCountX = cellCountX + 1;
        int gridCountZ = cellCountZ + 1;

        int maxColumnY = router.minCaveY - 1;
        for (int i = 0; i < 256; i++) {
            int y = columnMaxCarveY[i];
            if (y > maxColumnY) {
                maxColumnY = y;
            }
        }
        int clampedMaxY = Math.min(router.maxCaveY, maxColumnY);
        if (clampedMaxY < router.minCaveY) {
            return new SamplingSummary(0, 0, 0, 0, 0);
        }

        int minCellY = Math.floorDiv(router.minCaveY, cellHeight);
        int maxCellY = Math.floorDiv(clampedMaxY, cellHeight);
        int activeCellCountY = maxCellY - minCellY + 1;
        int activeGridCountY = activeCellCountY + 1;

        ChunkCaveScratch scratch = threadScratch();
        int gridNodes = sampleChunkCornerGrid(
            router,
            scratch,
            chunkMinX,
            chunkMinZ,
            minCellY,
            activeCellCountY,
            cornerSurfaceY,
            gridCountX,
            gridCountZ
        );

        double[] grid = scratch.cornerGrid;
        int numSlots = router.interpolatedFunctions.length;
        int colStride = activeGridCountY * numSlots;
        int gxStride = gridCountZ * colStride;

        int totalCells = 0;
        int skippedSolidCells = 0;
        int interpolatedBlocks = 0;
        int carvedBlocks = 0;

        double invCellW = 1.0 / cellWidth;
        double invCellH = 1.0 / cellHeight;

        for (int cx = 0; cx < cellCountX; cx++) {
            int baseLocalX = cx * cellWidth;
            for (int cz = 0; cz < cellCountZ; cz++) {
                int baseLocalZ = cz * cellWidth;

                int cellMaxColY = router.minCaveY - 1;
                for (int dz = 0; dz < cellWidth; dz++) {
                    int rowOffset = (baseLocalZ + dz) << 4;
                    for (int dx = 0; dx < cellWidth; dx++) {
                        int cy = columnMaxCarveY[rowOffset + baseLocalX + dx];
                        if (cy > cellMaxColY) {
                            cellMaxColY = cy;
                        }
                    }
                }
                if (cellMaxColY < router.minCaveY) {
                    continue;
                }
                int cellMaxIndexY = Math.min(activeCellCountY - 1, Math.floorDiv(Math.min(router.maxCaveY, cellMaxColY), cellHeight) - minCellY);

                int c00Col = cx * gxStride + cz * colStride;
                int c01Col = cx * gxStride + (cz + 1) * colStride;
                int c10Col = (cx + 1) * gxStride + cz * colStride;
                int c11Col = (cx + 1) * gxStride + (cz + 1) * colStride;

                for (int cyLocal = 0; cyLocal <= cellMaxIndexY; cyLocal++) {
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

                    if (router.standardOverworld5Slot) {
                        double m000 = grid[i000];
                        double m100 = grid[i100];
                        double m001 = grid[i001];
                        double m101 = grid[i101];
                        double m010 = grid[i010];
                        double m110 = grid[i110];
                        double m011 = grid[i011];
                        double m111 = grid[i111];

                        boolean mainCanCarve = (m000 <= 0.0 || m100 <= 0.0 || m001 <= 0.0 || m101 <= 0.0
                            || m010 <= 0.0 || m110 <= 0.0 || m011 <= 0.0 || m111 <= 0.0);
                        boolean noodleCanCarve = canNoodleCarveCell(grid, i000, i100, i001, i101, i010, i110, i011, i111);

                        if (!mainCanCarve && !noodleCanCarve) {
                            skippedSolidCells++;
                            continue;
                        }

                        int cellBaseY = (minCellY + cyLocal) * cellHeight;
                        if (!noodleCanCarve) {
                            for (int dy = 0; dy < cellHeight; dy++) {
                                int blockY = cellBaseY + dy;
                                if (blockY > router.maxCaveY) {
                                    break;
                                }
                                double fy = dy * invCellH;
                                double mx00 = Mth.lerp(fy, m000, m100);
                                double mx10 = Mth.lerp(fy, m010, m110);
                                double mx01 = Mth.lerp(fy, m001, m101);
                                double mx11 = Mth.lerp(fy, m011, m111);

                                for (int dx = 0; dx < cellWidth; dx++) {
                                    double fx = dx * invCellW;
                                    double mz0 = Mth.lerp(fx, mx00, mx10);
                                    double mz1 = Mth.lerp(fx, mx01, mx11);
                                    int localX = baseLocalX + dx;
                                    for (int dz = 0; dz < cellWidth; dz++) {
                                        int localZ = baseLocalZ + dz;
                                        if (blockY > columnMaxCarveY[(localZ << 4) + localX]) {
                                            continue;
                                        }
                                        interpolatedBlocks++;
                                        double fz = dz * invCellW;
                                        if (Mth.lerp(fz, mz0, mz1) <= 0.0) {
                                            carvedBlocks++;
                                        }
                                    }
                                }
                            }
                        } else {
                            for (int dy = 0; dy < cellHeight; dy++) {
                                int blockY = cellBaseY + dy;
                                if (blockY > router.maxCaveY) {
                                    break;
                                }
                                double fy = dy * invCellH;
                                double mx00 = Mth.lerp(fy, m000, m100);
                                double mx10 = Mth.lerp(fy, m010, m110);
                                double mx01 = Mth.lerp(fy, m001, m101);
                                double mx11 = Mth.lerp(fy, m011, m111);

                                double tx00 = Mth.lerp(fy, grid[i000 + 1], grid[i100 + 1]);
                                double tx10 = Mth.lerp(fy, grid[i010 + 1], grid[i110 + 1]);
                                double tx01 = Mth.lerp(fy, grid[i001 + 1], grid[i101 + 1]);
                                double tx11 = Mth.lerp(fy, grid[i011 + 1], grid[i111 + 1]);

                                double thx00 = Mth.lerp(fy, grid[i000 + 2], grid[i100 + 2]);
                                double thx10 = Mth.lerp(fy, grid[i010 + 2], grid[i110 + 2]);
                                double thx01 = Mth.lerp(fy, grid[i001 + 2], grid[i101 + 2]);
                                double thx11 = Mth.lerp(fy, grid[i011 + 2], grid[i111 + 2]);

                                double rax00 = Mth.lerp(fy, grid[i000 + 3], grid[i100 + 3]);
                                double rax10 = Mth.lerp(fy, grid[i010 + 3], grid[i110 + 3]);
                                double rax01 = Mth.lerp(fy, grid[i001 + 3], grid[i101 + 3]);
                                double rax11 = Mth.lerp(fy, grid[i011 + 3], grid[i111 + 3]);

                                double rbx00 = Mth.lerp(fy, grid[i000 + 4], grid[i100 + 4]);
                                double rbx10 = Mth.lerp(fy, grid[i010 + 4], grid[i110 + 4]);
                                double rbx01 = Mth.lerp(fy, grid[i001 + 4], grid[i101 + 4]);
                                double rbx11 = Mth.lerp(fy, grid[i011 + 4], grid[i111 + 4]);

                                for (int dx = 0; dx < cellWidth; dx++) {
                                    double fx = dx * invCellW;
                                    double mz0 = Mth.lerp(fx, mx00, mx10);
                                    double mz1 = Mth.lerp(fx, mx01, mx11);
                                    double tz0 = Mth.lerp(fx, tx00, tx10);
                                    double tz1 = Mth.lerp(fx, tx01, tx11);
                                    double thz0 = Mth.lerp(fx, thx00, thx10);
                                    double thz1 = Mth.lerp(fx, thx01, thx11);
                                    double raz0 = Mth.lerp(fx, rax00, rax10);
                                    double raz1 = Mth.lerp(fx, rax01, rax11);
                                    double rbz0 = Mth.lerp(fx, rbx00, rbx10);
                                    double rbz1 = Mth.lerp(fx, rbx01, rbx11);

                                    int localX = baseLocalX + dx;
                                    for (int dz = 0; dz < cellWidth; dz++) {
                                        int localZ = baseLocalZ + dz;
                                        if (blockY > columnMaxCarveY[(localZ << 4) + localX]) {
                                            continue;
                                        }
                                        interpolatedBlocks++;
                                        double fz = dz * invCellW;
                                        double mainVal = postProcessSqueeze(Mth.lerp(fz, mz0, mz1));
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
                                        if (Math.min(mainVal, noodleVal) <= 0.0) {
                                            carvedBlocks++;
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        int cellBaseY = (minCellY + cyLocal) * cellHeight;
                        for (int dy = 0; dy < cellHeight; dy++) {
                            int blockY = cellBaseY + dy;
                            if (blockY > router.maxCaveY) {
                                break;
                            }
                            double fy = dy * invCellH;
                            for (int dx = 0; dx < cellWidth; dx++) {
                                double fx = dx * invCellW;
                                int localX = baseLocalX + dx;
                                for (int dz = 0; dz < cellWidth; dz++) {
                                    int localZ = baseLocalZ + dz;
                                    if (blockY > columnMaxCarveY[(localZ << 4) + localX]) {
                                        continue;
                                    }
                                    interpolatedBlocks++;
                                    double fz = dz * invCellW;
                                    for (int s = 0; s < numSlots; s++) {
                                        scratch.interpolatedValues[s] = trilinearYxz(
                                            fy, fx, fz,
                                            grid[i000 + s], grid[i100 + s],
                                            grid[i010 + s], grid[i110 + s],
                                            grid[i001 + s], grid[i101 + s],
                                            grid[i011 + s], grid[i111 + s]
                                        );
                                    }
                                    scratch.beginBlockEval(chunkMinX + localX, blockY, chunkMinZ + localZ);
                                    if (router.compiledFinalDensity.compute(scratch) <= 0.0) {
                                        carvedBlocks++;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        return new SamplingSummary(gridNodes, totalCells, skippedSolidCells, interpolatedBlocks, carvedBlocks);
    }

    /**
     * Exact convex-hull check for whether Overworld {@code noodle} can evaluate {@code <= 0.0}
     * anywhere inside the trilinear cell defined by the 8 corner offsets.
     */
    static boolean canNoodleCarveCell(
        double[] grid,
        int i000, int i100, int i001, int i101,
        int i010, int i110, int i011, int i111
    ) {
        // Slot 1: noodle toggle. When all 8 corners are in [-1000000, 0), every trilinear blend is in [-1000000, 0) -> constant 64.0.
        double t000 = grid[i000 + 1], t100 = grid[i100 + 1], t001 = grid[i001 + 1], t101 = grid[i101 + 1];
        double t010 = grid[i010 + 1], t110 = grid[i110 + 1], t011 = grid[i011 + 1], t111 = grid[i111 + 1];
        double maxToggle = max8(t000, t100, t001, t101, t010, t110, t011, t111);
        double minToggle = min8(t000, t100, t001, t101, t010, t110, t011, t111);
        if (maxToggle < 0.0 && minToggle >= -1000000.0) {
            return false;
        }

        // Slot 2: noodle thickness (typically in [-0.1, -0.05]).
        double minThick = min8(
            grid[i000 + 2], grid[i100 + 2], grid[i001 + 2], grid[i101 + 2],
            grid[i010 + 2], grid[i110 + 2], grid[i011 + 2], grid[i111 + 2]
        );
        // Slot 3: signed ridge A (abs is applied AFTER trilinear interpolation).
        double minAbsA = minAbsTrilinear(
            grid[i000 + 3], grid[i100 + 3], grid[i001 + 3], grid[i101 + 3],
            grid[i010 + 3], grid[i110 + 3], grid[i011 + 3], grid[i111 + 3]
        );
        // Slot 4: signed ridge B (abs is applied AFTER trilinear interpolation).
        double minAbsB = minAbsTrilinear(
            grid[i000 + 4], grid[i100 + 4], grid[i001 + 4], grid[i101 + 4],
            grid[i010 + 4], grid[i110 + 4], grid[i011 + 4], grid[i111 + 4]
        );
        return (minThick + 1.5 * Math.max(minAbsA, minAbsB)) <= 0.0;
    }

    private static double minAbsTrilinear(
        double v0, double v1, double v2, double v3,
        double v4, double v5, double v6, double v7
    ) {
        double min = min8(v0, v1, v2, v3, v4, v5, v6, v7);
        if (min > 0.0) {
            return min;
        }
        double max = max8(v0, v1, v2, v3, v4, v5, v6, v7);
        if (max < 0.0) {
            return -max;
        }
        return 0.0;
    }

    private static double min8(double a, double b, double c, double d, double e, double f, double g, double h) {
        return Math.min(Math.min(Math.min(a, b), Math.min(c, d)), Math.min(Math.min(e, f), Math.min(g, h)));
    }

    private static double max8(double a, double b, double c, double d, double e, double f, double g, double h) {
        return Math.max(Math.max(Math.max(a, b), Math.max(c, d)), Math.max(Math.max(e, f), Math.max(g, h)));
    }

    /**
     * Exact {@code NoiseChunk.NoiseInterpolator} Y -> X -> Z trilinear blend order.
     */
    /**
     * Exact {@code NoiseRouterData.postProcess} post-interpolation transform:
     * {@code mul(interpolated, 0.64).squeeze()}.
     */
    static double postProcessSqueeze(double interpolatedMain) {
        double d0 = Mth.clamp(interpolatedMain * 0.64, -1.0, 1.0);
        return d0 / 2.0 - d0 * d0 * d0 / 24.0;
    }

    static double trilinearYxz(
        double fy, double fx, double fz,
        double c000, double c100,
        double c010, double c110,
        double c001, double c101,
        double c011, double c111
    ) {
        double x00 = Mth.lerp(fy, c000, c100);
        double x10 = Mth.lerp(fy, c010, c110);
        double x01 = Mth.lerp(fy, c001, c101);
        double x11 = Mth.lerp(fy, c011, c111);
        double z0 = Mth.lerp(fx, x00, x10);
        double z1 = Mth.lerp(fx, x01, x11);
        return Mth.lerp(fz, z0, z1);
    }

    /**
     * Evaluates the exact interpolated final cave density at any single block {@code (worldX, worldY, worldZ)}
     * given the 5x5 chunk corner surface elevations (or {@code Integer.MAX_VALUE} for deep-underground oracle checks).
     * Useful for deterministic point tests, seam verification, and 0.0-ULP NoiseChunk oracle tests.
     */
    static double evaluateInterpolatedBlock(
        SeedBoundCaveRouter router,
        int worldX,
        int worldY,
        int worldZ,
        int[] chunkCornerSurfaceY
    ) {
        int chunkMinX = SectionPosFloorChunkMin(worldX);
        int chunkMinZ = SectionPosFloorChunkMin(worldZ);
        int cellWidth = router.cellWidth;
        int cellHeight = router.cellHeight;
        int cellCountX = 16 / cellWidth;
        int cellCountZ = 16 / cellWidth;
        int gridCountX = cellCountX + 1;
        int gridCountZ = cellCountZ + 1;

        int cellY = Math.floorDiv(worldY, cellHeight);
        ChunkCaveScratch scratch = threadScratch();
        sampleChunkCornerGrid(
            router,
            scratch,
            chunkMinX,
            chunkMinZ,
            cellY,
            1,
            chunkCornerSurfaceY,
            gridCountX,
            gridCountZ
        );

        int localX = worldX - chunkMinX;
        int localZ = worldZ - chunkMinZ;
        int cx = localX / cellWidth;
        int cz = localZ / cellWidth;
        int dx = localX - cx * cellWidth;
        int dz = localZ - cz * cellWidth;
        int dy = worldY - cellY * cellHeight;

        double fy = (double) dy / cellHeight;
        double fx = (double) dx / cellWidth;
        double fz = (double) dz / cellWidth;

        int numSlots = router.interpolatedFunctions.length;
        int colStride = 2 * numSlots;
        int gxStride = gridCountZ * colStride;

        int i000 = cx * gxStride + cz * colStride;
        int i100 = i000 + numSlots;
        int i001 = cx * gxStride + (cz + 1) * colStride;
        int i101 = i001 + numSlots;
        int i010 = (cx + 1) * gxStride + cz * colStride;
        int i110 = i010 + numSlots;
        int i011 = (cx + 1) * gxStride + (cz + 1) * colStride;
        int i111 = i011 + numSlots;

        double[] grid = scratch.cornerGrid;
        if (router.standardOverworld5Slot) {
            double mainVal = postProcessSqueeze(trilinearYxz(fy, fx, fz, grid[i000], grid[i100], grid[i010], grid[i110], grid[i001], grid[i101], grid[i011], grid[i111]));
            double toggle = trilinearYxz(fy, fx, fz, grid[i000 + 1], grid[i100 + 1], grid[i010 + 1], grid[i110 + 1], grid[i001 + 1], grid[i101 + 1], grid[i011 + 1], grid[i111 + 1]);
            double noodleVal;
            if (toggle >= -1000000.0 && toggle < 0.0) {
                noodleVal = 64.0;
            } else {
                double thick = trilinearYxz(fy, fx, fz, grid[i000 + 2], grid[i100 + 2], grid[i010 + 2], grid[i110 + 2], grid[i001 + 2], grid[i101 + 2], grid[i011 + 2], grid[i111 + 2]);
                double ra = Math.abs(trilinearYxz(fy, fx, fz, grid[i000 + 3], grid[i100 + 3], grid[i010 + 3], grid[i110 + 3], grid[i001 + 3], grid[i101 + 3], grid[i011 + 3], grid[i111 + 3]));
                double rb = Math.abs(trilinearYxz(fy, fx, fz, grid[i000 + 4], grid[i100 + 4], grid[i010 + 4], grid[i110 + 4], grid[i001 + 4], grid[i101 + 4], grid[i011 + 4], grid[i111 + 4]));
                noodleVal = thick + 1.5 * Math.max(ra, rb);
            }
            return Math.min(mainVal, noodleVal);
        }

        for (int s = 0; s < numSlots; s++) {
            scratch.interpolatedValues[s] = trilinearYxz(
                fy, fx, fz,
                grid[i000 + s], grid[i100 + s],
                grid[i010 + s], grid[i110 + s],
                grid[i001 + s], grid[i101 + s],
                grid[i011 + s], grid[i111 + s]
            );
        }
        scratch.beginBlockEval(worldX, worldY, worldZ);
        return router.compiledFinalDensity.compute(scratch);
    }

    private static int SectionPosFloorChunkMin(int worldCoord) {
        return Math.floorDiv(worldCoord, 16) << 4;
    }

    record SamplingSummary(
        int gridNodes,
        int totalCells,
        int skippedSolidCells,
        int interpolatedBlocks,
        int carvedBlocks
    ) {
    }

    private record RouterCacheKey(NoiseGeneratorSettings settings, long seed, RandomState liveRandomState) {
        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof RouterCacheKey other)) {
                return false;
            }
            return seed == other.seed
                && Objects.equals(settings, other.settings)
                && liveRandomState == other.liveRandomState;
        }

        @Override
        public int hashCode() {
            int h = Objects.hash(settings, seed);
            return 31 * h + System.identityHashCode(liveRandomState);
        }
    }

    static final class SeedBoundCaveRouter {
        final NoiseGeneratorSettings settings;
        final RandomState randomState;
        final DensityFunction compiledFinalDensity;
        final DensityFunction[] interpolatedFunctions;
        final int cacheOnceSlotCount;
        final int cache2dSlotCount;
        final int cellWidth;
        final int cellHeight;
        final int minCaveY;
        final int maxCaveY;
        final boolean standardOverworld5Slot;
        final StandardOverworldFastKernel fastKernel;
        final Set<ResourceKey<DensityFunction>> boundFunctionKeys;
        final Set<ResourceKey<NormalNoise.NoiseParameters>> boundNoiseKeys;
        final boolean slopedCheeseReplaced;
        final boolean topSlideNeutralised;

        SeedBoundCaveRouter(
            NoiseGeneratorSettings settings,
            RandomState randomState,
            DensityFunction compiledFinalDensity,
            DensityFunction[] interpolatedFunctions,
            int cacheOnceSlotCount,
            int cache2dSlotCount,
            int cellWidth,
            int cellHeight,
            int minCaveY,
            int maxCaveY,
            boolean standardOverworld5Slot,
            StandardOverworldFastKernel fastKernel,
            Set<ResourceKey<DensityFunction>> boundFunctionKeys,
            Set<ResourceKey<NormalNoise.NoiseParameters>> boundNoiseKeys,
            boolean slopedCheeseReplaced,
            boolean topSlideNeutralised
        ) {
            this.settings = settings;
            this.randomState = randomState;
            this.compiledFinalDensity = compiledFinalDensity;
            this.interpolatedFunctions = interpolatedFunctions;
            this.cacheOnceSlotCount = cacheOnceSlotCount;
            this.cache2dSlotCount = cache2dSlotCount;
            this.cellWidth = cellWidth;
            this.cellHeight = cellHeight;
            this.minCaveY = minCaveY;
            this.maxCaveY = maxCaveY;
            this.standardOverworld5Slot = standardOverworld5Slot;
            this.fastKernel = fastKernel;
            this.boundFunctionKeys = boundFunctionKeys;
            this.boundNoiseKeys = boundNoiseKeys;
            this.slopedCheeseReplaced = slopedCheeseReplaced;
            this.topSlideNeutralised = topSlideNeutralised;
        }
    }

    static final class ChunkCaveScratch implements DensityFunction.FunctionContext {
        int blockX;
        int blockY;
        int blockZ;
        double currentTerrainDensity;

        long sampleStamp = 1L;
        long colStamp = 1L;
        long[] cacheOnceStamps = new long[16];
        double[] cacheOnceValues = new double[16];
        long[] cache2dStamps = new long[8];
        double[] cache2dValues = new double[8];
        double[] interpolatedValues = new double[8];
        double[] cornerGrid = new double[5 * 5 * 49 * 5];
        int[] cornerSurfaceScratch = new int[25];
        int[] columnMaxCarveY = new int[256];
        int[] columnDryGuardY = new int[256];
        int[] columnOceanFloorGuardY = new int[256];
        int[] columnSurfaceTop = new int[256];
        boolean[] columnSteep = new boolean[256];

        // Bounded world-coordinate-deterministic preliminary surface & ocean-floor caches (zero per-block allocation).
        static final int WORLD_SURF_CACHE_SIZE = 4096;
        static final int WORLD_SURF_CACHE_MASK = WORLD_SURF_CACHE_SIZE - 1;
        static final int OCEAN_FLOOR_CACHE_SIZE = 1024;
        static final int OCEAN_FLOOR_CACHE_MASK = OCEAN_FLOOR_CACHE_SIZE - 1;
        long worldSurfDatasetToken = Long.MIN_VALUE;
        int worldSurfEpoch = 1;
        final long[] worldSurfKeys = new long[WORLD_SURF_CACHE_SIZE];
        final int[] worldSurfEpochs = new int[WORLD_SURF_CACHE_SIZE];
        final int[] worldSurfVals = new int[WORLD_SURF_CACHE_SIZE];
        final long[] oceanFloorKeys = new long[OCEAN_FLOOR_CACHE_SIZE];
        final int[] oceanFloorEpochs = new int[OCEAN_FLOOR_CACHE_SIZE];
        final int[] oceanFloorVals = new int[OCEAN_FLOOR_CACHE_SIZE];

        // Reusable aquifer Voronoi grid & 2D surface/erosion stamp caches (populated per chunk in VanillaCaveAquifer).
        static final int AQUIFER_SURF_SPAN_X = 160;
        static final int AQUIFER_SURF_SPAN_Z = 128;
        static final int AQUIFER_EROSION_SPAN = 80;

        long[] aquiferFluidMeta = new long[1];
        int[] aquiferCenterX = new int[1];
        int[] aquiferCenterY = new int[1];
        int[] aquiferCenterZ = new int[1];
        int[] aquiferSurfVal = new int[AQUIFER_SURF_SPAN_X * AQUIFER_SURF_SPAN_Z];
        int[] aquiferSurfStamp = new int[AQUIFER_SURF_SPAN_X * AQUIFER_SURF_SPAN_Z];
        int aquiferSurfGen;
        double[] aquiferErosionVal = new double[AQUIFER_EROSION_SPAN * AQUIFER_EROSION_SPAN];
        int[] aquiferErosionStamp = new int[AQUIFER_EROSION_SPAN * AQUIFER_EROSION_SPAN];
        int aquiferErosionGen;
        double[] aquiferDepthOffsetVal = new double[AQUIFER_EROSION_SPAN * AQUIFER_EROSION_SPAN];
        int[] aquiferDepthOffsetStamp = new int[AQUIFER_EROSION_SPAN * AQUIFER_EROSION_SPAN];
        int aquiferDepthOffsetGen;

        // Per-chunk 4-slot height tile reference cache (cleared at end of chunk so no tile array is retained).
        final int[] heightTileX = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        final int[] heightTileZ = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        final short[][] heightTileArr = new short[4][];
        int heightTileCursor;

        boolean[] cornerNeedsNoodleDetail = new boolean[5 * 5 * 50];
        int[] cornerMaxGridY = new int[25];

        int nextAquiferSurfStamp() {
            int next = ++this.aquiferSurfGen;
            if (next <= 0) {
                java.util.Arrays.fill(this.aquiferSurfStamp, 0);
                this.aquiferSurfGen = 1;
                return 1;
            }
            return next;
        }

        int nextAquiferErosionStamp() {
            int next = ++this.aquiferErosionGen;
            if (next <= 0) {
                java.util.Arrays.fill(this.aquiferErosionStamp, 0);
                this.aquiferErosionGen = 1;
                return 1;
            }
            return next;
        }

        int nextAquiferDepthOffsetStamp() {
            int next = ++this.aquiferDepthOffsetGen;
            if (next <= 0) {
                java.util.Arrays.fill(this.aquiferDepthOffsetStamp, 0);
                this.aquiferDepthOffsetGen = 1;
                return 1;
            }
            return next;
        }

        short[] findHeightTile(int tx, int tz) {
            for (int i = 0; i < 4; i++) {
                short[] arr = this.heightTileArr[i];
                if (arr != null && this.heightTileX[i] == tx && this.heightTileZ[i] == tz) {
                    return arr;
                }
            }
            return null;
        }

        void putHeightTile(int tx, int tz, short[] arr) {
            int slot = this.heightTileCursor & 3;
            this.heightTileCursor = slot + 1;
            this.heightTileX[slot] = tx;
            this.heightTileZ[slot] = tz;
            this.heightTileArr[slot] = arr;
        }

        void ensureWorldSurfToken(long datasetToken) {
            if (this.worldSurfDatasetToken != datasetToken) {
                this.worldSurfDatasetToken = datasetToken;
                int next = ++this.worldSurfEpoch;
                if (next <= 0) {
                    java.util.Arrays.fill(this.worldSurfEpochs, 0);
                    java.util.Arrays.fill(this.oceanFloorEpochs, 0);
                    this.worldSurfEpoch = 1;
                }
            }
        }

        void clearHeightTileRefs() {
            for (int i = 0; i < 4; i++) {
                this.heightTileArr[i] = null;
                this.heightTileX[i] = Integer.MIN_VALUE;
                this.heightTileZ[i] = Integer.MIN_VALUE;
            }
            this.heightTileCursor = 0;
        }

        void prepareForChunk(
            int cacheOnceSlots,
            int cache2dSlots,
            int interpolatedSlots,
            int gridCountX,
            int gridCountZ,
            int activeGridCountY
        ) {
            if (cacheOnceStamps.length < cacheOnceSlots) {
                cacheOnceStamps = new long[cacheOnceSlots];
                cacheOnceValues = new double[cacheOnceSlots];
            }
            if (cache2dStamps.length < cache2dSlots) {
                cache2dStamps = new long[cache2dSlots];
                cache2dValues = new double[cache2dSlots];
            }
            if (interpolatedValues.length < interpolatedSlots) {
                interpolatedValues = new double[interpolatedSlots];
            }
            int requiredGrid = gridCountX * gridCountZ * activeGridCountY * interpolatedSlots;
            if (cornerGrid.length < requiredGrid) {
                cornerGrid = new double[requiredGrid];
            }
        }

        void beginColumn(int wx, int wz) {
            this.blockX = wx;
            this.blockZ = wz;
            long next = ++this.colStamp;
            if (next <= 0L) {
                java.util.Arrays.fill(this.cache2dStamps, 0L);
                this.colStamp = 1L;
            }
        }

        void beginCornerSample(int wx, int wy, int wz, double terrainDensity) {
            this.blockX = wx;
            this.blockY = wy;
            this.blockZ = wz;
            this.currentTerrainDensity = terrainDensity;
            long next = ++this.sampleStamp;
            if (next <= 0L) {
                java.util.Arrays.fill(this.cacheOnceStamps, 0L);
                this.sampleStamp = 1L;
            }
        }

        void beginBlockEval(int wx, int wy, int wz) {
            this.blockX = wx;
            this.blockY = wy;
            this.blockZ = wz;
            long next = ++this.sampleStamp;
            if (next <= 0L) {
                java.util.Arrays.fill(this.cacheOnceStamps, 0L);
                this.sampleStamp = 1L;
            }
        }

        @Override
        public int blockX() {
            return blockX;
        }

        @Override
        public int blockY() {
            return blockY;
        }

        @Override
        public int blockZ() {
            return blockZ;
        }
    }

    static final class UkTerrainContextFunction implements DensityFunction.SimpleFunction {
        static final UkTerrainContextFunction INSTANCE = new UkTerrainContextFunction();
        private static final KeyDispatchDataCodec<UkTerrainContextFunction> CODEC =
            KeyDispatchDataCodec.of(com.mojang.serialization.MapCodec.unit(INSTANCE));

        @Override
        public double compute(DensityFunction.FunctionContext ctx) {
            if (ctx instanceof ChunkCaveScratch scratch) {
                return scratch.currentTerrainDensity;
            }
            return DEEP_TERRAIN_DENSITY;
        }

        @Override
        public double minValue() {
            return MIN_TERRAIN_SOLID_DENSITY;
        }

        @Override
        public double maxValue() {
            return DEEP_TERRAIN_DENSITY;
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return CODEC;
        }
    }

    private record IndexedCacheOnceNode(int slot, DensityFunction wrapped) implements DensityFunction {
        @Override
        public double compute(DensityFunction.FunctionContext ctx) {
            if (ctx instanceof ChunkCaveScratch scratch) {
                if (scratch.cacheOnceStamps[slot] == scratch.sampleStamp) {
                    return scratch.cacheOnceValues[slot];
                }
                double value = wrapped.compute(scratch);
                scratch.cacheOnceStamps[slot] = scratch.sampleStamp;
                scratch.cacheOnceValues[slot] = value;
                return value;
            }
            return wrapped.compute(ctx);
        }

        @Override
        public void fillArray(double[] array, DensityFunction.ContextProvider provider) {
            wrapped.fillArray(array, provider);
        }

        @Override
        public DensityFunction mapAll(DensityFunction.Visitor visitor) {
            return visitor.apply(new IndexedCacheOnceNode(slot, wrapped.mapAll(visitor)));
        }

        @Override
        public double minValue() {
            return wrapped.minValue();
        }

        @Override
        public double maxValue() {
            return wrapped.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return wrapped.codec();
        }
    }

    private record IndexedCache2DNode(int slot, DensityFunction wrapped) implements DensityFunction {
        @Override
        public double compute(DensityFunction.FunctionContext ctx) {
            if (ctx instanceof ChunkCaveScratch scratch) {
                if (scratch.cache2dStamps[slot] == scratch.colStamp) {
                    return scratch.cache2dValues[slot];
                }
                double value = wrapped.compute(scratch);
                scratch.cache2dStamps[slot] = scratch.colStamp;
                scratch.cache2dValues[slot] = value;
                return value;
            }
            return wrapped.compute(ctx);
        }

        @Override
        public void fillArray(double[] array, DensityFunction.ContextProvider provider) {
            wrapped.fillArray(array, provider);
        }

        @Override
        public DensityFunction mapAll(DensityFunction.Visitor visitor) {
            return visitor.apply(new IndexedCache2DNode(slot, wrapped.mapAll(visitor)));
        }

        @Override
        public double minValue() {
            return wrapped.minValue();
        }

        @Override
        public double maxValue() {
            return wrapped.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return wrapped.codec();
        }
    }

    private record IndexedInterpolatedNode(int slot, DensityFunction wrapped) implements DensityFunction {
        @Override
        public double compute(DensityFunction.FunctionContext ctx) {
            if (ctx instanceof ChunkCaveScratch scratch) {
                return scratch.interpolatedValues[slot];
            }
            return wrapped.compute(ctx);
        }

        @Override
        public void fillArray(double[] array, DensityFunction.ContextProvider provider) {
            wrapped.fillArray(array, provider);
        }

        @Override
        public DensityFunction mapAll(DensityFunction.Visitor visitor) {
            return visitor.apply(new IndexedInterpolatedNode(slot, wrapped.mapAll(visitor)));
        }

        @Override
        public double minValue() {
            return wrapped.minValue();
        }

        @Override
        public double maxValue() {
            return wrapped.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return wrapped.codec();
        }
    }

    /**
     * Lazy built-in Minecraft 1.21.1 registry lookup for {@code NOISE}, {@code DENSITY_FUNCTION},
     * and {@code NOISE_SETTINGS} used when standalone tests construct {@link UkGeoChunkGenerator}
     * without a full server {@code RegistryAccess} or explicit {@code cave_settings} holder.
     */
    /**
     * Direct, zero-virtual-dispatch kernel for Minecraft 1.21.1 Overworld Caves & Cliffs
     * {@code interpolated} slots {@code [0..4]}, with 0.0-ULP algebraic short-circuits
     * verified bit-for-bit against the compiled registry AST at router creation time.
     */
    static final class StandardOverworldFastKernel {
        private static final double TOP_DELTA = -0.078125;

        private final NormalNoise caveLayer;
        private final NormalNoise caveCheese;
        private final NormalNoise caveEntrance;
        private final NormalNoise spagRoughness;
        private final NormalNoise spagRoughnessMod;
        private final NormalNoise spag3dRarity;
        private final NormalNoise spag3dThickness;
        private final NormalNoise spag3d1;
        private final NormalNoise spag3d2;
        private final NormalNoise spag2dElevation;
        private final NormalNoise spag2dModulator;
        private final NormalNoise spag2d;
        private final NormalNoise spag2dThickness;
        private final NormalNoise pillar;
        private final NormalNoise pillarRareness;
        private final NormalNoise pillarThickness;
        private final NormalNoise noodleToggle;
        private final NormalNoise noodleThickness;
        private final NormalNoise noodleRidgeA;
        private final NormalNoise noodleRidgeB;

        private final double bottomDelta;
        private final double spag2dThickMin;
        private final double pillarMaxAbs;
        private final double pillarRareMax;

        private StandardOverworldFastKernel(RandomState rs, double bottomDelta) {
            this.caveLayer = rs.getOrCreateNoise(Noises.CAVE_LAYER);
            this.caveCheese = rs.getOrCreateNoise(Noises.CAVE_CHEESE);
            this.caveEntrance = rs.getOrCreateNoise(Noises.CAVE_ENTRANCE);
            this.spagRoughness = rs.getOrCreateNoise(Noises.SPAGHETTI_ROUGHNESS);
            this.spagRoughnessMod = rs.getOrCreateNoise(Noises.SPAGHETTI_ROUGHNESS_MODULATOR);
            this.spag3dRarity = rs.getOrCreateNoise(Noises.SPAGHETTI_3D_RARITY);
            this.spag3dThickness = rs.getOrCreateNoise(Noises.SPAGHETTI_3D_THICKNESS);
            this.spag3d1 = rs.getOrCreateNoise(Noises.SPAGHETTI_3D_1);
            this.spag3d2 = rs.getOrCreateNoise(Noises.SPAGHETTI_3D_2);
            this.spag2dElevation = rs.getOrCreateNoise(Noises.SPAGHETTI_2D_ELEVATION);
            this.spag2dModulator = rs.getOrCreateNoise(Noises.SPAGHETTI_2D_MODULATOR);
            this.spag2d = rs.getOrCreateNoise(Noises.SPAGHETTI_2D);
            this.spag2dThickness = rs.getOrCreateNoise(Noises.SPAGHETTI_2D_THICKNESS);
            this.pillar = rs.getOrCreateNoise(Noises.PILLAR);
            this.pillarRareness = rs.getOrCreateNoise(Noises.PILLAR_RARENESS);
            this.pillarThickness = rs.getOrCreateNoise(Noises.PILLAR_THICKNESS);
            this.noodleToggle = rs.getOrCreateNoise(Noises.NOODLE);
            this.noodleThickness = rs.getOrCreateNoise(Noises.NOODLE_THICKNESS);
            this.noodleRidgeA = rs.getOrCreateNoise(Noises.NOODLE_RIDGE_A);
            this.noodleRidgeB = rs.getOrCreateNoise(Noises.NOODLE_RIDGE_B);
            this.bottomDelta = bottomDelta;
            // mappedNoise(SPAGHETTI_2D_THICKNESS, 2.0, 1.0, -0.6, -1.3) -> -0.95 + (-0.35) * val
            this.spag2dThickMin = -0.95 - 0.35 * this.spag2dThickness.maxValue();
            this.pillarMaxAbs = this.pillar.maxValue();
            this.pillarRareMax = -1.0 + this.pillarRareness.maxValue();
        }

        static StandardOverworldFastKernel tryBuildAndVerify(
            RandomState rs,
            DensityFunction[] slotFns,
            int cacheOnceSlots,
            int cache2dSlots
        ) {
            for (double candidateBottomDelta : new double[]{0.1171875, 0.4}) {
                StandardOverworldFastKernel kernel = new StandardOverworldFastKernel(rs, candidateBottomDelta);
                if (kernel.matchesBitForBit(slotFns, cacheOnceSlots, cache2dSlots)) {
                    return kernel;
                }
            }
            return null;
        }

        private boolean matchesBitForBit(DensityFunction[] slotFns, int cacheOnceSlots, int cache2dSlots) {
            ChunkCaveScratch verifyScratch = new ChunkCaveScratch();
            verifyScratch.prepareForChunk(cacheOnceSlots, cache2dSlots, 5, 1, 1, 1);

            int[][] coords = {
                {0, -64, 0}, {16, -56, -32}, {-48, -40, 24}, {120, -16, -88},
                {-256, 0, 512}, {-272, -24, 380}, {-272, -32, 384}, {64, 16, 64},
                {-12, 48, 96}, {300, 112, -200}, {-64, 248, 128}, {40, 320, -40},
                {8, -68, 8}, {12, 328, -12}
            };
            double[] tds = {0.125, 0.85, 1.5625, 2.75, 12.0};

            for (int[] c : coords) {
                int wx = c[0], wy = c[1], wz = c[2];
                double colSpag2dElev = mapFromUnitTo(this.spag2dElevation.getValue(wx, 0.0, wz), -8.0, 8.0);

                for (double td : tds) {
                    verifyScratch.beginColumn(wx, wz);
                    verifyScratch.beginCornerSample(wx, wy, wz, td);

                    double ref0 = slotFns[0].compute(verifyScratch);
                    double got0 = evalMainCorner(wx, wy, wz, td, colSpag2dElev);
                    if (Double.doubleToRawLongBits(ref0) != Double.doubleToRawLongBits(got0)) {
                        return false;
                    }

                    double ref1 = slotFns[1].compute(verifyScratch);
                    double got1 = evalNoodleToggle(wx, wy, wz);
                    if (Double.doubleToRawLongBits(ref1) != Double.doubleToRawLongBits(got1)) {
                        return false;
                    }
                }

                verifyScratch.blockX = wx;
                verifyScratch.blockY = wy;
                verifyScratch.blockZ = wz;
                if (Double.doubleToRawLongBits(slotFns[2].compute(verifyScratch)) != Double.doubleToRawLongBits(evalNoodleThick(wx, wy, wz))) {
                    return false;
                }
                if (Double.doubleToRawLongBits(slotFns[3].compute(verifyScratch)) != Double.doubleToRawLongBits(evalNoodleRidgeA(wx, wy, wz))) {
                    return false;
                }
                if (Double.doubleToRawLongBits(slotFns[4].compute(verifyScratch)) != Double.doubleToRawLongBits(evalNoodleRidgeB(wx, wy, wz))) {
                    return false;
                }
            }
            return true;
        }

        int samplePhaseAColumns(
            double[] grid,
            int gridCountX,
            int gridCountZ,
            int activeGridCountY,
            int minCellY,
            int cellWidth,
            int cellHeight,
            int chunkMinX,
            int chunkMinZ,
            int[] cornerSurfaceY,
            int[] cornerMaxGridY
        ) {
            int sampledNodes = 0;
            for (int gx = 0; gx < gridCountX; gx++) {
                int wx = chunkMinX + gx * cellWidth;
                for (int gz = 0; gz < gridCountZ; gz++) {
                    int maxGy = cornerMaxGridY != null ? cornerMaxGridY[gz * gridCountX + gx] : (activeGridCountY - 1);
                    if (maxGy < 0) {
                        continue;
                    }
                    int wz = chunkMinZ + gz * cellWidth;
                    int surfaceY = cornerSurfaceY[gz * gridCountX + gx];

                    double colSpag2dElev = mapFromUnitTo(this.spag2dElevation.getValue(wx, 0.0, wz), -8.0, 8.0);

                    int colBase = ((gx * gridCountZ) + gz) * activeGridCountY * 5;
                    for (int gyLocal = 0; gyLocal <= maxGy; gyLocal++) {
                        int wy = (minCellY + gyLocal) * cellHeight;
                        double td = surfaceY == Integer.MAX_VALUE
                            ? DEEP_TERRAIN_DENSITY
                            : computeUkTerrainDensity(surfaceY, wy);

                        int base = colBase + gyLocal * 5;
                        grid[base] = evalMainCorner(wx, wy, wz, td, colSpag2dElev);
                        grid[base + 1] = (wy >= -60 && wy <= 320) ? this.noodleToggle.getValue(wx, wy, wz) : -1.0;
                        sampledNodes++;
                    }
                }
            }
            return sampledNodes;
        }

        void samplePhaseCNoodleDetails(
            double[] grid,
            boolean[] needsDetail,
            int gridCountX,
            int gridCountZ,
            int activeGridCountY,
            int minCellY,
            int cellWidth,
            int cellHeight,
            int chunkMinX,
            int chunkMinZ,
            int[] cornerMaxGridY
        ) {
            for (int gx = 0; gx < gridCountX; gx++) {
                int wx = chunkMinX + gx * cellWidth;
                for (int gz = 0; gz < gridCountZ; gz++) {
                    int maxGy = cornerMaxGridY != null ? cornerMaxGridY[gz * gridCountX + gx] : (activeGridCountY - 1);
                    if (maxGy < 0) {
                        continue;
                    }
                    int wz = chunkMinZ + gz * cellWidth;
                    int nCol = ((gx * gridCountZ) + gz) * activeGridCountY;
                    int sCol = nCol * 5;
                    for (int gyLocal = 0; gyLocal <= maxGy; gyLocal++) {
                        if (!needsDetail[nCol + gyLocal]) {
                            continue;
                        }
                        int wy = (minCellY + gyLocal) * cellHeight;
                        int base = sCol + gyLocal * 5;
                        if (wy >= -60 && wy <= 320) {
                            grid[base + 2] = mapFromUnitTo(this.noodleThickness.getValue(wx, wy, wz), -0.05, -0.1);
                            grid[base + 3] = this.noodleRidgeA.getValue(wx * 2.6666666666666665, wy * 2.6666666666666665, wz * 2.6666666666666665);
                            grid[base + 4] = this.noodleRidgeB.getValue(wx * 2.6666666666666665, wy * 2.6666666666666665, wz * 2.6666666666666665);
                        } else {
                            grid[base + 2] = 0.0;
                            grid[base + 3] = 0.0;
                            grid[base + 4] = 0.0;
                        }
                    }
                }
            }
        }

        private double evalNoodleToggle(int wx, int wy, int wz) {
            return (wy >= -60 && wy <= 320) ? this.noodleToggle.getValue(wx, wy, wz) : -1.0;
        }

        private double evalNoodleThick(int wx, int wy, int wz) {
            return (wy >= -60 && wy <= 320) ? (mapFromUnitTo(this.noodleThickness.getValue(wx, wy, wz), -0.05, -0.1)) : 0.0;
        }

        private double evalNoodleRidgeA(int wx, int wy, int wz) {
            return (wy >= -60 && wy <= 320)
                ? this.noodleRidgeA.getValue(wx * 2.6666666666666665, wy * 2.6666666666666665, wz * 2.6666666666666665)
                : 0.0;
        }

        private double evalNoodleRidgeB(int wx, int wy, int wz) {
            return (wy >= -60 && wy <= 320)
                ? this.noodleRidgeB.getValue(wx * 2.6666666666666665, wy * 2.6666666666666665, wz * 2.6666666666666665)
                : 0.0;
        }

        private double evalMainCorner(
            int wx,
            int wy,
            int wz,
            double td,
            double colSpag2dElev
        ) {
            // botGrad==0 for wy<=-64 → result is bottomDelta (0.0-ULP; skip density eval).
            if (wy <= -64) {
                return this.bottomDelta;
            }
            double df13 = td < 1.5625
                ? evalSurfaceBranch(wx, wy, wz, td)
                : evalUndergroundBranch(wx, wy, wz, td, colSpag2dElev);
            // slideOverworld with neutralised top slide (Constant(1.0)):
            double topSlid = 1.0 * (df13 + (-TOP_DELTA)) + TOP_DELTA;
            // botGrad==1 for wy>=-40 — same multiply form as clampedMap(1.0) for 0.0-ULP.
            if (wy >= -40) {
                return 1.0 * (topSlid + (-this.bottomDelta)) + this.bottomDelta;
            }
            double botGrad = Mth.clampedMap((double) wy, -64.0, -40.0, 0.0, 1.0);
            return botGrad * (topSlid + (-this.bottomDelta)) + this.bottomDelta;
        }

        private double evalSurfaceBranch(int wx, int wy, int wz, double td) {
            double df7Ent = (this.caveEntrance.getValue(wx * 0.75, wy * 0.5, wz * 0.75) + 0.37)
                + Mth.clampedMap((double) wy, -10.0, 30.0, 0.3, 0.0);
            double roughMod = mapFromUnitTo(this.spagRoughnessMod.getValue(wx, wy, wz), 0.0, -0.1);
            double rough = roughMod * (Math.abs(this.spagRoughness.getValue(wx, wy, wz)) + (-0.4));

            if (5.0 * df7Ent > td && 5.0 * (rough - 1.0) > td) {
                return td;
            }
            if (df7Ent < rough - 1.0) {
                return Math.min(td, 5.0 * df7Ent);
            }
            double entrances = Math.min(df7Ent, rough + evalSpaghetti3D(wx, wy, wz));
            return Math.min(td, 5.0 * entrances);
        }

        private double evalUndergroundBranch(int wx, int wy, int wz, double td, double colSpag2dElev) {
            double cl = this.caveLayer.getValue(wx, wy * 8.0, wz);
            double df3 = 4.0 * (cl * cl);
            double cc = this.caveCheese.getValue(wx, wy * 0.6666666666666666, wz);
            double df5 = Mth.clamp(0.27 + cc, -1.0, 1.0) + Mth.clamp(1.5 + (-0.64) * td, 0.0, 0.5);
            double cheeseLayer = df3 + df5;

            double roughMod = mapFromUnitTo(this.spagRoughnessMod.getValue(wx, wy, wz), 0.0, -0.1);
            double rough = roughMod * (Math.abs(this.spagRoughness.getValue(wx, wy, wz)) + (-0.4));
            double df7Ent = (this.caveEntrance.getValue(wx * 0.75, wy * 0.5, wz * 0.75) + 0.37)
                + Mth.clampedMap((double) wy, -10.0, 30.0, 0.3, 0.0);

            double minCheeseEnt;
            if (cheeseLayer < df7Ent && cheeseLayer < rough - 1.0) {
                minCheeseEnt = cheeseLayer;
            } else if (df7Ent < rough - 1.0) {
                minCheeseEnt = Math.min(cheeseLayer, df7Ent);
            } else {
                minCheeseEnt = Math.min(cheeseLayer, Math.min(df7Ent, rough + evalSpaghetti3D(wx, wy, wz)));
            }

            double df7 = minCheeseEnt < -1.0 + rough
                ? minCheeseEnt
                : Math.min(minCheeseEnt, evalSpaghetti2D(wx, wy, wz, colSpag2dElev) + rough);
            return evalPillarsMax(wx, wy, wz, df7);
        }

        private double evalPillarsMax(int wx, int wy, int wz, double df7) {
            double pt = mapFromUnitTo(this.pillarThickness.getValue(wx, wy, wz), 0.0, 1.1);
            double ptCube = pt * pt * pt;
            double fastUpper = (this.pillarMaxAbs * 2.0 + Math.abs(this.pillarRareMax) + 3.0) * Math.abs(ptCube);
            if (fastUpper < 0.03) {
                return Math.max(df7, -1000000.0);
            }
            if (df7 > fastUpper) {
                return df7;
            }
            double pRare = mapFromUnitTo(this.pillarRareness.getValue(wx, wy, wz), 0.0, -2.0);
            double exactUpper = (ptCube >= 0.0
                ? (this.pillarMaxAbs * 2.0 + pRare)
                : (-this.pillarMaxAbs * 2.0 + pRare)) * ptCube;
            if (exactUpper < 0.03) {
                return Math.max(df7, -1000000.0);
            }
            if (df7 > exactUpper) {
                return df7;
            }
            double pVal = ((this.pillar.getValue(wx * 25.0, wy * 0.3, wz * 25.0) * 2.0) + pRare) * ptCube;
            double df9 = (pVal >= -1000000.0 && pVal < 0.03) ? -1000000.0 : pVal;
            return Math.max(df7, df9);
        }

        private double evalSpaghetti3D(int wx, int wy, int wz) {
            double rar = rarity3D(this.spag3dRarity.getValue(wx * 2.0, wy, wz * 2.0));
            double s1 = rar * Math.abs(this.spag3d1.getValue(wx / rar, wy / rar, wz / rar));
            double s2 = rar * Math.abs(this.spag3d2.getValue(wx / rar, wy / rar, wz / rar));
            double thick = mapFromUnitTo(this.spag3dThickness.getValue(wx, wy, wz), -0.065, -0.088);
            return Mth.clamp(Math.max(s1, s2) + thick, -1.0, 1.0);
        }

        private double evalSpaghetti2D(int wx, int wy, int wz, double colSpag2dElev) {
            double df4 = Math.abs(colSpag2dElev + Mth.clampedMap((double) wy, -64.0, 320.0, 8.0, -40.0));
            if (df4 + this.spag2dThickMin >= 1.0) {
                return 1.0;
            }
            double thickMod = mapFromUnitTo(this.spag2dThickness.getValue(wx * 2.0, wy, wz * 2.0), -0.6, -1.3);
            double sum43 = df4 + thickMod;
            if (sum43 >= 1.0) {
                return 1.0;
            }
            double rar = rarity2D(this.spag2dModulator.getValue(wx * 2.0, wy, wz * 2.0));
            double df1 = rar * Math.abs(this.spag2d.getValue(wx / rar, wy / rar, wz / rar));
            double df5 = sum43 * sum43 * sum43;
            double df6 = df1 + 0.083 * thickMod;
            return Mth.clamp(Math.max(df6, df5), -1.0, 1.0);
        }

        private static double mapFromUnitTo(double val, double fromY, double toY) {
            double d0 = (fromY + toY) * 0.5;
            double d1 = (toY - fromY) * 0.5;
            return val * d1 + d0;
        }

        private static double rarity2D(double value) {
            if (value < -0.75) {
                return 0.5;
            } else if (value < -0.5) {
                return 0.75;
            } else if (value < 0.5) {
                return 1.0;
            } else {
                return value < 0.75 ? 2.0 : 3.0;
            }
        }

        private static double rarity3D(double value) {
            if (value < -0.5) {
                return 0.75;
            } else if (value < 0.0) {
                return 1.0;
            } else {
                return value < 0.5 ? 1.5 : 2.0;
            }
        }
    }

    static final class BuiltInWorldgenLookup {
        private static volatile HolderLookup.Provider cachedProvider;
        private static volatile NoiseGeneratorSettings cachedOverworldSettings;

        private static HolderLookup.Provider provider() {
            HolderLookup.Provider existing = cachedProvider;
            if (existing != null) {
                return existing;
            }
            synchronized (BuiltInWorldgenLookup.class) {
                if (cachedProvider == null) {
                    cachedProvider = new RegistrySetBuilder()
                        .add(Registries.NOISE, NoiseData::bootstrap)
                        .add(Registries.DENSITY_FUNCTION, NoiseRouterData::bootstrap)
                        .add(Registries.NOISE_SETTINGS, NoiseGeneratorSettings::bootstrap)
                        .build(RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
                }
                return cachedProvider;
            }
        }

        static HolderLookup.RegistryLookup<NormalNoise.NoiseParameters> noises() {
            return provider().lookupOrThrow(Registries.NOISE);
        }

        static HolderLookup.RegistryLookup<DensityFunction> densityFunctions() {
            return provider().lookupOrThrow(Registries.DENSITY_FUNCTION);
        }

        static HolderLookup.RegistryLookup<NoiseGeneratorSettings> noiseSettingsRegistry() {
            return provider().lookupOrThrow(Registries.NOISE_SETTINGS);
        }

        static NoiseGeneratorSettings overworldSettings() {
            NoiseGeneratorSettings existing = cachedOverworldSettings;
            if (existing != null) {
                return existing;
            }
            synchronized (BuiltInWorldgenLookup.class) {
                if (cachedOverworldSettings == null) {
                    cachedOverworldSettings = noiseSettingsRegistry()
                        .getOrThrow(NoiseGeneratorSettings.OVERWORLD)
                        .value();
                }
                return cachedOverworldSettings;
            }
        }
    }
}
