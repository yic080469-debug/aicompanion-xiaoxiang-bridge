package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.util.AiLocale;
import com.xiaoxiang.cultivation.cultivation.companion.CompanionIntimacy;
import com.xiaoxiang.cultivation.entity.npc.CultivatorInteractionService;
import com.xiaoxiang.cultivation.entity.npc.CultivatorTradePaymentMode;
import com.xiaoxiang.cultivation.entity.npc.SpiritStonePayment;
import com.xiaoxiang.cultivation.entity.npc.SundryPricing;
import com.xiaoxiang.cultivation.entity.npc.WanderingCultivatorEntity;
import com.xiaoxiang.cultivation.inventory.WanderingCultivatorMenu;
import com.xiaoxiang.cultivation.item.ProgressionPillItem;
import com.xiaoxiang.cultivation.item.SectTokenItem;
import com.xiaoxiang.cultivation.item.SpellBookItem;
import com.xiaoxiang.cultivation.item.SpiritStoneItem;
import com.xiaoxiang.cultivation.item.StorageBagItem;
import com.xiaoxiang.cultivation.item.TechniqueBookItem;
import com.xiaoxiang.cultivation.trading.StallAmount;
import com.xiaoxiang.cultivation.trading.TradingStallBlockEntity;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Native Xiaoxiang Cultivation trading bridge for AI companions:
 * - {@code xx:trade} / {@code xx:trade:inspect}: scans nearby Wandering Cultivators & Trading Stalls
 * - {@code xx:trade:<item>}: walks to matching cultivator/stall and buys using native trade APIs
 * - {@code xx:sell} / {@code xx:sell:<item>}: sells sundry loot to nearby cultivator for Spirit Stones
 * - {@code xx:gift} / {@code xx:gift:<item>}: gifts favorite/named items to boost favorability
 */
public final class XiaoxiangTradeService {
    private static final int TRADE_SCAN_RADIUS = 24;

    private XiaoxiangTradeService() {
    }

    public static void handleTrade(
            CompanionAgent companion,
            String arg,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            companion.showSpeechBubble(AiLocale.tr(zh, "与修士交易需要修仙道友形态（接入 API 模式）！", "Trading with cultivators requires player-agent mode."), 140);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        String query = arg == null ? "" : arg.strip();
        boolean inspectOnly = query.isEmpty() || "inspect".equalsIgnoreCase(query) || "list".equalsIgnoreCase(query);

        List<WanderingCultivatorEntity> npcs = findNearbyTradingCultivators(level, aiPlayer.blockPosition(), TRADE_SCAN_RADIUS);
        List<TradingStallBlockEntity> stalls = findNearbyActiveStalls(level, aiPlayer.blockPosition(), TRADE_SCAN_RADIUS);

        if (npcs.isEmpty() && stalls.isEmpty()) {
            String msg = AiLocale.tr(zh, "周围 24 格内没有可交易的散修或交易摊位。", "No trading cultivators or stalls within 24 blocks.");
            companion.showSpeechBubble(msg, 140);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI交易] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        if (inspectOnly) {
            reportNearbyMarket(aiPlayer, notifyOwner, npcs, stalls);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        // Parse optional count at end, e.g. "聚气丹:3"
        int requestedLots = 1;
        int colon = query.lastIndexOf(':');
        if (colon > 0 && colon < query.length() - 1) {
            String maybeNum = query.substring(colon + 1).strip();
            if (maybeNum.matches("\\d{1,2}")) {
                requestedLots = Math.max(1, Math.min(16, Integer.parseInt(maybeNum)));
                query = query.substring(0, colon).strip();
            }
        }
        String lowQuery = query.toLowerCase(Locale.ROOT);

        // 1. Try finding a matching WanderingCultivatorEntity offer
        WanderingCultivatorEntity matchedNpc = null;
        int matchedOfferIdx = -1;
        String matchedItemName = "";
        for (WanderingCultivatorEntity npc : npcs) {
            WanderingCultivatorMenu tempMenu = new WanderingCultivatorMenu(0, aiPlayer.getInventory(), npc);
            MerchantOffers offers = tempMenu.getOffers();
            for (int i = 0; i < offers.size(); i++) {
                MerchantOffer offer = offers.get(i);
                if (offer.isOutOfStock()) {
                    continue;
                }
                ItemStack res = offer.getResult();
                if (res.isEmpty()) {
                    continue;
                }
                String name = res.getHoverName().getString();
                if (name.toLowerCase(Locale.ROOT).contains(lowQuery)
                        || res.getDescriptionId().toLowerCase(Locale.ROOT).contains(lowQuery)) {
                    matchedNpc = npc;
                    matchedOfferIdx = i;
                    matchedItemName = name;
                    break;
                }
            }
            if (matchedNpc != null) {
                break;
            }
        }

        if (matchedNpc != null) {
            if (!approachPoint(companion, matchedNpc.position(), actionAge,
                    "前往找「" + matchedNpc.getCultivatorName().getString() + "」购买" + matchedItemName + "…", finish)) {
                return;
            }
            executeNpcPurchase(aiPlayer, notifyOwner, matchedNpc, matchedOfferIdx, matchedItemName, requestedLots);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        // 2. Try finding a matching TradingStallBlockEntity
        TradingStallBlockEntity matchedStall = null;
        for (TradingStallBlockEntity stall : stalls) {
            if (stall.product == null || stall.product.isEmpty()) {
                continue;
            }
            String name = stall.product.getHoverName().getString();
            if (name.toLowerCase(Locale.ROOT).contains(lowQuery)
                    || stall.product.getDescriptionId().toLowerCase(Locale.ROOT).contains(lowQuery)) {
                matchedStall = stall;
                matchedItemName = name;
                break;
            }
        }

        if (matchedStall != null) {
            if (!approachPoint(companion, Vec3.atCenterOf(matchedStall.getBlockPos()), actionAge,
                    "前往交易摊位购买「" + matchedItemName + "」…", finish)) {
                return;
            }
            // Pull spirit stones from storage bag / nearby chests into inventory before stall.buy
            XiaoxiangStorageHelper.InventoryPool pool = XiaoxiangStorageHelper.openPool(
                    companion, level, aiPlayer.blockPosition(), 8);
            pool.stageSpiritStonesIntoMainBag(64);
            boolean ok = matchedStall.buy(aiPlayer, requestedLots);
            String msg = ok
                    ? "已在交易摊位购得「" + matchedItemName + "」×" + (matchedStall.saleAmount * requestedLots) + "！"
                    : "摊位购买「" + matchedItemName + "」失败（可能灵石/货币不足或库存不够，价格：" + formatStallPrices(matchedStall) + "）。";
            companion.showSpeechBubble(msg, 160);
            if (ok) {
                companion.swingAgentHand(InteractionHand.MAIN_HAND);
                companion.triggerHappy(55);
            }
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI交易] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ok ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
            }
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        // Nothing matched: report what IS for sale nearby!
        String msg = "附近 24 格内的修士和摊位暂时没卖「" + query + "」。已为你列出附近在售清单！";
        companion.showSpeechBubble(msg, 150);
        if (notifyOwner != null) {
            notifyOwner.sendSystemMessage(Component.literal("[AI交易] 「" + aiPlayer.getName().getString() + "」" + msg)
                    .withStyle(ChatFormatting.YELLOW));
        }
        reportNearbyMarket(aiPlayer, notifyOwner, npcs, stalls);
        companion.setTaskStatusText("");
        finish.run();
    }

    private static void executeNpcPurchase(
            AiPlayerEntity aiPlayer,
            ServerPlayer notifyOwner,
            WanderingCultivatorEntity npc,
            int offerIdx,
            String itemName,
            int requestedLots) {
        // Pull spirit stones from equipped storage bag / nearby chests into main bag first
        if (aiPlayer.level() instanceof ServerLevel sl) {
            XiaoxiangStorageHelper.InventoryPool pool = XiaoxiangStorageHelper.openPool(
                    aiPlayer, sl, aiPlayer.blockPosition(), 8);
            pool.stageSpiritStonesIntoMainBag(64);
        }

        AbstractContainerMenu prev = aiPlayer.containerMenu;
        try {
            WanderingCultivatorMenu menu = new WanderingCultivatorMenu(0, aiPlayer.getInventory(), npc);
            aiPlayer.containerMenu = menu;
            MerchantOffers offers = menu.getOffers();
            if (offerIdx < 0 || offerIdx >= offers.size()) {
                return;
            }
            MerchantOffer offer = offers.get(offerIdx);
            long fp = menu.getOfferFingerprint(offerIdx);
            int rev = menu.getOfferRevision();

            CultivatorInteractionService.TradeBatchResult res = CultivatorInteractionService.tradeBatch(
                    aiPlayer, menu, npc, offerIdx, CultivatorTradePaymentMode.ITEM, rev, fp, requestedLots);
            if (!res.succeeded()) {
                // Retry with favorability payment mode if companion has high favorability
                CultivatorInteractionService.TradeBatchResult favRes = CultivatorInteractionService.tradeBatch(
                        aiPlayer, menu, npc, offerIdx, CultivatorTradePaymentMode.FAVORABILITY,
                        menu.getOfferRevision(), menu.getOfferFingerprint(offerIdx), requestedLots);
                if (favRes.succeeded()) {
                    res = favRes;
                }
            }

            String npcName = npc.getCultivatorName().getString();
            if (res.succeeded() && res.tradedCount() > 0) {
                aiPlayer.swingAgentHand(InteractionHand.MAIN_HAND);
                aiPlayer.triggerHappy(65);
                String msg = "已与「" + npcName + "」成交！购得「" + itemName + "」×"
                        + (offer.getResult().getCount() * res.tradedCount())
                        + (res.favorabilityCost() > 0 ? "（消耗好感 " + res.favorabilityCost() + "）" : "（支付：" + formatOfferCost(offer) + "）") + "！";
                aiPlayer.showSpeechBubble(msg, 160);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI交易] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.GREEN));
                }
            } else {
                String msg = "向「" + npcName + "」购买「" + itemName + "」未能成交（原因：" + res.status().name()
                        + "；需支付：" + formatOfferCost(offer) + "）。请给我足够灵石！";
                aiPlayer.showSpeechBubble(msg, 160);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI交易] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.YELLOW));
                }
            }
        } finally {
            aiPlayer.containerMenu = prev;
        }
    }

    /**
     * Sells sellable sundry items from companion's bag to the nearest WanderingCultivatorEntity for Spirit Stones.
     */
    public static void handleSell(
            CompanionAgent companion,
            String arg,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            companion.showSpeechBubble(AiLocale.tr(zh, "出售杂物需要修仙道友形态！", "Selling requires player-agent mode."), 130);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        List<WanderingCultivatorEntity> npcs = findNearbyTradingCultivators(level, aiPlayer.blockPosition(), TRADE_SCAN_RADIUS);
        if (npcs.isEmpty()) {
            String msg = "附近 24 格内没有可以收购杂物的修士。";
            companion.showSpeechBubble(msg, 140);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI交易] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        WanderingCultivatorEntity npc = npcs.get(0);
        if (!approachPoint(companion, npc.position(), actionAge,
                "前往找「" + npc.getCultivatorName().getString() + "」出售杂物…", finish)) {
            return;
        }

        String filter = arg == null ? "" : arg.strip().toLowerCase(Locale.ROOT);
        Inventory inv = aiPlayer.getInventory();
        int soldItems = 0;
        int totalStones = 0;
        List<String> soldLog = new ArrayList<>();

        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            if (filter.isEmpty() && isProtectedFromAutoSell(stack)) {
                continue;
            }
            if (!filter.isEmpty()
                    && !stack.getHoverName().getString().toLowerCase(Locale.ROOT).contains(filter)
                    && !stack.getDescriptionId().toLowerCase(Locale.ROOT).contains(filter)) {
                continue;
            }
            ItemStack unitPrice = SundryPricing.priceFor(stack);
            if (unitPrice == null || unitPrice.isEmpty()) {
                continue;
            }
            int payCount = unitPrice.getCount() * stack.getCount();
            if (payCount <= 0) {
                continue;
            }
            if (SpiritStonePayment.tryPay(npc.getInventory(), unitPrice.getItem(), payCount)) {
                String name = stack.getHoverName().getString();
                int qty = stack.getCount();
                ItemStack soldStack = stack.copy();
                inv.setItem(i, ItemStack.EMPTY);
                if (!npc.acceptInventoryGift(soldStack)) {
                    // Best-effort deposit into NPC inventory; payment already occurred cleanly
                    npc.getInventory().addItem(soldStack);
                }
                int rem = payCount;
                while (rem > 0) {
                    int give = Math.min(rem, unitPrice.getMaxStackSize());
                    aiPlayer.addOrDropItem(new ItemStack(unitPrice.getItem(), give));
                    rem -= give;
                }
                soldItems += qty;
                totalStones += payCount;
                if (soldLog.size() < 4) {
                    soldLog.add(name + "×" + qty);
                }
            }
        }
        if (soldItems > 0) {
            npc.regenerateOffers();
            CompanionIntimacy.trade(aiPlayer, npc);
            aiPlayer.swingAgentHand(InteractionHand.MAIN_HAND);
            aiPlayer.triggerHappy(60);
            String msg = "已向「" + npc.getCultivatorName().getString() + "」售出 "
                    + String.join("、", soldLog) + "（共 " + soldItems + " 件），赚得 " + totalStones + " 枚灵石！";
            aiPlayer.showSpeechBubble(msg, 160);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI交易] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.GREEN));
            }
        } else {
            String msg = filter.isEmpty()
                    ? "背包里暂时没有可安全出售给「" + npc.getCultivatorName().getString() + "」的杂物（或对方灵石不足）。"
                    : "背包里没有匹配「" + arg + "」且对方愿意收购的物品。";
            aiPlayer.showSpeechBubble(msg, 150);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI交易] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
        }
        companion.setTaskStatusText("");
        finish.run();
    }

    /**
     * Gifts a favorite or named item from companion's bag to the nearest WanderingCultivatorEntity.
     */
    public static void handleGift(
            CompanionAgent companion,
            String arg,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        List<WanderingCultivatorEntity> npcs = findNearbyTradingCultivators(level, aiPlayer.blockPosition(), TRADE_SCAN_RADIUS);
        if (npcs.isEmpty()) {
            String msg = "附近 24 格内没有可以赠送礼物的修士。";
            companion.showSpeechBubble(msg, 140);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI交际] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        WanderingCultivatorEntity npc = npcs.get(0);
        if (!approachPoint(companion, npc.position(), actionAge,
                "前往给「" + npc.getCultivatorName().getString() + "」赠礼…", finish)) {
            return;
        }

        String filter = arg == null ? "" : arg.strip().toLowerCase(Locale.ROOT);
        List<Item> favorites = npc.getFavoriteItems();
        Inventory inv = aiPlayer.getInventory();
        int chosenSlot = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) {
                continue;
            }
            if (!filter.isEmpty()) {
                if (s.getHoverName().getString().toLowerCase(Locale.ROOT).contains(filter)) {
                    chosenSlot = i;
                    break;
                }
            } else if (favorites.contains(s.getItem())) {
                chosenSlot = i;
                break;
            }
        }
        if (chosenSlot < 0) {
            List<String> favNames = new ArrayList<>();
            for (Item it : favorites) {
                favNames.add(it.getDescription().getString());
            }
            String msg = "我背包里没有「" + npc.getCultivatorName().getString() + "」喜欢的礼物（TA 喜好："
                    + (favNames.isEmpty() ? "丹药/灵草/法宝" : String.join("、", favNames)) + "）。";
            aiPlayer.showSpeechBubble(msg, 160);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI交际] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        AbstractContainerMenu prev = aiPlayer.containerMenu;
        try {
            WanderingCultivatorMenu menu = new WanderingCultivatorMenu(0, inv, npc);
            aiPlayer.containerMenu = menu;
            ItemStack giftStack = inv.getItem(chosenSlot);
            String giftName = giftStack.getHoverName().getString();
            long fp = Math.max(1L, level.getGameTime());
            CultivatorInteractionService.GiftResult res = CultivatorInteractionService.gift(
                    aiPlayer, menu, npc, chosenSlot, fp);
            if (res.succeeded()) {
                aiPlayer.swingAgentHand(InteractionHand.MAIN_HAND);
                aiPlayer.triggerHappy(65);
                String msg = "已向「" + npc.getCultivatorName().getString() + "」赠送「" + giftName
                        + "」，好感度 +" + res.gain() + "（当前：" + res.after() + "）！";
                aiPlayer.showSpeechBubble(msg, 160);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI交际] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.GREEN));
                }
            } else {
                String msg = "赠礼未能成功（状态：" + res.status().name() + "）。";
                aiPlayer.showSpeechBubble(msg, 140);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI交际] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.YELLOW));
                }
            }
        } finally {
            aiPlayer.containerMenu = prev;
        }
        companion.setTaskStatusText("");
        finish.run();
    }

    /**
     * Quick read-only check used by SmartCraftService & SensoryBridge to see if a nearby cultivator/stall sells an item.
     */
    public static String findNearbySellerHint(ServerLevel level, BlockPos origin, String itemQuery) {
        if (level == null || origin == null || itemQuery == null || itemQuery.isBlank()) {
            return "";
        }
        String low = itemQuery.toLowerCase(Locale.ROOT);
        for (TradingStallBlockEntity stall : findNearbyActiveStalls(level, origin, TRADE_SCAN_RADIUS)) {
            if (stall.product != null && !stall.product.isEmpty()
                    && stall.product.getHoverName().getString().toLowerCase(Locale.ROOT).contains(low)) {
                return "交易摊位";
            }
        }
        for (WanderingCultivatorEntity npc : findNearbyTradingCultivators(level, origin, TRADE_SCAN_RADIUS)) {
            for (MerchantOffer offer : npc.getOffers()) {
                if (!offer.isOutOfStock() && !offer.getResult().isEmpty()
                        && offer.getResult().getHoverName().getString().toLowerCase(Locale.ROOT).contains(low)) {
                    return "修士「" + npc.getCultivatorName().getString() + "」";
                }
            }
        }
        return "";
    }

    /**
     * Compact sensory summary for XiaoxiangSensoryBridge so the LLM knows nearby traders & goods.
     */
    public static String summarizeNearbyTraders(ServerLevel level, BlockPos origin, boolean zh) {
        List<WanderingCultivatorEntity> npcs = findNearbyTradingCultivators(level, origin, 20);
        List<TradingStallBlockEntity> stalls = findNearbyActiveStalls(level, origin, 20);
        if (npcs.isEmpty() && stalls.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < Math.min(3, npcs.size()); i++) {
            WanderingCultivatorEntity npc = npcs.get(i);
            int dist = (int) Math.round(Math.sqrt(npc.blockPosition().distSqr(origin)));
            List<String> samples = new ArrayList<>();
            for (MerchantOffer offer : npc.getOffers()) {
                if (!offer.isOutOfStock() && !offer.getResult().isEmpty()) {
                    samples.add(offer.getResult().getHoverName().getString());
                    if (samples.size() >= 3) {
                        break;
                    }
                }
            }
            parts.add((zh ? "修士" : "Cultivator") + "[" + npc.getCultivatorName().getString() + "]("
                    + dist + "m," + npc.getRealm().displayName().getString()
                    + (samples.isEmpty() ? "" : ",售:" + String.join("、", samples)) + ")");
        }
        for (int i = 0; i < Math.min(2, stalls.size()); i++) {
            TradingStallBlockEntity stall = stalls.get(i);
            int dist = (int) Math.round(Math.sqrt(stall.getBlockPos().distSqr(origin)));
            String pName = stall.product != null && !stall.product.isEmpty()
                    ? stall.product.getHoverName().getString() : "商品";
            parts.add((zh ? "摊位" : "Stall") + "(" + dist + "m,售:" + pName + ")");
        }
        return String.join("; ", parts);
    }

    private static void reportNearbyMarket(
            AiPlayerEntity aiPlayer,
            ServerPlayer notifyOwner,
            List<WanderingCultivatorEntity> npcs,
            List<TradingStallBlockEntity> stalls) {
        if (notifyOwner == null) {
            aiPlayer.showSpeechBubble("附近发现 " + npcs.size() + " 位修士和 " + stalls.size() + " 个摊位可交易！", 140);
            return;
        }
        notifyOwner.sendSystemMessage(Component.literal(
                "=== 附近可交易修士/摊位（由「" + aiPlayer.getName().getString() + "」探查）===")
                .withStyle(ChatFormatting.GOLD));
        for (int i = 0; i < Math.min(4, npcs.size()); i++) {
            WanderingCultivatorEntity npc = npcs.get(i);
            int dist = (int) Math.round(Math.sqrt(npc.blockPosition().distSqr(aiPlayer.blockPosition())));
            int fav = npc.getFavorabilityToward(aiPlayer);
            List<String> goods = new ArrayList<>();
            for (MerchantOffer offer : npc.getOffers()) {
                if (!offer.isOutOfStock() && !offer.getResult().isEmpty()) {
                    goods.add(offer.getResult().getHoverName().getString() + "(" + formatOfferCost(offer) + ")");
                    if (goods.size() >= 5) {
                        break;
                    }
                }
            }
            notifyOwner.sendSystemMessage(Component.literal(
                    "  • 修士「" + npc.getCultivatorName().getString() + "」(" + npc.getRealm().displayName().getString()
                            + " · " + dist + "m · 好感 " + fav + ")："
                            + (goods.isEmpty() ? "暂无现货" : String.join("，", goods)))
                    .withStyle(ChatFormatting.AQUA));
        }
        for (int i = 0; i < Math.min(4, stalls.size()); i++) {
            TradingStallBlockEntity stall = stalls.get(i);
            int dist = (int) Math.round(Math.sqrt(stall.getBlockPos().distSqr(aiPlayer.blockPosition())));
            String prod = stall.product != null && !stall.product.isEmpty()
                    ? stall.product.getHoverName().getString() + "×" + stall.saleAmount : "空摊";
            notifyOwner.sendSystemMessage(Component.literal(
                    "  • 摊位(" + dist + "m)：" + prod + " | 售价：" + formatStallPrices(stall) + " | 库存：" + stall.stock)
                    .withStyle(ChatFormatting.GREEN));
        }
        notifyOwner.sendSystemMessage(Component.literal(
                "  提示：直接打字「去买聚气丹」或 /xxai cmd trade:聚气丹 即可让伙伴前去采购；说「卖杂物」可卖战利品换灵石！")
                .withStyle(ChatFormatting.GRAY));
        aiPlayer.showSpeechBubble("已把附近 " + npcs.size() + " 位修士和 " + stalls.size() + " 个摊位的在售清单发到聊天栏啦！", 140);
    }

    private static List<WanderingCultivatorEntity> findNearbyTradingCultivators(
            ServerLevel level, BlockPos origin, int radius) {
        AABB box = new AABB(origin).inflate(radius, 10, radius);
        List<WanderingCultivatorEntity> found = level.getEntitiesOfClass(
                WanderingCultivatorEntity.class, box,
                e -> e.isAlive() && e.supportsTrade() && !e.isAggressive());
        found.sort(Comparator.comparingDouble(e -> e.blockPosition().distSqr(origin)));
        return found;
    }

    private static List<TradingStallBlockEntity> findNearbyActiveStalls(
            ServerLevel level, BlockPos origin, int radius) {
        List<TradingStallBlockEntity> list = new ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-radius, -6, -radius),
                origin.offset(radius, 6, radius))) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof TradingStallBlockEntity stall && stall.active
                    && stall.product != null && !stall.product.isEmpty()
                    && stall.stock != null && stall.stock.compareTo(BigInteger.ZERO) > 0) {
                list.add(stall);
            }
        }
        list.sort(Comparator.comparingDouble(s -> s.getBlockPos().distSqr(origin)));
        return list;
    }

    private static boolean isProtectedFromAutoSell(ItemStack stack) {
        Item item = stack.getItem();
        return item instanceof SpiritStoneItem
                || item instanceof ProgressionPillItem
                || item instanceof TechniqueBookItem
                || item instanceof SpellBookItem
                || item instanceof StorageBagItem
                || item instanceof SectTokenItem
                || item instanceof TieredItem
                || item instanceof ArmorItem
                || stack.isEdible();
    }

    private static String formatOfferCost(MerchantOffer offer) {
        ItemStack a = offer.getCostA();
        ItemStack b = offer.getCostB();
        String sA = a.isEmpty() ? "" : a.getHoverName().getString() + "×" + a.getCount();
        String sB = b.isEmpty() ? "" : b.getHoverName().getString() + "×" + b.getCount();
        if (!sA.isEmpty() && !sB.isEmpty()) {
            return sA + "+" + sB;
        }
        return !sA.isEmpty() ? sA : (sB.isEmpty() ? "免费" : sB);
    }

    private static String formatStallPrices(TradingStallBlockEntity stall) {
        if (stall.prices == null || stall.prices.isEmpty()) {
            return "未知";
        }
        List<String> parts = new ArrayList<>();
        for (StallAmount amt : stall.prices) {
            if (amt != null) {
                parts.add(amt.toString());
            }
        }
        return String.join("+", parts);
    }

    private static boolean approachPoint(
            CompanionAgent companion, Vec3 target, int actionAge, String statusText, Runnable finish) {
        LivingEntity actor = companion.asEntity();
        companion.lookAtPos(target.x, target.y + 0.5, target.z);
        if (actor.getEyePosition().distanceToSqr(target) <= 20.25) {
            companion.stopMoving();
            return true;
        }
        if (actionAge > 300) {
            companion.stopMoving();
            companion.setTaskStatusText("");
            companion.showSpeechBubble("走不到交易对象旁边，我先停下来等你～", 120);
            finish.run();
            return false;
        }
        companion.setTaskStatusText(statusText);
        if (actionAge % 10 == 0) {
            companion.moveToward(target.x, target.y, target.z, 1.12);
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
