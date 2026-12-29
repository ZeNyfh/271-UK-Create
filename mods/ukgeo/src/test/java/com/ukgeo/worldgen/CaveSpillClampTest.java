package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderSet;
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
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureType;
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

    /** Neighbours can be saved before a later chunk floods into them; unmarked, that water is lost on unload. */
    @Test
    void floodIntoAnAlreadySavedNeighbourMarksItForSavingAgain() throws Exception {
        var chunks = floodTunnelUnderRiver(3, -1, null, false);

        for (int cx = 1; cx <= 2; cx++) {
            var c = chunks.get(ChunkPos.asLong(cx, 0));
            assertTrue(isWater(chunks, cx * 16 + 15), "tunnel in chunk " + cx + " stayed dry");
            assertTrue(c.isUnsaved(), "flooded chunk " + cx + " would not be saved again");
        }
        assertTrue(!chunks.get(ChunkPos.asLong(3, 0)).isUnsaved(), "untouched chunk marked for saving");
    }

    @Test
    void floodThatReachesAFinishedChunkDrainsInsteadOfWritingIntoItOrEndingAsAWall() throws Exception {
        for (int finished = 1; finished <= 2; finished++) { // inside and past the 3x3 ring
            var chunks = floodTunnelUnderRiver(3, finished, ChunkStatus.FULL, false);

            assertTrue(!chunks.get(ChunkPos.asLong(finished, 0)).isUnsaved(), "finished chunk " + finished + " was changed");
            for (int x = 5; x < 48; x++) assertTrue(!isWater(chunks, x), "water left beside a dry finished chunk at " + x);
        }
    }

    /** A decorated chunk has its half of a trial chamber built, dry; water let in there ends at the half built later. */
    @Test
    void floodThatReachesAChunkWithItsStructuresPlacedStaysOutOfTheRooms() throws Exception {
        for (int decorated = 1; decorated <= 2; decorated++) { // inside and past the 3x3 ring
            var chunks = floodTunnelUnderRiver(3, decorated, ChunkStatus.FEATURES, true);

            for (int x = 5; x < 48; x++) assertTrue(!isWater(chunks, x), "chunk " + decorated + " decorated: water at " + x);
        }
    }

    /** Only chunks with rooms to protect: draining at every decorated chunk left a fifth of the natural cave water out. */
    @Test
    void floodRunsOnThroughADecoratedChunkWithoutStructures() throws Exception {
        for (int decorated = 1; decorated <= 2; decorated++) {
            var chunks = floodTunnelUnderRiver(3, decorated, ChunkStatus.FEATURES, false);

            for (int x = 5; x < 48; x++) assertTrue(isWater(chunks, x), "chunk " + decorated + " decorated: dry at " + x);
        }
    }

    @Test
    void floodThatRunsPastItsDistanceLimitDrainsInsteadOfEndingAsAWall() throws Exception {
        var inside = floodTunnelUnderRiver(7, -1, null, false);
        for (int x = 5; x < 112; x++) assertTrue(isWater(inside, x), "tunnel within the limit stayed dry at " + x);

        var past = floodTunnelUnderRiver(9, -1, null, false);
        for (int x = 5; x < 144; x++) assertTrue(!isWater(past, x), "water left in a cave running past the limit at " + x);
    }

    /** Decoration only puts the river back; flooding again there leapt the seal and refilled the cave up to the chunk edge. */
    @Test
    void restoringTheRiverForDecorationLeavesADrainedCaveDry() throws Exception {
        var chunks = floodTunnelUnderRiver(3, 1, ChunkStatus.FULL, false);
        var origin = chunks.get(ChunkPos.asLong(0, 0));
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        origin.setBlockState(p.set(2, 71, 2), Blocks.AIR.defaultBlockState(), false);

        ChunkTerrainPlanner.restoreWaterColumns(riverPlan(), origin);

        assertTrue(origin.getBlockState(p.set(2, 71, 2)).is(Blocks.WATER), "river water not restored");
        for (int x = 8; x < 16; x++) assertTrue(!origin.getBlockState(p.set(x, 71, 8)).is(Blocks.WATER), "drained cave refilled at " + x);
    }

    private static boolean isWater(java.util.Map<Long, net.minecraft.world.level.chunk.ChunkAccess> chunks, int x) {
        return chunks.get(ChunkPos.asLong(x >> 4, 0)).getBlockState(new BlockPos(x & 15, 61, 8)).is(Blocks.WATER);
    }

    private static Structure anyStructure() {
        return new Structure(new Structure.StructureSettings(HolderSet.direct())) {
            @Override
            protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
                return Optional.empty();
            }

            @Override
            public StructureType<?> type() {
                return StructureType.JIGSAW;
            }
        };
    }

    /** River over x < 8, dry land at 90 beside it. */
    private static ChunkTerrainPlanner.Plan riverPlan() {
        var columns = new ChunkTerrainPlanner.ColumnPlan[256];
        for (int i = 0; i < 256; i++) {
            columns[i] = (i & 15) < 8
                ? new ChunkTerrainPlanner.ColumnPlan(72, 69, 72, false, 0, new UkGeoChunkGenerator.RiverShape(true, true, 69, 72, null), 10, null, null, true)
                : new ChunkTerrainPlanner.ColumnPlan(90, 90, 90, false, 0, new UkGeoChunkGenerator.RiverShape(false, false, 90, 0, null), 10, null, null, true);
        }
        return new ChunkTerrainPlanner.Plan(columns, new ChunkTerrainPlanner.OrePlacement[0], -100);
    }

    /**
     * A river in chunk 0 over a shaft into one tunnel through {@code length} chunks, plus a short cave beside the river,
     * flooded from chunk 0.
     */
    private static java.util.Map<Long, net.minecraft.world.level.chunk.ChunkAccess> floodTunnelUnderRiver(
        int length, int special, ChunkStatus status, boolean structure
    ) throws Exception {
        var chunks = new java.util.HashMap<Long, net.minecraft.world.level.chunk.ChunkAccess>();
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int cx = 0; cx <= length; cx++) {
            ProtoChunk c = new ProtoChunk(new ChunkPos(cx, 0), UpgradeData.EMPTY,
                LevelHeightAccessor.create(-128, 768), biomeRegistry, (BlendingData) null);
            for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                for (int y = 40; y <= 90; y++) c.setBlockState(p.set(x, y, z), Blocks.STONE.defaultBlockState(), false);
            }
            if (cx < length) for (int x = cx == 0 ? 5 : 0; x < 16; x++) {
                for (int y = 60; y <= 63; y++) c.setBlockState(p.set(x, y, 8), Blocks.AIR.defaultBlockState(), false);
            }
            c.setPersistedStatus(cx == special ? status : ChunkStatus.CARVERS);
            if (cx == special && structure) c.addReferenceForStructure(anyStructure(), ChunkPos.asLong(cx, 0));
            chunks.put(c.getPos().toLong(), c);
        }
        ProtoChunk origin = (ProtoChunk) chunks.get(ChunkPos.asLong(0, 0));
        for (int z = 0; z < 16; z++) for (int x = 0; x < 8; x++) {
            for (int y = 70; y <= 90; y++) origin.setBlockState(p.set(x, y, z), (y <= 72 ? Blocks.WATER : Blocks.AIR).defaultBlockState(), false);
        }
        for (int x = 8; x < 16; x++) origin.setBlockState(p.set(x, 71, 8), Blocks.AIR.defaultBlockState(), false);
        for (int y = 64; y <= 69; y++) origin.setBlockState(p.set(5, y, 8), Blocks.AIR.defaultBlockState(), false);
        for (var c : chunks.values()) c.setUnsaved(false); // as after a save

        ChunkTerrainPlanner.floodSurfaceConnectedCaves(riverPlan(), origin, NeighborFloodBenchTest.newRegion(chunks));
        return chunks;
    }
}
