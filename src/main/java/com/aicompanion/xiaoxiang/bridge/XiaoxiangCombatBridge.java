package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.spell.Spell;
import com.xiaoxiang.cultivation.cultivation.spell.SpellPrerequisites;
import com.xiaoxiang.cultivation.cultivation.spell.SpellType;
import com.xiaoxiang.cultivation.event.CapabilityEvents;
import com.xiaoxiang.cultivation.item.SpiritStoneItem;
import com.xiaoxiang.cultivation.network.CastSpellPacket;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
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
            // 1. Enable personal spirit shield if learned and taking damage
            if (aiPlayer.getHealth() < aiPlayer.getMaxHealth() * 0.8f
                    && data.hasSpell(Spell.PERSONAL_SPIRIT_SHIELD)
                    && !data.isSpellEnabled(Spell.PERSONAL_SPIRIT_SHIELD)
                    && data.getCurrentQi() > 20L) {
                data.setSpellEnabled(Spell.PERSONAL_SPIRIT_SHIELD, true);
                CapabilityEvents.syncToClient(aiPlayer);
            }

            // 2. Emergency healing pill or Qi replenishment
            long lastPill = LAST_PILL_TICK.getOrDefault(id, Long.MIN_VALUE);
            if (now - lastPill >= 100L) {
                if (aiPlayer.getHealth() <= aiPlayer.getMaxHealth() * 0.45f) {
                    if (consumeBestCombatPill(aiPlayer, level, true)) {
                        LAST_PILL_TICK.put(id, now);
                        return;
                    }
                } else if (data.getMaxQi() > 0 && data.getCurrentQi() <= data.getMaxQi() / 5L) {
                    if (consumeBestCombatPill(aiPlayer, level, false)) {
                        LAST_PILL_TICK.put(id, now);
                    }
                }
            }

            // 3. Weave active ranged offensive spell on cooldown
            long lastSpell = LAST_SPELL_TICK.getOrDefault(id, Long.MIN_VALUE);
            if (now - lastSpell < 55L) {
                return;
            }
            double distSq = aiPlayer.distanceToSqr(enemy);
            if (distSq < 6.25 || distSq > 324.0 || !aiPlayer.hasLineOfSight(enemy)) {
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
            return false;
        }
        ItemStack stack = inv.getItem(bestSlot);
        ItemStack after = stack.finishUsingItem(level, aiPlayer);
        inv.setItem(bestSlot, after);
        CapabilityEvents.syncToClient(aiPlayer);
        return true;
    }
}
