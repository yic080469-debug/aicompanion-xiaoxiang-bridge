package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.util.AiLocale;
import com.xiaoxiang.cultivation.block.refining.RefiningCoreBlockEntity;
import com.xiaoxiang.cultivation.block.refining.RefiningFurnaceStructure;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.ItemTier;
import com.xiaoxiang.cultivation.cultivation.refining.RefiningKnowledgeService;
import com.xiaoxiang.cultivation.cultivation.refining.RefiningOutcomeProfile;
import com.xiaoxiang.cultivation.cultivation.refining.RefiningRank;
import com.xiaoxiang.cultivation.cultivation.refining.RefiningRecipe;
import com.xiaoxiang.cultivation.cultivation.refining.RefiningRecipes;
import com.xiaoxiang.cultivation.cultivation.technique.TechniqueBonusHelper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Full continuous Refining Furnace tending for AI companions:
 * - {@code xx:forge} / {@code xx:forge:<item>} / {@code xx:forge:collect}
 * - Auto-completes incomplete furnace structure from bag
 * - Pulls Spirit Stones & materials from companion bag + equipped Storage Bag + nearby 8-block chests
 * - Verifies blueprint knowledge ({@link RefiningKnowledgeService#canUse}) and {@link RefiningRank}
 * - Tends live refining progress, collects outputs (overflowing to nearby chests), and auto-starts next batch!
 */
public final class XiaoxiangRefiningService {
    private static final int SEARCH_RADIUS_XZ = 16;
    private static final int SEARCH_RADIUS_Y = 6;
    private static final Map<UUID, ForgeState> STATES = new ConcurrentHashMap<>();

    private static final class ForgeState {
        BlockPos corePos;
        boolean reached;
        boolean waiting;
        int batchesStarted;
        int totalCollected;
        int lastStatusTick;
        String activeRecipeName;
    }

    private XiaoxiangRefiningService() {
    }

    public static void clearState(CompanionAgent companion) {
        if (companion != null) {
            STATES.remove(companion.asEntity().getUUID());
        }
    }

    public static void handleForge(
            CompanionAgent companion,
            String arg,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        boolean collectOnly = "collect".equalsIgnoreCase(arg);
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        ForgeState st = STATES.computeIfAbsent(companion.asEntity().getUUID(), ignored -> new ForgeState());

        if (st.corePos == null) {
            st.corePos = findNearestRefiningCore(level, companion);
            if (st.corePos == null) {
                String msg = AiLocale.tr(zh, "附近 16 格内没找到炼器炉核心，请先放好炼器炉或带我过去！", "No Refining Furnace Core found within 16 blocks!");
                companion.showSpeechBubble(msg, 140);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI炼器] 「" + companion.asEntity().getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.YELLOW));
                }
                clearState(companion);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
        }

        BlockEntity be = level.getBlockEntity(st.corePos);
        if (!(be instanceof RefiningCoreBlockEntity core)) {
            clearState(companion);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        Vec3 center = Vec3.atCenterOf(st.corePos);
        LivingEntity actor = companion.asEntity();
        companion.lookAtPos(center.x, center.y, center.z);
        if (!st.reached) {
            if (actor.getEyePosition().distanceToSqr(center) > 16.0) {
                if (actionAge > 320) {
                    companion.stopMoving();
                    companion.showSpeechBubble("走不到炼器炉旁边，我先停下来等你～", 120);
                    clearState(companion);
                    companion.setTaskStatusText("");
                    finish.run();
                    return;
                }
                companion.setTaskStatusText(AiLocale.tr(zh, "前往炼器炉…", "Walking to Refining Furnace…"));
                if (actionAge % 10 == 0) {
                    companion.moveToward(center.x, st.corePos.getY(), center.z, 1.08);
                }
                return;
            }
            companion.stopMoving();
            st.reached = true;
        } else if (actor.getEyePosition().distanceToSqr(center) > 25.0) {
            if (actionAge % 15 == 0) {
                companion.moveToward(center.x, st.corePos.getY(), center.z, 1.05);
            }
            return;
        } else {
            companion.stopMoving();
        }

        // Auto-complete incomplete furnace structure if materials are in bag
        if (!RefiningFurnaceStructure.isComplete(level, st.corePos)) {
            int placed = XiaoxiangActionHandler.tryAutoCompleteFurnace(companion, level, st.corePos, false);
            if (!RefiningFurnaceStructure.isComplete(level, st.corePos)) {
                String msg = placed > 0
                        ? "我补了 " + placed + " 块炼器炉方块，但材料还不够搭完炼器炉。"
                        : "这座炼器炉结构还不完整，需要补齐外围方块后才能炼器。";
                companion.showSpeechBubble(msg, 150);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI炼器] 「" + actor.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.YELLOW));
                }
                clearState(companion);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
        }

        XiaoxiangStorageHelper.InventoryPool pool = XiaoxiangStorageHelper.openPool(companion, level, st.corePos, 8);

        // If furnace is crafting: stay beside it and tend live progress!
        if (core.isCrafting()) {
            int total = Math.max(1, core.getCraftingTotalTicks());
            int pct = Math.min(100, (core.getCraftingTicks() * 100) / total);
            if (collectOnly) {
                CollectResult col = collectRefiningOutputs(core, pool);
                String msg = "炼器炉正在锻造中（进度 " + pct + "%）" + (col.total > 0 ? "，先收了 " + col.summary + "！" : "，成器后再取！");
                companion.showSpeechBubble(msg, 140);
                clearState(companion);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
            st.waiting = true;
            if (actionAge - st.lastStatusTick >= 20 || st.lastStatusTick == 0) {
                st.lastStatusTick = actionAge;
                String label = st.activeRecipeName != null && !st.activeRecipeName.isEmpty() ? st.activeRecipeName : "法宝";
                String batchTag = st.batchesStarted > 0 ? "（第" + st.batchesStarted + "炉）" : "";
                companion.setTaskStatusText("守炉炼器：" + label + " " + pct + "%" + batchTag);
                if (actionAge % 80 == 0) {
                    companion.swingAgentHand(InteractionHand.MAIN_HAND);
                }
            }
            return;
        }

        // Furnace idle: collect finished outputs first!
        CollectResult col = collectRefiningOutputs(core, pool);
        if (col.total > 0) {
            st.totalCollected += col.total;
            if (st.waiting) {
                String rankNote = "";
                if (companion instanceof AiPlayerEntity ap) {
                    rankNote = CultivationCapability.get((Player) ap)
                            .map(d -> " | 炼器:" + d.getRefiningRank().displayName().getString())
                            .orElse("");
                }
                String chestNote = col.toChest > 0 ? "（其中 " + col.toChest + " 件已存入附近箱子）" : "";
                String doneMsg = "第 " + Math.max(1, st.batchesStarted) + " 炉成器出炉！收得 " + col.summary + chestNote + rankNote;
                companion.showSpeechBubble(doneMsg, 150);
                companion.triggerHappy(65);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI炼器] 「" + actor.getName().getString() + "」" + doneMsg)
                            .withStyle(ChatFormatting.GOLD));
                }
            }
        }
        st.waiting = false;

        if (collectOnly) {
            String msg = col.total > 0 ? "已从炼器炉取出 " + col.summary + "！" : "炼器炉输出格里暂时没有成品。";
            companion.showSpeechBubble(msg, 140);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI炼器] 「" + actor.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.AQUA));
            }
            clearState(companion);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        ServerPlayer crafter = companion instanceof AiPlayerEntity ap ? ap : owner;
        RefiningRank rank = crafter != null
                ? CultivationCapability.get((Player) crafter).map(CultivationData::getRefiningRank).orElse(RefiningRank.APPRENTICE)
                : RefiningRank.APPRENTICE;

        // Top up baseline Qi from bag + storage bag + nearby chests
        long addedQi = pool.supplySpiritStones(core.getCurrentQi(), core.getMaxQi(), 800L, core::addQi);

        SimpleContainer io = core.getIoContainer();
        int inputSlots = RefiningCoreBlockEntity.IO_INPUT_SLOTS;
        RefiningRecipe recipe = findMatchingInputRecipe(level, io, inputSlots);
        boolean usedExternal = false;

        if (recipe == null) {
            SelectionResult sel = chooseRefiningRecipe(level, crafter, rank, pool, arg);
            if (sel.recipe == null) {
                finishContinuousForge(companion, notifyOwner, st, col.total, sel.reason, finish);
                return;
            }
            recipe = sel.recipe;
            int loadedExternal = loadRefiningIngredients(pool, io, inputSlots, recipe);
            if (loadedExternal < 0) {
                finishContinuousForge(companion, notifyOwner, st, col.total,
                        "装料失败（输入槽位可能已有其他残留材料，请清理一下输入格）。", finish);
                return;
            }
            usedExternal = loadedExternal > 0;
        }

        // Top up Qi specifically for the chosen recipe
        long needQi = Math.max(recipe.qiCostPerItem(), 1);
        if (core.getCurrentQi() < needQi) {
            addedQi += pool.supplySpiritStones(core.getCurrentQi(), core.getMaxQi(), needQi * 2L, core::addQi);
        }

        int possible = recipe.countPossibleItems(io, core.getCurrentQi(), inputSlots);
        if (possible <= 0) {
            String missing = XiaoxiangSmartCraftService.describeMissingRefiningIngredients(recipe, pool);
            String reason = core.getCurrentQi() < needQi
                    ? "炼器炉灵气不足（当前 " + core.getCurrentQi() + "，需 " + needQi + "），背包/储物袋/箱子已无灵石！"
                    : ("炼制「" + recipe.displayName().getString() + "」材料不足" + (missing.isEmpty() ? "" : "，缺：" + missing));
            finishContinuousForge(companion, notifyOwner, st, col.total, reason, finish);
            return;
        }

        double tierUp = crafter != null ? TechniqueBonusHelper.refiningTierUpChance(crafter) : 0.0;
        RefiningOutcomeProfile profile = RefiningOutcomeProfile.forRecipe(recipe, rank, tierUp);
        int craftCount = Math.min(possible, Math.max(1, recipe.maxItemsPerBatch()));
        UUID crafterId = crafter != null ? crafter.getUUID() : actor.getUUID();

        RefiningCoreBlockEntity.StartRefiningResult result = core.tryStartRefining(
                recipe,
                craftCount,
                () -> {
                    ItemTier rolled = profile.rollInput(level.random);
                    return rolled == null ? -1 : rolled.ordinal();
                },
                crafterId);

        if (result == RefiningCoreBlockEntity.StartRefiningResult.SUCCESS) {
            st.batchesStarted++;
            st.waiting = true;
            st.activeRecipeName = recipe.displayName().getString();
            st.lastStatusTick = 0;
            companion.swingAgentHand(InteractionHand.MAIN_HAND);
            companion.triggerHappy(60);
            level.sendParticles(ParticleTypes.LAVA, center.x, center.y + 0.5, center.z, 10, 0.35, 0.25, 0.35, 0.02);
            String extra = (usedExternal ? "·已自动从储物袋/箱子补料" : "") + (addedQi > 0 ? "·补灵气" + addedQi : "");
            String startMsg = "第 " + st.batchesStarted + " 炉开炼「" + st.activeRecipeName + "」×" + craftCount
                    + (extra.isEmpty() ? "" : "（" + extra.substring(1) + "）") + "，我将守炉连炼！";
            companion.showSpeechBubble(startMsg, 150);
            if (notifyOwner != null && st.batchesStarted == 1) {
                notifyOwner.sendSystemMessage(Component.literal("[AI炼器] 「" + actor.getName().getString() + "」" + startMsg)
                        .withStyle(ChatFormatting.AQUA));
            }
            companion.setTaskStatusText("守炉炼器：" + st.activeRecipeName + " ×" + craftCount + "（第" + st.batchesStarted + "炉）");
            return;
        }

        finishContinuousForge(companion, notifyOwner, st, col.total,
                "开炉炼器受阻（" + explainStartResult(result, recipe, rank) + "）。", finish);
    }

    private record SelectionResult(RefiningRecipe recipe, String reason) {}

    private static SelectionResult chooseRefiningRecipe(
            ServerLevel level,
            ServerPlayer crafter,
            RefiningRank rank,
            XiaoxiangStorageHelper.InventoryPool pool,
            String query) {
        String norm = query == null ? "" : query.toLowerCase(Locale.ROOT).strip();
        RefiningRecipe lockedMatch = null;
        RefiningRecipe lowRankMatch = null;
        RefiningRecipe missingMatMatch = null;

        for (RefiningRecipe r : RefiningRecipes.all(level)) {
            if (!norm.isEmpty()) {
                String name = r.displayName().getString().toLowerCase(Locale.ROOT);
                if (!name.contains(norm) && !r.id().toLowerCase(Locale.ROOT).contains(norm)) {
                    continue;
                }
            }
            if (crafter != null && !RefiningKnowledgeService.canUse(crafter, r)) {
                if (!norm.isEmpty() && lockedMatch == null) {
                    lockedMatch = r;
                }
                continue;
            }
            if (!r.canRefineAtRank(rank)) {
                if (!norm.isEmpty() && lowRankMatch == null) {
                    lowRankMatch = r;
                }
                continue;
            }
            if (hasAllRefiningIngredients(pool, r)) {
                return new SelectionResult(r, "");
            }
            if (!norm.isEmpty() && missingMatMatch == null) {
                missingMatMatch = r;
            }
        }

        if (missingMatMatch != null) {
            String missing = XiaoxiangSmartCraftService.describeMissingRefiningIngredients(missingMatMatch, pool);
            return new SelectionResult(null, "炼制「" + missingMatMatch.displayName().getString() + "」缺少材料：" + missing);
        }
        if (lockedMatch != null) {
            return new SelectionResult(null, "尚未参悟「" + lockedMatch.displayName().getString() + "」对应的炼器图纸/典籍（把图纸放入伙伴背包即可自动参悟）");
        }
        if (lowRankMatch != null) {
            return new SelectionResult(null, "炼器师品阶不足：当前 " + rank.displayName().getString()
                    + "，炼制「" + lowRankMatch.displayName().getString() + "」需要 "
                    + lowRankMatch.requiredRefiningRank().displayName().getString());
        }
        return new SelectionResult(null, norm.isEmpty()
                ? "背包、储物袋和周围 8 格箱子里已凑不齐可炼法宝/兵器的材料"
                : "未找到或缺少炼制「" + query + "」的配方与材料");
    }

    private static boolean hasAllRefiningIngredients(XiaoxiangStorageHelper.InventoryPool pool, RefiningRecipe recipe) {
        if (recipe.ingredientList().isEmpty()) {
            return false;
        }
        for (RefiningRecipe.IngredientEntry e : recipe.ingredientList()) {
            if (pool.countMatching(e.ingredient()::test) < e.count()) {
                return false;
            }
        }
        return true;
    }

    private static int loadRefiningIngredients(
            XiaoxiangStorageHelper.InventoryPool pool, SimpleContainer io, int inputSlots, RefiningRecipe recipe) {
        int externalCount = 0;
        for (RefiningRecipe.IngredientEntry entry : recipe.ingredientList()) {
            int need = entry.count();
            List<ItemStack> extracted = pool.extractMatching(entry.ingredient()::test, need);
            int got = 0;
            for (ItemStack moving : extracted) {
                int c = moving.getCount();
                if (!insertIntoInputSlots(io, inputSlots, moving)) {
                    pool.storePreferBagThenChests(moving);
                    pool.flush();
                    return -1;
                }
                got += c;
                externalCount += c;
            }
            if (got < need) {
                pool.flush();
                return -1;
            }
        }
        io.setChanged();
        pool.flush();
        return externalCount;
    }

    private static boolean insertIntoInputSlots(SimpleContainer io, int inputSlots, ItemStack moving) {
        for (int slot = 0; slot < inputSlots && !moving.isEmpty(); slot++) {
            ItemStack cur = io.getItem(slot);
            if (!cur.isEmpty() && ItemStack.isSameItemSameTags(cur, moving) && cur.getCount() < cur.getMaxStackSize()) {
                int add = Math.min(moving.getCount(), cur.getMaxStackSize() - cur.getCount());
                cur.grow(add);
                moving.shrink(add);
            }
        }
        for (int slot = 0; slot < inputSlots && !moving.isEmpty(); slot++) {
            if (io.getItem(slot).isEmpty()) {
                io.setItem(slot, moving.copy());
                moving.setCount(0);
                return true;
            }
        }
        return moving.isEmpty();
    }

    private record CollectResult(int total, int toChest, String summary) {}

    private static CollectResult collectRefiningOutputs(
            RefiningCoreBlockEntity core, XiaoxiangStorageHelper.InventoryPool pool) {
        SimpleContainer io = core.getIoContainer();
        int start = RefiningCoreBlockEntity.IO_INPUT_SLOTS;
        int end = Math.min(io.getContainerSize(), start + RefiningCoreBlockEntity.IO_OUTPUT_SLOTS);
        int total = 0;
        int toChest = 0;
        Map<String, Integer> byName = new LinkedHashMap<>();
        for (int slot = start; slot < end; slot++) {
            ItemStack out = io.getItem(slot);
            if (out.isEmpty()) {
                continue;
            }
            int taken = out.getCount();
            String name = out.getHoverName().getString();
            ItemStack copy = out.copy();
            io.setItem(slot, ItemStack.EMPTY);
            toChest += pool.storePreferBagThenChests(copy);
            byName.merge(name, taken, Integer::sum);
            total += taken;
        }
        if (total > 0) {
            io.setChanged();
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> e : byName.entrySet()) {
            parts.add(e.getKey() + "×" + e.getValue());
        }
        return new CollectResult(total, toChest, parts.isEmpty() ? (total + " 件成品") : String.join("、", parts));
    }

    private static RefiningRecipe findMatchingInputRecipe(ServerLevel level, SimpleContainer io, int inputSlots) {
        for (RefiningRecipe r : RefiningRecipes.all(level)) {
            if (r.matchesIngredients(io, inputSlots)) {
                return r;
            }
        }
        return null;
    }

    private static BlockPos findNearestRefiningCore(ServerLevel level, CompanionAgent companion) {
        BlockPos origin = companion.asEntity().blockPosition();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-SEARCH_RADIUS_XZ, -SEARCH_RADIUS_Y, -SEARCH_RADIUS_XZ),
                origin.offset(SEARCH_RADIUS_XZ, SEARCH_RADIUS_Y, SEARCH_RADIUS_XZ))) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            if (level.getBlockEntity(pos) instanceof RefiningCoreBlockEntity) {
                double d = pos.distSqr(origin);
                if (d < bestDist) {
                    bestDist = d;
                    best = pos.immutable();
                }
            }
        }
        return best;
    }

    private static String explainStartResult(
            RefiningCoreBlockEntity.StartRefiningResult r, RefiningRecipe recipe, RefiningRank rank) {
        return switch (r) {
            case INSUFFICIENT_QI -> "炼器炉灵气不足";
            case INSUFFICIENT_MATERIALS -> "材料不足";
            case INSUFFICIENT_RANK -> "炼器品阶不足（当前 " + rank.displayName().getString()
                    + "，需 " + recipe.requiredRefiningRank().displayName().getString() + "）";
            case RECIPE_LOCKED -> "未掌握对应炼器图纸/知识";
            case OUTPUT_NOT_EMPTY, OVERFLOW -> "输出格已满";
            case SPIRIT_LOCKED -> "炉内有器灵锁定";
            default -> r.name();
        };
    }

    private static void finishContinuousForge(
            CompanionAgent companion,
            ServerPlayer notifyOwner,
            ForgeState st,
            int justCollected,
            String reason,
            Runnable finish) {
        String msg = st.batchesStarted > 0
                ? "守炉炼器收工！共炼成 " + st.batchesStarted + " 炉、收获 " + st.totalCollected + " 件成品（" + reason + "）"
                : (justCollected > 0 ? "先收了 " + justCollected + " 件成品。" : "") + reason;
        companion.showSpeechBubble(msg, 160);
        if (notifyOwner != null) {
            notifyOwner.sendSystemMessage(Component.literal(
                    "[AI炼器] 「" + companion.asEntity().getName().getString() + "」" + msg)
                    .withStyle(st.batchesStarted > 0 ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        }
        clearState(companion);
        companion.setTaskStatusText("");
        finish.run();
    }

    private static ServerPlayer resolveOwner(CompanionAgent companion, ServerPlayer owner) {
        if (owner != null && !(owner instanceof AiPlayerEntity)) {
            return owner;
        }
        if (companion instanceof AiPlayerEntity ap && ap.getServer() != null && ap.ownerId() != null) {
            ServerPlayer sp = ap.getServer().getPlayerList().getPlayer(ap.ownerId());
            if (sp != null && !(sp instanceof AiPlayerEntity)) {
                return sp;
            }
        }
        return null;
    }
}
