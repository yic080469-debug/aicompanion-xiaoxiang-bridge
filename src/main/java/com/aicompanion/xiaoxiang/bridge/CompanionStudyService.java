package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.xiaoxiang.AiCompanionXiaoxiangMod;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.RealmLearningRules;
import com.xiaoxiang.cultivation.cultivation.SpiritRootBonusHelper;
import com.xiaoxiang.cultivation.cultivation.refining.RefiningKnowledgeService;
import com.xiaoxiang.cultivation.cultivation.spell.Spell;
import com.xiaoxiang.cultivation.cultivation.spell.SpellPrerequisites;
import com.xiaoxiang.cultivation.cultivation.spell.custom.CustomSpellDefinition;
import com.xiaoxiang.cultivation.cultivation.spell.custom.CustomSpellMutationService;
import com.xiaoxiang.cultivation.cultivation.technique.Technique;
import com.xiaoxiang.cultivation.cultivation.technique.TechniqueLoadoutHelper;
import com.xiaoxiang.cultivation.cultivation.technique.TechniquePrerequisites;
import com.xiaoxiang.cultivation.event.CapabilityEvents;
import com.xiaoxiang.cultivation.item.CustomSpellBookItem;
import com.xiaoxiang.cultivation.item.RefiningBlueprintItem;
import com.xiaoxiang.cultivation.item.RuneInsightItem;
import com.xiaoxiang.cultivation.item.SpellBookItem;
import com.xiaoxiang.cultivation.item.TechniqueBookItem;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Lets AI companions genuinely cultivate in Xiaoxiang Cultivation World:
 * - Ensures every AI cultivator has at least a starter technique equipped (Technique.BASIC_MIND)
 *   so PlayerQiAbsorptionHelper allows natural Qi absorption & meditation progress.
 * - Automatically studies TechniqueBookItem, SpellBookItem, CustomSpellBookItem,
 *   RefiningBlueprintItem, and RuneInsightItem placed into the companion's backpack.
 * - Automatically equips newly learned higher-grade techniques into available technique slots.
 */
public final class CompanionStudyService {
    private static final Map<UUID, Set<String>> NOTIFIED_BLOCKERS = new ConcurrentHashMap<>();

    private CompanionStudyService() {
    }

    public static void clearCache() {
        NOTIFIED_BLOCKERS.clear();
    }

    public static void clearFor(UUID uuid) {
        if (uuid != null) {
            NOTIFIED_BLOCKERS.remove(uuid);
        }
    }

    /**
     * Ensures the AI cultivator has at least one equipped technique (defaults to BASIC_MIND)
     * so they can absorb ambient Qi orbs and gain cultivation progress while meditating.
     */
    public static boolean ensureStarterTechnique(AiPlayerEntity aiPlayer, CultivationData data) {
        if (aiPlayer == null || data == null || data.isSoulState()) {
            return false;
        }
        if (data.hasEquippedTechnique()) {
            return false;
        }
        // First try to equip any already-learned compatible technique
        Technique bestLearned = null;
        int bestRank = Integer.MIN_VALUE;
        for (String id : data.getLearnedTechniques()) {
            Technique t = Technique.byId(id);
            if (t != null
                    && TechniqueLoadoutHelper.canEquipForCurrentState(data, t)
                    && SpiritRootBonusHelper.canLearnTechnique((Player) aiPlayer, t)) {
                int rank = t.grade(data).rank();
                if (rank > bestRank) {
                    bestRank = rank;
                    bestLearned = t;
                }
            }
        }
        if (bestLearned != null && data.equipTechnique(bestLearned.id()) == CultivationData.TechniqueEquipResult.EQUIPPED) {
            return true;
        }
        // Grant & equip starter Basic Mind technique (same starter as Xiaoxiang's own MaidCultivationService)
        Technique starter = Technique.BASIC_MIND;
        data.learnTechnique(starter.id());
        CultivationData.TechniqueEquipResult res = data.equipTechnique(starter.id());
        if (res == CultivationData.TechniqueEquipResult.EQUIPPED) {
            AiCompanionXiaoxiangMod.LOGGER.info(
                    "[AI Companion x Xiaoxiang] Equipped starter technique {} for {}",
                    starter.id(), aiPlayer.getName().getString());
            return true;
        }
        return false;
    }

    /**
     * Scans the companion's 36-slot inventory for cultivation manuals, spell books,
     * refining blueprints, and rune insight scrolls, learning & equipping them automatically.
     *
     * @return summary message of learned items (or empty if nothing new was learned)
     */
    public static String studyInventory(AiPlayerEntity aiPlayer, ServerPlayer owner, boolean manualTrigger) {
        if (aiPlayer == null || aiPlayer.level().isClientSide() || !aiPlayer.isAlive()) {
            return "";
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null || data.isSoulState()) {
            return "";
        }

        List<String> learned = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        Inventory inv = aiPlayer.getInventory();
        boolean changed = ensureStarterTechnique(aiPlayer, data);

        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            Item item = stack.getItem();

            if (item instanceof TechniqueBookItem book) {
                Technique tech = book.technique();
                String techName = tech.displayName().getString();
                if (data.getLearnedTechniques().contains(tech.id())) {
                    if (manualTrigger) {
                        skipped.add("《" + techName + "》(已学会)");
                    }
                    continue;
                }
                Optional<Component> blocker = TechniquePrerequisites.learnBlocker(data, tech);
                if (blocker.isPresent()) {
                    recordBlockerOnce(aiPlayer, owner, "tech:" + tech.id(),
                            "暂时无法参悟功法《" + techName + "》：" + blocker.get().getString(), manualTrigger, skipped);
                    continue;
                }
                if (!SpiritRootBonusHelper.canLearnTechnique((Player) aiPlayer, tech)) {
                    recordBlockerOnce(aiPlayer, owner, "tech_root:" + tech.id(),
                            "暂时无法参悟功法《" + techName + "》（境界/灵根/体质未满足）", manualTrigger, skipped);
                    continue;
                }
                data.learnTechnique(tech.id());
                boolean equipped = tryEquipOrUpgradeTechnique(aiPlayer, data, tech);
                stack.shrink(1);
                changed = true;
                learned.add("功法《" + techName + "》" + (equipped ? "(已自动运功装备)" : "(已收录)"));
                playStudyEffects(aiPlayer);
                continue;
            }

            if (item instanceof SpellBookItem book) {
                Spell spell = book.spell();
                String spellName = spell.displayNameForRealm(data.getRealm()).getString();
                if (data.hasSpell(spell)) {
                    if (manualTrigger) {
                        skipped.add("【" + spellName + "】(已学会)");
                    }
                    continue;
                }
                Optional<Component> blocker = SpellPrerequisites.learnBlocker(data, spell);
                if (blocker.isPresent()) {
                    recordBlockerOnce(aiPlayer, owner, "spell:" + spell.id(),
                            "暂时无法学习法术【" + spellName + "】：" + blocker.get().getString(), manualTrigger, skipped);
                    continue;
                }
                if (!RealmLearningRules.canLearnSpell(data, spell)) {
                    String req = RealmLearningRules.requiredRealmForSpellTier(spell.tier()).displayName().getString();
                    recordBlockerOnce(aiPlayer, owner, "spell_realm:" + spell.id(),
                            "法术【" + spellName + "】需要达到" + req + "才能学习", manualTrigger, skipped);
                    continue;
                }
                if (data.learnSpellReporting(spell)) {
                    stack.shrink(1);
                    changed = true;
                    learned.add("法术【" + spellName + "】");
                    playStudyEffects(aiPlayer);
                }
                continue;
            }

            if (item instanceof CustomSpellBookItem) {
                Optional<CustomSpellDefinition> defOpt = CustomSpellBookItem.readDefinition(stack);
                if (defOpt.isPresent()) {
                    CustomSpellDefinition def = defOpt.get();
                    CultivationData.CustomSpellLearnResult res = CustomSpellMutationService.learn(aiPlayer, def);
                    if (res == CultivationData.CustomSpellLearnResult.LEARNED) {
                        stack.shrink(1);
                        changed = true;
                        learned.add("自创法术【" + def.displayName().getString() + "】");
                        playStudyEffects(aiPlayer);
                    } else if (manualTrigger) {
                        skipped.add("自创法术【" + def.displayName().getString() + "】(" + res.name() + ")");
                    }
                }
                continue;
            }

            if (item instanceof RefiningBlueprintItem bp) {
                String bpName = Component.translatable(RefiningKnowledgeService.scrollTranslationKey(bp.knowledgeId())).getString();
                RefiningKnowledgeService.PersonalStudyResult res = RefiningKnowledgeService.studyPersonal(aiPlayer, bp.knowledgeId());
                if (res == RefiningKnowledgeService.PersonalStudyResult.SUCCESS) {
                    stack.shrink(1);
                    changed = true;
                    learned.add("炼器图纸【" + bpName + "】");
                    playStudyEffects(aiPlayer);
                } else if (manualTrigger) {
                    skipped.add("炼器图纸【" + bpName + "】(已掌握)");
                }
                continue;
            }

            if (item instanceof RuneInsightItem insight) {
                String chName = Component.translatable(insight.chapter().displayKey()).getString();
                if (!data.hasRuneInsight(insight.chapter())) {
                    data.unlockRuneInsight(insight.chapter());
                    stack.shrink(1);
                    changed = true;
                    learned.add("符道感悟【" + chName + "】");
                    playStudyEffects(aiPlayer);
                } else if (manualTrigger) {
                    skipped.add("符道感悟【" + chName + "】(已领悟)");
                }
            }
        }

        if (changed) {
            CapabilityEvents.syncToClient(aiPlayer);
        }

        if (!learned.isEmpty()) {
            String summary = "我刚刚参悟了：" + String.join("、", learned) + "！";
            aiPlayer.showSpeechBubble(summary, 140);
            ServerPlayer notifyTarget = resolveOwner(aiPlayer, owner);
            if (notifyTarget != null) {
                notifyTarget.sendSystemMessage(Component.literal(
                        "[AI修仙] 「" + aiPlayer.getName().getString() + "」" + summary)
                        .withStyle(ChatFormatting.GOLD));
            }
            return summary;
        }

        if (manualTrigger) {
            if (!skipped.isEmpty()) {
                return "背包里的秘籍暂未学习：" + String.join("；", skipped);
            }
            return "背包里没有发现可学习的功法书、法术书、炼器图纸或符道感悟（请先打开她的背包放进去）。";
        }
        return "";
    }

    /**
     * Toggles equipping/unequipping a learned technique on an AI companion from the UI.
     */
    public static String toggleTechnique(AiPlayerEntity aiPlayer, String techId) {
        if (aiPlayer == null || techId == null || techId.isBlank()) {
            return "无效的功法 ID。";
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null) {
            return "无法读取该伙伴的修仙数据。";
        }
        Technique tech = Technique.byId(Technique.normalizeId(techId));
        if (tech == null || !data.getLearnedTechniques().contains(tech.id())) {
            return "该伙伴尚未学会此功法。";
        }
        String name = tech.displayName().getString();
        if (data.isTechniqueEquipped(tech.id())) {
            if (data.getEquippedTechniqueIds().size() <= 1) {
                return "至少需要保留 1 部主修功法，否则无法吸收灵气修炼。";
            }
            data.unequipTechnique(tech.id());
            CapabilityEvents.syncToClient(aiPlayer);
            return "已卸下功法《" + name + "》。";
        }
        if (!TechniqueLoadoutHelper.canEquipForCurrentState(data, tech)) {
            return "当前状态无法装备功法《" + name + "》。";
        }
        CultivationData.TechniqueEquipResult res = data.equipTechnique(tech.id());
        if (res == CultivationData.TechniqueEquipResult.CAPACITY_FULL) {
            // Replace slot 0 if full so user can effortlessly switch main technique
            CultivationData.TechniqueSlotActionResult replace = data.applyTechniqueSlotAction(
                    CultivationData.TechniqueSlotAction.PLACE_OR_REPLACE, -1, 0, tech.id());
            if (replace == CultivationData.TechniqueSlotActionResult.APPLIED) {
                CapabilityEvents.syncToClient(aiPlayer);
                aiPlayer.showSpeechBubble("已改为主修功法《" + name + "》！", 100);
                return "功法槽已满，已将主修功法替换为《" + name + "》！";
            }
            return "功法槽位已满，请先点击卸下某部功法后再装备《" + name + "》。";
        }
        if (res == CultivationData.TechniqueEquipResult.EQUIPPED) {
            CapabilityEvents.syncToClient(aiPlayer);
            aiPlayer.showSpeechBubble("已开始运转功法《" + name + "》！", 100);
            return "已装备功法《" + name + "》！";
        }
        return "功法《" + name + "》装备结果：" + res.name();
    }

    private static boolean tryEquipOrUpgradeTechnique(AiPlayerEntity aiPlayer, CultivationData data, Technique tech) {
        if (!TechniqueLoadoutHelper.canEquipForCurrentState(data, tech)) {
            return false;
        }
        CultivationData.TechniqueEquipResult res = data.equipTechnique(tech.id());
        if (res == CultivationData.TechniqueEquipResult.EQUIPPED) {
            return true;
        }
        if (res == CultivationData.TechniqueEquipResult.CAPACITY_FULL) {
            int newRank = tech.grade(data).rank();
            List<String> slots = data.getEquippedTechniqueSlots();
            int cap = Math.min(data.humanTechniqueCapacity(), slots.size());
            int worstSlot = -1;
            int worstRank = newRank;
            for (int s = 0; s < cap; s++) {
                Technique cur = Technique.byId(slots.get(s));
                int curRank = cur == null ? -1 : cur.grade(data).rank();
                if (curRank < worstRank) {
                    worstRank = curRank;
                    worstSlot = s;
                }
            }
            if (worstSlot >= 0) {
                CultivationData.TechniqueSlotActionResult replaced = data.applyTechniqueSlotAction(
                        CultivationData.TechniqueSlotAction.PLACE_OR_REPLACE, -1, worstSlot, tech.id());
                return replaced == CultivationData.TechniqueSlotActionResult.APPLIED;
            }
        }
        return false;
    }

    private static void recordBlockerOnce(
            AiPlayerEntity aiPlayer,
            ServerPlayer owner,
            String key,
            String message,
            boolean manualTrigger,
            List<String> skipped) {
        if (manualTrigger) {
            skipped.add(message);
            return;
        }
        Set<String> seen = NOTIFIED_BLOCKERS.computeIfAbsent(aiPlayer.getUUID(), k -> ConcurrentHashMap.newKeySet());
        if (seen.add(key)) {
            ServerPlayer target = resolveOwner(aiPlayer, owner);
            if (target != null) {
                target.sendSystemMessage(Component.literal(
                        "[AI修仙] 「" + aiPlayer.getName().getString() + "」" + message)
                        .withStyle(ChatFormatting.YELLOW));
            }
        }
    }

    private static ServerPlayer resolveOwner(AiPlayerEntity aiPlayer, ServerPlayer explicit) {
        if (explicit != null) {
            return explicit;
        }
        if (aiPlayer.ownerId() != null && aiPlayer.getServer() != null) {
            return aiPlayer.getServer().getPlayerList().getPlayer(aiPlayer.ownerId());
        }
        return null;
    }

    private static void playStudyEffects(AiPlayerEntity aiPlayer) {
        if (aiPlayer.level() instanceof ServerLevel sl) {
            sl.playSound(null, aiPlayer.getX(), aiPlayer.getY(), aiPlayer.getZ(),
                    SoundEvents.PLAYER_LEVELUP, SoundSource.PLAYERS, 0.5f, 1.3f);
            sl.sendParticles(ParticleTypes.ENCHANT, aiPlayer.getX(), aiPlayer.getY() + 1.2, aiPlayer.getZ(),
                    16, 0.45, 0.45, 0.45, 0.2);
        }
    }
}
