package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.llm.AiActionCommand;
import com.xiaoxiang.cultivation.event.CushionMountHandler;
import java.util.Locale;
import net.minecraftforge.event.TickEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Allows AI companions who are explicitly meditating without a nearby CushionBlock
 * to retain their meditating state instead of having CushionMountHandler clear it every 10 ticks.
 * When a CushionBlock IS present, AI companions mount a real SeatEntity on the cushion directly.
 */
@Mixin(value = CushionMountHandler.class, remap = false)
public abstract class CushionMountGuardMixin {
    @Inject(method = "onPlayerTick", at = @At("HEAD"), cancellable = true)
    private static void xx$allowAiFallbackMeditation(TickEvent.PlayerTickEvent event, CallbackInfo ci) {
        if (event == null || !(event.player instanceof AiPlayerEntity aiPlayer)) {
            return;
        }
        AiActionCommand cmd = aiPlayer.action();
        if (cmd != null && cmd.type() == AiActionCommand.ActionType.INTERACT_BLOCK) {
            String target = cmd.target() == null ? "" : cmd.target().toLowerCase(Locale.ROOT).strip();
            if (target.startsWith("xx:meditate") && !target.contains("stop")) {
                ci.cancel();
            }
        }
    }
}
