package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySetBuilder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.NoiseData;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouterData;
import net.minecraft.world.level.levelgen.RandomState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Production servers hand the cave path datapack-registry {@code NoiseGeneratorSettings} (holders distinct from
 * {@link VanillaCaveSampler.BuiltInWorldgenLookup}) and, because UKGeo is not a noise-based generator, a
 * {@link RandomState} built from {@link NoiseGeneratorSettings#dummy()} whose router is all zeros.
 */
class VanillaCaveLiveRegistryTest {
    private static final long SEED = 1707024272693402335L;

    @BeforeAll
    static void bootstrap() {
        if (net.neoforged.fml.loading.LoadingModList.get() == null) {
            net.neoforged.fml.loading.LoadingModList.of(List.of(), List.of(), List.of(), List.of(), java.util.Map.of());
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static NoiseGeneratorSettings independentlyLoadedOverworld() {
        return new RegistrySetBuilder()
            .add(Registries.NOISE, NoiseData::bootstrap)
            .add(Registries.DENSITY_FUNCTION, NoiseRouterData::bootstrap)
            .add(Registries.NOISE_SETTINGS, NoiseGeneratorSettings::bootstrap)
            .build(RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY))
            .lookupOrThrow(Registries.NOISE_SETTINGS)
            .getOrThrow(NoiseGeneratorSettings.OVERWORLD)
            .value();
    }

    @Test
    void liveRegistrySettingsWithServerDummyRandomStateStillReplaceVanillaTerrain() {
        NoiseGeneratorSettings live = independentlyLoadedOverworld();
        RandomState serverRandom = RandomState.create(
            NoiseGeneratorSettings.dummy(), VanillaCaveSampler.BuiltInWorldgenLookup.noises(), SEED
        );
        VanillaCaveSampler.SeedBoundCaveRouter router = VanillaCaveSampler.getOrCompileRouter(live, SEED, serverRandom);

        assertTrue(router.slopedCheeseReplaced, "vanilla sloped_cheese terrain must never drive UKGeo cave carving");
        assertTrue(router.topSlideNeutralised, "overworld top slide must be neutralised");
        assertTrue(router.standardOverworld5Slot, "overworld cave graph must compile to the 5-slot router");
        assertNotNull(router.fastKernel, "expected verified fast kernel");
        DensityFunction barrier = router.randomState.router().barrierNoise();
        assertTrue(
            barrier.minValue() < barrier.maxValue(),
            "aquifer noises must come from the overworld router, not the all-zero dummy router"
        );
    }
}
