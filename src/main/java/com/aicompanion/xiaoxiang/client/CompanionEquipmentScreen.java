package com.aicompanion.xiaoxiang.client;

import com.aicompanion.xiaoxiang.inventory.CompanionEquipmentMenu;
import com.aicompanion.xiaoxiang.network.C2SRosterActionPacket;
import com.aicompanion.xiaoxiang.network.XiaoxiangNetwork;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import org.jetbrains.annotations.NotNull;

/**
 * Xianxia-themed interactive drag-and-drop screen for inspecting and replacing
 * an AI companion's vanilla armor/hands AND Xiaoxiang 14-slot treasures/accessories/natal/bag.
 */
public final class CompanionEquipmentScreen extends AbstractContainerScreen<CompanionEquipmentMenu> {
    private static final String[] VANILLA_HINTS = {"头", "胸", "腿", "脚", "主", "副"};
    private static final String[] VANILLA_TOOLTIPS = {
            "头盔槽（拖放或 Shift+点击 穿戴/替换）",
            "胸甲槽（拖放或 Shift+点击 穿戴/替换）",
            "护腿槽（拖放或 Shift+点击 穿戴/替换）",
            "靴子槽（拖放或 Shift+点击 穿戴/替换）",
            "主手武器/法宝槽（拖放或 Shift+点击 替换）",
            "副手盾牌/图腾/符箓槽（拖放或 Shift+点击 替换）"
    };

    public CompanionEquipmentScreen(CompanionEquipmentMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = CompanionEquipmentMenu.IMAGE_WIDTH;
        this.imageHeight = CompanionEquipmentMenu.IMAGE_HEIGHT;
        this.inventoryLabelY = 135;
    }

    @Override
    protected void init() {
        super.init();
        int panelX = this.leftPos + 180;
        int btnW = 66;
        int btnH = 18;

        this.addRenderableWidget(Button.builder(
                Component.literal("功法与修仙").withStyle(ChatFormatting.GOLD),
                b -> {
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(CompanionRosterScreen.openCultivation(null, this.menu.targetEntityId()));
                    }
                }).bounds(panelX, this.topPos + 54, btnW, btnH).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("打开背包").withStyle(ChatFormatting.AQUA),
                b -> XiaoxiangNetwork.sendToServer(
                        C2SRosterActionPacket.quickOrder(this.menu.slotId(), this.menu.targetEntityId(), "OPEN_BACKPACK")))
                .bounds(panelX, this.topPos + 76, btnW, btnH).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("自动穿最优").withStyle(ChatFormatting.GREEN),
                b -> XiaoxiangNetwork.sendToServer(
                        C2SRosterActionPacket.quickOrder(this.menu.slotId(), this.menu.targetEntityId(), "AUTO_EQUIP_BEST")))
                .bounds(panelX, this.topPos + 98, btnW, btnH).build());
    }

    @Override
    protected void renderBg(@NotNull GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        int x = this.leftPos;
        int y = this.topPos;

        // Outer frame & dark xianxia backdrop
        graphics.fill(x - 2, y - 2, x + this.imageWidth + 2, y + this.imageHeight + 2, 0xFF3A5270);
        graphics.fill(x, y, x + this.imageWidth, y + this.imageHeight, 0xEE121824);

        // Header bar
        graphics.fill(x, y, x + this.imageWidth, y + 18, 0xFF1A263A);
        graphics.fill(x, y + 18, x + this.imageWidth, y + 19, 0xFF496B96);

        // Left section backdrop (Vanilla armor + hands)
        graphics.fill(x + 8, y + 22, x + 58, y + 120, 0xBB172030);
        // Middle section backdrop (Xiaoxiang treasures, accessories, natal, bag)
        graphics.fill(x + 62, y + 22, x + 174, y + 120, 0xBB172030);
        // Right info & actions panel
        graphics.fill(x + 178, y + 22, x + 248, y + 120, 0xBB162234);
        // Divider above player inventory
        graphics.fill(x + 8, y + 128, x + this.imageWidth - 8, y + 129, 0xFF3A5270);

        // Draw every slot frame
        for (int i = 0; i < this.menu.slots.size(); i++) {
            Slot slot = this.menu.slots.get(i);
            int sx = x + slot.x;
            int sy = y + slot.y;

            if (i < CompanionEquipmentMenu.VANILLA_SLOT_COUNT) {
                drawSlotBox(graphics, sx, sy, 0xFF1D2838, 0xFF56789E);
                if (!slot.hasItem()) {
                    graphics.drawCenteredString(this.font, VANILLA_HINTS[i], sx + 8, sy + 4, 0xFF6B84A6);
                }
            } else if (i < CompanionEquipmentMenu.TOTAL_EQUIP_SLOTS) {
                int equipIdx = i - CompanionEquipmentMenu.VANILLA_SLOT_COUNT;
                boolean unlocked = this.menu.isCultivationSlotUnlocked(equipIdx);
                int border = !unlocked
                        ? 0xFF44343B
                        : (equipIdx == 12 ? 0xFFD9A640 : (equipIdx == 13 ? 0xFF46B8A2 : (equipIdx < 4 ? 0xFF5E96D8 : 0xFF7B6ED6)));
                int fill = unlocked ? 0xFF1A2233 : 0xFF151218;
                drawSlotBox(graphics, sx, sy, fill, border);
                if (!slot.hasItem()) {
                    if (!unlocked) {
                        graphics.drawCenteredString(this.font, "锁", sx + 8, sy + 4, 0xFF7A4A52);
                    } else if (equipIdx < 4) {
                        graphics.drawCenteredString(this.font, "宝", sx + 8, sy + 4, 0xFF5B82B0);
                    } else if (equipIdx < 12) {
                        graphics.drawCenteredString(this.font, "饰", sx + 8, sy + 4, 0xFF776EB8);
                    } else if (equipIdx == 12) {
                        graphics.drawCenteredString(this.font, "命", sx + 8, sy + 4, 0xFFC29B45);
                    } else {
                        graphics.drawCenteredString(this.font, "袋", sx + 8, sy + 4, 0xFF4BA896);
                    }
                }
            } else {
                drawSlotBox(graphics, sx, sy, 0xFF1C222D, 0xFF46566C);
            }
        }
    }

    private static void drawSlotBox(GuiGraphics g, int sx, int sy, int fill, int border) {
        g.fill(sx - 1, sy - 1, sx + 17, sy + 17, border);
        g.fill(sx, sy, sx + 16, sy + 16, fill);
    }

    @Override
    protected void renderLabels(@NotNull GuiGraphics graphics, int mouseX, int mouseY) {
        String header = "伙伴装备 · " + this.menu.companionName() + "（" + this.menu.realmSummary() + "）";
        graphics.drawString(this.font, trimTo(header, 178), 6, 5, 0xFFFFD966, false);

        graphics.drawString(this.font, "护甲/手部", 11, 24, 0xFF9EC2E6, false);
        graphics.drawString(this.font, "法宝 (4格)", 66, 24, 0xFF88CCFF, false);
        graphics.drawString(this.font, "本命", 150, 24, 0xFFFFD966, false);
        graphics.drawString(this.font, "饰品/玉佩/令牌 (8格)", 66, 61, 0xFFB8A6FF, false);
        graphics.drawString(this.font, "储物袋", 145, 61, 0xFF66E0C8, false);

        // Right info card
        String hpLine = "HP " + this.menu.syncedHealth() + "/" + this.menu.syncedMaxHealth();
        graphics.drawString(this.font, trimTo(hpLine, 66), 181, 25, 0xFF66FF99, false);
        String armLine = "护甲 " + this.menu.syncedArmor();
        graphics.drawString(this.font, trimTo(armLine, 66), 181, 35, 0xFFC8D8EA, false);
        String techLine = "功:" + this.menu.mainTechniqueName();
        graphics.drawString(this.font, trimTo(techLine, 66), 181, 44, 0xFFFFD966, false);

        // Bottom player inventory label + ambient Qi readout (placed safely away from top-right sort-mod icons)
        graphics.drawString(this.font, "我的背包（拖放/Shift+点击）", 8, 134, 0xFFB8C8DC, false);
        String qiStr = String.format(Locale.ROOT, "灵气 %.1f/s", this.menu.syncedQiPerSec());
        graphics.drawString(this.font, qiStr, this.imageWidth - this.font.width(qiStr) - 8, 134, 0xFF77DDFF, false);
    }

    @Override
    public void render(@NotNull GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        this.renderTooltip(graphics, mouseX, mouseY);

        // Show helpful Chinese tooltip when hovering an EMPTY equipment slot
        if (this.hoveredSlot != null && !this.hoveredSlot.hasItem()) {
            int idx = this.hoveredSlot.index;
            if (idx >= 0 && idx < CompanionEquipmentMenu.VANILLA_SLOT_COUNT) {
                graphics.renderTooltip(this.font, Component.literal(VANILLA_TOOLTIPS[idx]), mouseX, mouseY);
            } else if (idx >= CompanionEquipmentMenu.VANILLA_SLOT_COUNT && idx < CompanionEquipmentMenu.TOTAL_EQUIP_SLOTS) {
                int eq = idx - CompanionEquipmentMenu.VANILLA_SLOT_COUNT;
                boolean unlocked = this.menu.isCultivationSlotUnlocked(eq);
                String tip;
                if (!this.menu.isCultivator()) {
                    tip = "离线灵侍形态无修仙法宝栏（接入 API 即可解锁修仙装备）";
                } else if (!unlocked) {
                    tip = (eq == 12 ? "本命法宝槽" : (eq >= 4 && eq < 12 ? "饰品槽 #" + (eq - 3) : "修仙装备槽"))
                            + "（当前境界未解锁或被体质锁定）";
                } else if (eq < 4) {
                    tip = "法宝槽 #" + (eq + 1) + "（可放飞剑/法宝/护盾/武器，拖放或 Shift+点击）";
                } else if (eq < 12) {
                    tip = "饰品槽 #" + (eq - 3) + "（可放玉佩/饰品/宗门令牌，拖放或 Shift+点击）";
                } else if (eq == 12) {
                    tip = "本命法宝槽（可放本命飞剑/法宝/饰品）";
                } else {
                    tip = "储物袋槽（可放修仙储物袋）";
                }
                graphics.renderTooltip(this.font, Component.literal(tip), mouseX, mouseY);
            }
        }
    }

    private String trimTo(String raw, int maxW) {
        if (raw == null) {
            return "";
        }
        if (this.font.width(raw) <= maxW) {
            return raw;
        }
        return this.font.plainSubstrByWidth(raw, Math.max(8, maxW - this.font.width("…"))) + "…";
    }
}
