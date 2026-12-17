package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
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
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class OpenOceanCaveFillTest {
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
            .hasPrecipitation(true).temperature(0.5f).downfall(0.5f)
            .specialEffects(new BiomeSpecialEffects.Builder()
                .waterColor(0x3F76E4).waterFogColor(0x050533).fogColor(0xC0D8FF).skyColor(0x78A7FF).build())
            .mobSpawnSettings(MobSpawnSettings.EMPTY)
            .generationSettings(BiomeGenerationSettings.EMPTY)
            .build();
        Registry.register(biomeRegistry, ResourceKey.create(Registries.BIOME, ResourceLocation.withDefaultNamespace("plains")), dummy);
        biomeRegistry.freeze();
    }

    @Test
    void allOceanChunkFillsSealedCavesBelowSeaLevelWithoutFlood() {
        int sea = 63, floor = 40;
        ProtoChunk chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY,
            LevelHeightAccessor.create(-128, 768), biomeRegistry, (BlendingData) null);
        var columns = new ChunkTerrainPlanner.ColumnPlan[256];
        var dry = new UkGeoChunkGenerator.RiverShape(false, false, floor, 0, null);
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            columns[z * 16 + x] = new ChunkTerrainPlanner.ColumnPlan(floor, floor, floor, false, 0, dry, 10, null, null, false);
            for (int y = -128; y <= floor; y++) chunk.setBlockState(p.set(x, y, z), Blocks.STONE.defaultBlockState(), false);
        }
        // Sealed cave deep under the sea floor.
        for (int y = -20; y <= 0; y++) chunk.setBlockState(p.set(7, y, 7), Blocks.AIR.defaultBlockState(), false);

        ChunkTerrainPlanner.Plan plan = new ChunkTerrainPlanner.Plan(columns, new ChunkTerrainPlanner.OrePlacement[0], sea);
        org.junit.jupiter.api.Assertions.assertTrue(ChunkTerrainPlanner.isAllOpenOcean(plan), "all-ocean plan must skip fluid ticks");
        ChunkTerrainPlanner.enforceWaterColumns(plan, chunk, null);

        for (int y = -20; y <= 0; y++) assertTrue(chunk.getBlockState(p.set(7, y, 7)).is(Blocks.WATER), "cave not filled at y=" + y);
        for (int y = floor + 1; y <= sea; y++) assertTrue(chunk.getBlockState(p.set(3, y, 3)).is(Blocks.WATER), "ocean missing at y=" + y);
        assertTrue(chunk.getBlockState(p.set(3, sea + 1, 3)).isAir(), "water above sea level");
    }
}
