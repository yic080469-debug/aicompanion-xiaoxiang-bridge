package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.llm.AiDecision;
import com.aicompanion.llm.OfflineRuleBrain;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangLlmThrottle;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangRuleMatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = OfflineRuleBrain.class, remap = false)
public abstract class OfflineRuleBrainMixin {
    @Inject(
            method = "decide(Ljava/lang/String;Ljava/lang/String;Z)Lcom/aicompanion/llm/AiDecision;",
            at = @At("HEAD"),
            cancellable = true)
    private void xx$matchCultivationRule(
            String playerInput,
            String errorSummary,
            boolean zh,
            CallbackInfoReturnable<AiDecision> cir) {
        try {
            if (XiaoxiangLlmThrottle.isInternalAutonomousPrompt(playerInput)) {
                // Never let vanilla OfflineRuleBrain mis-match system prompt words (e.g. "回家") and abort cultivation!
                cir.setReturnValue(new AiDecision(
                        "",
                        AiActionCommand.of(AiActionCommand.ActionType.CHAT_ONLY),
                        true,
                        errorSummary));
                return;
            }
            AiDecision matched = XiaoxiangRuleMatcher.match(playerInput, errorSummary, zh);
            if (matched != null) {
                cir.setReturnValue(matched);
            }
        } catch (Throwable ignored) {
            // Fall through to vanilla rules
        }
    }
}
