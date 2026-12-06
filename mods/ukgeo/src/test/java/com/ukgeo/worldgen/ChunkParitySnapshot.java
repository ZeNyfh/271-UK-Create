package com.ukgeo.worldgen;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;

/**
 * Stage-by-stage deterministic parity snapshot for UKGeo chunks.
 * Captures plan columns, ore placements, all quart-Y biomes, all block states across all
 * sections (using an explicit deterministic palette independent of NeoForge GameData IDs),
 * heightmaps, fluid counts, and boundary-fluid counts with first-difference diagnostics.
 */
final class ChunkParitySnapshot {
    final ChunkPos pos;
    final String planDigest;
    final String[] columnSummary;
    final String[] biomeIds;
    final int[] heightmapWorldSurface;
    final int[] heightmapOceanFloor;
    final List<BlockState> blockPalette;
    final List<String> blockPaletteNames;
    final int[] blockStateIds;
    final int minY;
    final int genDepth;
    final int airBlocks;
    final int waterBlocks;
    final int lavaBlocks;
    final int boundaryFluidBlocks;
    final String blockDigest;
    final String biomeDigest;
    final String fullDigest;

    private ChunkParitySnapshot(
        ChunkPos pos,
        String planDigest,
        String[] columnSummary,
        String[] biomeIds,
        int[] heightmapWorldSurface,
        int[] heightmapOceanFloor,
        List<BlockState> blockPalette,
        List<String> blockPaletteNames,
        int[] blockStateIds,
        int minY,
        int genDepth,
        int airBlocks,
        int waterBlocks,
        int lavaBlocks,
        int boundaryFluidBlocks,
        String blockDigest,
        String biomeDigest,
        String fullDigest
    ) {
        this.pos = pos;
        this.planDigest = planDigest;
        this.columnSummary = columnSummary;
        this.biomeIds = biomeIds;
        this.heightmapWorldSurface = heightmapWorldSurface;
        this.heightmapOceanFloor = heightmapOceanFloor;
        this.blockPalette = blockPalette;
        this.blockPaletteNames = blockPaletteNames;
        this.blockStateIds = blockStateIds;
        this.minY = minY;
        this.genDepth = genDepth;
        this.airBlocks = airBlocks;
        this.waterBlocks = waterBlocks;
        this.lavaBlocks = lavaBlocks;
        this.boundaryFluidBlocks = boundaryFluidBlocks;
        this.blockDigest = blockDigest;
        this.biomeDigest = biomeDigest;
        this.fullDigest = fullDigest;
    }

    static ChunkParitySnapshot capture(
        UkGeoVegetationBiomeSource biomeSource,
        ChunkTerrainPlanner.Plan plan,
        ChunkAccess chunk
    ) {
        ChunkPos pos = chunk.getPos();
        int minY = chunk.getMinBuildHeight();
        int genDepth = chunk.getHeight();
        int maxY = chunk.getMaxBuildHeight() - 1;

        MessageDigest planMd = sha256();
        String[] cols = new String[256];
        if (plan != null) {
            for (int i = 0; i < 256; i++) {
                ChunkTerrainPlanner.ColumnPlan c = plan.columns()[i];
                UkGeoChunkGenerator.RiverShape r = c.river();
                String s = "%d,%d,%d,%b,%b,%b,%b,%d,%d,%s,%b,%d,%s,%s,%b".formatted(
                    c.originalSurfaceY(),
                    c.terrainTop(),
                    c.columnTop(),
                    c.steep(),
                    c.coastalBeach(),
                    r.hasWater(),
                    r.influenced(),
                    r.terrainSurfaceY(),
                    r.waterSurfaceY(),
                    BuiltInRegistries.BLOCK.getKey(r.floorMaterial().getBlock()),
                    r.lake(),
                    c.vegetationClass(),
                    BuiltInRegistries.BLOCK.getKey(c.surfaceRock().getBlock()),
                    BuiltInRegistries.BLOCK.getKey(c.exposedSurfaceRock().getBlock()),
                    c.hasHeightData()
                );
                cols[i] = s;
                updateUtf8(planMd, s);
            }
            for (ChunkTerrainPlanner.OrePlacement ore : plan.orePlacements()) {
                String os = "%d,%d,%d,%s".formatted(ore.localX(), ore.y(), ore.localZ(), stateName(ore.state()));
                updateUtf8(planMd, os);
            }
        }
        String planDigest = HexFormat.of().formatHex(planMd.digest());

        int quartMinY = minY >> 2;
        int quartCountY = genDepth >> 2;
        int quartChunkX = pos.getMinBlockX() >> 2;
        int quartChunkZ = pos.getMinBlockZ() >> 2;
        String[] biomeIds = new String[4 * quartCountY * 4];
        MessageDigest biomeMd = sha256();
        Climate.Sampler emptySampler = Climate.empty();
        int bi = 0;
        for (int qyIdx = 0; qyIdx < quartCountY; qyIdx++) {
            int qy = quartMinY + qyIdx;
            for (int qz = 0; qz < 4; qz++) {
                for (int qx = 0; qx < 4; qx++) {
                    Holder<Biome> holder = biomeSource.getNoiseBiome(quartChunkX + qx, qy, quartChunkZ + qz, emptySampler);
                    String id = holder.unwrapKey().map(k -> k.location().toString()).orElse("<direct>");
                    biomeIds[bi++] = id;
                    updateUtf8(biomeMd, id);
                }
            }
        }
        String biomeDigest = HexFormat.of().formatHex(biomeMd.digest());

        Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        Heightmap oceanFloor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        int[] hmWorld = new int[256];
        int[] hmOcean = new int[256];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                hmWorld[z * 16 + x] = worldSurface.getFirstAvailable(x, z);
                hmOcean[z * 16 + x] = oceanFloor.getFirstAvailable(x, z);
            }
        }

        int totalBlocks = genDepth * 256;
        int[] stateIds = new int[totalBlocks];
        IdentityHashMap<BlockState, Integer> stateToId = new IdentityHashMap<>(64);
        List<BlockState> palette = new ArrayList<>(64);
        List<String> paletteNames = new ArrayList<>(64);
        int air = 0;
        int water = 0;
        int lava = 0;
        int sections = chunk.getSectionsCount();
        ByteBuffer intBuf = ByteBuffer.allocate(4096 * 4).order(ByteOrder.LITTLE_ENDIAN);
        MessageDigest blockMd = sha256();
        for (int sIdx = 0; sIdx < sections; sIdx++) {
            LevelChunkSection section = chunk.getSection(sIdx);
            int baseY = minY + (sIdx << 4);
            intBuf.clear();
            for (int ly = 0; ly < 16; ly++) {
                int y = baseY + ly;
                int yOff = (y - minY) * 256;
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        BlockState state = section.getBlockState(lx, ly, lz);
                        Integer existing = stateToId.get(state);
                        int id;
                        if (existing != null) {
                            id = existing;
                        } else {
                            id = palette.size();
                            stateToId.put(state, id);
                            palette.add(state);
                            paletteNames.add(stateName(state));
                        }
                        stateIds[yOff + lz * 16 + lx] = id;
                        intBuf.putInt(id);
                        if (state.isAir()) {
                            air++;
                        } else if (state.getFluidState().is(Fluids.WATER)) {
                            water++;
                        } else if (state.getFluidState().is(Fluids.LAVA)) {
                            lava++;
                        }
                    }
                }
            }
            blockMd.update(intBuf.array(), 0, 4096 * 4);
        }
        for (String name : paletteNames) {
            updateUtf8(blockMd, name);
        }
        String blockDigest = HexFormat.of().formatHex(blockMd.digest());

        int boundary = 0;
        int fluidMaxY = Math.min(maxY, Math.max(68, 96));
        int[][] offsets = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                for (int y = minY; y <= fluidMaxY; y++) {
                    int id = stateIds[(y - minY) * 256 + lz * 16 + lx];
                    BlockState st = palette.get(id);
                    boolean w = st.getFluidState().is(Fluids.WATER);
                    boolean l = st.getFluidState().is(Fluids.LAVA);
                    if (!w && !l) continue;
                    boolean isBound = false;
                    for (int[] off : offsets) {
                        int nx = lx + off[0];
                        int ny = y + off[1];
                        int nz = lz + off[2];
                        if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16 || ny < minY || ny > maxY) {
                            isBound = true;
                            break;
                        }
                        BlockState nst = palette.get(stateIds[(ny - minY) * 256 + nz * 16 + nx]);
                        if (nst.isAir() || (w && nst.getFluidState().is(Fluids.LAVA)) || (!w && nst.getFluidState().is(Fluids.WATER))) {
                            isBound = true;
                            break;
                        }
                    }
                    if (isBound) {
                        boundary++;
                    }
                }
            }
        }

        MessageDigest fullMd = sha256();
        updateUtf8(fullMd, planDigest);
        updateUtf8(fullMd, biomeDigest);
        updateUtf8(fullMd, blockDigest);
        updateUtf8(fullMd, Arrays.toString(hmWorld));
        updateUtf8(fullMd, Arrays.toString(hmOcean));
        updateUtf8(fullMd, Integer.toString(boundary));
        String fullDigest = HexFormat.of().formatHex(fullMd.digest());

        return new ChunkParitySnapshot(
            pos, planDigest, cols, biomeIds, hmWorld, hmOcean,
            List.copyOf(palette), List.copyOf(paletteNames), stateIds,
            minY, genDepth, air, water, lava, boundary, blockDigest, biomeDigest, fullDigest
        );
    }

    static List<String> diff(ChunkParitySnapshot expected, ChunkParitySnapshot actual) {
        List<String> diffs = new ArrayList<>();
        if (!expected.pos.equals(actual.pos)) {
            diffs.add("chunkPos expected=" + expected.pos + " actual=" + actual.pos);
            return diffs;
        }
        if (!expected.planDigest.equals(actual.planDigest)) {
            for (int i = 0; i < 256; i++) {
                if (!String.valueOf(expected.columnSummary[i]).equals(String.valueOf(actual.columnSummary[i]))) {
                    diffs.add("planColumn lx=" + (i & 15) + " lz=" + (i >> 4)
                        + " expected=" + expected.columnSummary[i] + " actual=" + actual.columnSummary[i]);
                    break;
                }
            }
            if (diffs.isEmpty()) {
                diffs.add("planOrePlacements digest mismatch expected=" + expected.planDigest + " actual=" + actual.planDigest);
            }
        }
        if (!expected.biomeDigest.equals(actual.biomeDigest)) {
            int quartCountY = expected.genDepth >> 2;
            int quartMinY = expected.minY >> 2;
            outer:
            for (int qyIdx = 0; qyIdx < quartCountY; qyIdx++) {
                for (int qz = 0; qz < 4; qz++) {
                    for (int qx = 0; qx < 4; qx++) {
                        int idx = (qyIdx * 4 + qz) * 4 + qx;
                        if (!expected.biomeIds[idx].equals(actual.biomeIds[idx])) {
                            diffs.add("biome qx=" + qx + " qy=" + (quartMinY + qyIdx) + " qz=" + qz
                                + " expected=" + expected.biomeIds[idx] + " actual=" + actual.biomeIds[idx]);
                            break outer;
                        }
                    }
                }
            }
        }
        if (!Arrays.equals(expected.heightmapWorldSurface, actual.heightmapWorldSurface)) {
            for (int i = 0; i < 256; i++) {
                if (expected.heightmapWorldSurface[i] != actual.heightmapWorldSurface[i]) {
                    diffs.add("heightmap WORLD_SURFACE_WG lx=" + (i & 15) + " lz=" + (i >> 4)
                        + " expected=" + expected.heightmapWorldSurface[i] + " actual=" + actual.heightmapWorldSurface[i]);
                    break;
                }
            }
        }
        if (!Arrays.equals(expected.heightmapOceanFloor, actual.heightmapOceanFloor)) {
            for (int i = 0; i < 256; i++) {
                if (expected.heightmapOceanFloor[i] != actual.heightmapOceanFloor[i]) {
                    diffs.add("heightmap OCEAN_FLOOR_WG lx=" + (i & 15) + " lz=" + (i >> 4)
                        + " expected=" + expected.heightmapOceanFloor[i] + " actual=" + actual.heightmapOceanFloor[i]);
                    break;
                }
            }
        }
        if (!expected.blockDigest.equals(actual.blockDigest)) {
            int shown = 0;
            for (int i = 0; i < expected.blockStateIds.length && shown < 5; i++) {
                String expName = expected.blockPaletteNames.get(expected.blockStateIds[i]);
                String actName = actual.blockPaletteNames.get(actual.blockStateIds[i]);
                if (!expName.equals(actName)) {
                    int y = expected.minY + (i / 256);
                    int rem = i % 256;
                    int lz = rem / 16;
                    int lx = rem % 16;
                    diffs.add("block lx=" + lx + " y=" + y + " lz=" + lz
                        + " expected=" + expName + " actual=" + actName);
                    shown++;
                }
            }
        }
        if (expected.boundaryFluidBlocks != actual.boundaryFluidBlocks) {
            diffs.add("boundaryFluidBlocks expected=" + expected.boundaryFluidBlocks + " actual=" + actual.boundaryFluidBlocks);
        }
        return diffs;
    }

    String summaryLine() {
        return "%s full=%s plan=%s biome=%s block=%s air=%d water=%d lava=%d fluidBound=%d".formatted(
            pos,
            fullDigest.substring(0, 12),
            planDigest.substring(0, 12),
            biomeDigest.substring(0, 12),
            blockDigest.substring(0, 12),
            airBlocks,
            waterBlocks,
            lavaBlocks,
            boundaryFluidBlocks
        );
    }

    private static String stateName(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()) + (state.getValues().isEmpty() ? "" : state.getValues().toString());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void updateUtf8(MessageDigest md, String s) {
        md.update(s.getBytes(StandardCharsets.UTF_8));
        md.update((byte) '\n');
    }
}
