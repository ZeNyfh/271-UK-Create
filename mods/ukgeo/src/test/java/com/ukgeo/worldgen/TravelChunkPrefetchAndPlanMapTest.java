package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

class TravelChunkPrefetchAndPlanMapTest {
    @Test
    void p55SinglePlayerPreservesOriginalCorridorAndThreeOrFourPlayersShareCapacityFairly() {
        UUID p1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID p2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID p3 = UUID.fromString("00000000-0000-0000-0000-000000000003");
        UUID p4 = UUID.fromString("00000000-0000-0000-0000-000000000004");

        // Single fast aircraft (100 b/s, 2.5s -> 16 chunks ahead, halfWidth=1 -> 48 chunks)
        TravelChunkPrefetch.PlayerCorridorRequest single =
            new TravelChunkPrefetch.PlayerCorridorRequest(p1, new ChunkPos(0, 0), 1.0, 0.0, 100.0);
        TravelChunkPrefetch.FairSelection singleSel =
            TravelChunkPrefetch.selectFairCorridors(List.of(single), 96, 0, 2.5, 1);
        assertEquals(48, singleSel.desired().size());
        assertEquals(0L, singleSel.droppedCount());
        assertTrue(singleSel.desired().contains(ChunkPos.asLong(1, 0)));
        assertTrue(singleSel.desired().contains(ChunkPos.asLong(16, 1)));

        // Four disjoint fast aircraft (4 * 48 = 192 candidates > cap 96): each player gets equal 24 chunks!
        List<TravelChunkPrefetch.PlayerCorridorRequest> four = List.of(
            new TravelChunkPrefetch.PlayerCorridorRequest(p1, new ChunkPos(0, 0), 1.0, 0.0, 100.0),
            new TravelChunkPrefetch.PlayerCorridorRequest(p2, new ChunkPos(500, 0), -1.0, 0.0, 100.0),
            new TravelChunkPrefetch.PlayerCorridorRequest(p3, new ChunkPos(0, 500), 0.0, 1.0, 100.0),
            new TravelChunkPrefetch.PlayerCorridorRequest(p4, new ChunkPos(-500, -500), 0.0, -1.0, 100.0)
        );
        TravelChunkPrefetch.FairSelection selFwd =
            TravelChunkPrefetch.selectFairCorridors(four, 96, 0, 2.5, 1);
        assertEquals(96, selFwd.desired().size());
        assertEquals(24, selFwd.grantedByPlayer().get(p1));
        assertEquals(24, selFwd.grantedByPlayer().get(p2));
        assertEquals(24, selFwd.grantedByPlayer().get(p3));
        assertEquals(24, selFwd.grantedByPlayer().get(p4));
        // Urgent along=1 chunk for every player must be granted
        assertTrue(selFwd.desired().contains(ChunkPos.asLong(1, 0)));
        assertTrue(selFwd.desired().contains(ChunkPos.asLong(499, 0)));
        assertTrue(selFwd.desired().contains(ChunkPos.asLong(0, 501)));
        assertTrue(selFwd.desired().contains(ChunkPos.asLong(-500, -501)));

        // Reversed ServerPlayer list order must yield identical set (independent of join/iteration order)
        List<TravelChunkPrefetch.PlayerCorridorRequest> fourReversed = new ArrayList<>(four);
        Collections.reverse(fourReversed);
        TravelChunkPrefetch.FairSelection selRev =
            TravelChunkPrefetch.selectFairCorridors(fourReversed, 96, 0, 2.5, 1);
        assertEquals(selFwd.desired(), selRev.desired());
        assertEquals(selFwd.grantedByPlayer(), selRev.grantedByPlayer());

        // Overlapping routes deduplicate without starving a third disjoint player
        List<TravelChunkPrefetch.PlayerCorridorRequest> overlapPlusThird = List.of(
            new TravelChunkPrefetch.PlayerCorridorRequest(p1, new ChunkPos(0, 0), 1.0, 0.0, 100.0),
            new TravelChunkPrefetch.PlayerCorridorRequest(p2, new ChunkPos(1, 0), 1.0, 0.0, 100.0),
            new TravelChunkPrefetch.PlayerCorridorRequest(p3, new ChunkPos(1000, 1000), 0.0, 1.0, 100.0)
        );
        TravelChunkPrefetch.FairSelection overlapSel =
            TravelChunkPrefetch.selectFairCorridors(overlapPlusThird, 60, 0, 2.5, 1);
        assertEquals(60, overlapSel.desired().size());
        assertTrue(overlapSel.grantedByPlayer().get(p3) >= 18,
            "Third disjoint player must not be starved: " + overlapSel.grantedByPlayer().get(p3));
    }

    @Test
    void p56FifoPlanEvictionPreservesDistantActiveFlightsAndEvictsOnlyOldestPlans() {
        ConcurrentHashMap<Long, ChunkTerrainPlanner.Plan> plans = new ConcurrentHashMap<>();
        ConcurrentLinkedDeque<Long> order = new ConcurrentLinkedDeque<>();
        java.util.concurrent.atomic.AtomicInteger orderCount = new java.util.concurrent.atomic.AtomicInteger();
        ChunkTerrainPlanner.Plan dummyPlan = new ChunkTerrainPlanner.Plan(
            new ChunkTerrainPlanner.ColumnPlan[0],
            new ChunkTerrainPlanner.OrePlacement[0],
            64
        );
        int maxPending = 100;
        // 80 older entries at (0, z), with overwrites verifying no duplicate-key premature eviction
        for (int i = 0; i < 80; i++) {
            long k = ChunkPos.asLong(0, i);
            UkGeoChunkGenerator.putAndTrimChunkPlanMap(plans, order, orderCount, k, dummyPlan, maxPending);
            UkGeoChunkGenerator.putAndTrimChunkPlanMap(plans, order, orderCount, k, dummyPlan, maxPending);
        }
        assertEquals(80, order.size());
        // Now two distant aircraft 5000 chunks apart add 40 fresh plans each (total 160 > maxPending=100)
        int trimmed = 0;
        for (int i = 0; i < 40; i++) {
            trimmed += UkGeoChunkGenerator.putAndTrimChunkPlanMap(
                plans, order, orderCount, ChunkPos.asLong(0, 1000 + i), dummyPlan, maxPending
            );
            trimmed += UkGeoChunkGenerator.putAndTrimChunkPlanMap(
                plans, order, orderCount, ChunkPos.asLong(5000, 5000 + i), dummyPlan, maxPending
            );
        }

        assertEquals(100, plans.size());
        assertEquals(60, trimmed);
        // Oldest 60 entries (z=0..59) evicted; ALL fresh entries for BOTH aircraft A and B preserved!
        for (int i = 0; i < 60; i++) {
            assertFalse(plans.containsKey(ChunkPos.asLong(0, i)), "Expected oldest plan " + i + " evicted");
        }
        for (int i = 0; i < 40; i++) {
            assertTrue(plans.containsKey(ChunkPos.asLong(0, 1000 + i)), "Flight A active plan dropped");
            assertTrue(plans.containsKey(ChunkPos.asLong(5000, 5000 + i)), "Distant Flight B active plan dropped");
        }

        // Verify stale deque entries are bounded-reaped when newer chunks are consumed
        for (int i = 0; i < 600; i++) {
            long k = ChunkPos.asLong(2000, i);
            UkGeoChunkGenerator.putAndTrimChunkPlanMap(plans, order, orderCount, k, dummyPlan, maxPending);
            plans.remove(k);
        }
        assertTrue(order.size() <= maxPending * 2 + 256, "Order deque grew unbounded: " + order.size());
    }
}
