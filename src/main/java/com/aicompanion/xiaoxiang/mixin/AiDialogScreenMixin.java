package com.aicompanion.xiaoxiang.mixin;

import com.aicompanion.client.AiDialogScreen;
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
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AiDialogScreen.class)
public abstract class AiDialogScreenMixin extends Screen {
    @Shadow(remap = false)
    @Final
    private int targetEntityId;

    @Shadow(remap = false)
    private int left;

    @Shadow(remap = false)
    private int right;

    @Shadow(remap = false)
    private int top;

    @Shadow(remap = false)
    private int chatTop;

    @Shadow(remap = false)
    private int chatBottom;

    protected AiDialogScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init()V", at = @At("TAIL"))
    private void xx$addRosterAndTeleportToolbar(CallbackInfo ci) {
        int barY = this.top + 55;
        if (this.chatBottom - (barY + 24) < 36) {
            return;
        }
        this.chatTop = barY + 24;

        xx$toolbarButton(
                Component.literal("到我身边").withStyle(ChatFormatting.AQUA),
                barY, 0, 5,
                btn -> {
                    if (this.minecraft != null && this.minecraft.getConnection() != null) {
                        XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.teleportToMe("", this.targetEntityId));
                    }
                });

        xx$toolbarButton(
                Component.literal("查看装备").withStyle(ChatFormatting.LIGHT_PURPLE),
                barY, 1, 5,
                btn -> {
                    if (this.minecraft != null && this.minecraft.getConnection() != null) {
                        XiaoxiangNetwork.sendToServer(
                                C2SRosterActionPacket.quickOrder("", this.targetEntityId, "OPEN_EQUIPMENT"));
                    }
                });

        xx$toolbarButton(
                Component.literal("修仙面板").withStyle(ChatFormatting.GOLD),
                barY, 2, 5,
                btn -> {
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(CompanionRosterScreen.openCultivation(this, this.targetEntityId));
                    }
                });

        xx$toolbarButton(
                Component.literal("人员管理").withStyle(ChatFormatting.GREEN),
                barY, 3, 5,
                btn -> {
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(new CompanionRosterScreen(this));
                    }
                });

        xx$toolbarButton(
                Component.literal("打开背包"),
                barY, 4, 5,
                btn -> {
                    if (this.minecraft != null && this.minecraft.getConnection() != null) {
                        XiaoxiangNetwork.sendToServer(
                                C2SRosterActionPacket.quickOrder("", this.targetEntityId, "OPEN_BACKPACK"));
                    }
                });
    }

    @Unique
    private void xx$toolbarButton(Component label, int y, int col, int cols, Button.OnPress onPress) {
        int gap = 4;
        int usable = this.right - this.left - (cols - 1) * gap;
        int x = this.left + usable * col / cols + col * gap;
        int w = usable * (col + 1) / cols - usable * col / cols;
        this.addRenderableWidget(Button.builder(label, onPress).bounds(x, y, w, 20).build());
    }
}
