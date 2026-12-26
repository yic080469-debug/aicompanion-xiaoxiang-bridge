package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.xiaoxiang.AiCompanionXiaoxiangMod;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import com.xiaoxiang.cultivation.block.CushionBlock;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.BeaconBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CraftingTableBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.EnchantmentTableBlock;
import net.minecraft.world.level.block.EndPortalFrameBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.SpawnerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Per-world persistent block-type AND base/safe-zone protection store for AI companions.
 *
 * <p>Persists to {@code <world>/aicompanion/xiaoxiang_protected_blocks.json}, feeds both active block
 * bans and nearby protected base zones into every LLM sensory snapshot, intercepts natural Chinese/English
 * chat instructions ("这里是据点，不能破坏", "别挖紫水晶", "解除据点保护"), and hard-blocks execution across
 * mining scans, pointed mining, explore mining, topsoil digging, and unstuck navigation clearing.
 */
public final class ProtectedBlockStore {
    public static final String WILDCARD_ALL = "*";
    public static final int DEFAULT_ZONE_RADIUS = 32;
    public static final int MIN_ZONE_RADIUS = 6;
    public static final int MAX_ZONE_RADIUS = 128;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type LIST_TYPE = new TypeToken<List<String>>() {}.getType();

    private static final List<String> DEFAULT_PROTECTED = List.of("紫水晶");

    private static final Set<String> PROTECTED_ENTRIES = new LinkedHashSet<>();
    private static final List<ProtectedZone> PROTECTED_ZONES = new ArrayList<>();
    private static volatile Path activeFile;

    private static final Map<UUID, ChatDedup> LAST_PROCESSED_CHAT = new ConcurrentHashMap<>();

    private record ChatDedup(String normalizedText, int serverTick) {}

    public static final class ProtectedZone {
        public String name = "据点";
        public String dimension = "minecraft:overworld";
        public int x;
        public int y;
        public int z;
        public int radius = DEFAULT_ZONE_RADIUS;

        public ProtectedZone() {
        }

        public ProtectedZone(String name, String dimension, int x, int y, int z, int radius) {
            this.name = (name == null || name.isBlank()) ? "据点" : name.strip();
            this.dimension = (dimension == null || dimension.isBlank()) ? "minecraft:overworld" : dimension.strip();
            this.x = x;
            this.y = y;
            this.z = z;
            this.radius = clampRadius(radius);
        }

        public boolean contains(ResourceLocation dimId, BlockPos pos) {
            if (dimId == null || pos == null || !this.dimension.equals(dimId.toString())) {
                return false;
            }
            long dx = pos.getX() - this.x;
            long dz = pos.getZ() - this.z;
            int dy = Math.abs(pos.getY() - this.y);
            int verticalLimit = Math.max(this.radius, 32);
            return (dx * dx + dz * dz) <= (long) this.radius * (long) this.radius && dy <= verticalLimit;
        }

        public boolean isNear(ResourceLocation dimId, BlockPos pos, int margin) {
            if (dimId == null || pos == null || !this.dimension.equals(dimId.toString())) {
                return false;
            }
            long dx = pos.getX() - this.x;
            long dz = pos.getZ() - this.z;
            long r = this.radius + margin;
            return (dx * dx + dz * dz) <= r * r && Math.abs(pos.getY() - this.y) <= Math.max(this.radius, 32) + margin;
        }

        public String describe() {
            return "「" + name + "」(" + x + ", " + y + ", " + z + " | 半径 " + radius + " 格 | " + dimension + ")";
        }
    }

    private static final class PersistedData {
        List<String> blocks = new ArrayList<>();
        List<ProtectedZone> zones = new ArrayList<>();
    }

    private static final Pattern RADIUS_PATTERN = Pattern.compile(
            "(?:方圆|半径|周围|范围|radius\\s*)?(\\d{1,3})\\s*(?:格|米|块|blocks?|m\\b)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern ZONE_NAME_PATTERN = Pattern.compile(
            "(?:设为|设成|标记为|命名为|叫|称作|是(?:我的|咱们的|我们的)?)(?:保护区|安全区)?([\\u4e00-\\u9fa5A-Za-z0-9_]{1,16})");

    private static final Pattern ZH_FORBID_PATTERN = Pattern.compile(
            "(?:千万别|请不要|请勿|绝对别|不要|不准|不许|禁止|严禁|不让|不给|停止|别)"
                    + "(?:再|去|乱|把|继续|随便|给我|帮我|乱去|再去)?"
                    + "(?:挖掘|采集|破坏|打碎|拆掉|拆毁|挖掉|挖走|敲掉|砍掉|挖|掘|采|拆|敲|动|砍)"
                    + "([^，,。！？!?；;\\n]*)");

    private static final Pattern ZH_PROTECT_PATTERN = Pattern.compile(
            "(?:禁挖|保护好?|别动)([^，,。！？!?；;\\n]+)");

    private static final Pattern EN_FORBID_PATTERN = Pattern.compile(
            "(?:don't|do not|dont|stop|never|no)\\s+(?:mine|mining|dig|digging|break|breaking|destroy|destroying|chop|chopping)\\s+([^,.!?;\\n]+)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern ZH_ALLOW_PATTERN = Pattern.compile(
            "(?:解除禁挖|取消禁挖|允许再?挖|可以再?挖|准许再?挖|恢复挖|允许破坏|可以破坏|允许拆|可以拆)"
                    + "(?:掘|掉|点|一下)?([^，,。！？!?；;\\n]*)");

    private static final Pattern EN_ALLOW_PATTERN = Pattern.compile(
            "(?:allow|unblock|can)\\s+(?:mining|digging|breaking|mine|dig|break)\\s+([^,.!?;\\n]+)",
            Pattern.CASE_INSENSITIVE);

    private static final List<String> ZONE_PLACE_WORDS = List.of(
            "这里", "这儿", "这边", "此处", "这个地方", "这块", "这片", "附近", "周围",
            "据点", "基地", "洞府", "家里", "我家", "咱们家", "咱家", "家园", "领地", "安全区", "保护区",
            "this area", "this base", "this place", "my base", "our base", "home base", "safe zone", "here");

    private static final List<String> ZONE_PROTECT_VERBS = List.of(
            "不能破坏", "不可破坏", "禁止破坏", "别破坏", "不要破坏", "不准破坏", "不许破坏",
            "不能拆", "别拆", "不要拆", "不准拆", "禁止拆",
            "不能挖", "不可挖", "禁止挖", "别挖", "不要挖", "不准挖", "禁挖",
            "不能动", "别动", "保护", "设为据点", "设成据点", "设为基地", "设为洞府", "标记为据点",
            "是据点", "是基地", "是洞府", "是我家", "是咱们家", "是安全区", "是保护区",
            "protect", "don't break", "do not break", "don't mine", "do not mine", "no mining", "no grief", "safe zone");

    private static final List<String> ZONE_REMOVE_PHRASES = List.of(
            "解除这里保护", "取消这里保护", "解除据点保护", "取消据点保护", "解除基地保护", "取消基地保护",
            "解除洞府保护", "取消洞府保护", "解除保护区", "取消保护区", "取消据点", "删除据点", "移除据点",
            "这里可以破坏", "这里可以挖", "据点可以破坏", "据点可以挖",
            "unprotect here", "remove base protection", "remove safe zone", "unprotect base");

    private static final List<String> XIAOXIANG_PROTECTED_PATHS = List.of(
            "cushion", "formation", "flag", "plate", "alchemy", "refining",
            "furnace", "talisman", "spirit_vein", "cauldron", "pedestal", "altar", "core");

    private static final Map<String, List<String>> BILINGUAL_ALIASES = Map.ofEntries(
            Map.entry("紫水晶", List.of("amethyst", "amethyst_block", "budding_amethyst", "amethyst_cluster", "amethyst_bud")),
            Map.entry("紫水晶块", List.of("amethyst", "amethyst_block", "budding_amethyst")),
            Map.entry("紫水晶母岩", List.of("budding_amethyst", "amethyst")),
            Map.entry("紫水晶簇", List.of("amethyst_cluster", "amethyst_bud", "amethyst")),
            Map.entry("黑曜石", List.of("obsidian")),
            Map.entry("玻璃", List.of("glass")),
            Map.entry("石砖", List.of("stone_brick", "stone_bricks")),
            Map.entry("圆石", List.of("cobblestone")),
            Map.entry("石头", List.of("stone")),
            Map.entry("深板岩", List.of("deepslate")),
            Map.entry("木板", List.of("planks")),
            Map.entry("原木", List.of("log", "wood")),
            Map.entry("木头", List.of("planks", "log", "wood")),
            Map.entry("砖块", List.of("brick")),
            Map.entry("砖", List.of("brick")),
            Map.entry("石英", List.of("quartz")),
            Map.entry("羊毛", List.of("wool")),
            Map.entry("混凝土", List.of("concrete")),
            Map.entry("陶瓦", List.of("terracotta")),
            Map.entry("泥土", List.of("dirt")),
            Map.entry("草方块", List.of("grass_block")),
            Map.entry("沙子", List.of("sand")),
            Map.entry("砂岩", List.of("sandstone")),
            Map.entry("冰", List.of("ice")),
            Map.entry("铜块", List.of("copper_block", "cut_copper")),
            Map.entry("铁块", List.of("iron_block")),
            Map.entry("金块", List.of("gold_block")),
            Map.entry("钻石块", List.of("diamond_block")),
            Map.entry("绿宝石块", List.of("emerald_block")),
            Map.entry("青金石块", List.of("lapis_block")),
            Map.entry("红石块", List.of("redstone_block")),
            Map.entry("萤石", List.of("glowstone")),
            Map.entry("海晶灯", List.of("sea_lantern")),
            Map.entry("灯笼", List.of("lantern")),
            Map.entry("灯", List.of("lantern", "lamp", "glowstone", "sea_lantern", "shroomlight")),
            Map.entry("火把", List.of("torch")),
            Map.entry("台阶", List.of("slab")),
            Map.entry("楼梯", List.of("stairs")),
            Map.entry("栅栏", List.of("fence")),
            Map.entry("围栏", List.of("fence")),
            Map.entry("墙", List.of("wall")),
            Map.entry("蒲团", List.of("cushion")),
            Map.entry("阵盘", List.of("formation")),
            Map.entry("阵旗", List.of("formation", "flag")),
            Map.entry("丹炉", List.of("alchemy")),
            Map.entry("炼丹炉", List.of("alchemy")),
            Map.entry("炼器炉", List.of("refining")),
            Map.entry("画符台", List.of("talisman")),
            Map.entry("灵石", List.of("spirit_stone", "spirit_vein")),
            Map.entry("玉", List.of("jade"))
    );

    private static final Set<String> FLOOR_KEYWORDS = Set.of(
            "地板", "地面", "脚下", "脚下的方块", "脚下地板", "地砖", "平台", "台子", "floor");

    private static final Set<String> ALL_KEYWORDS = Set.of(
            "*", "all", "everything", "any", "anything", "blocks",
            "全部", "所有", "全部方块", "所有方块", "任何方块", "任何东西", "挖矿");

    private ProtectedBlockStore() {
    }

    @SubscribeEvent
    public static void onServerStarting(ServerStartingEvent event) {
        loadForServer(event.getServer());
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        synchronized (ProtectedBlockStore.class) {
            PROTECTED_ENTRIES.clear();
            PROTECTED_ZONES.clear();
            activeFile = null;
        }
        LAST_PROCESSED_CHAT.clear();
    }

    @SubscribeEvent
    public static void onServerChat(ServerChatEvent event) {
        if (event == null || event.getPlayer() == null) {
            return;
        }
        handleChatProhibition(event.getPlayer(), event.getRawText());
    }

    public static synchronized void loadForServer(MinecraftServer server) {
        PROTECTED_ENTRIES.clear();
        PROTECTED_ZONES.clear();
        LAST_PROCESSED_CHAT.clear();
        if (server == null) {
            activeFile = null;
            return;
        }
        Path file = server.getWorldPath(LevelResource.ROOT)
                .resolve("aicompanion")
                .resolve("xiaoxiang_protected_blocks.json");
        activeFile = file;
        if (!Files.exists(file)) {
            PROTECTED_ENTRIES.addAll(DEFAULT_PROTECTED);
            save();
            return;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8).strip();
            if (json.isEmpty()) {
                PROTECTED_ENTRIES.addAll(DEFAULT_PROTECTED);
                return;
            }
            JsonElement root = JsonParser.parseString(json);
            if (root.isJsonArray()) {
                // Backward compatibility with legacy list format
                List<String> parsed = GSON.fromJson(root, LIST_TYPE);
                if (parsed != null) {
                    for (String raw : parsed) {
                        String clean = normalizeEntry(raw);
                        if (!clean.isEmpty()) {
                            PROTECTED_ENTRIES.add(clean);
                        }
                    }
                }
            } else if (root.isJsonObject()) {
                PersistedData data = GSON.fromJson(root, PersistedData.class);
                if (data != null) {
                    if (data.blocks != null) {
                        for (String raw : data.blocks) {
                            String clean = normalizeEntry(raw);
                            if (!clean.isEmpty()) {
                                PROTECTED_ENTRIES.add(clean);
                            }
                        }
                    }
                    if (data.zones != null) {
                        for (ProtectedZone z : data.zones) {
                            if (z != null && z.dimension != null && !z.dimension.isBlank()) {
                                PROTECTED_ZONES.add(new ProtectedZone(z.name, z.dimension, z.x, z.y, z.z, z.radius));
                            }
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ex) {
            AiCompanionXiaoxiangMod.LOGGER.warn("[AI Companion x Xiaoxiang] Failed to read xiaoxiang_protected_blocks.json", ex);
            PROTECTED_ENTRIES.addAll(DEFAULT_PROTECTED);
        }
    }

    public static synchronized void save() {
        Path file = activeFile;
        if (file == null) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            PersistedData data = new PersistedData();
            data.blocks = new ArrayList<>(PROTECTED_ENTRIES);
            data.zones = new ArrayList<>(PROTECTED_ZONES);
            Files.writeString(file, GSON.toJson(data), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ex) {
            AiCompanionXiaoxiangMod.LOGGER.warn("[AI Companion x Xiaoxiang] Failed to save xiaoxiang_protected_blocks.json", ex);
        }
    }

    public static synchronized List<String> listEntries() {
        return new ArrayList<>(PROTECTED_ENTRIES);
    }

    public static synchronized List<ProtectedZone> listZones() {
        return new ArrayList<>(PROTECTED_ZONES);
    }

    public static synchronized ProtectedZone addOrUpdateZone(String name, ServerLevel level, BlockPos center, int radius) {
        String dim = level.dimension().location().toString();
        String cleanName = (name == null || name.isBlank()) ? "据点" : cleanZoneName(name);
        int r = clampRadius(radius);
        // Replace existing zone with the same name in the same dimension or overlapping very closely (< 10 blocks)
        PROTECTED_ZONES.removeIf(z -> z.dimension.equals(dim) && (z.name.equalsIgnoreCase(cleanName)
                || (Math.abs(z.x - center.getX()) <= 10 && Math.abs(z.z - center.getZ()) <= 10 && Math.abs(z.y - center.getY()) <= 12)));
        ProtectedZone zone = new ProtectedZone(cleanName, dim, center.getX(), center.getY(), center.getZ(), r);
        PROTECTED_ZONES.add(zone);
        save();
        return zone;
    }

    public static synchronized int removeZoneAtOrByName(ServerLevel level, BlockPos pos, String query) {
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if ("all".equals(q) || "全部".equals(q) || "所有".equals(q)) {
            int n = PROTECTED_ZONES.size();
            PROTECTED_ZONES.clear();
            if (n > 0) {
                save();
            }
            return n;
        }
        int before = PROTECTED_ZONES.size();
        if (q.isEmpty() || "here".equals(q) || "这里".equals(q) || "此处".equals(q)) {
            ResourceLocation dim = level != null ? level.dimension().location() : null;
            PROTECTED_ZONES.removeIf(z -> dim != null && pos != null && z.contains(dim, pos));
        } else {
            PROTECTED_ZONES.removeIf(z -> z.name.toLowerCase(Locale.ROOT).contains(q));
        }
        int removed = before - PROTECTED_ZONES.size();
        if (removed > 0) {
            save();
        }
        return removed;
    }

    public static ProtectedZone findZoneContaining(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null) {
            return null;
        }
        ResourceLocation dim = level.dimension().location();
        for (ProtectedZone z : listZones()) {
            if (z.contains(dim, pos)) {
                return z;
            }
        }
        return null;
    }

    public static boolean isInsideProtectedZone(ServerLevel level, BlockPos pos) {
        return findZoneContaining(level, pos) != null;
    }

    public static synchronized String addEntry(String raw) {
        String clean = normalizeEntry(raw);
        if (clean.isEmpty()) {
            return "";
        }
        if (ALL_KEYWORDS.contains(clean.toLowerCase(Locale.ROOT))) {
            clean = WILDCARD_ALL;
        }
        PROTECTED_ENTRIES.add(clean);
        save();
        return clean;
    }

    public static synchronized boolean removeEntry(String raw) {
        String clean = normalizeEntry(raw);
        if (clean.isEmpty()) {
            return false;
        }
        String low = clean.toLowerCase(Locale.ROOT);
        if (ALL_KEYWORDS.contains(low)) {
            boolean had = !PROTECTED_ENTRIES.isEmpty();
            PROTECTED_ENTRIES.clear();
            if (had) {
                save();
            }
            return had;
        }
        boolean removed = PROTECTED_ENTRIES.removeIf(entry ->
                entry.equalsIgnoreCase(clean)
                        || entry.toLowerCase(Locale.ROOT).contains(low)
                        || low.contains(entry.toLowerCase(Locale.ROOT))
                        || aliasesOverlap(entry, clean));
        if (removed) {
            save();
        }
        return removed;
    }

    /**
     * Checks whether a block at {@code pos} must never be mined or broken by AI companions
     * (either inside a protected base zone, a critical cultivation/home facility, or in the banned block list).
     */
    public static boolean isProtected(BlockState state, BlockPos pos, ServerLevel level) {
        if (pos != null && level != null && isInsideProtectedZone(level, pos)) {
            return true;
        }
        if (state == null || state.isAir()) {
            return false;
        }
        if (isAlwaysProtectedFacility(state, pos, level)) {
            return true;
        }
        List<String> entries = listEntries();
        if (entries.isEmpty()) {
            return false;
        }
        if (entries.contains(WILDCARD_ALL)) {
            return true;
        }
        Block block = state.getBlock();
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
        String registryId = id != null ? id.toString().toLowerCase(Locale.ROOT) : "";
        String path = id != null ? id.getPath().toLowerCase(Locale.ROOT) : "";
        String displayName = safeBlockName(block);
        for (String entry : entries) {
            if (matchesEntry(entry, registryId, path, displayName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks whether an LLM {@code MINE_BLOCK} target string directly asks to mine a protected block.
     */
    public static boolean isTargetQueryProtected(String rawTarget) {
        List<String> entries = listEntries();
        if (entries.isEmpty()) {
            return false;
        }
        if (entries.contains(WILDCARD_ALL)) {
            return true;
        }
        if (rawTarget == null || rawTarget.isBlank()) {
            return false;
        }
        String norm = Normalizer.normalize(rawTarget, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
        if (norm.isEmpty()) {
            return false;
        }
        for (String entry : entries) {
            if (matchesEntry(entry, norm, norm, norm) || aliasesOverlap(entry, norm)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAlwaysProtectedFacility(BlockState state, BlockPos pos, ServerLevel level) {
        Block block = state.getBlock();
        if (block instanceof CushionBlock
                || block instanceof BedBlock
                || block instanceof ChestBlock
                || block instanceof BarrelBlock
                || block instanceof ShulkerBoxBlock
                || block instanceof EnderChestBlock
                || block instanceof CraftingTableBlock
                || block instanceof AbstractFurnaceBlock
                || block instanceof BeaconBlock
                || block instanceof EnchantmentTableBlock
                || block instanceof AnvilBlock
                || block instanceof LecternBlock
                || block instanceof DoorBlock
                || block instanceof SpawnerBlock
                || block instanceof EndPortalFrameBlock
                || block instanceof NetherPortalBlock) {
            return true;
        }
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
        if (id != null && "xiaoxiang_cultivation".equals(id.getNamespace())) {
            if (level != null && pos != null && level.getBlockEntity(pos) != null) {
                return true;
            }
            String path = id.getPath().toLowerCase(Locale.ROOT);
            for (String token : XIAOXIANG_PROTECTED_PATHS) {
                if (path.contains(token)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesEntry(String entry, String registryId, String path, String displayName) {
        if (entry == null || entry.isEmpty()) {
            return false;
        }
        if (WILDCARD_ALL.equals(entry)) {
            return true;
        }
        String low = entry.toLowerCase(Locale.ROOT);
        if (containsToken(registryId, low) || containsToken(path, low) || containsToken(displayName, low)) {
            return true;
        }
        for (String alias : expandAliases(low)) {
            if (containsToken(registryId, alias) || containsToken(path, alias) || containsToken(displayName, alias)) {
                return true;
            }
        }
        return false;
    }

    private static boolean aliasesOverlap(String a, String b) {
        Set<String> setA = expandAliases(a.toLowerCase(Locale.ROOT));
        Set<String> setB = expandAliases(b.toLowerCase(Locale.ROOT));
        for (String x : setA) {
            for (String y : setB) {
                if (x.equals(y) || (x.length() >= 3 && y.contains(x)) || (y.length() >= 3 && x.contains(y))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<String> expandAliases(String low) {
        Set<String> tokens = new LinkedHashSet<>();
        tokens.add(low);
        List<String> exact = BILINGUAL_ALIASES.get(low);
        if (exact != null) {
            tokens.addAll(exact);
        }
        for (Map.Entry<String, List<String>> e : BILINGUAL_ALIASES.entrySet()) {
            String key = e.getKey();
            if (low.contains(key) || (low.length() >= 2 && key.contains(low))) {
                tokens.add(key);
                tokens.addAll(e.getValue());
            } else {
                for (String alias : e.getValue()) {
                    if (low.contains(alias) || alias.contains(low)) {
                        tokens.add(key);
                        tokens.addAll(e.getValue());
                        break;
                    }
                }
            }
        }
        return tokens;
    }

    private static boolean containsToken(String haystack, String needle) {
        return haystack != null && !haystack.isEmpty() && needle != null && !needle.isEmpty() && haystack.contains(needle);
    }

    private static String safeBlockName(Block block) {
        try {
            return block.getName().getString().toLowerCase(Locale.ROOT);
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * Parses natural-language zone protections ("这里是据点，不能破坏", "这里方圆50格不能挖", "解除据点保护")
     * and block prohibitions ("别挖紫水晶", "可以挖紫水晶了") from public chat or F6 dialog.
     */
    public static boolean handleChatProhibition(ServerPlayer player, String rawMessage) {
        if (player == null || rawMessage == null || rawMessage.isBlank()) {
            return false;
        }
        if (player instanceof com.aicompanion.entity.AiPlayerEntity) {
            return false;
        }
        String norm = Normalizer.normalize(rawMessage, Normalizer.Form.NFKC).strip();
        if (norm.isEmpty() || norm.startsWith("/")) {
            return false;
        }
        MinecraftServer server = player.getServer();
        int tick = server != null ? server.getTickCount() : 0;
        ChatDedup prev = LAST_PROCESSED_CHAT.get(player.getUUID());
        if (prev != null && prev.normalizedText().equals(norm) && Math.abs(tick - prev.serverTick()) <= 20) {
            return false;
        }
        String low = norm.toLowerCase(Locale.ROOT);

        // 0A. Check base/zone REMOVE intent first
        if (containsAny(low, ZONE_REMOVE_PHRASES)) {
            LAST_PROCESSED_CHAT.put(player.getUUID(), new ChatDedup(norm, tick));
            int removed = removeZoneAtOrByName(player.serverLevel(), player.blockPosition(), "here");
            if (removed > 0) {
                player.sendSystemMessage(Component.literal(
                        "[AI保护] 已解除此处 " + removed + " 个据点保护区（当前剩余据点：" + listZones().size() + " 个）。")
                        .withStyle(ChatFormatting.AQUA));
            } else {
                player.sendSystemMessage(Component.literal(
                        "[AI保护] 你当前位置不在任何保护据点内，可用 /xxai zone 查看全部据点或 /xxai zone remove <名称>。")
                        .withStyle(ChatFormatting.YELLOW));
            }
            return true;
        }

        // 0B. Check base/zone PROTECT intent ("这里是据点，不能破坏", "把这里设为洞府，别挖", "这里方圆50格禁止破坏")
        if (isZoneProtectionSentence(low)) {
            LAST_PROCESSED_CHAT.put(player.getUUID(), new ChatDedup(norm, tick));
            int radius = extractRadius(norm, DEFAULT_ZONE_RADIUS);
            String zoneName = extractZoneName(norm);
            ProtectedZone zone = addOrUpdateZone(zoneName, player.serverLevel(), player.blockPosition(), radius);
            int interrupted = cancelProtectedMiningForOwner(player);
            String stopNote = interrupted > 0 ? "，并立刻叫停了 " + interrupted + " 位伙伴的挖掘" : "";
            player.sendSystemMessage(Component.literal(
                    "[AI保护] 已将此处设为永久据点保护区 " + zone.describe() + "！"
                            + "全体伙伴在据点内绝不会破坏/挖掘任何方块（可正常打坐、炼丹、画符、整理箱子与护卫）"
                            + stopNote + "。可用 /xxai zone 管理或说「解除这里保护」。")
                    .withStyle(ChatFormatting.GREEN));
            return true;
        }

        // 1. Check explicit block allow / unban
        Matcher allowMatcher = ZH_ALLOW_PATTERN.matcher(norm);
        if (!allowMatcher.find()) {
            allowMatcher = EN_ALLOW_PATTERN.matcher(norm);
            if (!allowMatcher.find()) {
                allowMatcher = null;
            }
        }
        if (allowMatcher != null) {
            String rawTarget = cleanExtractedTarget(allowMatcher.group(1));
            if (!rawTarget.isEmpty()) {
                LAST_PROCESSED_CHAT.put(player.getUUID(), new ChatDedup(norm, tick));
                List<String> targets = splitTargets(rawTarget);
                List<String> removed = new ArrayList<>();
                for (String t : targets) {
                    if (removeEntry(t)) {
                        removed.add(displayEntryLabel(t));
                    }
                }
                if (!removed.isEmpty()) {
                    player.sendSystemMessage(Component.literal(
                            "[AI保护] 已解除禁挖：" + String.join("、", removed)
                                    + "（当前保护名单：" + formatListForPlayer() + "）")
                            .withStyle(ChatFormatting.AQUA));
                    return true;
                }
            }
        }

        // 2. Check block forbid / protect phrases
        Matcher forbidMatcher = ZH_FORBID_PATTERN.matcher(norm);
        if (!forbidMatcher.find()) {
            forbidMatcher = EN_FORBID_PATTERN.matcher(norm);
            if (!forbidMatcher.find()) {
                forbidMatcher = ZH_PROTECT_PATTERN.matcher(norm);
                if (!forbidMatcher.find()) {
                    forbidMatcher = null;
                }
            }
        }
        if (forbidMatcher == null) {
            return false;
        }

        LAST_PROCESSED_CHAT.put(player.getUUID(), new ChatDedup(norm, tick));
        String rawTarget = cleanExtractedTarget(forbidMatcher.group(1));

        if (rawTarget.isEmpty() || rawTarget.equals("了") || rawTarget.equals("东西")) {
            int stopped = cancelAllMiningForOwner(player);
            if (stopped > 0) {
                player.sendSystemMessage(Component.literal(
                        "[AI保护] 已立刻叫停 " + stopped + " 位伙伴的当前挖掘任务。如需保护整个据点，请说「这里是据点不能破坏」或输入 /xxai zone add。")
                        .withStyle(ChatFormatting.GREEN));
            }
            return true;
        }

        List<String> added = new ArrayList<>();
        for (String piece : splitTargets(rawTarget)) {
            if (piece.isEmpty()) {
                continue;
            }
            String pieceLow = piece.toLowerCase(Locale.ROOT);
            if (FLOOR_KEYWORDS.contains(pieceLow)) {
                String floorBlock = detectFloorBlockUnderPlayer(player);
                if (!floorBlock.isEmpty()) {
                    String addedFloor = addEntry(floorBlock);
                    if (!addedFloor.isEmpty()) {
                        added.add(displayEntryLabel(addedFloor) + "(脚下地板)");
                    }
                    continue;
                }
            }
            String entry = addEntry(piece);
            if (!entry.isEmpty()) {
                added.add(displayEntryLabel(entry));
            }
        }

        if (added.isEmpty()) {
            return false;
        }

        int interrupted = cancelProtectedMiningForOwner(player);
        String stopNote = interrupted > 0 ? "，并立刻叫停了 " + interrupted + " 位伙伴的挖掘任务" : "";
        player.sendSystemMessage(Component.literal(
                "[AI保护] 已将「" + String.join("、", added) + "」加入永久禁挖名单（全体伙伴立刻生效、存档永久保留"
                        + stopNote + "；输入 /xxai allow " + added.get(0).replace("(脚下地板)", "") + " 可解除）")
                .withStyle(ChatFormatting.GREEN));
        return true;
    }

    public static boolean isZoneProtectionSentence(String low) {
        if (low == null || low.isEmpty()) {
            return false;
        }
        if (low.contains("解除") || low.contains("取消") || low.contains("允许") || low.contains("可以挖") || low.contains("可以破坏")) {
            return false;
        }
        boolean hasPlace = containsAny(low, ZONE_PLACE_WORDS);
        boolean hasVerb = containsAny(low, ZONE_PROTECT_VERBS);
        return hasPlace && hasVerb;
    }

    private static int extractRadius(String text, int fallback) {
        Matcher m = RADIUS_PATTERN.matcher(text);
        if (m.find()) {
            try {
                return clampRadius(Integer.parseInt(m.group(1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return clampRadius(fallback);
    }

    private static String extractZoneName(String text) {
        if (text.contains("洞府")) {
            return "洞府";
        }
        if (text.contains("基地")) {
            return "基地";
        }
        if (text.contains("据点")) {
            return "据点";
        }
        if (text.contains("我家") || text.contains("家里") || text.contains("咱们家") || text.contains("家园")) {
            return "家园";
        }
        Matcher m = ZONE_NAME_PATTERN.matcher(text);
        if (m.find()) {
            String candidate = cleanZoneName(m.group(1));
            if (!candidate.isEmpty() && !candidate.equals("不能") && !candidate.equals("不要") && !candidate.equals("不可")) {
                return candidate;
            }
        }
        return "据点";
    }

    private static String cleanZoneName(String raw) {
        if (raw == null) {
            return "据点";
        }
        String s = raw.replace('\r', ' ').replace('\n', ' ')
                .replaceAll("[。！？!?,，.～~\\s\"'「」【】]+", "")
                .strip();
        if (s.length() > 16) {
            s = s.substring(0, 16);
        }
        return s.isEmpty() ? "据点" : s;
    }

    private static int clampRadius(int r) {
        return Math.max(MIN_ZONE_RADIUS, Math.min(MAX_ZONE_RADIUS, r));
    }

    private static boolean containsAny(String text, List<String> needles) {
        for (String n : needles) {
            if (text.contains(n)) {
                return true;
            }
        }
        return false;
    }

    public static int cancelProtectedMiningForOwner(ServerPlayer owner) {
        if (owner == null || owner.getServer() == null) {
            return 0;
        }
        int count = 0;
        for (CompanionAgent companion : CultivationCompanionGuards.findAllOwnedCompanions(owner.getServer(), owner.getUUID())) {
            boolean interrupted = false;
            ServerLevel sl = companion.asEntity().level() instanceof ServerLevel l ? l : null;
            BlockPos pointed = companion.pointedBlockPos();
            if (pointed != null && sl != null && isProtected(sl.getBlockState(pointed), pointed, sl)) {
                companion.clearPointedBlock();
                interrupted = true;
            }
            boolean companionInZone = sl != null && isInsideProtectedZone(sl, companion.asEntity().blockPosition());
            AiActionCommand current = companion.action();
            if (current != null && current.type() == AiActionCommand.ActionType.MINE_BLOCK) {
                String t = current.target();
                if (companionInZone || t == null || t.isBlank() || isTargetQueryProtected(t) || interrupted) {
                    companion.stopMoving();
                    companion.setTaskStatusText("");
                    companion.assign(AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER));
                    interrupted = true;
                }
            }
            if (interrupted) {
                count++;
            }
        }
        return count;
    }

    private static int cancelAllMiningForOwner(ServerPlayer owner) {
        if (owner == null || owner.getServer() == null) {
            return 0;
        }
        int count = 0;
        for (CompanionAgent companion : CultivationCompanionGuards.findAllOwnedCompanions(owner.getServer(), owner.getUUID())) {
            AiActionCommand current = companion.action();
            if (current != null && current.type() == AiActionCommand.ActionType.MINE_BLOCK) {
                companion.clearPointedBlock();
                companion.stopMoving();
                companion.setTaskStatusText("");
                companion.assign(AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER));
                count++;
            }
        }
        return count;
    }

    private static String detectFloorBlockUnderPlayer(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        BlockPos below = player.blockPosition().below();
        BlockState state = level.getBlockState(below);
        if (state.isAir()) {
            state = level.getBlockState(below.below());
        }
        if (state.isAir()) {
            return "";
        }
        Block block = state.getBlock();
        String name = block.getName().getString().strip();
        if (!name.isEmpty()) {
            return name;
        }
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(block);
        return id != null ? id.getPath() : "";
    }

    private static String cleanExtractedTarget(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.strip()
                .replaceAll("^(?:这里的|脚下的|地上的|我的|咱们的|我们的|这个|这些|那些|那个|一块|一点|一下|任何的|the\\s+|this\\s+|that\\s+|these\\s+|those\\s+|my\\s+|our\\s+|any\\s+)+", "")
                .replaceAll("(?:了|啦|啊|呀|哦|吧|哈|呢|行吗|好吗|好不好|懂吗|知道吗|听见没|听到了吗|明白吗|please|ok|okay)+$", "")
                .replaceAll("[。！？!?,，.～~\\s\"'「」【】]+$", "")
                .replaceAll("^[\\s\"'「」【】]+", "")
                .strip();
        if (s.length() > 36) {
            s = s.substring(0, 36).strip();
        }
        return s;
    }

    private static List<String> splitTargets(String raw) {
        List<String> result = new ArrayList<>();
        for (String part : raw.split("[、,，/]|\\s*(?:和|与|以及|还有|and)\\s*")) {
            String cleaned = cleanExtractedTarget(part);
            if (!cleaned.isEmpty()) {
                result.add(cleaned);
            }
        }
        return result;
    }

    private static String normalizeEntry(String raw) {
        if (raw == null) {
            return "";
        }
        String clean = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                .replace('\r', ' ')
                .replace('\n', ' ')
                .strip();
        if (clean.length() > 48) {
            clean = clean.substring(0, 48).strip();
        }
        return clean;
    }

    public static String displayEntryLabel(String entry) {
        if (WILDCARD_ALL.equals(entry)) {
            return "全部方块(禁止自主挖掘)";
        }
        return entry;
    }

    public static String formatListForPlayer() {
        List<String> entries = listEntries();
        if (entries.isEmpty()) {
            return "无自定义禁挖（仍自动保护蒲团/阵盘/丹炉/箱子/床等设施）";
        }
        List<String> labels = new ArrayList<>(entries.size());
        for (String e : entries) {
            labels.add(displayEntryLabel(e));
        }
        return String.join("、", labels);
    }

    public static List<String> formatPromptLines(CompanionAgent companion, ServerLevel level, boolean zh) {
        List<String> lines = new ArrayList<>();
        // 1. Base/Safe Zone status if companion is inside or right next to a protected zone
        if (companion != null && level != null) {
            BlockPos pos = companion.asEntity().blockPosition();
            ResourceLocation dim = level.dimension().location();
            ProtectedZone inside = findZoneContaining(level, pos);
            if (inside != null) {
                lines.add(zh
                        ? "[安全据点保护区] 你正位于受保护的据点「" + inside.name + "」(中心 " + inside.x + "," + inside.y + "," + inside.z
                                + "，半径 " + inside.radius + " 格)内！据点内严禁挖掘或破坏任何方块（但可正常打坐、炼丹、画符、整理箱子、护卫）。"
                        : "[Protected Base Zone] You are inside protected base \"" + inside.name + "\" (radius " + inside.radius
                                + "). NEVER mine or break any block here; meditating, alchemy, talismans, chests, and guarding are fine.");
            } else {
                for (ProtectedZone z : listZones()) {
                    if (z.isNear(dim, pos, 16)) {
                        lines.add(zh
                                ? "[安全据点保护区] 附近存在受保护的据点「" + z.name + "」(中心 " + z.x + "," + z.y + "," + z.z
                                        + "，半径 " + z.radius + " 格)，切勿挖掘或破坏据点范围内的任何方块！"
                                : "[Protected Base Zone] Nearby protected base \"" + z.name + "\" (radius " + z.radius
                                        + ")—do not mine or break any block inside it!");
                        break;
                    }
                }
            }
        }
        // 2. Banned block list
        List<String> entries = listEntries();
        if (entries.isEmpty()) {
            lines.add(zh
                    ? "[严禁挖掘/破坏的保护方块] 绝对禁止挖掘或破坏蒲团、阵盘、阵旗、丹炉、炼器炉、画符台、箱子、床等洞府设施。"
                    : "[Protected Blocks - DO NOT MINE] Never mine cushions, formation plates/flags, alchemy/refining furnaces, talisman tables, chests, or beds.");
        } else {
            List<String> labels = new ArrayList<>(entries.size());
            for (String e : entries) {
                labels.add(displayEntryLabel(e));
            }
            String joined = String.join(zh ? "、" : ", ", labels);
            lines.add(zh
                    ? "[严禁挖掘/破坏的保护方块] 绝对禁止挖掘、破坏或提议去挖：" + joined
                            + "（以及蒲团、阵盘、丹炉、箱子、床等洞府设施）。即使脚下或周围全是这些方块，也绝不要执行 MINE_BLOCK 去挖它们！"
                    : "[Protected Blocks - DO NOT MINE] Strictly forbidden to mine, break, or suggest mining: " + joined
                            + " (plus cushions, formations, furnaces, chests, beds). Never issue MINE_BLOCK for them even if standing on them!");
        }
        return lines;
    }
}
