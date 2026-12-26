package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.entity.ModCompatibilityBridge;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.util.AiLocale;
import com.xiaoxiang.cultivation.cultivation.alchemy.AlchemyRecipe;
import com.xiaoxiang.cultivation.cultivation.alchemy.AlchemyRecipes;
import com.xiaoxiang.cultivation.cultivation.refining.RefiningRecipe;
import com.xiaoxiang.cultivation.cultivation.refining.RefiningRecipes;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Upgraded modded crafting & missing-material planner:
 * - Searches ALL RecipeType.CRAFTING recipes (vanilla + Xiaoxiang + all other mods)
 * - Pulls ingredients from companion bag + equipped Storage Bag + nearby 8-block chests
 * - Recursively crafts missing intermediate components (up to depth 4)
 * - When materials are truly missing, prints the exact missing-material shopping/gathering list
 *   AND checks if any missing ingredient can be bought from a nearby cultivator/stall or harvested
 *   from nearby spirit crops / mined outside protected base zones!
 */
public final class XiaoxiangSmartCraftService {
    private static final int MAX_RECURSION_DEPTH = 4;

    private XiaoxiangSmartCraftService() {
    }

    /**
     * Handles {@code xx:craft:<item>[:count]} OR intercepts {@code CRAFT_ITEM} when the base
     * bag-only crafter fails to find ingredients (giving chest + storage-bag + recursive crafting + exact missing list).
     */
    public static boolean trySmartCraft(
            CompanionAgent companion,
            ServerLevel level,
            ServerPlayer owner,
            String rawTarget,
            int requestedCount,
            boolean autoGatherOnMissing,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        String target = rawTarget == null ? "" : rawTarget.strip();
        int count = Math.max(1, Math.min(64, requestedCount));
        if (target.isEmpty()) {
            companion.showSpeechBubble(AiLocale.tr(zh, "请告诉我想要合成什么模组或原版物品～", "Tell me which item to craft!"), 130);
            companion.setTaskStatusText("");
            finish.run();
            return true;
        }

        // Parse optional trailing ":count" in xx:craft:<item>:<count>
        int lastColon = target.lastIndexOf(':');
        if (lastColon > 0 && lastColon < target.length() - 1) {
            String maybeNum = target.substring(lastColon + 1).strip();
            if (maybeNum.matches("\\d{1,2}")) {
                count = Math.max(1, Math.min(64, Integer.parseInt(maybeNum)));
                target = target.substring(0, lastColon).strip();
            }
        }

        List<CraftingRecipe> allRecipes = level.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING);
        List<CraftingRecipe> matching = findMatchingRecipes(level, allRecipes, target);
        if (matching.isEmpty()) {
            // Check if the item is actually an Alchemy or Refining recipe and route/hint helpfully!
            String altHint = findNonWorkbenchRecipeHint(level, target);
            if (!altHint.isEmpty()) {
                companion.showSpeechBubble(altHint, 180);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal(
                            "[AI合成] 「" + companion.asEntity().getName().getString() + "」" + altHint)
                            .withStyle(ChatFormatting.AQUA));
                }
                companion.setTaskStatusText("");
                finish.run();
                return true;
            }
            return false;
        }

        LivingEntity actor = companion.asEntity();
        XiaoxiangStorageHelper.InventoryPool pool = XiaoxiangStorageHelper.openPool(
                companion, level, actor.blockPosition(), 8);

        int craftedTotal = 0;
        String producedName = "";
        List<String> intermediatesCrafted = new ArrayList<>();
        CraftingRecipe chosenRecipe = null;

        for (int b = 0; b < count; b++) {
            CraftingRecipe stepRecipe = null;
            for (CraftingRecipe candidate : matching) {
                Set<ResourceLocation> visited = new HashSet<>();
                if (canSatisfyRecursive(level, allRecipes, pool, candidate, 0, visited)) {
                    stepRecipe = candidate;
                    break;
                }
            }
            if (stepRecipe == null) {
                break;
            }
            chosenRecipe = stepRecipe;
            Set<ResourceLocation> visited = new HashSet<>();
            ItemStack crafted = executeRecursiveCraft(level, allRecipes, pool, stepRecipe, 0, visited, intermediatesCrafted);
            if (crafted.isEmpty()) {
                break;
            }
            producedName = crafted.getHoverName().getString();
            craftedTotal += crafted.getCount();
            pool.storePreferBagThenChests(crafted);
        }
        pool.flush();

        if (craftedTotal > 0) {
            companion.swingAgentHand(InteractionHand.MAIN_HAND);
            companion.triggerHappy(60);
            level.sendParticles(ParticleTypes.HAPPY_VILLAGER, actor.getX(), actor.getY() + 1.0, actor.getZ(), 10, 0.35, 0.3, 0.35, 0.03);
            String chainNote = intermediatesCrafted.isEmpty() ? "" : "（自动递归合成了中间料：" + String.join("、", intermediatesCrafted.stream().distinct().limit(4).toList()) + "）";
            String srcNote = (pool.hasStorageBag() || pool.nearbyChestCount() > 0) ? " [已联动储物袋/附近箱子]" : "";
            String msg = AiLocale.tr(zh,
                    "合成完成！做好了 " + producedName + "×" + craftedTotal + chainNote + srcNote,
                    "Crafted " + producedName + " x" + craftedTotal + "!");
            companion.showSpeechBubble(msg, 150);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal(
                        "[AI合成] 「" + actor.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.GREEN));
            }
            companion.setTaskStatusText("");
            finish.run();
            return true;
        }

        // Materials missing: compute EXACT missing items for the best recipe!
        CraftingRecipe best = matching.get(0);
        ItemStack out = best.getResultItem(level.registryAccess());
        String outName = out.isEmpty() ? target : out.getHoverName().getString();
        Map<String, MissingItem> missing = computeMissingIngredients(level, pool, best);
        String missingSummary = formatMissingSummary(missing);

        // Suggest or trigger auto-gathering if requested
        String actionHint = suggestOrDispatchGather(companion, level, notifyOwner, missing, autoGatherOnMissing, finish);
        String msg = AiLocale.tr(zh,
                "合成「" + outName + "」缺少材料：" + missingSummary
                        + (actionHint.isEmpty() ? "（已检查背包、储物袋和周围 8 格箱子）" : "。" + actionHint),
                "Missing materials for " + outName + ": " + missingSummary);
        companion.showSpeechBubble(msg, 180);
        if (notifyOwner != null) {
            notifyOwner.sendSystemMessage(Component.literal(
                    "[AI合成] 「" + actor.getName().getString() + "」" + msg)
                    .withStyle(ChatFormatting.YELLOW));
        }
        if (actionHint.isEmpty() || !autoGatherOnMissing) {
            companion.setTaskStatusText("");
            finish.run();
        }
        return true;
    }

    /**
     * Formats exact missing ingredients for an AlchemyRecipe across bag + storage bag + nearby chests.
     */
    public static String describeMissingAlchemyIngredients(
            AlchemyRecipe recipe, XiaoxiangStorageHelper.InventoryPool pool) {
        Map<String, Integer> missing = new LinkedHashMap<>();
        for (AlchemyRecipe.IngredientEntry entry : recipe.ingredientList()) {
            int have = pool.countMatching(entry::test);
            if (have < entry.count()) {
                String label = describeAlchemyIngredient(entry);
                missing.merge(label, entry.count() - have, Integer::sum);
            }
        }
        if (missing.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> e : missing.entrySet()) {
            parts.add(e.getKey() + "×" + e.getValue());
        }
        return String.join("、", parts);
    }

    /**
     * Formats exact missing ingredients for a RefiningRecipe across bag + storage bag + nearby chests.
     */
    public static String describeMissingRefiningIngredients(
            RefiningRecipe recipe, XiaoxiangStorageHelper.InventoryPool pool) {
        Map<String, Integer> missing = new LinkedHashMap<>();
        for (RefiningRecipe.IngredientEntry entry : recipe.ingredientList()) {
            int have = pool.countMatching(entry.ingredient()::test);
            if (have < entry.count()) {
                String label = describeRefiningIngredient(entry);
                missing.merge(label, entry.count() - have, Integer::sum);
            }
        }
        if (missing.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> e : missing.entrySet()) {
            parts.add(e.getKey() + "×" + e.getValue());
        }
        return String.join("、", parts);
    }

    private static String describeAlchemyIngredient(AlchemyRecipe.IngredientEntry entry) {
        try {
            ItemStack[] items = entry.ingredient().getItems();
            if (items != null && items.length > 0 && !items[0].isEmpty()) {
                return items[0].getHoverName().getString();
            }
        } catch (Throwable ignored) {
        }
        return "指定药材";
    }

    private static String describeRefiningIngredient(RefiningRecipe.IngredientEntry entry) {
        try {
            ItemStack[] items = entry.ingredient().getItems();
            if (items != null && items.length > 0 && !items[0].isEmpty()) {
                return items[0].getHoverName().getString();
            }
        } catch (Throwable ignored) {
        }
        return "炼器材料";
    }

    private static String findNonWorkbenchRecipeHint(ServerLevel level, String query) {
        String low = query.toLowerCase(Locale.ROOT);
        for (AlchemyRecipe r : AlchemyRecipes.all(level)) {
            String name = r.displayName().getString();
            if (name.toLowerCase(Locale.ROOT).contains(low) || r.id().toLowerCase(Locale.ROOT).contains(low)) {
                List<String> needs = new ArrayList<>();
                for (AlchemyRecipe.IngredientEntry e : r.ingredientList()) {
                    needs.add(describeAlchemyIngredient(e) + "×" + e.count());
                }
                return "「" + name + "」需要用炼丹炉炼制（配方：" + String.join(" + ", needs)
                        + "，耗灵气 " + r.qiCostPerPill() + "），请说「炼制" + name + "」！";
            }
        }
        for (RefiningRecipe r : RefiningRecipes.all(level)) {
            String name = r.displayName().getString();
            if (name.toLowerCase(Locale.ROOT).contains(low) || r.id().toLowerCase(Locale.ROOT).contains(low)) {
                List<String> needs = new ArrayList<>();
                for (RefiningRecipe.IngredientEntry e : r.ingredientList()) {
                    needs.add(describeRefiningIngredient(e) + "×" + e.count());
                }
                return "「" + name + "」需要用炼器炉炼制（材料：" + String.join(" + ", needs)
                        + "，耗灵气 " + r.qiCostPerItem() + "），请说「炼器" + name + "」！";
            }
        }
        return "";
    }

    private static List<CraftingRecipe> findMatchingRecipes(
            ServerLevel level, List<CraftingRecipe> allRecipes, String target) {
        List<CraftingRecipe> exact = new ArrayList<>();
        List<CraftingRecipe> fuzzy = new ArrayList<>();
        String low = target.toLowerCase(Locale.ROOT);
        for (CraftingRecipe recipe : allRecipes) {
            try {
                ItemStack result = recipe.getResultItem(level.registryAccess());
                if (result == null || result.isEmpty()) {
                    continue;
                }
                String display = result.getHoverName().getString();
                String displayLow = display.toLowerCase(Locale.ROOT);
                ResourceLocation id = recipe.getId();
                String idStr = id != null ? id.toString().toLowerCase(Locale.ROOT) : "";
                String path = id != null ? id.getPath().toLowerCase(Locale.ROOT) : "";
                if (displayLow.equals(low) || path.equals(low) || idStr.equals(low)) {
                    exact.add(recipe);
                } else if (ModCompatibilityBridge.matchesItem(result, target)
                        || displayLow.contains(low) || path.contains(low)) {
                    fuzzy.add(recipe);
                }
            } catch (RuntimeException ignored) {
            }
        }
        exact.addAll(fuzzy);
        return exact;
    }

    private static boolean canSatisfyRecursive(
            ServerLevel level,
            List<CraftingRecipe> allRecipes,
            XiaoxiangStorageHelper.InventoryPool pool,
            CraftingRecipe recipe,
            int depth,
            Set<ResourceLocation> visited) {
        if (depth > MAX_RECURSION_DEPTH || !visited.add(recipe.getId())) {
            return false;
        }
        List<Ingredient> reqs = recipe.getIngredients().stream()
                .filter(i -> i != null && !i.isEmpty())
                .toList();
        if (reqs.isEmpty()) {
            return false;
        }
        // Snapshot counts of matching stacks so we don't mutate during planning
        List<ItemStack> virtualStock = snapshotAllStacks(pool);
        return canSatisfyWithVirtualStock(level, allRecipes, virtualStock, reqs, depth, visited);
    }

    private static boolean canSatisfyWithVirtualStock(
            ServerLevel level,
            List<CraftingRecipe> allRecipes,
            List<ItemStack> virtualStock,
            List<Ingredient> reqs,
            int depth,
            Set<ResourceLocation> visited) {
        for (Ingredient ing : reqs) {
            if (consumeFromVirtualStock(virtualStock, ing)) {
                continue;
            }
            if (depth >= MAX_RECURSION_DEPTH) {
                return false;
            }
            // Try finding a sub-recipe that produces an item matching this ingredient
            boolean subOk = false;
            for (CraftingRecipe sub : allRecipes) {
                if (visited.contains(sub.getId())) {
                    continue;
                }
                ItemStack subOut;
                try {
                    subOut = sub.getResultItem(level.registryAccess());
                } catch (RuntimeException ex) {
                    continue;
                }
                if (subOut.isEmpty() || !ing.test(subOut)) {
                    continue;
                }
                List<Ingredient> subReqs = sub.getIngredients().stream()
                        .filter(i -> i != null && !i.isEmpty())
                        .toList();
                if (subReqs.isEmpty()) {
                    continue;
                }
                List<ItemStack> branchStock = copyVirtualStock(virtualStock);
                Set<ResourceLocation> branchVisited = new HashSet<>(visited);
                branchVisited.add(sub.getId());
                if (canSatisfyWithVirtualStock(level, allRecipes, branchStock, subReqs, depth + 1, branchVisited)) {
                    virtualStock.clear();
                    virtualStock.addAll(branchStock);
                    if (subOut.getCount() > 1) {
                        ItemStack extra = subOut.copy();
                        extra.setCount(subOut.getCount() - 1);
                        virtualStock.add(extra);
                    }
                    subOk = true;
                    break;
                }
            }
            if (!subOk) {
                return false;
            }
        }
        return true;
    }

    private static ItemStack executeRecursiveCraft(
            ServerLevel level,
            List<CraftingRecipe> allRecipes,
            XiaoxiangStorageHelper.InventoryPool pool,
            CraftingRecipe recipe,
            int depth,
            Set<ResourceLocation> visited,
            List<String> intermediatesLog) {
        if (depth > MAX_RECURSION_DEPTH || !visited.add(recipe.getId())) {
            return ItemStack.EMPTY;
        }
        List<Ingredient> reqs = recipe.getIngredients().stream()
                .filter(i -> i != null && !i.isEmpty())
                .toList();
        if (reqs.isEmpty()) {
            return ItemStack.EMPTY;
        }
        List<ItemStack> consumed = new ArrayList<>();
        List<ItemStack> remainders = new ArrayList<>();
        for (Ingredient ing : reqs) {
            List<ItemStack> got = pool.extractMatching(ing::test, 1);
            if (!got.isEmpty()) {
                ItemStack taken = got.get(0);
                consumed.add(taken);
                ItemStack rem = taken.getCraftingRemainingItem();
                if (!rem.isEmpty()) {
                    remainders.add(rem.copy());
                }
                continue;
            }
            // Recursively craft missing intermediate!
            ItemStack producedSub = ItemStack.EMPTY;
            if (depth < MAX_RECURSION_DEPTH) {
                for (CraftingRecipe sub : allRecipes) {
                    if (visited.contains(sub.getId())) {
                        continue;
                    }
                    ItemStack subOut;
                    try {
                        subOut = sub.getResultItem(level.registryAccess());
                    } catch (RuntimeException ex) {
                        continue;
                    }
                    if (subOut.isEmpty() || !ing.test(subOut)) {
                        continue;
                    }
                    Set<ResourceLocation> subVisited = new HashSet<>(visited);
                    if (canSatisfyRecursive(level, allRecipes, pool, sub, depth + 1, subVisited)) {
                        producedSub = executeRecursiveCraft(level, allRecipes, pool, sub, depth + 1, new HashSet<>(visited), intermediatesLog);
                        if (!producedSub.isEmpty()) {
                            intermediatesLog.add(producedSub.getHoverName().getString());
                            break;
                        }
                    }
                }
            }
            if (producedSub.isEmpty()) {
                // Roll back extracted items into companion bag so zero items are lost!
                for (ItemStack back : consumed) {
                    pool.storePreferBagThenChests(back);
                }
                return ItemStack.EMPTY;
            }
            ItemStack one = producedSub.split(1);
            consumed.add(one);
            ItemStack rem = one.getCraftingRemainingItem();
            if (!rem.isEmpty()) {
                remainders.add(rem.copy());
            }
            if (!producedSub.isEmpty()) {
                pool.storePreferBagThenChests(producedSub);
            }
        }
        for (ItemStack rem : remainders) {
            pool.storePreferBagThenChests(rem);
        }
        return recipe.getResultItem(level.registryAccess()).copy();
    }

    private record MissingItem(String displayName, Item sampleItem, int count) {}

    private static Map<String, MissingItem> computeMissingIngredients(
            ServerLevel level, XiaoxiangStorageHelper.InventoryPool pool, CraftingRecipe recipe) {
        List<ItemStack> virtualStock = snapshotAllStacks(pool);
        Map<String, MissingItem> missing = new LinkedHashMap<>();
        for (Ingredient ing : recipe.getIngredients()) {
            if (ing == null || ing.isEmpty()) {
                continue;
            }
            if (consumeFromVirtualStock(virtualStock, ing)) {
                continue;
            }
            ItemStack[] choices = ing.getItems();
            String label = (choices != null && choices.length > 0 && !choices[0].isEmpty())
                    ? choices[0].getHoverName().getString() : "未知材料";
            Item sample = (choices != null && choices.length > 0 && !choices[0].isEmpty())
                    ? choices[0].getItem() : null;
            MissingItem prev = missing.get(label);
            missing.put(label, new MissingItem(label, sample, prev == null ? 1 : prev.count + 1));
        }
        return missing;
    }

    private static String formatMissingSummary(Map<String, MissingItem> missing) {
        if (missing.isEmpty()) {
            return "未知材料";
        }
        List<String> parts = new ArrayList<>();
        for (MissingItem m : missing.values()) {
            parts.add(m.displayName + "×" + m.count);
        }
        return String.join("、", parts);
    }

    private static String suggestOrDispatchGather(
            CompanionAgent companion,
            ServerLevel level,
            ServerPlayer owner,
            Map<String, MissingItem> missing,
            boolean autoDispatch,
            Runnable finish) {
        if (missing.isEmpty()) {
            return "";
        }
        BlockPos origin = companion.asEntity().blockPosition();
        for (MissingItem item : missing.values()) {
            // 1. Check if a nearby Wandering Cultivator or Trading Stall sells this missing item!
            String seller = XiaoxiangTradeService.findNearbySellerHint(level, origin, item.displayName);
            if (!seller.isEmpty()) {
                if (autoDispatch) {
                    companion.assign(AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:trade:" + item.displayName));
                    return "附近" + seller + "有售「" + item.displayName + "」，我这就去买！";
                }
                return "提示：附近" + seller + "有卖「" + item.displayName + "」，说「去买" + item.displayName + "」我就去采购！";
            }
            // 2. Check if a nearby mature spirit herb/crop drops or matches this item!
            if (XiaoxiangFarmAndSectService.hasNearbyMatureCropMatching(level, origin, item.displayName)) {
                if (autoDispatch) {
                    companion.assign(AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:farm:" + item.displayName));
                    return "附近灵田有成熟的「" + item.displayName + "」，我这就去采收！";
                }
                return "提示：附近灵田有可采收的「" + item.displayName + "」，说「收灵草」即可去采！";
            }
            // 3. Check if this missing item is a basic mineable block (wood/stone/ore) outside protected zones
            if (autoDispatch && item.sampleItem != null) {
                ResourceLocation id = ForgeRegistries.ITEMS.getKey(item.sampleItem);
                String path = id != null ? id.getPath().toLowerCase(Locale.ROOT) : "";
                if (path.contains("log") || path.contains("planks") || path.contains("stick")) {
                    companion.assign(new AiActionCommand(AiActionCommand.ActionType.MINE_BLOCK, "logs", 0, 0, 0, Math.max(4, item.count)));
                    return "我先去据点外砍点木头凑材料！";
                }
                if (path.contains("cobble") || path.equals("stone")) {
                    companion.assign(new AiActionCommand(AiActionCommand.ActionType.MINE_BLOCK, "stone", 0, 0, 0, Math.max(4, item.count)));
                    return "我先去据点外挖点石头凑材料！";
                }
                if (path.contains("ore") || path.contains("iron") || path.contains("copper") || path.contains("coal")) {
                    companion.assign(new AiActionCommand(AiActionCommand.ActionType.MINE_BLOCK, "visible_ores", 0, 0, 0, Math.max(4, item.count)));
                    return "我先去据点外找点矿石凑材料！";
                }
            }
        }
        return "";
    }

    private static List<ItemStack> snapshotAllStacks(XiaoxiangStorageHelper.InventoryPool pool) {
        List<ItemStack> list = new ArrayList<>();
        for (XiaoxiangStorageHelper.ItemSource src : pool.sources()) {
            int slots = src.slotCount();
            for (int i = 0; i < slots; i++) {
                ItemStack s = src.peekSlot(i);
                if (!s.isEmpty()) {
                    list.add(s.copy());
                }
            }
        }
        return list;
    }

    private static List<ItemStack> copyVirtualStock(List<ItemStack> src) {
        List<ItemStack> copy = new ArrayList<>(src.size());
        for (ItemStack s : src) {
            if (!s.isEmpty()) {
                copy.add(s.copy());
            }
        }
        return copy;
    }

    private static boolean consumeFromVirtualStock(List<ItemStack> stock, Ingredient ing) {
        for (ItemStack s : stock) {
            if (!s.isEmpty() && ing.test(s)) {
                s.shrink(1);
                return true;
            }
        }
        return false;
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
