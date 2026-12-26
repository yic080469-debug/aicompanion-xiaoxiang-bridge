package com.aicompanion.xiaoxiang.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "com.aicompanion.client.AiCompanionHudOverlay", remap = false)
public abstract class HudOverlayOffsetMixin {
    @Inject(method = "renderCompanionTrackerAndApiHud", at = @At("HEAD"))
    private static void xx$pushTrackerOffset(
            GuiGraphics graphics,
            Minecraft mc,
            int width,
            @Coerce Object state,
            CallbackInfo ci) {
        graphics.pose().pushPose();
        // Place cleanly on the right side directly below Xaero's Minimap & coordinates,
        // avoiding the top-left cultivation HUD, middle-left quest log, and bottom-left chat box.
        graphics.pose().translate(0.0f, 138.0f, 0.0f);
    }

    @Inject(method = "renderCompanionTrackerAndApiHud", at = @At("RETURN"))
    private static void xx$popTrackerOffset(
            GuiGraphics graphics,
            Minecraft mc,
            int width,
            @Coerce Object state,
            CallbackInfo ci) {
        graphics.pose().popPose();
    }
}
