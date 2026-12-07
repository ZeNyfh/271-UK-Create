package com.ukgeo.worldgen;

import java.util.Arrays;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;

/**
 * Zero-allocation, UKGeo-surface-aware adaptation of Minecraft 1.21.1's
 * {@link net.minecraft.world.level.levelgen.Aquifer.NoiseBasedAquifer}.
 *
 * <p>Preserves exact vanilla Voronoi cell spacing (16x12x16), 3-nearest cell search,
 * {@code barrier}, {@code fluid_level_floodedness}, {@code fluid_level_spread}, and
 * {@code lava} density functions, Deep Dark dryness suppression, global lava level (-54),
 * and water/lava/air pressure stone barriers, while substituting UKGeo's actual terrain
 * elevation for {@code preliminarySurfaceLevel} so caves opening on hillsides above sea
 * level stay dry without surface fluid leaks.
 */
final class VanillaCaveAquifer {
    private static final int X_RANGE = 10;
    private static final int Y_RANGE = 9;
    private static final int Z_RANGE = 10;
    private static final int X_SPACING = 16;
    private static final int Y_SPACING = 12;
    private static final int Z_SPACING = 16;
    private static final double FLOWING_UPDATE_SIMILARITY = similarity(100, 144);

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState LAVA = Blocks.LAVA.defaultBlockState();

    private static final int[][] SURFACE_SAMPLING_OFFSETS_IN_CHUNKS = {
        {0, 0}, {-2, -1}, {-1, -1}, {0, -1}, {1, -1},
        {-3, 0}, {-2, 0}, {-1, 0}, {1, 0},
        {-2, 1}, {-1, 1}, {0, 1}, {1, 1}
    };

    private static final int[][] LOCAL_VALLEY_OFFSETS_BLOCKS = {
        {-8, 0}, {8, 0}, {0, -8}, {0, 8}
    };

    @FunctionalInterface
    interface SurfaceHeightLookup {
        int surfaceY(int worldX, int worldZ);
    }

    private final DensityFunction barrierNoise;
    private final DensityFunction fluidLevelFloodednessNoise;
    private final DensityFunction fluidLevelSpreadNoise;
    private final DensityFunction lavaNoise;
    private final DensityFunction erosion;
    private final DensityFunction depth;
    private final PositionalRandomFactory aquiferRandom;
    private final int seaLevelY;
    private final int globalWaterLevel;
    private final int globalLavaLevel;
    private final SurfaceHeightLookup surfaceLookup;

    private final int minGridX;
    private final int minGridY;
    private final int minGridZ;
    private final int gridSizeX;
    private final int gridSizeZ;

    private final int[] centerX;
    private final int[] centerY;
    private final int[] centerZ;
    private final long[] fluidMetaCache;

    private final int surfOriginX;
    private final int surfOriginZ;
    private final int[] surfVals;
    private final int[] surfStamps;
    private final int surfStamp;

    private final int erosionOriginX;
    private final int erosionOriginZ;
    private final double[] erosionVals;
    private final int[] erosionStamps;
    private final int erosionStamp;

    private final double[] depthOffsetVals;
    private final int[] depthOffsetStamps;
    private final int depthOffsetStamp;

    private final PointCtx pointCtx = new PointCtx();

    private double cachedBarrierValue;
    private boolean shouldScheduleFluidUpdate;
    private boolean sealedByBarrier;

    VanillaCaveAquifer(
        VanillaCaveSampler.SeedBoundCaveRouter router,
        VanillaCaveSampler.ChunkCaveScratch scratch,
        int chunkMinX,
        int chunkMinZ,
        int minY,
        int height,
        int seaLevelY,
        SurfaceHeightLookup surfaceLookup
    ) {
        NoiseRouter nr = router.randomState.router();
        this.barrierNoise = nr.barrierNoise();
        this.fluidLevelFloodednessNoise = nr.fluidLevelFloodednessNoise();
        this.fluidLevelSpreadNoise = nr.fluidLevelSpreadNoise();
        this.lavaNoise = nr.lavaNoise();
        this.erosion = nr.erosion();
        this.depth = nr.depth();
        this.aquiferRandom = router.randomState.aquiferRandom();
        this.seaLevelY = seaLevelY;
        // UKGeo seaLevelY is the inclusive top water block Y (e.g. 64), whereas vanilla FluidStatus.at(y)
        // fills y < fluidLevel exclusively. Using seaLevelY + 1 aligns sea-level cave water exactly with UKGeo oceans.
        this.globalWaterLevel = seaLevelY + 1;
        this.globalLavaLevel = Math.min(-54, seaLevelY);
        this.surfaceLookup = surfaceLookup;

        int chunkMaxX = chunkMinX + 15;
        int chunkMaxZ = chunkMinZ + 15;
        int minBoxX = Math.floorDiv(chunkMinX - 5, X_SPACING);
        int maxBoxX = Math.floorDiv(chunkMaxX - 5, X_SPACING);
        int minBoxY = Math.floorDiv(minY + 1, Y_SPACING);
        int maxBoxY = Math.floorDiv(minY + height + 1, Y_SPACING);
        int minBoxZ = Math.floorDiv(chunkMinZ - 5, Z_SPACING);
        int maxBoxZ = Math.floorDiv(chunkMaxZ - 5, Z_SPACING);

        this.minGridX = Math.min(Math.floorDiv(chunkMinX, X_SPACING) - 1, minBoxX);
        int maxGridX = Math.max(Math.floorDiv(chunkMaxX, X_SPACING) + 1, maxBoxX + 1);
        this.gridSizeX = maxGridX - this.minGridX + 1;

        this.minGridY = Math.min(Math.floorDiv(minY, Y_SPACING) - 1, minBoxY - 1);
        int maxGridY = Math.max(Math.floorDiv(minY + height, Y_SPACING) + 1, maxBoxY + 1);
        int gridSizeY = maxGridY - this.minGridY + 1;

        this.minGridZ = Math.min(Math.floorDiv(chunkMinZ, Z_SPACING) - 1, minBoxZ);
        int maxGridZ = Math.max(Math.floorDiv(chunkMaxZ, Z_SPACING) + 1, maxBoxZ + 1);
        this.gridSizeZ = maxGridZ - this.minGridZ + 1;

        int totalCells = this.gridSizeX * gridSizeY * this.gridSizeZ;
        if (scratch.aquiferFluidMeta.length < totalCells) {
            scratch.aquiferFluidMeta = new long[totalCells];
            scratch.aquiferCenterX = new int[totalCells];
            scratch.aquiferCenterY = new int[totalCells];
            scratch.aquiferCenterZ = new int[totalCells];
        }
        this.fluidMetaCache = scratch.aquiferFluidMeta;
        this.centerX = scratch.aquiferCenterX;
        this.centerY = scratch.aquiferCenterY;
        this.centerZ = scratch.aquiferCenterZ;
        Arrays.fill(this.fluidMetaCache, 0, totalCells, Long.MIN_VALUE);
        Arrays.fill(this.centerX, 0, totalCells, Integer.MAX_VALUE);

        this.surfOriginX = chunkMinX - 80;
        this.surfOriginZ = chunkMinZ - 48;
        this.surfVals = scratch.aquiferSurfVal;
        this.surfStamps = scratch.aquiferSurfStamp;
        this.surfStamp = scratch.nextAquiferSurfStamp();

        this.erosionOriginX = this.minGridX * X_SPACING;
        this.erosionOriginZ = this.minGridZ * Z_SPACING;
        this.erosionVals = scratch.aquiferErosionVal;
        this.erosionStamps = scratch.aquiferErosionStamp;
        this.erosionStamp = scratch.nextAquiferErosionStamp();

        this.depthOffsetVals = scratch.aquiferDepthOffsetVal;
        this.depthOffsetStamps = scratch.aquiferDepthOffsetStamp;
        this.depthOffsetStamp = scratch.nextAquiferDepthOffsetStamp();
    }

    boolean shouldScheduleFluidUpdate() {
        return this.shouldScheduleFluidUpdate;
    }

    boolean wasSealedByBarrier() {
        return this.sealedByBarrier;
    }

    /**
     * Evaluates vanilla aquifer fluid/barrier decision for a carved block {@code substance <= 0.0}.
     *
     * @return {@code AIR}, {@code WATER}, {@code LAVA}, or {@code null} when sealed by an aquifer stone barrier
     */
    BlockState computeSubstance(int wx, int wy, int wz, double substance) {
        this.sealedByBarrier = false;
        if (substance > 0.0) {
            this.shouldScheduleFluidUpdate = false;
            return null;
        }
        if (wy < globalLavaLevel) {
            this.shouldScheduleFluidUpdate = false;
            return LAVA;
        }

        int gx0 = (wx - 5) >> 4;
        int gy0 = Math.floorDiv(wy + 1, Y_SPACING);
        int gz0 = (wz - 5) >> 4;

        int dist1 = Integer.MAX_VALUE;
        int dist2 = Integer.MAX_VALUE;
        int dist3 = Integer.MAX_VALUE;
        int idx1 = 0;
        int idx2 = 0;
        int idx3 = 0;

        for (int dx = 0; dx <= 1; dx++) {
            int gx = gx0 + dx;
            int ix = gx - this.minGridX;
            for (int dy = -1; dy <= 1; dy++) {
                int gy = gy0 + dy;
                int iyBase = (gy - this.minGridY) * this.gridSizeZ;
                for (int dz = 0; dz <= 1; dz++) {
                    int gz = gz0 + dz;
                    int idx = (iyBase + (gz - this.minGridZ)) * this.gridSizeX + ix;
                    int cx = this.centerX[idx];
                    int cy;
                    int cz;
                    if (cx == Integer.MAX_VALUE) {
                        RandomSource rng = this.aquiferRandom.at(gx, gy, gz);
                        cx = gx * X_SPACING + rng.nextInt(X_RANGE);
                        cy = gy * Y_SPACING + rng.nextInt(Y_RANGE);
                        cz = gz * Z_SPACING + rng.nextInt(Z_RANGE);
                        this.centerX[idx] = cx;
                        this.centerY[idx] = cy;
                        this.centerZ[idx] = cz;
                    } else {
                        cy = this.centerY[idx];
                        cz = this.centerZ[idx];
                    }

                    int ddx = cx - wx;
                    int ddy = cy - wy;
                    int ddz = cz - wz;
                    int distSq = ddx * ddx + ddy * ddy + ddz * ddz;

                    if (dist1 >= distSq) {
                        idx3 = idx2;
                        idx2 = idx1;
                        idx1 = idx;
                        dist3 = dist2;
                        dist2 = dist1;
                        dist1 = distSq;
                    } else if (dist2 >= distSq) {
                        idx3 = idx2;
                        idx2 = idx;
                        dist3 = dist2;
                        dist2 = distSq;
                    } else if (dist3 >= distSq) {
                        idx3 = idx;
                        dist3 = distSq;
                    }
                }
            }
        }

        long meta1 = getAquiferMetaByIndex(idx1);
        double sim12 = similarity(dist1, dist2);
        BlockState state1 = stateAt(meta1, wy);

        if (sim12 <= 0.0) {
            this.shouldScheduleFluidUpdate = sim12 >= FLOWING_UPDATE_SIMILARITY;
            return state1;
        }

        if (state1 == WATER && wy - 1 < globalLavaLevel) {
            this.shouldScheduleFluidUpdate = true;
            return state1;
        }

        long meta2 = getAquiferMetaByIndex(idx2);
        double sim13 = similarity(dist1, dist3);

        // Fast exact short-circuit when nearest neighbor cells share identical fluid metadata:
        // stateAt(meta1, wy) == stateAt(meta2, wy) and level1 == level2 -> calculatePressure == 0.0.
        if (meta1 == meta2 && (sim13 <= 0.0 || meta1 == getAquiferMetaByIndex(idx3))) {
            this.shouldScheduleFluidUpdate = true;
            return state1;
        }

        this.cachedBarrierValue = Double.NaN;
        double p12 = sim12 * calculatePressure(wx, wy, wz, meta1, meta2);
        if (substance + p12 > 0.0) {
            this.shouldScheduleFluidUpdate = false;
            this.sealedByBarrier = true;
            return null;
        }

        long meta3 = getAquiferMetaByIndex(idx3);
        if (sim13 > 0.0) {
            double p13 = sim12 * sim13 * calculatePressure(wx, wy, wz, meta1, meta3);
            if (substance + p13 > 0.0) {
                this.shouldScheduleFluidUpdate = false;
                this.sealedByBarrier = true;
                return null;
            }
        }

        double sim23 = similarity(dist2, dist3);
        if (sim23 > 0.0) {
            double p23 = sim12 * sim23 * calculatePressure(wx, wy, wz, meta2, meta3);
            if (substance + p23 > 0.0) {
                this.shouldScheduleFluidUpdate = false;
                this.sealedByBarrier = true;
                return null;
            }
        }

        this.shouldScheduleFluidUpdate = true;
        return state1;
    }

    private static double similarity(int d1, int d2) {
        return 1.0 - (double) Math.abs(d2 - d1) / 25.0;
    }

    private static long packMeta(int fluidLevel, boolean lava) {
        return ((lava ? 1L : 0L) << 32) | (fluidLevel & 0xFFFFFFFFL);
    }

    private static int metaLevel(long meta) {
        return (int) meta;
    }

    private static boolean metaIsLava(long meta) {
        return (meta >>> 32) != 0L;
    }

    private static BlockState stateAt(long meta, int y) {
        int level = metaLevel(meta);
        if (y >= level) {
            return AIR;
        }
        return metaIsLava(meta) ? LAVA : WATER;
    }

    private double calculatePressure(int wx, int wy, int wz, long firstMeta, long secondMeta) {
        BlockState firstState = stateAt(firstMeta, wy);
        BlockState secondState = stateAt(secondMeta, wy);
        if ((firstState == LAVA && secondState == WATER) || (firstState == WATER && secondState == LAVA)) {
            return 2.0;
        }
        int level1 = metaLevel(firstMeta);
        int level2 = metaLevel(secondMeta);
        int diff = Math.abs(level1 - level2);
        if (diff == 0) {
            return 0.0;
        }
        double avgLevel = 0.5 * (double) (level1 + level2);
        double relY = (double) wy + 0.5 - avgLevel;
        double halfDiff = (double) diff / 2.0;
        double d9 = halfDiff - Math.abs(relY);
        double d10;
        if (relY > 0.0) {
            double d11 = d9;
            d10 = d11 > 0.0 ? d11 / 1.5 : d11 / 2.5;
        } else {
            double d15 = 3.0 + d9;
            d10 = d15 > 0.0 ? d15 / 3.0 : d15 / 10.0;
        }

        double barrier;
        if (!(d10 < -2.0) && !(d10 > 2.0)) {
            double existing = this.cachedBarrierValue;
            if (Double.isNaN(existing)) {
                this.pointCtx.set(wx, wy, wz);
                barrier = this.barrierNoise.compute(this.pointCtx);
                this.cachedBarrierValue = barrier;
            } else {
                barrier = existing;
            }
        } else {
            barrier = 0.0;
        }
        return 2.0 * (barrier + d10);
    }

    private long getAquiferMetaByIndex(int idx) {
        long cached = this.fluidMetaCache[idx];
        if (cached != Long.MIN_VALUE) {
            return cached;
        }
        long computed = computeFluidMeta(this.centerX[idx], this.centerY[idx], this.centerZ[idx]);
        this.fluidMetaCache[idx] = computed;
        return computed;
    }

    private int cachedSurfaceY(int sx, int sz) {
        int lx = sx - this.surfOriginX;
        int lz = sz - this.surfOriginZ;
        if ((lx | lz) >= 0
            && lx < VanillaCaveSampler.ChunkCaveScratch.AQUIFER_SURF_SPAN_X
            && lz < VanillaCaveSampler.ChunkCaveScratch.AQUIFER_SURF_SPAN_Z) {
            int sIdx = lz * VanillaCaveSampler.ChunkCaveScratch.AQUIFER_SURF_SPAN_X + lx;
            if (this.surfStamps[sIdx] == this.surfStamp) {
                return this.surfVals[sIdx];
            }
            int v = this.surfaceLookup.surfaceY(sx, sz);
            this.surfVals[sIdx] = v;
            this.surfStamps[sIdx] = this.surfStamp;
            return v;
        }
        return this.surfaceLookup.surfaceY(sx, sz);
    }

    private double cachedErosion(int x, int y, int z) {
        int lx = x - this.erosionOriginX;
        int lz = z - this.erosionOriginZ;
        if ((lx | lz) >= 0
            && lx < VanillaCaveSampler.ChunkCaveScratch.AQUIFER_EROSION_SPAN
            && lz < VanillaCaveSampler.ChunkCaveScratch.AQUIFER_EROSION_SPAN) {
            int eIdx = lz * VanillaCaveSampler.ChunkCaveScratch.AQUIFER_EROSION_SPAN + lx;
            if (this.erosionStamps[eIdx] == this.erosionStamp) {
                return this.erosionVals[eIdx];
            }
            this.pointCtx.set(x, y, z);
            double v = this.erosion.compute(this.pointCtx);
            this.erosionVals[eIdx] = v;
            this.erosionStamps[eIdx] = this.erosionStamp;
            return v;
        }
        this.pointCtx.set(x, y, z);
        return this.erosion.compute(this.pointCtx);
    }

    private long computeFluidMeta(int x, int y, int z) {
        boolean globalLava = y < globalLavaLevel;
        int globalLevel = globalLava ? globalLavaLevel : globalWaterLevel;

        int minSurfaceY = Integer.MAX_VALUE;
        int yPlus12 = y + 12;
        int yMinus12 = y - 12;
        boolean centerSubmerged = false;

        for (int[] offset : SURFACE_SAMPLING_OFFSETS_IN_CHUNKS) {
            int sx = x + SectionPos.sectionToBlockCoord(offset[0]);
            int sz = z + SectionPos.sectionToBlockCoord(offset[1]);
            int surfY = cachedSurfaceY(sx, sz);
            int k1 = surfY + 8;
            boolean isCenter = offset[0] == 0 && offset[1] == 0;
            if (isCenter && yMinus12 > k1) {
                return packMeta(globalLevel, globalLava);
            }
            boolean nearTop = yPlus12 > k1;
            if (nearTop || isCenter) {
                boolean k1Lava = k1 < globalLavaLevel;
                int k1GlobalLevel = k1Lava ? globalLavaLevel : globalWaterLevel;
                if (k1 < k1GlobalLevel) {
                    if (isCenter) {
                        centerSubmerged = true;
                    }
                    if (nearTop) {
                        return packMeta(k1GlobalLevel, k1Lava);
                    }
                }
            }
            if (surfY < minSurfaceY) {
                minSurfaceY = surfY;
            }
        }

        // Additional tight UKGeo valley probe so narrow gorges/hillsides (< 16 blocks) never leak perched d0>0 water above ground.
        int minNearSurfaceY = minSurfaceY;
        for (int[] off : LOCAL_VALLEY_OFFSETS_BLOCKS) {
            int sy = cachedSurfaceY(x + off[0], z + off[1]);
            if (sy < minNearSurfaceY) {
                minNearSurfaceY = sy;
            }
        }
        int effectiveMaxSurface = minNearSurfaceY >= seaLevelY
            ? Math.min(minSurfaceY, minNearSurfaceY - 4)
            : minSurfaceY;

        int surfaceLevel = computeSurfaceLevel(x, y, z, globalLevel, minSurfaceY, effectiveMaxSurface, centerSubmerged);
        boolean isLava = computeIsLava(x, y, z, globalLava, surfaceLevel);
        return packMeta(surfaceLevel, isLava);
    }

    private int computeSurfaceLevel(
        int x,
        int y,
        int z,
        int globalFluidLevel,
        int vanillaMaxSurfaceLevel,
        int perchedMaxSurfaceLevel,
        boolean fluidPresent
    ) {
        double d0;
        double d1;
        if (cachedErosion(x, y, z) < -0.225F && computeDepth(x, y, z) > 0.9F) {
            d0 = -1.0;
            d1 = -1.0;
        } else {
            this.pointCtx.set(x, y, z);
            int depthBelowCap = vanillaMaxSurfaceLevel + 8 - y;
            double d2 = fluidPresent ? Mth.clampedMap((double) depthBelowCap, 0.0, 64.0, 1.0, 0.0) : 0.0;
            double floodedness = Mth.clamp(this.fluidLevelFloodednessNoise.compute(this.pointCtx), -1.0, 1.0);
            double d4 = Mth.map(d2, 1.0, 0.0, -0.3, 0.8);
            double d5 = Mth.map(d2, 1.0, 0.0, -0.8, 0.4);
            d0 = floodedness - d5;
            d1 = floodedness - d4;
        }

        if (d1 > 0.0) {
            // Match vanilla Aquifer.NoiseBasedAquifer: d1 > 0 selects the global fluid level (sea level / lava level).
            // Clamping to maxSurfaceLevel here previously depressed coastal cliff aquifers down to adjacent ocean-floor Y.
            return globalFluidLevel;
        } else if (d0 > 0.0) {
            return computeRandomizedFluidSurfaceLevel(x, y, z, perchedMaxSurfaceLevel);
        } else {
            return DimensionType.WAY_BELOW_MIN_Y;
        }
    }

    record AquiferProbe(BlockState state, boolean barrierSealed, int nearestExclusiveFluidLevel, boolean nearestIsLava) {
        int inclusiveFluidSurfaceY() {
            return nearestExclusiveFluidLevel == DimensionType.WAY_BELOW_MIN_Y
                ? DimensionType.WAY_BELOW_MIN_Y
                : nearestExclusiveFluidLevel - 1;
        }
    }

    /** Diagnostic/test-only probe returning both block decision and nearest aquifer cell metadata. */
    AquiferProbe probeDecisionForTest(int wx, int wy, int wz, double substance) {
        BlockState state = computeSubstance(wx, wy, wz, substance);
        boolean sealed = wasSealedByBarrier();
        if (wy < globalLavaLevel) {
            return new AquiferProbe(state, false, globalLavaLevel, true);
        }
        int gx0 = (wx - 5) >> 4;
        int gy0 = Math.floorDiv(wy + 1, Y_SPACING);
        int gz0 = (wz - 5) >> 4;
        int bestDist = Integer.MAX_VALUE;
        int bestIdx = 0;
        for (int dx = 0; dx <= 1; dx++) {
            int gx = gx0 + dx;
            int ix = gx - this.minGridX;
            for (int dy = -1; dy <= 1; dy++) {
                int gy = gy0 + dy;
                int iyBase = (gy - this.minGridY) * this.gridSizeZ;
                for (int dz = 0; dz <= 1; dz++) {
                    int gz = gz0 + dz;
                    int idx = (iyBase + (gz - this.minGridZ)) * this.gridSizeX + ix;
                    int cx = this.centerX[idx];
                    if (cx == Integer.MAX_VALUE) {
                        RandomSource rng = this.aquiferRandom.at(gx, gy, gz);
                        cx = gx * X_SPACING + rng.nextInt(X_RANGE);
                        this.centerX[idx] = cx;
                        this.centerY[idx] = gy * Y_SPACING + rng.nextInt(Y_RANGE);
                        this.centerZ[idx] = gz * Z_SPACING + rng.nextInt(Z_RANGE);
                    }
                    int ddx = cx - wx;
                    int ddy = this.centerY[idx] - wy;
                    int ddz = this.centerZ[idx] - wz;
                    int dSq = ddx * ddx + ddy * ddy + ddz * ddz;
                    if (bestDist >= dSq) {
                        bestDist = dSq;
                        bestIdx = idx;
                    }
                }
            }
        }
        long meta1 = getAquiferMetaByIndex(bestIdx);
        return new AquiferProbe(state, sealed, metaLevel(meta1), metaIsLava(meta1));
    }

    /**
     * depth(x,y,z) = yClampedGradient(y, -64, 320, 1.5, -1.5) + offset(x,z).
     * Cache the y-independent offset(x,z) in the same 80×80 stamp grid as erosion.
     */
    private double computeDepth(int x, int y, int z) {
        double yGrad = Mth.clampedMap((double) y, -64.0, 320.0, 1.5, -1.5);
        int lx = x - this.erosionOriginX;
        int lz = z - this.erosionOriginZ;
        if ((lx | lz) >= 0
            && lx < VanillaCaveSampler.ChunkCaveScratch.AQUIFER_EROSION_SPAN
            && lz < VanillaCaveSampler.ChunkCaveScratch.AQUIFER_EROSION_SPAN) {
            int eIdx = lz * VanillaCaveSampler.ChunkCaveScratch.AQUIFER_EROSION_SPAN + lx;
            if (this.depthOffsetStamps[eIdx] == this.depthOffsetStamp) {
                return yGrad + this.depthOffsetVals[eIdx];
            }
            this.pointCtx.set(x, 0, z);
            double atY0 = this.depth.compute(this.pointCtx);
            double offset = atY0 - Mth.clampedMap(0.0, -64.0, 320.0, 1.5, -1.5);
            this.depthOffsetVals[eIdx] = offset;
            this.depthOffsetStamps[eIdx] = this.depthOffsetStamp;
            return yGrad + offset;
        }
        this.pointCtx.set(x, y, z);
        return this.depth.compute(this.pointCtx);
    }

    private int computeRandomizedFluidSurfaceLevel(int x, int y, int z, int maxSurfaceLevel) {
        int gx = Math.floorDiv(x, 16);
        int gy = Math.floorDiv(y, 40);
        int gz = Math.floorDiv(z, 16);
        int baseLevel = gy * 40 + 20;
        this.pointCtx.set(gx, gy, gz);
        double spread = this.fluidLevelSpreadNoise.compute(this.pointCtx) * 10.0;
        int offset = Mth.quantize(spread, 3);
        int target = baseLevel + offset;
        return Math.min(maxSurfaceLevel, target);
    }

    private boolean computeIsLava(int x, int y, int z, boolean globalLava, int surfaceLevel) {
        if (surfaceLevel == DimensionType.WAY_BELOW_MIN_Y) {
            return false;
        }
        if (globalLava) {
            return true;
        }
        if (surfaceLevel <= -10) {
            int gx = Math.floorDiv(x, 64);
            int gy = Math.floorDiv(y, 40);
            int gz = Math.floorDiv(z, 64);
            this.pointCtx.set(gx, gy, gz);
            double v = this.lavaNoise.compute(this.pointCtx);
            if (Math.abs(v) > 0.3) {
                return true;
            }
        }
        return false;
    }

    private static final class PointCtx implements DensityFunction.FunctionContext {
        private int x;
        private int y;
        private int z;

        void set(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public int blockX() {
            return x;
        }

        @Override
        public int blockY() {
            return y;
        }

        @Override
        public int blockZ() {
            return z;
        }
    }
}
