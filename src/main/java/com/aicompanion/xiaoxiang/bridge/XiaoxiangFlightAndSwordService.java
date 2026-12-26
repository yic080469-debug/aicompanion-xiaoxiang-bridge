package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.AiActionCommand;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.realm.Realm;
import com.xiaoxiang.cultivation.cultivation.spell.Spell;
import com.xiaoxiang.cultivation.cultivation.sword.NatalSwordRules;
import com.xiaoxiang.cultivation.cultivation.technique.Technique;
import com.xiaoxiang.cultivation.event.CapabilityEvents;
import com.xiaoxiang.cultivation.event.NatalSwordBondService;
import com.xiaoxiang.cultivation.event.NatalSwordSortieHandler;
import com.xiaoxiang.cultivation.event.SwordFlightHandler;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.phys.Vec3;

/**
 * Native realm-gated Sword Flight (御剑飞行) and Natal Sword (本命飞剑) bridge:
 *
 * <p>Strictly obeys Xiaoxiang Cultivation's native progression gates:
 * - Sword Flight unlocks at {@link Realm#FOUNDATION_BUILDING} (筑基期), requires a sword in treasure slots
 *   or hotbar/mainhand, and consumes native Qi via {@link SwordFlightHandler#tick}.
 * - Natal Sword requires learning & equipping {@link Technique#NATAL_SWORD_ART} (本命剑诀) and bonding a sword
 *   in {@link CultivationData#NATAL_TREASURE_SLOT} via {@link NatalSwordBondService}, then fights natively
 *   via {@link NatalSwordSortieHandler}.
 */
public final class XiaoxiangFlightAndSwordService {
    private static final Map<UUID, Boolean> MANUAL_FLIGHT_REQUESTED = new ConcurrentHashMap<>();

    private XiaoxiangFlightAndSwordService() {
    }

    public static void clearState(UUID uuid) {
        if (uuid != null) {
            MANUAL_FLIGHT_REQUESTED.remove(uuid);
        }
    }

    /**
     * Ensures any realm-automatic spells (like Sword Flight at Foundation Building) are synced onto the AI player.
     */
    public static void syncRealmAutomaticSpells(AiPlayerEntity aiPlayer, CultivationData data) {
        if (aiPlayer == null || data == null) {
            return;
        }
        List<Spell> autoSpells = Spell.realmAutomaticSpellsFor(data.getRealm());
        boolean changed = false;
        for (Spell sp : autoSpells) {
            if (!data.hasSpell(sp)) {
                data.learnSpell(sp);
                changed = true;
            }
        }
        if (changed) {
            CapabilityEvents.syncToClient(aiPlayer);
        }
    }

    public static boolean canSwordFlyNow(AiPlayerEntity aiPlayer, CultivationData data) {
        if (aiPlayer == null || data == null) {
            return false;
        }
        syncRealmAutomaticSpells(aiPlayer, data);
        if (!Spell.canUseAtRealm(Spell.SWORD_FLIGHT, data.getRealm())) {
            return false;
        }
        if (data.getCurrentQi() < 20) {
            return false;
        }
        return SwordFlightHandler.hasFlightSword(aiPlayer, data) || findSwordInBagSlot(aiPlayer) >= 0;
    }

    public static void handleFly(
            CompanionAgent companion,
            String arg,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            companion.showSpeechBubble("御剑飞行需要修仙道友形态！", 130);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null) {
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        syncRealmAutomaticSpells(aiPlayer, data);

        boolean stop = "stop".equalsIgnoreCase(arg) || "land".equalsIgnoreCase(arg) || "off".equalsIgnoreCase(arg);
        if (stop) {
            MANUAL_FLIGHT_REQUESTED.remove(aiPlayer.getUUID());
            stopSwordFlight(aiPlayer, data);
            String msg = "已收剑落地！";
            aiPlayer.showSpeechBubble(msg, 120);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI御剑] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.AQUA));
            }
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        // Strict native realm gate: Foundation Building (筑基期)!
        if (!Spell.canUseAtRealm(Spell.SWORD_FLIGHT, data.getRealm())) {
            Realm req = Spell.SWORD_FLIGHT.realmUnlockRealm();
            String reqName = req != null ? req.displayName().getString() : "筑基期";
            String curName = CultivationCompanionGuards.formatRealmSummary(data);
            String msg = "尚未达到御剑门槛！御剑飞行需要突破至「" + reqName + "」（我当前：" + curName + "），等我筑基成功就能陪你御剑飞啦！";
            aiPlayer.showSpeechBubble(msg, 170);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI御剑] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        if (data.getCurrentQi() < 20) {
            String msg = "当前灵气不足（" + data.getCurrentQi() + "/" + data.getMaxQi() + "），先打坐恢复一点灵气再御剑！";
            aiPlayer.showSpeechBubble(msg, 150);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI御剑] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        if (!ensureSwordReadyForFlight(aiPlayer, data)) {
            String msg = "我身上和法宝栏里还没有佩剑/飞剑，给我一把剑（放背包或法宝栏）就能立刻御剑飞行！";
            aiPlayer.showSpeechBubble(msg, 160);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI御剑] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        if (!SwordFlightHandler.isActive(data)) {
            if (!SwordFlightHandler.start(aiPlayer)) {
                String msg = "当前环境或状态禁止御剑飞行（检查附近是否有禁飞阵旗或处于特殊状态）。";
                aiPlayer.showSpeechBubble(msg, 150);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI御剑] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.YELLOW));
                }
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
        }
        MANUAL_FLIGHT_REQUESTED.put(aiPlayer.getUUID(), Boolean.TRUE);
        String msg = "剑起！我已踏剑升空，随时御剑跟随护道！（说「落地/收剑」即可降落）";
        aiPlayer.showSpeechBubble(msg, 150);
        if (notifyOwner != null) {
            notifyOwner.sendSystemMessage(Component.literal("[AI御剑] 「" + aiPlayer.getName().getString() + "」" + msg)
                    .withStyle(ChatFormatting.GREEN));
        }
        companion.setTaskStatusText("御剑飞行中");
        companion.assign(AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER));
    }

    /**
     * Called periodically on server tick for alive AiPlayerEntity:
     * 1) Auto-launches Sword Flight if owner is flying/high above and companion meets native Foundation Building+ gate.
     * 2) Steers 3D flight velocity cleanly toward owner while SwordFlightHandler is active.
     * 3) Auto-lands when meditating, low on Qi, or owner lands on ground (unless manually requested).
     * 4) Ticks NatalSwordBondService so bound/ritual swords progress natively!
     */
    public static void tickPassiveFlightAndNatalSword(AiPlayerEntity aiPlayer, ServerPlayer owner, ServerLevel level) {
        if (aiPlayer == null || !aiPlayer.isAlive() || level == null) {
            return;
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null) {
            return;
        }
        long gameTime = level.getGameTime();
        if (gameTime % 100L == 0L) {
            syncRealmAutomaticSpells(aiPlayer, data);
        }

        // Tick native Natal Sword ritual / bonding progression
        try {
            NatalSwordBondService.tick(aiPlayer, data, gameTime);
        } catch (Throwable ignored) {
        }

        // Stop flight cleanly if meditating or critically low Qi
        boolean active = SwordFlightHandler.isActive(data);
        if (active && (data.isMeditating() || data.getCurrentQi() <= 8 || aiPlayer.isPassenger())) {
            MANUAL_FLIGHT_REQUESTED.remove(aiPlayer.getUUID());
            stopSwordFlight(aiPlayer, data);
            return;
        }

        // Auto-launch Sword Flight when following a flying / airborne owner (strictly Foundation Building+!)
        boolean ownerAirborne = owner != null && owner.level() == level
                && (owner.getAbilities().flying
                        || CultivationCapability.get((Player) owner).map(SwordFlightHandler::isActive).orElse(false)
                        || (!owner.onGround() && owner.getY() - aiPlayer.getY() > 4.0));
        AiActionCommand act = aiPlayer.action();
        boolean followOrDefend = act != null && (act.type() == AiActionCommand.ActionType.FOLLOW_PLAYER
                || act.type() == AiActionCommand.ActionType.DEFEND_PLAYER
                || act.type() == AiActionCommand.ActionType.REST_IDLE);

        if (!active && ownerAirborne && followOrDefend && !data.isMeditating() && !aiPlayer.isPassenger()
                && canSwordFlyNow(aiPlayer, data) && data.getCurrentQi() >= 35
                && ensureSwordReadyForFlight(aiPlayer, data)) {
            SwordFlightHandler.start(aiPlayer);
            active = SwordFlightHandler.isActive(data);
        }

        if (active) {
            // Tick native Xiaoxiang SwordFlightHandler (handles Qi upkeep & flight state sync!)
            SwordFlightHandler.tick(aiPlayer, data);
            if (!SwordFlightHandler.isActive(data)) {
                aiPlayer.setNoGravity(false);
                MANUAL_FLIGHT_REQUESTED.remove(aiPlayer.getUUID());
                return;
            }
            boolean manual = Boolean.TRUE.equals(MANUAL_FLIGHT_REQUESTED.get(aiPlayer.getUUID()));
            if (!manual && owner != null && owner.level() == level && owner.onGround()
                    && !ownerAirborne && aiPlayer.distanceToSqr(owner) < 36.0 && Math.abs(aiPlayer.getY() - owner.getY()) < 3.0) {
                stopSwordFlight(aiPlayer, data);
                return;
            }
            // Smooth 3D aerial steering beside owner
            if (owner != null && owner.level() == level) {
                aiPlayer.setNoGravity(true);
                aiPlayer.fallDistance = 0.0f;
                Vec3 desired = owner.position().add(-2.2, manual ? 1.8 : 0.8, 2.2);
                Vec3 delta = desired.subtract(aiPlayer.position());
                double dist = delta.length();
                if (dist > 2.2 && dist < 80.0) {
                    double speed = Math.min(0.68, Math.max(0.22, dist * 0.08));
                    Vec3 vel = delta.normalize().scale(speed);
                    aiPlayer.setDeltaMovement(vel);
                    aiPlayer.hurtMarked = true;
                    aiPlayer.lookAtPos(owner.getX(), owner.getEyeY(), owner.getZ());
                } else {
                    // Gentle hover
                    aiPlayer.setDeltaMovement(aiPlayer.getDeltaMovement().scale(0.6));
                    aiPlayer.hurtMarked = true;
                }
            }
        } else if (aiPlayer.isNoGravity()) {
            aiPlayer.setNoGravity(false);
        }
    }

    public static void stopSwordFlight(AiPlayerEntity aiPlayer, CultivationData data) {
        if (aiPlayer == null || data == null) {
            return;
        }
        if (SwordFlightHandler.isActive(data)) {
            SwordFlightHandler.stopIfActive(aiPlayer, data);
        }
        aiPlayer.setNoGravity(false);
        aiPlayer.fallDistance = 0.0f;
    }

    // -------------------------------------------------------------------------
    // Natal Sword (xx:sword) & Combat Sortie Integration
    // -------------------------------------------------------------------------
    public static void handleNatalSword(
            CompanionAgent companion,
            String arg,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            companion.showSpeechBubble("本命飞剑需要修仙道友形态！", 130);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null) {
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        long gameTime = level.getGameTime();

        // Check whether companion learned 《本命剑诀》 (NATAL_SWORD_ART)
        if (!NatalSwordRules.techniqueLearned(data)) {
            String msg = "我尚未习得《" + Technique.NATAL_SWORD_ART.displayName().getString()
                    + "》！把《本命剑诀》功法书放到我背包里，我会自动参悟并运功！";
            aiPlayer.showSpeechBubble(msg, 170);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI本命剑] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        // Equip 《本命剑诀》 automatically if learned but not equipped
        if (!NatalSwordRules.techniqueActive(data)) {
            data.equipTechnique(Technique.NATAL_SWORD_ART.id());
            if (NatalSwordRules.techniqueActive(data)) {
                NatalSwordBondService.onTechniqueLoadoutChanged(aiPlayer);
                CapabilityEvents.syncToClient(aiPlayer);
            } else {
                String msg = "我已习得《本命剑诀》但功法运功槽已满，请在「修仙面板」里帮我腾一个功法槽装备《本命剑诀》！";
                aiPlayer.showSpeechBubble(msg, 170);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI本命剑] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.YELLOW));
                }
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
        }

        // Ensure a sword is placed in the Natal Treasure slot if empty
        ItemStack natalSlot = data.getNatalTreasure();
        if (natalSlot.isEmpty()) {
            int swordSlot = findSwordInBagSlot(aiPlayer);
            if (swordSlot >= 0) {
                ItemStack sword = aiPlayer.getInventory().getItem(swordSlot).copy();
                aiPlayer.getInventory().setItem(swordSlot, ItemStack.EMPTY);
                data.setEquipmentSlot(CultivationData.NATAL_TREASURE_SLOT, sword);
                CapabilityEvents.syncToClient(aiPlayer);
                natalSlot = data.getNatalTreasure();
            } else {
                String msg = "本命法宝栏还是空的，请给我一把佩剑（或在「查看/换装备」界面拖入本命法宝槽）开始温养本命飞剑！";
                aiPlayer.showSpeechBubble(msg, 170);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI本命剑] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.YELLOW));
                }
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
        }

        NatalSwordBondService.tick(aiPlayer, data, gameTime);
        String msg;
        if (NatalSwordRules.slotHasBoundSword(data)) {
            msg = "本命飞剑「" + natalSlot.getHoverName().getString()
                    + "」已契合温养完成！战斗时它会自动飞出斩敌护道！";
        } else if (NatalSwordRules.ritualRunning(data, gameTime)) {
            int remSec = Math.max(1, NatalSwordRules.ritualRemainingTicks(data, gameTime) / 20);
            msg = "正在以灵力温养本命飞剑「" + natalSlot.getHoverName().getString() + "」，剩余约 " + remSec + " 秒完成绑定！";
        } else {
            msg = "已将「" + natalSlot.getHoverName().getString() + "」放入本命槽并开启温养仪式，稍候即可御剑杀敌！";
        }
        aiPlayer.showSpeechBubble(msg, 160);
        if (notifyOwner != null) {
            notifyOwner.sendSystemMessage(Component.literal("[AI本命剑] 「" + aiPlayer.getName().getString() + "」" + msg)
                    .withStyle(ChatFormatting.GREEN));
        }
        companion.setTaskStatusText("");
        finish.run();
    }

    /**
     * Invoked from XiaoxiangCombatBridge during combat to drive the companion's bound Natal Sword natively!
     */
    public static void tickNatalSwordCombat(AiPlayerEntity aiPlayer, ServerLevel level, LivingEntity enemy) {
        if (aiPlayer == null || level == null || enemy == null || !enemy.isAlive()) {
            return;
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null || !NatalSwordRules.slotHasBoundSword(data)) {
            return;
        }
        try {
            NatalSwordSortieHandler.focus(aiPlayer, enemy);
            NatalSwordSortieHandler.tickPlayer(aiPlayer, data, level.getGameTime());
        } catch (Throwable ignored) {
        }
    }

    private static boolean ensureSwordReadyForFlight(AiPlayerEntity aiPlayer, CultivationData data) {
        if (SwordFlightHandler.hasFlightSword(aiPlayer, data)) {
            return true;
        }
        int bagSlot = findSwordInBagSlot(aiPlayer);
        if (bagSlot < 0) {
            return false;
        }
        Inventory inv = aiPlayer.getInventory();
        ItemStack sword = inv.getItem(bagSlot);
        if (bagSlot < 9) {
            inv.selected = bagSlot;
        } else {
            ItemStack prev = inv.getItem(inv.selected);
            inv.setItem(inv.selected, sword);
            inv.setItem(bagSlot, prev);
        }
        aiPlayer.swingAgentHand(InteractionHand.MAIN_HAND);
        return SwordFlightHandler.hasFlightSword(aiPlayer, data);
    }

    private static int findSwordInBagSlot(AiPlayerEntity aiPlayer) {
        Inventory inv = aiPlayer.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.getItem() instanceof SwordItem) {
                return i;
            }
        }
        return -1;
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
