package com.aicompanion.xiaoxiang.network;

import net.minecraft.network.FriendlyByteBuf;

public record C2SRosterActionPacket(
        Action action,
        String slotId,
        int targetEntityId,
        String personaId,
        String customName,
        String customPrompt,
        boolean reusePrimaryApi,
        String customBaseUrl,
        String customApiKey,
        String customModel,
        String orderCode) {

    public enum Action {
        REQUEST_ROSTER,
        TELEPORT_TO_ME,
        ADD_COMPANION,
        UPDATE_COMPANION,
        TOGGLE_ENABLED,
        TOGGLE_API,
        TOGGLE_SQUAD_AUTO,
        REMOVE_COMPANION,
        QUICK_ORDER,
        TOGGLE_TECHNIQUE,
        CULTIVATION_CMD
    }

    public static C2SRosterActionPacket requestRoster() {
        return new C2SRosterActionPacket(Action.REQUEST_ROSTER, "", -1, "", "", "", true, "", "", "", "");
    }

    public static C2SRosterActionPacket teleportToMe(String slotId, int targetEntityId) {
        return new C2SRosterActionPacket(Action.TELEPORT_TO_ME, safe(slotId), targetEntityId, "", "", "", true, "", "", "", "");
    }

    public static C2SRosterActionPacket addCompanion(
            String personaId,
            String customName,
            String customPrompt,
            boolean reusePrimaryApi,
            String customBaseUrl,
            String customApiKey,
            String customModel) {
        return new C2SRosterActionPacket(
                Action.ADD_COMPANION,
                "",
                -1,
                safe(personaId),
                safe(customName),
                safe(customPrompt),
                reusePrimaryApi,
                safe(customBaseUrl),
                safe(customApiKey),
                safe(customModel),
                "");
    }

    public static C2SRosterActionPacket updateCompanion(
            String slotId, String personaId, String customName, String customPrompt) {
        return new C2SRosterActionPacket(
                Action.UPDATE_COMPANION,
                safe(slotId),
                -1,
                safe(personaId),
                safe(customName),
                safe(customPrompt),
                true,
                "",
                "",
                "",
                "");
    }

    public static C2SRosterActionPacket toggleEnabled(String slotId) {
        return new C2SRosterActionPacket(Action.TOGGLE_ENABLED, safe(slotId), -1, "", "", "", true, "", "", "", "");
    }

    public static C2SRosterActionPacket toggleApi(String slotId) {
        return new C2SRosterActionPacket(Action.TOGGLE_API, safe(slotId), -1, "", "", "", true, "", "", "", "");
    }

    public static C2SRosterActionPacket toggleSquadAuto() {
        return new C2SRosterActionPacket(Action.TOGGLE_SQUAD_AUTO, "", -1, "", "", "", true, "", "", "", "");
    }

    public static C2SRosterActionPacket removeCompanion(String slotId) {
        return new C2SRosterActionPacket(Action.REMOVE_COMPANION, safe(slotId), -1, "", "", "", true, "", "", "", "");
    }

    public static C2SRosterActionPacket quickOrder(String slotId, int targetEntityId, String orderCode) {
        return new C2SRosterActionPacket(Action.QUICK_ORDER, safe(slotId), targetEntityId, "", "", "", true, "", "", "", safe(orderCode));
    }

    public static C2SRosterActionPacket toggleTechnique(String slotId, int targetEntityId, String techniqueId) {
        return new C2SRosterActionPacket(Action.TOGGLE_TECHNIQUE, safe(slotId), targetEntityId, "", "", "", true, "", "", "", safe(techniqueId));
    }

    public static C2SRosterActionPacket cultivationCmd(String slotId, int targetEntityId, String xxAction) {
        return new C2SRosterActionPacket(Action.CULTIVATION_CMD, safe(slotId), targetEntityId, "", "", "", true, "", "", "", safe(xxAction));
    }

    public static void encode(C2SRosterActionPacket pkt, FriendlyByteBuf buf) {
        buf.writeEnum(pkt.action);
        buf.writeUtf(safe(pkt.slotId), 64);
        buf.writeVarInt(pkt.targetEntityId);
        buf.writeUtf(safe(pkt.personaId), 32);
        buf.writeUtf(safe(pkt.customName), 64);
        buf.writeUtf(safe(pkt.customPrompt), 2048);
        buf.writeBoolean(pkt.reusePrimaryApi);
        buf.writeUtf(safe(pkt.customBaseUrl), 512);
        buf.writeUtf(safe(pkt.customApiKey), 512);
        buf.writeUtf(safe(pkt.customModel), 128);
        buf.writeUtf(safe(pkt.orderCode), 64);
    }

    public static C2SRosterActionPacket decode(FriendlyByteBuf buf) {
        return new C2SRosterActionPacket(
                buf.readEnum(Action.class),
                buf.readUtf(64),
                buf.readVarInt(),
                buf.readUtf(32),
                buf.readUtf(64),
                buf.readUtf(2048),
                buf.readBoolean(),
                buf.readUtf(512),
                buf.readUtf(512),
                buf.readUtf(128),
                buf.readUtf(64));
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
