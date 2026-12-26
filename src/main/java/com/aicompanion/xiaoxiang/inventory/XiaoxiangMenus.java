package com.aicompanion.xiaoxiang.inventory;

import com.aicompanion.xiaoxiang.AiCompanionXiaoxiangMod;
import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class XiaoxiangMenus {
    public static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(ForgeRegistries.MENU_TYPES, AiCompanionXiaoxiangMod.MOD_ID);

    public static final RegistryObject<MenuType<CompanionEquipmentMenu>> COMPANION_EQUIPMENT =
            MENUS.register("companion_equipment", () -> IForgeMenuType.create(CompanionEquipmentMenu::fromNetwork));

    private XiaoxiangMenus() {
    }

    public static void register(IEventBus modBus) {
        MENUS.register(modBus);
    }
}
