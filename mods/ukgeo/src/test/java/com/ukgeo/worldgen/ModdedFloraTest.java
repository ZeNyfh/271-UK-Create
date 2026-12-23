package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class ModdedFloraTest {
    /**
     * Natural flora blocks in the installed mods (Farmer's Delight 1.21.1-1.3.4,
     * Wilder Nature 1.1.9), from each jar's blockstates. Update when a mod is upgraded.
     */
    private static final Set<String> INSTALLED = Set.of(
        "farmersdelight:wild_cabbages",
        "farmersdelight:wild_onions",
        "farmersdelight:wild_tomatoes",
        "farmersdelight:wild_carrots",
        "farmersdelight:wild_potatoes",
        "farmersdelight:wild_beetroots",
        "farmersdelight:wild_rice",
        "farmersdelight:sandy_shrub",
        "farmersdelight:brown_mushroom_colony",
        "farmersdelight:red_mushroom_colony",
        "wildernature:hazelnut_bush"
    );

    @Test
    void everyListedPlantExistsInTheInstalledMods() {
        Stream.of(ModdedFlora.ARABLE, ModdedFlora.GRASSLAND, ModdedFlora.BROADLEAF, ModdedFlora.CONIFER,
                new String[] {ModdedFlora.SANDY_SHRUB, ModdedFlora.HAZELNUT_BUSH})
            .flatMap(Stream::of)
            .forEach(id -> assertTrue(INSTALLED.contains(id), id + " is not a block in the installed mods"));
    }

    @Test
    void hazelGrowsInBroadleafWoodlandOnly() {
        assertTrue(Set.of(ModdedFlora.BROADLEAF).contains(ModdedFlora.HAZELNUT_BUSH));
        assertFalse(Set.of(ModdedFlora.CONIFER).contains(ModdedFlora.HAZELNUT_BUSH));
        assertFalse(Set.of(ModdedFlora.GRASSLAND).contains(ModdedFlora.HAZELNUT_BUSH));
    }

    @Test
    void hazelAgesAreGrownOrFruiting() {
        assertEquals(1, ModdedFlora.hazelAge(0.0));
        assertEquals(2, ModdedFlora.hazelAge(0.5));
        assertEquals(3, ModdedFlora.hazelAge(0.999));
        assertEquals(3, ModdedFlora.hazelAge(1.0));
    }

    @Test
    void beachShrubsGrowInPatches() {
        assertFalse(ModdedFlora.beachShrubAt(ModdedFlora.BEACH_SHRUB_PATCH_THRESHOLD, 0.0));
        assertTrue(ModdedFlora.beachShrubAt(1.0, ModdedFlora.BEACH_SHRUB_PEAK_CHANCE * 0.5));
        assertFalse(ModdedFlora.beachShrubAt(1.0, ModdedFlora.BEACH_SHRUB_PEAK_CHANCE));
    }
}
