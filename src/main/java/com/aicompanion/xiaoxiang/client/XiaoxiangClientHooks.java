package com.aicompanion.xiaoxiang.client;

import com.aicompanion.xiaoxiang.inventory.XiaoxiangMenus;
import com.aicompanion.xiaoxiang.network.S2CRosterSnapshotPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

/**
 * Client-only UI hooks:
 * - Registers CompanionEquipmentScreen for XiaoxiangMenus.COMPANION_EQUIPMENT
 * - Adds a "伙伴人员管理" button on the Esc PauseScreen right below "伙伴设置"
 * - Receives S2CRosterSnapshotPacket to open or refresh CompanionRosterScreen
 */
public final class XiaoxiangClientHooks {
    private XiaoxiangClientHooks() {
    }

    public static void registerClientEvents(IEventBus modBus) {
        modBus.addListener(XiaoxiangClientHooks::onClientSetup);
        MinecraftForge.EVENT_BUS.addListener(XiaoxiangClientHooks::onScreenInit);
    }

    private static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> MenuScreens.register(
                XiaoxiangMenus.COMPANION_EQUIPMENT.get(),
                CompanionEquipmentScreen::new));
    }

    private static void onScreenInit(ScreenEvent.Init.Post event) {
        Minecraft mc = Minecraft.getInstance();
        Screen screen = event.getScreen();
        if (!(screen instanceof PauseScreen) || mc.player == null) {
            return;
        }
        Component label = Component.literal("伙伴人员管理");
        int width = Math.min(screen.width - 12, mc.font.width(label) + 16);
        int x = screen.width - width - 6;
        int y = 30;
        while (y + 20 <= screen.height) {
            ScreenRectangle bounds = new ScreenRectangle(x, y, width, 20);
            boolean overlaps = event.getListenersList().stream()
                    .anyMatch(widget -> widget.getRectangle().overlaps(bounds));
            if (!overlaps) {
                event.addListener(Button.builder(label, btn -> mc.setScreen(new CompanionRosterScreen(screen)))
                        .bounds(x, y, width, 20)
                        .build());
                return;
            }
            y += 2;
        }
    }

    public static void handleRosterSnapshot(S2CRosterSnapshotPacket pkt) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) {
            return;
        }
        if (mc.screen instanceof CompanionRosterScreen rosterScreen) {
            rosterScreen.applySnapshot(pkt);
        } else if (pkt.openScreen()) {
            mc.setScreen(new CompanionRosterScreen(mc.screen, pkt));
        }
    }
}
