package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.xiaoxiang.AiCompanionXiaoxiangMod;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.HongmengPurpleQi;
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
import com.xiaoxiang.cultivation.inventory.TreasureItemPredicate;
import com.xiaoxiang.cultivation.item.CustomSpellBookItem;
import com.xiaoxiang.cultivation.item.RefiningBlueprintItem;
import com.xiaoxiang.cultivation.item.RuneInsightItem;
import com.xiaoxiang.cultivation.item.SpellBookItem;
import com.xiaoxiang.cultivation.item.TechniqueBookItem;
import com.xiaoxiang.cultivation.item.equipment.TreasureEquipment;
import com.xiaoxiang.cultivation.item.weapon.TieredWeapon;
import com.xiaoxiang.cultivation.util.SectTokenAccessCache;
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
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DiggerItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.item.Tiers;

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
     * Manages equipping, promoting to main slot (slot 0), replacing, or unequipping a learned technique.
     * Supports prefixes:
     * - "unequip:<id>" -> unequip technique (keeps at least 1 equipped)
     * - "main:<id>"    -> promote or replace directly into Slot 0 (主修功法)
     * - "<id>"         -> if unequipped: equip (or replace Slot 0 if full); if auxiliary: promote to Slot 0
     */
    public static String toggleTechnique(AiPlayerEntity aiPlayer, String rawCommand) {
        if (aiPlayer == null || rawCommand == null || rawCommand.isBlank()) {
            return "无效的功法指令。";
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null) {
            return "无法读取该伙伴的修仙数据。";
        }
        String mode = "smart";
        String rawId = rawCommand.strip();
        if (rawId.startsWith("unequip:")) {
            mode = "unequip";
            rawId = rawId.substring("unequip:".length()).strip();
        } else if (rawId.startsWith("main:")) {
            mode = "main";
            rawId = rawId.substring("main:".length()).strip();
        }
        Technique tech = Technique.byId(Technique.normalizeId(rawId));
        if (tech == null || !data.getLearnedTechniques().contains(tech.id())) {
            return "该伙伴尚未学会此功法。";
        }
        String name = tech.displayName().getString();
        List<String> slots = data.getEquippedTechniqueSlots();
        int currentSlot = -1;
        for (int i = 0; i < slots.size(); i++) {
            if (tech.id().equals(slots.get(i))) {
                currentSlot = i;
                break;
            }
        }

        if ("unequip".equals(mode)) {
            if (currentSlot < 0) {
                return "功法《" + name + "》当前未装备。";
            }
            if (data.getEquippedTechniqueIds().size() <= 1) {
                return "至少需要保留 1 部主修功法，否则无法吸收灵气修炼。";
            }
            data.unequipTechnique(tech.id());
            CapabilityEvents.syncToClient(aiPlayer);
            return "已卸下功法《" + name + "》。";
        }

        if ("main".equals(mode) || currentSlot > 0) {
            if (!TechniqueLoadoutHelper.canEquipForCurrentState(data, tech)) {
                return "当前状态无法装备功法《" + name + "》。";
            }
            CultivationData.TechniqueSlotActionResult res;
            if (currentSlot > 0) {
                res = data.applyTechniqueSlotAction(
                        CultivationData.TechniqueSlotAction.MOVE_OR_SWAP, currentSlot, 0, tech.id());
            } else {
                res = data.applyTechniqueSlotAction(
                        CultivationData.TechniqueSlotAction.PLACE_OR_REPLACE, -1, 0, tech.id());
            }
            if (res == CultivationData.TechniqueSlotActionResult.APPLIED) {
                CapabilityEvents.syncToClient(aiPlayer);
                aiPlayer.showSpeechBubble("已切换主修功法为《" + name + "》！", 100);
                return "已将主修功法替换为《" + name + "》！";
            }
            return "无法将《" + name + "》设为主修功法（" + res.name() + "）。";
        }

        if (currentSlot == 0) {
            return "《" + name + "》已是当前主修功法（点其他功法可替换，按住 Shift+左键可卸下辅修）。";
        }

        if (!TechniqueLoadoutHelper.canEquipForCurrentState(data, tech)) {
            return "当前状态无法装备功法《" + name + "》。";
        }
        CultivationData.TechniqueEquipResult res = data.equipTechnique(tech.id());
        if (res == CultivationData.TechniqueEquipResult.CAPACITY_FULL) {
            CultivationData.TechniqueSlotActionResult replace = data.applyTechniqueSlotAction(
                    CultivationData.TechniqueSlotAction.PLACE_OR_REPLACE, -1, 0, tech.id());
            if (replace == CultivationData.TechniqueSlotActionResult.APPLIED) {
                CapabilityEvents.syncToClient(aiPlayer);
                aiPlayer.showSpeechBubble("已改为主修功法《" + name + "》！", 100);
                return "功法槽已满，已将主修功法替换为《" + name + "》！";
            }
            return "功法槽位已满，请先按住 Shift+左键卸下某部辅修功法后再装备《" + name + "》。";
        }
        if (res == CultivationData.TechniqueEquipResult.EQUIPPED) {
            CapabilityEvents.syncToClient(aiPlayer);
            aiPlayer.showSpeechBubble("已开始运转功法《" + name + "》！", 100);
            return "已装备功法《" + name + "》！";
        }
        return "功法《" + name + "》装备结果：" + res.name();
    }

    /**
     * Automatically equips the best armor, mainhand weapon (if empty), and compatible
     * Xiaoxiang treasures / accessories / storage bag from the companion's backpack.
     * Also rescues any plain vanilla tools (axes/pickaxes/shovels/hoes/wood-stone swords)
     * that were mistakenly placed in Xiaoxiang's 4 Treasure slots back into the backpack.
     */
    public static String autoEquipBestGear(CompanionAgent companion) {
        if (companion == null) {
            return "未找到目标伙伴。";
        }
        companion.equipBestArmorFromInventory();
        int cultEquipped = 0;
        int rescuedTools = 0;
        boolean equippedWeapon = false;
        if (companion instanceof AiPlayerEntity ap) {
            Inventory inv = ap.getInventory();
            CultivationData data = CultivationCapability.get((Player) ap).orElse(null);
            if (data != null) {
                rescuedTools = rescuePlainToolsFromTreasureSlots(ap, data);
            }
            // Fill empty mainhand with best cultivation weapon / sword from backpack
            if (ap.getMainHandItem().isEmpty()) {
                int bestIdx = -1;
                int bestScore = 0;
                for (int i = 0; i < 36; i++) {
                    ItemStack s = inv.getItem(i);
                    if (s.isEmpty()) continue;
                    int score = scoreMainHandWeapon(s);
                    if (score > bestScore) {
                        bestScore = score;
                        bestIdx = i;
                    }
                }
                if (bestIdx >= 0) {
                    ap.setItemSlot(EquipmentSlot.MAINHAND, inv.removeItem(bestIdx, 1));
                    equippedWeapon = true;
                }
            }
            if (data != null) {
                // Pass 1: Genuine Xiaoxiang treasures, accessories, sect tokens, storage bags (highest tier first)
                cultEquipped += equipCultivationPass(inv, data, false);
                // Pass 2: Quality combat swords (iron+ / modded non-wood-stone swords) for remaining empty treasure slots
                cultEquipped += equipCultivationPass(inv, data, true);
                if (cultEquipped > 0 || rescuedTools > 0) {
                    SectTokenAccessCache.invalidatePlayer(ap);
                    CapabilityEvents.syncToClient(ap);
                }
            }
        }
        String name = companion.asEntity().getName().getString();
        if (cultEquipped > 0 || equippedWeapon || rescuedTools > 0) {
            StringBuilder sb = new StringBuilder("已为「").append(name).append("」自动整理装备");
            if (rescuedTools > 0) {
                sb.append("，将 ").append(rescuedTools).append(" 件普通工具从法宝栏退回背包");
            }
            if (equippedWeapon) {
                sb.append("，装备主手武器");
            }
            if (cultEquipped > 0) {
                sb.append("，穿戴 ").append(cultEquipped).append(" 件法宝/饰品");
            }
            return sb.append("！").toString();
        }
        return "已为「" + name + "」检查并穿戴背包内最优护甲与修仙法宝。";
    }

    /**
     * Gentle periodic background equipment hygiene:
     * - Moves plain vanilla tools (axes/pickaxes/shovels/hoes/wood-stone swords) out of Treasure slots back to bag.
     * - Auto-equips newly looted genuine TreasureEquipment / AccessoryEquipment / StorageBagItem into empty slots.
     */
    public static int autoEquipRealTreasuresFromBag(AiPlayerEntity ap) {
        if (ap == null || ap.level().isClientSide() || !ap.isAlive()) {
            return 0;
        }
        CultivationData data = CultivationCapability.get((Player) ap).orElse(null);
        if (data == null || data.isSoulState()) {
            return 0;
        }
        int rescued = rescuePlainToolsFromTreasureSlots(ap, data);
        int equipped = equipCultivationPass(ap.getInventory(), data, false);
        if (rescued > 0 || equipped > 0) {
            SectTokenAccessCache.invalidatePlayer(ap);
            CapabilityEvents.syncToClient(ap);
        }
        return equipped;
    }

    public static boolean isGenuineTreasure(ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && (stack.getItem() instanceof TreasureEquipment || stack.getItem() instanceof TieredWeapon);
    }

    private static boolean isQualityCombatSword(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof SwordItem sword)) {
            return false;
        }
        if (sword.getTier() == Tiers.WOOD || sword.getTier() == Tiers.STONE) {
            return false;
        }
        return TreasureItemPredicate.isTreasure(stack);
    }

    private static boolean isPlainToolInTreasureSlot(ItemStack stack) {
        if (stack == null || stack.isEmpty() || isGenuineTreasure(stack)) {
            return false;
        }
        Item item = stack.getItem();
        if (item instanceof DiggerItem) {
            return true;
        }
        if (item instanceof SwordItem sword) {
            return sword.getTier() == Tiers.WOOD || sword.getTier() == Tiers.STONE;
        }
        return false;
    }

    private static int scoreMainHandWeapon(ItemStack stack) {
        Item item = stack.getItem();
        if (item instanceof TieredWeapon tw) {
            return 300 + tw.tier().ordinal() * 25 + (tw.isSwordWeapon() ? 15 : 0);
        }
        if (item instanceof TreasureEquipment te) {
            return 220 + te.equipmentTier().ordinal() * 20;
        }
        if (item instanceof SwordItem sword) {
            if (sword.getTier() == Tiers.WOOD) return 80;
            if (sword.getTier() == Tiers.STONE) return 95;
            return 130;
        }
        if (item instanceof TieredItem) {
            return 45;
        }
        return 0;
    }

    private static int rescuePlainToolsFromTreasureSlots(AiPlayerEntity ap, CultivationData data) {
        Inventory inv = ap.getInventory();
        int rescued = 0;
        for (int i = 0; i < 4; i++) {
            ItemStack cur = data.getEquipmentSlot(i);
            if (!isPlainToolInTreasureSlot(cur)) {
                continue;
            }
            if (inv.getFreeSlot() < 0) {
                continue;
            }
            ItemStack moving = cur.copy();
            if (inv.add(moving)) {
                data.setEquipmentSlot(i, ItemStack.EMPTY);
                rescued++;
            }
        }
        return rescued;
    }

    private static int equipCultivationPass(Inventory inv, CultivationData data, boolean qualitySwordsOnly) {
        int equipped = 0;
        // Pick best matching item from backpack repeatedly until no empty target slot matches
        for (int guard = 0; guard < 14; guard++) {
            int bestBagSlot = -1;
            int bestTargetSlot = -1;
            int bestPriority = Integer.MIN_VALUE;
            for (int bag = 0; bag < 36; bag++) {
                ItemStack s = inv.getItem(bag);
                if (s.isEmpty()) {
                    continue;
                }
                int targetSlot = findEmptyCultivationSlotFor(data, s, qualitySwordsOnly);
                if (targetSlot < 0) {
                    continue;
                }
                int prio = scoreCultivationItem(s);
                if (prio > bestPriority) {
                    bestPriority = prio;
                    bestBagSlot = bag;
                    bestTargetSlot = targetSlot;
                }
            }
            if (bestBagSlot < 0 || bestTargetSlot < 0) {
                break;
            }
            ItemStack bagStack = inv.getItem(bestBagSlot);
            ItemStack one = bagStack.split(1);
            if (bagStack.isEmpty()) {
                inv.setItem(bestBagSlot, ItemStack.EMPTY);
            }
            data.setEquipmentSlot(bestTargetSlot, one);
            equipped++;
        }
        return equipped;
    }

    private static int scoreCultivationItem(ItemStack stack) {
        Item item = stack.getItem();
        if (item instanceof TieredWeapon tw) {
            return 300 + tw.tier().ordinal() * 30;
        }
        if (item instanceof TreasureEquipment te) {
            return 250 + te.equipmentTier().ordinal() * 30;
        }
        if (TreasureItemPredicate.isAccessory(stack)) {
            return 200;
        }
        if (TreasureItemPredicate.isStorageBag(stack)) {
            return 220;
        }
        return 100;
    }

    private static int findEmptyCultivationSlotFor(CultivationData data, ItemStack stack, boolean qualitySwordsOnly) {
        if (!qualitySwordsOnly && TreasureItemPredicate.isStorageBag(stack)) {
            int s = CultivationData.STORAGE_BAG_SLOT;
            return data.isEquipmentSlotUnlocked(s) && !HongmengPurpleQi.locked(data, s) && data.getEquipmentSlot(s).isEmpty() ? s : -1;
        }
        if (!qualitySwordsOnly && TreasureItemPredicate.isAccessory(stack)) {
            for (int i = 4; i < 12; i++) {
                if (data.isEquipmentSlotUnlocked(i) && !HongmengPurpleQi.locked(data, i)
                        && data.getEquipmentSlot(i).isEmpty()
                        && TreasureItemPredicate.mayPlaceInEquipmentSlot(i, stack)) {
                    return i;
                }
            }
            return -1;
        }
        boolean allowedTreasure = qualitySwordsOnly ? isQualityCombatSword(stack) : isGenuineTreasure(stack);
        if (allowedTreasure && TreasureItemPredicate.isTreasure(stack)) {
            for (int i = 0; i < 4; i++) {
                if (data.isEquipmentSlotUnlocked(i) && !HongmengPurpleQi.locked(data, i)
                        && data.getEquipmentSlot(i).isEmpty()
                        && TreasureItemPredicate.mayPlaceInEquipmentSlot(i, stack)) {
                    return i;
                }
            }
        }
        return -1;
    }

    public static String summarizeEquipment(CompanionAgent companion) {
        if (companion == null) {
            return "无装备";
        }
        LivingEntity actor = companion.asEntity();
        int armorCount = 0;
        for (EquipmentSlot s : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            if (!actor.getItemBySlot(s).isEmpty()) {
                armorCount++;
            }
        }
        ItemStack main = actor.getMainHandItem();
        String mainName = main.isEmpty() ? "空手" : main.getHoverName().getString();
        if (mainName.length() > 8) {
            mainName = mainName.substring(0, 7) + "…";
        }
        if (actor instanceof AiPlayerEntity ap) {
            CultivationData data = CultivationCapability.get((Player) ap).orElse(null);
            if (data != null) {
                int treasures = 0;
                for (int i = 0; i < 4; i++) {
                    if (!data.getEquipmentSlot(i).isEmpty()) treasures++;
                }
                int accessories = 0;
                for (int i = 4; i < 12; i++) {
                    if (!data.getEquipmentSlot(i).isEmpty()) accessories++;
                }
                boolean hasNatal = !data.getNatalTreasure().isEmpty();
                return "护甲" + armorCount + "/4·手:" + mainName
                        + "·法宝" + treasures + "/4·饰" + accessories
                        + (hasNatal ? "·有本命" : "");
            }
        }
        return "护甲" + armorCount + "/4·主手:" + mainName;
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
