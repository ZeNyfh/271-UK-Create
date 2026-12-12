package com.ukgeo.worldgen;

/**
 * Farmland at or below the datum behind sea walls (Broads grazing marsh, Fens, Levels). OS Terrain 50
 * stores it too low to emerge, which the height pipeline reads as represented ocean, so it would flood as
 * a shallow sheet around the real river. A valid sample below {@link #DRAINED_DECIMETRES} is drained land
 * when its bathymetry provenance is land-side (height-layer low ground or coastal fill, never a marine
 * DTM), CORINE maps farmland, woodland, heath or urban cover there and no river vector crosses it; it
 * loads as {@link #DRAINED_DECIMETRES} instead. Rivers, open and tidal water, wetland, salt marsh,
 * intertidal flats and beaches keep their height.
 */
final class DrainedLowGround {
    /** One block above the waterline under the production lowland scale. */
    static final short DRAINED_DECIMETRES = 20;

    private final TileManifest manifest;
    private final BathymetryLayer bathymetry;
    private final U8OreTileLayer vegetation;
    private final U8OreTileLayer rivers;

    private DrainedLowGround(TileManifest manifest, BathymetryLayer bathymetry, U8OreTileLayer vegetation, U8OreTileLayer rivers) {
        this.manifest = manifest;
        this.bathymetry = bathymetry;
        this.vegetation = vegetation;
        this.rivers = rivers;
    }

    /** Null unless the dataset has bathymetry provenance, vegetation and a river mask. */
    static DrainedLowGround open(TileManifest manifest, BathymetryLayer bathymetry, U8OreTileLayer vegetation, U8OreTileLayer rivers) {
        if (!Boolean.parseBoolean(System.getProperty("ukgeo.drainedLowGround", "true"))
            || bathymetry == null || !bathymetry.hasSourceLayer() || vegetation == null || rivers == null) {
            return null;
        }
        return new DrainedLowGround(manifest, bathymetry, vegetation, rivers);
    }

    /**
     * Woodland, farmland, grassland, heath and urban cover; never none/sea/estuary (0), wetland, salt marsh
     * and intertidal (8), freshwater (10) or rocky/beach (12).
     */
    static boolean isDrainedLandCover(int vegetationClass) {
        return vegetationClass >= 1 && vegetationClass <= 11 && vegetationClass != 8 && vegetationClass != 10;
    }

    static boolean isLandSideSource(int sourceClass) {
        return sourceClass == BathymetryLayer.SOURCE_HEIGHT_LAYER || sourceClass == BathymetryLayer.SOURCE_COASTAL_FILL;
    }

    /** Lifts drained cells of one freshly decoded height tile in place. */
    void apply(TileCoord coord, short[] samples) {
        byte[] source = bathymetry.sourceTile(coord);
        byte[] river = rivers.tile(coord);
        if (river == null) {
            return;
        }
        int size = manifest.tileSize;
        int baseX = manifest.minecraftMinX + coord.tileX() * size;
        int baseZ = manifest.minecraftMinZ + coord.tileZ() * size;
        for (int lz = 0; lz < size; lz++) {
            for (int lx = 0; lx < size; lx++) {
                int idx = lz * size + lx;
                short v = samples[idx];
                if (v >= DRAINED_DECIMETRES || v == R16HeightTileLayer.NODATA
                    || !isLandSideSource(source[idx] & 0xFF) || river[idx] != 0
                    || !isDrainedLandCover(vegetation.sampleOrDefault(baseX + lx, baseZ + lz, 0))) {
                    continue;
                }
                samples[idx] = DRAINED_DECIMETRES;
            }
        }
    }
}
