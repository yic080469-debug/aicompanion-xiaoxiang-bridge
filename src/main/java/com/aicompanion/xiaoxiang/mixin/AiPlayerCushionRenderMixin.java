package com.aicompanion.xiaoxiang.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.xiaoxiang.cultivation.entity.SeatEntity;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lifts AI companion 3D models cleanly onto the surface of Xiaoxiang Cultivation's
 * {@link SeatEntity} cushion instead of sinking half-way into the cushion block.
 */
@Mixin(targets = "com.aicompanion.client.AiPlayerRendererHook$AiPlayerEntityRenderer", remap = false)
public abstract class AiPlayerCushionRenderMixin {
    @Unique
    private boolean xx$pushedSeatLift;

    @Inject(method = "renderAgent", at = @At("HEAD"))
    private void xx$liftCushionSittingPose(
            AbstractClientPlayer player,
            @Coerce Object visual,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int packedLight,
            CallbackInfo ci) {
        this.xx$pushedSeatLift = false;
        if (player != null && poseStack != null && player.getVehicle() instanceof SeatEntity) {
            poseStack.pushPose();
            poseStack.translate(0.0D, 0.36D, 0.0D);
            this.xx$pushedSeatLift = true;
        }
    }

    @Inject(method = "renderAgent", at = @At("RETURN"))
    private void xx$popCushionSittingPose(
            AbstractClientPlayer player,
            @Coerce Object visual,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int packedLight,
            CallbackInfo ci) {
        if (this.xx$pushedSeatLift && poseStack != null) {
            poseStack.popPose();
            this.xx$pushedSeatLift = false;
        }
    }
}
