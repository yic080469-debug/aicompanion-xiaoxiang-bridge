package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.entity.AiPlayerEntity;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.event.SoulStateHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Prevents AI companions (AiPlayerEntity) from entering Xiaoxiang's difu/soul death loop.
 * AI companions cannot walk Naihe Bridge or click reincarnation UI, so allowing vanilla
 * AiPlayerEntity death lets AiCompanionManager respawn them cleanly beside their owner.
 */
@Mixin(value = SoulStateHandler.class, remap = false)
public abstract class SoulStateGuardMixin {
    @Inject(method = "onLivingDeath", at = @At("HEAD"), cancellable = true)
    private static void xx$skipAiSoulDeath(LivingDeathEvent event, CallbackInfo ci) {
        if (event != null && event.getEntity() instanceof AiPlayerEntity) {
            ci.cancel();
        }
    }

    @Inject(
            method = "enterSoulState(Lnet/minecraft/server/level/ServerPlayer;Lcom/xiaoxiang/cultivation/cultivation/CultivationData;ZZ)V",
            at = @At("HEAD"),
            cancellable = true)
    private static void xx$blockAiEnterSoulState(
            ServerPlayer player, CultivationData data, boolean showDeathSequence, boolean notifyDeath, CallbackInfo ci) {
        if (player instanceof AiPlayerEntity) {
            ci.cancel();
        }
    }

    @Inject(method = "sendToDifuAt", at = @At("HEAD"), cancellable = true)
    private static void xx$blockAiSendToDifu(
            ServerPlayer player, BlockPos arrival, CallbackInfoReturnable<Boolean> cir) {
        if (player instanceof AiPlayerEntity) {
            cir.setReturnValue(false);
        }
    }
}
