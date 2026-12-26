package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.config.LlmApiProfile;
import com.aicompanion.xiaoxiang.roster.CompanionRosterStore;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Allows any companion slot toggled to pure-local cultivation mode (API OFF) to remain
 * a full AiPlayerEntity cultivator even without cloud API credentials, while letting
 * startTurn's temporary single-slot config cleanly bypass HTTP LLM calls.
 */
@Mixin(value = LlmApiProfile.class, remap = false)
public abstract class LlmApiProfileMixin {
    @Shadow
    public String id;

    @Shadow
    public boolean enabled;

    @Shadow
    public String model;

    @Inject(method = "isUsable", at = @At("HEAD"), cancellable = true)
    private void xx$supportLocalOnlyCultivatorMode(CallbackInfoReturnable<Boolean> cir) {
        if (CompanionRosterStore.LOCAL_BYPASS_MODEL_MARKER.equals(this.model)) {
            cir.setReturnValue(false);
            return;
        }
        if (this.enabled
                && this.id != null
                && !this.id.isBlank()
                && CompanionRosterStore.isApiDisabled(this.id)) {
            cir.setReturnValue(true);
        }
    }
}
