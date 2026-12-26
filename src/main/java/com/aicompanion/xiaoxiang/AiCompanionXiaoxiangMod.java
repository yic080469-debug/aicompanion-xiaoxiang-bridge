package com.aicompanion.xiaoxiang;

import com.aicompanion.xiaoxiang.bridge.CultivationCompanionGuards;
import com.aicompanion.xiaoxiang.bridge.ProtectedBlockStore;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangAiCommands;
import com.aicompanion.xiaoxiang.client.XiaoxiangClientHooks;
import com.aicompanion.xiaoxiang.inventory.XiaoxiangMenus;
import com.aicompanion.xiaoxiang.network.XiaoxiangNetwork;
import com.aicompanion.xiaoxiang.roster.CompanionRosterStore;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

@Mod(AiCompanionXiaoxiangMod.MOD_ID)
public final class AiCompanionXiaoxiangMod {
    public static final String MOD_ID = "aicompanion_xiaoxiang";
    public static final Logger LOGGER = LogUtils.getLogger();

    public AiCompanionXiaoxiangMod() {
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        XiaoxiangMenus.register(modBus);
        XiaoxiangNetwork.register();
        MinecraftForge.EVENT_BUS.register(CompanionRosterStore.class);
        MinecraftForge.EVENT_BUS.register(ProtectedBlockStore.class);
        MinecraftForge.EVENT_BUS.register(CultivationCompanionGuards.class);
        MinecraftForge.EVENT_BUS.register(XiaoxiangAiCommands.class);
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> XiaoxiangClientHooks.registerClientEvents(modBus));
        LOGGER.info("[AI Companion x Xiaoxiang] Cultivation bridge & roster manager initialized.");
    }
}
