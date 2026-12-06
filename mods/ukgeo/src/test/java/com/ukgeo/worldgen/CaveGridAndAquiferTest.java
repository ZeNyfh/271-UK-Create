package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.mojang.serialization.Lifecycle;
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

class CaveGridAndAquiferTest {
    private static MappedRegistry<Biome> biomeRegistry;

    @BeforeAll
    static void bootstrap() {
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
    void p35SolidTopsMatchesUnprunedOracleAcrossAirWaterLavaAndMixedColumns() {
        ProtoChunk chunk = new ProtoChunk(
            new ChunkPos(0, 0),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-128, 768),
            biomeRegistry,
            (BlendingData) null
        );
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        // Mix of columns:
        // - x=0..3: all air down to -128
        // - x=4..7: ocean water from 64 down to 0, stone below -1 (including solid stone only below section boundary y=-1)
        // - x=8..11: lava pocket at 90..80, air 79..50, stone 49..-128
        // - x=12..15: high terrain up to y=160 (above topScanY = 96 + 48 = 144!)
        for (int z = 0; z < 16; z++) {
            for (int x = 4; x < 8; x++) {
                for (int y = -128; y <= -1; y++) {
                    chunk.setBlockState(pos.set(x, y, z), Blocks.STONE.defaultBlockState(), false);
                }
                for (int y = 0; y <= 64; y++) {
                    chunk.setBlockState(pos.set(x, y, z), Blocks.WATER.defaultBlockState(), false);
                }
            }
            for (int x = 8; x < 12; x++) {
                for (int y = -128; y <= 49; y++) {
                    chunk.setBlockState(pos.set(x, y, z), Blocks.STONE.defaultBlockState(), false);
                }
                for (int y = 80; y <= 90; y++) {
                    chunk.setBlockState(pos.set(x, y, z), Blocks.LAVA.defaultBlockState(), false);
                }
            }
            for (int x = 12; x < 16; x++) {
                for (int y = -128; y <= 160; y++) {
                    chunk.setBlockState(pos.set(x, y, z), Blocks.GRASS_BLOCK.defaultBlockState(), false);
                }
            }
        }
        int[] expected = UkGeoChunkGenerator.noiseCaveSolidTopsUnprunedForTest(chunk, 96);
        int[] actual = UkGeoChunkGenerator.noiseCaveSolidTops(chunk, 96);
        assertArrayEquals(expected, actual);

        // Also verify all-empty air chunk produces minBuildHeight - 1 across all 256 columns
        ProtoChunk emptyChunk = new ProtoChunk(
            new ChunkPos(3, 3),
            UpgradeData.EMPTY,
            LevelHeightAccessor.create(-128, 768),
            biomeRegistry,
            (BlendingData) null
        );
        assertArrayEquals(
            UkGeoChunkGenerator.noiseCaveSolidTopsUnprunedForTest(emptyChunk, 96),
            UkGeoChunkGenerator.noiseCaveSolidTops(emptyChunk, 96)
        );
    }

    @Test
    void p35HoistedSlabInterpolationMatchesOriginalBitForBit() {
        int minY = -127;
        int maxY = 96;
        int height = maxY - minY + 1;
        int cellXZ = 6;
        int cellY = 6;
        int gridX = 15 / cellXZ + 2;
        int gridZ = 15 / cellXZ + 2;
        int gridY = (height - 1) / cellY + 2;
        double[] grid = new double[gridX * gridY * gridZ];
        for (int i = 0; i < grid.length; i++) {
            grid[i] = Math.sin(i * 0.37) * 0.85;
        }
        double[] tyLut = new double[cellY];
        for (int r = 0; r < cellY; r++) {
            double t = Math.clamp(r / (double) cellY, 0.0, 1.0);
            tyLut[r] = t * t * (3.0 - 2.0 * t);
        }

        for (int localZ = 0; localZ < 16; localZ++) {
            int gz0 = Math.min(gridZ - 2, localZ / cellXZ);
            int gz1 = gz0 + 1;
            double fz = Math.clamp((localZ - gz0 * cellXZ) / (double) cellXZ, 0.0, 1.0);
            double tz = fz * fz * (3.0 - 2.0 * fz);
            int baseZ0 = (gz0 * gridY) * gridX;
            int baseZ1 = (gz1 * gridY) * gridX;
            for (int localX = 0; localX < 16; localX++) {
                int gx0 = Math.min(gridX - 2, localX / cellXZ);
                int gx1 = gx0 + 1;
                double fx = Math.clamp((localX - gx0 * cellXZ) / (double) cellXZ, 0.0, 1.0);
                double tx = fx * fx * (3.0 - 2.0 * fx);
                int base00 = baseZ0 + gx0;
                int base10 = baseZ0 + gx1;
                int base01 = baseZ1 + gx0;
                int base11 = baseZ1 + gx1;
                int lastGy0 = -1;
                double x00 = 0.0, x10 = 0.0, x01 = 0.0, x11 = 0.0;
                for (int y = minY; y <= maxY; y++) {
                    int relY = y - minY;
                    int gy0 = Math.min(gridY - 2, relY / cellY);
                    if (gy0 != lastGy0) {
                        lastGy0 = gy0;
                        int row0 = gy0 * gridX;
                        int row1 = row0 + gridX;
                        x00 = grid[base00 + row0] + (grid[base10 + row0] - grid[base00 + row0]) * tx;
                        x10 = grid[base00 + row1] + (grid[base10 + row1] - grid[base00 + row1]) * tx;
                        x01 = grid[base01 + row0] + (grid[base11 + row0] - grid[base01 + row0]) * tx;
                        x11 = grid[base01 + row1] + (grid[base11 + row1] - grid[base01 + row1]) * tx;
                    }
                    int remY = relY - gy0 * cellY;
                    double ty = tyLut[remY];
                    double y0v = x00 + (x10 - x00) * ty;
                    double y1v = x01 + (x11 - x01) * ty;
                    double hoisted = y0v + (y1v - y0v) * tz;
                    double expected = UkGeoChunkGenerator.interpolatedNoiseCaveDensity(grid, localX, y, localZ, minY, height);
                    assertEquals(
                        Double.doubleToRawLongBits(expected),
                        Double.doubleToRawLongBits(hoisted),
                        "Bit mismatch at (" + localX + "," + y + "," + localZ + ")"
                    );
                }
            }
        }
    }

    @Test
    void p36AquiferRegionalCacheAndBoundsMatchUnprunedOracleAcrossDefaultAndAlternateConfigs() {
        long[] seeds = {0L, -2497759359217841512L, 0x51a9d3f219c87aL};
        int[][] configs = {
            // {minY, maxY, lavaLevel, aquiferMaxY, enableLava(0/1)}
            {-127, 96, -120, 24, 1},   // active default
            {-127, 96, 40, 24, 1},     // lava above aquifer ceiling
            {-127, 96, -100, -125, 1}, // floorLimit (-92) > ceilingLimit (-125)
            {-127, 96, -120, 24, 0},   // lava disabled
            {-63, 120, -30, 50, 1},    // shifted limits
        };
        double[] regional = new double[256];
        for (long seed : seeds) {
            for (int[] cfg : configs) {
                int minY = cfg[0];
                int maxY = cfg[1];
                int lavaLevel = cfg[2];
                int aquiferMaxY = cfg[3];
                boolean enableLava = cfg[4] != 0;
                java.util.Arrays.fill(regional, Double.NaN);
                for (int localZ = 0; localZ < 16; localZ++) {
                    for (int localX = 0; localX < 16; localX++) {
                        int colIdx = localZ * 16 + localX;
                        int wx = 128 + localX;
                        int wz = -256 + localZ;
                        for (int y = minY; y <= maxY; y++) {
                            byte actual = UkGeoChunkGenerator.plannedNoiseCaveFluid(
                                seed, wx, y, wz, minY, maxY,
                                lavaLevel, aquiferMaxY, enableLava,
                                regional, colIdx
                            );
                            byte expected = UkGeoChunkGenerator.plannedNoiseCaveFluidUnprunedForTest(
                                seed, wx, y, wz, minY, maxY,
                                lavaLevel, aquiferMaxY, enableLava
                            );
                            assertEquals(expected, actual,
                                "Fluid mismatch cfg=(" + lavaLevel + "," + aquiferMaxY + "," + enableLava + ") at y=" + y);
                        }
                    }
                }
            }
        }
    }
}
