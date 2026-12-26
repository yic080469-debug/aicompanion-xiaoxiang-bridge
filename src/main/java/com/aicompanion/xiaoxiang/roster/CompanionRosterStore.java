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
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Persists per-slot custom display name and 3D persona overrides in
 * <world>/aicompanion/xiaoxiang_roster.json without modifying aicompanion's config schema.
 */
public final class CompanionRosterStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type MAP_TYPE = new TypeToken<Map<String, SlotOverride>>() {}.getType();

    private static final Map<String, SlotOverride> OVERRIDES = new ConcurrentHashMap<>();
    private static volatile Path activeFile;

    public static final class SlotOverride {
        public String customName = "";
        public String personaId = "";
        public String combatStance = "";

        public SlotOverride() {
        }

        public SlotOverride(String customName, String personaId) {
            this(customName, personaId, "");
        }

        public SlotOverride(String customName, String personaId, String combatStance) {
            this.customName = cleanName(customName);
            this.personaId = cleanPersona(personaId);
            this.combatStance = cleanStance(combatStance);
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
                    OVERRIDES.put(e.getKey().strip(),
                            new SlotOverride(e.getValue().customName, e.getValue().personaId, e.getValue().combatStance));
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
        String name = existing != null ? existing.customName : "";
        String persona = existing != null ? existing.personaId : "";
        String stance = cleanStance(stanceId);
        if (name.isEmpty() && persona.isEmpty() && stance.isEmpty()) {
            OVERRIDES.remove(key);
        } else {
            OVERRIDES.put(key, new SlotOverride(name, persona, stance));
        }
        save();
    }

    public static synchronized void setOverride(String slotId, String customName, String personaId) {
        if (slotId == null || slotId.isBlank()) {
            return;
        }
        String key = slotId.strip();
        SlotOverride existing = OVERRIDES.get(key);
        String stance = existing != null ? existing.combatStance : "";
        String name = cleanName(customName);
        String persona = cleanPersona(personaId);
        if (name.isEmpty() && persona.isEmpty() && stance.isEmpty()) {
            OVERRIDES.remove(key);
        } else {
            OVERRIDES.put(key, new SlotOverride(name, persona, stance));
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
        if (fromSlotId == null || toSlotId == null || fromSlotId.equals(toSlotId)) {
            return;
        }
        SlotOverride ov = OVERRIDES.remove(fromSlotId.strip());
        if (ov != null) {
            OVERRIDES.put(toSlotId.strip(), ov);
        } else {
            OVERRIDES.remove(toSlotId.strip());
        }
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
}
