package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.config.LlmApiProfile;
import com.aicompanion.persona.AiGirlPersona;
import com.aicompanion.persona.AiGirlPersonaResolver;
import com.aicompanion.xiaoxiang.roster.CompanionRosterStore;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = AiGirlPersonaResolver.class, remap = false)
public abstract class AiGirlPersonaResolverMixin {
    @Inject(method = "resolveProfile", at = @At("HEAD"), cancellable = true)
    private static void xx$applyCustomPersonaOverride(
            LlmApiProfile profile, CallbackInfoReturnable<AiGirlPersona> cir) {
        if (profile == null || profile.id == null || profile.id.isBlank()) {
            return;
        }
        AiGirlPersona override = CompanionRosterStore.getPersonaOverride(profile.id);
        if (override != null && override.isCore3d()) {
            cir.setReturnValue(override);
        }
    }
}
