package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.llm.SurvivalGoalPlanner;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.item.ShovelItem;
import net.minecraft.world.item.SwordItem;

/**
 * Replaces aicompanion's hardcoded vanilla MC early-game survival planner ("chop 6 logs -> wood axe ->
 * hunt pigs -> build shelter") with a genuine 洪荒修仙录 cultivation & treasure-hunting brain:
 * 1) Reward chest exploration (`xx:loot` for Lootr & wild structure chests)
 * 2) 3-tier storage & base auto-stash (`xx:stash` when bags are full near home chests)
 * 3) Realm breakthrough, cushion meditation, spirit herb harvesting, sect tasks & book shopping
 * 4) Escorting & guarding the human teammate across overworld & secret realms
 * 5) Blocking redundant wooden-tool craft loops when companion already owns tools/treasures.
 */
public final class XiaoxiangGoalPlanner {
    private static final String AUTONOMOUS_PROMPT_ZH =
            "这是你的《洪荒修仙录》自主修仙回合。你是修仙道友，不是原版MC伐木工——严禁反复砍树、重复合成木斧木剑或满地找蘑菇打动物。"
                    + "请结合感官里的 [修仙状态]、[附近未开奖励箱]、[附近奇遇地标]、[存储空间]、[周围修仙设施]、[小队成员状态] 与 [敌怪威胁] 自主决策：\n"
                    + "1) 若发现 [附近未开奖励箱] 且背包/储物袋有空位，优先执行 xx:loot 探宝摸箱；\n"
                    + "2) 若背包空位紧张且附近有家用箱子，优先执行 xx:stash 归仓存箱；\n"
                    + "3) 若身处据点或附近有空闲蒲团/成熟灵草/宗门任务板，优先 xx:meditate 打坐修炼、xx:breakthrough 渡劫突破、xx:farm 收灵草、xx:sect_task 做宗门任务或 xx:sect_shop 淘书；\n"
                    + "4) 随道友跑图或身处秘境/异界时优先跟随护道(FOLLOW_PLAYER/DEFEND_PLAYER)，遇强敌绝不送死；\n"
                    + "5) 若你是API队长且自动排班为开，可顺手用 xx:squad:... 指挥空闲纯本地队友一起摸Lootr箱或打坐。\n"
                    + "重要：只有发现新宝箱/奇遇、完成突破或需要协作时才简短开口；延续常规行动时 replyText 必须留空 \"\"，绝不刷屏废话。";

    private static final String AUTONOMOUS_PROMPT_EN =
            "This is your autonomous cultivation turn in Xiaoxiang Cultivation World. You are a cultivator—NEVER loop chopping logs, crafting duplicate wooden axes/swords, or wandering off for random pigs/mushrooms. "
                    + "Prioritize: 1) xx:loot for nearby unopened Lootr/ruin reward chests when storage has space; "
                    + "2) xx:stash when bags are nearly full near home chests; "
                    + "3) xx:breakthrough, xx:meditate on Qi cushions, xx:farm ripe spirit herbs, xx:sect_task, or xx:sect_shop at base; "
                    + "4) FOLLOW_PLAYER / DEFEND_PLAYER while travelling or in secret realms. "
                    + "Leave replyText \"\" unless reporting a genuine new discovery or coordination.";

    private XiaoxiangGoalPlanner() {
    }

    public static String cultivationAutonomousPrompt(String originalInput) {
        boolean en = originalInput != null && originalInput.startsWith("This is your autonomous");
        return en ? AUTONOMOUS_PROMPT_EN : AUTONOMOUS_PROMPT_ZH;
    }

    /**
     * Removes vanilla MC wood/stone-tool progression rule lines from the base system prompt
     * so the LLM is never pulled back into chopping 6 logs / upgrading wooden tools.
     */
    public static String sanitizeSystemPromptForCultivation(String baseSystem, boolean zh) {
        if (baseSystem == null || baseSystem.isBlank()) {
            return "";
        }
        StringBuilder out = new StringBuilder(baseSystem.length());
        for (String line : baseSystem.split("\n")) {
            String low = line.toLowerCase(Locale.ROOT);
            if (low.contains("upgrade_tools")
                    || low.contains("standard early progression")
                    || line.contains("前期进度")
                    || line.contains("先砍")
                    || line.contains("木镐")
                    || line.contains("烧铁")) {
                continue;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(line);
        }
        return out.toString();
    }

    /**
     * Replaces vanilla SurvivalGoalPlanner.assess(Snapshot) with cultivation-first stage assessment.
     */
    public static SurvivalGoalPlanner.Assessment assessForCompanion(
            CompanionAgent companion, SurvivalGoalPlanner.Snapshot baseSnapshot) {
        if (companion == null) {
            return SurvivalGoalPlanner.assess(baseSnapshot);
        }
        LivingEntity actor = companion.asEntity();
        if (!(actor.level() instanceof ServerLevel level)) {
            return SurvivalGoalPlanner.assess(baseSnapshot);
        }

        BlockPos pos = actor.blockPosition();
        int freeMain = XiaoxiangStorageHelper.countFreeMainSlots(companion);
        int totalFree = actor instanceof AiPlayerEntity ap
                ? XiaoxiangLootAndStashService.countTotalFreeSlots(ap, level)
                : freeMain;
        int homeChests = XiaoxiangStorageHelper.findNearbyChestSources(level, pos, 10).size();

        // 1. Bags nearly full near home chests -> Stash loot first!
        if (freeMain <= 4 && homeChests > 0) {
            AiActionCommand next = AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:stash");
            return new SurvivalGoalPlanner.Assessment(
                    SurvivalGoalPlanner.Stage.STAGE_5_EXPLORE_AND_ADVENTURE,
                    "修仙归仓期：背包快满且附近有 " + homeChests + " 个家用箱子，建议先执行 xx:stash 分类归仓！",
                    "Cultivation Stash: Bags nearly full near home chests—run xx:stash.",
                    next,
                    List.of(AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER)));
        }

        // 2. Unopened reward chest nearby (Lootr or wild ruin chest) & bag has space -> Loot it!
        if (actor instanceof AiPlayerEntity ap && totalFree > 2) {
            XiaoxiangLootAndStashService.RewardTarget chest = XiaoxiangLootAndStashService.findNearestRewardChest(
                    ap, level, XiaoxiangLootAndStashService.LOOT_SCAN_RADIUS_XZ, 8, false);
            if (chest != null) {
                int dist = (int) Math.round(Math.sqrt(chest.distSq()));
                AiActionCommand next = AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:loot");
                return new SurvivalGoalPlanner.Assessment(
                        SurvivalGoalPlanner.Stage.STAGE_5_EXPLORE_AND_ADVENTURE,
                        "修仙探宝期：周围 " + dist + " 格发现未开启的「" + chest.label() + "」，优先执行 xx:loot 摸箱探宝（绝不合木工具）！",
                        "Treasure Hunting: Unopened " + chest.label() + " " + dist + "m away—run xx:loot.",
                        next,
                        List.of(AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER)));
            }
        }

        // 3. Breakthrough ready & not deferring for sedimentation
        if (actor instanceof AiPlayerEntity ap) {
            CultivationData data = CultivationCapability.get((Player) ap).orElse(null);
            if (data != null && !data.isSoulState()) {
                String realm = CultivationCompanionGuards.formatRealmSummary(data);
                if (data.canBreakthrough()
                        && !XiaoxiangZhenyuanService.shouldDeferAutoBreakthroughForSediment(ap, data)
                        && XiaoxiangActionHandler.describeBreakthroughBlocker(ap, data).isEmpty()) {
                    AiActionCommand next = AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:breakthrough");
                    return new SurvivalGoalPlanner.Assessment(
                            SurvivalGoalPlanner.Stage.STAGE_5_EXPLORE_AND_ADVENTURE,
                            "破境冲刺期（" + realm + "修为圆满）：条件已就绪，优先 xx:breakthrough 坐蒲团突破！",
                            "Breakthrough Ready (" + realm + "): attempt xx:breakthrough.",
                            next,
                            List.of(AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:meditate")));
                }

                // 4. Ripe spirit herbs nearby
                BlockPos matureCrop = XiaoxiangFarmAndSectService.findNextMatureCrop(level, pos, "");
                if (matureCrop != null) {
                    AiActionCommand next = AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:farm");
                    return new SurvivalGoalPlanner.Assessment(
                            SurvivalGoalPlanner.Stage.STAGE_5_EXPLORE_AND_ADVENTURE,
                            "灵田采药期（" + realm + "）：附近有成熟灵草/作物，建议执行 xx:farm 采收补种。",
                            "Spirit Herb Harvest (" + realm + "): mature crops nearby—run xx:farm.",
                            next,
                            List.of(AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:meditate")));
                }

                // 5. Safe base / free Qi cushion nearby -> Meditate & grow
                BlockPos cushion = XiaoxiangActionHandler.findBestQiCushion(level, pos, ap, 14, 5);
                boolean inBase = ProtectedBlockStore.findZoneContaining(level, pos) != null;
                if (cushion != null || inBase) {
                    AiActionCommand next = AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:meditate");
                    return new SurvivalGoalPlanner.Assessment(
                            SurvivalGoalPlanner.Stage.STAGE_5_EXPLORE_AND_ADVENTURE,
                            "据点修炼期（" + realm + "）：周围有安全据点/灵气蒲团，适合 xx:meditate 打坐吐纳、宗门任务或炼丹炼器。",
                            "Base Cultivation (" + realm + "): safe base/cushion nearby—meditate or do sect/alchemy chores.",
                            next,
                            List.of(AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER)));
                }

                // 6. Exploring / travelling with owner
                return new SurvivalGoalPlanner.Assessment(
                        SurvivalGoalPlanner.Stage.STAGE_5_EXPLORE_AND_ADVENTURE,
                        "洪荒游历期（" + realm + "）：紧随道友探索护道，主动留意沿途未开奖励箱、灵草、散修与妖兽巢穴（切勿反复砍树合木工具）。",
                        "Cultivation Adventure (" + realm + "): escort teammate and watch for reward chests, herbs, and traders.",
                        AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER),
                        List.of());
            }
        }

        // Offline maid or non-initialized fallback: still avoid vanilla wood-tool obsession
        return new SurvivalGoalPlanner.Assessment(
                SurvivalGoalPlanner.Stage.STAGE_5_EXPLORE_AND_ADVENTURE,
                "修仙护道期：跟随道友探索护卫，留意周围灵草与箱子。",
                "Cultivation Escort: follow and guard teammate.",
                AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER),
                List.of());
    }

    public static AiActionCommand nextCultivationStep(CompanionAgent companion, ServerLevel level) {
        if (companion == null || level == null) {
            return AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER);
        }
        SurvivalGoalPlanner.Snapshot snap = companion.buildSurvivalSnapshot(level);
        return assessForCompanion(companion, snap).recommendedNextAction();
    }

    /**
     * Permanently prevents the repetitive vanilla "craft wooden axe & wooden sword 3 times in a row" loop:
     * if the companion already owns ANY axe/sword/pickaxe (or any genuine Xiaoxiang treasure weapon),
     * redundant wooden-tool / upgrade_tools craft attempts are blocked cleanly.
     */
    public static boolean shouldBlockRedundantToolCraft(CompanionAgent companion, String rawTarget) {
        if (companion == null || rawTarget == null || rawTarget.isBlank()) {
            return false;
        }
        String norm = rawTarget.strip().toLowerCase(Locale.ROOT);
        boolean isUpgradeTools = norm.equals("upgrade_tools") || norm.equals("upgrade") || norm.equals("tools")
                || norm.contains("升级工具") || norm.contains("合工具") || norm.contains("做工具");
        boolean isWoodAxe = norm.contains("wooden_axe") || norm.equals("木斧") || norm.equals("木斧头");
        boolean isWoodSword = norm.contains("wooden_sword") || norm.equals("木剑");
        boolean isWoodPick = norm.contains("wooden_pickaxe") || norm.equals("木镐");
        boolean isWoodOther = norm.contains("wooden_shovel") || norm.contains("wooden_hoe")
                || norm.equals("木铲") || norm.equals("木锹") || norm.equals("木锄");

        if (!isUpgradeTools && !isWoodAxe && !isWoodSword && !isWoodPick && !isWoodOther) {
            return false;
        }

        boolean hasSwordOrTreasure = false;
        boolean hasAxe = false;
        boolean hasPick = false;
        boolean hasAnyOtherTool = false;

        LivingEntity actor = companion.asEntity();
        ItemStack main = actor.getMainHandItem();
        if (isCombatWeapon(main)) hasSwordOrTreasure = true;
        if (main.getItem() instanceof AxeItem) hasAxe = true;
        if (main.getItem() instanceof PickaxeItem) hasPick = true;

        Container inv = companion.storageInventory();
        int size = Math.min(companion.mainInventorySize(), inv.getContainerSize());
        for (int i = 0; i < size; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            Item it = s.getItem();
            if (isCombatWeapon(s)) hasSwordOrTreasure = true;
            if (it instanceof AxeItem) hasAxe = true;
            if (it instanceof PickaxeItem) hasPick = true;
            if (it instanceof ShovelItem || it instanceof HoeItem) hasAnyOtherTool = true;
        }
        if (actor instanceof AiPlayerEntity ap) {
            CultivationData data = CultivationCapability.get((Player) ap).orElse(null);
            if (data != null) {
                for (int i = 0; i < 4; i++) {
                    if (isCombatWeapon(data.getEquipmentSlot(i))) {
                        hasSwordOrTreasure = true;
                    }
                }
                if (isCombatWeapon(data.getNatalTreasure())) {
                    hasSwordOrTreasure = true;
                }
            }
        }

        if (isWoodSword) return hasSwordOrTreasure;
        if (isWoodAxe) return hasAxe || hasSwordOrTreasure;
        if (isWoodPick) return hasPick;
        if (isWoodOther) return hasAnyOtherTool || hasPick;
        // upgrade_tools: block if companion already has a weapon OR a pickaxe (don't keep making wooden junk)
        return hasSwordOrTreasure || hasPick || hasAxe;
    }

    private static boolean isCombatWeapon(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        return CompanionStudyService.isGenuineTreasure(stack) || stack.getItem() instanceof SwordItem;
    }
}
