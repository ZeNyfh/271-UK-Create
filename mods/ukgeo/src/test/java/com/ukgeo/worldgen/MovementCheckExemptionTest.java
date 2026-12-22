package com.ukgeo.worldgen;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.level.GameType;
import org.junit.jupiter.api.Test;

class MovementCheckExemptionTest {
    @Test
    void spectatorAndCreativeSkipTheSpeedCheck() {
        assertTrue(MovementCheckExemption.exempt(GameType.SPECTATOR));
        assertTrue(MovementCheckExemption.exempt(GameType.CREATIVE));
    }

    @Test
    void survivalAndAdventureAreStillChecked() {
        assertFalse(MovementCheckExemption.exempt(GameType.SURVIVAL));
        assertFalse(MovementCheckExemption.exempt(GameType.ADVENTURE));
    }
}
