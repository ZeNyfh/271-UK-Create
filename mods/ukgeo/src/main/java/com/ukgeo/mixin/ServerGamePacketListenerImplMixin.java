package com.ukgeo.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.ukgeo.worldgen.MovementCheckExemption;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Lets spectator and creative players fly faster than vanilla's movement speed check allows.
 *
 * <p>In {@code handleMovePlayer} the only {@code isSingleplayerOwner()} call is the one that skips
 * the "moved too quickly!" teleport-back; treating exempt players as the owner skips just that check.
 */
@Mixin(ServerGamePacketListenerImpl.class)
abstract class ServerGamePacketListenerImplMixin {
    @Shadow public ServerPlayer player;

    @ModifyExpressionValue(
        method = "handleMovePlayer",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;isSingleplayerOwner()Z"))
    private boolean ukgeo$skipSpeedCheckWhenFlyingFreely(boolean owner) {
        return owner || MovementCheckExemption.exempt(player.gameMode.getGameModeForPlayer());
    }
}
