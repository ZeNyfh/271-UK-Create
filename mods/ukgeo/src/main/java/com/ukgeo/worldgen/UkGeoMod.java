package com.ukgeo.worldgen;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import com.ukgeo.worldgen.pregen.ChunkyPregenWatchdog;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import net.neoforged.neoforge.registries.RegisterEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(UkGeoMod.MOD_ID)
public final class UkGeoMod {
    public static final String MOD_ID = "ukgeo";
    public static final Logger LOGGER = LoggerFactory.getLogger("ukgeo");
    public static final ResourceLocation HEIGHTMAP_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "heightmap");
    public static final ResourceLocation VEGETATION_BIOME_SOURCE_ID = ResourceLocation.fromNamespaceAndPath(MOD_ID, "vegetation");
    private static final String DISTANT_HORIZONS_MOD_ID = "distanthorizons";

    public UkGeoMod(IEventBus modBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.COMMON, UkGeoConfig.SPEC);
        modBus.addListener(this::register);
        NeoForge.EVENT_BUS.addListener(UkGeoCommands::register);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, LegacyStructureStarts::onChunkLoad);
        NeoForge.EVENT_BUS.addListener(UkGeoOilIntegration::onServerTick);
        NeoForge.EVENT_BUS.addListener(TravelChunkPrefetch::onServerTick);
        NeoForge.EVENT_BUS.addListener(UkGeoMod::onServerTick);
        NeoForge.EVENT_BUS.addListener(UkGeoMod::onServerStarted);
        NeoForge.EVENT_BUS.addListener(UkGeoMod::onChunkLoad);
        NeoForge.EVENT_BUS.addListener(UkGeoMod::onChunkWatch);
        NeoForge.EVENT_BUS.addListener(UkGeoMod::onChunkSent);
        NeoForge.EVENT_BUS.addListener(FloraBackfill::onChunkLoad);
        NeoForge.EVENT_BUS.addListener(FloraBackfill::onServerTick);
        NeoForge.EVENT_BUS.addListener(FloraBackfill::onRegisterCommands);
        maybeInitDistantHorizonsLodGenerator();
    }

    private static void onServerStarted(ServerStartedEvent event) {
        ChunkyPregenWatchdog.tryStart(event.getServer());
    }

    /**
     * Soft Distant Horizons hook. {@code UkGeoDhBootstrap} is the only class that imports the DH API
     * and is only loaded after {@link ModList} confirms DH is present.
     */
    private static void maybeInitDistantHorizonsLodGenerator() {
        if (!ModList.get().isLoaded(DISTANT_HORIZONS_MOD_ID)) {
            LOGGER.info("UKGeo DH LOD generator skipped: Distant Horizons not loaded");
            return;
        }
        String flag = System.getProperty("ukgeo.enableDhLodGenerator");
        if (flag != null && !Boolean.parseBoolean(flag)) {
            LOGGER.info("UKGeo DH LOD generator skipped: -Dukgeo.enableDhLodGenerator=false");
            return;
        }
        try {
            com.ukgeo.worldgen.dh.UkGeoDhBootstrap.init();
        } catch (NoClassDefFoundError | ExceptionInInitializerError | RuntimeException ex) {
            LOGGER.warn("UKGeo DH LOD generator skipped: {}", ex.toString());
        }
    }

    private static void onServerTick(ServerTickEvent.Post event) {
        UkGeoChunkGenerator.refreshPlayerChunkSnapshot(event.getServer());
        long nowNanos = System.nanoTime();
        for (ServerLevel level : event.getServer().getAllLevels()) {
            if (level.getChunkSource().getGenerator() instanceof UkGeoChunkGenerator ukGeo) {
                ukGeo.samplePerfTick(nowNanos);
            }
        }
    }

    private static void onChunkLoad(ChunkEvent.Load event) {
        if (!event.isNewChunk() || !(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (level.getChunkSource().getGenerator() instanceof UkGeoChunkGenerator ukGeo) {
            ukGeo.recordChunkFullPromotion(event.getChunk().getPos(), System.nanoTime());
        }
    }

    private static void onChunkWatch(ChunkWatchEvent.Watch event) {
        if (event.getLevel().getChunkSource().getGenerator() instanceof UkGeoChunkGenerator ukGeo) {
            ukGeo.recordChunkPacketQueued(event.getPos(), System.nanoTime());
        }
    }

    private static void onChunkSent(ChunkWatchEvent.Sent event) {
        if (event.getLevel().getChunkSource().getGenerator() instanceof UkGeoChunkGenerator ukGeo) {
            ukGeo.recordChunkPacketSent(event.getPos(), System.nanoTime());
        }
    }

    private void register(RegisterEvent event) {
        event.register(Registries.CHUNK_GENERATOR, HEIGHTMAP_ID, () -> (MapCodec<? extends ChunkGenerator>) UkGeoChunkGenerator.CODEC);
        event.register(Registries.BIOME_SOURCE, VEGETATION_BIOME_SOURCE_ID, () -> (MapCodec<? extends BiomeSource>) UkGeoVegetationBiomeSource.CODEC);
        event.register(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, FloraBackfill.DONE_ID, () -> FloraBackfill.DONE);
    }
}
