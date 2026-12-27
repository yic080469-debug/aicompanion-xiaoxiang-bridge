package com.aicompanion.xiaoxiang.roster;

import com.aicompanion.persona.AiGirlPersona;
import com.aicompanion.xiaoxiang.AiCompanionXiaoxiangMod;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Persists per-slot custom display name, 3D persona, combat stance, primary-slot sleep state,
 * and permanent character identity slot binding in <world>/aicompanion/xiaoxiang_roster.json
 * without modifying aicompanion's config schema.
 */
public final class CompanionRosterStore {
    public static final String LOCAL_BYPASS_MODEL_MARKER = "__xx_local_bypass__";
    private static final String SQUAD_META_KEY = "__squad__";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type MAP_TYPE = new TypeToken<Map<String, SlotOverride>>() {}.getType();

    private static final Map<String, SlotOverride> OVERRIDES = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> BYPASS_IDENTITY_REMAP = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static volatile Path activeFile;

    public static final class SlotOverride {
        public String customName = "";
        public String personaId = "";
        public String combatStance = "";
        public boolean sleeping = false;
        public String identitySlotId = "";
        public boolean apiDisabled = false;
        public String zhenyuanStyle = "";
        public boolean autoSediment = false;
        public String squadLeaderSlotId = "";
        public Boolean squadAutoDispatch = null;

        public SlotOverride() {
        }

        public SlotOverride(String customName, String personaId) {
            this(customName, personaId, "", false, "", false, "", false);
        }

        public SlotOverride(String customName, String personaId, String combatStance) {
            this(customName, personaId, combatStance, false, "", false, "", false);
        }

        public SlotOverride(
                String customName,
                String personaId,
                String combatStance,
                boolean sleeping,
                String identitySlotId) {
            this(customName, personaId, combatStance, sleeping, identitySlotId, false, "", false);
        }

        public SlotOverride(
                String customName,
                String personaId,
                String combatStance,
                boolean sleeping,
                String identitySlotId,
                boolean apiDisabled) {
            this(customName, personaId, combatStance, sleeping, identitySlotId, apiDisabled, "", false);
        }

        public SlotOverride(
                String customName,
                String personaId,
                String combatStance,
                boolean sleeping,
                String identitySlotId,
                boolean apiDisabled,
                String zhenyuanStyle,
                boolean autoSediment) {
            this.customName = cleanName(customName);
            this.personaId = cleanPersona(personaId);
            this.combatStance = cleanStance(combatStance);
            this.sleeping = sleeping;
            this.identitySlotId = cleanSlotId(identitySlotId);
            this.apiDisabled = apiDisabled;
            this.zhenyuanStyle = cleanZhenyuanStyle(zhenyuanStyle);
            this.autoSediment = autoSediment;
        }

        public boolean isEmpty() {
            return (customName == null || customName.isEmpty())
                    && (personaId == null || personaId.isEmpty())
                    && (combatStance == null || combatStance.isEmpty())
                    && !sleeping
                    && (identitySlotId == null || identitySlotId.isEmpty())
                    && !apiDisabled
                    && (zhenyuanStyle == null || zhenyuanStyle.isEmpty())
                    && !autoSediment
                    && (squadLeaderSlotId == null || squadLeaderSlotId.isEmpty())
                    && squadAutoDispatch == null;
        }
    }

    private CompanionRosterStore() {
    }

    @SubscribeEvent
    public static void onServerStarting(ServerStartingEvent event) {
        loadForServer(event.getServer());
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        OVERRIDES.clear();
        activeFile = null;
    }

    public static synchronized void loadForServer(MinecraftServer server) {
        OVERRIDES.clear();
        if (server == null) {
            activeFile = null;
            return;
        }
        Path file = server.getWorldPath(LevelResource.ROOT)
                .resolve("aicompanion")
                .resolve("xiaoxiang_roster.json");
        activeFile = file;
        if (!Files.exists(file)) {
            return;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            Map<String, SlotOverride> parsed = GSON.fromJson(json, MAP_TYPE);
            if (parsed != null) {
                for (Map.Entry<String, SlotOverride> e : parsed.entrySet()) {
                    if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null) {
                        continue;
                    }
                    SlotOverride loaded = new SlotOverride(
                            e.getValue().customName,
                            e.getValue().personaId,
                            e.getValue().combatStance,
                            e.getValue().sleeping,
                            e.getValue().identitySlotId,
                            e.getValue().apiDisabled,
                            e.getValue().zhenyuanStyle,
                            e.getValue().autoSediment);
                    loaded.squadLeaderSlotId = cleanSlotId(e.getValue().squadLeaderSlotId);
                    loaded.squadAutoDispatch = e.getValue().squadAutoDispatch;
                    OVERRIDES.put(e.getKey().strip(), loaded);
                }
            }
        } catch (IOException | RuntimeException ex) {
            AiCompanionXiaoxiangMod.LOGGER.warn("[AI Companion x Xiaoxiang] Failed to read xiaoxiang_roster.json", ex);
        }
    }

    public static synchronized void save() {
        Path file = activeFile;
        if (file == null) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            Map<String, SlotOverride> ordered = new LinkedHashMap<>(OVERRIDES);
            Files.writeString(file, GSON.toJson(ordered), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ex) {
            AiCompanionXiaoxiangMod.LOGGER.warn("[AI Companion x Xiaoxiang] Failed to save xiaoxiang_roster.json", ex);
        }
    }

    public static <T> T withoutIdentityRemap(Supplier<T> action) {
        Boolean prev = BYPASS_IDENTITY_REMAP.get();
        BYPASS_IDENTITY_REMAP.set(Boolean.TRUE);
        try {
            return action.get();
        } finally {
            BYPASS_IDENTITY_REMAP.set(prev);
        }
    }

    public static boolean isPrimarySleeping() {
        SlotOverride ov = OVERRIDES.get("api-1");
        return ov != null && ov.sleeping;
    }

    public static synchronized void setPrimarySleeping(boolean sleeping) {
        SlotOverride existing = OVERRIDES.get("api-1");
        SlotOverride next = new SlotOverride(
                existing != null ? existing.customName : "",
                existing != null ? existing.personaId : "",
                existing != null ? existing.combatStance : "",
                sleeping,
                existing != null ? existing.identitySlotId : "",
                existing != null && existing.apiDisabled,
                existing != null ? existing.zhenyuanStyle : "",
                existing != null && existing.autoSediment);
        if (next.isEmpty()) {
            OVERRIDES.remove("api-1");
        } else {
            OVERRIDES.put("api-1", next);
        }
        save();
    }

    public static boolean isApiDisabled(String slotId) {
        if (slotId == null || slotId.isBlank()) {
            return false;
        }
        SlotOverride ov = OVERRIDES.get(slotId.strip());
        return ov != null && ov.apiDisabled;
    }

    public static synchronized void setApiDisabled(String slotId, boolean disabled) {
        if (slotId == null || slotId.isBlank()) {
            return;
        }
        String key = slotId.strip();
        SlotOverride existing = OVERRIDES.get(key);
        SlotOverride next = new SlotOverride(
                existing != null ? existing.customName : "",
                existing != null ? existing.personaId : "",
                existing != null ? existing.combatStance : "",
                existing != null && existing.sleeping,
                existing != null ? existing.identitySlotId : "",
                disabled,
                existing != null ? existing.zhenyuanStyle : "",
                existing != null && existing.autoSediment);
        if (next.isEmpty()) {
            OVERRIDES.remove(key);
        } else {
            OVERRIDES.put(key, next);
        }
        save();
    }

    public static String getZhenyuanStyle(String slotId) {
        if (slotId == null || slotId.isBlank()) {
            return "";
        }
        SlotOverride ov = OVERRIDES.get(slotId.strip());
        return ov == null || ov.zhenyuanStyle == null ? "" : ov.zhenyuanStyle;
    }

    public static synchronized void setZhenyuanStyle(String slotId, String styleId) {
        if (slotId == null || slotId.isBlank()) {
            return;
        }
        String key = slotId.strip();
        SlotOverride existing = OVERRIDES.get(key);
        SlotOverride next = new SlotOverride(
                existing != null ? existing.customName : "",
                existing != null ? existing.personaId : "",
                existing != null ? existing.combatStance : "",
                existing != null && existing.sleeping,
                existing != null ? existing.identitySlotId : "",
                existing != null && existing.apiDisabled,
                styleId,
                existing != null && existing.autoSediment);
        if (next.isEmpty()) {
            OVERRIDES.remove(key);
        } else {
            OVERRIDES.put(key, next);
        }
        save();
    }

    public static boolean isAutoSediment(String slotId) {
        if (slotId == null || slotId.isBlank()) {
            return false;
        }
        SlotOverride ov = OVERRIDES.get(slotId.strip());
        return ov != null && ov.autoSediment;
    }

    public static synchronized void setAutoSediment(String slotId, boolean enabled) {
        if (slotId == null || slotId.isBlank()) {
            return;
        }
        String key = slotId.strip();
        SlotOverride existing = OVERRIDES.get(key);
        SlotOverride next = new SlotOverride(
                existing != null ? existing.customName : "",
                existing != null ? existing.personaId : "",
                existing != null ? existing.combatStance : "",
                existing != null && existing.sleeping,
                existing != null ? existing.identitySlotId : "",
                existing != null && existing.apiDisabled,
                existing != null ? existing.zhenyuanStyle : "",
                enabled);
        if (next.isEmpty()) {
            OVERRIDES.remove(key);
        } else {
            OVERRIDES.put(key, next);
        }
        save();
    }

    public static String resolveIdentitySlotId(String slotId) {
        if (slotId == null || slotId.isBlank() || Boolean.TRUE.equals(BYPASS_IDENTITY_REMAP.get())) {
            return slotId;
        }
        SlotOverride ov = OVERRIDES.get(slotId.strip());
        if (ov != null && ov.identitySlotId != null && !ov.identitySlotId.isBlank()) {
            return ov.identitySlotId;
        }
        return slotId;
    }

    public static boolean isSquadAutoDispatch() {
        SlotOverride meta = OVERRIDES.get(SQUAD_META_KEY);
        return meta == null || meta.squadAutoDispatch == null || meta.squadAutoDispatch;
    }

    public static synchronized void setSquadAutoDispatch(boolean enabled) {
        SlotOverride existing = OVERRIDES.get(SQUAD_META_KEY);
        SlotOverride meta = new SlotOverride();
        meta.squadLeaderSlotId = existing != null ? cleanSlotId(existing.squadLeaderSlotId) : "";
        meta.squadAutoDispatch = enabled;
        OVERRIDES.put(SQUAD_META_KEY, meta);
        save();
    }

    public static String getPinnedSquadLeaderSlot() {
        SlotOverride meta = OVERRIDES.get(SQUAD_META_KEY);
        return meta == null || meta.squadLeaderSlotId == null ? "" : meta.squadLeaderSlotId;
    }

    public static synchronized void setPinnedSquadLeaderSlot(String slotId) {
        SlotOverride existing = OVERRIDES.get(SQUAD_META_KEY);
        SlotOverride meta = new SlotOverride();
        meta.squadLeaderSlotId = cleanSlotId(slotId);
        meta.squadAutoDispatch = existing != null ? existing.squadAutoDispatch : null;
        if (meta.isEmpty()) {
            OVERRIDES.remove(SQUAD_META_KEY);
        } else {
            OVERRIDES.put(SQUAD_META_KEY, meta);
        }
        save();
    }

    public static boolean isIdentitySlotInUse(String candidateIdentityId) {
        if (candidateIdentityId == null || candidateIdentityId.isBlank()) {
            return false;
        }
        String target = candidateIdentityId.strip();
        for (Map.Entry<String, SlotOverride> e : OVERRIDES.entrySet()) {
            if (SQUAD_META_KEY.equals(e.getKey())) {
                continue;
            }
            SlotOverride ov = e.getValue();
            String bound = (ov != null && ov.identitySlotId != null && !ov.identitySlotId.isBlank())
                    ? ov.identitySlotId
                    : e.getKey();
            if (target.equals(bound)) {
                return true;
            }
        }
        return false;
    }

    public static String getCustomName(String slotId) {
        if (slotId == null || slotId.isBlank()) {
            return "";
        }
        SlotOverride ov = OVERRIDES.get(slotId.strip());
        return ov == null || ov.customName == null ? "" : ov.customName;
    }

    public static AiGirlPersona getPersonaOverride(String slotId) {
        if (slotId == null || slotId.isBlank()) {
            return null;
        }
        SlotOverride ov = OVERRIDES.get(slotId.strip());
        if (ov == null || ov.personaId == null || ov.personaId.isBlank()) {
            return null;
        }
        AiGirlPersona p = AiGirlPersona.byId(ov.personaId);
        return p.isCore3d() && p.id().equalsIgnoreCase(ov.personaId) ? p : null;
    }

    public static String getCombatStance(String slotId) {
        if (slotId == null || slotId.isBlank()) {
            return "";
        }
        SlotOverride ov = OVERRIDES.get(slotId.strip());
        return ov == null || ov.combatStance == null ? "" : ov.combatStance;
    }

    public static synchronized void setCombatStance(String slotId, String stanceId) {
        if (slotId == null || slotId.isBlank()) {
            return;
        }
        String key = slotId.strip();
        SlotOverride existing = OVERRIDES.get(key);
        SlotOverride next = new SlotOverride(
                existing != null ? existing.customName : "",
                existing != null ? existing.personaId : "",
                stanceId,
                existing != null && existing.sleeping,
                existing != null ? existing.identitySlotId : "",
                existing != null && existing.apiDisabled,
                existing != null ? existing.zhenyuanStyle : "",
                existing != null && existing.autoSediment);
        if (next.isEmpty()) {
            OVERRIDES.remove(key);
        } else {
            OVERRIDES.put(key, next);
        }
        save();
    }

    public static synchronized void setOverride(String slotId, String customName, String personaId) {
        if (slotId == null || slotId.isBlank()) {
            return;
        }
        String key = slotId.strip();
        SlotOverride existing = OVERRIDES.get(key);
        SlotOverride next = new SlotOverride(
                customName,
                personaId,
                existing != null ? existing.combatStance : "",
                existing != null && existing.sleeping,
                existing != null ? existing.identitySlotId : "",
                existing != null && existing.apiDisabled,
                existing != null ? existing.zhenyuanStyle : "",
                existing != null && existing.autoSediment);
        if (next.isEmpty()) {
            OVERRIDES.remove(key);
        } else {
            OVERRIDES.put(key, next);
        }
        save();
    }

    public static synchronized void setOverrideWithIdentity(
            String slotId, String customName, String personaId, String identitySlotId) {
        setOverrideWithIdentity(slotId, customName, personaId, identitySlotId, false);
    }

    public static synchronized void setOverrideWithIdentity(
            String slotId, String customName, String personaId, String identitySlotId, boolean apiDisabled) {
        if (slotId == null || slotId.isBlank()) {
            return;
        }
        String key = slotId.strip();
        SlotOverride existing = OVERRIDES.get(key);
        String cleanedIdentity = cleanSlotId(identitySlotId);
        SlotOverride next = new SlotOverride(
                customName,
                personaId,
                existing != null ? existing.combatStance : "",
                existing != null && existing.sleeping,
                cleanedIdentity,
                apiDisabled,
                existing != null ? existing.zhenyuanStyle : "",
                existing != null && existing.autoSediment);
        if (next.isEmpty()) {
            OVERRIDES.remove(key);
        } else {
            OVERRIDES.put(key, next);
        }
        save();
    }

    public static synchronized void removeOverride(String slotId) {
        if (slotId == null || slotId.isBlank()) {
            return;
        }
        if (OVERRIDES.remove(slotId.strip()) != null) {
            save();
        }
    }

    public static synchronized void moveOverride(String fromSlotId, String toSlotId) {
        moveOverrideForPromotion(fromSlotId, toSlotId, false);
    }

    public static synchronized void moveOverrideForPromotion(
            String fromSlotId, String toSlotId, boolean sleeping) {
        if (fromSlotId == null || toSlotId == null || fromSlotId.isBlank() || toSlotId.isBlank()) {
            return;
        }
        String src = fromSlotId.strip();
        String dst = toSlotId.strip();
        if (src.equals(dst)) {
            return;
        }
        SlotOverride ov = OVERRIDES.remove(src);
        String boundIdentity = (ov != null && ov.identitySlotId != null && !ov.identitySlotId.isBlank())
                ? ov.identitySlotId
                : src;
        SlotOverride promoted = new SlotOverride(
                ov != null ? ov.customName : "",
                ov != null ? ov.personaId : "",
                ov != null ? ov.combatStance : "",
                sleeping,
                boundIdentity,
                ov != null && ov.apiDisabled,
                ov != null ? ov.zhenyuanStyle : "",
                ov != null && ov.autoSediment);
        OVERRIDES.put(dst, promoted);
        save();
    }

    private static String cleanName(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.replace('\r', ' ').replace('\n', ' ').strip();
        return s.length() > 32 ? s.substring(0, 32) : s;
    }

    private static String cleanPersona(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        AiGirlPersona p = AiGirlPersona.byId(raw.strip());
        return p.isCore3d() && p.id().equalsIgnoreCase(raw.strip()) ? p.id() : "";
    }

    private static String cleanStance(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String s = raw.strip().toUpperCase(java.util.Locale.ROOT);
        return ("DEFENSIVE".equals(s) || "BALANCED".equals(s) || "AGGRESSIVE".equals(s)) ? s : "";
    }

    private static String cleanSlotId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String s = raw.replace('\r', ' ').replace('\n', ' ').strip();
        return s.length() > 64 ? s.substring(0, 64) : s;
    }

    private static String cleanZhenyuanStyle(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String s = raw.strip().toUpperCase(java.util.Locale.ROOT);
        return ("SMART".equals(s) || "BALANCED".equals(s) || "TANK".equals(s)
                || "SWORD".equals(s) || "SPELL".equals(s) || "MANUAL".equals(s)) ? s : "";
    }
}
