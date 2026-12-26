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
        int height = mc != null && mc.getWindow() != null ? mc.getWindow().getGuiScaledHeight() : 240;
        if (width / 2 - 96 >= 176) {
            float dx = 8.0f - (width - 168.0f - 8.0f);
            float dy = Math.max(120.0f, height - 86.0f) - 8.0f;
            graphics.pose().translate(dx, dy, 0.0f);
        } else {
            graphics.pose().translate(0.0f, 134.0f, 0.0f);
        }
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
