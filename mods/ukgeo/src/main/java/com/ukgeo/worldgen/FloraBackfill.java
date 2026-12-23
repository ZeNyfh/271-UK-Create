package com.ukgeo.worldgen;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.serialization.Codec;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Adds the {@link ModdedFlora} plants (hazel, sandy shrub) to chunks generated before they existed.
 *
 * <p>Each chunk is handled once: a saved marker ({@link #DONE}) is set on every chunk when it is first
 * generated or backfilled, so a plant a player removes never comes back. Chunks loaded from disk without
 * the marker are queued and backfilled on the server thread within a per-tick budget. Flora is a single
 * block in one column, so no neighbour chunk is needed. {@code florabackfill area} holds every chunk of an
 * area that exists on disk loaded (never generating one) so a driver script can sweep the whole world.
 * Chunks players have spent a long time in are marked and left as they are.
 */
public final class FloraBackfill {
    public static final ResourceLocation DONE_ID = ResourceLocation.fromNamespaceAndPath(UkGeoMod.MOD_ID, "flora_v1");
    /** Set on a chunk once it has this version's modded flora, whether generated or backfilled. */
    public static final AttachmentType<Boolean> DONE = AttachmentType.builder(() -> Boolean.FALSE).serialize(Codec.BOOL).build();

    static final boolean ENABLED = !Boolean.getBoolean("ukgeo.disableFloraBackfill");
    /** Skip chunks with more inhabited time than this (ticks); 12000 = 10 minutes of a player nearby. */
    static final long MAX_INHABITED_TICKS = Long.getLong("ukgeo.floraBackfillMaxInhabitedTicks", 12000L);
    static final long BUDGET_NANOS_IDLE = Long.getLong("ukgeo.floraBackfillBudgetMsIdle", 25L) * 1_000_000L;
    static final long BUDGET_NANOS_PLAYERS = Long.getLong("ukgeo.floraBackfillBudgetMsPlayers", 2L) * 1_000_000L;
    /** Give up on a requested chunk that has not loaded after this many ticks. */
    static final long REQUEST_TIMEOUT_TICKS = 2400L;
    private static final TicketType<ChunkPos> TICKET = TicketType.create("ukgeo_florabackfill", (a, b) -> Long.compare(a.toLong(), b.toLong()));

    private static final ConcurrentLinkedQueue<Long> incoming = new ConcurrentLinkedQueue<>();
    private static final LongLinkedOpenHashSet queue = new LongLinkedOpenHashSet();
    /** Chunks holding our ticket (asked for by {@code florabackfill area}) → tick asked. */
    private static final Long2LongOpenHashMap requested = new Long2LongOpenHashMap();
    private static ServerLevel level;
    private static long backfilled, placed, skippedInhabited, alreadyDone, dropped;

    private FloraBackfill() {
    }

    private static UkGeoChunkGenerator ukGeo(ServerLevel serverLevel) {
        return serverLevel.getChunkSource().getGenerator() instanceof UkGeoChunkGenerator generator ? generator : null;
    }

    public static void onChunkLoad(ChunkEvent.Load event) {
        if (!ENABLED || !(event.getLevel() instanceof ServerLevel serverLevel)
            || !(event.getChunk() instanceof LevelChunk chunk) || ukGeo(serverLevel) == null) {
            return;
        }
        if (event.isNewChunk()) {
            // Generated just now, so it already has this flora.
            chunk.setData(DONE, Boolean.TRUE);
            chunk.setUnsaved(true);
            return;
        }
        if (!chunk.getData(DONE)) {
            level = serverLevel;
            incoming.add(chunk.getPos().toLong());
        }
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        if (!ENABLED || level == null) {
            return;
        }
        long tick = event.getServer().getTickCount();
        for (Long key; (key = incoming.poll()) != null; ) {
            queue.add((long) key);
        }
        if (tick % 10 == 0 && !requested.isEmpty()) {
            pickUpRequested(tick);
        }
        if (queue.isEmpty()) {
            return;
        }
        UkGeoChunkGenerator generator = ukGeo(level);
        long budget = event.getServer().getPlayerCount() > 0 ? BUDGET_NANOS_PLAYERS : BUDGET_NANOS_IDLE;
        long start = System.nanoTime();
        while (!queue.isEmpty() && System.nanoTime() - start < budget) {
            long key = queue.removeFirstLong();
            ChunkPos pos = new ChunkPos(key);
            LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
            if (chunk == null) {
                dropped++; // unloaded before its turn: it is queued again when it next loads
                release(pos);
                continue;
            }
            if (chunk.getData(DONE)) {
                alreadyDone++;
            } else if (chunk.getInhabitedTime() > MAX_INHABITED_TICKS) {
                skippedInhabited++; // players have spent time here: leave it as it is
                markDone(chunk);
            } else {
                placed += generator == null ? 0 : generator.backfillModdedFlora(level, chunk);
                backfilled++;
                markDone(chunk);
            }
            release(pos);
        }
    }

    private static void markDone(LevelChunk chunk) {
        chunk.setData(DONE, Boolean.TRUE);
        chunk.setUnsaved(true);
    }

    /** Queue requested chunks that have loaded (a chunk with the marker fires no work of its own). */
    private static void pickUpRequested(long tick) {
        var it = requested.long2LongEntrySet().fastIterator();
        while (it.hasNext()) {
            var e = it.next();
            ChunkPos pos = new ChunkPos(e.getLongKey());
            if (level.getChunkSource().getChunkNow(pos.x, pos.z) != null) {
                queue.add(e.getLongKey());
            } else if (tick - e.getLongValue() > REQUEST_TIMEOUT_TICKS) {
                level.getChunkSource().removeRegionTicket(TICKET, pos, 0, pos);
                it.remove();
                dropped++;
            }
        }
    }

    private static void release(ChunkPos pos) {
        if (requested.containsKey(pos.toLong())) {
            requested.remove(pos.toLong());
            level.getChunkSource().removeRegionTicket(TICKET, pos, 0, pos);
        }
    }

    /** Hold every chunk of the area that exists on disk loaded, so it is backfilled. Never generates. */
    static int requestArea(ServerLevel serverLevel, int x1, int z1, int x2, int z2) {
        level = serverLevel;
        Path regionDir = serverLevel.getServer().getWorldPath(LevelResource.ROOT).resolve("region");
        Map<Long, byte[]> headers = new HashMap<>();
        long tick = serverLevel.getServer().getTickCount();
        int count = 0;
        for (int cz = Math.min(z1, z2); cz <= Math.max(z1, z2); cz++) {
            for (int cx = Math.min(x1, x2); cx <= Math.max(x1, x2); cx++) {
                long key = ChunkPos.asLong(cx, cz);
                if (requested.containsKey(key) || !existsOnDisk(regionDir, headers, cx, cz)) {
                    continue;
                }
                requested.put(key, tick);
                ChunkPos pos = new ChunkPos(cx, cz);
                serverLevel.getChunkSource().addRegionTicket(TICKET, pos, 0, pos);
                count++;
            }
        }
        return count;
    }

    static boolean existsOnDisk(Path regionDir, Map<Long, byte[]> headers, int cx, int cz) {
        int rx = cx >> 5, rz = cz >> 5;
        byte[] head = headers.computeIfAbsent(ChunkPos.asLong(rx, rz), k -> {
            try (var in = Files.newInputStream(regionDir.resolve("r." + rx + "." + rz + ".mca"))) {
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

    static String status() {
        return String.format(
            "UKGeo flora backfill: pending=%d backfilled=%d placed=%d alreadyDone=%d skippedInhabited=%d dropped=%d enabled=%s",
            requested.size() + queue.size() + incoming.size(), backfilled, placed, alreadyDone, skippedInhabited, dropped, ENABLED);
    }

    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("florabackfill").requires(s -> s.hasPermission(2))
            .then(Commands.literal("status").executes(ctx -> {
                ctx.getSource().sendSuccess(() -> Component.literal(status()), false);
                return requested.size() + queue.size();
            }))
            .then(Commands.literal("area")
                .then(Commands.argument("x1", IntegerArgumentType.integer())
                .then(Commands.argument("z1", IntegerArgumentType.integer())
                .then(Commands.argument("x2", IntegerArgumentType.integer())
                .then(Commands.argument("z2", IntegerArgumentType.integer()).executes(ctx -> {
                    int n = requestArea(ctx.getSource().getLevel(),
                        IntegerArgumentType.getInteger(ctx, "x1"), IntegerArgumentType.getInteger(ctx, "z1"),
                        IntegerArgumentType.getInteger(ctx, "x2"), IntegerArgumentType.getInteger(ctx, "z2"));
                    ctx.getSource().sendSuccess(() -> Component.literal("UKGeo flora backfill: requested " + n + " existing chunks"), false);
                    return n;
                })))))));
    }
}
