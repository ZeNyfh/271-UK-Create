package com.ukgeo.worldgen;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * After jigsaw/structure placement, stretch solid foundations down to meet uneven DEM terrain
 * (vanilla Beardifier-like support columns; DEM worlds have no TerrainAdaptation beard).
 */
final class StructureFoundation {
    static final int MAX_DEPTH = 32;

    private StructureFoundation() {
    }

    /**
     * How many air cells below {@code startIdx} to fill before the first solid, capped at maxDepth.
     * {@code solidColumnTopDown[startIdx]} is the foundation cell (must be solid).
     * Returns 0 if already supported, or if no solid is found within maxDepth.
     */
    static int fillDepth(boolean[] solidColumnTopDown, int startIdx, int maxDepth) {
        if (startIdx < 0 || startIdx >= solidColumnTopDown.length || !solidColumnTopDown[startIdx]) {
            return 0;
        }
        int depth = 0;
        for (int i = startIdx + 1; i < solidColumnTopDown.length && depth < maxDepth; i++) {
            if (solidColumnTopDown[i]) {
                return depth;
            }
            depth++;
        }
        return 0;
    }

    static boolean isFoundationBlock(BlockState state) {
        if (state.isAir() || !state.getFluidState().isEmpty()) {
            return false;
        }
        return state.is(BlockTags.PLANKS)
            || state.is(Blocks.COBBLESTONE)
            || state.is(Blocks.MOSSY_COBBLESTONE)
            || state.is(Blocks.STONE)
            || state.is(Blocks.STONE_BRICKS)
            || state.is(Blocks.MOSSY_STONE_BRICKS)
            || state.is(Blocks.SMOOTH_STONE)
            || state.is(Blocks.SANDSTONE)
            || state.is(Blocks.CUT_SANDSTONE)
            || state.is(Blocks.SMOOTH_SANDSTONE)
            || state.is(Blocks.DIRT)
            || state.is(Blocks.COARSE_DIRT)
            || state.is(Blocks.ROOTED_DIRT)
            || state.is(Blocks.PACKED_MUD)
            || state.is(Blocks.MUD_BRICKS)
            || state.is(Blocks.WHITE_TERRACOTTA)
            || state.is(Blocks.TERRACOTTA)
            || state.is(Blocks.ORANGE_TERRACOTTA)
            || state.is(Blocks.RED_SANDSTONE)
            || state.is(Blocks.CUT_RED_SANDSTONE)
            || state.is(Blocks.SMOOTH_RED_SANDSTONE);
    }

    static void stretchUnderStart(WorldGenLevel level, ChunkAccess chunk, StructureStart start) {
        if (start == StructureStart.INVALID_START || !start.isValid()) {
            return;
        }
        BoundingBox box = start.getBoundingBox();
        int chunkMinX = chunk.getPos().getMinBlockX();
        int chunkMinZ = chunk.getPos().getMinBlockZ();
        int minX = Math.max(box.minX(), chunkMinX);
        int maxX = Math.min(box.maxX(), chunkMinX + 15);
        int minZ = Math.max(box.minZ(), chunkMinZ);
        int maxZ = Math.min(box.maxZ(), chunkMinZ + 15);
        if (minX > maxX || minZ > maxZ) {
            return;
        }
        int buildMinY = chunk.getMinBuildHeight();
        int scanMinY = Math.max(box.minY(), buildMinY);
        int scanMaxY = Math.min(box.maxY(), chunk.getMaxBuildHeight() - 1);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                stretchColumn(level, cursor, x, z, scanMinY, scanMaxY, buildMinY);
            }
        }
    }

    private static void stretchColumn(
        WorldGenLevel level,
        BlockPos.MutableBlockPos cursor,
        int x,
        int z,
        int scanMinY,
        int scanMaxY,
        int buildMinY
    ) {
        // Lowest foundation in the piece with air below — one pillar per column.
        for (int y = scanMinY; y <= scanMaxY; y++) {
            BlockState state = level.getBlockState(cursor.set(x, y, z));
            if (!isFoundationBlock(state)) {
                continue;
            }
            BlockState below = level.getBlockState(cursor.set(x, y - 1, z));
            if (!below.isAir()) {
                continue;
            }
            int gap = 0;
            int solidY = Integer.MIN_VALUE;
            for (int dy = 1; dy <= MAX_DEPTH; dy++) {
                int probeY = y - dy;
                if (probeY < buildMinY) {
                    break;
                }
                BlockState probe = level.getBlockState(cursor.set(x, probeY, z));
                if (probe.isAir()) {
                    gap++;
                    continue;
                }
                if (!probe.getFluidState().isEmpty()) {
                    gap = 0;
                    break;
                }
                solidY = probeY;
                break;
            }
            if (gap <= 0 || solidY == Integer.MIN_VALUE) {
                return;
            }
            for (int fillY = y - 1; fillY > solidY; fillY--) {
                level.setBlock(cursor.set(x, fillY, z), state, 2);
            }
            return;
        }
    }
}
