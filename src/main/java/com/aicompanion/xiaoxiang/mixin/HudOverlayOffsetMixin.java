package com.aicompanion.xiaoxiang.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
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
        // Place cleanly on the right side directly below Xaero's Minimap & coordinates.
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

    @Inject(method = "renderBottomPrompt", at = @At("HEAD"))
    private static void xx$pushBottomPromptOffset(
            GuiGraphics graphics,
            Minecraft mc,
            int width,
            int height,
            @Coerce Object state,
            CallbackInfo ci) {
        graphics.pose().pushPose();
        // Lift above custom cultivation health/armor/XP bars and the action bar ("气运指引").
        graphics.pose().translate(0.0f, -28.0f, 0.0f);
    }

    @Inject(method = "renderBottomPrompt", at = @At("RETURN"))
    private static void xx$popBottomPromptOffset(
            GuiGraphics graphics,
            Minecraft mc,
            int width,
            int height,
            @Coerce Object state,
            CallbackInfo ci) {
        graphics.pose().popPose();
    }

    @Inject(method = "renderVoiceHud", at = @At("HEAD"))
    private static void xx$pushVoiceHudOffset(
            GuiGraphics graphics,
            Font font,
            int width,
            int height,
            @Coerce Object state,
            CallbackInfo ci) {
        graphics.pose().pushPose();
        // Keep voice HUD cleanly above the lifted bottom prompt pill.
        graphics.pose().translate(0.0f, -26.0f, 0.0f);
    }

    @Inject(method = "renderVoiceHud", at = @At("RETURN"))
    private static void xx$popVoiceHudOffset(
            GuiGraphics graphics,
            Font font,
            int width,
            int height,
            @Coerce Object state,
            CallbackInfo ci) {
        graphics.pose().popPose();
    }
}
