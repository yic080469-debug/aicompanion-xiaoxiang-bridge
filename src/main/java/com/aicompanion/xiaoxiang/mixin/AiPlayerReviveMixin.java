package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.xiaoxiang.bridge.CultivationCompanionGuards;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangCombatTactics;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Fixes AI Companion's permanent-death bug and provides smooth cultivation-style lethal rescue:
 * 1. Root-cause fix on NBT load (readAdditionalSaveData):
 *    Vanilla PlayerList.placeNewPlayer reloads playerdata/<uuid>.dat verbatim; if the AI companion
 *    was previously saved while dead (Health=0.0, DeathTime>=20), every future spawn/relog/restart
 *    immediately dies again. Sanitizing Health & DeathTime right on load heals already-dead saves
 *    and guarantees every spawned AI companion enters the world alive.
 * 2. Root-cause fix on NBT save (addAdditionalSaveData):
 *    Never write Health<=0 or DeathTime>0 to playerdata/<uuid>.dat so disk saves are never poisoned.
 * 3. Cultivation lethal-rescue ("护道替身灵光") on die():
 *    Intercepts fatal blows before ServerPlayer.die / LivingDeathEvent / scheduleAiPlayerRespawn run,
 *    preventing item loss/duplication, spirit-root damage, difu loops, and client entity leaks,
 *    while safely recalling the companion beside her owner with brief recovery grace.
 */
@Mixin(AiPlayerEntity.class)
public abstract class AiPlayerReviveMixin {
    @Inject(method = "readAdditionalSaveData(Lnet/minecraft/nbt/CompoundTag;)V", at = @At("TAIL"))
    private void xx$sanitizeDeadNbtOnLoad(CompoundTag tag, CallbackInfo ci) {
        AiPlayerEntity self = (AiPlayerEntity) (Object) this;
        CultivationCompanionGuards.sanitizeRevivedAiPlayer(self, "playerdata-load");
    }

    @Inject(method = "addAdditionalSaveData(Lnet/minecraft/nbt/CompoundTag;)V", at = @At("TAIL"))
    private void xx$neverPersistDeadState(CompoundTag tag, CallbackInfo ci) {
        AiPlayerEntity self = (AiPlayerEntity) (Object) this;
        if (self.getHealth() <= 0.0F || self.deathTime > 0 || self.isDeadOrDying()) {
            float safeHp = Math.max(20.0F, self.getMaxHealth());
            tag.putFloat("Health", safeHp);
            tag.putShort("DeathTime", (short) 0);
            tag.putShort("HurtTime", (short) 0);
        }
    }

    @Inject(method = "die(Lnet/minecraft/world/damagesource/DamageSource;)V", at = @At("HEAD"), cancellable = true)
    private void xx$interceptFatalBlowWithGuardianRescue(DamageSource source, CallbackInfo ci) {
        AiPlayerEntity self = (AiPlayerEntity) (Object) this;
        if (!self.level().isClientSide() && CultivationCompanionGuards.handleLethalRescue(self, source)) {
            ci.cancel();
        }
    }

    @Inject(method = "hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z", at = @At("TAIL"))
    private void xx$handleTacticalHurtReaction(DamageSource source, float amount, CallbackInfoReturnable<Boolean> cir) {
        if (!Boolean.TRUE.equals(cir.getReturnValue())) {
            return;
        }
        AiPlayerEntity self = (AiPlayerEntity) (Object) this;
        if (!self.level().isClientSide() && self.isAlive()) {
            try {
                XiaoxiangCombatTactics.onCompanionHurt(self, source, amount);
            } catch (Throwable ignored) {
            }
        }
    }
}
