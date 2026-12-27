package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.xiaoxiang.roster.CompanionRosterStore;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.CultivationData.ZhenyuanAttr;
import com.xiaoxiang.cultivation.cultivation.PlayerAutoSedimentation;
import com.xiaoxiang.cultivation.cultivation.RealmSedimentation;
import com.xiaoxiang.cultivation.cultivation.ZhenyuanBonusHelper;
import com.xiaoxiang.cultivation.cultivation.spell.Spell;
import com.xiaoxiang.cultivation.cultivation.spell.SpellType;
import com.xiaoxiang.cultivation.cultivation.sword.NatalSwordRules;
import com.xiaoxiang.cultivation.cultivation.technique.Technique;
import com.xiaoxiang.cultivation.event.CapabilityEvents;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;

/**
 * Manages AI companion Zhenyuan (真元) auto-allocation and Realm Sedimentation (境界沉淀):
 * - Allocates unallocated Zhenyuan points proportionally according to a per-companion build style
 *   (SMART / BALANCED / TANK / SWORD / SPELL / MANUAL) with a soft cap on AGILITY so high movement
 *   speed never causes AI pathing to overshoot sky platforms.
 * - Syncs and drives Xiaoxiang Cultivation's native {@link RealmSedimentation} and
 *   {@link PlayerAutoSedimentation} so AI companions build solid foundations just like human players.
 */
public final class XiaoxiangZhenyuanService {
    private static final int DEFAULT_AGILITY_CAP = 25;
    private static final int CAUTIOUS_AGILITY_CAP = 20;

    public enum BuildStyle {
        SMART("SMART", "智能"),
        BALANCED("BALANCED", "均衡"),
        TANK("TANK", "保命"),
        SWORD("SWORD", "剑修"),
        SPELL("SPELL", "法修"),
        MANUAL("MANUAL", "手动");

        private final String id;
        private final String labelZh;

        BuildStyle(String id, String labelZh) {
            this.id = id;
            this.labelZh = labelZh;
        }

        public String id() {
            return id;
        }

        public String labelZh() {
            return labelZh;
        }

        public BuildStyle next() {
            BuildStyle[] all = values();
            return all[(this.ordinal() + 1) % all.length];
        }

        public static BuildStyle parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return SMART;
            }
            String s = raw.strip().toUpperCase(Locale.ROOT);
            for (BuildStyle b : values()) {
                if (b.id.equals(s) || b.labelZh.equals(raw.strip())) {
                    return b;
                }
            }
            if (s.contains("保命") || s.contains("肉") || s.contains("血") || s.contains("防")) return TANK;
            if (s.contains("剑") || s.contains("攻") || s.contains("近战")) return SWORD;
            if (s.contains("法") || s.contains("灵") || s.contains("远程")) return SPELL;
            if (s.contains("均衡") || s.contains("平衡")) return BALANCED;
            if (s.contains("手动") || s.contains("不加") || s.contains("关闭")) return MANUAL;
            return SMART;
        }
    }

    private XiaoxiangZhenyuanService() {
    }

    public static String resolveSlotKey(CompanionAgent companion) {
        return XiaoxiangCombatTactics.resolveSlotKey(companion);
    }

    public static BuildStyle getStyleForSlot(String slotId) {
        return BuildStyle.parse(CompanionRosterStore.getZhenyuanStyle(slotId));
    }

    public static BuildStyle setStyleForSlot(String slotId, BuildStyle style) {
        BuildStyle chosen = style == null ? BuildStyle.SMART : style;
        if (slotId != null && !slotId.isBlank()) {
            CompanionRosterStore.setZhenyuanStyle(slotId, chosen.id());
        }
        return chosen;
    }

    public static BuildStyle cycleStyleForSlot(String slotId) {
        return setStyleForSlot(slotId, getStyleForSlot(slotId).next());
    }

    public static boolean isAutoSedimentForSlot(String slotId) {
        return CompanionRosterStore.isAutoSediment(slotId);
    }

    public static boolean toggleAutoSedimentForSlot(AiPlayerEntity aiPlayer, String slotId) {
        boolean next = !CompanionRosterStore.isAutoSediment(slotId);
        CompanionRosterStore.setAutoSediment(slotId, next);
        if (aiPlayer != null) {
            CultivationCapability.get((Player) aiPlayer).ifPresent(data -> {
                data.setAutoSedimentation(next);
                if (next && RealmSedimentation.canExchange(data)) {
                    RealmSedimentation.exchangeAll(data);
                }
                CapabilityEvents.syncToClient(aiPlayer);
            });
        }
        return next;
    }

    /**
     * Synchronizes persisted auto-sedimentation flag onto CultivationData and ticks native
     * 1-second sedimentation when enabled.
     */
    public static void tickOneSecondSedimentation(AiPlayerEntity aiPlayer) {
        if (aiPlayer == null || aiPlayer.level().isClientSide() || !aiPlayer.isAlive()) {
            return;
        }
        String slotKey = resolveSlotKey(aiPlayer);
        boolean wantAuto = CompanionRosterStore.isAutoSediment(slotKey);
        CultivationCapability.get((Player) aiPlayer).ifPresent(data -> {
            if (data.isSoulState()) {
                return;
            }
            if (data.isAutoSedimentation() != wantAuto) {
                data.setAutoSedimentation(wantAuto);
            }
            if (wantAuto) {
                PlayerAutoSedimentation.applySecond(aiPlayer, data);
            }
        });
    }

    /**
     * Returns true when automatic (background) breakthrough should pause to let the companion
     * finish sedimenting excess cultivation progress at this stage.
     * Manual player-triggered breakthrough always bypasses this check.
     */
    public static boolean shouldDeferAutoBreakthroughForSediment(AiPlayerEntity aiPlayer, CultivationData data) {
        if (aiPlayer == null || data == null) {
            return false;
        }
        String slotKey = resolveSlotKey(aiPlayer);
        if (!CompanionRosterStore.isAutoSediment(slotKey) && !data.isAutoSedimentation()) {
            return false;
        }
        // If another sedimentation step is affordable right now, exchange instead of rushing breakthrough
        return RealmSedimentation.canExchange(data);
    }

    /**
     * Automatically allocates unallocated Zhenyuan points according to the companion's build style.
     * Returns a human-readable summary if points were spent (or on manual trigger), else empty string.
     */
    public static String autoAllocateZhenyuan(
            AiPlayerEntity aiPlayer, ServerPlayer notifyOwner, boolean manualTrigger) {
        if (aiPlayer == null || aiPlayer.level().isClientSide() || !aiPlayer.isAlive()) {
            return "";
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null || data.isSoulState()) {
            return "";
        }

        String slotKey = resolveSlotKey(aiPlayer);
        BuildStyle configured = getStyleForSlot(slotKey);
        if (configured == BuildStyle.MANUAL) {
            return manualTrigger
                    ? "当前真元加点模式为「手动」，未自动分配（待分配真元：" + data.getUnallocatedZhenyuan() + "）。"
                    : "";
        }

        int unallocated = data.getUnallocatedZhenyuan();
        if (unallocated <= 0) {
            return manualTrigger ? "当前没有未分配真元点。" : "";
        }

        BuildStyle effective = configured == BuildStyle.SMART
                ? resolveSmartStyle(aiPlayer, data, slotKey)
                : configured;
        double[] weights = weightsFor(effective);
        int agilityCap = (effective == BuildStyle.TANK || effective == BuildStyle.SPELL)
                ? CAUTIOUS_AGILITY_CAP
                : DEFAULT_AGILITY_CAP;

        int maxSpend = manualTrigger ? Math.min(unallocated, 256) : Math.min(unallocated, 64);
        int[] spentCounts = new int[5];
        int totalSpent = 0;

        for (int i = 0; i < maxSpend; i++) {
            ZhenyuanAttr pick = pickNextAttr(data, weights, agilityCap);
            if (pick == null || !data.spendZhenyuanOn(pick)) {
                break;
            }
            spentCounts[pick.ordinal()]++;
            totalSpent++;
        }

        if (totalSpent <= 0) {
            return "";
        }

        CapabilityEvents.syncToClient(aiPlayer);
        // Heal up newly gained max-HP headroom gently when out of combat
        float newMaxHp = aiPlayer.getMaxHealth();
        if (aiPlayer.getHealth() > 0.0F && aiPlayer.getHealth() < newMaxHp && aiPlayer.hurtTime <= 0) {
            float bonusHp = (float) (spentCounts[ZhenyuanAttr.CONSTITUTION.ordinal()] * ZhenyuanBonusHelper.HP_PER_POINT);
            if (bonusHp > 0.0F) {
                aiPlayer.setHealth(Math.min(newMaxHp, aiPlayer.getHealth() + bonusHp));
            }
        }

        String styleDesc = configured == BuildStyle.SMART
                ? "智能·" + effective.labelZh()
                : effective.labelZh();
        String breakdown = formatBreakdown(spentCounts);
        String msg = String.format(Locale.ROOT,
                "已按「%s」分配 %d 点真元（%s），当前体%d/力%d/法%d/气%d/敏%d（气血上限 %.0f）！",
                styleDesc,
                totalSpent,
                breakdown,
                data.getAttrConstitution(),
                data.getAttrPhysique(),
                data.getAttrSpellPower(),
                data.getAttrQiSea(),
                data.getAttrAgility(),
                aiPlayer.getMaxHealth());

        if (manualTrigger || totalSpent >= 3) {
            ServerPlayer target = notifyOwner;
            if (target == null && aiPlayer.ownerId() != null && aiPlayer.getServer() != null) {
                target = aiPlayer.getServer().getPlayerList().getPlayer(aiPlayer.ownerId());
            }
            if (target != null) {
                target.sendSystemMessage(Component.literal("[AI真元] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.GOLD));
            }
        }
        return msg;
    }

    /**
     * Immediately exchanges all affordable sedimentation progress into Zhenyuan and allocates it.
     */
    public static String sedimentAndAllocateNow(AiPlayerEntity aiPlayer, ServerPlayer owner) {
        if (aiPlayer == null || !aiPlayer.isAlive()) {
            return "伙伴未在线。";
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null || data.isSoulState()) {
            return "当前状态无法沉淀真元。";
        }
        int gained = RealmSedimentation.canExchange(data) ? RealmSedimentation.exchangeAll(data) : 0;
        if (gained > 0) {
            CapabilityEvents.syncToClient(aiPlayer);
        }
        String allocMsg = autoAllocateZhenyuan(aiPlayer, owner, true);
        if (gained > 0) {
            return "本次沉淀获得 " + gained + " 点真元（累计沉淀 " + RealmSedimentation.total(data) + " 次）；" + allocMsg;
        }
        if (data.getUnallocatedZhenyuan() == 0 && allocMsg.contains("没有未分配")) {
            return "当前修为尚不足一次沉淀（需修为 " + RealmSedimentation.nextCost(data)
                    + "，当前 " + data.getCultivationProgress() + "），已沉淀 " + RealmSedimentation.total(data) + " 次。";
        }
        return allocMsg;
    }

    public static String buildCompactSummary(CultivationData data) {
        if (data == null) {
            return "真元:未初始化";
        }
        int unalloc = data.getUnallocatedZhenyuan();
        int sedTotal = RealmSedimentation.total(data);
        return String.format(Locale.ROOT,
                "真元待分:%d·沉淀:%d | 体%d/力%d/法%d/气%d/敏%d",
                unalloc,
                sedTotal,
                data.getEffectiveAttrConstitution(),
                data.getEffectiveAttrPhysique(),
                data.getEffectiveAttrSpellPower(),
                data.getEffectiveAttrQiSea(),
                data.getEffectiveAttrAgility());
    }

    private static BuildStyle resolveSmartStyle(AiPlayerEntity aiPlayer, CultivationData data, String slotKey) {
        XiaoxiangCombatTactics.CombatStance stance = XiaoxiangCombatTactics.getStanceForSlot(slotKey);
        if (stance == XiaoxiangCombatTactics.CombatStance.DEFENSIVE) {
            return BuildStyle.TANK;
        }
        int activeAttackSpells = 0;
        for (String sid : data.getLearnedSpells()) {
            Spell sp = Spell.byId(sid);
            if (sp != null && sp.type() == SpellType.ACTIVE && !sp.isEscapeTechnique()) {
                activeAttackSpells++;
            }
        }
        boolean hasSword = aiPlayer.getMainHandItem().getItem() instanceof SwordItem
                || data.getEquippedTechniqueIds().contains(Technique.NATAL_SWORD_ART.id())
                || NatalSwordRules.slotHasBoundSword(data)
                || hasFlightSwordInTreasures(data);
        if (activeAttackSpells >= 3 && !hasSword) {
            return BuildStyle.SPELL;
        }
        if (hasSword && stance == XiaoxiangCombatTactics.CombatStance.AGGRESSIVE) {
            return BuildStyle.SWORD;
        }
        if (activeAttackSpells >= 2 && hasSword) {
            return BuildStyle.BALANCED;
        }
        if (hasSword) {
            return BuildStyle.SWORD;
        }
        if (activeAttackSpells >= 2) {
            return BuildStyle.SPELL;
        }
        return BuildStyle.BALANCED;
    }

    private static boolean hasFlightSwordInTreasures(CultivationData data) {
        for (int i = 0; i < 4; i++) {
            ItemStack s = data.getEquipmentSlot(i);
            if (s != null && !s.isEmpty() && s.getItem() instanceof SwordItem) {
                return true;
            }
        }
        ItemStack natal = data.getNatalTreasure();
        return natal != null && !natal.isEmpty() && natal.getItem() instanceof SwordItem;
    }

    // Order matches ZhenyuanAttr.ordinal(): [CONSTITUTION, PHYSIQUE, AGILITY, SPELL_POWER, QI_SEA]
    private static double[] weightsFor(BuildStyle style) {
        return switch (style) {
            case TANK -> new double[]{0.50, 0.15, 0.05, 0.10, 0.20};
            case SWORD -> new double[]{0.35, 0.35, 0.05, 0.10, 0.15};
            case SPELL -> new double[]{0.30, 0.05, 0.05, 0.35, 0.25};
            default -> new double[]{0.35, 0.25, 0.05, 0.20, 0.15}; // BALANCED
        };
    }

    private static ZhenyuanAttr pickNextAttr(CultivationData data, double[] weights, int agilityCap) {
        int[] cur = {
                data.getAttrConstitution(),
                data.getAttrPhysique(),
                data.getAttrAgility(),
                data.getAttrSpellPower(),
                data.getAttrQiSea()
        };
        boolean allowAgility = cur[2] < agilityCap;

        double activeWeightSum = 0.0;
        double activePointSum = 0.0;
        for (int i = 0; i < 5; i++) {
            if (i == 2 && !allowAgility) {
                continue;
            }
            activeWeightSum += weights[i];
            activePointSum += cur[i];
        }
        if (activeWeightSum <= 0.0) {
            return ZhenyuanAttr.CONSTITUTION;
        }

        double nextTotal = activePointSum + 1.0;
        int bestIdx = 0;
        double bestDeficit = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 5; i++) {
            if (i == 2 && !allowAgility) {
                continue;
            }
            double target = nextTotal * (weights[i] / activeWeightSum);
            double deficit = target - cur[i];
            if (deficit > bestDeficit) {
                bestDeficit = deficit;
                bestIdx = i;
            }
        }
        return ZhenyuanAttr.values()[bestIdx];
    }

    private static String formatBreakdown(int[] counts) {
        StringBuilder sb = new StringBuilder();
        appendPart(sb, "体+", counts[ZhenyuanAttr.CONSTITUTION.ordinal()]);
        appendPart(sb, "力+", counts[ZhenyuanAttr.PHYSIQUE.ordinal()]);
        appendPart(sb, "法+", counts[ZhenyuanAttr.SPELL_POWER.ordinal()]);
        appendPart(sb, "气+", counts[ZhenyuanAttr.QI_SEA.ordinal()]);
        appendPart(sb, "敏+", counts[ZhenyuanAttr.AGILITY.ordinal()]);
        return sb.length() == 0 ? "无" : sb.toString();
    }

    private static void appendPart(StringBuilder sb, String prefix, int val) {
        if (val <= 0) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(" ");
        }
        sb.append(prefix).append(val);
    }
}
