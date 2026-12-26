package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.entity.AiPlayerEntity;
import com.xiaoxiang.cultivation.event.DifuDeathTransferQueue;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Prevents DifuDeathTransferQueue from enqueuing or preparing Naihe Bridge transfers
 * for simulated AiPlayerEntity companions.
 */
@Mixin(value = DifuDeathTransferQueue.class, remap = false)
public abstract class DifuTransferGuardMixin {
    @Inject(method = "enqueuePlayer", at = @At("HEAD"), cancellable = true)
    private static void xx$skipAiDifuQueue(ServerPlayer player, CallbackInfoReturnable<Boolean> cir) {
        if (player instanceof AiPlayerEntity) {
            cir.setReturnValue(false);
        }
    }
}
