package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.entity.AiSensoryCollector;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.ChatMessage;
import com.aicompanion.llm.SurvivalGoalPlanner;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangGoalPlanner;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangSensoryBridge;
import java.util.ArrayList;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = AiSensoryCollector.class, remap = false)
public abstract class AiSensoryCollectorMixin {
    @Unique
    private static final ThreadLocal<CompanionAgent> XX_CAPTURING_AGENT = new ThreadLocal<>();

    @Inject(
            method = "capture(Lcom/aicompanion/entity/CompanionAgent;Ljava/util/List;Z)Lcom/aicompanion/entity/AiSensoryCollector$Frame;",
            at = @At("HEAD"))
    private static void xx$beginCaptureAgent(
            CompanionAgent companion,
            List<ChatMessage> history,
            boolean includeModNamespaces,
            CallbackInfoReturnable<?> cir) {
        XX_CAPTURING_AGENT.set(companion);
    }

    @Inject(
            method = "capture(Lcom/aicompanion/entity/CompanionAgent;Ljava/util/List;Z)Lcom/aicompanion/entity/AiSensoryCollector$Frame;",
            at = @At("RETURN"))
    private static void xx$endCaptureAgent(
            CompanionAgent companion,
            List<ChatMessage> history,
            boolean includeModNamespaces,
            CallbackInfoReturnable<?> cir) {
        XX_CAPTURING_AGENT.remove();
    }

    @Redirect(
            method = "capture(Lcom/aicompanion/entity/CompanionAgent;Ljava/util/List;Z)Lcom/aicompanion/entity/AiSensoryCollector$Frame;",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/aicompanion/llm/SurvivalGoalPlanner;assess(Lcom/aicompanion/llm/SurvivalGoalPlanner$Snapshot;)Lcom/aicompanion/llm/SurvivalGoalPlanner$Assessment;"))
    private static SurvivalGoalPlanner.Assessment xx$assessCultivationGoal(
            SurvivalGoalPlanner.Snapshot snapshot) {
        try {
            CompanionAgent agent = XX_CAPTURING_AGENT.get();
            if (agent != null) {
                return XiaoxiangGoalPlanner.assessForCompanion(agent, snapshot);
            }
        } catch (Throwable ignored) {
        }
        return SurvivalGoalPlanner.assess(snapshot);
    }

    @Inject(method = "collectSpatialFeatures", at = @At("RETURN"), cancellable = true)
    private static void xx$appendCultivationSensory(
            CompanionAgent companion,
            boolean includeModNamespaces,
            boolean zh,
            CallbackInfoReturnable<List<String>> cir) {
        try {
            List<String> extra = XiaoxiangSensoryBridge.collectCultivationLines(companion, zh);
            if (extra.isEmpty()) {
                return;
            }
            List<String> base = cir.getReturnValue();
            ArrayList<String> merged = new ArrayList<>(base == null ? List.of() : base);
            merged.addAll(extra);
            cir.setReturnValue(List.copyOf(merged));
        } catch (Throwable ignored) {
            // Never disrupt base sensory collection
        }
    }
}
