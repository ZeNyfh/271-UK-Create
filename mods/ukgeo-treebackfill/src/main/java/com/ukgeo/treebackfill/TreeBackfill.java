package com.ukgeo.treebackfill;

import com.ukgeo.worldgen.DataTrees;
import com.ukgeo.worldgen.U8OreTileLayer;
import com.ukgeo.worldgen.UkGeoChunkGenerator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * DEPRECATED temporary fix, replaced by {@code DataTrees} in the ukgeo mod, which plants the same trees in every
 * chunk as it is generated. This one-off add-on planted them into chunks generated before the trees layer existed
 * (run once, Dec 2026). Kept for reference only; do not install it. See README.md.
 *
 * <p>Every chunk loaded from disk is queued, held loaded by a ticket, and planted on the server thread within a
 * per-tick time budget (small while players are online). Trees go in the exact columns ukgeo would use, and a
 * tree cannot grow where one already stands, so visiting a chunk twice adds nothing. A column only gets a tree
 * when its whole canopy stays inside loaded chunks, so nothing is loaded or generated synchronously. Chunks
 * players have spent a long time in are skipped, to keep builds untouched.
 */
@Deprecated
@Mod(TreeBackfill.MOD_ID)
public final class TreeBackfill {
    public static final String MOD_ID = "ukgeo_treebackfill";
    static final Logger LOGGER = LoggerFactory.getLogger("ukgeo_treebackfill");
    private static final TicketType<ChunkPos> TICKET = TicketType.create("ukgeo_treebackfill", Comparator.comparingLong(ChunkPos::toLong));

    static final boolean ENABLED = DataTrees.ENABLED;
    /** Skip chunks with more inhabited time than this (ticks); 12000 = 10 minutes of a player nearby. */
    static final long MAX_INHABITED_TICKS = Long.getLong("ukgeo.treeBackfillMaxInhabitedTicks", 12000L);
    static final long BUDGET_NANOS_IDLE = Long.getLong("ukgeo.treeBackfillBudgetMsIdle", 35L) * 1_000_000L;
    static final long BUDGET_NANOS_PLAYERS = Long.getLong("ukgeo.treeBackfillBudgetMsPlayers", 2L) * 1_000_000L;
    /** How long to wait for missing neighbours before planting with edge columns left out. */
    static final long NEIGHBOUR_WAIT_TICKS = Long.getLong("ukgeo.treeBackfillNeighbourWaitTicks", 100L);

    private static final ConcurrentLinkedQueue<Pending> incoming = new ConcurrentLinkedQueue<>();
    private static final Map<ResourceKey<net.minecraft.world.level.Level>, Map<Long, Pending>> pending = new HashMap<>();
    private static final Deque<Pending> order = new ArrayDeque<>();
    private static long processed, planted, skippedInhabited, dropped;
    private static final Map<ResourceKey<net.minecraft.world.level.Level>, LongOpenHashSet> done = new HashMap<>();
    /** Chunks holding our ticket (asked for by {@code treebackfill area}, or queued on load) → tick asked. */
    private static final Map<Long, Long> requested = new HashMap<>();
    private static ServerLevel requestLevel;
    /** Give up on a requested chunk that has not loaded after this many ticks. */
    static final long REQUEST_TIMEOUT_TICKS = 2400L;

    private record Pending(ServerLevel level, ChunkPos pos, long queuedTick, boolean plant) {
    }

    public TreeBackfill(IEventBus modBus) {
        NeoForge.EVENT_BUS.addListener(TreeBackfill::onChunkLoad);
        NeoForge.EVENT_BUS.addListener(TreeBackfill::onServerTick);
        NeoForge.EVENT_BUS.addListener(TreeBackfill::onRegisterCommands);
        LOGGER.info("UKGeo tree backfill add-on loaded: existing chunks get data trees as they load. Remove this jar when the backfill is done.");
    }

    public static void onChunkLoad(ChunkEvent.Load event) {
        if (!ENABLED || !(event.getLevel() instanceof ServerLevel level) || !(event.getChunk() instanceof LevelChunk chunk)) {
            return;
        }
        if (!(level.getChunkSource().getGenerator() instanceof UkGeoChunkGenerator ukGeo) || DataTrees.layer(ukGeo.manifestOrNull()) == null) {
            return;
        }
        // A chunk generated just now already has ukgeo's data trees; only release our ticket if we asked for it.
        incoming.add(new Pending(level, chunk.getPos(), level.getServer().getTickCount(), !event.isNewChunk()));
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        if (!ENABLED) {
            return;
        }
        MinecraftServer server = event.getServer();
        for (Pending p; (p = incoming.poll()) != null; ) {
            boolean alreadyDone = done.computeIfAbsent(p.level.dimension(), k -> new LongOpenHashSet()).contains(p.pos.toLong());
            if (!p.plant || alreadyDone) {
                release(p.level, p.pos); // new chunk, or already planted this session
                continue;
            }
            Map<Long, Pending> forLevel = pending.computeIfAbsent(p.level.dimension(), k -> new HashMap<>());
            if (forLevel.putIfAbsent(p.pos.toLong(), p) == null) {
                if (p.level.getChunkSource().getChunkNow(p.pos.x, p.pos.z) == null) {
                    forLevel.remove(p.pos.toLong());
                    release(p.level, p.pos);
                    dropped++;
                    continue;
                }
                if (requested.putIfAbsent(p.pos.toLong(), (long) server.getTickCount()) == null) {
                    p.level.getChunkSource().addRegionTicket(TICKET, p.pos, 0, p.pos);
                    requestLevel = p.level;
                }
                order.add(p);
            }
        }
        if (server.getTickCount() % 10 == 0 && !requested.isEmpty()) {
            pickUpLoaded(server.getTickCount());
        }
        if (server.getTickCount() % 100 == 0 && !requested.isEmpty()) {
            expireRequests(server.getTickCount());
        }
        if (order.isEmpty()) {
            return;
        }
        long budget = server.getPlayerCount() > 0 ? BUDGET_NANOS_PLAYERS : BUDGET_NANOS_IDLE;
        long start = System.nanoTime();
        int scanned = 0, size = order.size();
        while (!order.isEmpty() && scanned < size && System.nanoTime() - start < budget) {
            Pending p = order.poll();
            scanned++;
            LevelChunk chunk = p.level.getChunkSource().getChunkNow(p.pos.x, p.pos.z);
            if (chunk == null) {
                finish(p, null);
                dropped++;
                continue;
            }
            if (chunk.getInhabitedTime() > MAX_INHABITED_TICKS) {
                skippedInhabited++; // players have spent time here: leave it as it is
                done.computeIfAbsent(p.level.dimension(), k -> new LongOpenHashSet()).add(p.pos.toLong());
                finish(p, chunk);
                continue;
            }
            boolean allNeighbours = neighboursLoaded(p.level, p.pos);
            if (!allNeighbours && server.getTickCount() - p.queuedTick < NEIGHBOUR_WAIT_TICKS) {
                order.add(p); // give neighbours a moment to load
                continue;
            }
            planted += plant(p.level, chunk);
            processed++;
            if (allNeighbours) {
                done.computeIfAbsent(p.level.dimension(), k -> new LongOpenHashSet()).add(p.pos.toLong());
            }
            finish(p, chunk);
        }
    }

    private static void finish(Pending p, LevelChunk chunk) {
        release(p.level, p.pos);
        Map<Long, Pending> forLevel = pending.get(p.level.dimension());
        if (forLevel != null) {
            forLevel.remove(p.pos.toLong());
        }
    }

    private static void release(ServerLevel level, ChunkPos pos) {
        if (requested.remove(pos.toLong()) != null) {
            level.getChunkSource().removeRegionTicket(TICKET, pos, 0, pos);
        }
    }

    /**
     * Queue requested chunks that are loaded but never fired a load event: a chunk still waiting to unload
     * (e.g. the edge of the previous square) is revived by our ticket without a new ChunkEvent.Load.
     */
    private static void pickUpLoaded(long tick) {
        if (requestLevel == null) {
            return;
        }
        Map<Long, Pending> forLevel = pending.getOrDefault(requestLevel.dimension(), Map.of());
        for (Map.Entry<Long, Long> e : requested.entrySet()) {
            if (forLevel.containsKey(e.getKey()) || tick - e.getValue() < 10) {
                continue;
            }
            ChunkPos pos = new ChunkPos(e.getKey());
            if (requestLevel.getChunkSource().getChunkNow(pos.x, pos.z) != null) {
                incoming.add(new Pending(requestLevel, pos, tick, true));
            }
        }
    }

    /** Drop requests whose chunk never loaded (e.g. unreadable), so the queue cannot hang. */
    private static void expireRequests(long tick) {
        if (requestLevel == null) {
            return;
        }
        Map<Long, Pending> forLevel = pending.getOrDefault(requestLevel.dimension(), Map.of());
        requested.entrySet().removeIf(e -> {
            if (tick - e.getValue() < REQUEST_TIMEOUT_TICKS || forLevel.containsKey(e.getKey())) {
                return false;
            }
            ChunkPos pos = new ChunkPos(e.getKey());
            requestLevel.getChunkSource().removeRegionTicket(TICKET, pos, 0, pos);
            dropped++;
            return true;
        });
    }

    /** Hold every chunk of the area that exists on disk loaded, so it is queued and planted. Never generates. */
    static int requestArea(ServerLevel level, int x1, int z1, int x2, int z2) {
        LongOpenHashSet doneHere = done.computeIfAbsent(level.dimension(), k -> new LongOpenHashSet());
        // overworld region files (the backfill is only run for the overworld)
        java.nio.file.Path regionDir = level.getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("region");
        Map<Long, byte[]> headers = new HashMap<>();
        int count = 0;
        long tick = level.getServer().getTickCount();
        requestLevel = level;
        for (int cz = Math.min(z1, z2); cz <= Math.max(z1, z2); cz++) {
            for (int cx = Math.min(x1, x2); cx <= Math.max(x1, x2); cx++) {
                ChunkPos pos = new ChunkPos(cx, cz);
                if (doneHere.contains(pos.toLong()) || requested.containsKey(pos.toLong()) || !existsOnDisk(regionDir, headers, cx, cz)) {
                    continue;
                }
                requested.put(pos.toLong(), tick);
                level.getChunkSource().addRegionTicket(TICKET, pos, 0, pos);
                if (level.getChunkSource().getChunkNow(cx, cz) != null) {
                    incoming.add(new Pending(level, pos, tick, true)); // already loaded: no load event will come
                }
                count++;
            }
        }
        return count;
    }

    private static boolean existsOnDisk(java.nio.file.Path regionDir, Map<Long, byte[]> headers, int cx, int cz) {
        int rx = cx >> 5, rz = cz >> 5;
        byte[] head = headers.computeIfAbsent(ChunkPos.asLong(rx, rz), k -> {
            java.nio.file.Path file = regionDir.resolve("r." + rx + "." + rz + ".mca");
            try (var in = java.nio.file.Files.newInputStream(file)) {
                byte[] b = in.readNBytes(4096);
                return b.length == 4096 ? b : new byte[0];
            } catch (java.io.IOException ex) {
                return new byte[0];
            }
        });
        if (head.length == 0) {
            return false;
        }
        int i = ((cx & 31) + (cz & 31) * 32) * 4;
        return (head[i] | head[i + 1] | head[i + 2] | head[i + 3]) != 0;
    }

    private static boolean neighboursLoaded(ServerLevel level, ChunkPos pos) {
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if ((dx != 0 || dz != 0) && level.getChunkSource().getChunkNow(pos.x + dx, pos.z + dz) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Plants this chunk's trees; returns how many were placed. */
    static int plant(ServerLevel level, LevelChunk chunk) {
        if (!(level.getChunkSource().getGenerator() instanceof UkGeoChunkGenerator ukGeo)) {
            return 0;
        }
        U8OreTileLayer trees = DataTrees.layer(ukGeo.manifestOrNull());
        if (trees == null) {
            return 0;
        }
        ChunkPos pos = chunk.getPos();
        // free[side] = blocks a canopy may reach past that edge: 15 if the neighbour is loaded, else 0.
        boolean west = loaded(level, pos.x - 1, pos.z), east = loaded(level, pos.x + 1, pos.z);
        boolean north = loaded(level, pos.x, pos.z - 1), south = loaded(level, pos.x, pos.z + 1);
        boolean nw = loaded(level, pos.x - 1, pos.z - 1), ne = loaded(level, pos.x + 1, pos.z - 1);
        boolean sw = loaded(level, pos.x - 1, pos.z + 1), se = loaded(level, pos.x + 1, pos.z + 1);
        int count = 0;
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                int x = pos.getMinBlockX() + lx, z = pos.getMinBlockZ() + lz;
                ResourceKey<ConfiguredFeature<?, ?>> key = DataTrees.treeAt(trees, x, z);
                if (key == null) {
                    continue;
                }
                int r = DataTrees.reach(key) + 1; // +1 for neighbour block updates
                boolean overW = lx - r < 0, overE = lx + r > 15, overN = lz - r < 0, overS = lz + r > 15;
                if ((overW && !west) || (overE && !east) || (overN && !north) || (overS && !south)
                    || (overW && overN && !nw) || (overE && overN && !ne) || (overW && overS && !sw) || (overE && overS && !se)) {
                    continue;
                }
                BlockPos ground = DataTrees.groundAt(level, chunk, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                if (ground == null) {
                    continue;
                }
                try {
                    if (DataTrees.place(level, ukGeo, key, ground)) {
                        count++;
                    }
                } catch (RuntimeException ex) {
                    LOGGER.debug("UKGeo data tree retrofit failed at {}: {}", ground, ex.toString());
                }
            }
        }
        return count;
    }

    private static boolean loaded(ServerLevel level, int cx, int cz) {
        return level.getChunkSource().getChunkNow(cx, cz) != null;
    }

    public static void onRegisterCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        dispatcher.register(Commands.literal("treebackfill").requires(s -> s.hasPermission(2))
            .then(Commands.literal("status").executes(ctx -> {
                ctx.getSource().sendSuccess(() -> Component.literal(String.format(
                    "UKGeo tree backfill: pending=%d processed=%d planted=%d skippedInhabited=%d dropped=%d enabled=%s",
                    requested.size() + incoming.size(), processed, planted, skippedInhabited, dropped, ENABLED)), false);
                return requested.size();
            }))
            .then(Commands.literal("area")
                .then(Commands.argument("x1", IntegerArgumentType.integer())
                .then(Commands.argument("z1", IntegerArgumentType.integer())
                .then(Commands.argument("x2", IntegerArgumentType.integer())
                .then(Commands.argument("z2", IntegerArgumentType.integer()).executes(ctx -> {
                    int n = requestArea(ctx.getSource().getLevel(),
                        IntegerArgumentType.getInteger(ctx, "x1"), IntegerArgumentType.getInteger(ctx, "z1"),
                        IntegerArgumentType.getInteger(ctx, "x2"), IntegerArgumentType.getInteger(ctx, "z2"));
                    ctx.getSource().sendSuccess(() -> Component.literal("UKGeo tree backfill: requested " + n + " existing chunks"), false);
                    return n;
                })))))));
    }
}
