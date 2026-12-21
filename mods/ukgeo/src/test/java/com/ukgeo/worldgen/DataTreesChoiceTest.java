package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.data.worldgen.features.TreeFeatures;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import org.junit.jupiter.api.Test;

class DataTreesChoiceTest {
    private static final int SOUTH = 1000; // z south of the Highland line used below
    private static final int LINE = 0;

    private static Map<ResourceKey<ConfiguredFeature<?, ?>>, Integer> tally(int type, double density, double yew, boolean wet, int zBase) {
        Map<ResourceKey<ConfiguredFeature<?, ?>>, Integer> counts = new HashMap<>();
        for (int x = 0; x < 300; x++) {
            for (int z = 0; z < 300; z++) {
                counts.merge(DataTrees.choose(type, density, yew, wet, x, zBase + z, LINE), 1, Integer::sum);
            }
        }
        return counts;
    }

    private static double share(Map<ResourceKey<ConfiguredFeature<?, ?>>, Integer> counts, ResourceKey<ConfiguredFeature<?, ?>> key) {
        int total = counts.values().stream().mapToInt(Integer::intValue).sum();
        return counts.getOrDefault(key, 0) / (double) total;
    }

    @Test
    void yewGrovesGrowOnlyDarkOakPaleOakAndAcacia() {
        var counts = tally(DataTrees.CONIFER, 0.95, 0.5, true, SOUTH);
        assertEquals(Set.of(TreeFeatures.DARK_OAK, DataTrees.PALE_OAK, TreeFeatures.ACACIA), counts.keySet());
        assertEquals(DataTrees.YEW_DARK_OAK_SHARE, share(counts, TreeFeatures.DARK_OAK), 0.01);
        assertEquals(DataTrees.YEW_PALE_OAK_SHARE, share(counts, DataTrees.PALE_OAK), 0.01);
    }

    @Test
    void wetlandsGrowSwampOakAndMangrove() {
        var counts = tally(DataTrees.BROADLEAF, 0.5, 0.0, true, SOUTH);
        assertEquals(Set.of(TreeFeatures.SWAMP_OAK, TreeFeatures.MANGROVE), counts.keySet());
        assertEquals(DataTrees.WETLAND_SWAMP_OAK_SHARE, share(counts, TreeFeatures.SWAMP_OAK), 0.01);
    }

    @Test
    void matureConiferForestHasGiantsAndYoungConifersDoNot() {
        var mature = tally(DataTrees.CONIFER, 0.95, 0.0, false, SOUTH);
        double giants = share(mature, TreeFeatures.MEGA_SPRUCE) + share(mature, TreeFeatures.MEGA_PINE);
        assertEquals(DataTrees.GIANT_CONIFER_SHARE, giants, 0.01);
        assertEquals(DataTrees.LOWLAND_GIANT_PINE_SHARE, share(mature, TreeFeatures.MEGA_PINE) / giants, 0.03);

        var highland = tally(DataTrees.CONIFER, 0.95, 0.0, false, -100_000);
        double hGiants = share(highland, TreeFeatures.MEGA_SPRUCE) + share(highland, TreeFeatures.MEGA_PINE);
        assertEquals(DataTrees.HIGHLAND_GIANT_PINE_SHARE, share(highland, TreeFeatures.MEGA_PINE) / hGiants, 0.03);

        var young = tally(DataTrees.CONIFER, 0.5, 0.0, false, SOUTH);
        assertEquals(0.0, share(young, TreeFeatures.MEGA_SPRUCE) + share(young, TreeFeatures.MEGA_PINE));
    }

    @Test
    void cherryIsScatteredInWoodsButNotParkland() {
        for (int type : List.of(DataTrees.BROADLEAF, DataTrees.MIXED)) {
            double cherry = share(tally(type, 0.9, 0.0, false, SOUTH), TreeFeatures.CHERRY);
            assertTrue(cherry > DataTrees.CHERRY_SHARE * 0.6 && cherry <= DataTrees.CHERRY_SHARE * 1.1, "cherry share " + cherry);
        }
        assertEquals(0.0, share(tally(DataTrees.PARKLAND, 0.9, 0.0, false, SOUTH), TreeFeatures.CHERRY));
        assertEquals(0.0, share(tally(DataTrees.BROADLEAF, 0.22, 0.0, false, SOUTH), TreeFeatures.CHERRY)); // hedgerow
        assertEquals(0.0, share(tally(DataTrees.CONIFER, 0.9, 0.0, false, SOUTH), TreeFeatures.CHERRY));
    }

    @Test
    void untouchedWoodsKeepTheirOldSpecies() {
        int same = 0, total = 0;
        for (int x = 0; x < 200; x++) {
            for (int z = 0; z < 200; z++) {
                var before = DataTrees.pick(DataTrees.PARKLAND, DataTrees.unitHash(x, z, 0x5452454553L ^ 0x7177));
                same += before == DataTrees.choose(DataTrees.PARKLAND, 0.9, 0.0, false, x, z, LINE) ? 1 : 0;
                total++;
            }
        }
        assertEquals(total, same);
    }

    @Test
    void yewWeightFallsOffWithDistance() {
        var groves = new DataTrees.YewGroves(List.of(new int[] {100, -40}, new int[] {-500, 63}));
        assertEquals(1.0, groves.weight(100, -40, 24), 1e-9);
        assertEquals(0.5, groves.weight(112, -40, 24), 1e-9);
        assertEquals(0.0, groves.weight(124, -40, 24), 1e-9);
        assertEquals(1.0 - 1.0 / 24, groves.weight(-500, 64, 24), 1e-9); // across a grid cell edge
        assertEquals(0.0, groves.weight(0, 0, 24));
        assertEquals(2, groves.count);
    }
}
