package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.client.RadialInteractionScreen;
import com.aicompanion.xiaoxiang.client.CompanionRosterScreen;
import com.aicompanion.xiaoxiang.network.C2SRosterActionPacket;
import com.aicompanion.xiaoxiang.network.XiaoxiangNetwork;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds one-click "修仙面板" and "查看装备" shortcuts symmetrically beside the top button
 * of AI Companion's right-click {@link RadialInteractionScreen}.
 */
@Mixin(RadialInteractionScreen.class)
public abstract class RadialInteractionScreenMixin extends Screen {
    @Shadow(remap = false)
    @Final
    private int companionEntityId;

    protected RadialInteractionScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init()V", at = @At("TAIL"))
    private void xx$addCultivationRadialShortcuts(CallbackInfo ci) {
        int cx = this.width / 2;
        int cy = this.height / 2 - 22;
        int btnW = 78;
        int btnH = 20;
        int topY = Math.max(8, cy - 50);

        int leftX = Math.max(6, cx - 124);
        int rightX = Math.min(this.width - btnW - 6, cx + 46);

        this.addRenderableWidget(Button.builder(
                        Component.literal("✦ 修仙面板").withStyle(ChatFormatting.GOLD),
                        btn -> {
                            if (this.minecraft != null) {
                                this.minecraft.setScreen(
                                        CompanionRosterScreen.openCultivation(null, this.companionEntityId));
                            }
                        })
                .bounds(leftX, topY, btnW, btnH)
                .build());

        this.addRenderableWidget(Button.builder(
                        Component.literal("✦ 查看装备").withStyle(ChatFormatting.LIGHT_PURPLE),
                        btn -> {
                            if (this.minecraft != null && this.minecraft.getConnection() != null) {
                                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.quickOrder(
                                        "", this.companionEntityId, "OPEN_EQUIPMENT"));
                                this.minecraft.setScreen(null);
                            }
                        })
                .bounds(rightX, topY, btnW, btnH)
                .build());
    }
}
