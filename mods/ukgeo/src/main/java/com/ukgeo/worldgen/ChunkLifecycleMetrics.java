package com.ukgeo.worldgen;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.ChunkPos;

/**
 * Low-overhead P0 telemetry for planner queue saturation, generation lifecycle stages,
 * and water/cave/cleanup subphase breakdowns.
 */
final class ChunkLifecycleMetrics {
    static final int LATENCY_RING_CAPACITY = Math.max(16, Integer.getInteger("ukgeo.perfLatencyRingCapacity", 256));
    private static final int MAX_TRACE_ENTRIES = Math.max(256, Integer.getInteger("ukgeo.maxLifecycleTraces", 8192));

    enum Stage {
        STRUCTURE_STARTS,
        BIOMES,
        NOISE,
        SURFACE,
        CARVERS,
        FEATURES,
        SPAWN,
        FULL,
        PACKET_QUEUED,
        PACKET_SENT
    }

    // --- Existing / core fill counters ---
    final LongAdder fillsStarted = new LongAdder();
    final LongAdder chunksFilled = new LongAdder();
    final LongAdder fillNanos = new LongAdder();
    final LongAdder maxFillNanos = new LongAdder();
    final LongAdder planQueueNanos = new LongAdder();
    final LongAdder maxPlanQueueNanos = new LongAdder();
    final LongAdder planNanos = new LongAdder();
    final LongAdder maxPlanNanos = new LongAdder();
    final LongAdder applyHandoffNanos = new LongAdder();
    final LongAdder maxApplyHandoffNanos = new LongAdder();
    final LongAdder applyNanos = new LongAdder();
    final LongAdder maxApplyNanos = new LongAdder();
    final LongAdder baseWaitNanos = new LongAdder();
    final LongAdder heightWindowNanos = new LongAdder();
    final LongAdder surfaceGridNanos = new LongAdder();
    final LongAdder waterPlanningNanos = new LongAdder();
    final LongAdder orePlanningNanos = new LongAdder();
    final LongAdder plansStaged = new LongAdder();
    final LongAdder chunksDecorated = new LongAdder();
    final LongAdder decorationNanos = new LongAdder();
    final LongAdder maxDecorationNanos = new LongAdder();
    final LongAdder fullDecorationCalls = new LongAdder();
    final LongAdder fullDecorationNanos = new LongAdder();
    final LongAdder maxFullDecorationNanos = new LongAdder();
    final LongAdder ancientCleanupCalls = new LongAdder();
    final LongAdder ancientCleanupNanos = new LongAdder();
    final LongAdder riceCleanupCalls = new LongAdder();
    final LongAdder riceCleanupNanos = new LongAdder();
    final LongAdder noiseCaveChunks = new LongAdder();
    final LongAdder noiseCaveNanos = new LongAdder();
    final LongAdder veinPlanHits = new LongAdder();
    final LongAdder veinPlanMisses = new LongAdder();
    final LongAdder sliceBagHits = new LongAdder();
    final LongAdder sliceBagMisses = new LongAdder();
    final LongAdder oreIndexHits = new LongAdder();
    final LongAdder oreIndexMisses = new LongAdder();
    final LongAdder oreIndexNegHits = new LongAdder();
    final LongAdder nearFieldFills = new LongAdder();
    final LongAdder farFieldFills = new LongAdder();

    // --- P0.1 Queue & Executor metrics ---
    final LongAdder planSubmitted = new LongAdder();
    final LongAdder planStarted = new LongAdder();
    final LongAdder planCompleted = new LongAdder();
    final LongAdder planFailed = new LongAdder();
    final LongAdder planCancelled = new LongAdder();
    final LongAdder planRetried = new LongAdder();
    final LongAdder planBlockedWaitNanos = new LongAdder();
    final AtomicInteger activePlanWorkers = new AtomicInteger();
    final LongAdder maxActivePlanWorkers = new LongAdder();
    final LongAdder queueDepthAtSubmitSum = new LongAdder();
    final LongAdder maxQueueDepthAtSubmit = new LongAdder();
    final LongAdder queueSampleSum = new LongAdder();
    final LongAdder queueSampleCount = new LongAdder();
    final LongAdder maxSampledQueueDepth = new LongAdder();
    final LongAdder maxOldestQueuedNanos = new LongAdder();
    final ConcurrentHashMap<Long, Long> queuedSubmitNanos = new ConcurrentHashMap<>();

    // --- P0.2 Lifecycle stage metrics ---
    final LongAdder chunksRequested = new LongAdder();
    final LongAdder prefetchTicketsFirstSeen = new LongAdder();
    final EnumMap<Stage, StageStats> stages = new EnumMap<>(Stage.class);
    final StageStats reqToNoiseStats = new StageStats();
    final StageStats reqToFullStats = new StageStats();
    final StageStats reqToPacketQueuedStats = new StageStats();
    final StageStats reqToPacketSentStats = new StageStats();
    final StageStats prefetchToFullStats = new StageStats();

    private final ConcurrentHashMap<Long, ChunkTrace> traces = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Long> traceOrder = new ConcurrentLinkedQueue<>();

    // --- Latency sample rings (last N=256 samples by default) ---
    final SampleRing planQueueSamples = new SampleRing(LATENCY_RING_CAPACITY);
    final SampleRing planServiceSamples = new SampleRing(LATENCY_RING_CAPACITY);
    final SampleRing applyHandoffSamples = new SampleRing(LATENCY_RING_CAPACITY);
    final SampleRing applySamples = new SampleRing(LATENCY_RING_CAPACITY);
    final SampleRing fillSamples = new SampleRing(LATENCY_RING_CAPACITY);
    final SampleRing oreSamples = new SampleRing(LATENCY_RING_CAPACITY);
    final SampleRing noiseCaveSamples = new SampleRing(LATENCY_RING_CAPACITY);
    final SampleRing queueDepthAtSubmitSamples = new SampleRing(LATENCY_RING_CAPACITY);

    // --- Interval rate tracking ---
    final AtomicLong lastLogNanos = new AtomicLong();
    final AtomicLong lastLogFilled = new AtomicLong();
    volatile double lastIntervalFillRate;
    final AtomicLong lastFullRateNanos = new AtomicLong();
    final AtomicLong lastFullCount = new AtomicLong();
    volatile double lastIntervalFullRate;

    // --- P0.3 / P1 Water & Surface subphase metrics ---
    final LongAdder riverIndexRequests = new LongAdder();
    final LongAdder riverIndexBuilt = new LongAdder();
    final LongAdder riverIndexNonEmpty = new LongAdder();
    final LongAdder riverIndexSkipped = new LongAdder();
    final LongAdder riverIndexNanos = new LongAdder();
    final LongAdder riverIndexMaskProbes = new LongAdder();
    final LongAdder riverIndexSamples = new LongAdder();
    final LongAdder riverFallbackCalls = new LongAdder();
    final LongAdder riverFallbackMissingLayers = new LongAdder();
    final LongAdder riverFallbackSentinel255 = new LongAdder();
    final LongAdder riverFallbackIndexUsed = new LongAdder();
    final LongAdder riverFallbackDirectScan = new LongAdder();
    final LongAdder riverFallbackCallerComputeRiver = new LongAdder();
    final LongAdder riverFallbackCallerArtifact = new LongAdder();
    final LongAdder riverFallbackCallerDebugOrSample = new LongAdder();
    final LongAdder riverFiniteHits = new LongAdder();
    final LongAdder riverFiniteOutOfRadius = new LongAdder();
    final LongAdder riverFiniteMaskCoordScans = new LongAdder();
    final LongAdder riverFiniteMaskCoordProbes = new LongAdder();

    final LongAdder surfaceDespikeNanos = new LongAdder();
    final LongAdder beachPlanNanos = new LongAdder();
    final LongAdder beachChunks = new LongAdder();
    final LongAdder beachFieldChunks = new LongAdder();
    final LongAdder oceanFloorSlopeNanos = new LongAdder();
    final LongAdder oceanSlopeProbes = new LongAdder();
    final LongAdder oceanSlopeRefines = new LongAdder();
    final LongAdder oceanSlopeEarlyOuts = new LongAdder();
    final LongAdder shoreSmoothNanos = new LongAdder();
    final LongAdder shoreSmoothProbes = new LongAdder();
    final LongAdder shoreSmoothRefines = new LongAdder();
    final LongAdder shoreSmoothEarlyOuts = new LongAdder();
    final LongAdder waterBranchLakeNanos = new LongAdder();
    final LongAdder waterBranchLakeCount = new LongAdder();
    final LongAdder waterBranchRiverNanos = new LongAdder();
    final LongAdder waterBranchRiverCount = new LongAdder();
    final LongAdder waterBranchLakeBankNanos = new LongAdder();
    final LongAdder waterBranchLakeBankCount = new LongAdder();
    final LongAdder waterBranchOtherNanos = new LongAdder();
    final LongAdder waterBranchOtherCount = new LongAdder();
    final LongAdder finishWaterPlanningNanos = new LongAdder();
    final LongAdder lakeNearestSearches = new LongAdder();
    final LongAdder lakeNearestRiverMouthCalls = new LongAdder();
    final LongAdder lakeNearestBankCalls = new LongAdder();
    final LongAdder lakeNearestCandidates = new LongAdder();
    final LongAdder lakeNearestContainsCalls = new LongAdder();
    final LongAdder lakeNearestPrunedBeforeContains = new LongAdder();
    final LongAdder lakeNearestCoarseCellsSkipped = new LongAdder();
    final LongAdder lakeEdgeSearches = new LongAdder();
    final LongAdder lakeEdgeDryCenterExits = new LongAdder();
    final LongAdder lakeEdgeContainsCalls = new LongAdder();

    // --- P0.3 / P3 Cave & Cleanup subphase metrics ---
    final LongAdder caveSolidTopsNanos = new LongAdder();
    final LongAdder caveDensityGridNanos = new LongAdder();
    final LongAdder caveGridNodes = new LongAdder();
    final LongAdder caveNoiseEvals = new LongAdder();
    final LongAdder caveInterpNanos = new LongAdder();
    final LongAdder caveInterpPositions = new LongAdder();
    final LongAdder caveEligibleColumns = new LongAdder();
    final LongAdder caveCandidates = new LongAdder();
    final LongAdder caveThresholdNanos = new LongAdder();
    final LongAdder caveSelectionNanos = new LongAdder();
    final LongAdder caveSelectedCells = new LongAdder();
    final LongAdder caveRecordedEdits = new LongAdder();
    final LongAdder caveSmoothingNanos = new LongAdder();
    final LongAdder caveSmoothingVisits = new LongAdder();
    final LongAdder caveSmoothingEdits = new LongAdder();
    final LongAdder caveAquiferDemoteNanos = new LongAdder();
    final LongAdder caveAquiferDemoteEdits = new LongAdder();
    final LongAdder caveWriteNanos = new LongAdder();
    final LongAdder caveBlocksWritten = new LongAdder();
    final LongAdder caveCellsTotal = new LongAdder();
    final LongAdder caveCellsSkippedSolid = new LongAdder();
    final LongAdder caveCarvedAir = new LongAdder();
    final LongAdder caveCarvedWater = new LongAdder();
    final LongAdder caveCarvedLava = new LongAdder();
    final LongAdder caveAquiferDecisions = new LongAdder();
    final LongAdder caveAquiferBarrierSeals = new LongAdder();
    final LongAdder caveAquiferFluidTicks = new LongAdder();
    final LongAdder caveBothLegacyCarved = new LongAdder();
    final LongAdder caveBothVanillaCarved = new LongAdder();
    final LongAdder caveBothOverlap = new LongAdder();

    final LongAdder veinScan1Nanos = new LongAdder();
    final LongAdder veinScan1SectionsExamined = new LongAdder();
    final LongAdder veinScan1SectionsSkippedAir = new LongAdder();
    final LongAdder veinScan1SectionsSkippedPalette = new LongAdder();
    final LongAdder veinScan1Positions = new LongAdder();
    final LongAdder veinScan1Reads = new LongAdder();
    final LongAdder veinScan1PredicateMatches = new LongAdder();
    final LongAdder veinScan1Removed = new LongAdder();

    final LongAdder vanillaCarverNanos = new LongAdder();
    final LongAdder deepCaveNanos = new LongAdder();
    final LongAdder veinScan2Nanos = new LongAdder();
    final LongAdder veinScan2SectionsExamined = new LongAdder();
    final LongAdder veinScan2SectionsSkippedAir = new LongAdder();
    final LongAdder veinScan2SectionsSkippedPalette = new LongAdder();
    final LongAdder veinScan2Positions = new LongAdder();
    final LongAdder veinScan2Reads = new LongAdder();
    final LongAdder veinScan2PredicateMatches = new LongAdder();
    final LongAdder veinScan2Removed = new LongAdder();

    final LongAdder carverEnforceWaterNanos = new LongAdder();
    final LongAdder strayWaterCleanupNanos = new LongAdder();
    final LongAdder strayWaterSectionsExamined = new LongAdder();
    final LongAdder strayWaterSectionsSkipped = new LongAdder();
    final LongAdder strayWaterPositions = new LongAdder();
    final LongAdder strayWaterReads = new LongAdder();
    final LongAdder strayWaterRemoved = new LongAdder();

    final LongAdder surfaceFluidBoundaryNanos = new LongAdder();
    final LongAdder surfaceFluidBoundarySectionsExamined = new LongAdder();
    final LongAdder surfaceFluidBoundarySectionsSkipped = new LongAdder();
    final LongAdder surfaceFluidBoundaryPositions = new LongAdder();
    final LongAdder surfaceFluidBoundaryReads = new LongAdder();
    final LongAdder surfaceFluidBoundaryScheduled = new LongAdder();
    final LongAdder surfaceEnforceWaterNanos = new LongAdder();
    final LongAdder surfaceSnowIceNanos = new LongAdder();
    final LongAdder surfaceHeightmapPrimeNanos = new LongAdder();
    final LongAdder surfaceWaterTicksNanos = new LongAdder();

    // --- Plan retention & handoff ---
    final LongAdder chunkPlansPeak = new LongAdder();
    final LongAdder chunkPlansTrimmed = new LongAdder();
    final LongAdder decorationPlansPeak = new LongAdder();
    final LongAdder decorationPlansTrimmed = new LongAdder();
    final LongAdder surfacePlanHits = new LongAdder();
    final LongAdder surfacePlanMisses = new LongAdder();
    final LongAdder decorationPlanHits = new LongAdder();
    final LongAdder decorationPlanMisses = new LongAdder();

    ChunkLifecycleMetrics() {
        for (Stage stage : Stage.values()) {
            stages.put(stage, new StageStats());
        }
    }

    // --- Queue lifecycle hooks ---
    void recordPlanSubmitted(long chunkKey, long submitNanos) {
        planSubmitted.increment();
        queuedSubmitNanos.put(chunkKey, submitNanos);
        int depth = queuedSubmitNanos.size();
        queueDepthAtSubmitSum.add(depth);
        addMax(maxQueueDepthAtSubmit, depth);
        queueDepthAtSubmitSamples.add(depth);
    }

    void recordPlanStarted(long chunkKey, long startNanos) {
        queuedSubmitNanos.remove(chunkKey);
        planStarted.increment();
        int active = activePlanWorkers.incrementAndGet();
        addMax(maxActivePlanWorkers, active);
    }

    void recordPlanFinished(long chunkKey, boolean completed, boolean cancelled, long blockedWaitNanos) {
        queuedSubmitNanos.remove(chunkKey);
        activePlanWorkers.decrementAndGet();
        if (completed) {
            planCompleted.increment();
        } else if (cancelled) {
            planCancelled.increment();
        } else {
            planFailed.increment();
        }
        if (blockedWaitNanos > 0L) {
            planBlockedWaitNanos.add(blockedWaitNanos);
        }
    }

    void recordPlanCancelledBeforeStart(long chunkKey) {
        if (queuedSubmitNanos.remove(chunkKey) != null) {
            planCancelled.increment();
        }
    }

    void recordPlanRetried() {
        planRetried.increment();
    }

    void sampleQueueState(long nowNanos) {
        int depth = queuedSubmitNanos.size();
        queueSampleSum.add(depth);
        queueSampleCount.increment();
        addMax(maxSampledQueueDepth, depth);
        if (depth > 0) {
            long oldest = 0L;
            for (Long submit : queuedSubmitNanos.values()) {
                if (submit != null) {
                    long age = Math.max(0L, nowNanos - submit);
                    if (age > oldest) {
                        oldest = age;
                    }
                }
            }
            addMax(maxOldestQueuedNanos, oldest);
        }
    }

    long currentOldestQueuedNanos(long nowNanos) {
        long oldest = 0L;
        for (Long submit : queuedSubmitNanos.values()) {
            if (submit != null) {
                long age = Math.max(0L, nowNanos - submit);
                if (age > oldest) {
                    oldest = age;
                }
            }
        }
        return oldest;
    }

    // --- Fill & Plan staging ---
    void recordFillStarted() {
        fillsStarted.increment();
    }

    void recordFill(
        ChunkPos chunkPos,
        long totalNanos,
        long baseWait,
        long planQueue,
        long plan,
        long applyHandoff,
        long apply,
        int nearPlayerDist
    ) {
        chunksFilled.increment();
        fillNanos.add(totalNanos);
        baseWaitNanos.add(baseWait);
        planQueueNanos.add(planQueue);
        planNanos.add(plan);
        applyHandoffNanos.add(applyHandoff);
        applyNanos.add(apply);
        addMax(maxFillNanos, totalNanos);
        addMax(maxPlanQueueNanos, planQueue);
        addMax(maxPlanNanos, plan);
        addMax(maxApplyHandoffNanos, applyHandoff);
        addMax(maxApplyNanos, apply);
        fillSamples.add(totalNanos);
        planQueueSamples.add(planQueue);
        planServiceSamples.add(plan);
        applyHandoffSamples.add(applyHandoff);
        applySamples.add(apply);
        if (nearPlayerDist >= 0) {
            if (nearPlayerDist <= 2) {
                nearFieldFills.increment();
            } else if (nearPlayerDist > 6) {
                farFieldFills.increment();
            }
        }
    }

    void recordPlanStages(
        long heightWindow,
        long surfaceGrid,
        long waterPlanning,
        long orePlanning,
        long totalPlan
    ) {
        heightWindowNanos.add(heightWindow);
        surfaceGridNanos.add(surfaceGrid);
        waterPlanningNanos.add(waterPlanning);
        orePlanningNanos.add(orePlanning);
        oreSamples.add(orePlanning);
        plansStaged.increment();
    }

    void recordWaterPlanStats(WaterPlanStats stats) {
        if (stats == null) {
            return;
        }
        if (stats.riverIndexRequests > 0) riverIndexRequests.add(stats.riverIndexRequests);
        if (stats.riverIndexBuilt > 0) riverIndexBuilt.add(stats.riverIndexBuilt);
        if (stats.riverIndexNonEmpty > 0) riverIndexNonEmpty.add(stats.riverIndexNonEmpty);
        if (stats.riverIndexSkipped > 0) riverIndexSkipped.add(stats.riverIndexSkipped);
        if (stats.riverIndexNanos > 0) riverIndexNanos.add(stats.riverIndexNanos);
        if (stats.riverIndexMaskProbes > 0) riverIndexMaskProbes.add(stats.riverIndexMaskProbes);
        if (stats.riverIndexSamples > 0) riverIndexSamples.add(stats.riverIndexSamples);
        if (stats.riverFallbackCalls > 0) riverFallbackCalls.add(stats.riverFallbackCalls);
        if (stats.riverFallbackMissingLayers > 0) riverFallbackMissingLayers.add(stats.riverFallbackMissingLayers);
        if (stats.riverFallbackSentinel255 > 0) riverFallbackSentinel255.add(stats.riverFallbackSentinel255);
        if (stats.riverFallbackIndexUsed > 0) riverFallbackIndexUsed.add(stats.riverFallbackIndexUsed);
        if (stats.riverFallbackDirectScan > 0) riverFallbackDirectScan.add(stats.riverFallbackDirectScan);
        if (stats.riverFallbackCallerComputeRiver > 0) riverFallbackCallerComputeRiver.add(stats.riverFallbackCallerComputeRiver);
        if (stats.riverFallbackCallerArtifact > 0) riverFallbackCallerArtifact.add(stats.riverFallbackCallerArtifact);
        if (stats.riverFallbackCallerDebugOrSample > 0) riverFallbackCallerDebugOrSample.add(stats.riverFallbackCallerDebugOrSample);
        if (stats.riverFiniteHits > 0) riverFiniteHits.add(stats.riverFiniteHits);
        if (stats.riverFiniteOutOfRadius > 0) riverFiniteOutOfRadius.add(stats.riverFiniteOutOfRadius);
        if (stats.riverFiniteMaskCoordScans > 0) riverFiniteMaskCoordScans.add(stats.riverFiniteMaskCoordScans);
        if (stats.riverFiniteMaskCoordProbes > 0) riverFiniteMaskCoordProbes.add(stats.riverFiniteMaskCoordProbes);

        if (stats.surfaceDespikeNanos > 0) surfaceDespikeNanos.add(stats.surfaceDespikeNanos);
        if (stats.beachPlanNanos > 0) beachPlanNanos.add(stats.beachPlanNanos);
        if (stats.beachChunks > 0) beachChunks.add(stats.beachChunks);
        if (stats.beachFieldChunks > 0) beachFieldChunks.add(stats.beachFieldChunks);
        if (stats.oceanFloorSlopeNanos > 0) oceanFloorSlopeNanos.add(stats.oceanFloorSlopeNanos);
        if (stats.oceanSlopeProbes > 0) oceanSlopeProbes.add(stats.oceanSlopeProbes);
        if (stats.oceanSlopeRefines > 0) oceanSlopeRefines.add(stats.oceanSlopeRefines);
        if (stats.oceanSlopeEarlyOuts > 0) oceanSlopeEarlyOuts.add(stats.oceanSlopeEarlyOuts);
        if (stats.shoreSmoothNanos > 0) shoreSmoothNanos.add(stats.shoreSmoothNanos);
        if (stats.shoreSmoothProbes > 0) shoreSmoothProbes.add(stats.shoreSmoothProbes);
        if (stats.shoreSmoothRefines > 0) shoreSmoothRefines.add(stats.shoreSmoothRefines);
        if (stats.shoreSmoothEarlyOuts > 0) shoreSmoothEarlyOuts.add(stats.shoreSmoothEarlyOuts);

        if (stats.waterBranchLakeNanos > 0) waterBranchLakeNanos.add(stats.waterBranchLakeNanos);
        if (stats.waterBranchLakeCount > 0) waterBranchLakeCount.add(stats.waterBranchLakeCount);
        if (stats.waterBranchRiverNanos > 0) waterBranchRiverNanos.add(stats.waterBranchRiverNanos);
        if (stats.waterBranchRiverCount > 0) waterBranchRiverCount.add(stats.waterBranchRiverCount);
        if (stats.waterBranchLakeBankNanos > 0) waterBranchLakeBankNanos.add(stats.waterBranchLakeBankNanos);
        if (stats.waterBranchLakeBankCount > 0) waterBranchLakeBankCount.add(stats.waterBranchLakeBankCount);
        if (stats.waterBranchOtherNanos > 0) waterBranchOtherNanos.add(stats.waterBranchOtherNanos);
        if (stats.waterBranchOtherCount > 0) waterBranchOtherCount.add(stats.waterBranchOtherCount);
        if (stats.finishWaterPlanningNanos > 0) finishWaterPlanningNanos.add(stats.finishWaterPlanningNanos);

        if (stats.lakeNearestSearches > 0) lakeNearestSearches.add(stats.lakeNearestSearches);
        if (stats.lakeNearestRiverMouthCalls > 0) lakeNearestRiverMouthCalls.add(stats.lakeNearestRiverMouthCalls);
        if (stats.lakeNearestBankCalls > 0) lakeNearestBankCalls.add(stats.lakeNearestBankCalls);
        if (stats.lakeNearestCandidates > 0) lakeNearestCandidates.add(stats.lakeNearestCandidates);
        if (stats.lakeNearestContainsCalls > 0) lakeNearestContainsCalls.add(stats.lakeNearestContainsCalls);
        if (stats.lakeNearestPrunedBeforeContains > 0) lakeNearestPrunedBeforeContains.add(stats.lakeNearestPrunedBeforeContains);
        if (stats.lakeNearestCoarseCellsSkipped > 0) lakeNearestCoarseCellsSkipped.add(stats.lakeNearestCoarseCellsSkipped);
        if (stats.lakeEdgeSearches > 0) lakeEdgeSearches.add(stats.lakeEdgeSearches);
        if (stats.lakeEdgeDryCenterExits > 0) lakeEdgeDryCenterExits.add(stats.lakeEdgeDryCenterExits);
        if (stats.lakeEdgeContainsCalls > 0) lakeEdgeContainsCalls.add(stats.lakeEdgeContainsCalls);
    }

    void recordNoiseCaveDetails(
        long totalNanos,
        long solidTopsNanos,
        long densityGridNanos,
        long gridNodes,
        long noiseEvals,
        long interpNanos,
        long interpPositions,
        long eligibleColumns,
        long candidates,
        long thresholdNanos,
        long selectionNanos,
        long selectedCells,
        long recordedEdits,
        long smoothingNanos,
        long smoothingVisits,
        long smoothingEdits,
        long aquiferDemoteNanos,
        long aquiferDemoteEdits,
        long writeNanos,
        long blocksWritten,
        VeinScanStats vein1
    ) {
        noiseCaveChunks.increment();
        noiseCaveNanos.add(totalNanos);
        noiseCaveSamples.add(totalNanos);
        if (solidTopsNanos > 0) caveSolidTopsNanos.add(solidTopsNanos);
        if (densityGridNanos > 0) caveDensityGridNanos.add(densityGridNanos);
        if (gridNodes > 0) caveGridNodes.add(gridNodes);
        if (noiseEvals > 0) caveNoiseEvals.add(noiseEvals);
        if (interpNanos > 0) caveInterpNanos.add(interpNanos);
        if (interpPositions > 0) caveInterpPositions.add(interpPositions);
        if (eligibleColumns > 0) caveEligibleColumns.add(eligibleColumns);
        if (candidates > 0) caveCandidates.add(candidates);
        if (thresholdNanos > 0) caveThresholdNanos.add(thresholdNanos);
        if (selectionNanos > 0) caveSelectionNanos.add(selectionNanos);
        if (selectedCells > 0) caveSelectedCells.add(selectedCells);
        if (recordedEdits > 0) caveRecordedEdits.add(recordedEdits);
        if (smoothingNanos > 0) caveSmoothingNanos.add(smoothingNanos);
        if (smoothingVisits > 0) caveSmoothingVisits.add(smoothingVisits);
        if (smoothingEdits > 0) caveSmoothingEdits.add(smoothingEdits);
        if (aquiferDemoteNanos > 0) caveAquiferDemoteNanos.add(aquiferDemoteNanos);
        if (aquiferDemoteEdits > 0) caveAquiferDemoteEdits.add(aquiferDemoteEdits);
        if (writeNanos > 0) caveWriteNanos.add(writeNanos);
        if (blocksWritten > 0) caveBlocksWritten.add(blocksWritten);
        if (vein1 != null) {
            veinScan1Nanos.add(vein1.nanos);
            veinScan1SectionsExamined.add(vein1.sectionsExamined);
            veinScan1SectionsSkippedAir.add(vein1.sectionsSkippedAir);
            veinScan1SectionsSkippedPalette.add(vein1.sectionsSkippedPalette);
            veinScan1Positions.add(vein1.positions);
            veinScan1Reads.add(vein1.reads);
            veinScan1PredicateMatches.add(vein1.predicateMatches);
            veinScan1Removed.add(vein1.removed);
        }
    }

    void recordNoiseCaveSample(long totalNanos) {
        noiseCaveChunks.increment();
        noiseCaveNanos.add(totalNanos);
        noiseCaveSamples.add(totalNanos);
    }

    void recordCaveFluidAndCellStats(
        long cellsTotal,
        long cellsSkippedSolid,
        long carvedAir,
        long carvedWater,
        long carvedLava,
        long aquiferDecisions,
        long aquiferBarrierSeals,
        long aquiferFluidTicks
    ) {
        if (cellsTotal > 0) caveCellsTotal.add(cellsTotal);
        if (cellsSkippedSolid > 0) caveCellsSkippedSolid.add(cellsSkippedSolid);
        if (carvedAir > 0) caveCarvedAir.add(carvedAir);
        if (carvedWater > 0) caveCarvedWater.add(carvedWater);
        if (carvedLava > 0) caveCarvedLava.add(carvedLava);
        if (aquiferDecisions > 0) caveAquiferDecisions.add(aquiferDecisions);
        if (aquiferBarrierSeals > 0) caveAquiferBarrierSeals.add(aquiferBarrierSeals);
        if (aquiferFluidTicks > 0) caveAquiferFluidTicks.add(aquiferFluidTicks);
    }

    void recordVeinScan2(VeinScanStats vein2) {
        if (vein2 == null) {
            return;
        }
        veinScan2Nanos.add(vein2.nanos);
        veinScan2SectionsExamined.add(vein2.sectionsExamined);
        veinScan2SectionsSkippedAir.add(vein2.sectionsSkippedAir);
        veinScan2SectionsSkippedPalette.add(vein2.sectionsSkippedPalette);
        veinScan2Positions.add(vein2.positions);
        veinScan2Reads.add(vein2.reads);
        veinScan2PredicateMatches.add(vein2.predicateMatches);
        veinScan2Removed.add(vein2.removed);
    }

    void recordStrayWaterCleanup(long nanos, long positions, long reads, long removed) {
        recordStrayWaterCleanup(nanos, 0L, 0L, positions, reads, removed);
    }

    void recordStrayWaterCleanup(long nanos, long sectionsExamined, long sectionsSkipped, long positions, long reads, long removed) {
        strayWaterCleanupNanos.add(nanos);
        strayWaterSectionsExamined.add(sectionsExamined);
        strayWaterSectionsSkipped.add(sectionsSkipped);
        strayWaterPositions.add(positions);
        strayWaterReads.add(reads);
        strayWaterRemoved.add(removed);
    }

    void recordSurfaceFluidBoundary(long nanos, long positions, long reads, long scheduled) {
        recordSurfaceFluidBoundary(nanos, 0L, 0L, positions, reads, scheduled);
    }

    void recordSurfaceFluidBoundary(long nanos, long sectionsExamined, long sectionsSkipped, long positions, long reads, long scheduled) {
        surfaceFluidBoundaryNanos.add(nanos);
        surfaceFluidBoundarySectionsExamined.add(sectionsExamined);
        surfaceFluidBoundarySectionsSkipped.add(sectionsSkipped);
        surfaceFluidBoundaryPositions.add(positions);
        surfaceFluidBoundaryReads.add(reads);
        surfaceFluidBoundaryScheduled.add(scheduled);
    }

    // --- P0.2 Lifecycle stage hooks ---
    void recordPrefetchTicket(ChunkPos pos, long nowNanos) {
        ChunkTrace trace = getOrCreateTrace(pos.toLong(), nowNanos);
        synchronized (trace) {
            if (trace.prefetchTicketNanos == 0L) {
                trace.prefetchTicketNanos = nowNanos;
                prefetchTicketsFirstSeen.increment();
            }
            if (trace.firstObservedNanos == 0L || nowNanos < trace.firstObservedNanos) {
                trace.firstObservedNanos = nowNanos;
            }
        }
    }

    void recordStageStart(ChunkPos pos, Stage stage, long nowNanos) {
        getOrCreateTrace(pos.toLong(), nowNanos);
    }

    void recordStageEnd(ChunkPos pos, Stage stage, long startNanos, long endNanos, boolean success) {
        long duration = Math.max(0L, endNanos - startNanos);
        stages.get(stage).record(duration);
        if (!success) {
            return;
        }
        ChunkTrace trace = getOrCreateTrace(pos.toLong(), startNanos);
        synchronized (trace) {
            long first = trace.firstObservedNanos;
            if (stage == Stage.NOISE && !trace.noiseRecorded) {
                trace.noiseRecorded = true;
                trace.noiseDoneNanos = endNanos;
                if (first > 0L) {
                    reqToNoiseStats.record(Math.max(0L, endNanos - first));
                }
            }
        }
    }

    void recordInstantStage(ChunkPos pos, Stage stage, long nowNanos) {
        stages.get(stage).record(0L);
        ChunkTrace trace = traces.get(pos.toLong());
        if (trace == null && stage == Stage.FULL) {
            trace = getOrCreateTrace(pos.toLong(), nowNanos);
        }
        if (trace == null) {
            return;
        }
        synchronized (trace) {
            long first = trace.firstObservedNanos;
            if (stage == Stage.FULL && !trace.fullRecorded) {
                trace.fullRecorded = true;
                trace.fullPromotedNanos = nowNanos;
                if (first > 0L) {
                    reqToFullStats.record(Math.max(0L, nowNanos - first));
                }
                if (trace.prefetchTicketNanos > 0L) {
                    prefetchToFullStats.record(Math.max(0L, nowNanos - trace.prefetchTicketNanos));
                }
            } else if (stage == Stage.PACKET_QUEUED && !trace.queuedRecorded) {
                trace.queuedRecorded = true;
                trace.packetQueuedNanos = nowNanos;
                if (first > 0L) {
                    reqToPacketQueuedStats.record(Math.max(0L, nowNanos - first));
                }
            } else if (stage == Stage.PACKET_SENT && !trace.sentRecorded) {
                trace.sentRecorded = true;
                trace.packetSentNanos = nowNanos;
                if (first > 0L) {
                    reqToPacketSentStats.record(Math.max(0L, nowNanos - first));
                }
            }
        }
    }

    private ChunkTrace getOrCreateTrace(long chunkKey, long observedNanos) {
        ChunkTrace existing = traces.get(chunkKey);
        if (existing != null) {
            return existing;
        }
        ChunkTrace created = new ChunkTrace(observedNanos);
        ChunkTrace raced = traces.putIfAbsent(chunkKey, created);
        if (raced != null) {
            return raced;
        }
        chunksRequested.increment();
        traceOrder.add(chunkKey);
        trimTraces();
        return created;
    }

    private void trimTraces() {
        while (traces.size() > MAX_TRACE_ENTRIES) {
            Long oldest = traceOrder.poll();
            if (oldest == null) {
                break;
            }
            traces.remove(oldest);
        }
    }

    void recordVeinPlanHit() { veinPlanHits.increment(); }
    void recordVeinPlanMiss() { veinPlanMisses.increment(); }
    void recordSliceBagHit() { sliceBagHits.increment(); }
    void recordSliceBagMiss() { sliceBagMisses.increment(); }
    void recordOreIndexHit() { oreIndexHits.increment(); }
    void recordOreIndexMiss() { oreIndexMisses.increment(); }
    void recordOreIndexNegHit() { oreIndexNegHits.increment(); }

    void recordApplyDecoration(long nanos) {
        chunksDecorated.increment();
        decorationNanos.add(nanos);
        addMax(maxDecorationNanos, nanos);
    }

    void recordFullDecoration(long nanos) {
        fullDecorationCalls.increment();
        fullDecorationNanos.add(nanos);
        addMax(maxFullDecorationNanos, nanos);
    }

    void recordAncientCleanup(long nanos) {
        ancientCleanupCalls.increment();
        ancientCleanupNanos.add(nanos);
    }

    void recordRiceCleanup(long nanos) {
        riceCleanupCalls.increment();
        riceCleanupNanos.add(nanos);
    }

    void recordPlanMapSizes(int chunkPlansSize, int decorationPlansSize) {
        addMax(chunkPlansPeak, chunkPlansSize);
        addMax(decorationPlansPeak, decorationPlansSize);
    }

    void updateRates(long nowNanos) {
        long filled = chunksFilled.sum();
        long prevNanos = lastLogNanos.getAndSet(nowNanos);
        long prevFilled = lastLogFilled.getAndSet(filled);
        if (prevNanos > 0L && filled > prevFilled) {
            double elapsedSec = (nowNanos - prevNanos) / 1_000_000_000.0;
            if (elapsedSec > 0.0) {
                lastIntervalFillRate = (filled - prevFilled) / elapsedSec;
            }
        }
        long fullCount = stages.get(Stage.FULL).count.sum();
        long prevFullNanos = lastFullRateNanos.getAndSet(nowNanos);
        long prevFull = lastFullCount.getAndSet(fullCount);
        if (prevFullNanos > 0L && fullCount > prevFull) {
            double elapsedSec = (nowNanos - prevFullNanos) / 1_000_000_000.0;
            if (elapsedSec > 0.0) {
                lastIntervalFullRate = (fullCount - prevFull) / elapsedSec;
            }
        }
    }

    void maybeLog(ChunkPos chunkPos, boolean debugPerfSummary, int intervalChunks) {
        if (!debugPerfSummary) {
            return;
        }
        long filled = chunksFilled.sum();
        int interval = Math.max(1, intervalChunks);
        if (filled <= 0 || filled % interval != 0) {
            return;
        }
        updateRates(System.nanoTime());
        UkGeoMod.LOGGER.info("UKGeo perf chunk={} {}", chunkPos, dumpCompact(0, 0, null, null, null, false, false, false, false));
    }

    static String describeExecutor(ExecutorService dedicatedPool, boolean asyncEnabled, boolean useDedicated) {
        if (!asyncEnabled) {
            return "sync";
        }
        if (!useDedicated || dedicatedPool == null) {
            return "ForkJoinPool/Util.backgroundExecutor";
        }
        if (dedicatedPool instanceof ThreadPoolExecutor tpe) {
            return "ThreadPoolExecutor(pool=%d/%d,active=%d,execQueue=%d,completed=%d)".formatted(
                tpe.getPoolSize(),
                tpe.getMaximumPoolSize(),
                tpe.getActiveCount(),
                tpe.getQueue().size(),
                tpe.getCompletedTaskCount()
            );
        }
        return dedicatedPool.getClass().getSimpleName();
    }

    String dumpCompact(
        int emptyOriginsCached,
        int oreCacheMax,
        ExecutorService dedicatedPool,
        String executorDesc,
        UkGeoVegetationBiomeSource biomeSource,
        boolean fullDecorDisabled,
        boolean asyncEnabled,
        boolean useDedicated,
        boolean detailedEnabled
    ) {
        long filled = chunksFilled.sum();
        long started = fillsStarted.sum();
        long decorated = chunksDecorated.sum();
        long fullCalls = fullDecorationCalls.sum();
        long caves = noiseCaveChunks.sum();
        long staged = plansStaged.sum();
        long fullPromoted = stages.get(Stage.FULL).count.sum();
        long now = System.nanoTime();
        long currentPending = queuedSubmitNanos.size();
        double oldestPendingMs = millis(currentOldestQueuedNanos(now));
        double estFillHz = filled / Math.max(1e-6, fillNanos.sum() / 1_000_000_000.0);
        String execInfo = executorDesc != null ? executorDesc : describeExecutor(dedicatedPool, asyncEnabled, useDedicated);
        long queueSamples = queueSampleCount.sum();
        double avgSampledQ = queueSamples <= 0 ? 0.0 : (double) queueSampleSum.sum() / queueSamples;
        return ("UKGeo perf detailed=%s ring=%d exec=%s submitted=%d planStarted=%d planDone=%d planFailed=%d planCancelled=%d planRetried=%d "
            + "activeWorkers=%d maxWorkers=%d pendingQ=%d oldestQ=%.3fms avgSampledQ=%.2f maxQ=%.0f "
            + "filled=%d fillsStarted=%d avgFill=%.3fms p50Fill=%.3fms p95Fill=%.3fms p99Fill=%.3fms maxFill=%.3fms "
            + "avgPlanQueue=%.3fms p95PlanQueue=%.3fms p99PlanQueue=%.3fms maxPlanQueue=%.3fms "
            + "avgPlan=%.3fms p95Plan=%.3fms p99Plan=%.3fms avgApplyHandoff=%.3fms p99ApplyHandoff=%.3fms avgApply=%.3fms p99Apply=%.3fms "
            + "blockedWaitMs=%.3f avgHeightWin=%.3fms avgSurface=%.3fms avgWater=%.3fms avgFinishWater=%.3fms avgRiverIndex=%.3fms avgOre=%.3fms p99Ore=%.3fms "
            + "veinPlanHitRate=%.1f%% sliceBagHitRate=%.1f%% oreIndexHitRate=%.1f%% emptyOriginsCached=%d nearFieldFills=%d farFieldFills=%d "
            + "estFillHz=%.1f intervalFillRate=%.1fc/s fullPromoted=%d intervalFullRate=%.1fc/s "
            + "decorated=%d avgDecor=%.3fms maxDecor=%.3fms fullDecorCalls=%d avgFullDecor=%.3fms maxFullDecor=%.3fms "
            + "noiseCaveChunks=%d avgNoiseCave=%.3fms p50NoiseCave=%.3fms p95NoiseCave=%.3fms ancientCleanupCalls=%d ancientCleanupMs=%.3f riceCleanupCalls=%d riceCleanupMs=%.3f "
            + "fullDecorAutoDisabled=%s"
            ).formatted(
                detailedEnabled,
                LATENCY_RING_CAPACITY,
                execInfo,
                planSubmitted.sum(),
                planStarted.sum(),
                planCompleted.sum(),
                planFailed.sum(),
                planCancelled.sum(),
                planRetried.sum(),
                activePlanWorkers.get(),
                maxActivePlanWorkers.sum(),
                currentPending,
                oldestPendingMs,
                avgSampledQ,
                (double) maxSampledQueueDepth.sum(),
                filled,
                started,
                avgMillis(fillNanos.sum(), filled),
                fillSamples.p50Millis(),
                fillSamples.p95Millis(),
                fillSamples.p99Millis(),
                millis(maxFillNanos.sum()),
                avgMillis(planQueueNanos.sum(), filled),
                planQueueSamples.p95Millis(),
                planQueueSamples.p99Millis(),
                millis(maxPlanQueueNanos.sum()),
                avgMillis(planNanos.sum(), filled),
                planServiceSamples.p95Millis(),
                planServiceSamples.p99Millis(),
                avgMillis(applyHandoffNanos.sum(), filled),
                applyHandoffSamples.p99Millis(),
                avgMillis(applyNanos.sum(), filled),
                applySamples.p99Millis(),
                millis(planBlockedWaitNanos.sum()),
                avgMillis(heightWindowNanos.sum(), staged),
                avgMillis(surfaceGridNanos.sum(), staged),
                avgMillis(waterPlanningNanos.sum(), staged),
                avgMillis(finishWaterPlanningNanos.sum(), staged),
                avgMillis(riverIndexNanos.sum(), staged),
                avgMillis(orePlanningNanos.sum(), staged),
                oreSamples.p99Millis(),
                hitRatePercent(veinPlanHits.sum(), veinPlanMisses.sum()),
                hitRatePercent(sliceBagHits.sum(), sliceBagMisses.sum()),
                hitRatePercent(oreIndexHits.sum(), oreIndexMisses.sum()),
                emptyOriginsCached,
                nearFieldFills.sum(),
                farFieldFills.sum(),
                estFillHz,
                lastIntervalFillRate,
                fullPromoted,
                lastIntervalFullRate,
                decorated,
                avgMillis(decorationNanos.sum(), decorated),
                millis(maxDecorationNanos.sum()),
                fullCalls,
                avgMillis(fullDecorationNanos.sum(), fullCalls),
                millis(maxFullDecorationNanos.sum()),
                caves,
                avgMillis(noiseCaveNanos.sum(), caves),
                noiseCaveSamples.p50Millis(),
                noiseCaveSamples.p95Millis(),
                ancientCleanupCalls.sum(),
                millis(ancientCleanupNanos.sum()),
                riceCleanupCalls.sum(),
                millis(riceCleanupNanos.sum()),
                fullDecorDisabled
            );
    }

    String dumpLifecycle() {
        StringBuilder sb = new StringBuilder();
        sb.append("UKGeo lifecycle requested=").append(chunksRequested.sum())
          .append(" prefetchFirstSeen=").append(prefetchTicketsFirstSeen.sum())
          .append(" ring=").append(LATENCY_RING_CAPACITY)
          .append(" clientAck=not_observed_server_side");
        for (Stage stage : Stage.values()) {
            StageStats s = stages.get(stage);
            long count = s.count.sum();
            if (stage == Stage.FULL || stage == Stage.PACKET_QUEUED || stage == Stage.PACKET_SENT) {
                sb.append(" ").append(stage.name()).append("={count=").append(count).append("}");
            } else {
                sb.append(" ").append(stage.name()).append("={count=").append(count)
                  .append(",avgMs=").append(String.format("%.3f", avgMillis(s.totalNanos.sum(), count)))
                  .append(",p50Ms=").append(String.format("%.3f", s.ring.p50Millis()))
                  .append(",p95Ms=").append(String.format("%.3f", s.ring.p95Millis()))
                  .append(",p99Ms=").append(String.format("%.3f", s.ring.p99Millis()))
                  .append(",maxMs=").append(String.format("%.3f", millis(s.maxNanos.sum())))
                  .append("}");
            }
        }
        sb.append(" reqToNoise=").append(reqToNoiseStats.summary())
          .append(" reqToFull=").append(reqToFullStats.summary())
          .append(" reqToPacketQueued=").append(reqToPacketQueuedStats.summary())
          .append(" reqToPacketSent=").append(reqToPacketSentStats.summary())
          .append(" prefetchToFull=").append(prefetchToFullStats.summary());
        return sb.toString();
    }

    String dumpDetailed(UkGeoVegetationBiomeSource biomeSource, LakeSurface lakeSurface, String tileCacheSummary) {
        StringBuilder sb = new StringBuilder();
        sb.append("UKGeo detail");
        sb.append(" riverIndex={req=").append(riverIndexRequests.sum())
          .append(",built=").append(riverIndexBuilt.sum())
          .append(",nonEmpty=").append(riverIndexNonEmpty.sum())
          .append(",skipped=").append(riverIndexSkipped.sum())
          .append(",ms=").append(String.format("%.3f", millis(riverIndexNanos.sum())))
          .append(",maskProbes=").append(riverIndexMaskProbes.sum())
          .append(",samples=").append(riverIndexSamples.sum())
          .append("}");
        sb.append(" riverLookup={finiteHits=").append(riverFiniteHits.sum())
          .append(",finiteOutOfRadius=").append(riverFiniteOutOfRadius.sum())
          .append(",finiteMaskScans=").append(riverFiniteMaskCoordScans.sum())
          .append(",finiteMaskProbes=").append(riverFiniteMaskCoordProbes.sum())
          .append(",fallbackCalls=").append(riverFallbackCalls.sum())
          .append(",missingLayers=").append(riverFallbackMissingLayers.sum())
          .append(",sentinel255=").append(riverFallbackSentinel255.sum())
          .append(",fallbackIdxUsed=").append(riverFallbackIndexUsed.sum())
          .append(",fallbackDirect=").append(riverFallbackDirectScan.sum())
          .append(",callerRiver=").append(riverFallbackCallerComputeRiver.sum())
          .append(",callerArtifact=").append(riverFallbackCallerArtifact.sum())
          .append(",callerDebug=").append(riverFallbackCallerDebugOrSample.sum())
          .append("}");
        sb.append(" shore={despikeMs=").append(String.format("%.3f", millis(surfaceDespikeNanos.sum())))
          .append(",beachMs=").append(String.format("%.3f", millis(beachPlanNanos.sum())))
          .append(",beachChunks=").append(beachChunks.sum())
          .append(",beachFieldChunks=").append(beachFieldChunks.sum())
          .append(",oceanMs=").append(String.format("%.3f", millis(oceanFloorSlopeNanos.sum())))
          .append(",oceanProbes=").append(oceanSlopeProbes.sum())
          .append(",oceanRefines=").append(oceanSlopeRefines.sum())
          .append(",oceanEarlyOuts=").append(oceanSlopeEarlyOuts.sum())
          .append(",landMs=").append(String.format("%.3f", millis(shoreSmoothNanos.sum())))
          .append(",landProbes=").append(shoreSmoothProbes.sum())
          .append(",landRefines=").append(shoreSmoothRefines.sum())
          .append(",landEarlyOuts=").append(shoreSmoothEarlyOuts.sum())
          .append("}");
        sb.append(" waterBranches={lake=").append(waterBranchLakeCount.sum()).append("/").append(String.format("%.3fms", millis(waterBranchLakeNanos.sum())))
          .append(",river=").append(waterBranchRiverCount.sum()).append("/").append(String.format("%.3fms", millis(waterBranchRiverNanos.sum())))
          .append(",lakeBank=").append(waterBranchLakeBankCount.sum()).append("/").append(String.format("%.3fms", millis(waterBranchLakeBankNanos.sum())))
          .append(",other=").append(waterBranchOtherCount.sum()).append("/").append(String.format("%.3fms", millis(waterBranchOtherNanos.sum())))
          .append(",finishMs=").append(String.format("%.3f", millis(finishWaterPlanningNanos.sum())))
          .append("}");
        sb.append(" lakeSearch={nearest=").append(lakeNearestSearches.sum())
          .append(",mouthCalls=").append(lakeNearestRiverMouthCalls.sum())
          .append(",bankCalls=").append(lakeNearestBankCalls.sum())
          .append(",candidates=").append(lakeNearestCandidates.sum())
          .append(",nearestContains=").append(lakeNearestContainsCalls.sum())
          .append(",prunedBeforeContains=").append(lakeNearestPrunedBeforeContains.sum())
          .append(",coarseSkipped=").append(lakeNearestCoarseCellsSkipped.sum())
          .append(",edgeSearches=").append(lakeEdgeSearches.sum())
          .append(",edgeDryExits=").append(lakeEdgeDryCenterExits.sum())
          .append(",edgeContains=").append(lakeEdgeContainsCalls.sum());
        if (lakeSurface != null) {
            LakeSurface.MetricsSnapshot ls = lakeSurface.metricsSnapshot();
            sb.append(",planeResolves=").append(ls.planeResolves())
              .append(",planeMs=").append(String.format("%.3f", millis(ls.planeResolveNanos())))
              .append(",planeLockWaitMs=").append(String.format("%.3f", millis(ls.planeLockWaitNanos())));
        }
        sb.append("}");
        sb.append(" caves={chunks=").append(noiseCaveChunks.sum())
          .append(",solidTopsMs=").append(String.format("%.3f", millis(caveSolidTopsNanos.sum())))
          .append(",gridMs=").append(String.format("%.3f", millis(caveDensityGridNanos.sum())))
          .append(",gridNodes=").append(caveGridNodes.sum())
          .append(",noiseEvals=").append(caveNoiseEvals.sum())
          .append(",interpMs=").append(String.format("%.3f", millis(caveInterpNanos.sum())))
          .append(",interpPos=").append(caveInterpPositions.sum())
          .append(",eligCols=").append(caveEligibleColumns.sum())
          .append(",candidates=").append(caveCandidates.sum())
          .append(",threshMs=").append(String.format("%.3f", millis(caveThresholdNanos.sum())))
          .append(",selectMs=").append(String.format("%.3f", millis(caveSelectionNanos.sum())))
          .append(",selected=").append(caveSelectedCells.sum())
          .append(",recorded=").append(caveRecordedEdits.sum())
          .append(",smoothMs=").append(String.format("%.3f", millis(caveSmoothingNanos.sum())))
          .append(",smoothVisits=").append(caveSmoothingVisits.sum())
          .append(",smoothEdits=").append(caveSmoothingEdits.sum())
          .append(",aquiferDemoteMs=").append(String.format("%.3f", millis(caveAquiferDemoteNanos.sum())))
          .append(",aquiferDemoteEdits=").append(caveAquiferDemoteEdits.sum())
          .append(",writeMs=").append(String.format("%.3f", millis(caveWriteNanos.sum())))
          .append(",blocksWritten=").append(caveBlocksWritten.sum())
          .append(",cellsTotal=").append(caveCellsTotal.sum())
          .append(",cellsSkipSolid=").append(caveCellsSkippedSolid.sum())
          .append(",carvedAir=").append(caveCarvedAir.sum())
          .append(",carvedWater=").append(caveCarvedWater.sum())
          .append(",carvedLava=").append(caveCarvedLava.sum())
          .append(",aquiferDec=").append(caveAquiferDecisions.sum())
          .append(",aquiferSeal=").append(caveAquiferBarrierSeals.sum())
          .append(",aquiferTicks=").append(caveAquiferFluidTicks.sum())
          .append(",bothLegacy=").append(caveBothLegacyCarved.sum())
          .append(",bothVanilla=").append(caveBothVanillaCarved.sum())
          .append(",bothOverlap=").append(caveBothOverlap.sum())
          .append("}");
        sb.append(" caveCleanup={vein1Ms=").append(String.format("%.3f", millis(veinScan1Nanos.sum())))
          .append(",vein1Sec=").append(veinScan1SectionsExamined.sum()).append("/airSkip=").append(veinScan1SectionsSkippedAir.sum()).append("/palSkip=").append(veinScan1SectionsSkippedPalette.sum())
          .append(",vein1Pos=").append(veinScan1Positions.sum()).append(",vein1Reads=").append(veinScan1Reads.sum())
          .append(",vein1Match=").append(veinScan1PredicateMatches.sum()).append(",vein1Rm=").append(veinScan1Removed.sum())
          .append(",vanillaCarverMs=").append(String.format("%.3f", millis(vanillaCarverNanos.sum())))
          .append(",deepCaveMs=").append(String.format("%.3f", millis(deepCaveNanos.sum())))
          .append(",vein2Ms=").append(String.format("%.3f", millis(veinScan2Nanos.sum())))
          .append(",vein2Sec=").append(veinScan2SectionsExamined.sum()).append("/airSkip=").append(veinScan2SectionsSkippedAir.sum()).append("/palSkip=").append(veinScan2SectionsSkippedPalette.sum())
          .append(",vein2Pos=").append(veinScan2Positions.sum()).append(",vein2Reads=").append(veinScan2Reads.sum())
          .append(",vein2Match=").append(veinScan2PredicateMatches.sum()).append(",vein2Rm=").append(veinScan2Removed.sum())
          .append(",carverEnforceMs=").append(String.format("%.3f", millis(carverEnforceWaterNanos.sum())))
          .append(",strayWaterMs=").append(String.format("%.3f", millis(strayWaterCleanupNanos.sum())))
          .append(",straySec=").append(strayWaterSectionsExamined.sum()).append("/skip=").append(strayWaterSectionsSkipped.sum())
          .append(",strayPos=").append(strayWaterPositions.sum()).append(",strayReads=").append(strayWaterReads.sum()).append(",strayRm=").append(strayWaterRemoved.sum())
          .append(",fluidBoundaryMs=").append(String.format("%.3f", millis(surfaceFluidBoundaryNanos.sum())))
          .append(",fbSec=").append(surfaceFluidBoundarySectionsExamined.sum()).append("/skip=").append(surfaceFluidBoundarySectionsSkipped.sum())
          .append(",fbPos=").append(surfaceFluidBoundaryPositions.sum()).append(",fbReads=").append(surfaceFluidBoundaryReads.sum()).append(",fbSched=").append(surfaceFluidBoundaryScheduled.sum())
          .append(",surfEnforceMs=").append(String.format("%.3f", millis(surfaceEnforceWaterNanos.sum())))
          .append(",surfSnowMs=").append(String.format("%.3f", millis(surfaceSnowIceNanos.sum())))
          .append(",surfHmPrimeMs=").append(String.format("%.3f", millis(surfaceHeightmapPrimeNanos.sum())))
          .append(",surfWaterTicksMs=").append(String.format("%.3f", millis(surfaceWaterTicksNanos.sum())))
          .append("}");
        sb.append(" planMaps={chunkPlansPeak=").append(chunkPlansPeak.sum())
          .append(",chunkPlansTrim=").append(chunkPlansTrimmed.sum())
          .append(",decorPlansPeak=").append(decorationPlansPeak.sum())
          .append(",decorPlansTrim=").append(decorationPlansTrimmed.sum())
          .append(",surfHit=").append(surfacePlanHits.sum()).append(",surfMiss=").append(surfacePlanMisses.sum())
          .append(",decorHit=").append(decorationPlanHits.sum()).append(",decorMiss=").append(decorationPlanMisses.sum())
          .append("}");
        if (biomeSource != null) {
            sb.append(" biomes={").append(biomeSource.perfSummary()).append("}");
        }
        sb.append(" tileIo={").append(TileIoMetrics.snapshot().summary()).append("}");
        if (tileCacheSummary != null && !tileCacheSummary.isEmpty()) {
            sb.append(" tileCaches={").append(tileCacheSummary).append("}");
        }
        return sb.toString();
    }

    void reset() {
        fillsStarted.reset();
        chunksFilled.reset();
        fillNanos.reset();
        maxFillNanos.reset();
        planQueueNanos.reset();
        maxPlanQueueNanos.reset();
        planNanos.reset();
        maxPlanNanos.reset();
        applyHandoffNanos.reset();
        maxApplyHandoffNanos.reset();
        applyNanos.reset();
        maxApplyNanos.reset();
        baseWaitNanos.reset();
        heightWindowNanos.reset();
        surfaceGridNanos.reset();
        waterPlanningNanos.reset();
        orePlanningNanos.reset();
        plansStaged.reset();
        chunksDecorated.reset();
        decorationNanos.reset();
        maxDecorationNanos.reset();
        fullDecorationCalls.reset();
        fullDecorationNanos.reset();
        maxFullDecorationNanos.reset();
        ancientCleanupCalls.reset();
        ancientCleanupNanos.reset();
        riceCleanupCalls.reset();
        riceCleanupNanos.reset();
        noiseCaveChunks.reset();
        noiseCaveNanos.reset();
        veinPlanHits.reset();
        veinPlanMisses.reset();
        sliceBagHits.reset();
        sliceBagMisses.reset();
        oreIndexHits.reset();
        oreIndexMisses.reset();
        oreIndexNegHits.reset();
        nearFieldFills.reset();
        farFieldFills.reset();

        planSubmitted.reset();
        planStarted.reset();
        planCompleted.reset();
        planFailed.reset();
        planCancelled.reset();
        planRetried.reset();
        planBlockedWaitNanos.reset();
        maxActivePlanWorkers.reset();
        queueDepthAtSubmitSum.reset();
        maxQueueDepthAtSubmit.reset();
        queueSampleSum.reset();
        queueSampleCount.reset();
        maxSampledQueueDepth.reset();
        maxOldestQueuedNanos.reset();
        queuedSubmitNanos.clear();

        chunksRequested.reset();
        prefetchTicketsFirstSeen.reset();
        for (StageStats s : stages.values()) {
            s.reset();
        }
        reqToNoiseStats.reset();
        reqToFullStats.reset();
        reqToPacketQueuedStats.reset();
        reqToPacketSentStats.reset();
        prefetchToFullStats.reset();
        traces.clear();
        traceOrder.clear();

        planQueueSamples.reset();
        planServiceSamples.reset();
        applyHandoffSamples.reset();
        applySamples.reset();
        fillSamples.reset();
        oreSamples.reset();
        noiseCaveSamples.reset();
        queueDepthAtSubmitSamples.reset();

        lastLogNanos.set(0L);
        lastLogFilled.set(0L);
        lastIntervalFillRate = 0.0;
        lastFullRateNanos.set(0L);
        lastFullCount.set(0L);
        lastIntervalFullRate = 0.0;

        riverIndexRequests.reset();
        riverIndexBuilt.reset();
        riverIndexNonEmpty.reset();
        riverIndexSkipped.reset();
        riverIndexNanos.reset();
        riverIndexMaskProbes.reset();
        riverIndexSamples.reset();
        riverFallbackCalls.reset();
        riverFallbackMissingLayers.reset();
        riverFallbackSentinel255.reset();
        riverFallbackIndexUsed.reset();
        riverFallbackDirectScan.reset();
        riverFallbackCallerComputeRiver.reset();
        riverFallbackCallerArtifact.reset();
        riverFallbackCallerDebugOrSample.reset();
        riverFiniteHits.reset();
        riverFiniteOutOfRadius.reset();
        riverFiniteMaskCoordScans.reset();
        riverFiniteMaskCoordProbes.reset();

        surfaceDespikeNanos.reset();
        beachPlanNanos.reset();
        beachChunks.reset();
        beachFieldChunks.reset();
        oceanFloorSlopeNanos.reset();
        oceanSlopeProbes.reset();
        oceanSlopeRefines.reset();
        oceanSlopeEarlyOuts.reset();
        shoreSmoothNanos.reset();
        shoreSmoothProbes.reset();
        shoreSmoothRefines.reset();
        shoreSmoothEarlyOuts.reset();
        waterBranchLakeNanos.reset();
        waterBranchLakeCount.reset();
        waterBranchRiverNanos.reset();
        waterBranchRiverCount.reset();
        waterBranchLakeBankNanos.reset();
        waterBranchLakeBankCount.reset();
        waterBranchOtherNanos.reset();
        waterBranchOtherCount.reset();
        finishWaterPlanningNanos.reset();
        lakeNearestSearches.reset();
        lakeNearestRiverMouthCalls.reset();
        lakeNearestBankCalls.reset();
        lakeNearestCandidates.reset();
        lakeNearestContainsCalls.reset();
        lakeNearestPrunedBeforeContains.reset();
        lakeNearestCoarseCellsSkipped.reset();
        lakeEdgeSearches.reset();
        lakeEdgeDryCenterExits.reset();
        lakeEdgeContainsCalls.reset();

        caveSolidTopsNanos.reset();
        caveDensityGridNanos.reset();
        caveGridNodes.reset();
        caveNoiseEvals.reset();
        caveInterpNanos.reset();
        caveInterpPositions.reset();
        caveEligibleColumns.reset();
        caveCandidates.reset();
        caveThresholdNanos.reset();
        caveSelectionNanos.reset();
        caveSelectedCells.reset();
        caveRecordedEdits.reset();
        caveSmoothingNanos.reset();
        caveSmoothingVisits.reset();
        caveSmoothingEdits.reset();
        caveAquiferDemoteNanos.reset();
        caveAquiferDemoteEdits.reset();
        caveWriteNanos.reset();
        caveBlocksWritten.reset();
        caveCellsTotal.reset();
        caveCellsSkippedSolid.reset();
        caveCarvedAir.reset();
        caveCarvedWater.reset();
        caveCarvedLava.reset();
        caveAquiferDecisions.reset();
        caveAquiferBarrierSeals.reset();
        caveAquiferFluidTicks.reset();
        caveBothLegacyCarved.reset();
        caveBothVanillaCarved.reset();
        caveBothOverlap.reset();

        veinScan1Nanos.reset();
        veinScan1SectionsExamined.reset();
        veinScan1SectionsSkippedAir.reset();
        veinScan1SectionsSkippedPalette.reset();
        veinScan1Positions.reset();
        veinScan1Reads.reset();
        veinScan1PredicateMatches.reset();
        veinScan1Removed.reset();
        vanillaCarverNanos.reset();
        deepCaveNanos.reset();
        veinScan2Nanos.reset();
        veinScan2SectionsExamined.reset();
        veinScan2SectionsSkippedAir.reset();
        veinScan2SectionsSkippedPalette.reset();
        veinScan2Positions.reset();
        veinScan2Reads.reset();
        veinScan2PredicateMatches.reset();
        veinScan2Removed.reset();
        carverEnforceWaterNanos.reset();
        strayWaterCleanupNanos.reset();
        strayWaterSectionsExamined.reset();
        strayWaterSectionsSkipped.reset();
        strayWaterPositions.reset();
        strayWaterReads.reset();
        strayWaterRemoved.reset();
        surfaceFluidBoundaryNanos.reset();
        surfaceFluidBoundarySectionsExamined.reset();
        surfaceFluidBoundarySectionsSkipped.reset();
        surfaceFluidBoundaryPositions.reset();
        surfaceFluidBoundaryReads.reset();
        surfaceFluidBoundaryScheduled.reset();
        surfaceEnforceWaterNanos.reset();
        surfaceSnowIceNanos.reset();
        surfaceHeightmapPrimeNanos.reset();
        surfaceWaterTicksNanos.reset();

        chunkPlansPeak.reset();
        chunkPlansTrimmed.reset();
        decorationPlansPeak.reset();
        decorationPlansTrimmed.reset();
        surfacePlanHits.reset();
        surfacePlanMisses.reset();
        decorationPlanHits.reset();
        decorationPlanMisses.reset();
    }

    static void addMax(LongAdder adder, long value) {
        synchronized (adder) {
            long current = adder.sum();
            if (value > current) {
                adder.add(value - current);
            }
        }
    }

    static double avgMillis(long nanos, long count) {
        return count <= 0 ? 0.0 : millis(nanos / count);
    }

    static double millis(long nanos) {
        return nanos / 1_000_000.0;
    }

    private static double hitRatePercent(long hits, long misses) {
        long total = hits + misses;
        return total <= 0L ? 0.0 : (100.0 * hits) / total;
    }

    static final class StageStats {
        final LongAdder count = new LongAdder();
        final LongAdder totalNanos = new LongAdder();
        final LongAdder maxNanos = new LongAdder();
        final SampleRing ring = new SampleRing(LATENCY_RING_CAPACITY);

        void record(long nanos) {
            count.increment();
            totalNanos.add(nanos);
            addMax(maxNanos, nanos);
            ring.add(nanos);
        }

        void reset() {
            count.reset();
            totalNanos.reset();
            maxNanos.reset();
            ring.reset();
        }

        String summary() {
            long c = count.sum();
            return "{count=%d,avgMs=%.3f,p50Ms=%.3f,p95Ms=%.3f,p99Ms=%.3f,maxMs=%.3f}".formatted(
                c,
                avgMillis(totalNanos.sum(), c),
                ring.p50Millis(),
                ring.p95Millis(),
                ring.p99Millis(),
                millis(maxNanos.sum())
            );
        }
    }

    static final class SampleRing {
        private final long[] samples;
        private int index;
        private int count;

        SampleRing(int capacity) {
            this.samples = new long[Math.max(1, capacity)];
        }

        synchronized void add(long value) {
            samples[index] = value;
            index = (index + 1) % samples.length;
            if (count < samples.length) {
                count++;
            }
        }

        synchronized void reset() {
            index = 0;
            count = 0;
            Arrays.fill(samples, 0L);
        }

        synchronized double percentileMillis(double quantile) {
            if (count <= 0) {
                return 0.0;
            }
            long[] copy = Arrays.copyOf(samples, count);
            Arrays.sort(copy);
            int idx = Math.min(count - 1, Math.max(0, (int) Math.ceil(quantile * count) - 1));
            return copy[idx] / 1_000_000.0;
        }

        double p50Millis() { return percentileMillis(0.50); }
        double p95Millis() { return percentileMillis(0.95); }
        double p99Millis() { return percentileMillis(0.99); }
    }

    private static final class ChunkTrace {
        long firstObservedNanos;
        long prefetchTicketNanos;
        long noiseDoneNanos;
        long fullPromotedNanos;
        long packetQueuedNanos;
        long packetSentNanos;
        boolean noiseRecorded;
        boolean fullRecorded;
        boolean queuedRecorded;
        boolean sentRecorded;

        ChunkTrace(long firstObservedNanos) {
            this.firstObservedNanos = firstObservedNanos;
        }
    }

    static final class WaterPlanStats {
        long riverIndexRequests;
        long riverIndexBuilt;
        long riverIndexNonEmpty;
        long riverIndexSkipped;
        long riverIndexNanos;
        long riverIndexMaskProbes;
        long riverIndexSamples;
        long riverFallbackCalls;
        long riverFallbackMissingLayers;
        long riverFallbackSentinel255;
        long riverFallbackIndexUsed;
        long riverFallbackDirectScan;
        long riverFallbackCallerComputeRiver;
        long riverFallbackCallerArtifact;
        long riverFallbackCallerDebugOrSample;
        long riverFiniteHits;
        long riverFiniteOutOfRadius;
        long riverFiniteMaskCoordScans;
        long riverFiniteMaskCoordProbes;

        long surfaceDespikeNanos;
        long beachPlanNanos;
        long beachChunks;
        long beachFieldChunks;
        long oceanFloorSlopeNanos;
        long oceanSlopeProbes;
        long oceanSlopeRefines;
        long oceanSlopeEarlyOuts;
        long shoreSmoothNanos;
        long shoreSmoothProbes;
        long shoreSmoothRefines;
        long shoreSmoothEarlyOuts;

        long waterBranchLakeNanos;
        long waterBranchLakeCount;
        long waterBranchRiverNanos;
        long waterBranchRiverCount;
        long waterBranchLakeBankNanos;
        long waterBranchLakeBankCount;
        long waterBranchOtherNanos;
        long waterBranchOtherCount;
        long finishWaterPlanningNanos;

        long lakeNearestSearches;
        long lakeNearestRiverMouthCalls;
        long lakeNearestBankCalls;
        long lakeNearestCandidates;
        long lakeNearestContainsCalls;
        long lakeNearestPrunedBeforeContains;
        long lakeNearestCoarseCellsSkipped;
        long lakeEdgeSearches;
        long lakeEdgeDryCenterExits;
        long lakeEdgeContainsCalls;
    }

    static final class VeinScanStats {
        long nanos;
        long sectionsExamined;
        long sectionsSkippedAir;
        long sectionsSkippedPalette;
        long positions;
        long reads;
        long predicateMatches;
        long removed;
    }
}
