package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class Wg35LandStepCompareTest {
    @BeforeAll
    static void boot() {
        if (LoadingModList.get() == null) {
            LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void compareStep1VsStep8AroundFormation() throws Exception {
        if (!Boolean.getBoolean("ukgeo.runWg35StepCompare")) {
            return;
        }
        Path root = Path.of("/tmp/ukgeo_wg3_overlay");
        BenchmarkWorkloads.GeneratorRig rig = BenchmarkWorkloads.createRig(root);
        UkGeoChunkGenerator gen = rig.generator();
        Method nearestLand = UkGeoChunkGenerator.class.getDeclaredMethod(
            "nearestHeightLand", HeightTileWindow.class, int.class, int.class, int.class, int.class, boolean.class,
            UkGeoChunkGenerator.WaterShapeCache.class);
        nearestLand.setAccessible(true);
        Method blocks = null;
        int cx=14547, cz=3754;
        int disagree=0, checked=0;
        StringBuilder sb=new StringBuilder("x,z,rawDm,dStep8,dStep1,floor8,floor1\n");
        for (int z=cz-16; z<=cz+16; z++) {
            for (int x=cx-16; x<=cx+16; x++) {
                int raw = rig.runtimeData().height().sampleDecimetresOrNodata(x, z);
                Optional<?> a = (Optional<?>) nearestLand.invoke(gen, null, x, z, 96, 8, true, null);
                Optional<?> b = (Optional<?>) nearestLand.invoke(gen, null, x, z, 96, 1, true, null);
                double da = a.isPresent() ? blocksOf(a.get()) : -1;
                double db = b.isPresent() ? blocksOf(b.get()) : -1;
                int f8 = gen.computeSurfaceY(rig.runtimeData(), null, x, z);
                // temporarily can't force step for computeSurfaceY; just record distances
                if (Math.abs(da-db) > 0.6) {
                    disagree++;
                }
                checked++;
                sb.append(String.format(Locale.ROOT, "%d,%d,%d,%.2f,%.2f,%d,\n", x,z,raw,da,db,f8));
            }
        }
        Path out=Path.of("/tmp/wg3_5_diag/step_compare.csv");
        Files.createDirectories(out.getParent());
        Files.writeString(out, sb.toString());
        System.out.println("checked="+checked+" disagree_gt_0.6="+disagree+" wrote "+out);
        assertEquals(0, disagree, "after WG3.5 refine, step-8 must match step-1");
    }

    private static double blocksOf(Object land) throws Exception {
        Method m = land.getClass().getDeclaredMethod("blocks");
        m.setAccessible(true);
        return ((Number) m.invoke(land)).doubleValue();
    }
}
