package com.ukgeo.worldgen;

/**
 * Classifies height samples that become dry Minecraft terrain above the waterline.
 * Positive DEM values alone are not enough: scaling and integer rounding can leave the
 * generated surface at or below sea level, and those cells must not seed the ocean-floor
 * land-distance field.
 */
final class DryLandSeedPolicy {
    private final double heightScale;
    private final double lowlandExtraScale;
    private final double lowlandCeilingMetres;

    DryLandSeedPolicy(double heightScale, double lowlandExtraScale, double lowlandCeilingMetres) {
        this.heightScale = heightScale;
        this.lowlandExtraScale = Math.max(0.0, lowlandExtraScale);
        this.lowlandCeilingMetres = Math.max(1.0, lowlandCeilingMetres);
    }

    /**
     * Blocks of elevation above sea level after the same lowland scaling {@link UkGeoChunkGenerator}
     * uses for coastal {@code rawSurfaceY} (highland smoothing is irrelevant near sea level).
     */
    int blocksAboveSea(int decimetres) {
        if (decimetres == R16HeightTileLayer.NODATA || decimetres <= 0) {
            return 0;
        }
        double metres = decimetres / 10.0;
        double lowlandWeight = 1.0 - Math.clamp(metres / lowlandCeilingMetres, 0.0, 1.0);
        double scale = heightScale + lowlandExtraScale * lowlandWeight;
        return Math.max(0, Math.round((float) (metres * scale)));
    }

    /** True when the sample would generate terrain strictly above the Minecraft waterline. */
    boolean emergesAboveSea(int decimetres) {
        return blocksAboveSea(decimetres) > 0;
    }
}
