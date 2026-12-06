package com.ukgeo.worldgen;

import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.OverworldBiomeBuilder;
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
    private final int globalLavaLevel;
    private final SurfaceHeightLookup surfaceLookup;

    private final int minGridX;
    private final int minGridY;
    private final int minGridZ;
    private final int gridSizeX;
    private final int gridSizeZ;

    private final long[] centerCache;
    private final long[] fluidMetaCache;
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
        this.globalLavaLevel = Math.min(-54, seaLevelY);
        this.surfaceLookup = surfaceLookup;

        int chunkMaxX = chunkMinX + 15;
        int chunkMaxZ = chunkMinZ + 15;
        this.minGridX = Math.floorDiv(chunkMinX, X_SPACING) - 1;
        int maxGridX = Math.floorDiv(chunkMaxX, X_SPACING) + 1;
        this.gridSizeX = maxGridX - this.minGridX + 1;

        this.minGridY = Math.floorDiv(minY, Y_SPACING) - 1;
        int maxGridY = Math.floorDiv(minY + height, Y_SPACING) + 1;
        int gridSizeY = maxGridY - this.minGridY + 1;

        this.minGridZ = Math.floorDiv(chunkMinZ, Z_SPACING) - 1;
        int maxGridZ = Math.floorDiv(chunkMaxZ, Z_SPACING) + 1;
        this.gridSizeZ = maxGridZ - this.minGridZ + 1;

        int totalGrid = this.gridSizeX * gridSizeY * this.gridSizeZ;
        if (scratch.aquiferCenterPos.length < totalGrid) {
            scratch.aquiferCenterPos = new long[totalGrid];
            scratch.aquiferFluidMeta = new long[totalGrid];
        }
        this.centerCache = scratch.aquiferCenterPos;
        this.fluidMetaCache = scratch.aquiferFluidMeta;
        Arrays.fill(this.centerCache, 0, totalGrid, Long.MAX_VALUE);
        Arrays.fill(this.fluidMetaCache, 0, totalGrid, Long.MIN_VALUE);
    }

    boolean shouldScheduleFluidUpdate() {
        return shouldScheduleFluidUpdate;
    }

    boolean wasSealedByBarrier() {
        return sealedByBarrier;
    }

    /**
     * Evaluates the block state for a negative-density cave position {@code (wx, wy, wz)}.
     *
     * @return {@code AIR}, {@code WATER}, or {@code LAVA}, or {@code null} when an aquifer
     *         pressure barrier seals the block back to solid UKGeo rock.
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

        int gx0 = Math.floorDiv(wx - 5, X_SPACING);
        int gy0 = Math.floorDiv(wy + 1, Y_SPACING);
        int gz0 = Math.floorDiv(wz - 5, Z_SPACING);

        int dist1 = Integer.MAX_VALUE;
        int dist2 = Integer.MAX_VALUE;
        int dist3 = Integer.MAX_VALUE;
        long pos1 = 0L;
        long pos2 = 0L;
        long pos3 = 0L;

        for (int dx = 0; dx <= 1; dx++) {
            int gx = gx0 + dx;
            for (int dy = -1; dy <= 1; dy++) {
                int gy = gy0 + dy;
                for (int dz = 0; dz <= 1; dz++) {
                    int gz = gz0 + dz;
                    int idx = getIndex(gx, gy, gz);
                    long center = this.centerCache[idx];
                    if (center == Long.MAX_VALUE) {
                        RandomSource rng = this.aquiferRandom.at(gx, gy, gz);
                        center = BlockPos.asLong(
                            gx * X_SPACING + rng.nextInt(X_RANGE),
                            gy * Y_SPACING + rng.nextInt(Y_RANGE),
                            gz * Z_SPACING + rng.nextInt(Z_RANGE)
                        );
                        this.centerCache[idx] = center;
                    }
                    int rx = BlockPos.getX(center) - wx;
                    int ry = BlockPos.getY(center) - wy;
                    int rz = BlockPos.getZ(center) - wz;
                    int d2 = rx * rx + ry * ry + rz * rz;
                    if (dist1 >= d2) {
                        pos3 = pos2;
                        pos2 = pos1;
                        pos1 = center;
                        dist3 = dist2;
                        dist2 = dist1;
                        dist1 = d2;
                    } else if (dist2 >= d2) {
                        pos3 = pos2;
                        pos2 = center;
                        dist3 = dist2;
                        dist2 = d2;
                    } else if (dist3 >= d2) {
                        pos3 = center;
                        dist3 = d2;
                    }
                }
            }
        }

        long meta1 = getAquiferMeta(pos1);
        double sim12 = similarity(dist1, dist2);
        BlockState state1 = stateAt(meta1, wy);
        if (sim12 <= 0.0) {
            this.shouldScheduleFluidUpdate = sim12 >= FLOWING_UPDATE_SIMILARITY;
            return state1;
        }
        if (state1 == WATER && (wy - 1) < globalLavaLevel) {
            this.shouldScheduleFluidUpdate = true;
            return state1;
        }

        this.cachedBarrierValue = Double.NaN;
        long meta2 = getAquiferMeta(pos2);
        double p12 = sim12 * calculatePressure(wx, wy, wz, meta1, meta2);
        if (substance + p12 > 0.0) {
            this.shouldScheduleFluidUpdate = false;
            this.sealedByBarrier = true;
            return null;
        }

        long meta3 = getAquiferMeta(pos3);
        double sim13 = similarity(dist1, dist3);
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

    private int getIndex(int gx, int gy, int gz) {
        int ix = gx - this.minGridX;
        int iy = gy - this.minGridY;
        int iz = gz - this.minGridZ;
        return (iy * this.gridSizeZ + iz) * this.gridSizeX + ix;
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

    private long getAquiferMeta(long packedPos) {
        int x = BlockPos.getX(packedPos);
        int y = BlockPos.getY(packedPos);
        int z = BlockPos.getZ(packedPos);
        int idx = getIndex(Math.floorDiv(x, X_SPACING), Math.floorDiv(y, Y_SPACING), Math.floorDiv(z, Z_SPACING));
        long cached = this.fluidMetaCache[idx];
        if (cached != Long.MIN_VALUE) {
            return cached;
        }
        long computed = computeFluidMeta(x, y, z);
        this.fluidMetaCache[idx] = computed;
        return computed;
    }

    private long computeFluidMeta(int x, int y, int z) {
        boolean globalLava = y < globalLavaLevel;
        int globalLevel = globalLava ? globalLavaLevel : seaLevelY;

        int minSurfaceY = Integer.MAX_VALUE;
        int yPlus12 = y + 12;
        int yMinus12 = y - 12;
        boolean centerSubmerged = false;

        for (int[] offset : SURFACE_SAMPLING_OFFSETS_IN_CHUNKS) {
            int sx = x + SectionPos.sectionToBlockCoord(offset[0]);
            int sz = z + SectionPos.sectionToBlockCoord(offset[1]);
            int surfY = this.surfaceLookup.surfaceY(sx, sz);
            int k1 = surfY + 8;
            boolean isCenter = offset[0] == 0 && offset[1] == 0;
            if (isCenter && yMinus12 > k1) {
                return packMeta(globalLevel, globalLava);
            }
            boolean nearTop = yPlus12 > k1;
            if (nearTop || isCenter) {
                boolean globalFluidPresentAtK1 = k1 < seaLevelY;
                if (globalFluidPresentAtK1) {
                    if (isCenter) {
                        centerSubmerged = true;
                    }
                    if (nearTop) {
                        return packMeta(seaLevelY, false);
                    }
                }
            }
            if (surfY < minSurfaceY) {
                minSurfaceY = surfY;
            }
        }

        // Additional tight UKGeo valley probe so narrow gorges/hillsides (< 16 blocks) never leak water above ground.
        int minNearSurfaceY = minSurfaceY;
        for (int[] off : LOCAL_VALLEY_OFFSETS_BLOCKS) {
            int sy = this.surfaceLookup.surfaceY(x + off[0], z + off[1]);
            if (sy < minNearSurfaceY) {
                minNearSurfaceY = sy;
            }
        }
        int effectiveMaxSurface = minNearSurfaceY >= seaLevelY
            ? Math.min(minSurfaceY, minNearSurfaceY - 4)
            : minSurfaceY;

        int surfaceLevel = computeSurfaceLevel(x, y, z, globalLevel, effectiveMaxSurface, centerSubmerged);
        boolean isLava = computeIsLava(x, y, z, globalLava, surfaceLevel);
        return packMeta(surfaceLevel, isLava);
    }

    private int computeSurfaceLevel(int x, int y, int z, int globalFluidLevel, int maxSurfaceLevel, boolean fluidPresent) {
        this.pointCtx.set(x, y, z);
        double d0;
        double d1;
        if (OverworldBiomeBuilder.isDeepDarkRegion(this.erosion, this.depth, this.pointCtx)) {
            d0 = -1.0;
            d1 = -1.0;
        } else {
            int depthBelowCap = maxSurfaceLevel + 8 - y;
            double d2 = fluidPresent ? Mth.clampedMap((double) depthBelowCap, 0.0, 64.0, 1.0, 0.0) : 0.0;
            double floodedness = Mth.clamp(this.fluidLevelFloodednessNoise.compute(this.pointCtx), -1.0, 1.0);
            double d4 = Mth.map(d2, 1.0, 0.0, -0.3, 0.8);
            double d5 = Mth.map(d2, 1.0, 0.0, -0.8, 0.4);
            d0 = floodedness - d5;
            d1 = floodedness - d4;
        }

        if (d1 > 0.0) {
            // Cap sea-level flooding to maxSurfaceLevel when inland valleys dip below seaLevelY + 4
            return fluidPresent ? globalFluidLevel : Math.min(globalFluidLevel, maxSurfaceLevel);
        } else if (d0 > 0.0) {
            return computeRandomizedFluidSurfaceLevel(x, y, z, maxSurfaceLevel);
        } else {
            return DimensionType.WAY_BELOW_MIN_Y;
        }
    }

    private int computeRandomizedFluidSurfaceLevel(int x, int y, int z, int maxSurfaceLevel) {
        int gx = Math.floorDiv(x, 16);
        int gy = Math.floorDiv(y, 40);
        int gz = Math.floorDiv(z, 16);
        int baseLevel = gy * 40 + 20;
        this.pointCtx.set(gx, gy, gz);
        double spread = this.fluidLevelSpreadNoise.compute(this.pointCtx) * 10.0;
        int quantized = Mth.quantize(spread, 3);
        return Math.min(maxSurfaceLevel, baseLevel + quantized);
    }

    private boolean computeIsLava(int x, int y, int z, boolean globalLava, int surfaceLevel) {
        if (globalLava) {
            return true;
        }
        if (surfaceLevel <= -10 && surfaceLevel != DimensionType.WAY_BELOW_MIN_Y) {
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
        int x;
        int y;
        int z;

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
