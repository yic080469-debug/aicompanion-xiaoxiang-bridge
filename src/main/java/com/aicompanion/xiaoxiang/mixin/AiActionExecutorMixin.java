package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.entity.AiActionExecutor;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangActionHandler;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangCombatBridge;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = AiActionExecutor.class, remap = false)
public abstract class AiActionExecutorMixin {
    @Shadow
    private CompanionAgent companion;

    @Shadow
    private AiActionCommand action;

    @Shadow
    private int actionAge;

    @Shadow
    private LivingEntity enemy;

    @Shadow
    private void finish() {
        throw new AssertionError();
    }

    @Inject(method = "interactBlock", at = @At("HEAD"), cancellable = true)
    private void xx$handleCultivationInteract(ServerLevel level, ServerPlayer owner, CallbackInfo ci) {
        if (this.action == null || this.action.target() == null || !this.action.target().startsWith("xx:")) {
            return;
        }
        try {
            XiaoxiangActionHandler.tick(this.companion, this.action, this.actionAge, level, owner, this::finish);
        } catch (Throwable error) {
            XiaoxiangActionHandler.handleError(this.companion, error, this::finish);
        }
        ci.cancel();
    }

    @Inject(method = "stopWork", at = @At("HEAD"))
    private void xx$clearCultivationState(CallbackInfo ci) {
        try {
            XiaoxiangActionHandler.onStopWork(this.companion);
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "fight", at = @At("TAIL"))
    private void xx$weaveCultivationCombat(ServerLevel level, ServerPlayer owner, CallbackInfo ci) {
        if (this.enemy == null || !this.enemy.isAlive()) {
            return;
        }
        try {
            XiaoxiangCombatBridge.tickCombat(this.companion, level, owner, this.enemy);
        } catch (Throwable ignored) {
        }
    }
}
