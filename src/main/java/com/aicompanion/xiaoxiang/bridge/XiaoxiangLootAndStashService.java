package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.xiaoxiang.roster.CompanionRosterStore;
import com.xiaoxiang.cultivation.block.CushionBlock;
import com.xiaoxiang.cultivation.block.DemonTowerGateBlock;
import com.xiaoxiang.cultivation.block.FortuneAstrolabeBlock;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.item.CustomSpellBookItem;
import com.xiaoxiang.cultivation.item.ProgressionPillItem;
import com.xiaoxiang.cultivation.item.RefiningBlueprintItem;
import com.xiaoxiang.cultivation.item.RuneInsightItem;
import com.xiaoxiang.cultivation.item.SectTokenItem;
import com.xiaoxiang.cultivation.item.SpellBookItem;
import com.xiaoxiang.cultivation.item.SpiritStoneItem;
import com.xiaoxiang.cultivation.item.StorageBagItem;
import com.xiaoxiang.cultivation.item.TechniqueBookItem;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecartContainer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Reward Chest Looting (Lootr + Wild Structure Chests), Adventure Landmark Radar, and 3-Tier Smart Storage:
 * <ol>
 *   <li>Tier 1: Companion's 36-slot main inventory (keeps essential combat & cultivation kit)</li>
 *   <li>Tier 2: Auto-compaction into equipped Xiaoxiang Storage Bag ({@link StorageBagItem})</li>
 *   <li>Tier 3: Smart category-matched deposit into home chests/barrels/IronChests/StorageCore ({@code xx:stash}
 *       + automatic trigger back at base), strictly avoiding furnaces, alchemy/refining cores, and wild reward chests.</li>
 * </ol>
 */
public final class XiaoxiangLootAndStashService {
    public static final int LOOT_SCAN_RADIUS_XZ = 28;
    public static final int LOOT_SCAN_RADIUS_Y = 10;
    private static final int STASH_SCAN_RADIUS = 10;
    private static final int LOOT_PATH_TIMEOUT_TICKS = 260;
    private static final int MAX_CHESTS_PER_RUN = 6;
    private static final int AUTO_STASH_COOLDOWN_TICKS = 2400; // 120s

    // Soft-reflection handles for Lootr (zero compile-time dependency on lootr.jar)
    private static volatile boolean lootrProbeDone = false;
    private static Class<?> lootrHasOpenersClass;
    private static Method lootrGetOpenersMethod;

    private static final Map<UUID, Set<String>> VISITED_CHESTS = new ConcurrentHashMap<>();
    private static final Map<UUID, LootRunState> ACTIVE_LOOT_STATES = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> LAST_AUTO_STASH_TICK = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> LAST_FULL_BAG_WARN_TICK = new ConcurrentHashMap<>();

    public enum ChestKind {
        LOOTR_BLOCK,
        SHARED_REWARD_BLOCK,
        LOOTR_CART,
        SHARED_REWARD_CART
    }

    public record RewardTarget(
            ChestKind kind,
            BlockPos pos,
            AbstractMinecartContainer cart,
            double distSq,
            String label) {
        public boolean isLootr() {
            return kind == ChestKind.LOOTR_BLOCK || kind == ChestKind.LOOTR_CART;
        }

        public Vec3 targetVec() {
            return cart != null ? cart.position() : Vec3.atCenterOf(pos);
        }

        public String visitKey(ServerLevel level) {
            String dim = level.dimension().location().toString();
            if (cart != null) {
                return dim + "#cart#" + cart.getUUID();
            }
            return dim + "@" + pos.asLong();
        }
    }

    private static final class LootRunState {
        RewardTarget target;
        int targetStartAge;
        int chestsOpenedThisRun;
    }

    private XiaoxiangLootAndStashService() {
    }

    public static void clearFor(UUID uuid) {
        if (uuid == null) {
            VISITED_CHESTS.clear();
            ACTIVE_LOOT_STATES.clear();
            LAST_AUTO_STASH_TICK.clear();
            LAST_FULL_BAG_WARN_TICK.clear();
        } else {
            VISITED_CHESTS.remove(uuid);
            ACTIVE_LOOT_STATES.remove(uuid);
            LAST_AUTO_STASH_TICK.remove(uuid);
            LAST_FULL_BAG_WARN_TICK.remove(uuid);
        }
    }

    public static void clearActiveRun(CompanionAgent companion) {
        if (companion != null) {
            ACTIVE_LOOT_STATES.remove(companion.asEntity().getUUID());
        }
    }

    // -------------------------------------------------------------------------
    // 1. Lootr & Reward Chest Detection
    // -------------------------------------------------------------------------
    private static void ensureLootrReflection() {
        if (lootrProbeDone) {
            return;
        }
        lootrProbeDone = true;
        try {
            Class<?> cls = Class.forName("noobanidus.mods.lootr.api.IHasOpeners");
            Method m = cls.getMethod("getOpeners");
            lootrHasOpenersClass = cls;
            lootrGetOpenersMethod = m;
        } catch (Throwable ignored) {
            lootrHasOpenersClass = null;
            lootrGetOpenersMethod = null;
        }
    }

    public static boolean isLootrObject(Object obj) {
        if (obj == null) {
            return false;
        }
        ensureLootrReflection();
        return lootrHasOpenersClass != null && lootrHasOpenersClass.isInstance(obj);
    }

    @SuppressWarnings("unchecked")
    public static boolean hasLootrOpenedBy(Object obj, UUID playerId) {
        if (obj == null || playerId == null || !isLootrObject(obj) || lootrGetOpenersMethod == null) {
            return false;
        }
        try {
            Object res = lootrGetOpenersMethod.invoke(obj);
            if (res instanceof Set<?> set) {
                return set.contains(playerId);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Returns true if the BlockEntity is a Lootr container or an ungenerated structure reward chest
     * (has NBT "LootTable"), so home-storage / alchemy / stash logic NEVER treats it as a home chest.
     */
    public static boolean isWildRewardChestBlockEntity(BlockEntity be) {
        if (be == null) {
            return false;
        }
        if (isLootrObject(be)) {
            return true;
        }
        if (be instanceof RandomizableContainerBlockEntity) {
            try {
                CompoundTag tag = be.saveWithoutMetadata();
                return tag.contains("LootTable") && !tag.getString("LootTable").isBlank();
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    public static List<RewardTarget> scanNearbyRewardChests(
            CompanionAgent companion, ServerLevel level, int radiusXZ, int radiusY, boolean lootrOnly) {
        List<RewardTarget> found = new ArrayList<>();
        if (companion == null || level == null) {
            return found;
        }
        LivingEntity actor = companion.asEntity();
        UUID selfId = actor.getUUID();
        BlockPos origin = actor.blockPosition();
        Set<String> visited = VISITED_CHESTS.getOrDefault(selfId, Set.of());
        String dim = level.dimension().location().toString();

        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-radiusXZ, -radiusY, -radiusXZ),
                origin.offset(radiusXZ, radiusY, radiusXZ))) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            if (ProtectedBlockStore.findZoneContaining(level, pos) != null) {
                continue;
            }
            BlockEntity be = level.getBlockEntity(pos);
            if (be == null) {
                continue;
            }
            String vKey = dim + "@" + pos.asLong();
            if (visited.contains(vKey)) {
                continue;
            }
            if (isLootrObject(be)) {
                if (!hasLootrOpenedBy(be, selfId)) {
                    BlockPos imm = pos.immutable();
                    String name = level.getBlockState(imm).getBlock().getName().getString();
                    found.add(new RewardTarget(ChestKind.LOOTR_BLOCK, imm, null, imm.distSqr(origin), "Lootr·" + name));
                }
            } else if (!lootrOnly && be instanceof RandomizableContainerBlockEntity) {
                try {
                    CompoundTag tag = be.saveWithoutMetadata();
                    if (tag.contains("LootTable") && !tag.getString("LootTable").isBlank()) {
                        BlockPos imm = pos.immutable();
                        String name = level.getBlockState(imm).getBlock().getName().getString();
                        found.add(new RewardTarget(ChestKind.SHARED_REWARD_BLOCK, imm, null, imm.distSqr(origin), "遗迹·" + name));
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        // Also detect Lootr / structure reward minecarts
        AABB box = new AABB(origin).inflate(radiusXZ, radiusY, radiusXZ);
        for (AbstractMinecartContainer cart : level.getEntitiesOfClass(
                AbstractMinecartContainer.class, box, e -> e.isAlive() && !e.isRemoved())) {
            if (ProtectedBlockStore.findZoneContaining(level, cart.blockPosition()) != null) {
                continue;
            }
            String vKey = dim + "#cart#" + cart.getUUID();
            if (visited.contains(vKey)) {
                continue;
            }
            if (isLootrObject(cart)) {
                if (!hasLootrOpenedBy(cart, selfId)) {
                    found.add(new RewardTarget(
                            ChestKind.LOOTR_CART,
                            cart.blockPosition(),
                            cart,
                            cart.blockPosition().distSqr(origin),
                            "Lootr战利品矿车"));
                }
            } else if (!lootrOnly) {
                try {
                    CompoundTag tag = new CompoundTag();
                    cart.saveWithoutId(tag);
                    if (tag.contains("LootTable") && !tag.getString("LootTable").isBlank()) {
                        found.add(new RewardTarget(
                                ChestKind.SHARED_REWARD_CART,
                                cart.blockPosition(),
                                cart,
                                cart.blockPosition().distSqr(origin),
                                "遗迹战利品矿车"));
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        // Sort closest first, giving slight priority to Lootr chests (free per-player bonus!)
        found.sort((a, b) -> {
            double scoreA = Math.sqrt(a.distSq()) - (a.isLootr() ? 4.0 : 0.0);
            double scoreB = Math.sqrt(b.distSq()) - (b.isLootr() ? 4.0 : 0.0);
            return Double.compare(scoreA, scoreB);
        });
        return found;
    }

    public static RewardTarget findNearestRewardChest(
            CompanionAgent companion, ServerLevel level, int radiusXZ, int radiusY, boolean lootrOnly) {
        List<RewardTarget> list = scanNearbyRewardChests(companion, level, radiusXZ, radiusY, lootrOnly);
        return list.isEmpty() ? null : list.get(0);
    }

    // -------------------------------------------------------------------------
    // 2. Sensory Lines: Unopened Reward Chests, Adventure Landmarks & Storage
    // -------------------------------------------------------------------------
    public static List<String> collectLootAndStorageLines(
            CompanionAgent companion, ServerLevel level, boolean zh) {
        List<String> lines = new ArrayList<>();
        if (companion == null || level == null) {
            return lines;
        }
        LivingEntity actor = companion.asEntity();
        BlockPos origin = actor.blockPosition();

        // A. Nearby unopened reward chests
        List<RewardTarget> chests = scanNearbyRewardChests(companion, level, LOOT_SCAN_RADIUS_XZ, 8, false);
        if (!chests.isEmpty()) {
            int lootrCount = 0;
            int sharedCount = 0;
            for (RewardTarget t : chests) {
                if (t.isLootr()) lootrCount++;
                else sharedCount++;
            }
            RewardTarget nearest = chests.get(0);
            int dist = (int) Math.round(Math.sqrt(nearest.distSq()));
            String dir = cardinalDir(origin, nearest.pos(), zh);
            if (zh) {
                lines.add("[附近未开奖励箱] 共" + chests.size() + "个"
                        + (lootrCount > 0 ? "(Lootr独立箱×" + lootrCount + ")" : "")
                        + (sharedCount > 0 ? "(遗迹箱×" + sharedCount + ")" : "")
                        + "，最近:" + nearest.label() + "(" + dist + "m" + dir + ")，可用 xx:loot 探宝摸箱");
            } else {
                lines.add("[Unopened Reward Chests] total=" + chests.size()
                        + ", nearest=" + nearest.label() + "(" + dist + "m " + dir + "), use xx:loot");
            }
        }

        // B. Adventure landmarks (beast nests, waystones, demon tower gates, fortune astrolabes)
        List<String> landmarks = new ArrayList<>();
        int nests = 0;
        int nearestNestDist = Integer.MAX_VALUE;
        boolean nearestNestGuarded = false;
        int waystones = 0;
        int nearestWsDist = Integer.MAX_VALUE;
        boolean foundTower = false;
        boolean foundAstrolabe = false;

        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-24, -6, -24),
                origin.offset(24, 8, 24))) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            Block block = level.getBlockState(pos).getBlock();
            if (block instanceof DemonTowerGateBlock) {
                foundTower = true;
                continue;
            }
            if (block instanceof FortuneAstrolabeBlock) {
                foundAstrolabe = true;
                continue;
            }
            ResourceLocation key = ForgeRegistries.BLOCKS.getKey(block);
            if (key == null) {
                continue;
            }
            String ns = key.getNamespace();
            String path = key.getPath();
            if ("xiaoxiang_sects".equals(ns) && path.contains("beast_nest")) {
                nests++;
                int d = (int) Math.round(Math.sqrt(pos.distSqr(origin)));
                if (d < nearestNestDist) {
                    nearestNestDist = d;
                    nearestNestGuarded = !level.getEntitiesOfClass(
                            Monster.class, new AABB(pos).inflate(10.0), LivingEntity::isAlive).isEmpty();
                }
            } else if ("waystones".equals(ns) && path.contains("waystone")) {
                waystones++;
                int d = (int) Math.round(Math.sqrt(pos.distSqr(origin)));
                if (d < nearestWsDist) {
                    nearestWsDist = d;
                }
            }
        }
        if (nests > 0) {
            landmarks.add(zh
                    ? "妖兽巢穴×" + nests + "(最近" + nearestNestDist + "m," + (nearestNestGuarded ? "有妖兽守卫" : "无人看守") + ")"
                    : "BeastNest x" + nests + " (" + nearestNestDist + "m)");
        }
        if (waystones > 0) {
            landmarks.add((zh ? "传送石碑(" : "Waystone(") + nearestWsDist + "m)");
        }
        if (foundTower) {
            landmarks.add(zh ? "镇妖塔入口(附近)" : "DemonTowerGate");
        }
        if (foundAstrolabe) {
            landmarks.add(zh ? "气运罗盘(附近)" : "FortuneAstrolabe");
        }
        if (!landmarks.isEmpty()) {
            lines.add((zh ? "[附近奇遇地标] " : "[Nearby Landmarks] ") + String.join("; ", landmarks));
        }

        // C. Storage fullness warning & nearby home chest availability
        int freeMain = XiaoxiangStorageHelper.countFreeMainSlots(companion);
        XiaoxiangStorageHelper.InventoryPool ownPool = XiaoxiangStorageHelper.openPool(companion, level, null, 0);
        int freeBag = ownPool.countFreeStorageBagSlots();
        int homeChests = XiaoxiangStorageHelper.findNearbyChestSources(level, origin, STASH_SCAN_RADIUS).size();
        if (freeMain <= 8 || homeChests > 0) {
            if (zh) {
                lines.add("[存储空间] 背包空位" + freeMain + "格"
                        + (ownPool.hasStorageBag() ? "，储物袋空位" + freeBag + "格" : "，未装备储物袋")
                        + (homeChests > 0 ? "，附近有" + homeChests + "个可归仓箱子(可用 xx:stash 归仓)" : ""));
            } else {
                lines.add("[Storage] mainFree=" + freeMain + ", bagFree=" + freeBag
                        + (homeChests > 0 ? ", nearbyHomeChests=" + homeChests + " (use xx:stash)" : ""));
            }
        }
        return lines;
    }

    // -------------------------------------------------------------------------
    // 3. Action: xx:loot (Explore & Open Reward Chests with 3-Tier Storage)
    // -------------------------------------------------------------------------
    public static void handleLoot(
            CompanionAgent companion,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            companion.showSpeechBubble("离线灵侍暂不支持开战利品箱，切为修仙道友形态即可探宝摸箱！", 130);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        UUID selfId = aiPlayer.getUUID();
        LootRunState st = ACTIVE_LOOT_STATES.computeIfAbsent(selfId, k -> new LootRunState());

        // Compact bag -> Storage Bag first so we always know true remaining capacity
        compactMainBagToStorageBag(aiPlayer, level, false);
        int totalFree = countTotalFreeSlots(aiPlayer, level);
        if (totalFree <= 1) {
            String fullMsg = "我的背包和储物袋都装满啦！先暂停开新箱子防丢宝，回据点靠近箱子会自动归仓存箱（或对我说「存箱子」）。";
            aiPlayer.showSpeechBubble(fullMsg, 150);
            int nowTick = level.getServer().getTickCount();
            if (notifyOwner != null && nowTick >= LAST_FULL_BAG_WARN_TICK.getOrDefault(selfId, 0)) {
                LAST_FULL_BAG_WARN_TICK.put(selfId, nowTick + 1200);
                notifyOwner.sendSystemMessage(Component.literal(
                        "[AI探宝] 「" + aiPlayer.getName().getString() + "」" + fullMsg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            ACTIVE_LOOT_STATES.remove(selfId);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        // Pick or validate current chest target
        if (st.target == null || !isTargetStillValid(aiPlayer, level, st.target)) {
            if (st.chestsOpenedThisRun >= MAX_CHESTS_PER_RUN) {
                ACTIVE_LOOT_STATES.remove(selfId);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
            int scanR = st.chestsOpenedThisRun == 0 ? LOOT_SCAN_RADIUS_XZ : 24;
            st.target = findNearestRewardChest(aiPlayer, level, scanR, LOOT_SCAN_RADIUS_Y, false);
            st.targetStartAge = actionAge;
            if (st.target == null) {
                if (st.chestsOpenedThisRun == 0) {
                    String msg = "周围 28 格内没有发现未开启的奖励箱或遗迹宝箱。";
                    aiPlayer.showSpeechBubble(msg, 120);
                } else {
                    aiPlayer.showSpeechBubble("附近 " + st.chestsOpenedThisRun + " 个奖励箱都已搜刮完毕！", 120);
                }
                ACTIVE_LOOT_STATES.remove(selfId);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
        }

        // Approach the reward chest
        Vec3 dest = st.target.targetVec();
        companion.lookAtPos(dest.x, dest.y, dest.z);
        double distSq = aiPlayer.getEyePosition().distanceToSqr(dest);
        if (distSq > 20.25) {
            if (actionAge - st.targetStartAge > LOOT_PATH_TIMEOUT_TICKS) {
                markVisited(selfId, st.target.visitKey(level));
                st.target = null;
                return;
            }
            companion.setTaskStatusText("探宝摸箱：" + st.target.label());
            if (actionAge % 10 == 0) {
                companion.moveToward(dest.x, dest.y, dest.z, 1.12);
            }
            return;
        }

        // Reached! Open & loot natively!
        aiPlayer.stopMoving();
        RewardTarget opening = st.target;
        markVisited(selfId, opening.visitKey(level));
        st.target = null;

        LootOpenResult result = openAndExtractRewardChest(aiPlayer, level, opening);
        st.chestsOpenedThisRun++;

        if (result.totalItems > 0) {
            aiPlayer.swingAgentHand(InteractionHand.MAIN_HAND);
            aiPlayer.triggerHappy(65);
            level.playSound(null, dest.x, dest.y, dest.z,
                    SoundEvents.CHEST_OPEN, SoundSource.BLOCKS, 0.55F, 1.05F);
            level.sendParticles(ParticleTypes.HAPPY_VILLAGER, dest.x, dest.y + 0.6, dest.z,
                    12, 0.35, 0.35, 0.35, 0.05);

            // Auto-learn books, auto-equip real treasures/storage bags/armor, and compact surplus to storage bag
            String studyMsg = CompanionStudyService.studyInventory(aiPlayer, notifyOwner, false);
            int equippedTreasures = CompanionStudyService.autoEquipRealTreasuresFromBag(aiPlayer);
            aiPlayer.equipBestArmorFromInventory();
            int compacted = compactMainBagToStorageBag(aiPlayer, level, false);

            String posStr = "(" + opening.pos().getX() + "," + opening.pos().getY() + "," + opening.pos().getZ() + ")";
            String lootrNote = opening.isLootr() ? "（Lootr 独立战利品，你的那份仍保留！）" : "";
            String extra = "";
            if (!studyMsg.isBlank()) extra += " · 已当场参悟秘籍";
            if (equippedTreasures > 0) extra += " · 自动穿戴" + equippedTreasures + "件法宝/储物袋";
            if (compacted > 0) extra += " · " + compacted + "件已压缩进储物袋";
            if (result.leftBehind > 0) extra += " · 袋满暂留" + result.leftBehind + "件在箱内";

            String msg = "开启了「" + opening.label() + "」" + posStr + "，收获："
                    + result.summary + extra + lootrNote;
            aiPlayer.showSpeechBubble("摸到宝贝啦！" + result.summary + (opening.isLootr() ? "（你也能再领一份哦！）" : ""), 150);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal(
                        "[AI探宝] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.GOLD));
            }

            // If API leader opened a Lootr chest, invite nearby idle pure-local teammates to claim their own share!
            if (opening.isLootr() && XiaoxiangSquadService.isSquadLeader(aiPlayer)) {
                rallyIdleTeammatesForLootr(aiPlayer, level, notifyOwner);
            }
        } else {
            aiPlayer.showSpeechBubble("打开了「" + opening.label() + "」，里面空空的～", 90);
        }

        // If bag is now full or no more chests nearby, finish cleanly next tick
        if (countTotalFreeSlots(aiPlayer, level) <= 1) {
            ACTIVE_LOOT_STATES.remove(selfId);
            companion.setTaskStatusText("");
            finish.run();
        }
    }

    private record LootOpenResult(int totalItems, int leftBehind, String summary) {
    }

    private static LootOpenResult openAndExtractRewardChest(
            AiPlayerEntity aiPlayer, ServerLevel level, RewardTarget target) {
        XiaoxiangStorageHelper.InventoryPool ownPool = XiaoxiangStorageHelper.openPool(aiPlayer, level, null, 0);
        Map<String, Integer> takenByName = new LinkedHashMap<>();
        int totalTaken = 0;
        int leftBehind = 0;

        try {
            if (target.kind() == ChestKind.LOOTR_BLOCK) {
                BlockState state = level.getBlockState(target.pos());
                BlockHitResult hit = new BlockHitResult(
                        Vec3.atCenterOf(target.pos()), Direction.UP, target.pos(), false);
                AbstractContainerMenu prev = aiPlayer.containerMenu;
                try {
                    state.use(level, aiPlayer, InteractionHand.MAIN_HAND, hit);
                    AbstractContainerMenu opened = aiPlayer.containerMenu;
                    if (opened != null && opened != prev && opened != aiPlayer.inventoryMenu) {
                        Inventory selfInv = aiPlayer.getInventory();
                        for (Slot slot : opened.slots) {
                            if (slot == null || slot.container == selfInv || !slot.hasItem()) {
                                continue;
                            }
                            ItemStack stack = slot.getItem().copy();
                            int before = stack.getCount();
                            ItemStack rem = storeLootIntoOwnStorage(aiPlayer, ownPool, stack);
                            int moved = before - rem.getCount();
                            if (moved > 0) {
                                slot.set(rem.isEmpty() ? ItemStack.EMPTY : rem);
                                slot.setChanged();
                                totalTaken += moved;
                                takenByName.merge(stack.getHoverName().getString(), moved, Integer::sum);
                            }
                            if (!rem.isEmpty()) {
                                leftBehind += rem.getCount();
                            }
                        }
                    }
                } finally {
                    if (aiPlayer.containerMenu != aiPlayer.inventoryMenu) {
                        aiPlayer.closeContainer();
                    }
                }
            } else if (target.kind() == ChestKind.SHARED_REWARD_BLOCK) {
                BlockEntity be = level.getBlockEntity(target.pos());
                if (be instanceof RandomizableContainerBlockEntity rcbe) {
                    rcbe.unpackLootTable(aiPlayer);
                    for (int i = 0; i < rcbe.getContainerSize(); i++) {
                        ItemStack stack = rcbe.getItem(i);
                        if (stack.isEmpty()) {
                            continue;
                        }
                        ItemStack copy = stack.copy();
                        int before = copy.getCount();
                        ItemStack rem = storeLootIntoOwnStorage(aiPlayer, ownPool, copy);
                        int moved = before - rem.getCount();
                        if (moved > 0) {
                            rcbe.setItem(i, rem.isEmpty() ? ItemStack.EMPTY : rem);
                            totalTaken += moved;
                            takenByName.merge(copy.getHoverName().getString(), moved, Integer::sum);
                        }
                        if (!rem.isEmpty()) {
                            leftBehind += rem.getCount();
                        }
                    }
                    rcbe.setChanged();
                }
            } else if (target.cart() != null && target.cart().isAlive()) {
                AbstractMinecartContainer cart = target.cart();
                if (target.kind() == ChestKind.LOOTR_CART) {
                    AbstractContainerMenu prev = aiPlayer.containerMenu;
                    try {
                        cart.interact(aiPlayer, InteractionHand.MAIN_HAND);
                        AbstractContainerMenu opened = aiPlayer.containerMenu;
                        if (opened != null && opened != prev && opened != aiPlayer.inventoryMenu) {
                            Inventory selfInv = aiPlayer.getInventory();
                            for (Slot slot : opened.slots) {
                                if (slot == null || slot.container == selfInv || !slot.hasItem()) {
                                    continue;
                                }
                                ItemStack stack = slot.getItem().copy();
                                int before = stack.getCount();
                                ItemStack rem = storeLootIntoOwnStorage(aiPlayer, ownPool, stack);
                                int moved = before - rem.getCount();
                                if (moved > 0) {
                                    slot.set(rem.isEmpty() ? ItemStack.EMPTY : rem);
                                    slot.setChanged();
                                    totalTaken += moved;
                                    takenByName.merge(stack.getHoverName().getString(), moved, Integer::sum);
                                }
                                if (!rem.isEmpty()) {
                                    leftBehind += rem.getCount();
                                }
                            }
                        }
                    } finally {
                        if (aiPlayer.containerMenu != aiPlayer.inventoryMenu) {
                            aiPlayer.closeContainer();
                        }
                    }
                } else {
                    cart.unpackChestVehicleLootTable(aiPlayer);
                    for (int i = 0; i < cart.getContainerSize(); i++) {
                        ItemStack stack = cart.getItem(i);
                        if (stack.isEmpty()) {
                            continue;
                        }
                        ItemStack copy = stack.copy();
                        int before = copy.getCount();
                        ItemStack rem = storeLootIntoOwnStorage(aiPlayer, ownPool, copy);
                        int moved = before - rem.getCount();
                        if (moved > 0) {
                            cart.setItem(i, rem.isEmpty() ? ItemStack.EMPTY : rem);
                            totalTaken += moved;
                            takenByName.merge(copy.getHoverName().getString(), moved, Integer::sum);
                        }
                        if (!rem.isEmpty()) {
                            leftBehind += rem.getCount();
                        }
                    }
                    cart.setChanged();
                }
            }
        } catch (Throwable ignored) {
        } finally {
            ownPool.flush();
        }

        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> e : takenByName.entrySet()) {
            parts.add(e.getKey() + "×" + e.getValue());
            if (parts.size() >= 5) {
                break;
            }
        }
        if (takenByName.size() > 5) {
            parts.add("等共" + totalTaken + "件");
        }
        return new LootOpenResult(totalTaken, leftBehind, parts.isEmpty() ? "空" : String.join("、", parts));
    }

    /**
     * Stores loot strictly inside the companion's own Tier-1 main inventory or Tier-2 Storage Bag.
     * Returns any leftover stack that did not fit (NEVER drops it on the ground!).
     */
    private static ItemStack storeLootIntoOwnStorage(
            AiPlayerEntity aiPlayer, XiaoxiangStorageHelper.InventoryPool ownPool, ItemStack incoming) {
        if (incoming == null || incoming.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack rem = incoming.copy();
        // Priority 1: Books, treasures, storage bags go to main bag first so auto-study / auto-equip sees them immediately
        boolean priorityMain = isImmediateMainItem(rem);
        if (priorityMain) {
            rem = insertIntoMainInventoryNoDrop(aiPlayer.getInventory(), rem);
            if (!rem.isEmpty() && ownPool.storageBagSource() != null) {
                rem = ownPool.storageBagSource().insertItem(rem);
            }
            return rem;
        }
        // Normal loot: main inventory if >= 4 free slots, else overflow cleanly to Storage Bag first
        if (XiaoxiangStorageHelper.countFreeMainSlots(aiPlayer) >= 4) {
            rem = insertIntoMainInventoryNoDrop(aiPlayer.getInventory(), rem);
        }
        if (!rem.isEmpty() && ownPool.storageBagSource() != null) {
            rem = ownPool.storageBagSource().insertItem(rem);
        }
        if (!rem.isEmpty()) {
            rem = insertIntoMainInventoryNoDrop(aiPlayer.getInventory(), rem);
        }
        return rem;
    }

    private static boolean isImmediateMainItem(ItemStack stack) {
        Item item = stack.getItem();
        return item instanceof TechniqueBookItem
                || item instanceof SpellBookItem
                || item instanceof CustomSpellBookItem
                || item instanceof RefiningBlueprintItem
                || item instanceof RuneInsightItem
                || item instanceof StorageBagItem
                || CompanionStudyService.isGenuineTreasure(stack);
    }

    private static ItemStack insertIntoMainInventoryNoDrop(Inventory inv, ItemStack stack) {
        ItemStack rem = stack.copy();
        // Merge into existing partial stacks first
        for (int i = 0; i < 36 && !rem.isEmpty(); i++) {
            ItemStack cur = inv.getItem(i);
            if (!cur.isEmpty() && ItemStack.isSameItemSameTags(cur, rem)) {
                int max = Math.min(inv.getMaxStackSize(), cur.getMaxStackSize());
                int add = Math.min(rem.getCount(), max - cur.getCount());
                if (add > 0) {
                    cur.grow(add);
                    rem.shrink(add);
                }
            }
        }
        // Place in empty slots
        for (int i = 0; i < 36 && !rem.isEmpty(); i++) {
            if (inv.getItem(i).isEmpty()) {
                inv.setItem(i, rem.copy());
                rem.setCount(0);
            }
        }
        if (rem.getCount() != stack.getCount()) {
            inv.setChanged();
        }
        return rem;
    }

    // -------------------------------------------------------------------------
    // 4. 3-Tier Storage Compaction & Smart Home Chest Stashing (xx:stash)
    // -------------------------------------------------------------------------
    public static int countTotalFreeSlots(AiPlayerEntity aiPlayer, ServerLevel level) {
        int freeMain = XiaoxiangStorageHelper.countFreeMainSlots(aiPlayer);
        XiaoxiangStorageHelper.InventoryPool ownPool = XiaoxiangStorageHelper.openPool(aiPlayer, level, null, 0);
        return freeMain + ownPool.countFreeStorageBagSlots();
    }

    /**
     * Tier 1 -> Tier 2: Moves non-essential surplus stacks from main 36-slot inventory into
     * the companion's equipped Xiaoxiang Storage Bag when main space gets tight (or forced).
     */
    public static int compactMainBagToStorageBag(AiPlayerEntity aiPlayer, ServerLevel level, boolean force) {
        if (aiPlayer == null || level == null || !aiPlayer.isAlive()) {
            return 0;
        }
        int freeMain = XiaoxiangStorageHelper.countFreeMainSlots(aiPlayer);
        if (!force && freeMain > 5) {
            return 0;
        }
        XiaoxiangStorageHelper.InventoryPool ownPool = XiaoxiangStorageHelper.openPool(aiPlayer, level, null, 0);
        XiaoxiangStorageHelper.ItemSource bag = ownPool.storageBagSource();
        if (bag == null || ownPool.countFreeStorageBagSlots() <= 0) {
            return 0;
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        Inventory inv = aiPlayer.getInventory();
        KeepTracker keep = new KeepTracker();
        int movedItems = 0;

        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty() || shouldKeepInMainBag(s, data, keep)) {
                continue;
            }
            int before = s.getCount();
            ItemStack rem = bag.insertItem(s.copy());
            int moved = before - rem.getCount();
            if (moved > 0) {
                inv.setItem(i, rem.isEmpty() ? ItemStack.EMPTY : rem);
                movedItems += moved;
            }
        }
        if (movedItems > 0) {
            ownPool.flush();
        }
        return movedItems;
    }

    /**
     * Tier 1 + Tier 2 -> Tier 3: Smartly deposits surplus loot into nearby home chests/barrels/IronChests/StorageCore.
     * Pass 1 merges into chests already holding the same item type; Pass 2 uses remaining empty slots.
     */
    public static void handleStash(
            CompanionAgent companion,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        String msg = executeHomeStash(companion, level, notifyOwner, true);
        if (!msg.isBlank()) {
            companion.showSpeechBubble(msg, 150);
        }
        companion.setTaskStatusText("");
        finish.run();
    }

    /**
     * Periodic background storage hygiene (called every ~30s):
     * - Compacts main bag -> equipped Storage Bag whenever main bag <= 5 free slots.
     * - Auto-stashes into home chests when inside a Protected Base Zone (or near home chests with <= 6 free slots).
     */
    public static void tryAutoCompactAndStash(
            AiPlayerEntity aiPlayer, ServerLevel level, ServerPlayer owner, int nowTick) {
        if (aiPlayer == null || level == null || !aiPlayer.isAlive()) {
            return;
        }
        compactMainBagToStorageBag(aiPlayer, level, false);

        UUID id = aiPlayer.getUUID();
        if (nowTick < LAST_AUTO_STASH_TICK.getOrDefault(id, 0)) {
            return;
        }
        int freeMain = XiaoxiangStorageHelper.countFreeMainSlots(aiPlayer);
        boolean inBase = ProtectedBlockStore.findZoneContaining(level, aiPlayer.blockPosition()) != null;
        if (!inBase && freeMain > 6) {
            return;
        }
        if (inBase && freeMain > 14) {
            // Even in base, only auto-stash if bag has accumulated plenty of loot or storage bag has items
            XiaoxiangStorageHelper.InventoryPool own = XiaoxiangStorageHelper.openPool(aiPlayer, level, null, 0);
            if (!own.hasStorageBag() || own.countFreeStorageBagSlots() >= own.storageBagSource().slotCount() - 4) {
                return;
            }
        }
        List<XiaoxiangStorageHelper.ItemSource> chests =
                XiaoxiangStorageHelper.findNearbyChestSources(level, aiPlayer.blockPosition(), STASH_SCAN_RADIUS);
        if (chests.isEmpty()) {
            return;
        }
        LAST_AUTO_STASH_TICK.put(id, nowTick + AUTO_STASH_COOLDOWN_TICKS);
        executeHomeStash(aiPlayer, level, owner, false);
    }

    public static String executeHomeStash(
            CompanionAgent companion, ServerLevel level, ServerPlayer notifyOwner, boolean manualTrigger) {
        if (companion == null || level == null) {
            return "";
        }
        LivingEntity actor = companion.asEntity();
        XiaoxiangStorageHelper.InventoryPool pool =
                XiaoxiangStorageHelper.openPool(companion, level, actor.blockPosition(), STASH_SCAN_RADIUS);
        List<XiaoxiangStorageHelper.ItemSource> homeChests = pool.worldChestSources();
        if (homeChests.isEmpty()) {
            if (manualTrigger) {
                String msg = "附近 10 格内没有可归仓的家用箱子/木桶/储物阵核（已自动跳过野外奖励箱与丹炉）。";
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal(
                            "[AI归仓] 「" + actor.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.YELLOW));
                }
                return msg;
            }
            return "";
        }

        CultivationData data = actor instanceof AiPlayerEntity ap
                ? CultivationCapability.get((Player) ap).orElse(null)
                : null;
        KeepTracker keep = new KeepTracker();
        int depositedItems = 0;
        int matchedSortedItems = 0;

        // 1. Deposit surplus from main inventory
        Container mainInv = companion.storageInventory();
        int mainSize = Math.min(companion.mainInventorySize(), mainInv.getContainerSize());
        for (int i = 0; i < mainSize; i++) {
            ItemStack s = mainInv.getItem(i);
            if (s.isEmpty() || shouldKeepInMainBag(s, data, keep)) {
                continue;
            }
            DepositResult dr = depositToHomeChestsSmart(homeChests, s);
            if (dr.moved > 0) {
                mainInv.setItem(i, dr.remainder.isEmpty() ? ItemStack.EMPTY : dr.remainder);
                depositedItems += dr.moved;
                matchedSortedItems += dr.matchedMoved;
            }
        }

        // 2. Deposit surplus from equipped Storage Bag as well!
        XiaoxiangStorageHelper.ItemSource bag = pool.storageBagSource();
        if (bag != null) {
            int bagSlots = bag.slotCount();
            for (int i = 0; i < bagSlots; i++) {
                ItemStack s = bag.peekSlot(i);
                if (s.isEmpty() || shouldKeepInMainBag(s, data, keep)) {
                    continue;
                }
                // Extract exact matching stack from bag, deposit into home chests, put any overflow back
                List<ItemStack> extracted = bag.extractMatching(st -> ItemStack.isSameItemSameTags(st, s), s.getCount());
                for (ItemStack moving : extracted) {
                    if (moving.isEmpty()) {
                        continue;
                    }
                    DepositResult dr = depositToHomeChestsSmart(homeChests, moving);
                    depositedItems += dr.moved;
                    matchedSortedItems += dr.matchedMoved;
                    if (!dr.remainder.isEmpty()) {
                        bag.insertItem(dr.remainder);
                    }
                }
            }
        }

        pool.flush();

        if (depositedItems > 0) {
            int freeMainNow = XiaoxiangStorageHelper.countFreeMainSlots(companion);
            int freeBagNow = pool.countFreeStorageBagSlots();
            String msg = "已将 " + depositedItems + " 件战利品归仓存入附近 " + homeChests.size() + " 个箱子"
                    + (matchedSortedItems > 0 ? "（其中 " + matchedSortedItems + " 件已按同类自动归类）" : "")
                    + "！当前主包空位 " + freeMainNow + "/36"
                    + (pool.hasStorageBag() ? "，储物袋空位 " + freeBagNow : "") + "。";
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal(
                        "[AI归仓] 「" + actor.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.GREEN));
            }
            return msg;
        }
        if (manualTrigger) {
            String msg = "背包里目前都是随身必需品（武器/丹药/食物/灵石/蒲团），或附近箱子已满，无需归仓。";
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal(
                        "[AI归仓] 「" + actor.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.GRAY));
            }
            return msg;
        }
        return "";
    }

    private record DepositResult(int moved, int matchedMoved, ItemStack remainder) {
    }

    private static DepositResult depositToHomeChestsSmart(
            List<XiaoxiangStorageHelper.ItemSource> chests, ItemStack stack) {
        ItemStack rem = stack.copy();
        int totalBefore = rem.getCount();
        int matchedMoved = 0;

        // Pass 1: chests that ALREADY contain the same item (smart category sorting!)
        for (XiaoxiangStorageHelper.ItemSource chest : chests) {
            if (rem.isEmpty()) {
                break;
            }
            if (XiaoxiangStorageHelper.InventoryPool.sourceContainsItem(chest, rem)) {
                int before = rem.getCount();
                rem = chest.insertItem(rem);
                matchedMoved += (before - rem.getCount());
            }
        }
        // Pass 2: any home chest with free slots
        for (XiaoxiangStorageHelper.ItemSource chest : chests) {
            if (rem.isEmpty()) {
                break;
            }
            rem = chest.insertItem(rem);
        }
        return new DepositResult(totalBefore - rem.getCount(), matchedMoved, rem);
    }

    private static final class KeepTracker {
        boolean keptSword;
        boolean keptPickaxe;
        boolean keptAxe;
        int keptStoneStacks;
        int keptFoodStacks;
    }

    private static boolean shouldKeepInMainBag(ItemStack stack, CultivationData data, KeepTracker keep) {
        if (stack == null || stack.isEmpty()) {
            return true;
        }
        Item item = stack.getItem();
        // Always keep breakthrough/sect essentials, storage bags, cushions, and unlearned books
        if (item instanceof SectTokenItem
                || item instanceof StorageBagItem
                || item instanceof ProgressionPillItem) {
            return true;
        }
        if (item instanceof BlockItem bi && bi.getBlock() instanceof CushionBlock) {
            return true;
        }
        if (item instanceof TechniqueBookItem tb && (data == null || !data.getLearnedTechniques().contains(tb.technique().id()))) {
            return true;
        }
        if (item instanceof SpellBookItem sb && (data == null || !data.hasSpell(sb.spell()))) {
            return true;
        }
        if (item instanceof CustomSpellBookItem || item instanceof RefiningBlueprintItem || item instanceof RuneInsightItem) {
            return true;
        }
        // Keep 1 stack of Spirit Stones handy for trading / furnaces
        if (item instanceof SpiritStoneItem) {
            if (keep.keptStoneStacks < 1) {
                keep.keptStoneStacks++;
                return true;
            }
            return false;
        }
        // Keep up to 2 stacks of food / healing pills
        if (stack.isEdible() || isHealingPill(stack)) {
            if (keep.keptFoodStacks < 2) {
                keep.keptFoodStacks++;
                return true;
            }
            return false;
        }
        // Keep 1 best sword / cultivation weapon, 1 pickaxe, 1 axe
        if (CompanionStudyService.isGenuineTreasure(stack) || item instanceof SwordItem) {
            if (!keep.keptSword) {
                keep.keptSword = true;
                return true;
            }
            return false;
        }
        if (item instanceof PickaxeItem) {
            if (!keep.keptPickaxe) {
                keep.keptPickaxe = true;
                return true;
            }
            return false;
        }
        if (item instanceof AxeItem) {
            if (!keep.keptAxe) {
                keep.keptAxe = true;
                return true;
            }
            return false;
        }
        // Surplus armor/blocks/ores/herbs/drops are safe to compress & stash!
        if (item instanceof ArmorItem) {
            return false;
        }
        return false;
    }

    private static boolean isHealingPill(ItemStack stack) {
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (key == null) {
            return false;
        }
        String p = key.getPath().toLowerCase(Locale.ROOT);
        return (p.contains("pill") || p.contains("dan"))
                && (p.contains("heal") || p.contains("life") || p.contains("blood")
                        || p.contains("hui") || p.contains("liao") || p.contains("recovery") || p.contains("qi"));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private static void rallyIdleTeammatesForLootr(
            AiPlayerEntity leader, ServerLevel level, ServerPlayer owner) {
        if (!CompanionRosterStore.isSquadAutoDispatch() || owner == null) {
            return;
        }
        MinecraftServer server = level.getServer();
        UUID leaderId = leader.getUUID();
        for (CompanionAgent mate : CultivationCompanionGuards.findAllOwnedCompanions(server, owner.getUUID())) {
            LivingEntity mActor = mate.asEntity();
            if (mActor.getUUID().equals(leaderId) || !mActor.isAlive() || mActor.level() != level) {
                continue;
            }
            if (!(mate instanceof AiPlayerEntity map) || !CompanionRosterStore.isApiDisabled(map.apiSlotId())) {
                continue;
            }
            if (mActor.distanceToSqr(leader) > 576.0 || countTotalFreeSlots(map, level) <= 2) {
                continue;
            }
            AiActionCommand cur = map.action();
            boolean idle = cur == null
                    || cur.type() == AiActionCommand.ActionType.FOLLOW_PLAYER
                    || cur.type() == AiActionCommand.ActionType.REST_IDLE
                    || cur.type() == AiActionCommand.ActionType.CHAT_ONLY;
            if (idle) {
                map.assign(AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:loot"));
                map.showSpeechBubble("收到「" + leader.getName().getString() + "」报信！我也来领一份 Lootr 宝箱！", 110);
            }
        }
    }

    private static boolean isTargetStillValid(AiPlayerEntity aiPlayer, ServerLevel level, RewardTarget target) {
        if (target == null) {
            return false;
        }
        if (target.cart() != null) {
            return target.cart().isAlive() && !target.cart().isRemoved();
        }
        if (!level.isLoaded(target.pos())) {
            return false;
        }
        BlockEntity be = level.getBlockEntity(target.pos());
        if (target.kind() == ChestKind.LOOTR_BLOCK) {
            return be != null && isLootrObject(be) && !hasLootrOpenedBy(be, aiPlayer.getUUID());
        }
        return be instanceof RandomizableContainerBlockEntity && isWildRewardChestBlockEntity(be);
    }

    private static void markVisited(UUID companionId, String key) {
        VISITED_CHESTS.computeIfAbsent(companionId, k -> ConcurrentHashMap.newKeySet()).add(key);
    }

    private static String cardinalDir(BlockPos from, BlockPos to, boolean zh) {
        int dx = to.getX() - from.getX();
        int dz = to.getZ() - from.getZ();
        if (Math.abs(dx) <= 2 && Math.abs(dz) <= 2) {
            return zh ? "身旁" : "nearby";
        }
        String ns = dz < -2 ? (zh ? "北" : "N") : (dz > 2 ? (zh ? "南" : "S") : "");
        String ew = dx > 2 ? (zh ? "东" : "E") : (dx < -2 ? (zh ? "西" : "W") : "");
        return ew + ns;
    }

    private static ServerPlayer resolveOwner(CompanionAgent companion, ServerPlayer explicit) {
        if (explicit != null && !(explicit instanceof AiPlayerEntity)) {
            return explicit;
        }
        if (companion instanceof AiPlayerEntity ap && ap.ownerId() != null && ap.getServer() != null) {
            ServerPlayer sp = ap.getServer().getPlayerList().getPlayer(ap.ownerId());
            if (sp != null && !(sp instanceof AiPlayerEntity)) {
                return sp;
            }
        }
        return null;
    }
}
