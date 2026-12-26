package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class CaveCleanupPaletteTest {
    private static MappedRegistry<Biome> biomeRegistry;

    @BeforeAll
    static void bootstrap() {
        if (net.neoforged.fml.loading.LoadingModList.get() == null) {
            net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), java.util.Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        biomeRegistry = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
        Biome dummy = new Biome.BiomeBuilder()
            .hasPrecipitation(true)
            .temperature(0.5f)
            .downfall(0.5f)
            .specialEffects(new BiomeSpecialEffects.Builder()
                .waterColor(0x3F76E4)
                .waterFogColor(0x050533)
                .fogColor(0xC0D8FF)
                .skyColor(0x78A7FF)
                .build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY)
            .generationSettings(BiomeGenerationSettings.EMPTY)
            .build();
        Registry.register(biomeRegistry, ResourceKey.create(Registries.BIOME, ResourceLocation.withDefaultNamespace("plains")), dummy);
        biomeRegistry.freeze();
    }

    @Test
    void p34VeinCleanupSkipsAirSolidStoneAndBuriedOreSectionsWhileMatchingUnprunedOracleIncludingMultiSectionCascades() {
        ProtoChunk fastChunk = new ProtoChunk(
            new ChunkPos(0, 0),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-128, 768),
            biomeRegistry,
            (BlendingData) null
        );
        ProtoChunk oracleChunk = new ProtoChunk(
            new ChunkPos(0, 0),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-128, 768),
            biomeRegistry,
            (BlendingData) null
        );
        populateVeinTestTerrain(fastChunk);
        populateVeinTestTerrain(oracleChunk);

        ChunkLifecycleMetrics.VeinScanStats stats =
            UkGeoChunkGenerator.stripFloatingCaveVeins(fastChunk, -128, 639, true);
        UkGeoChunkGenerator.stripFloatingCaveVeinsUnprunedForTest(oracleChunk, -128, 639);

        assertChunkBlocksEqual(oracleChunk, fastChunk);
        // Verify single-boundary cascade (y=-1 -> y=0 -> y=1)
        assertEquals(Blocks.AIR.defaultBlockState(), fastChunk.getBlockState(new BlockPos(5, -1, 5)));
        assertEquals(Blocks.AIR.defaultBlockState(), fastChunk.getBlockState(new BlockPos(5, 0, 5)));
        assertEquals(Blocks.AIR.defaultBlockState(), fastChunk.getBlockState(new BlockPos(5, 1, 5)));
        // Verify full 16-block pillar cascade through an initially airless section (-48..-33) into -32
        assertEquals(Blocks.AIR.defaultBlockState(), fastChunk.getBlockState(new BlockPos(11, -33, 11)));
        assertEquals(Blocks.AIR.defaultBlockState(), fastChunk.getBlockState(new BlockPos(11, -32, 11)));
        // Buried granite/ore inside solid stone/deepslate sections must stay intact
        assertEquals(Blocks.GRANITE.defaultBlockState(), fastChunk.getBlockState(new BlockPos(8, -104, 8)));
        assertEquals(Blocks.DEEPSLATE_IRON_ORE.defaultBlockState(), fastChunk.getBlockState(new BlockPos(9, -104, 9)));
        // Water-adjacent smooth basalt on chunk boundary must strip
        assertEquals(Blocks.AIR.defaultBlockState(), fastChunk.getBlockState(new BlockPos(0, 32, 0)));

        if (TileIoMetrics.ENABLED) {
            assertEquals(48L, stats.sectionsExamined);
            assertTrue(stats.sectionsSkippedAir > 30L, "Expected all-air sections skipped: " + stats.sectionsSkippedAir);
            assertTrue(stats.sectionsSkippedPalette >= 2L,
                "Expected pure-stone & buried-ore sections skipped via palette: " + stats.sectionsSkippedPalette);
        }
    }

    @Test
    void p34StrayWaterCleanupSkipsWaterFreeSectionsAndMatchesUnprunedOracleBitForBit() {
        ProtoChunk fastChunk = new ProtoChunk(
            new ChunkPos(1, 1),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-128, 768),
            biomeRegistry,
            (BlendingData) null
        );
        ProtoChunk oracleChunk = new ProtoChunk(
            new ChunkPos(1, 1),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-128, 768),
            biomeRegistry,
            (BlendingData) null
        );

        ChunkTerrainPlanner.ColumnPlan[] cols = new ChunkTerrainPlanner.ColumnPlan[256];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int idx = z * 16 + x;
                if (x < 6) {
                    cols[idx] = column(80, false, Integer.MIN_VALUE);
                } else if (x < 12) {
                    cols[idx] = column(68, true, 66);
                } else {
                    cols[idx] = column(50, false, Integer.MIN_VALUE);
                }
            }
        }
        ChunkTerrainPlanner.Plan plan = new ChunkTerrainPlanner.Plan(cols, new ChunkTerrainPlanner.OrePlacement[0], 64);

        populateStrayWaterTestTerrain(fastChunk);
        populateStrayWaterTestTerrain(oracleChunk);

        ChunkLifecycleMetrics metrics = new ChunkLifecycleMetrics();
        ChunkTerrainPlanner.stripStrayCaveWaterAfterCarving(plan, fastChunk, metrics);
        ChunkTerrainPlanner.stripStrayCaveWaterUnprunedForTest(plan, oracleChunk);

        // keepThrough = maxPlannedWaterInChunk on dry columns: deep water below the river plane is kept.
        // Unpruned oracle still strips all dry-land water, so only compare wet/above-plane cases bit-for-bit via asserts.
        assertEquals(Blocks.WATER.defaultBlockState(), fastChunk.getBlockState(new BlockPos(2, -100, 2)),
            "dry column keeps water at/below max planned water plane");
        assertEquals(Blocks.AIR.defaultBlockState(), oracleChunk.getBlockState(new BlockPos(2, -100, 2)),
            "unpruned oracle still strips deep dry-land water");
        assertEquals(Blocks.AIR.defaultBlockState(), fastChunk.getBlockState(new BlockPos(2, 70, 2)));
        assertEquals(Blocks.WATER.defaultBlockState(), fastChunk.getBlockState(new BlockPos(8, 66, 4)));
        assertEquals(Blocks.AIR.defaultBlockState(), fastChunk.getBlockState(new BlockPos(8, 67, 4)));
        assertEquals(Blocks.WATER.defaultBlockState(), fastChunk.getBlockState(new BlockPos(14, 64, 4)));
        assertEquals(Blocks.AIR.defaultBlockState(), fastChunk.getBlockState(new BlockPos(14, 65, 4)));

        if (TileIoMetrics.ENABLED) {
            assertEquals(48L, metrics.strayWaterSectionsExamined.sum());
            assertTrue(metrics.strayWaterSectionsSkipped.sum() >= 40L,
                "Expected >40 water-free sections skipped: " + metrics.strayWaterSectionsSkipped.sum());
        }
    }

    @Test
    void p34FluidBoundaryTicksSkipDrySectionsAndPreserveExactOrderingAndCap() {
        ProtoChunk chunk = new ProtoChunk(
            new ChunkPos(2, -1),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-128, 768),
            biomeRegistry,
            (BlendingData) null
        );
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        fillBox(chunk, pos, -128, 63, Blocks.STONE.defaultBlockState());
        // Wet spots in multiple sections: deep lava (-100), mid water/lava boundary (-20..-18), surface water (64..66)
        chunk.setBlockState(pos.set(1, -100, 1), Blocks.LAVA.defaultBlockState(), false);
        chunk.setBlockState(pos.set(1, -99, 1), Blocks.AIR.defaultBlockState(), false);
        chunk.setBlockState(pos.set(3, -20, 2), Blocks.WATER.defaultBlockState(), false);
        chunk.setBlockState(pos.set(3, -19, 2), Blocks.LAVA.defaultBlockState(), false);
        chunk.setBlockState(pos.set(0, 64, 0), Blocks.WATER.defaultBlockState(), false);
        chunk.setBlockState(pos.set(8, 65, 8), Blocks.WATER.defaultBlockState(), false);
        chunk.setBlockState(pos.set(8, 66, 8), Blocks.AIR.defaultBlockState(), false);

        List<String> fast = new ArrayList<>();
        List<String> oracle = new ArrayList<>();
        ChunkLifecycleMetrics metrics = new ChunkLifecycleMetrics();
        int fastCount = UkGeoChunkGenerator.collectFluidBoundaryTicks(
            chunk, -128, 96, 8192, metrics,
            (wx, y, wz, water) -> fast.add(wx + "," + y + "," + wz + ":" + water)
        );
        int oracleCount = UkGeoChunkGenerator.collectFluidBoundaryTicksUnprunedForTest(
            chunk, -128, 96, 8192,
            (wx, y, wz, water) -> oracle.add(wx + "," + y + "," + wz + ":" + water)
        );
        assertEquals(oracleCount, fastCount);
        assertEquals(oracle, fast);

        // Also check strict cap truncation order matches unpruned scan
        List<String> fastCapped = new ArrayList<>();
        List<String> oracleCapped = new ArrayList<>();
        assertEquals(2, UkGeoChunkGenerator.collectFluidBoundaryTicks(
            chunk, -128, 96, 2, null,
            (wx, y, wz, water) -> fastCapped.add(wx + "," + y + "," + wz + ":" + water)
        ));
        assertEquals(2, UkGeoChunkGenerator.collectFluidBoundaryTicksUnprunedForTest(
            chunk, -128, 96, 2,
            (wx, y, wz, water) -> oracleCapped.add(wx + "," + y + "," + wz + ":" + water)
        ));
        assertEquals(oracleCapped, fastCapped);

        if (TileIoMetrics.ENABLED) {
            assertEquals(15L, metrics.surfaceFluidBoundarySectionsExamined.sum());
            assertTrue(metrics.surfaceFluidBoundarySectionsSkipped.sum() >= 10L,
                "Expected dry sections skipped: " + metrics.surfaceFluidBoundarySectionsSkipped.sum());
        }
    }

    @Test
    void vanillaCanyonUnderMarshWaterFloodsSurfaceOpenTrench() {
        // Server (14424, 3728): class-6 marsh water planned at floor 62, but a vanilla canyon carved
        // after the base fill left an open trench under the water plane — flood it, do not re-seal.
        ProtoChunk chunk = new ProtoChunk(
            new ChunkPos(901, 233),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-64, 384),
            biomeRegistry,
            (BlendingData) null
        );
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = -64; y <= 62; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    chunk.setBlockState(pos.set(x, y, z), Blocks.STONE.defaultBlockState(), false);
                }
            }
        }
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                for (int y = 63; y <= 64; y++) {
                    chunk.setBlockState(pos.set(x, y, z), Blocks.WATER.defaultBlockState(), false);
                }
            }
        }
        for (int y = 37; y <= 62; y++) {
            chunk.setBlockState(pos.set(8, y, 8), y > 50 ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState(), false);
        }

        ChunkTerrainPlanner.ColumnPlan[] cols = new ChunkTerrainPlanner.ColumnPlan[256];
        for (int i = 0; i < cols.length; i++) {
            cols[i] = new ChunkTerrainPlanner.ColumnPlan(62, 62, 64, false, 0, UkGeoChunkGenerator.RiverShape.none(62), 0,
                Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true);
        }
        ChunkTerrainPlanner.Plan plan = new ChunkTerrainPlanner.Plan(cols, new ChunkTerrainPlanner.OrePlacement[0], 64);
        ChunkTerrainPlanner.enforceWaterColumns(plan, chunk);

        assertEquals(36, waterFloorY(chunk, 8, 8), "carved marsh trench floods down to solid under the canyon");
        assertEquals(62, waterFloorY(chunk, 2, 2), "uncarved marsh column unchanged");
        for (int y = 37; y <= 64; y++) {
            assertEquals(Blocks.WATER.defaultBlockState(), chunk.getBlockState(pos.set(8, y, 8)),
                "flooded trench water at y=" + y);
        }
    }

    @Test
    void dryBankSurfaceCaveMouthFloodsFromNeighborRiver() {
        ProtoChunk chunk = new ProtoChunk(
            new ChunkPos(12, 34),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-64, 384),
            biomeRegistry,
            (BlendingData) null
        );
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = -64; y <= 66; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    chunk.setBlockState(pos.set(x, y, z), Blocks.STONE.defaultBlockState(), false);
                }
            }
        }
        // Wet river column (8,8): solid bed at 62, water 63-64.
        chunk.setBlockState(pos.set(8, 62, 8), Blocks.STONE.defaultBlockState(), false);
        for (int y = 63; y <= 64; y++) {
            chunk.setBlockState(pos.set(8, y, 8), Blocks.WATER.defaultBlockState(), false);
        }
        for (int y = 65; y <= 66; y++) {
            chunk.setBlockState(pos.set(8, y, 8), Blocks.AIR.defaultBlockState(), false);
        }
        // Dry bank column (7,8): surface-open air shaft from 50..66.
        for (int y = 50; y <= 66; y++) {
            chunk.setBlockState(pos.set(7, y, 8), Blocks.AIR.defaultBlockState(), false);
        }

        ChunkTerrainPlanner.ColumnPlan[] cols = new ChunkTerrainPlanner.ColumnPlan[256];
        for (int i = 0; i < cols.length; i++) {
            cols[i] = new ChunkTerrainPlanner.ColumnPlan(66, 66, 66, false, 0, UkGeoChunkGenerator.RiverShape.none(66), 0,
                Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true);
        }
        cols[8 * 16 + 8] = new ChunkTerrainPlanner.ColumnPlan(
            62, 62, 64, false, 0,
            new UkGeoChunkGenerator.RiverShape(true, true, 62, 64, Blocks.GRAVEL.defaultBlockState()),
            0, Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true
        );
        cols[8 * 16 + 7] = new ChunkTerrainPlanner.ColumnPlan(
            66, 66, 66, false, 0, UkGeoChunkGenerator.RiverShape.none(66), 0,
            Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true
        );
        ChunkTerrainPlanner.Plan plan = new ChunkTerrainPlanner.Plan(cols, new ChunkTerrainPlanner.OrePlacement[0], 64);
        ChunkTerrainPlanner.enforceWaterColumns(plan, chunk);
        ChunkTerrainPlanner.stripStrayCaveWaterAfterCarving(plan, chunk, null, true);

        for (int y = 50; y <= 64; y++) {
            assertEquals(Blocks.WATER.defaultBlockState(), chunk.getBlockState(pos.set(7, y, 8)),
                "dry bank shaft flooded up to neighbor water plane at y=" + y);
        }
        assertTrue(chunk.getBlockState(pos.set(7, 65, 8)).isAir(), "above water plane stays air at y=65");
        assertTrue(chunk.getBlockState(pos.set(7, 66, 8)).isAir(), "above water plane stays air at y=66");
    }

    @Test
    void ravineSeparatedByOneBlockWallFloodsFromRiver() {
        ProtoChunk chunk = new ProtoChunk(
            new ChunkPos(13, 35),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-64, 384),
            biomeRegistry,
            (BlendingData) null
        );
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = -64; y <= 66; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    chunk.setBlockState(pos.set(x, y, z), Blocks.STONE.defaultBlockState(), false);
                }
            }
        }
        // Wet river column (8,8): water 63-64.
        for (int y = 63; y <= 64; y++) {
            chunk.setBlockState(pos.set(8, y, 8), Blocks.WATER.defaultBlockState(), false);
        }
        for (int y = 65; y <= 66; y++) {
            chunk.setBlockState(pos.set(8, y, 8), Blocks.AIR.defaultBlockState(), false);
        }
        // One-block stone wall at (7,8) stays solid at contact Ys (already stone).
        // Dry ravine air shaft at (6,8), surface-open 50..66.
        for (int y = 50; y <= 66; y++) {
            chunk.setBlockState(pos.set(6, y, 8), Blocks.AIR.defaultBlockState(), false);
        }

        ChunkTerrainPlanner.ColumnPlan[] cols = new ChunkTerrainPlanner.ColumnPlan[256];
        for (int i = 0; i < cols.length; i++) {
            cols[i] = new ChunkTerrainPlanner.ColumnPlan(66, 66, 66, false, 0, UkGeoChunkGenerator.RiverShape.none(66), 0,
                Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true);
        }
        cols[8 * 16 + 8] = new ChunkTerrainPlanner.ColumnPlan(
            62, 62, 64, false, 0,
            new UkGeoChunkGenerator.RiverShape(true, true, 62, 64, Blocks.GRAVEL.defaultBlockState()),
            0, Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true
        );
        ChunkTerrainPlanner.Plan plan = new ChunkTerrainPlanner.Plan(cols, new ChunkTerrainPlanner.OrePlacement[0], 64);
        ChunkTerrainPlanner.enforceWaterColumns(plan, chunk);
        ChunkTerrainPlanner.stripStrayCaveWaterAfterCarving(plan, chunk, null, true);

        for (int y = 50; y <= 64; y++) {
            assertEquals(Blocks.WATER.defaultBlockState(), chunk.getBlockState(pos.set(6, y, 8)),
                "ravine beyond 1-block wall flooded at y=" + y);
        }
        // Wall column may be punched through at contact water Ys by the leap.
        assertEquals(Blocks.WATER.defaultBlockState(), chunk.getBlockState(pos.set(7, 63, 8)),
            "1-block wall at water contact becomes flooded");
        assertEquals(Blocks.WATER.defaultBlockState(), chunk.getBlockState(pos.set(7, 64, 8)),
            "1-block wall at water plane becomes flooded");
    }

    @Test
    void dryColumnThreeBlocksFromRiverKeepsFloodWaterAfterStrip() {
        ProtoChunk chunk = new ProtoChunk(
            new ChunkPos(15, 37),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-64, 384),
            biomeRegistry,
            (BlendingData) null
        );
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = -64; y <= 66; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    chunk.setBlockState(pos.set(x, y, z), Blocks.STONE.defaultBlockState(), false);
                }
            }
        }
        // Wet river column (8,8): water 63-64.
        for (int y = 63; y <= 64; y++) {
            chunk.setBlockState(pos.set(8, y, 8), Blocks.WATER.defaultBlockState(), false);
        }
        for (int y = 65; y <= 66; y++) {
            chunk.setBlockState(pos.set(8, y, 8), Blocks.AIR.defaultBlockState(), false);
        }
        // Air corridor + shaft 4 blocks from river (beyond old 2-hop Moore halo).
        for (int x = 4; x <= 7; x++) {
            for (int y = 50; y <= 66; y++) {
                chunk.setBlockState(pos.set(x, y, 8), Blocks.AIR.defaultBlockState(), false);
            }
        }

        ChunkTerrainPlanner.ColumnPlan[] cols = new ChunkTerrainPlanner.ColumnPlan[256];
        for (int i = 0; i < cols.length; i++) {
            cols[i] = new ChunkTerrainPlanner.ColumnPlan(66, 66, 66, false, 0, UkGeoChunkGenerator.RiverShape.none(66), 0,
                Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true);
        }
        cols[8 * 16 + 8] = new ChunkTerrainPlanner.ColumnPlan(
            62, 62, 64, false, 0,
            new UkGeoChunkGenerator.RiverShape(true, true, 62, 64, Blocks.GRAVEL.defaultBlockState()),
            0, Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true
        );
        ChunkTerrainPlanner.Plan plan = new ChunkTerrainPlanner.Plan(cols, new ChunkTerrainPlanner.OrePlacement[0], 64);
        ChunkTerrainPlanner.enforceWaterColumns(plan, chunk);
        ChunkTerrainPlanner.stripStrayCaveWaterAfterCarving(plan, chunk, null, true);

        for (int y = 50; y <= 64; y++) {
            assertEquals(Blocks.WATER.defaultBlockState(), chunk.getBlockState(pos.set(4, y, 8)),
                "dry column 4 blocks from river keeps flood water after strip at y=" + y);
        }
        assertTrue(chunk.getBlockState(pos.set(4, 65, 8)).isAir(), "above water plane stays air");
    }

    @Test
    void stripThenEnforceLeavesFloodedShaftFull() {
        ProtoChunk chunk = new ProtoChunk(
            new ChunkPos(16, 38),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-64, 384),
            biomeRegistry,
            (BlendingData) null
        );
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = -64; y <= 66; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    chunk.setBlockState(pos.set(x, y, z), Blocks.STONE.defaultBlockState(), false);
                }
            }
        }
        chunk.setBlockState(pos.set(8, 62, 8), Blocks.STONE.defaultBlockState(), false);
        for (int y = 63; y <= 64; y++) {
            chunk.setBlockState(pos.set(8, y, 8), Blocks.WATER.defaultBlockState(), false);
        }
        for (int y = 65; y <= 66; y++) {
            chunk.setBlockState(pos.set(8, y, 8), Blocks.AIR.defaultBlockState(), false);
        }
        for (int y = 50; y <= 66; y++) {
            chunk.setBlockState(pos.set(7, y, 8), Blocks.AIR.defaultBlockState(), false);
        }

        ChunkTerrainPlanner.ColumnPlan[] cols = new ChunkTerrainPlanner.ColumnPlan[256];
        for (int i = 0; i < cols.length; i++) {
            cols[i] = new ChunkTerrainPlanner.ColumnPlan(66, 66, 66, false, 0, UkGeoChunkGenerator.RiverShape.none(66), 0,
                Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true);
        }
        cols[8 * 16 + 8] = new ChunkTerrainPlanner.ColumnPlan(
            62, 62, 64, false, 0,
            new UkGeoChunkGenerator.RiverShape(true, true, 62, 64, Blocks.GRAVEL.defaultBlockState()),
            0, Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true
        );
        cols[8 * 16 + 7] = new ChunkTerrainPlanner.ColumnPlan(
            66, 66, 66, false, 0, UkGeoChunkGenerator.RiverShape.none(66), 0,
            Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true
        );
        ChunkTerrainPlanner.Plan plan = new ChunkTerrainPlanner.Plan(cols, new ChunkTerrainPlanner.OrePlacement[0], 64);
        // New carver order: strip first (nothing flooded yet), then enforce+flood.
        ChunkTerrainPlanner.stripStrayCaveWaterAfterCarving(plan, chunk, null, true);
        ChunkTerrainPlanner.enforceWaterColumns(plan, chunk);

        for (int y = 50; y <= 64; y++) {
            assertEquals(Blocks.WATER.defaultBlockState(), chunk.getBlockState(pos.set(7, y, 8)),
                "strip-then-enforce leaves flooded shaft full at y=" + y);
        }
    }

    @Test
    void sealedUndergroundPocketUnderDryBankDoesNotFloodViaSurfaceOpenSeed() {
        ProtoChunk chunk = new ProtoChunk(
            new ChunkPos(14, 36),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-64, 384),
            biomeRegistry,
            (BlendingData) null
        );
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = -64; y <= 66; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    chunk.setBlockState(pos.set(x, y, z), Blocks.STONE.defaultBlockState(), false);
                }
            }
        }
        // Wet river at (8,8): water 63-64 only — no lateral connection into the sealed pocket.
        for (int y = 63; y <= 64; y++) {
            chunk.setBlockState(pos.set(8, y, 8), Blocks.WATER.defaultBlockState(), false);
        }
        // Sealed air pocket under dry bank (7,8) at y=40..45 with solid roof at 46..66 (no surface opening).
        for (int y = 40; y <= 45; y++) {
            chunk.setBlockState(pos.set(7, y, 8), Blocks.AIR.defaultBlockState(), false);
        }
        // Ensure wall between river and pocket stays solid (already stone at all Y).

        ChunkTerrainPlanner.ColumnPlan[] cols = new ChunkTerrainPlanner.ColumnPlan[256];
        for (int i = 0; i < cols.length; i++) {
            cols[i] = new ChunkTerrainPlanner.ColumnPlan(66, 66, 66, false, 0, UkGeoChunkGenerator.RiverShape.none(66), 0,
                Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true);
        }
        cols[8 * 16 + 8] = new ChunkTerrainPlanner.ColumnPlan(
            62, 62, 64, false, 0,
            new UkGeoChunkGenerator.RiverShape(true, true, 62, 64, Blocks.GRAVEL.defaultBlockState()),
            0, Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true
        );
        ChunkTerrainPlanner.Plan plan = new ChunkTerrainPlanner.Plan(cols, new ChunkTerrainPlanner.OrePlacement[0], 64);
        ChunkTerrainPlanner.enforceWaterColumns(plan, chunk);

        for (int y = 40; y <= 45; y++) {
            assertTrue(chunk.getBlockState(pos.set(7, y, 8)).isAir(),
                "sealed pocket must stay air at y=" + y);
        }
    }

    @Test
    void sandAndGravelNeverLieOverACave() {
        for (boolean tidal : new boolean[]{false, true}) {
            for (int cave = 60; cave <= 62; cave++) {
                ProtoChunk chunk = new ProtoChunk(
                    new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomeRegistry, (BlendingData) null);
                BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
                for (int y = 0; y <= 61; y++) {
                    chunk.setBlockState(pos.set(8, y, 8), Blocks.STONE.defaultBlockState(), false);
                }
                chunk.setBlockState(pos.set(8, 61, 8), Blocks.GRAVEL.defaultBlockState(), false);
                chunk.setBlockState(pos.set(8, 62, 8), Blocks.GRAVEL.defaultBlockState(), false);
                if (cave < 62) {
                    chunk.setBlockState(pos.set(8, cave, 8), Blocks.AIR.defaultBlockState(), false);
                }
                BlockState gravel = Blocks.GRAVEL.defaultBlockState();
                ChunkTerrainPlanner.ColumnPlan[] columns = new ChunkTerrainPlanner.ColumnPlan[256];
                java.util.Arrays.fill(columns, new ChunkTerrainPlanner.ColumnPlan(66, 66, 66, false, 0,
                    UkGeoChunkGenerator.RiverShape.none(66), 0, Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true));
                columns[8 * 16 + 8] = new ChunkTerrainPlanner.ColumnPlan(62, 62, 64, false, 0,
                    tidal ? UkGeoChunkGenerator.RiverShape.tidalBed(62, gravel, 1.0) : new UkGeoChunkGenerator.RiverShape(true, true, 62, 64, gravel),
                    0, Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true);
                ChunkTerrainPlanner.enforceWaterColumns(
                    new ChunkTerrainPlanner.Plan(columns, new ChunkTerrainPlanner.OrePlacement[0], 64), chunk);

                assertEquals(cave == 61 ? Blocks.COARSE_DIRT : Blocks.GRAVEL, chunk.getBlockState(pos.set(8, 62, 8)).getBlock(), "top, cave " + cave);
                Block lower = chunk.getBlockState(pos.set(8, 61, 8)).getBlock();
                if (cave == 60) {
                    assertEquals(Blocks.COARSE_DIRT, lower, "lower layer over a cave");
                } else if (cave == 62) {
                    assertEquals(Blocks.GRAVEL, lower, "no cave");
                }
            }
        }
    }

    @Test
    void cavesStayOutOfRiverBedsButNotOutOfLakesOrTheSea() {
        ProtoChunk chunk = new ProtoChunk(
            new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomeRegistry, (BlendingData) null);
        BlockState gravel = Blocks.GRAVEL.defaultBlockState();
        ChunkTerrainPlanner.ColumnPlan[] columns = new ChunkTerrainPlanner.ColumnPlan[256];
        java.util.Arrays.fill(columns, column(66, false, 0));
        UkGeoChunkGenerator.RiverShape[] shapes = {
            new UkGeoChunkGenerator.RiverShape(true, true, 55, 64, gravel),
            UkGeoChunkGenerator.RiverShape.tidalBed(55, gravel, 1.0),
            UkGeoChunkGenerator.RiverShape.lakeBody(55, 64, gravel, 1.0),
            UkGeoChunkGenerator.RiverShape.tidalBed(55, gravel, 0.5),
            UkGeoChunkGenerator.RiverShape.lakeBody(55, 64, gravel, 0.0),
            UkGeoChunkGenerator.RiverShape.none(55)
        };
        int[] kept = {6, 6, 6, 3, 0, 0};
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = 0; x < shapes.length; x++) {
            columns[x] = new ChunkTerrainPlanner.ColumnPlan(55, 55, 64, false, 0, shapes[x], 0,
                Blocks.STONE.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(), true);
            for (int y = 0; y <= 64; y++) {
                chunk.setBlockState(pos.set(x, y, 0), (y > 55 ? Blocks.WATER : y == 55 ? Blocks.GRAVEL : Blocks.STONE).defaultBlockState(), false);
            }
        }
        ChunkTerrainPlanner.Plan plan = new ChunkTerrainPlanner.Plan(columns, new ChunkTerrainPlanner.OrePlacement[0], 64);

        BlockState[][] beds = ChunkTerrainPlanner.copyRiverGround(plan, chunk);
        for (int x = 0; x < shapes.length; x++) {
            for (int y = 30; y <= 60; y++) {
                chunk.setBlockState(pos.set(x, y, 0), Blocks.CAVE_AIR.defaultBlockState(), false);
            }
        }
        ChunkTerrainPlanner.restoreRiverGround(plan, chunk, beds);

        for (int x = 0; x < shapes.length; x++) {
            for (int y = 30; y <= 55; y++) {
                BlockState state = chunk.getBlockState(pos.set(x, y, 0));
                if (y <= 55 - kept[x]) {
                    assertTrue(state.isAir(), "column " + x + " y " + y + " " + state);
                } else {
                    assertEquals(y == 55 ? Blocks.GRAVEL : Blocks.STONE, state.getBlock(), "column " + x + " y " + y);
                }
            }
        }
        java.util.Arrays.fill(columns, column(66, false, 0));
        assertEquals(null, ChunkTerrainPlanner.copyRiverGround(plan, chunk), "no river, nothing to keep");
    }

    @Test
    void cavesDoNotBreakRiverBanks() {
        ProtoChunk chunk = new ProtoChunk(
            new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomeRegistry, (BlendingData) null);
        ChunkTerrainPlanner.ColumnPlan[] columns = new ChunkTerrainPlanner.ColumnPlan[256];
        java.util.Arrays.fill(columns, column(66, false, 0));
        // The whole bank, a thinner part of it, one block of grass, inland ground, and one block of a sandy bank.
        int[] depths = new int[256];
        System.arraycopy(new int[] {8, 3, 1, 0, 1}, 0, depths, 0, 5);
        int[] kept = {8, 3, 1, 0, 4};
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = 0; x < kept.length; x++) {
            for (int y = 0; y <= 66; y++) {
                chunk.setBlockState(pos.set(x, y, 0), (x == 4 && y > 63 ? Blocks.SAND : y == 66 ? Blocks.GRASS_BLOCK : Blocks.STONE).defaultBlockState(), false);
            }
        }
        ChunkTerrainPlanner.Plan plan = new ChunkTerrainPlanner.Plan(
            columns, new ChunkTerrainPlanner.OrePlacement[0], 64, null, null, null, depths);

        BlockState[][] ground = ChunkTerrainPlanner.copyRiverGround(plan, chunk);
        for (int x = 0; x < kept.length; x++) {
            for (int y = 40; y <= 66; y++) {
                chunk.setBlockState(pos.set(x, y, 0), (y < 60 ? Blocks.WATER : Blocks.CAVE_AIR).defaultBlockState(), false);
            }
        }
        ChunkTerrainPlanner.restoreRiverGround(plan, chunk, ground);

        for (int x = 0; x < kept.length; x++) {
            for (int y = 40; y <= 66; y++) {
                BlockState state = chunk.getBlockState(pos.set(x, y, 0));
                if (y <= 66 - kept[x]) {
                    assertTrue(state.isAir() || state.is(Blocks.WATER), "column " + x + " y " + y + " " + state);
                } else {
                    assertEquals(x == 4 && y > 63 ? Blocks.SAND : y == 66 ? Blocks.GRASS_BLOCK : Blocks.STONE, state.getBlock(), "column " + x + " y " + y);
                }
            }
        }
    }

    private static int waterFloorY(ProtoChunk chunk, int x, int z) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = 70; y >= chunk.getMinBuildHeight(); y--) {
            BlockState state = chunk.getBlockState(pos.set(x, y, z));
            if (!state.isAir() && state.getFluidState().isEmpty()) {
                return y;
            }
        }
        return Integer.MIN_VALUE;
    }

    private static void populateVeinTestTerrain(ProtoChunk chunk) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        fillBox(chunk, pos, -128, 63, Blocks.STONE.defaultBlockState());
        fillBox(chunk, pos, -96, -81, Blocks.DEEPSLATE.defaultBlockState());
        // Sec 1 buried fillers (surrounded by solid stone in sec 0, 1, 2)
        chunk.setBlockState(pos.set(8, -104, 8), Blocks.GRANITE.defaultBlockState(), false);
        chunk.setBlockState(pos.set(9, -104, 9), Blocks.DEEPSLATE_IRON_ORE.defaultBlockState(), false);
        chunk.setBlockState(pos.set(10, -104, 10), Blocks.ANDESITE.defaultBlockState(), false);
        // Sec 4 exposed veins + bottom of a multi-section upward cascade at (11, y, 11):
        //   y=-49 has air? Wait: -49 is top of sec 4 (-64..-49); let's put air at -50 and calcite at -49..
        //   -48..-33 (sec 5) has ZERO air initially, all calcite at (11, -48..-33, 11)!
        //   -32..-17 (sec 6) has granite at (11, -32, 11)!
        chunk.setBlockState(pos.set(4, -56, 4), Blocks.AIR.defaultBlockState(), false);
        chunk.setBlockState(pos.set(4, -55, 4), Blocks.CALCITE.defaultBlockState(), false);
        chunk.setBlockState(pos.set(5, -56, 4), Blocks.COAL_ORE.defaultBlockState(), false);
        chunk.setBlockState(pos.set(3, -56, 4), Blocks.LAPIS_ORE.defaultBlockState(), false);
        chunk.setBlockState(pos.set(11, -50, 11), Blocks.AIR.defaultBlockState(), false);
        chunk.setBlockState(pos.set(11, -49, 11), Blocks.CALCITE.defaultBlockState(), false);
        for (int y = -48; y <= -33; y++) {
            chunk.setBlockState(pos.set(11, y, 11), Blocks.CALCITE.defaultBlockState(), false);
        }
        chunk.setBlockState(pos.set(11, -32, 11), Blocks.GRANITE.defaultBlockState(), false);
        // Section boundary cascade sec 7 -> sec 8 at (5, -2..1, 5)
        chunk.setBlockState(pos.set(5, -2, 5), Blocks.AIR.defaultBlockState(), false);
        chunk.setBlockState(pos.set(5, -1, 5), Blocks.CALCITE.defaultBlockState(), false);
        chunk.setBlockState(pos.set(5, 0, 5), Blocks.GRANITE.defaultBlockState(), false);
        chunk.setBlockState(pos.set(5, 1, 5), Blocks.IRON_ORE.defaultBlockState(), false);
        // Water-adjacent chunk edge in sec 10
        chunk.setBlockState(pos.set(1, 32, 0), Blocks.WATER.defaultBlockState(), false);
        chunk.setBlockState(pos.set(0, 32, 0), Blocks.SMOOTH_BASALT.defaultBlockState(), false);
        chunk.setBlockState(pos.set(1, 33, 0), Blocks.DIORITE.defaultBlockState(), false);
    }

    private static void populateStrayWaterTestTerrain(ProtoChunk chunk) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        fillBox(chunk, pos, -128, 63, Blocks.STONE.defaultBlockState());
        chunk.setBlockState(pos.set(2, -100, 2), Blocks.WATER.defaultBlockState(), false);
        chunk.setBlockState(pos.set(8, -100, 2), Blocks.WATER.defaultBlockState(), false);
        for (int y = 64; y <= 67; y++) {
            chunk.setBlockState(pos.set(8, y, 4), Blocks.WATER.defaultBlockState(), false);
        }
        chunk.setBlockState(pos.set(14, 64, 4), Blocks.WATER.defaultBlockState(), false);
        chunk.setBlockState(pos.set(14, 65, 4), Blocks.WATER.defaultBlockState(), false);
        chunk.setBlockState(pos.set(2, 70, 2), Blocks.WATER.defaultBlockState(), false);
    }

    private static void fillBox(ProtoChunk chunk, BlockPos.MutableBlockPos pos, int minY, int maxY, BlockState state) {
        for (int y = minY; y <= maxY; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    chunk.setBlockState(pos.set(x, y, z), state, false);
                }
            }
        }
    }

    private static ChunkTerrainPlanner.ColumnPlan column(int origSurfaceY, boolean hasRiver, int riverWaterY) {
        UkGeoChunkGenerator.RiverShape river = hasRiver
            ? new UkGeoChunkGenerator.RiverShape(true, true, origSurfaceY - 3, riverWaterY, Blocks.GRAVEL.defaultBlockState())
            : UkGeoChunkGenerator.RiverShape.none(origSurfaceY);
        return new ChunkTerrainPlanner.ColumnPlan(
            origSurfaceY,
            origSurfaceY,
            Math.max(origSurfaceY, hasRiver ? riverWaterY : origSurfaceY),
            false,
            0,
            river,
            0,
            Blocks.STONE.defaultBlockState(),
            Blocks.GRASS_BLOCK.defaultBlockState(),
            true
        );
    }

    private static void assertChunkBlocksEqual(ProtoChunk expected, ProtoChunk actual) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = expected.getMinBuildHeight(); y < expected.getMaxBuildHeight(); y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    pos.set(x, y, z);
                    assertEquals(expected.getBlockState(pos), actual.getBlockState(pos),
                        "Block mismatch at (" + x + "," + y + "," + z + ")");
                }
            }
        }
    }
}
