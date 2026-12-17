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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class CaveSpillClampTest {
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
    void floodedCaveThatSpillsOntoLowerGroundIsDrainedBelowTheSpillInsteadOfStandingAsAWall() {
        ProtoChunk chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY,
            LevelHeightAccessor.create(-128, 768), biomeRegistry, (BlendingData) null);
        var columns = new ChunkTerrainPlanner.ColumnPlan[256];
        var river = new UkGeoChunkGenerator.RiverShape(true, true, 69, 72, null);
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int top = x < 8 ? 69 : x < 12 ? 90 : 50;
                columns[z * 16 + x] = x < 8
                    ? new ChunkTerrainPlanner.ColumnPlan(72, 69, 72, false, 0, river, 10, null, null, true)
                    : new ChunkTerrainPlanner.ColumnPlan(top, top, top, false, 0,
                        new UkGeoChunkGenerator.RiverShape(false, false, top, 0, null), 10, null, null, true);
                for (int y = -128; y <= top; y++) chunk.setBlockState(p.set(x, y, z), Blocks.STONE.defaultBlockState(), false);
                if (x < 8) for (int y = 70; y <= 72; y++) chunk.setBlockState(p.set(x, y, z), Blocks.WATER.defaultBlockState(), false);
            }
        }
        // Shaft under the river bed, then a tunnel through the cliff that opens onto the low ground at x=12.
        for (int y = 60; y <= 69; y++) chunk.setBlockState(p.set(5, y, 8), Blocks.AIR.defaultBlockState(), false);
        for (int x = 5; x <= 13; x++) for (int y = 60; y <= 63; y++) chunk.setBlockState(p.set(x, y, 8), Blocks.AIR.defaultBlockState(), false);

        ChunkTerrainPlanner.floodSurfaceConnectedCaves(new ChunkTerrainPlanner.Plan(columns, new ChunkTerrainPlanner.OrePlacement[0], -100), chunk);

        for (int x = 5; x <= 13; x++) for (int y = 60; y <= 69; y++) {
            assertTrue(!chunk.getBlockState(p.set(x, y, 8)).is(Blocks.WATER), "water left in spilling cave at " + x + "," + y);
        }
        for (int y = 70; y <= 72; y++) assertTrue(chunk.getBlockState(p.set(5, y, 8)).is(Blocks.WATER), "river water lost at y=" + y);
        assertTrue(!chunk.getBlockState(p.set(5, 69, 8)).isAir(), "river bed must be resealed above the drained shaft");
    }
}
