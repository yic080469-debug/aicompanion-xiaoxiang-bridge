package com.aicompanion.xiaoxiang.network;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;

public record S2CRosterSnapshotPacket(
        boolean openScreen,
        boolean openCultivationDirectly,
        boolean editable,
        boolean apiMode,
        boolean hasPrimaryApi,
        String primaryModelSummary,
        String feedbackMessage,
        boolean squadAutoDispatch,
        String squadLeaderSlotId,
        List<RosterEntry> entries) {

    public record RosterEntry(
            String slotId,
            boolean isPrimary,
            boolean enabled,
            boolean apiEnabled,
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
            String realmSummary,
            long cultivationProgress,
            long maxCultivation,
            boolean canBreakthrough,
            float breakthroughChancePct,
            String breakthroughHint,
            boolean meditating,
            boolean onCushion,
            boolean inTribulation,
            int tribulationRemaining,
            float ambientQiPerSec,
            float qiEfficiencyMult,
            String dominantQiElement,
            String equipmentSummary,
            long currentQi,
            long maxQi,
            String spiritRoot,
            String alchemyRank,
            String refiningRank,
            String sectSummary,
            String combatStance,
            String zhenyuanStyle,
            boolean autoSediment,
            String zhenyuanSummary,
            boolean swordFlying,
            boolean canSwordFly,
            int techniqueCapacity,
            List<String> equippedTechniques,
            List<String> learnedTechniques,
            List<String> learnedSpells) {

        void encode(FriendlyByteBuf buf) {
            buf.writeUtf(safe(slotId), 64);
            buf.writeBoolean(isPrimary);
            buf.writeBoolean(enabled);
            buf.writeBoolean(apiEnabled);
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
            buf.writeVarLong(cultivationProgress);
            buf.writeVarLong(maxCultivation);
            buf.writeBoolean(canBreakthrough);
            buf.writeFloat(breakthroughChancePct);
            buf.writeUtf(safe(breakthroughHint), 128);
            buf.writeBoolean(meditating);
            buf.writeBoolean(onCushion);
            buf.writeBoolean(inTribulation);
            buf.writeVarInt(tribulationRemaining);
            buf.writeFloat(ambientQiPerSec);
            buf.writeFloat(qiEfficiencyMult);
            buf.writeUtf(safe(dominantQiElement), 32);
            buf.writeUtf(safe(equipmentSummary), 128);
            buf.writeVarLong(currentQi);
            buf.writeVarLong(maxQi);
            buf.writeUtf(safe(spiritRoot), 64);
            buf.writeUtf(safe(alchemyRank), 64);
            buf.writeUtf(safe(refiningRank), 64);
            buf.writeUtf(safe(sectSummary), 96);
            buf.writeUtf(safe(combatStance), 24);
            buf.writeUtf(safe(zhenyuanStyle), 24);
            buf.writeBoolean(autoSediment);
            buf.writeUtf(safe(zhenyuanSummary), 128);
            buf.writeBoolean(swordFlying);
            buf.writeBoolean(canSwordFly);
            buf.writeVarInt(techniqueCapacity);
            writeStringList(buf, equippedTechniques, 16, 128);
            writeStringList(buf, learnedTechniques, 64, 128);
            writeStringList(buf, learnedSpells, 64, 128);
        }

        static RosterEntry decode(FriendlyByteBuf buf) {
            return new RosterEntry(
                    buf.readUtf(64),
                    buf.readBoolean(),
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
                    buf.readUtf(64),
                    buf.readVarLong(),
                    buf.readVarLong(),
                    buf.readBoolean(),
                    buf.readFloat(),
                    buf.readUtf(128),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readVarInt(),
                    buf.readFloat(),
                    buf.readFloat(),
                    buf.readUtf(32),
                    buf.readUtf(128),
                    buf.readVarLong(),
                    buf.readVarLong(),
                    buf.readUtf(64),
                    buf.readUtf(64),
                    buf.readUtf(64),
                    buf.readUtf(96),
                    buf.readUtf(24),
                    buf.readUtf(24),
                    buf.readBoolean(),
                    buf.readUtf(128),
                    buf.readBoolean(),
                    buf.readBoolean(),
                    buf.readVarInt(),
                    readStringList(buf, 16, 128),
                    readStringList(buf, 64, 128),
                    readStringList(buf, 64, 128));
        }

        private static void writeStringList(FriendlyByteBuf buf, List<String> list, int maxCount, int maxLen) {
            int n = Math.min(maxCount, list == null ? 0 : list.size());
            buf.writeVarInt(n);
            for (int i = 0; i < n; i++) {
                buf.writeUtf(safe(list.get(i)), maxLen);
            }
        }

        private static List<String> readStringList(FriendlyByteBuf buf, int maxCount, int maxLen) {
            int n = Math.min(maxCount, Math.max(0, buf.readVarInt()));
            List<String> out = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                out.add(buf.readUtf(maxLen));
            }
            return out;
        }
    }

    public static void encode(S2CRosterSnapshotPacket pkt, FriendlyByteBuf buf) {
        buf.writeBoolean(pkt.openScreen);
        buf.writeBoolean(pkt.openCultivationDirectly);
        buf.writeBoolean(pkt.editable);
        buf.writeBoolean(pkt.apiMode);
        buf.writeBoolean(pkt.hasPrimaryApi);
        buf.writeUtf(safe(pkt.primaryModelSummary), 160);
        buf.writeUtf(safe(pkt.feedbackMessage), 256);
        buf.writeBoolean(pkt.squadAutoDispatch);
        buf.writeUtf(safe(pkt.squadLeaderSlotId), 64);
        int count = Math.min(24, pkt.entries == null ? 0 : pkt.entries.size());
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            pkt.entries.get(i).encode(buf);
        }
    }

    public static S2CRosterSnapshotPacket decode(FriendlyByteBuf buf) {
        boolean openScreen = buf.readBoolean();
        boolean openCultivationDirectly = buf.readBoolean();
        boolean editable = buf.readBoolean();
        boolean apiMode = buf.readBoolean();
        boolean hasPrimaryApi = buf.readBoolean();
        String primaryModelSummary = buf.readUtf(160);
        String feedbackMessage = buf.readUtf(256);
        boolean squadAutoDispatch = buf.readBoolean();
        String squadLeaderSlotId = buf.readUtf(64);
        int count = Math.min(24, Math.max(0, buf.readVarInt()));
        List<RosterEntry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            entries.add(RosterEntry.decode(buf));
        }
        return new S2CRosterSnapshotPacket(
                openScreen,
                openCultivationDirectly,
                editable,
                apiMode,
                hasPrimaryApi,
                primaryModelSummary,
                feedbackMessage,
                squadAutoDispatch,
                squadLeaderSlotId,
                entries);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
