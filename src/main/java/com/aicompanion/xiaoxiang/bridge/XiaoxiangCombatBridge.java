package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.ImmortalForce;
import com.xiaoxiang.cultivation.cultivation.equipment.EquipmentProcCooldowns;
import com.xiaoxiang.cultivation.cultivation.equipment.TreasureAbility;
import com.xiaoxiang.cultivation.cultivation.equipment.TreasureAbilityService;
import com.xiaoxiang.cultivation.cultivation.spell.Spell;
import com.xiaoxiang.cultivation.cultivation.spell.SpellPrerequisites;
import com.xiaoxiang.cultivation.cultivation.spell.SpellType;
import com.xiaoxiang.cultivation.event.CapabilityEvents;
import com.xiaoxiang.cultivation.event.UnbreakableShieldOrbitHandler;
import com.xiaoxiang.cultivation.item.SpiritStoneItem;
import com.xiaoxiang.cultivation.item.equipment.ActiveTreasureEquipment;
import com.xiaoxiang.cultivation.network.CastSpellPacket;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Automatically weaves Xiaoxiang active spells, passive shields, and emergency pills
 * into AI companion combat turns.
 */
public final class XiaoxiangCombatBridge {
    private static final Map<UUID, Long> LAST_SPELL_TICK = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_PILL_TICK = new ConcurrentHashMap<>();

    private static final Set<String> UNSAFE_AUTO_SPELLS = Set.of(
            "core_self_destruct",
            "void_escape",
            "sword_flight",
            "nascent_soul_out_of_body",
            "formation_teleport",
            "buddha_fire_lotus",
            "glacier_burial",
            "soul_hook",
            "dharma_body_manifestation"
    );

    private XiaoxiangCombatBridge() {
    }

    public static void tickCombat(CompanionAgent companion, ServerLevel level, ServerPlayer owner, LivingEntity enemy) {
        if (!(companion instanceof AiPlayerEntity aiPlayer) || enemy == null || !enemy.isAlive()) {
            return;
        }
        long now = level.getGameTime();
        UUID id = aiPlayer.getUUID();

        // 0. Drive bound Natal Sword sortie natively against combat target
        XiaoxiangFlightAndSwordService.tickNatalSwordCombat(aiPlayer, level, enemy);

        CultivationCapability.get((Player) aiPlayer).ifPresent(data -> {
            // 1. Enable personal spirit shield & defensive bastion treasure when taking damage
            float hpRatio = aiPlayer.getHealth() / Math.max(20.0f, aiPlayer.getMaxHealth());
            if (hpRatio < 0.80f) {
                triggerDefensiveShields(aiPlayer, hpRatio <= 0.55f);
            }

            // 2. Emergency healing pill/food or Qi replenishment
            if (hpRatio <= 0.50f) {
                if (tryEmergencyRecovery(aiPlayer, level, true)) {
                    return;
                }
            } else if (data.getMaxQi() > 0 && data.getCurrentQi() <= data.getMaxQi() / 5L) {
                tryEmergencyRecovery(aiPlayer, level, false);
            }

            // 3. Weave active ranged offensive spell on cooldown (also works while kiting!)
            long lastSpell = LAST_SPELL_TICK.getOrDefault(id, Long.MIN_VALUE);
            if (now - lastSpell < 45L) {
                return;
            }
            double distSq = aiPlayer.distanceToSqr(enemy);
            if (distSq < 4.0 || distSq > 324.0 || !aiPlayer.hasLineOfSight(enemy)) {
                return;
            }
            Spell chosen = pickCombatSpell(aiPlayer, data);
            if (chosen == null) {
                return;
            }
            aiPlayer.lookAtEntity(enemy);
            Vec3 aim = enemy.getEyePosition().subtract(aiPlayer.getEyePosition()).normalize();
            if (CastSpellPacket.tryExecutePlayerActiveSpell(aiPlayer, chosen, aim)) {
                aiPlayer.swingAgentHand(InteractionHand.MAIN_HAND);
                LAST_SPELL_TICK.put(id, now);
            }
        });
    }

    /**
     * Activates passive Personal Spirit Shield and (when urgent) equipped Unbreakable Shield Bastion treasure.
     */
    public static void triggerDefensiveShields(AiPlayerEntity aiPlayer, boolean activateTreasureBastion) {
        if (aiPlayer == null || !aiPlayer.isAlive()) {
            return;
        }
        CultivationCapability.get((Player) aiPlayer).ifPresent(data -> {
            boolean synced = false;
            if (data.hasSpell(Spell.PERSONAL_SPIRIT_SHIELD)
                    && !data.isSpellEnabled(Spell.PERSONAL_SPIRIT_SHIELD)
                    && data.getCurrentQi() > 20L) {
                data.setSpellEnabled(Spell.PERSONAL_SPIRIT_SHIELD, true);
                synced = true;
            }
            if (activateTreasureBastion && UnbreakableShieldOrbitHandler.remainingShields(aiPlayer) <= 0) {
                ItemStack shield = findBastionTreasure(aiPlayer, data);
                if (!shield.isEmpty()) {
                    TreasureAbility ability = TreasureAbility.UNBREAKABLE_SHIELD_BASTION;
                    if (EquipmentProcCooldowns.isReady(aiPlayer, shield, ability)
                            && ImmortalForce.canUse(aiPlayer, shield)
                            && TreasureAbilityService.canAffordActivation(aiPlayer, ability)
                            && TreasureAbilityService.canBeginActivation(aiPlayer)) {
                        TreasureAbilityService.ActivationResult res = TreasureAbilityService.activate(aiPlayer, ability, shield);
                        if (res.success()) {
                            synced = true;
                        }
                    }
                }
            }
            if (synced) {
                CapabilityEvents.syncToClient(aiPlayer);
            }
        });
    }

    /**
     * Consumes the best healing/qi pill (from bag or equipped Storage Bag) or falls back to vanilla food.
     */
    public static boolean tryEmergencyRecovery(AiPlayerEntity aiPlayer, ServerLevel level, boolean preferHealing) {
        if (aiPlayer == null || level == null || !aiPlayer.isAlive()) {
            return false;
        }
        long now = level.getGameTime();
        UUID id = aiPlayer.getUUID();
        long lastPill = LAST_PILL_TICK.getOrDefault(id, Long.MIN_VALUE);
        if (now - lastPill < 80L) {
            return false;
        }
        if (consumeBestCombatPill(aiPlayer, level, preferHealing)) {
            LAST_PILL_TICK.put(id, now);
            return true;
        }
        if (preferHealing) {
            aiPlayer.eatIfNeeded();
        }
        return false;
    }

    private static ItemStack findBastionTreasure(AiPlayerEntity aiPlayer, CultivationData data) {
        for (int slot = 0; slot < CultivationData.TREASURE_SLOT_COUNT; slot++) {
            ItemStack s = data.getEquipmentSlot(slot);
            if (isBastionTreasure(s)) {
                return s;
            }
        }
        ItemStack natal = data.getNatalTreasure();
        if (isBastionTreasure(natal)) {
            return natal;
        }
        for (EquipmentSlot hand : new EquipmentSlot[]{EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND}) {
            ItemStack s = aiPlayer.getItemBySlot(hand);
            if (isBastionTreasure(s)) {
                return s;
            }
        }
        return ItemStack.EMPTY;
    }

    private static boolean isBastionTreasure(ItemStack stack) {
        return stack != null
                && !stack.isEmpty()
                && stack.getItem() instanceof ActiveTreasureEquipment treasure
                && treasure.activeAbility() == TreasureAbility.UNBREAKABLE_SHIELD_BASTION;
    }

    public static Spell pickCombatSpell(AiPlayerEntity aiPlayer, CultivationData data) {
        if (data.getLearnedSpells().isEmpty()) {
            data.ensureSpellsForRealm();
        }
        boolean holdingSword = aiPlayer.getMainHandItem().getItem() instanceof SwordItem;
        Spell best = null;
        int bestScore = Integer.MIN_VALUE;
        for (String spellId : data.getLearnedSpells()) {
            Spell sp = Spell.byId(spellId);
            if (sp == null || sp.type() != SpellType.ACTIVE || sp.isEscapeTechnique()) {
                continue;
            }
            if (sp.isCorpseChannelSpell() || sp.usesHoldChannel() || UNSAFE_AUTO_SPELLS.contains(sp.id())) {
                continue;
            }
            if ((sp == Spell.FLYING_SWORD || sp == Spell.SKY_SPLITTING_SWORD_AURA || sp == Spell.SWORD_RING) && !holdingSword) {
                continue;
            }
            if (!Spell.canCastFor(sp, data) || !SpellPrerequisites.canCast(data, sp)) {
                continue;
            }
            if (data.getCurrentQi() < Math.max(1L, sp.qiCost())) {
                continue;
            }
            int score = sp.damage() * 10 - sp.qiCost() / 20;
            if (score > bestScore) {
                bestScore = score;
                best = sp;
            }
        }
        return best;
    }

    private static boolean consumeBestCombatPill(AiPlayerEntity aiPlayer, ServerLevel level, boolean preferHealing) {
        Inventory inv = aiPlayer.getInventory();
        int bestSlot = -1;
        int bestScore = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            var key = ForgeRegistries.ITEMS.getKey(stack.getItem());
            if (key == null || !"xiaoxiang_cultivation".equals(key.getNamespace())) {
                continue;
            }
            String path = key.getPath();
            int score = 0;
            if (preferHealing) {
                if (path.contains("rejuvenation") || path.contains("heal") || path.contains("recovery") || path.contains("huichun")) {
                    score = 100;
                }
            } else {
                if (path.contains("qi_spring") || path.contains("qi_recovery") || path.contains("huiling")) {
                    score = 95;
                } else if (stack.getItem() instanceof SpiritStoneItem) {
                    score = 60;
                }
            }
            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }
        if (bestSlot < 0) {
            // Also check equipped Storage Bag for emergency healing/qi pills!
            XiaoxiangStorageHelper.InventoryPool pool = XiaoxiangStorageHelper.openPool(aiPlayer, level, null, 0);
            if (pool.hasStorageBag()) {
                for (XiaoxiangStorageHelper.ItemSource src : pool.sources()) {
                    if (src.isMainInventory()) {
                        continue;
                    }
                    java.util.List<ItemStack> pulled = src.extractMatching(s -> {
                        var key = ForgeRegistries.ITEMS.getKey(s.getItem());
                        if (key == null || !"xiaoxiang_cultivation".equals(key.getNamespace())) {
                            return false;
                        }
                        String p = key.getPath();
                        if (preferHealing) {
                            return p.contains("rejuvenation") || p.contains("heal") || p.contains("recovery") || p.contains("huichun");
                        }
                        return p.contains("qi_spring") || p.contains("qi_recovery") || p.contains("huiling")
                                || s.getItem() instanceof SpiritStoneItem;
                    }, 1);
                    if (!pulled.isEmpty()) {
                        ItemStack pill = pulled.get(0);
                        ItemStack after = pill.finishUsingItem(level, aiPlayer);
                        if (!after.isEmpty()) {
                            pool.storePreferBagThenChests(after);
                        }
                        pool.flush();
                        CapabilityEvents.syncToClient(aiPlayer);
                        return true;
                    }
                }
            }
            return false;
        }
        ItemStack stack = inv.getItem(bestSlot);
        ItemStack after = stack.finishUsingItem(level, aiPlayer);
        inv.setItem(bestSlot, after);
        CapabilityEvents.syncToClient(aiPlayer);
        return true;
    }
}
