package com.ukgeo.worldgen;

import java.io.IOException;
import java.util.OptionalDouble;
import java.util.OptionalInt;

/**
 * In-memory height samples for a block window. Avoids per-sample tile loading during chunk generation.
 */
final class HeightTileWindow {
    static final short NODATA = R16HeightTileLayer.NODATA;
    /** Squared-distance sentinel larger than any searchable ocean-floor radius squared. */
    static final int INF_DIST_SQ = 1 << 28;
    /**
     * Minimum 4-connected ocean-floor seed component size. Smaller islets/marsh patches are
     * dropped so they cannot paint circular nearshore shelves in open water.
     */
    static final int OCEAN_FLOOR_MIN_LAND_COMPONENT = Integer.getInteger("ukgeo.oceanFloorMinLandComponent", 48);

    private final int originBlockX;
    private final int originBlockZ;
    private final int centerMinX;
    private final int centerMinZ;
    private final int sizeX;
    private final int sizeZ;
    private final short[] samples;
    private final int manifestMinX;
    private final int manifestMaxX;
    private final int manifestMinZ;
    private final int manifestMaxZ;
    private final int tileSize;
    private final int windowMinTileX;
    private final int windowMinTileZ;
    private final int windowTilesW;
    private final byte[] windowTileStates;
    private final boolean allTilesValidData;
    private volatile byte anyLandState;
    private volatile ShoreWaterBox shoreWaterBox;
    /** Lazy Felzenszwalb Euclidean squared distance to nearest dry-land seed (emergent after scaling). */
    private volatile int[] landDistSq;
    /**
     * Lazy Felzenszwalb Euclidean squared distance to nearest ocean-floor land seed
     * (stricter than dry-land: kills 1-wide marsh fingers that paint concentric floor rings).
     */
    private volatile int[] oceanFloorDistSq;
    /**
     * Lazy shore-smooth water distance matching stepped lattice + local box refine (historical
     * {@code nearestHeightSample} water path). Not exact Euclidean EDT — exact water distance
     * changes {@code RiverBankFit.shoreSurfaceY} vs step-4+refine.
     * <p>{@link #shoreWaterLatticeDistSq} is the lattice-phase field (coarse EDT per step phase).
     * {@link #shoreWaterDistSq} caches refined results; {@link #SHORE_WATER_UNCOMPUTED} until refined.
     */
    private volatile int[] shoreWaterLatticeDistSq;
    private volatile int[] shoreWaterDistSq;
    private volatile boolean[] shoreWaterMask;
    private volatile int shoreWaterBuildRadius = -1;
    private volatile int shoreWaterBuildStep = -1;
    /** Sentinel in {@link #shoreWaterDistSq}: lattice ready, refine not yet applied. */
    static final int SHORE_WATER_UNCOMPUTED = -1;
    /** Lazy component-filtered ocean-floor seed mask (true = keeps seeding the ocean-floor EDT). */
    private volatile boolean[] oceanFloorSeeds;
    /** Lazy: any NODATA/dm&lt;=0 sample (ocean-floor EDT may be needed). */
    private volatile byte anyOceanFloorQueryState;
    /** Cached emergesAboveSea classification for samples; rebuilt when landSeedPolicy changes. */
    private volatile boolean[] emergentSamples;
    private volatile DryLandSeedPolicy landSeedPolicy = new DryLandSeedPolicy(1.0, 0.0, 120.0);

    private record ShoreWaterBox(int minX, int maxX, int minZ, int maxZ, boolean hasWater) {
    }

    private HeightTileWindow(
        int originBlockX,
        int originBlockZ,
        int centerMinX,
        int centerMinZ,
        int sizeX,
        int sizeZ,
        short[] samples,
        int manifestMinX,
        int manifestMaxX,
        int manifestMinZ,
        int manifestMaxZ,
        int tileSize,
        int windowMinTileX,
        int windowMinTileZ,
        int windowTilesW,
        byte[] windowTileStates,
        boolean allTilesValidData
    ) {
        this.originBlockX = originBlockX;
        this.originBlockZ = originBlockZ;
        this.centerMinX = centerMinX;
        this.centerMinZ = centerMinZ;
        this.sizeX = sizeX;
        this.sizeZ = sizeZ;
        this.samples = samples;
        this.manifestMinX = manifestMinX;
        this.manifestMaxX = manifestMaxX;
        this.manifestMinZ = manifestMinZ;
        this.manifestMaxZ = manifestMaxZ;
        this.tileSize = tileSize;
        this.windowMinTileX = windowMinTileX;
        this.windowMinTileZ = windowMinTileZ;
        this.windowTilesW = windowTilesW;
        this.windowTileStates = windowTileStates;
        this.allTilesValidData = allTilesValidData;
    }

    static HeightTileWindow forChunk(R16HeightTileLayer layer, TileManifest manifest, int chunkMinX, int chunkMinZ, int margin) throws IOException {
        int minBlockX = chunkMinX - margin;
        int minBlockZ = chunkMinZ - margin;
        int maxBlockX = chunkMinX + 15 + margin;
        int maxBlockZ = chunkMinZ + 15 + margin;
        int sizeX = maxBlockX - minBlockX + 1;
        int sizeZ = maxBlockZ - minBlockZ + 1;
        short[] samples = new short[sizeX * sizeZ];
        java.util.Arrays.fill(samples, NODATA);

        int tileSize = manifest.tileSize;
        int rawMinTileX = floorDiv(minBlockX - manifest.minecraftMinX, tileSize);
        int rawMaxTileX = floorDiv(maxBlockX - manifest.minecraftMinX, tileSize);
        int rawMinTileZ = floorDiv(minBlockZ - manifest.minecraftMinZ, tileSize);
        int rawMaxTileZ = floorDiv(maxBlockZ - manifest.minecraftMinZ, tileSize);
        int tilesW = Math.max(1, rawMaxTileX - rawMinTileX + 1);
        int tilesH = Math.max(1, rawMaxTileZ - rawMinTileZ + 1);
        byte[] tileStates = new byte[tilesW * tilesH];
        boolean allValid = true;

        for (int tileZ = rawMinTileZ; tileZ <= rawMaxTileZ; tileZ++) {
            int tzIdx = tileZ - rawMinTileZ;
            boolean validTileZ = tileZ >= 0 && tileZ < manifest.tilesZ();
            int tileWorldMinZ = manifest.minecraftMinZ + tileZ * tileSize;
            int tileWorldMaxZ = tileWorldMinZ + tileSize - 1;
            int copyMinZ = Math.max(minBlockZ, tileWorldMinZ);
            int copyMaxZ = Math.min(maxBlockZ, Math.min(tileWorldMaxZ, manifest.minecraftMaxZ));
            for (int tileX = rawMinTileX; tileX <= rawMaxTileX; tileX++) {
                int txIdx = tileX - rawMinTileX;
                if (!validTileZ || tileX < 0 || tileX >= manifest.tilesX()) {
                    tileStates[tzIdx * tilesW + txIdx] = R16HeightTileLayer.TILE_MISSING;
                    allValid = false;
                    continue;
                }
                R16HeightTileLayer.LoadedTile loaded = layer.readLoadedTile(new TileCoord(tileX, tileZ));
                byte ts = loaded.tileState();
                tileStates[tzIdx * tilesW + txIdx] = ts;
                if (ts != R16HeightTileLayer.TILE_VALID_DATA) {
                    allValid = false;
                    continue;
                }
                if (copyMinZ > copyMaxZ) {
                    continue;
                }
                int tileWorldMinX = manifest.minecraftMinX + tileX * tileSize;
                int tileWorldMaxX = tileWorldMinX + tileSize - 1;
                int copyMinX = Math.max(minBlockX, tileWorldMinX);
                int copyMaxX = Math.min(maxBlockX, Math.min(tileWorldMaxX, manifest.minecraftMaxZ >= manifest.minecraftMinZ ? manifest.minecraftMaxX : tileWorldMaxX));
                if (copyMinX > copyMaxX) {
                    continue;
                }
                short[] tile = loaded.samples();
                int length = copyMaxX - copyMinX + 1;
                int srcX = copyMinX - tileWorldMinX;
                int dstX = copyMinX - minBlockX;
                for (int worldZ = copyMinZ; worldZ <= copyMaxZ; worldZ++) {
                    int srcZ = worldZ - tileWorldMinZ;
                    int dstZ = worldZ - minBlockZ;
                    System.arraycopy(tile, srcZ * tileSize + srcX, samples, dstZ * sizeX + dstX, length);
                }
            }
        }
        return new HeightTileWindow(
            minBlockX, minBlockZ, chunkMinX, chunkMinZ, sizeX, sizeZ, samples,
            manifest.minecraftMinX, manifest.minecraftMaxX, manifest.minecraftMinZ, manifest.minecraftMaxZ,
            tileSize, rawMinTileX, rawMinTileZ, tilesW, tileStates, allValid
        );
    }

    R16HeightTileLayer.HeightSampleState sampleState(int worldX, int worldZ) {
        if (worldX < manifestMinX || worldX > manifestMaxX || worldZ < manifestMinZ || worldZ > manifestMaxZ) {
            return R16HeightTileLayer.HeightSampleState.OUT_OF_BOUNDS;
        }
        int localX = worldX - originBlockX;
        int localZ = worldZ - originBlockZ;
        if (localX < 0 || localZ < 0 || localX >= sizeX || localZ >= sizeZ) {
            return R16HeightTileLayer.HeightSampleState.OUT_OF_BOUNDS;
        }
        if (!allTilesValidData) {
            int tx = floorDiv(worldX - manifestMinX, tileSize) - windowMinTileX;
            int tz = floorDiv(worldZ - manifestMinZ, tileSize) - windowMinTileZ;
            byte ts = windowTileStates[tz * windowTilesW + tx];
            if (ts == R16HeightTileLayer.TILE_MISSING) {
                return R16HeightTileLayer.HeightSampleState.MISSING_REGION;
            }
            if (ts == R16HeightTileLayer.TILE_EMPTY) {
                return R16HeightTileLayer.HeightSampleState.EMPTY_TILE;
            }
            if (ts == R16HeightTileLayer.TILE_CORRUPT) {
                return R16HeightTileLayer.HeightSampleState.CORRUPT;
            }
        }
        short raw = samples[localZ * sizeX + localX];
        if (raw == NODATA) {
            return R16HeightTileLayer.HeightSampleState.NODATA;
        }
        return raw < 0
            ? R16HeightTileLayer.HeightSampleState.NEGATIVE_BATHY
            : R16HeightTileLayer.HeightSampleState.VALID;
    }

    void setLandSeedPolicy(DryLandSeedPolicy policy) {
        this.landSeedPolicy = policy == null ? new DryLandSeedPolicy(1.0, 0.0, 120.0) : policy;
        landDistSq = null;
        oceanFloorDistSq = null;
        oceanFloorSeeds = null;
        shoreWaterLatticeDistSq = null;
        shoreWaterDistSq = null;
        shoreWaterMask = null;
        shoreWaterBuildRadius = -1;
        shoreWaterBuildStep = -1;
        emergentSamples = null;
        anyLandState = 0;
        anyOceanFloorQueryState = 0;
    }

    DryLandSeedPolicy landSeedPolicy() {
        return landSeedPolicy;
    }

    boolean containsAnyLand() {
        byte state = anyLandState;
        if (state != 0) {
            return state > 0;
        }
        boolean[] emerges = ensureEmergentSamples();
        boolean found = false;
        for (int i = 0; i < emerges.length; i++) {
            if (isDryLandSeed(i, emerges)) {
                found = true;
                break;
            }
        }
        anyLandState = (byte) (found ? 1 : -1);
        return found;
    }

    /**
     * True when any sample is represented ocean ({@code NODATA} or {@code dm <= 0}), so
     * {@code waterFloorY} may call ocean-floor distance. False → skip ocean-floor seed+EDT.
     */
    boolean mayNeedOceanFloorSlope() {
        byte state = anyOceanFloorQueryState;
        if (state != 0) {
            return state > 0;
        }
        short[] s = samples;
        boolean found = false;
        for (int i = 0; i < s.length; i++) {
            int v = R16HeightTileLayer.normalizeSample(s[i]);
            if (v == NODATA || v <= 0) {
                found = true;
                break;
            }
        }
        anyOceanFloorQueryState = (byte) (found ? 1 : -1);
        return found;
    }


    /**
     * Conservative: false only when every sample within {@code margin} of the window's chunk is valid
     * land above 0 m. Returns true when the window does not cover that box.
     */
    boolean mayHaveWaterNearChunk(int margin) {
        int minX = centerMinX - margin;
        int minZ = centerMinZ - margin;
        int maxX = centerMinX + 15 + margin;
        int maxZ = centerMinZ + 15 + margin;
        if (!coversBox(minX, minZ, maxX, maxZ)) {
            return true;
        }
        short[] s = samples;
        for (int rz = minZ - originBlockZ; rz <= maxZ - originBlockZ; rz++) {
            int row = rz * sizeX;
            for (int rx = minX - originBlockX; rx <= maxX - originBlockX; rx++) {
                int v = R16HeightTileLayer.normalizeSample(s[row + rx]);
                if (v == NODATA || v <= 0) {
                    return true;
                }
            }
        }
        return false;
    }

    boolean mayHaveWaterInDisk(int x, int z, int radius, int border) {
        if (radius < 0 || border < 0) {
            return true;
        }
        ShoreWaterBox box = shoreWaterBox;
        int expectedMinX = centerMinX - border - radius;
        int expectedMaxX = centerMinX + 15 + border + radius;
        int expectedMinZ = centerMinZ - border - radius;
        int expectedMaxZ = centerMinZ + 15 + border + radius;
        if (box == null
            || box.minX != expectedMinX || box.maxX != expectedMaxX
            || box.minZ != expectedMinZ || box.maxZ != expectedMaxZ) {
            if (!coversBox(expectedMinX, expectedMinZ, expectedMaxX, expectedMaxZ)) {
                return true;
            }
            boolean foundWater = false;
            int relMinZ = expectedMinZ - originBlockZ;
            int relMaxZ = expectedMaxZ - originBlockZ;
            int relMinX = expectedMinX - originBlockX;
            int relMaxX = expectedMaxX - originBlockX;
            short[] s = samples;
            int w = sizeX;
            outer:
            for (int rz = relMinZ; rz <= relMaxZ; rz++) {
                int row = rz * w;
                for (int rx = relMinX; rx <= relMaxX; rx++) {
                    int v = R16HeightTileLayer.normalizeSample(s[row + rx]);
                    if (v == NODATA || v <= 0) {
                        foundWater = true;
                        break outer;
                    }
                }
            }
            box = new ShoreWaterBox(expectedMinX, expectedMaxX, expectedMinZ, expectedMaxZ, foundWater);
            shoreWaterBox = box;
        }
        if (x - radius < box.minX || x + radius > box.maxX
            || z - radius < box.minZ || z + radius > box.maxZ) {
            return true;
        }
        return box.hasWater;
    }

    boolean coversBox(int minX, int minZ, int maxX, int maxZ) {
        return minX >= originBlockX && maxX < originBlockX + sizeX
            && minZ >= originBlockZ && maxZ < originBlockZ + sizeZ;
    }

    /**
     * Exact Euclidean distance in blocks to the nearest dry-land seed (emerges above sea after
     * scaling/rounding, with neighbourhood / islet support) within {@code maxRadius}, using a
     * lazy amortized EDT over this window. Empty when no such land exists inside the radius
     * (or the query falls outside the window).
     */
    OptionalDouble nearestLandBlocks(int worldX, int worldZ, int maxRadius) {
        double blocks = nearestLandBlocksOrNeg(worldX, worldZ, maxRadius);
        return blocks < 0.0 ? OptionalDouble.empty() : OptionalDouble.of(blocks);
    }

    /**
     * @return Euclidean land distance in blocks, or {@code -1} when none exists within {@code maxRadius}.
     */
    double nearestLandBlocksOrNeg(int worldX, int worldZ, int maxRadius) {
        return nearestBlocksOrNeg(ensureLandDistanceField(), worldX, worldZ, maxRadius);
    }

    /**
     * Exact Euclidean distance in blocks to the nearest ocean-floor land seed within {@code maxRadius}.
     * Returns {@code -1} when none exists inside the radius (or the query falls outside the window).
     */
    double nearestOceanFloorLandBlocksOrNeg(int worldX, int worldZ, int maxRadius) {
        if (!mayNeedOceanFloorSlope()) {
            return -1.0;
        }
        return nearestBlocksOrNeg(ensureOceanFloorDistanceField(), worldX, worldZ, maxRadius);
    }

    /**
     * Shore-smooth water distance matching step+refine lattice search ({@code NODATA} or {@code dm <= 0}).
     * @return blocks, or {@code -1} if none within {@code maxRadius}.
     */
    double nearestShoreWaterBlocksOrNeg(int worldX, int worldZ, int maxRadius, int step) {
        int safeStep = Math.max(1, step);
        ensureShoreWaterLatticeField(maxRadius, safeStep);
        int localX = worldX - originBlockX;
        int localZ = worldZ - originBlockZ;
        if (localX < 0 || localZ < 0 || localX >= sizeX || localZ >= sizeZ || maxRadius < 0) {
            return -1.0;
        }
        int idx = localZ * sizeX + localX;
        int[] refined = shoreWaterDistSq;
        int distSq = refined[idx];
        if (distSq == SHORE_WATER_UNCOMPUTED) {
            distSq = refineShoreWaterAt(idx, localX, localZ, maxRadius, safeStep);
            refined[idx] = distSq;
        }
        if (distSq >= INF_DIST_SQ) {
            return -1.0;
        }
        long maxSq = (long) maxRadius * (long) maxRadius;
        if (distSq > maxSq) {
            return -1.0;
        }
        return Math.sqrt(distSq);
    }

    private void ensureShoreWaterLatticeField(int radius, int step) {
        int[] field = shoreWaterLatticeDistSq;
        if (field != null && shoreWaterBuildRadius == radius && shoreWaterBuildStep == step) {
            return;
        }
        synchronized (this) {
            if (shoreWaterLatticeDistSq != null && shoreWaterBuildRadius == radius && shoreWaterBuildStep == step) {
                return;
            }
            buildShoreWaterLatticeField(radius, step);
        }
    }

    /**
     * Lattice-phase distances via per-phase coarse Felzenszwalb EDT (same minima as stepped lattice
     * scan). Refine is applied lazily per queried cell so inland window cells are not paid for.
     */
    private void buildShoreWaterLatticeField(int radius, int step) {
        int n = sizeX * sizeZ;
        boolean[] water = new boolean[n];
        short[] s = samples;
        boolean any = false;
        for (int i = 0; i < n; i++) {
            int v = R16HeightTileLayer.normalizeSample(s[i]);
            boolean w = v == NODATA || v <= 0;
            water[i] = w;
            any |= w;
        }
        int[] lattice = new int[n];
        java.util.Arrays.fill(lattice, INF_DIST_SQ);
        int[] refined = new int[n];
        java.util.Arrays.fill(refined, SHORE_WATER_UNCOMPUTED);
        shoreWaterMask = water;
        if (!any || radius < 0) {
            shoreWaterLatticeDistSq = lattice;
            shoreWaterDistSq = refined;
            shoreWaterBuildRadius = radius;
            shoreWaterBuildStep = step;
            return;
        }

        EdtScratch scratch = EDT_SCRATCH.get();
        int maxCoarse = (Math.max(sizeX, sizeZ) + step - 1) / step + 2;
        scratch.ensure(Math.max(maxCoarse, Math.max(sizeX, sizeZ)));
        int[] line = scratch.line;
        int[] envelope = scratch.envelope;
        double[] zb = scratch.zb;
        // Temporary coarse buffer reused per phase.
        int[] coarse = new int[maxCoarse * maxCoarse];

        for (int pz = 0; pz < step; pz++) {
            for (int px = 0; px < step; px++) {
                int coarseW = (sizeX - px + step - 1) / step;
                int coarseH = (sizeZ - pz + step - 1) / step;
                if (coarseW <= 0 || coarseH <= 0) {
                    continue;
                }
                boolean anySeed = false;
                for (int cz = 0; cz < coarseH; cz++) {
                    int wz = pz + cz * step;
                    int wRow = wz * sizeX;
                    int cRow = cz * coarseW;
                    for (int cx = 0; cx < coarseW; cx++) {
                        int wx = px + cx * step;
                        if (water[wRow + wx]) {
                            coarse[cRow + cx] = 0;
                            anySeed = true;
                        } else {
                            coarse[cRow + cx] = INF_DIST_SQ;
                        }
                    }
                }
                if (!anySeed) {
                    continue;
                }
                for (int x = 0; x < coarseW; x++) {
                    squaredDistance1d(coarse, x, coarseW, coarseH, line, envelope, zb);
                }
                for (int z = 0; z < coarseH; z++) {
                    squaredDistance1d(coarse, z * coarseW, 1, coarseW, line, envelope, zb);
                }
                long stepSq = (long) step * (long) step;
                for (int cz = 0; cz < coarseH; cz++) {
                    int wz = pz + cz * step;
                    int wRow = wz * sizeX;
                    int cRow = cz * coarseW;
                    for (int cx = 0; cx < coarseW; cx++) {
                        int c = coarse[cRow + cx];
                        if (c >= INF_DIST_SQ) {
                            continue;
                        }
                        long blockSq = c * stepSq;
                        if (blockSq >= INF_DIST_SQ) {
                            continue;
                        }
                        lattice[wRow + px + cx * step] = (int) blockSq;
                    }
                }
            }
        }

        shoreWaterLatticeDistSq = lattice;
        shoreWaterDistSq = refined;
        shoreWaterBuildRadius = radius;
        shoreWaterBuildStep = step;
    }

    /** Lattice seed recovery (scan-order tie-break) + local box refine; returns INF when empty. */
    private int refineShoreWaterAt(int idx, int localX, int localZ, int radius, int step) {
        int latticeDistSq = shoreWaterLatticeDistSq[idx];
        if (latticeDistSq >= INF_DIST_SQ) {
            return INF_DIST_SQ;
        }
        boolean[] water = shoreWaterMask;
        int radiusSquared = radius * radius;
        int bestDx = 0;
        int bestDz = 0;
        boolean found = false;
        // First lattice water at this exact distSq in scan order == historical tie-break.
        outer:
        for (int dz = -radius; dz <= radius; dz += step) {
            int wz = localZ + dz;
            if (wz < 0 || wz >= sizeZ) {
                continue;
            }
            int wRow = wz * sizeX;
            int dzSq = dz * dz;
            for (int dx = -radius; dx <= radius; dx += step) {
                int d2 = dzSq + dx * dx;
                if (d2 != latticeDistSq || d2 > radiusSquared) {
                    continue;
                }
                int wx = localX + dx;
                if (wx < 0 || wx >= sizeX) {
                    continue;
                }
                if (water[wRow + wx]) {
                    bestDx = dx;
                    bestDz = dz;
                    found = true;
                    break outer;
                }
            }
        }
        if (!found) {
            return INF_DIST_SQ;
        }
        int best = latticeDistSq;
        if (step <= 1) {
            return best;
        }
        int minDx = Math.max(-radius, bestDx - step);
        int maxDx = Math.min(radius, bestDx + step);
        int minDz = Math.max(-radius, bestDz - step);
        int maxDz = Math.min(radius, bestDz + step);
        for (int dz = minDz; dz <= maxDz; dz++) {
            int wz = localZ + dz;
            if (wz < 0 || wz >= sizeZ) {
                continue;
            }
            int wRow = wz * sizeX;
            int dzSq = dz * dz;
            for (int dx = minDx; dx <= maxDx; dx++) {
                int candidate = dzSq + dx * dx;
                if (candidate >= best || candidate > radiusSquared) {
                    continue;
                }
                int wx = localX + dx;
                if (wx < 0 || wx >= sizeX) {
                    continue;
                }
                if (water[wRow + wx]) {
                    best = candidate;
                }
            }
        }
        return best;
    }

    private double nearestBlocksOrNeg(int[] field, int worldX, int worldZ, int maxRadius) {
        int localX = worldX - originBlockX;
        int localZ = worldZ - originBlockZ;
        if (localX < 0 || localZ < 0 || localX >= sizeX || localZ >= sizeZ || maxRadius < 0) {
            return -1.0;
        }
        int distSq = field[localZ * sizeX + localX];
        if (distSq >= INF_DIST_SQ) {
            return -1.0;
        }
        long maxSq = (long) maxRadius * (long) maxRadius;
        if (distSq > maxSq) {
            return -1.0;
        }
        return Math.sqrt(distSq);
    }

    private int[] ensureLandDistanceField() {
        int[] field = landDistSq;
        if (field != null) {
            return field;
        }
        synchronized (this) {
            field = landDistSq;
            if (field != null) {
                return field;
            }
            field = buildDistanceField(true);
            landDistSq = field;
            return field;
        }
    }

    private int[] ensureOceanFloorDistanceField() {
        int[] field = oceanFloorDistSq;
        if (field != null) {
            return field;
        }
        synchronized (this) {
            field = oceanFloorDistSq;
            if (field != null) {
                return field;
            }
            field = buildDistanceField(false);
            oceanFloorDistSq = field;
            return field;
        }
    }

    /** @param dryLand true → dry-land seeds (beaches); false → ocean-floor seeds (shelf slope). */
    private int[] buildDistanceField(boolean dryLand) {
        int[] field = new int[sizeX * sizeZ];
        boolean anyLand = false;
        if (dryLand) {
            boolean[] emerges = ensureEmergentSamples();
            for (int i = 0; i < field.length; i++) {
                if (isDryLandSeed(i, emerges)) {
                    field[i] = 0;
                    anyLand = true;
                } else {
                    field[i] = INF_DIST_SQ;
                }
            }
        } else {
            boolean[] seeds = ensureOceanFloorSeeds();
            for (int i = 0; i < field.length; i++) {
                if (seeds[i]) {
                    field[i] = 0;
                    anyLand = true;
                } else {
                    field[i] = INF_DIST_SQ;
                }
            }
        }
        if (!anyLand) {
            return field;
        }
        EdtScratch scratch = EDT_SCRATCH.get();
        scratch.ensure(Math.max(sizeX, sizeZ));
        int[] line = scratch.line;
        int[] envelope = scratch.envelope;
        double[] zb = scratch.zb;
        for (int x = 0; x < sizeX; x++) {
            squaredDistance1d(field, x, sizeX, sizeZ, line, envelope, zb);
        }
        for (int z = 0; z < sizeZ; z++) {
            squaredDistance1d(field, z * sizeX, 1, sizeX, line, envelope, zb);
        }
        return field;
    }

    private boolean[] ensureOceanFloorSeeds() {
        boolean[] seeds = oceanFloorSeeds;
        if (seeds != null) {
            return seeds;
        }
        synchronized (this) {
            seeds = oceanFloorSeeds;
            if (seeds != null) {
                return seeds;
            }
            seeds = buildOceanFloorSeeds();
            oceanFloorSeeds = seeds;
            return seeds;
        }
    }

    /**
     * Candidate ocean-floor seeds filtered to 4-connected components of size
     * {@link #OCEAN_FLOOR_MIN_LAND_COMPONENT} or larger (drops bay islets that paint circular shelves).
     */
    private boolean[] buildOceanFloorSeeds() {
        boolean[] emerges = ensureEmergentSamples();
        boolean[] candidates = new boolean[sizeX * sizeZ];
        for (int i = 0; i < candidates.length; i++) {
            candidates[i] = isOceanFloorLandSeed(i, emerges);
        }
        return keepLargeFourConnectedComponents(candidates, OCEAN_FLOOR_MIN_LAND_COMPONENT);
    }

    private boolean[] keepLargeFourConnectedComponents(boolean[] candidates, int minSize) {
        int n = candidates.length;
        boolean[] kept = new boolean[n];
        boolean[] visited = new boolean[n];
        int[] queue = new int[n];
        for (int start = 0; start < n; start++) {
            if (!candidates[start] || visited[start]) {
                continue;
            }
            int head = 0;
            int tail = 0;
            queue[tail++] = start;
            visited[start] = true;
            while (head < tail) {
                int i = queue[head++];
                int x = i % sizeX;
                int z = i / sizeX;
                if (x > 0) {
                    int j = i - 1;
                    if (candidates[j] && !visited[j]) {
                        visited[j] = true;
                        queue[tail++] = j;
                    }
                }
                if (x + 1 < sizeX) {
                    int j = i + 1;
                    if (candidates[j] && !visited[j]) {
                        visited[j] = true;
                        queue[tail++] = j;
                    }
                }
                if (z > 0) {
                    int j = i - sizeX;
                    if (candidates[j] && !visited[j]) {
                        visited[j] = true;
                        queue[tail++] = j;
                    }
                }
                if (z + 1 < sizeZ) {
                    int j = i + sizeX;
                    if (candidates[j] && !visited[j]) {
                        visited[j] = true;
                        queue[tail++] = j;
                    }
                }
            }
            if (tail >= minSize) {
                for (int k = 0; k < tail; k++) {
                    kept[queue[k]] = true;
                }
            }
        }
        return kept;
    }

    private boolean[] ensureEmergentSamples() {
        boolean[] emerges = emergentSamples;
        if (emerges != null) {
            return emerges;
        }
        emerges = markEmergentSamples();
        emergentSamples = emerges;
        return emerges;
    }

    private boolean[] markEmergentSamples() {
        DryLandSeedPolicy policy = landSeedPolicy;
        short[] s = samples;
        boolean[] emerges = new boolean[s.length];
        for (int i = 0; i < s.length; i++) {
            emerges[i] = policy.emergesAboveSea(R16HeightTileLayer.normalizeSample(s[i]));
        }
        return emerges;
    }

    private boolean isDryLandSeed(int index, boolean[] emerges) {
        if (!emerges[index]) {
            return false;
        }
        int dm = R16HeightTileLayer.normalizeSample(samples[index]);
        if (landSeedPolicy.blocksAboveSea(dm) >= 2) {
            return true;
        }
        int x = index % sizeX;
        int z = index / sizeX;
        if (x > 0 && emerges[index - 1]) {
            return true;
        }
        if (x + 1 < sizeX && emerges[index + 1]) {
            return true;
        }
        if (z > 0 && emerges[index - sizeX]) {
            return true;
        }
        return z + 1 < sizeZ && emerges[index + sizeX];
    }

    /**
     * Ocean-floor land seed: emergent solid land ({@code blocksAboveSea >= 2}) or a compact
     * emergent patch (at least 5 of 8 neighbours emergent). Rejects 1-wide marsh fingers that
     * otherwise seed concentric iso-depth rings across open water.
     */
    private boolean isOceanFloorLandSeed(int index, boolean[] emerges) {
        if (!emerges[index]) {
            return false;
        }
        int dm = R16HeightTileLayer.normalizeSample(samples[index]);
        if (landSeedPolicy.blocksAboveSea(dm) >= 2) {
            return true;
        }
        int x = index % sizeX;
        int z = index / sizeX;
        int support = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                int nx = x + dx;
                int nz = z + dz;
                if (nx < 0 || nz < 0 || nx >= sizeX || nz >= sizeZ) {
                    continue;
                }
                if (emerges[nz * sizeX + nx]) {
                    support++;
                }
            }
        }
        return support >= 5;
    }

    /**
     * Same dry-land seed predicate as the EDT path, using cached emerge flags when
     * {@code (worldX, worldZ)} and its 4-neighbours sit inside this window.
     */
    boolean isDryLandSeedAt(int worldX, int worldZ) {
        int localX = worldX - originBlockX;
        int localZ = worldZ - originBlockZ;
        if (localX < 0 || localZ < 0 || localX >= sizeX || localZ >= sizeZ) {
            return false;
        }
        // Neighbourhood / islet rule needs adjacent samples; fall back to raw sample path at the rim.
        if (localX == 0 || localZ == 0 || localX + 1 >= sizeX || localZ + 1 >= sizeZ) {
            return isDryLandSeedSample(
                landSeedPolicy,
                decimetresOrNodata(worldX, worldZ),
                localX > 0 ? decimetresOrNodata(worldX - 1, worldZ) : NODATA,
                localX + 1 < sizeX ? decimetresOrNodata(worldX + 1, worldZ) : NODATA,
                localZ > 0 ? decimetresOrNodata(worldX, worldZ - 1) : NODATA,
                localZ + 1 < sizeZ ? decimetresOrNodata(worldX, worldZ + 1) : NODATA
            );
        }
        return isDryLandSeed(localZ * sizeX + localX, ensureEmergentSamples());
    }

    /**
     * True when (worldX, worldZ) is an accepted ocean-floor EDT seed after component filtering.
     * Matches {@link #nearestOceanFloorLandBlocksOrNeg} seeding (not the weaker local-only sample helper).
     */
    boolean isOceanFloorLandSeedAt(int worldX, int worldZ) {
        int localX = worldX - originBlockX;
        int localZ = worldZ - originBlockZ;
        if (localX < 0 || localZ < 0 || localX >= sizeX || localZ >= sizeZ) {
            return false;
        }
        return ensureOceanFloorSeeds()[localZ * sizeX + localX];
    }

    /**
     * Null-window / fallback dry-land seed check using the same emerge + neighbourhood / islet
     * rules as the window EDT path. NODATA and non-positive bathymetry never seed.
     */
    static boolean isDryLandSeedSample(
        DryLandSeedPolicy policy,
        int dm,
        int nNegX,
        int nPosX,
        int nNegZ,
        int nPosZ
    ) {
        if (policy == null || !policy.emergesAboveSea(dm)) {
            return false;
        }
        if (policy.blocksAboveSea(dm) >= 2) {
            return true;
        }
        return policy.emergesAboveSea(nNegX)
            || policy.emergesAboveSea(nPosX)
            || policy.emergesAboveSea(nNegZ)
            || policy.emergesAboveSea(nPosZ);
    }

    /**
     * Null-window / fallback ocean-floor land seed check mirroring {@link #isOceanFloorLandSeed}.
     * Requires {@code blocksAboveSea >= 2} or at least 5 emergent cells among the 8-neighbours.
     */
    static boolean isOceanFloorLandSeedSample(
        DryLandSeedPolicy policy,
        int dm,
        int nNegX,
        int nPosX,
        int nNegZ,
        int nPosZ,
        int nNegXNegZ,
        int nPosXNegZ,
        int nNegXPosZ,
        int nPosXPosZ
    ) {
        if (policy == null || !policy.emergesAboveSea(dm)) {
            return false;
        }
        if (policy.blocksAboveSea(dm) >= 2) {
            return true;
        }
        int support = 0;
        if (policy.emergesAboveSea(nNegX)) {
            support++;
        }
        if (policy.emergesAboveSea(nPosX)) {
            support++;
        }
        if (policy.emergesAboveSea(nNegZ)) {
            support++;
        }
        if (policy.emergesAboveSea(nPosZ)) {
            support++;
        }
        if (policy.emergesAboveSea(nNegXNegZ)) {
            support++;
        }
        if (policy.emergesAboveSea(nPosXNegZ)) {
            support++;
        }
        if (policy.emergesAboveSea(nNegXPosZ)) {
            support++;
        }
        if (policy.emergesAboveSea(nPosXPosZ)) {
            support++;
        }
        return support >= 5;
    }

    /** Felzenszwalb lower-envelope pass over one row or column of squared distances, in place. */
    private static void squaredDistance1d(int[] f, int start, int stride, int n, int[] line, int[] v, double[] zb) {
        boolean anyFinite = false;
        for (int i = 0; i < n; i++) {
            int val = f[start + i * stride];
            line[i] = val;
            if (val < INF_DIST_SQ) {
                anyFinite = true;
            }
        }
        // All-INF lines have no seeds to propagate. All-finite lines must still run: after the
        // 2D EDT column pass every cell can be finite while horizontal distance to a neighbor
        // column's seed is smaller — skipping that row pass leaves N–S ocean-floor stripes.
        if (!anyFinite) {
            return;
        }
        int k = -1;
        for (int q = 0; q < n; q++) {
            if (line[q] >= INF_DIST_SQ) {
                continue;
            }
            double sq = 0.0;
            while (k >= 0) {
                int p = v[k];
                sq = ((line[q] + (double) q * q) - (line[p] + (double) p * p)) / (2.0 * (q - p));
                if (sq > zb[k]) {
                    break;
                }
                k--;
            }
            k++;
            v[k] = q;
            zb[k] = k == 0 ? Double.NEGATIVE_INFINITY : sq;
            zb[k + 1] = Double.POSITIVE_INFINITY;
        }
        if (k < 0) {
            return;
        }
        int j = 0;
        for (int q = 0; q < n; q++) {
            while (zb[j + 1] < q) {
                j++;
            }
            int p = v[j];
            long dq = q - p;
            f[start + q * stride] = (int) Math.min(INF_DIST_SQ, dq * dq + line[p]);
        }
    }

    private static final ThreadLocal<EdtScratch> EDT_SCRATCH = ThreadLocal.withInitial(EdtScratch::new);

    private static final class EdtScratch {
        int[] line = new int[256];
        int[] envelope = new int[256];
        double[] zb = new double[257];

        void ensure(int n) {
            if (line.length < n) {
                line = new int[n];
                envelope = new int[n];
                zb = new double[n + 1];
            }
        }
    }

    OptionalInt decimetres(int worldX, int worldZ) {
        if (worldX < manifestMinX || worldX > manifestMaxX || worldZ < manifestMinZ || worldZ > manifestMaxZ) {
            return OptionalInt.empty();
        }
        int localX = worldX - originBlockX;
        int localZ = worldZ - originBlockZ;
        if (localX < 0 || localZ < 0 || localX >= sizeX || localZ >= sizeZ) {
            return OptionalInt.empty();
        }
        int value = R16HeightTileLayer.normalizeSample(samples[localZ * sizeX + localX]);
        return value == NODATA ? OptionalInt.empty() : OptionalInt.of(value);
    }

    int decimetresOrNodata(int worldX, int worldZ) {
        if (worldX < manifestMinX || worldX > manifestMaxX || worldZ < manifestMinZ || worldZ > manifestMaxZ) {
            return NODATA;
        }
        int localX = worldX - originBlockX;
        int localZ = worldZ - originBlockZ;
        if (localX < 0 || localZ < 0 || localX >= sizeX || localZ >= sizeZ) {
            return NODATA;
        }
        return R16HeightTileLayer.normalizeSample(samples[localZ * sizeX + localX]);
    }

    /** Structure and LOD queries have no chunk window; read the cached dataset instead. */
    static int sampleDecimetresOrNodata(HeightTileWindow window, R16HeightTileLayer fallback, int x, int z) {
        if (window != null) {
            return window.decimetresOrNodata(x, z);
        }
        return fallback == null ? NODATA : fallback.sampleDecimetresOrNodata(x, z);
    }

    private static int floorDiv(int a, int b) {
        int result = a / b;
        if ((a ^ b) < 0 && result * b != a) {
            result--;
        }
        return result;
    }
}
