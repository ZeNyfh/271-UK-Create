package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import static com.ukgeo.worldgen.RiverOceanNodataRegressionTest.fillLandBox;
import static com.ukgeo.worldgen.RiverOceanNodataRegressionTest.fillOceanNodata;
import static com.ukgeo.worldgen.RiverOceanNodataRegressionTest.fillVegetation;
import static com.ukgeo.worldgen.RiverOceanNodataRegressionTest.setRawDm;

import com.ukgeo.worldgen.RiverOceanNodataRegressionTest.Col;
import com.ukgeo.worldgen.RiverOceanNodataRegressionTest.Harness;
import com.ukgeo.worldgen.RiverProfileAndLakeIntersectionTest.SyntheticGrid;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DrainedLowGroundTest {
    private static final byte KIND_DRY = UkGeoChunkGenerator.CombinedWaterField.KIND_DRY;
    private static final byte KIND_OCEAN = UkGeoChunkGenerator.CombinedWaterField.KIND_OCEAN;

    @TempDir
    Path temp;
    @BeforeAll
    static void bootstrapMinecraft() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void drainedFarmlandBesideMarshRiverIsDryLandWithOneRiverBowl() throws Exception {
        // Waveney marsh: sub-datum grazing marsh (farmland cover, height-layer provenance) around a wide
        // tidal river. The marsh must not flood as a 2-deep shelf around the river's own bowl.
        Harness h = new Harness(marshRiver(UkGeoChunkGenerator.VEGETATION_IMPROVED_GRASSLAND).writeTo(temp.resolve("drained_marsh")));

        Col marsh = h.col(46, 64);
        assertEquals(R16HeightTileLayer.HeightSampleState.VALID, marsh.hState());
        assertEquals(DrainedLowGround.DRAINED_DECIMETRES, h.rig.runtimeData().height().sampleDecimetresOrNodata(46, 64));
        assertEquals(KIND_DRY, marsh.fieldKind());
        assertEquals(65, marsh.terrainTop(), "drained marsh sits one block above the waterline");

        Col centre = h.col(64, 64);
        assertEquals(R16HeightTileLayer.HeightSampleState.NEGATIVE_BATHY, centre.hState(), "river cells keep their height");
        assertEquals(KIND_OCEAN, centre.fieldKind());
        assertEquals(64, centre.plannedWaterY());
        assertTrue(centre.terrainTop() <= 60, "river keeps its bowl, top=" + centre.terrainTop());

        for (int x = 40; x <= 88; x++) {
            Col c = h.col(x, 64);
            boolean wet = c.plannedWaterY() > c.terrainTop();
            assertEquals(Math.abs(x - 64) <= 6, wet, "only the river mask is wet at x=" + x + ", top=" + c.terrainTop());
        }
    }

    @Test
    void wetlandMarineAndRiverCellsStayWater() throws Exception {
        SyntheticGrid g = marshRiver(UkGeoChunkGenerator.VEGETATION_WETLAND);
        g.setBathymetry(80, 88, 40, 88, -8, BathymetryLayer.SOURCE_DTM_SURVEYED);
        fillVegetation(g, 80, 88, 40, 88, UkGeoChunkGenerator.VEGETATION_ARABLE);
        Harness h = new Harness(g.writeTo(temp.resolve("wet_marsh")));

        Col wetland = h.col(46, 64);
        assertEquals(R16HeightTileLayer.HeightSampleState.NEGATIVE_BATHY, wetland.hState());
        assertEquals(KIND_OCEAN, wetland.fieldKind());
        assertEquals(62, wetland.terrainTop(), "wetland marsh keeps the shallow shelf");
        assertEquals(R16HeightTileLayer.HeightSampleState.NEGATIVE_BATHY, h.col(84, 64).hState(),
            "farmland cover over a marine DTM is still sea");
    }

    @Test
    void nonEmergentFarmlandIsLiftedButEmergentLandIsUntouched() throws Exception {
        SyntheticGrid g = marshRiver(UkGeoChunkGenerator.VEGETATION_ARABLE);
        for (int z = 40; z <= 88; z++) {
            setRawDm(g, 42, z, (short) 5);
            setRawDm(g, 44, z, (short) 35);
        }
        Harness h = new Harness(g.writeTo(temp.resolve("non_emergent_farmland")));
        assertEquals(DrainedLowGround.DRAINED_DECIMETRES, h.rig.runtimeData().height().sampleDecimetresOrNodata(42, 64));
        assertEquals(35, h.rig.runtimeData().height().sampleDecimetresOrNodata(44, 64));
        assertEquals(-32768, h.rig.runtimeData().height().sampleDecimetresOrNodata(64, 64), "river cell stays below the datum");
    }

    @Test
    void drainedCoverClasses() {
        for (int v : new int[] {1, 2, 3, 4, 5, 6, 7, 9, 11}) {
            assertTrue(DrainedLowGround.isDrainedLandCover(v), "class " + v);
        }
        for (int v : new int[] {0, 8, 10, 12, 13}) {
            assertFalse(DrainedLowGround.isDrainedLandCover(v), "class " + v);
        }
        assertTrue(DrainedLowGround.isLandSideSource(BathymetryLayer.SOURCE_HEIGHT_LAYER));
        assertTrue(DrainedLowGround.isLandSideSource(BathymetryLayer.SOURCE_COASTAL_FILL));
        assertFalse(DrainedLowGround.isLandSideSource(BathymetryLayer.SOURCE_DTM_SURVEYED));
        assertFalse(DrainedLowGround.isLandSideSource(BathymetryLayer.SOURCE_FALLBACK));
        assertFalse(DrainedLowGround.isLandSideSource(BathymetryLayer.SOURCE_NONE));
    }

    /** Sub-datum marsh box (-0.8 m, height-layer provenance, given cover) crossed by a wide river at x=64. */
    private static SyntheticGrid marshRiver(int marshCover) {
        SyntheticGrid g = new SyntheticGrid(0, 0, 128, 128, 64, 4);
        g.fillHeightMetres(20.0);
        for (int z = 40; z <= 88; z++) {
            for (int x = 40; x <= 88; x++) {
                setRawDm(g, x, z, (short) -8);
            }
        }
        g.setBathymetry(40, 88, 40, 88, -8, BathymetryLayer.SOURCE_HEIGHT_LAYER);
        fillVegetation(g, 40, 88, 40, 88, marshCover);
        fillOceanNodata(g, 0, 127, 104, 127);
        fillLandBox(g, 0, 12, 116, 127, 16.0);
        fillLandBox(g, 115, 127, 116, 127, 16.0);
        g.stampStraightRiverZ(64, 16, 96, 6, 4, 304, 64);
        return g;
    }

    /** Waveney marsh cross-section (14672, 3386); set -Dukgeo.drainedLowGroundDataRoot to a dataset covering it. */
    @Test
    void optionalDumpWaveneyMarshCrossSection() throws Exception {
        String rootProp = System.getProperty("ukgeo.drainedLowGroundDataRoot", "").trim();
        assumeTrue(!rootProp.isEmpty() && Files.isRegularFile(Path.of(rootProp).resolve("manifest.json")),
            "set -Dukgeo.drainedLowGroundDataRoot to dump the Waveney marsh cross-section");
        Harness h = new Harness(Path.of(rootProp));
        StringBuilder out = new StringBuilder();
        for (int x = 14600; x <= 14720; x++) {
            Col c = h.col(x, 3386);
            out.append(x).append(" kind=").append(c.fieldKind()).append(" h=").append(c.hState())
                .append(" dm=").append(h.rig.runtimeData().height().sampleDecimetresOrNodata(x, 3386))
                .append(" water=").append(c.plannedWaterY()).append(" top=").append(c.terrainTop()).append('\n');
        }
        System.out.println(out);
    }
}
