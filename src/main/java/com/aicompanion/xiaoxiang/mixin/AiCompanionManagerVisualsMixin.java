package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.config.AiCompanionConfig;
import com.aicompanion.entity.AiCompanionEntity;
import com.aicompanion.entity.AiCompanionManager;
import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.persona.AiGirlPersona;
import com.aicompanion.xiaoxiang.roster.CompanionRosterStore;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = AiCompanionManager.class, remap = false)
public abstract class AiCompanionManagerVisualsMixin {
    @Inject(method = "refreshCompanionVisuals", at = @At("TAIL"))
    private void xx$applyCustomDisplayName(
            CompanionAgent companion,
            AiGirlPersona persona,
            String displayName,
            boolean playerAgent,
            String apiSlotId,
            AiCompanionConfig config,
            CallbackInfo ci) {
        if (companion == null || apiSlotId == null || apiSlotId.isBlank()) {
            return;
        }
        String customName = CompanionRosterStore.getCustomName(apiSlotId);
        if (customName.isBlank()) {
            return;
        }
        if (companion instanceof AiPlayerEntity ai) {
            ai.setDisplayName(customName);
        } else if (companion instanceof AiCompanionEntity entity) {
            entity.setCustomName(Component.literal(customName));
        }
    }
}
