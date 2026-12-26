package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.entity.AiPlayerEntity;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import team.creative.playerrevive.server.ReviveEventServer;

@Mixin(value = ReviveEventServer.class, remap = false)
public abstract class PlayerReviveGuardMixin {
    @Inject(method = "isReviveActive", at = @At("HEAD"), cancellable = true)
    private static void xx$skipAiPlayerRevive(Entity player, CallbackInfoReturnable<Boolean> cir) {
        if (player instanceof AiPlayerEntity) {
            cir.setReturnValue(false);
        }
    }
}
