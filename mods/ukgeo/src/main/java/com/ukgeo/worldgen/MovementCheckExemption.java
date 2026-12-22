package com.ukgeo.worldgen;

import net.minecraft.world.level.GameType;

/**
 * Which players skip vanilla's "moved too quickly!" check.
 *
 * <p>The map is huge, and spectator or creative players fly across it far faster than the
 * 10-blocks-per-tick limit that vanilla enforces on dedicated servers, so they got rubberbanded back.
 * Survival and adventure players are still checked as normal.
 */
public final class MovementCheckExemption {
    private MovementCheckExemption() {}

    public static boolean exempt(GameType mode) {
        return mode == GameType.SPECTATOR || mode == GameType.CREATIVE;
    }
}
