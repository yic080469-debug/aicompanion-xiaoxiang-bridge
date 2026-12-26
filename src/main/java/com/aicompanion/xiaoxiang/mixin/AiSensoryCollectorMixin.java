package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.entity.AiSensoryCollector;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangSensoryBridge;
import java.util.ArrayList;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = AiSensoryCollector.class, remap = false)
public abstract class AiSensoryCollectorMixin {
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
