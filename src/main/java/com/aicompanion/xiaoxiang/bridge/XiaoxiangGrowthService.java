package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.RealmLearningRules;
import com.xiaoxiang.cultivation.cultivation.SpiritRootBonusHelper;
import com.xiaoxiang.cultivation.cultivation.sect.SectSavedData;
import com.xiaoxiang.cultivation.cultivation.sect.SectShopPricing;
import com.xiaoxiang.cultivation.cultivation.spell.Spell;
import com.xiaoxiang.cultivation.cultivation.spell.SpellPrerequisites;
import com.xiaoxiang.cultivation.cultivation.spell.SpellType;
import com.xiaoxiang.cultivation.cultivation.technique.Technique;
import com.xiaoxiang.cultivation.cultivation.technique.TechniqueLoadoutHelper;
import com.xiaoxiang.cultivation.cultivation.technique.TechniquePrerequisites;
import com.xiaoxiang.cultivation.entity.npc.CultivatorInteractionService;
import com.xiaoxiang.cultivation.entity.npc.CultivatorTradePaymentMode;
import com.xiaoxiang.cultivation.entity.npc.WanderingCultivatorEntity;
import com.xiaoxiang.cultivation.inventory.WanderingCultivatorMenu;
import com.xiaoxiang.cultivation.item.SpellBookItem;
import com.xiaoxiang.cultivation.item.SpiritStoneItem;
import com.xiaoxiang.cultivation.item.TechniqueBookItem;
import com.xiaoxiang.cultivation.trading.TradingStallBlockEntity;
import java.math.BigInteger;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;

/**
 * Autonomous cultivation growth service for AI companions:
 * 1) Exchanges the companion's OWN sect contribution (or own spirit stones on manual trigger)
 *    for learnable higher-grade Technique Books & unlearned Spell Books in the Sect Treasury.
 * 2) Automatically purchases learnable upgrade Technique/Spell books from nearby peaceful
 *    Wandering Cultivators or Trading Stalls using ONLY the companion's own Spirit Stones
 *    (never touches player chests), then immediately studies & equips them.
 */
public final class XiaoxiangGrowthService {
    private static final int AUTO_TRADER_SCAN_RADIUS = 14;
    private static final int MANUAL_TRADER_SCAN_RADIUS = 24;

    private XiaoxiangGrowthService() {
    }

    /**
     * Scans the companion's Sect Treasury for learnable higher-grade Technique/Spell books,
     * exchanges one using the companion's own contribution (or own spirit stones if manually requested),
     * and immediately learns & equips it.
     */
    public static String tryExchangeSectBooks(
            AiPlayerEntity aiPlayer, ServerLevel level, ServerPlayer owner, boolean manualTrigger) {
        if (aiPlayer == null || level == null || !aiPlayer.isAlive()) {
            return manualTrigger ? "伙伴当前未在线。" : "";
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null || data.isSoulState()) {
            return manualTrigger ? "当前状态无法在宗门宝库兑换秘籍。" : "";
        }
        String sectId = data.getSectId();
        if (sectId == null || sectId.isBlank()) {
            return manualTrigger ? "当前还是散修，尚未加入宗门（可先点「宗门任务」或让主角先入宗再同步）。" : "";
        }
        if (XiaoxiangStorageHelper.countFreeMainSlots(aiPlayer) <= 0) {
            return manualTrigger ? "背包已满，请先腾出至少 1 个空位后再去宗门淘书。" : "";
        }

        SectSavedData sectData = SectSavedData.get(level);
        int contrib = sectData.memberContribution(sectId, aiPlayer.getUUID());
        if (!manualTrigger && contrib <= 0) {
            return "";
        }

        List<ItemStack> stock = sectData.treasuryVirtualSlots(level, sectId);
        if (stock == null || stock.isEmpty()) {
            return manualTrigger ? "宗门宝库目前空空如也，还没有可兑换的功法/法术秘籍。" : "";
        }

        ItemStack bestContribBook = null;
        int bestContribScore = -1;
        int bestContribCost = Integer.MAX_VALUE;

        ItemStack bestAnyBook = null;
        int bestAnyScore = -1;
        int bestAnyCost = 0;

        for (ItemStack slotStack : stock) {
            if (slotStack == null || slotStack.isEmpty()) {
                continue;
            }
            int score = scoreLearnableBook(aiPlayer, data, slotStack);
            if (score <= 0) {
                continue;
            }
            int cost = SectShopPricing.buyContribution(slotStack, 1);
            if (cost <= 0) {
                continue;
            }
            if (score > bestAnyScore || (score == bestAnyScore && cost < bestAnyCost)) {
                bestAnyScore = score;
                bestAnyBook = slotStack;
                bestAnyCost = cost;
            }
            if (cost <= contrib && (score > bestContribScore || (score == bestContribScore && cost < bestContribCost))) {
                bestContribScore = score;
                bestContribBook = slotStack;
                bestContribCost = cost;
            }
        }

        if (bestAnyBook == null) {
            return manualTrigger
                    ? "宗门宝库里暂时没有比当前更高阶、且符合灵根/境界的可学功法或未学法术（当前贡献：" + contrib + "）。"
                    : "";
        }

        ItemStack chosen = bestContribBook;
        SectSavedData.SectShopPaymentMode payMode = SectSavedData.SectShopPaymentMode.CONTRIBUTION;
        int chosenCost = bestContribCost;

        if (chosen == null) {
            if (!manualTrigger) {
                return "";
            }
            // Manual trigger fallback: try companion's own Spirit Stones (never touch player chests)
            XiaoxiangStorageHelper.InventoryPool ownPool = XiaoxiangStorageHelper.openPool(aiPlayer, level, null, 0);
            if (ownPool.countMatching(s -> s.getItem() instanceof SpiritStoneItem) <= 0) {
                String needName = bestAnyBook.getHoverName().getString();
                return "宗门宝库有可学秘籍「" + needName + "」（需贡献 " + bestAnyCost
                        + "），但当前仅持有 " + contrib + " 贡献且背包没有自带灵石（多做宗门任务即可攒贡献！）。";
            }
            ownPool.stageSpiritStonesIntoMainBag(64);
            chosen = bestAnyBook;
            payMode = SectSavedData.SectShopPaymentMode.SPIRIT_STONE;
            chosenCost = bestAnyCost;
        }

        ItemStack oneCopy = chosen.copy();
        oneCopy.setCount(1);
        String bookName = oneCopy.getHoverName().getString();
        SectSavedData.SectShopTransactionResult res = sectData.applySectShopTransaction(
                level, sectId, aiPlayer, List.of(oneCopy), List.of(), payMode);
        if (!res.successful()) {
            if (manualTrigger) {
                return "宗门宝库兑换「" + bookName + "」未成功（状态：" + res.status().name()
                        + "，需贡献 " + chosenCost + "，当前贡献 " + contrib + "）。";
            }
            return "";
        }

        aiPlayer.swingAgentHand(InteractionHand.MAIN_HAND);
        aiPlayer.triggerHappy(70);
        String studyMsg = CompanionStudyService.studyInventory(aiPlayer, owner, false);
        String payDesc = payMode == SectSavedData.SectShopPaymentMode.CONTRIBUTION
                ? "消耗 " + res.buyContribution() + " 宗门贡献"
                : "用自带灵石";
        String msg = payDesc + "从宗门宝库换得「" + bookName + "」"
                + (studyMsg.isBlank() ? "（已收入背包）！" : "并当场参悟装备！");
        aiPlayer.showSpeechBubble(msg, 160);
        ServerPlayer notify = resolveOwner(aiPlayer, owner);
        if (notify != null) {
            notify.sendSystemMessage(Component.literal(
                    "[AI宗门] 「" + aiPlayer.getName().getString() + "」" + msg)
                    .withStyle(ChatFormatting.GOLD));
        }
        return msg;
    }

    /**
     * Scans nearby peaceful Wandering Cultivators and active Trading Stalls for learnable upgrade
     * Technique/Spell books, purchases the best affordable one using ONLY the companion's own
     * Spirit Stones (and own Storage Bag), and immediately studies & equips it.
     */
    public static String tryAutoBuyNearbyBooks(
            AiPlayerEntity aiPlayer, ServerLevel level, ServerPlayer owner, boolean manualTrigger) {
        if (aiPlayer == null || level == null || !aiPlayer.isAlive()) {
            return manualTrigger ? "伙伴当前未在线。" : "";
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null || data.isSoulState()) {
            return manualTrigger ? "当前状态无法购书。" : "";
        }
        if (XiaoxiangStorageHelper.countFreeMainSlots(aiPlayer) <= 0) {
            return manualTrigger ? "背包已满，请先留出 1 个空位再买秘籍。" : "";
        }

        XiaoxiangStorageHelper.InventoryPool ownPool = XiaoxiangStorageHelper.openPool(aiPlayer, level, null, 0);
        int ownStones = ownPool.countMatching(s -> s.getItem() instanceof SpiritStoneItem);
        if (!manualTrigger && ownStones <= 0) {
            return "";
        }

        int radius = manualTrigger ? MANUAL_TRADER_SCAN_RADIUS : AUTO_TRADER_SCAN_RADIUS;
        BlockPos origin = aiPlayer.blockPosition();

        // 1. Scan nearby peaceful WanderingCultivatorEntity offers
        AABB box = new AABB(origin).inflate(radius, 8, radius);
        List<WanderingCultivatorEntity> npcs = level.getEntitiesOfClass(
                WanderingCultivatorEntity.class,
                box,
                e -> e.isAlive() && e.supportsTrade() && !e.isAggressive());
        npcs.sort(Comparator.comparingDouble(e -> e.blockPosition().distSqr(origin)));

        WanderingCultivatorEntity bestNpc = null;
        int bestOfferIdx = -1;
        int bestNpcScore = -1;
        String bestNpcBook = "";
        MerchantOffer bestOffer = null;

        for (WanderingCultivatorEntity npc : npcs) {
            WanderingCultivatorMenu preview = new WanderingCultivatorMenu(0, aiPlayer.getInventory(), npc);
            MerchantOffers offers = preview.getOffers();
            for (int i = 0; i < offers.size(); i++) {
                MerchantOffer offer = offers.get(i);
                if (offer.isOutOfStock()) {
                    continue;
                }
                ItemStack res = offer.getResult();
                int score = scoreLearnableBook(aiPlayer, data, res);
                if (score <= bestNpcScore) {
                    continue;
                }
                if (canAffordOfferFromPool(ownPool, offer) || manualTrigger) {
                    bestNpc = npc;
                    bestOfferIdx = i;
                    bestNpcScore = score;
                    bestNpcBook = res.getHoverName().getString();
                    bestOffer = offer;
                }
            }
        }

        if (bestNpc != null && bestOfferIdx >= 0) {
            ownPool.stageSpiritStonesIntoMainBag(64);
            AbstractContainerMenu prev = aiPlayer.containerMenu;
            try {
                WanderingCultivatorMenu menu = new WanderingCultivatorMenu(0, aiPlayer.getInventory(), bestNpc);
                aiPlayer.containerMenu = menu;
                CultivatorInteractionService.TradeBatchResult res = CultivatorInteractionService.tradeBatch(
                        aiPlayer, menu, bestNpc, bestOfferIdx, CultivatorTradePaymentMode.ITEM,
                        menu.getOfferRevision(), menu.getOfferFingerprint(bestOfferIdx), 1);
                if (!res.succeeded() && manualTrigger) {
                    CultivatorInteractionService.TradeBatchResult favRes = CultivatorInteractionService.tradeBatch(
                            aiPlayer, menu, bestNpc, bestOfferIdx, CultivatorTradePaymentMode.FAVORABILITY,
                            menu.getOfferRevision(), menu.getOfferFingerprint(bestOfferIdx), 1);
                    if (favRes.succeeded()) {
                        res = favRes;
                    }
                }
                if (res.succeeded() && res.tradedCount() > 0) {
                    aiPlayer.swingAgentHand(InteractionHand.MAIN_HAND);
                    aiPlayer.triggerHappy(70);
                    String studyMsg = CompanionStudyService.studyInventory(aiPlayer, owner, false);
                    String npcName = bestNpc.getCultivatorName().getString();
                    String msg = "用自带灵石向修士「" + npcName + "」购得「" + bestNpcBook + "」"
                            + (studyMsg.isBlank() ? "（已收入背包）！" : "并当场参悟装备！");
                    aiPlayer.showSpeechBubble(msg, 160);
                    ServerPlayer notify = resolveOwner(aiPlayer, owner);
                    if (notify != null) {
                        notify.sendSystemMessage(Component.literal(
                                "[AI淘书] 「" + aiPlayer.getName().getString() + "」" + msg)
                                .withStyle(ChatFormatting.GREEN));
                    }
                    return msg;
                } else if (manualTrigger && bestOffer != null) {
                    String costDesc = bestOffer.getCostA().isEmpty()
                            ? "未知"
                            : bestOffer.getCostA().getHoverName().getString() + "×" + bestOffer.getCostA().getCount();
                    return "附近修士「" + bestNpc.getCultivatorName().getString() + "」在售「" + bestNpcBook
                            + "」（价格：" + costDesc + "），但伙伴自带灵石/好感暂不足以购买。";
                }
            } finally {
                aiPlayer.containerMenu = prev;
            }
        }

        // 2. Scan nearby active TradingStallBlockEntity selling learnable upgrade books
        if (ownStones > 0) {
            TradingStallBlockEntity bestStall = null;
            int bestStallScore = -1;
            String bestStallBook = "";
            for (BlockPos pos : BlockPos.betweenClosed(
                    origin.offset(-radius, -5, -radius),
                    origin.offset(radius, 5, radius))) {
                if (!level.isLoaded(pos)) {
                    continue;
                }
                BlockEntity be = level.getBlockEntity(pos);
                if (!(be instanceof TradingStallBlockEntity stall) || !stall.active
                        || stall.product == null || stall.product.isEmpty()
                        || stall.stock == null || stall.stock.compareTo(BigInteger.ZERO) <= 0) {
                    continue;
                }
                int score = scoreLearnableBook(aiPlayer, data, stall.product);
                if (score > bestStallScore) {
                    bestStallScore = score;
                    bestStall = stall;
                    bestStallBook = stall.product.getHoverName().getString();
                }
            }
            if (bestStall != null) {
                ownPool.stageSpiritStonesIntoMainBag(64);
                if (bestStall.buy(aiPlayer, 1)) {
                    aiPlayer.swingAgentHand(InteractionHand.MAIN_HAND);
                    aiPlayer.triggerHappy(70);
                    String studyMsg = CompanionStudyService.studyInventory(aiPlayer, owner, false);
                    String msg = "在附近交易摊位购得「" + bestStallBook + "」"
                            + (studyMsg.isBlank() ? "（已收入背包）！" : "并当场参悟装备！");
                    aiPlayer.showSpeechBubble(msg, 160);
                    ServerPlayer notify = resolveOwner(aiPlayer, owner);
                    if (notify != null) {
                        notify.sendSystemMessage(Component.literal(
                                "[AI淘书] 「" + aiPlayer.getName().getString() + "」" + msg)
                                .withStyle(ChatFormatting.GREEN));
                    }
                    return msg;
                }
            }
        }

        return manualTrigger ? "附近 " + radius + " 格内的散修与交易摊位暂时没有可学习的新功法或法术书。" : "";
    }

    /**
     * Returns > 0 if the stack is a learnable, unlearned upgrade TechniqueBookItem or SpellBookItem
     * that the companion meets all realm/root/prerequisite rules for; returns 0 otherwise.
     */
    public static int scoreLearnableBook(AiPlayerEntity aiPlayer, CultivationData data, ItemStack stack) {
        if (aiPlayer == null || data == null || stack == null || stack.isEmpty()) {
            return 0;
        }
        if (stack.getItem() instanceof TechniqueBookItem book) {
            Technique tech = book.technique();
            if (tech == null || data.getLearnedTechniques().contains(tech.id())) {
                return 0;
            }
            Optional<Component> blocker = TechniquePrerequisites.learnBlocker(data, tech);
            if (blocker.isPresent()) {
                return 0;
            }
            if (!SpiritRootBonusHelper.canLearnTechnique((Player) aiPlayer, tech)
                    || !TechniqueLoadoutHelper.canEquipForCurrentState(data, tech)) {
                return 0;
            }
            int newRank = tech.grade(data).rank();
            int cap = Math.max(1, data.humanTechniqueCapacity());
            List<String> equipped = data.getEquippedTechniqueIds();
            boolean hasFreeSlot = equipped.size() < cap;
            int worstEquippedRank = Integer.MAX_VALUE;
            for (String tid : equipped) {
                Technique cur = Technique.byId(tid);
                int r = cur == null ? -1 : cur.grade(data).rank();
                if (r < worstEquippedRank) {
                    worstEquippedRank = r;
                }
            }
            if (!hasFreeSlot && newRank <= worstEquippedRank) {
                return 0;
            }
            return 1000 + newRank * 100 + (hasFreeSlot ? 50 : 0);
        }

        if (stack.getItem() instanceof SpellBookItem book) {
            Spell spell = book.spell();
            if (spell == null || data.hasSpell(spell)) {
                return 0;
            }
            if (SpellPrerequisites.learnBlocker(data, spell).isPresent()) {
                return 0;
            }
            if (!RealmLearningRules.canLearnSpell(data, spell)) {
                return 0;
            }
            int tierBonus = spell.tier() != null ? spell.tier().ordinal() * 80 : 0;
            int typeBonus = spell.type() == SpellType.ACTIVE ? 40 : 15;
            return 500 + tierBonus + typeBonus;
        }

        return 0;
    }

    private static boolean canAffordOfferFromPool(
            XiaoxiangStorageHelper.InventoryPool ownPool, MerchantOffer offer) {
        ItemStack costA = offer.getCostA();
        ItemStack costB = offer.getCostB();
        if (!costA.isEmpty()) {
            int haveA = ownPool.countMatching(s -> s.is(costA.getItem()));
            if (haveA < costA.getCount()) {
                return false;
            }
        }
        if (!costB.isEmpty()) {
            int haveB = ownPool.countMatching(s -> s.is(costB.getItem()));
            if (haveB < costB.getCount()) {
                return false;
            }
        }
        return true;
    }

    private static ServerPlayer resolveOwner(AiPlayerEntity aiPlayer, ServerPlayer explicit) {
        if (explicit != null && !(explicit instanceof AiPlayerEntity)) {
            return explicit;
        }
        if (aiPlayer != null && aiPlayer.ownerId() != null && aiPlayer.getServer() != null) {
            ServerPlayer sp = aiPlayer.getServer().getPlayerList().getPlayer(aiPlayer.ownerId());
            if (sp != null && !(sp instanceof AiPlayerEntity)) {
                return sp;
            }
        }
        return null;
    }
}
