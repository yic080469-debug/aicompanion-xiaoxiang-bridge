package com.aicompanion.xiaoxiang.network;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;

public record S2CRosterSnapshotPacket(
        boolean openScreen,
        boolean editable,
        boolean apiMode,
        boolean hasPrimaryApi,
        String primaryModelSummary,
        String feedbackMessage,
        List<RosterEntry> entries) {

    public record RosterEntry(
            String slotId,
            boolean isPrimary,
            boolean enabled,
            boolean usable,
            boolean spawned,
            boolean sameDimension,
            int entityId,
            String displayName,
            String customName,
            String personaId,
            String model,
            String systemPrompt,
            String dimensionId,
            int distanceMeters,
            float health,
            float maxHealth,
            String taskLabel,
            String realmSummary) {

        void encode(FriendlyByteBuf buf) {
            buf.writeUtf(safe(slotId), 64);
            buf.writeBoolean(isPrimary);
            buf.writeBoolean(enabled);
            buf.writeBoolean(usable);
            buf.writeBoolean(spawned);
            buf.writeBoolean(sameDimension);
            buf.writeVarInt(entityId);
            buf.writeUtf(safe(displayName), 64);
            buf.writeUtf(safe(customName), 64);
            buf.writeUtf(safe(personaId), 32);
            buf.writeUtf(safe(model), 128);
            buf.writeUtf(safe(systemPrompt), 1024);
            buf.writeUtf(safe(dimensionId), 128);
            buf.writeVarInt(distanceMeters);
            buf.writeFloat(health);
            buf.writeFloat(maxHealth);
            buf.writeUtf(safe(taskLabel), 64);
            buf.writeUtf(safe(realmSummary), 64);
        }

        static RosterEntry decode(FriendlyByteBuf buf) {
            return new RosterEntry(
                    buf.readUtf(64),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readVarInt(),
                    buf.readUtf(64),
                    buf.readUtf(64),
                    buf.readUtf(32),
                    buf.readUtf(128),
                    buf.readUtf(1024),
                    buf.readUtf(128),
                    buf.readVarInt(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readUtf(64),
                    buf.readUtf(64));
        }
    }

    public static void encode(S2CRosterSnapshotPacket pkt, FriendlyByteBuf buf) {
        buf.writeBoolean(pkt.openScreen);
        buf.writeBoolean(pkt.editable);
        buf.writeBoolean(pkt.apiMode);
        buf.writeBoolean(pkt.hasPrimaryApi);
        buf.writeUtf(safe(pkt.primaryModelSummary), 160);
        buf.writeUtf(safe(pkt.feedbackMessage), 256);
        int count = Math.min(24, pkt.entries == null ? 0 : pkt.entries.size());
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            pkt.entries.get(i).encode(buf);
        }
    }

    public static S2CRosterSnapshotPacket decode(FriendlyByteBuf buf) {
        boolean openScreen = buf.readBoolean();
        boolean editable = buf.readBoolean();
        boolean apiMode = buf.readBoolean();
        boolean hasPrimaryApi = buf.readBoolean();
        String primaryModelSummary = buf.readUtf(160);
        String feedbackMessage = buf.readUtf(256);
        int count = Math.min(24, Math.max(0, buf.readVarInt()));
        List<RosterEntry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            entries.add(RosterEntry.decode(buf));
        }
        return new S2CRosterSnapshotPacket(
                openScreen, editable, apiMode, hasPrimaryApi, primaryModelSummary, feedbackMessage, entries);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
