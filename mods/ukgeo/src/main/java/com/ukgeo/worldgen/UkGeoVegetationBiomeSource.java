package com.ukgeo.worldgen;

import com.ukgeo.worldgen.geo.UkGeoReference;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

public final class UkGeoVegetationBiomeSource extends BiomeSource {
    public static final MapCodec<UkGeoVegetationBiomeSource> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
        Biome.CODEC.fieldOf("fallback").forGetter((UkGeoVegetationBiomeSource source) -> source.fallback),
        Biome.CODEC.fieldOf("ocean").forGetter((UkGeoVegetationBiomeSource source) -> source.ocean),
        Biome.CODEC.fieldOf("river").forGetter((UkGeoVegetationBiomeSource source) -> source.river),
        Biome.CODEC.fieldOf("broadleaf_woodland").forGetter((UkGeoVegetationBiomeSource source) -> source.broadleafWoodland),
        Biome.CODEC.fieldOf("conifer_woodland").forGetter((UkGeoVegetationBiomeSource source) -> source.coniferWoodland),
        Biome.CODEC.fieldOf("arable").forGetter((UkGeoVegetationBiomeSource source) -> source.arable),
        Biome.CODEC.fieldOf("improved_grassland").forGetter((UkGeoVegetationBiomeSource source) -> source.improvedGrassland),
        Biome.CODEC.fieldOf("neutral_grassland").forGetter((UkGeoVegetationBiomeSource source) -> source.neutralGrassland),
        Biome.CODEC.fieldOf("calcareous_grassland").forGetter((UkGeoVegetationBiomeSource source) -> source.calcareousGrassland),
        Biome.CODEC.fieldOf("acid_grassland").forGetter((UkGeoVegetationBiomeSource source) -> source.acidGrassland),
        Biome.CODEC.fieldOf("wetland").forGetter((UkGeoVegetationBiomeSource source) -> source.wetland),
        Biome.CODEC.fieldOf("heath").forGetter((UkGeoVegetationBiomeSource source) -> source.heath),
        Biome.CODEC.fieldOf("freshwater").forGetter((UkGeoVegetationBiomeSource source) -> source.freshwater),
        Biome.CODEC.fieldOf("urban").forGetter((UkGeoVegetationBiomeSource source) -> source.urban),
        Biome.CODEC.fieldOf("rocky").forGetter((UkGeoVegetationBiomeSource source) -> source.rocky),
        ExtraBiomes.CODEC.codec().optionalFieldOf("extras").forGetter((UkGeoVegetationBiomeSource source) -> Optional.of(new ExtraBiomes(
            source.mountains, source.lushCaves, source.deepDark, source.dripstoneCaves,
            Optional.ofNullable(source.paleGarden), Optional.ofNullable(source.dappledForest), Optional.ofNullable(source.sulfurCaves))))
    ).apply(instance, UkGeoVegetationBiomeSource::new));

    private final Holder<Biome> fallback;
    private final Holder<Biome> ocean;
    private final Holder<Biome> river;
    private final Holder<Biome> broadleafWoodland;
    private final Holder<Biome> coniferWoodland;
    private final Holder<Biome> arable;
    private final Holder<Biome> improvedGrassland;
    private final Holder<Biome> neutralGrassland;
    private final Holder<Biome> calcareousGrassland;
    private final Holder<Biome> acidGrassland;
    private final Holder<Biome> wetland;
    private final Holder<Biome> heath;
    private final Holder<Biome> freshwater;
    private final Holder<Biome> urban;
    private final Holder<Biome> rocky;
    private final Holder<Biome> mountains;
    private final Holder<Biome> lushCaves;
    private final Holder<Biome> deepDark;
    private final Holder<Biome> dripstoneCaves;
    private final Holder<Biome> paleGarden;
    private final Holder<Biome> dappledForest;
    private final Holder<Biome> sulfurCaves;
    private final Path explicitDataRoot;
    private static final int XZ_CACHE_TILE_BITS = 6; // 64x64 quart tile = 16x16 chunks collision-free
    private static final int XZ_CACHE_TILE_MASK = (1 << XZ_CACHE_TILE_BITS) - 1;
    private static final int XZ_CACHE_SIZE = 1 << (XZ_CACHE_TILE_BITS * 2);

    private final BiomeMetrics metrics = new BiomeMetrics();
    private final AtomicReferenceArray<ColumnXzCacheEntry> xzColumnCache = new AtomicReferenceArray<>(XZ_CACHE_SIZE);
    private volatile RuntimeData runtimeData;
    private volatile boolean attemptedDataLoad;

    // Hot-path caches: System property / Integer.getInteger / Double.parseDouble once at class init.
    private static final int UNDERGROUND_BIOME_MAX_Y = Integer.getInteger("ukgeo.undergroundBiomeMaxY", 48);
    private static final int DEEP_DARK_MAX_Y = Integer.getInteger("ukgeo.deepDarkMaxY", 8);
    private static final int LUSH_CAVES_MAX_Y = Integer.getInteger("ukgeo.lushCavesMaxY", 40);
    private static final int DRIPSTONE_CAVES_MAX_Y = Integer.getInteger("ukgeo.dripstoneCavesMaxY", 24);
    private static final int SULFUR_CAVES_MAX_Y = Integer.getInteger("ukgeo.sulfurCavesMaxY", 40);
    private static final double LUSH_CAVES_NOISE_THRESHOLD =
        Double.parseDouble(System.getProperty("ukgeo.lushCavesNoiseThreshold", "0.68"));
    private static final double DRIPSTONE_CAVES_NOISE_THRESHOLD =
        Double.parseDouble(System.getProperty("ukgeo.dripstoneCavesNoiseThreshold", "-0.52"));
    private static final Double SULFUR_NOISE_OVERRIDE = optionalDoubleProperty("ukgeo.sulfurCavesNoiseThreshold");
    private static final int MOUNTAIN_BIOME_SOURCE_HEIGHT_DECIMETRES =
        Integer.getInteger("ukgeo.mountainBiomeSourceHeightDecimetres", 4_200);
    private static final boolean WOODLAND_EDGE_SOFT_ENABLED =
        !"false".equalsIgnoreCase(System.getProperty("ukgeo.woodlandEdgeSoftEnabled", "true"));
    private static final int WOODLAND_EDGE_SOFT_BLOCKS =
        Integer.getInteger("ukgeo.woodlandEdgeSoftBlocks", 48);

    private static Double optionalDoubleProperty(String key) {
        String raw = System.getProperty(key);
        return raw == null ? null : Double.parseDouble(raw);
    }

    public UkGeoVegetationBiomeSource(
        Holder<Biome> fallback,
        Holder<Biome> ocean,
        Holder<Biome> river,
        Holder<Biome> broadleafWoodland,
        Holder<Biome> coniferWoodland,
        Holder<Biome> arable,
        Holder<Biome> improvedGrassland,
        Holder<Biome> neutralGrassland,
        Holder<Biome> calcareousGrassland,
        Holder<Biome> acidGrassland,
        Holder<Biome> wetland,
        Holder<Biome> heath,
        Holder<Biome> freshwater,
        Holder<Biome> urban,
        Holder<Biome> rocky,
        Optional<ExtraBiomes> extras
    ) {
        this.fallback = fallback;
        this.ocean = ocean;
        this.river = river;
        this.broadleafWoodland = broadleafWoodland;
        this.coniferWoodland = coniferWoodland;
        this.arable = arable;
        this.improvedGrassland = improvedGrassland;
        this.neutralGrassland = neutralGrassland;
        this.calcareousGrassland = calcareousGrassland;
        this.acidGrassland = acidGrassland;
        this.wetland = wetland;
        this.heath = heath;
        this.freshwater = freshwater;
        this.urban = urban;
        this.rocky = rocky;
        ExtraBiomes resolved = extras.orElse(null);
        this.mountains = resolved == null ? rocky : resolved.mountains();
        this.lushCaves = resolved == null ? fallback : resolved.lushCaves();
        this.deepDark = resolved == null ? this.mountains : resolved.deepDark();
        this.dripstoneCaves = resolved == null ? rocky : resolved.dripstoneCaves();
        this.paleGarden = resolved == null ? null : resolved.paleGarden().orElse(null);
        this.dappledForest = resolved == null ? null : resolved.dappledForest().orElse(null);
        this.sulfurCaves = resolved == null ? null : resolved.sulfurCaves().orElse(null);
        this.explicitDataRoot = null;
    }

    UkGeoVegetationBiomeSource(
        Holder<Biome> fallback,
        Holder<Biome> ocean,
        Holder<Biome> river,
        Holder<Biome> broadleafWoodland,
        Holder<Biome> coniferWoodland,
        Holder<Biome> arable,
        Holder<Biome> improvedGrassland,
        Holder<Biome> neutralGrassland,
        Holder<Biome> calcareousGrassland,
        Holder<Biome> acidGrassland,
        Holder<Biome> wetland,
        Holder<Biome> heath,
        Holder<Biome> freshwater,
        Holder<Biome> urban,
        Holder<Biome> rocky,
        Optional<ExtraBiomes> extras,
        Path explicitDataRoot
    ) {
        this.fallback = fallback;
        this.ocean = ocean;
        this.river = river;
        this.broadleafWoodland = broadleafWoodland;
        this.coniferWoodland = coniferWoodland;
        this.arable = arable;
        this.improvedGrassland = improvedGrassland;
        this.neutralGrassland = neutralGrassland;
        this.calcareousGrassland = calcareousGrassland;
        this.acidGrassland = acidGrassland;
        this.wetland = wetland;
        this.heath = heath;
        this.freshwater = freshwater;
        this.urban = urban;
        this.rocky = rocky;
        ExtraBiomes resolved = extras.orElse(null);
        this.mountains = resolved == null ? rocky : resolved.mountains();
        this.lushCaves = resolved == null ? fallback : resolved.lushCaves();
        this.deepDark = resolved == null ? this.mountains : resolved.deepDark();
        this.dripstoneCaves = resolved == null ? rocky : resolved.dripstoneCaves();
        this.paleGarden = resolved == null ? null : resolved.paleGarden().orElse(null);
        this.dappledForest = resolved == null ? null : resolved.dappledForest().orElse(null);
        this.sulfurCaves = resolved == null ? null : resolved.sulfurCaves().orElse(null);
        this.explicitDataRoot = explicitDataRoot;
    }

    @Override
    protected MapCodec<? extends BiomeSource> codec() {
        return CODEC;
    }

    @Override
    protected Stream<Holder<Biome>> collectPossibleBiomes() {
        return Stream.of(
            fallback,
            ocean,
            river,
            broadleafWoodland,
            coniferWoodland,
            arable,
            improvedGrassland,
            neutralGrassland,
            calcareousGrassland,
            acidGrassland,
            wetland,
            heath,
            freshwater,
            urban,
            rocky,
            mountains,
            lushCaves,
            deepDark,
            dripstoneCaves,
            paleGarden,
            dappledForest,
            sulfurCaves
        ).filter(holder -> holder != null).distinct();
    }

    @Override
    public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ, Climate.Sampler sampler) {
        boolean detailed = TileIoMetrics.ENABLED;
        long totalStart = detailed ? System.nanoTime() : 0L;
        if (detailed) {
            metrics.calls.increment();
        }
        RuntimeData data = data();
        if (data == null) {
            if (detailed) {
                metrics.fallbackCalls.increment();
                metrics.totalNanos.add(Math.max(0L, System.nanoTime() - totalStart));
            }
            return fallback;
        }
        ColumnXzCacheEntry entry = getOrComputeColumnXz(data, quartX, quartZ, detailed);
        if (entry.nodataOcean) {
            if (detailed) {
                metrics.totalNanos.add(Math.max(0L, System.nanoTime() - totalStart));
            }
            return ocean;
        }
        Holder<Biome> underground = undergroundBiomeForCached(blockYFromQuart(quartY), entry);
        if (underground != null) {
            if (detailed) {
                metrics.undergroundCalls.increment();
                metrics.totalNanos.add(Math.max(0L, System.nanoTime() - totalStart));
            }
            return underground;
        }
        Holder<Biome> surface = entry.surfaceBiome;
        if (surface == null) {
            surface = resolveAndCacheSurfaceBiome(data, entry, quartX << 2, quartZ << 2, detailed);
        }
        if (detailed) {
            metrics.totalNanos.add(Math.max(0L, System.nanoTime() - totalStart));
        }
        return surface;
    }

    /**
     * Source DEM for biome choice. Fen-depth negative samples (0 to {@link Fenland#MIN_FEN_DM}) read as
     * 0 m so drained fen and marsh keep their vegetation biome instead of the NODATA ocean biome.
     */
    private static int fenAwareSourceHeight(RuntimeData data, int blockX, int blockZ) {
        int dm = data.height.sampleDecimetresOrNodata(blockX, blockZ);
        if (dm != R16HeightTileLayer.NODATA || !Fenland.ENABLED) {
            return dm;
        }
        int raw = data.height.sampleRawDecimetresOrNodata(blockX, blockZ);
        return Fenland.isFenDecimetres(raw) ? 0 : dm;
    }

    /** Exact uncached oracle for parity tests across random, concurrent, and boundary queries. */
    Holder<Biome> getNoiseBiomeUncached(int quartX, int quartY, int quartZ) {
        int blockX = quartX << 2;
        int blockZ = quartZ << 2;
        RuntimeData data = data();
        if (data == null) {
            return fallback;
        }
        int sourceHeightDecimetres = fenAwareSourceHeight(data, blockX, blockZ);
        if (sourceHeightDecimetres == R16HeightTileLayer.NODATA) {
            return ocean;
        }
        double easting = Double.NaN;
        double northing = Double.NaN;
        boolean haveBng = false;
        if (data.reference != null) {
            var bng = data.reference.minecraftToBng(blockX, blockZ);
            if (bng.isPresent()) {
                easting = bng.get().easting();
                northing = bng.get().northing();
                haveBng = true;
            }
        }
        Holder<Biome> underground = undergroundBiomeFor(
            blockYFromQuart(quartY), sourceHeightDecimetres, blockX, blockZ, haveBng, easting, northing);
        if (underground != null) {
            return underground;
        }
        if (data.riverLayer != null && data.riverLayer.sampleOrDefault(blockX, blockZ, 0) > 0) {
            return river;
        }
        if (isHighMountainSourceHeight(sourceHeightDecimetres)) {
            return mountains;
        }
        int biomeClass = refineWetlandEdge(data, blockX, blockZ, smoothedBiomeClass(data, blockX, blockZ, true));
        if (haveBng && VanillaBackportBiomeRegions.shouldExpandForest(easting, northing, biomeClass, 0L)) {
            biomeClass = VanillaBackportBiomeRegions.expandedWoodlandClass(easting, northing);
        }
        if (WoodlandEdgeSoftener.isWoodland(biomeClass)
            && WOODLAND_EDGE_SOFT_ENABLED
            && WOODLAND_EDGE_SOFT_BLOCKS > 0
            && data.vegetationLayer != null) {
            biomeClass = WoodlandEdgeSoftener.soften(
                biomeClass,
                blockX,
                blockZ,
                WOODLAND_EDGE_SOFT_BLOCKS,
                data.vegetationCellBlocks,
                (x, z) -> effectiveWoodlandSample(data, x, z),
                WoodlandEdgeSoftener::unitHash
            );
        }
        if (haveBng && (biomeClass == 1 || biomeClass == 2)) {
            Holder<Biome> remapped = vanillaBackportWoodland(easting, northing);
            if (remapped != null) {
                return remapped;
            }
        }
        return biomeForVegetationClass(biomeClass);
    }

    private static int xzCacheSlot(int quartX, int quartZ) {
        return (quartX & XZ_CACHE_TILE_MASK) | ((quartZ & XZ_CACHE_TILE_MASK) << XZ_CACHE_TILE_BITS);
    }

    private ColumnXzCacheEntry getOrComputeColumnXz(RuntimeData data, int quartX, int quartZ, boolean detailed) {
        int slot = xzCacheSlot(quartX, quartZ);
        ColumnXzCacheEntry cached = xzColumnCache.get(slot);
        if (cached != null && cached.quartX == quartX && cached.quartZ == quartZ) {
            if (detailed) {
                metrics.xzCacheHits.increment();
            }
            return cached;
        }
        if (detailed) {
            metrics.xzCacheMisses.increment();
        }
        int blockX = quartX << 2;
        int blockZ = quartZ << 2;
        int sourceHeightDecimetres = fenAwareSourceHeight(data, blockX, blockZ);
        ColumnXzCacheEntry created;
        if (sourceHeightDecimetres == R16HeightTileLayer.NODATA) {
            if (detailed) {
                metrics.nodataOceanCalls.increment();
            }
            created = ColumnXzCacheEntry.nodataOcean(quartX, quartZ, ocean);
        } else {
            double easting = Double.NaN;
            double northing = Double.NaN;
            boolean haveBng = false;
            if (data.reference != null) {
                long bngStart = detailed ? System.nanoTime() : 0L;
                var bng = data.reference.minecraftToBng(blockX, blockZ);
                if (detailed) {
                    metrics.bngLookupNanos.add(Math.max(0L, System.nanoTime() - bngStart));
                }
                if (bng.isPresent()) {
                    easting = bng.get().easting();
                    northing = bng.get().northing();
                    haveBng = true;
                }
            }
            boolean highMountain = isHighMountainSourceHeight(sourceHeightDecimetres);
            double caveNoise = valueNoise(blockX, blockZ, 0.0045, 0x4341564542494f4dL);
            boolean sulfurEligible = sulfurCaves != null && haveBng
                && VanillaBackportBiomeRegions.inSulfurWales(easting, northing)
                && caveNoise > (SULFUR_NOISE_OVERRIDE != null
                    ? SULFUR_NOISE_OVERRIDE
                    : VanillaBackportBiomeRegions.defaultSulfurNoiseThreshold(easting, northing));
            boolean lushEligible = caveNoise > LUSH_CAVES_NOISE_THRESHOLD;
            boolean dripstoneEligible = caveNoise < DRIPSTONE_CAVES_NOISE_THRESHOLD;
            created = new ColumnXzCacheEntry(
                quartX,
                quartZ,
                false,
                highMountain,
                sulfurEligible,
                lushEligible,
                dripstoneEligible,
                haveBng,
                easting,
                northing
            );
        }
        if (xzColumnCache.compareAndSet(slot, cached, created)) {
            return created;
        }
        ColumnXzCacheEntry racer = xzColumnCache.get(slot);
        if (racer != null && racer.quartX == quartX && racer.quartZ == quartZ) {
            return racer;
        }
        xzColumnCache.set(slot, created);
        return created;
    }

    private Holder<Biome> resolveAndCacheSurfaceBiome(
        RuntimeData data,
        ColumnXzCacheEntry entry,
        int blockX,
        int blockZ,
        boolean detailed
    ) {
        synchronized (entry) {
            Holder<Biome> existing = entry.surfaceBiome;
            if (existing != null) {
                return existing;
            }
            Holder<Biome> resolved = computeSurfaceBiome(data, entry, blockX, blockZ, detailed);
            entry.surfaceBiome = resolved;
            return resolved;
        }
    }

    private Holder<Biome> computeSurfaceBiome(
        RuntimeData data,
        ColumnXzCacheEntry entry,
        int blockX,
        int blockZ,
        boolean detailed
    ) {
        if (data.riverLayer != null && data.riverLayer.sampleOrDefault(blockX, blockZ, 0) > 0) {
            if (detailed) {
                metrics.riverCalls.increment();
            }
            return river;
        }
        if (entry.highMountain) {
            if (detailed) {
                metrics.mountainCalls.increment();
            }
            return mountains;
        }
        long smoothStart = detailed ? System.nanoTime() : 0L;
        int biomeClass = refineWetlandEdge(data, blockX, blockZ, smoothedBiomeClass(data, blockX, blockZ, false));
        if (detailed) {
            metrics.smoothedClassNanos.add(Math.max(0L, System.nanoTime() - smoothStart));
            metrics.surfaceClassCalls.increment();
        }
        if (entry.haveBng && VanillaBackportBiomeRegions.shouldExpandForest(entry.easting, entry.northing, biomeClass, 0L)) {
            biomeClass = VanillaBackportBiomeRegions.expandedWoodlandClass(entry.easting, entry.northing);
        }
        if (WoodlandEdgeSoftener.isWoodland(biomeClass)
            && WOODLAND_EDGE_SOFT_ENABLED
            && WOODLAND_EDGE_SOFT_BLOCKS > 0
            && data.vegetationLayer != null) {
            long softenStart = detailed ? System.nanoTime() : 0L;
            long[] localProbes = detailed ? new long[1] : null;
            biomeClass = WoodlandEdgeSoftener.soften(
                biomeClass,
                blockX,
                blockZ,
                WOODLAND_EDGE_SOFT_BLOCKS,
                data.vegetationCellBlocks,
                localProbes == null
                    ? (x, z) -> effectiveWoodlandSample(data, x, z)
                    : (x, z) -> {
                        localProbes[0]++;
                        return effectiveWoodlandSample(data, x, z);
                    },
                WoodlandEdgeSoftener::unitHash
            );
            if (detailed) {
                metrics.woodlandSoftenCalls.increment();
                metrics.woodlandSoftenProbes.add(localProbes[0]);
                metrics.woodlandSoftenNanos.add(Math.max(0L, System.nanoTime() - softenStart));
            }
        }
        if (entry.haveBng && (biomeClass == 1 || biomeClass == 2)) {
            Holder<Biome> remapped = vanillaBackportWoodland(entry.easting, entry.northing);
            if (remapped != null) {
                if (detailed) {
                    metrics.vanillaBackportRemapCalls.increment();
                }
                return remapped;
            }
        }
        return biomeForVegetationClass(biomeClass);
    }

    /**
     * Vegetation-layer sample with runtime forest-expand treated as woodland so
     * expanded belts soft-fade instead of hard cubes.
     */
    private static int effectiveWoodlandSample(RuntimeData data, int blockX, int blockZ) {
        int veg = data.vegetationLayer == null ? -1 : data.vegetationLayer.sampleOrDefault(blockX, blockZ, -1);
        if (WoodlandEdgeSoftener.isWoodland(veg)) {
            return veg;
        }
        if (data.reference != null) {
            var bng = data.reference.minecraftToBng(blockX, blockZ);
            if (bng.isPresent()) {
                double e = bng.get().easting();
                double n = bng.get().northing();
                int expandBase = veg;
                if (expandBase < 0 && data.biomeRegionLayer != null) {
                    expandBase = data.biomeRegionLayer.sampleOrDefault(blockX, blockZ, -1);
                }
                if (VanillaBackportBiomeRegions.shouldExpandForest(e, n, expandBase, 0L)) {
                    return VanillaBackportBiomeRegions.expandedWoodlandClass(e, n);
                }
            }
        }
        return veg;
    }

    private Holder<Biome> vanillaBackportWoodland(double easting, double northing) {
        return switch (VanillaBackportBiomeRegions.classify(easting, northing)) {
            case PALE_GARDEN -> paleGarden;
            case DAPPLED_FOREST -> dappledForest;
            case NONE -> null;
        };
    }

    /** Wetland borders: smooth the 32-block region steps instead of keeping a staircase. */
    private static int refineWetlandEdge(RuntimeData data, int blockX, int blockZ, int biomeClass) {
        if (!WetlandEdgeRefiner.ENABLED || data.biomeRegionLayer == null) {
            return biomeClass;
        }
        return WetlandEdgeRefiner.refine(biomeClass, blockX, blockZ, (x, z) -> data.biomeRegionLayer.sampleOrDefault(x, z, -1));
    }

    private int smoothedBiomeClass(RuntimeData data, int blockX, int blockZ, boolean legacyVote) {
        if (data.biomeRegionLayer == null) {
            return data.vegetationLayer == null ? -1 : data.vegetationLayer.sampleOrDefault(blockX, blockZ, -1);
        }
        int center = data.biomeRegionLayer.sampleOrDefault(blockX, blockZ, -1);
        if (center < 0 || center == 0 || center == 10) {
            return center;
        }
        int step = Math.max(4, Math.max(1, data.biomeRegionCellBlocks) / 2);
        int n0 = data.biomeRegionLayer.sampleOrDefault(blockX - step, blockZ, center);
        int n1 = data.biomeRegionLayer.sampleOrDefault(blockX + step, blockZ, center);
        int n2 = data.biomeRegionLayer.sampleOrDefault(blockX, blockZ - step, center);
        int n3 = data.biomeRegionLayer.sampleOrDefault(blockX, blockZ + step, center);
        return legacyVote
            ? legacyVoteSmoothedClass(center, n0, n1, n2, n3)
            : voteSmoothedClass(center, n0, n1, n2, n3);
    }

    static int voteSmoothedClass(int center, int n0, int n1, int n2, int n3) {
        if (center < 0 || center >= 256) {
            return center;
        }
        if (n0 == center || n1 == center || n2 == center || n3 == center) {
            return center;
        }
        // Any distinct valid neighbor in [0, 255] can strictly beat center's weight 4 only with >= 3 matches (weight >= 6).
        // By pigeonhole principle, any value occurring >= 3 times among 4 elements must repeat among the first 3.
        int cand = (n0 == n1 || n0 == n2) ? n0 : (n1 == n2 ? n1 : -1);
        if (cand >= 0 && cand < 256) {
            int matches = (n0 == cand ? 1 : 0) + (n1 == cand ? 1 : 0) + (n2 == cand ? 1 : 0) + (n3 == cand ? 1 : 0);
            if (matches >= 3) {
                return cand;
            }
        }
        return center;
    }

    static int legacyVoteSmoothedClass(int center, int n0, int n1, int n2, int n3) {
        int[] samples = {center, n0, n1, n2, n3};
        int[] weights = {4, 2, 2, 2, 2};
        int[] counts = new int[256];
        for (int i = 0; i < samples.length; i++) {
            int sample = samples[i];
            if (sample < 0 || sample >= counts.length) {
                continue;
            }
            counts[sample] += weights[i];
        }
        int best = center;
        int bestWeight = counts[center];
        for (int classId = 0; classId < counts.length; classId++) {
            int weight = counts[classId];
            if (weight > bestWeight) {
                best = classId;
                bestWeight = weight;
            }
        }
        return best;
    }

    private Holder<Biome> undergroundBiomeForCached(int blockY, ColumnXzCacheEntry entry) {
        if (blockY >= UNDERGROUND_BIOME_MAX_Y) {
            return null;
        }
        if (entry.highMountain && blockY <= DEEP_DARK_MAX_Y) {
            return deepDark;
        }
        if (entry.sulfurEligible && blockY <= SULFUR_CAVES_MAX_Y) {
            return sulfurCaves;
        }
        if (entry.lushEligible && blockY <= LUSH_CAVES_MAX_Y) {
            return lushCaves;
        }
        if (entry.dripstoneEligible && blockY <= DRIPSTONE_CAVES_MAX_Y) {
            return dripstoneCaves;
        }
        return null;
    }

    private Holder<Biome> undergroundBiomeFor(
        int blockY,
        int sourceHeightDecimetres,
        int blockX,
        int blockZ,
        boolean haveBng,
        double easting,
        double northing
    ) {
        if (blockY >= UNDERGROUND_BIOME_MAX_Y) {
            return null;
        }
        double caveNoise = valueNoise(blockX, blockZ, 0.0045, 0x4341564542494f4dL);
        if (isHighMountainSourceHeight(sourceHeightDecimetres) && blockY <= DEEP_DARK_MAX_Y) {
            return deepDark;
        }
        // Sulfur before lush: Wales AABB + noise; Vale core easier than soft Wales.
        // Defaults: Vale 0.20, soft Wales 0.40 (override both via -Dukgeo.sulfurCavesNoiseThreshold).
        if (sulfurCaves != null && blockY <= SULFUR_CAVES_MAX_Y && haveBng
            && VanillaBackportBiomeRegions.inSulfurWales(easting, northing)) {
            double threshold = SULFUR_NOISE_OVERRIDE != null
                ? SULFUR_NOISE_OVERRIDE
                : VanillaBackportBiomeRegions.defaultSulfurNoiseThreshold(easting, northing);
            if (caveNoise > threshold) {
                return sulfurCaves;
            }
        }
        if (blockY <= LUSH_CAVES_MAX_Y && caveNoise > LUSH_CAVES_NOISE_THRESHOLD) {
            return lushCaves;
        }
        if (blockY <= DRIPSTONE_CAVES_MAX_Y && caveNoise < DRIPSTONE_CAVES_NOISE_THRESHOLD) {
            return dripstoneCaves;
        }
        return null;
    }

    private static int blockYFromQuart(int quartY) {
        return quartY << 2;
    }

    private static double valueNoise(int x, int z, double frequency, long salt) {
        int ix = (int) Math.floor(x * frequency);
        int iz = (int) Math.floor(z * frequency);
        double fx = x * frequency - ix;
        double fz = z * frequency - iz;
        double a = hashSigned(ix, iz, salt);
        double b = hashSigned(ix + 1, iz, salt);
        double c = hashSigned(ix, iz + 1, salt);
        double d = hashSigned(ix + 1, iz + 1, salt);
        double sx = smoothstep(fx);
        double sz = smoothstep(fz);
        return lerp(lerp(a, b, sx), lerp(c, d, sx), sz);
    }

    private static double hashSigned(int x, int z, long salt) {
        long value = x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL ^ salt;
        value ^= value >>> 30;
        value *= 0xBF58476D1CE4E5B9L;
        value ^= value >>> 27;
        value *= 0x94D049BB133111EBL;
        value ^= value >>> 31;
        return ((value >>> 11) * 0x1.0p-53) * 2.0 - 1.0;
    }

    private static double smoothstep(double value) {
        double t = Math.clamp(value, 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private static boolean isHighMountainSourceHeight(int decimetres) {
        /*
         * BiomeSource does not receive the chunk generator's final shaped surface Y, but in
         * the current UKGeo preset a source height around 420m maps to roughly Y=140+ after
         * sea level and height scaling. Make this threshold tunable for future presets.
         */
        return decimetres >= MOUNTAIN_BIOME_SOURCE_HEIGHT_DECIMETRES;
    }

    private Holder<Biome> biomeForVegetationClass(int vegetationClass) {
        return switch (vegetationClass) {
            case 0 -> ocean;
            case 1 -> broadleafWoodland;
            case 2 -> coniferWoodland;
            case 3 -> arable;
            case 4 -> improvedGrassland;
            case 5 -> neutralGrassland;
            case 6 -> calcareousGrassland;
            case 7 -> acidGrassland;
            case 8 -> wetland;
            case 9 -> heath;
            case 10 -> freshwater;
            case 11 -> urban;
            case 12 -> rocky;
            default -> fallback;
        };
    }

    private RuntimeData data() {
        RuntimeData data = runtimeData;
        if (data != null || attemptedDataLoad) {
            return data;
        }
        synchronized (this) {
            if (runtimeData != null || attemptedDataLoad) {
                return runtimeData;
            }
            attemptedDataLoad = true;
            Path root = explicitDataRoot != null
                ? explicitDataRoot
                : UkGeoConfig.dataRoot(Path.of(".").toAbsolutePath().normalize());
            try {
                TileManifest manifest = TileManifest.load(root);
                R16HeightTileLayer height = new R16HeightTileLayer(manifest);
                U8OreTileLayer vegetationLayer = manifest.vegetationPath == null
                    ? null
                    : new U8OreTileLayer(manifest, "vegetation", manifest.vegetationPath, manifest.vegetationCellBlocks, manifest.paddedWidth, manifest.paddedDepth);
                U8OreTileLayer biomeRegionLayer = manifest.biomeRegionsPath == null
                    ? null
                    : new U8OreTileLayer(manifest, "biome_regions", manifest.biomeRegionsPath, manifest.biomeRegionsCellBlocks, manifest.paddedWidth, manifest.paddedDepth);
                U8OreTileLayer riverLayer = manifest.riversPath == null ? null : new U8OreTileLayer(manifest, "rivers", manifest.riversPath);
                runtimeData = new RuntimeData(
                    height,
                    vegetationLayer,
                    biomeRegionLayer,
                    riverLayer,
                    manifest.biomeRegionsCellBlocks,
                    Math.max(1, manifest.vegetationCellBlocks),
                    manifest.toReference()
                );
            } catch (IOException | RuntimeException ex) {
                UkGeoMod.LOGGER.warn("UK vegetation biome data is missing or invalid; using fallback biome: {}", ex.getMessage());
                runtimeData = null;
            }
            return runtimeData;
        }
    }

    private record ExtraBiomes(
        Holder<Biome> mountains,
        Holder<Biome> lushCaves,
        Holder<Biome> deepDark,
        Holder<Biome> dripstoneCaves,
        Optional<Holder<Biome>> paleGarden,
        Optional<Holder<Biome>> dappledForest,
        Optional<Holder<Biome>> sulfurCaves
    ) {
        private static final MapCodec<ExtraBiomes> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            Biome.CODEC.fieldOf("mountains").forGetter(ExtraBiomes::mountains),
            Biome.CODEC.fieldOf("lush_caves").forGetter(ExtraBiomes::lushCaves),
            Biome.CODEC.fieldOf("deep_dark").forGetter(ExtraBiomes::deepDark),
            Biome.CODEC.fieldOf("dripstone_caves").forGetter(ExtraBiomes::dripstoneCaves),
            Biome.CODEC.optionalFieldOf("pale_garden").forGetter(ExtraBiomes::paleGarden),
            Biome.CODEC.optionalFieldOf("dappled_forest").forGetter(ExtraBiomes::dappledForest),
            Biome.CODEC.optionalFieldOf("sulfur_caves").forGetter(ExtraBiomes::sulfurCaves)
        ).apply(instance, ExtraBiomes::new));
    }

    String perfSummary() {
        long c = metrics.calls.sum();
        return ("calls=%d totalMs=%.3f avgUs=%.2f nodataOcean=%d underground=%d river=%d mountain=%d surface=%d "
            + "bngMs=%.3f smoothMs=%.3f softenCalls=%d softenProbes=%d softenMs=%.3f vbRemap=%d fallback=%d xzHit=%d xzMiss=%d"
            ).formatted(
                c,
                metrics.totalNanos.sum() / 1_000_000.0,
                c <= 0 ? 0.0 : (metrics.totalNanos.sum() / (double) c) / 1_000.0,
                metrics.nodataOceanCalls.sum(),
                metrics.undergroundCalls.sum(),
                metrics.riverCalls.sum(),
                metrics.mountainCalls.sum(),
                metrics.surfaceClassCalls.sum(),
                metrics.bngLookupNanos.sum() / 1_000_000.0,
                metrics.smoothedClassNanos.sum() / 1_000_000.0,
                metrics.woodlandSoftenCalls.sum(),
                metrics.woodlandSoftenProbes.sum(),
                metrics.woodlandSoftenNanos.sum() / 1_000_000.0,
                metrics.vanillaBackportRemapCalls.sum(),
                metrics.fallbackCalls.sum(),
                metrics.xzCacheHits.sum(),
                metrics.xzCacheMisses.sum()
            );
    }

    BiomeMetricsSnapshot perfSnapshot() {
        return new BiomeMetricsSnapshot(
            metrics.calls.sum(),
            metrics.totalNanos.sum(),
            metrics.nodataOceanCalls.sum(),
            metrics.undergroundCalls.sum(),
            metrics.riverCalls.sum(),
            metrics.mountainCalls.sum(),
            metrics.surfaceClassCalls.sum(),
            metrics.woodlandSoftenCalls.sum(),
            metrics.woodlandSoftenProbes.sum(),
            metrics.woodlandSoftenNanos.sum(),
            metrics.vanillaBackportRemapCalls.sum(),
            metrics.fallbackCalls.sum(),
            metrics.bngLookupNanos.sum(),
            metrics.smoothedClassNanos.sum(),
            metrics.xzCacheHits.sum(),
            metrics.xzCacheMisses.sum()
        );
    }

    void resetPerfMetrics() {
        metrics.reset();
        clearXzCache();
    }

    void clearXzCache() {
        for (int i = 0; i < xzColumnCache.length(); i++) {
            xzColumnCache.lazySet(i, null);
        }
    }

    record BiomeMetricsSnapshot(
        long calls,
        long totalNanos,
        long nodataOceanCalls,
        long undergroundCalls,
        long riverCalls,
        long mountainCalls,
        long surfaceClassCalls,
        long woodlandSoftenCalls,
        long woodlandSoftenProbes,
        long woodlandSoftenNanos,
        long vanillaBackportRemapCalls,
        long fallbackCalls,
        long bngLookupNanos,
        long smoothedClassNanos,
        long xzCacheHits,
        long xzCacheMisses
    ) {
    }

    private static final class ColumnXzCacheEntry {
        final int quartX;
        final int quartZ;
        final boolean nodataOcean;
        final boolean highMountain;
        final boolean sulfurEligible;
        final boolean lushEligible;
        final boolean dripstoneEligible;
        final boolean haveBng;
        final double easting;
        final double northing;
        volatile Holder<Biome> surfaceBiome;

        ColumnXzCacheEntry(
            int quartX,
            int quartZ,
            boolean nodataOcean,
            boolean highMountain,
            boolean sulfurEligible,
            boolean lushEligible,
            boolean dripstoneEligible,
            boolean haveBng,
            double easting,
            double northing
        ) {
            this.quartX = quartX;
            this.quartZ = quartZ;
            this.nodataOcean = nodataOcean;
            this.highMountain = highMountain;
            this.sulfurEligible = sulfurEligible;
            this.lushEligible = lushEligible;
            this.dripstoneEligible = dripstoneEligible;
            this.haveBng = haveBng;
            this.easting = easting;
            this.northing = northing;
        }

        static ColumnXzCacheEntry nodataOcean(int quartX, int quartZ, Holder<Biome> ocean) {
            ColumnXzCacheEntry e = new ColumnXzCacheEntry(
                quartX, quartZ, true, false, false, false, false, false, Double.NaN, Double.NaN);
            e.surfaceBiome = ocean;
            return e;
        }
    }

    private static final class BiomeMetrics {
        final LongAdder calls = new LongAdder();
        final LongAdder totalNanos = new LongAdder();
        final LongAdder nodataOceanCalls = new LongAdder();
        final LongAdder undergroundCalls = new LongAdder();
        final LongAdder riverCalls = new LongAdder();
        final LongAdder mountainCalls = new LongAdder();
        final LongAdder surfaceClassCalls = new LongAdder();
        final LongAdder woodlandSoftenCalls = new LongAdder();
        final LongAdder woodlandSoftenProbes = new LongAdder();
        final LongAdder woodlandSoftenNanos = new LongAdder();
        final LongAdder vanillaBackportRemapCalls = new LongAdder();
        final LongAdder fallbackCalls = new LongAdder();
        final LongAdder bngLookupNanos = new LongAdder();
        final LongAdder smoothedClassNanos = new LongAdder();
        final LongAdder xzCacheHits = new LongAdder();
        final LongAdder xzCacheMisses = new LongAdder();

        void reset() {
            calls.reset();
            totalNanos.reset();
            nodataOceanCalls.reset();
            undergroundCalls.reset();
            riverCalls.reset();
            mountainCalls.reset();
            surfaceClassCalls.reset();
            woodlandSoftenCalls.reset();
            woodlandSoftenProbes.reset();
            woodlandSoftenNanos.reset();
            vanillaBackportRemapCalls.reset();
            fallbackCalls.reset();
            bngLookupNanos.reset();
            smoothedClassNanos.reset();
            xzCacheHits.reset();
            xzCacheMisses.reset();
        }
    }

    private record RuntimeData(
        R16HeightTileLayer height,
        U8OreTileLayer vegetationLayer,
        U8OreTileLayer biomeRegionLayer,
        U8OreTileLayer riverLayer,
        int biomeRegionCellBlocks,
        int vegetationCellBlocks,
        UkGeoReference reference
    ) {
    }
}
