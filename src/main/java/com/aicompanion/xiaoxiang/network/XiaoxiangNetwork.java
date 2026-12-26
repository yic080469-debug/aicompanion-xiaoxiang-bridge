package com.aicompanion.xiaoxiang.network;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.xiaoxiang.AiCompanionXiaoxiangMod;
import com.aicompanion.xiaoxiang.client.XiaoxiangClientHooks;
import com.aicompanion.xiaoxiang.roster.CompanionRosterService;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

public final class XiaoxiangNetwork {
    private static final String PROTOCOL = "1";
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(AiCompanionXiaoxiangMod.MOD_ID, "main"),
            () -> PROTOCOL,
            PROTOCOL::equals,
            PROTOCOL::equals);

    private static boolean registered;

    private XiaoxiangNetwork() {
    }

    public static synchronized void register() {
        if (registered) {
            return;
        }
        registered = true;
        CHANNEL.messageBuilder(C2SRosterActionPacket.class, 0, NetworkDirection.PLAY_TO_SERVER)
                .encoder(C2SRosterActionPacket::encode)
                .decoder(C2SRosterActionPacket::decode)
                .consumerMainThread((pkt, ctx) -> {
                    ServerPlayer sender = ctx.get().getSender();
                    if (sender != null && !(sender instanceof AiPlayerEntity)) {
                        CompanionRosterService.handlePacket(sender, pkt);
                    }
                })
                .add();

        CHANNEL.messageBuilder(S2CRosterSnapshotPacket.class, 1, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(S2CRosterSnapshotPacket::encode)
                .decoder(S2CRosterSnapshotPacket::decode)
                .consumerMainThread((pkt, ctx) ->
                        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> XiaoxiangClientHooks.handleRosterSnapshot(pkt)))
                .add();
    }

    public static void sendToServer(Object packet) {
        CHANNEL.sendToServer(packet);
    }

    public static void sendToPlayer(ServerPlayer player, Object packet) {
        if (player == null || player instanceof AiPlayerEntity) {
            return;
        }
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }
}
