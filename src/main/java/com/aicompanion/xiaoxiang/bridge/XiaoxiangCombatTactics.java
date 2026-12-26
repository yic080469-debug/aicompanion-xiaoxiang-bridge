package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.entity.ModCompatibilityBridge;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.xiaoxiang.roster.CompanionRosterStore;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.realm.Realm;
import com.xiaoxiang.cultivation.cultivation.spell.Spell;
import com.xiaoxiang.cultivation.entity.BeastCombatant;
import com.xiaoxiang.cultivation.entity.npc.CultivatorLike;
import com.xiaoxiang.cultivation.entity.npc.WanderingCultivatorEntity;
import com.xiaoxiang.cultivation.event.SwordFlightHandler;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.Tags;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Local, microsecond-latency combat & survival tactical engine for AI companions in Xiaoxiang Cultivation:
 *
 * <ul>
 *   <li><b>Pre-combat threat assessment</b>: compares cultivation {@link Realm#powerIndex()}, max HP,
 *       boss tags, attack attributes, and observed single-hit damage ratios so companions never blindly
 *       suicide into high-realm beasts, demonic cultivators, or modded bosses.</li>
 *   <li><b>Channel A (explicit target hunting / material farming)</b>: {@code ATTACK_HOSTILE} with an
 *       explicit target query (e.g. {@code /xxai hunt 蜘蛛} or "去打僵尸刷材料") allows proactive first-strike
 *       against matching fightable targets while still warning and refusing solo suicide into lethal bosses.</li>
 *   <li><b>Channel B (owner focus sync)</b>: attacking any mob manually marks it as owner-focused for 15s,
 *       enabling cooperative ranged spell & Natal Sword support even against bosses.</li>
 *   <li><b>Percentage-based retreat & recovery</b>: replaces vanilla's hardcoded 7.0/8.0 HP thresholds
 *       (broken in high-HP cultivation modpacks) with max-HP ratios, real disengage/sprint/flight retreat,
 *       emergency pills/shields, and a 15s post-rescue grace cooldown.</li>
 *   <li><b>Ranged spell kiting</b>: keeps 5.5–13 blocks distance when fighting dangerous/lethal targets
 *       with active spells + Natal Sword instead of walking face-first into lethal melee swings.</li>
 * </ul>
 */
public final class XiaoxiangCombatTactics {
    private static final long OWNER_FOCUS_DURATION_TICKS = 300L; // 15s
    private static final long RESCUE_GRACE_TICKS = 300L;         // 15s calm recovery after guardian rescue
    private static final long AVOID_ENTITY_TICKS = 1200L;        // 60s avoid specific lethal attacker
    private static final long OBSERVED_HIT_EXPIRY_TICKS = 600L;  // 30s memory of heavy hit ratio
    private static final long WARN_COOLDOWN_TICKS = 240L;        // 12s between retreat/boss alerts
    private static final long RETREAT_MAX_TICKS = 200L;          // 10s safety cap on retreat state

    private static final Set<String> GENERIC_HOSTILE_WORDS = Set.of(
            "", "hostile", "hostiles", "enemy", "enemies", "mob", "mobs", "monster", "monsters",
            "nearby", "threat", "threats", "all",
            "敌怪", "怪物", "敌人", "敌对", "附近敌怪", "周围敌怪", "周围怪物", "清怪", "打怪", "魔物", "妖兽"
    );

    private static final Set<String> BOSS_ID_HINTS = Set.of(
            "boss", "warden", "wither", "ender_dragon", "trial", "regalhart", "jinyu", "baishe",
            "kunlun", "dragon", "leviathan", "ignis", "harbinger", "maledictus", "netherite_monstrosity"
    );

    private static final Map<UUID, CompanionCombatState> COMPANION_STATES = new ConcurrentHashMap<>();
    private static final Map<UUID, OwnerFocus> OWNER_FOCUS = new ConcurrentHashMap<>();

    public enum CombatStance {
        DEFENSIVE("DEFENSIVE", "保守保命", 0.45f, 0.75f, 0.30f),
        BALANCED("BALANCED", "均衡护道", 0.35f, 0.65f, 0.35f),
        AGGRESSIVE("AGGRESSIVE", "主动清怪", 0.28f, 0.55f, 0.45f);

        private final String id;
        private final String labelZh;
        private final float retreatHpRatio;
        private final float reengageHpRatio;
        private final float burstDamageRatio;

        CombatStance(String id, String labelZh, float retreatHpRatio, float reengageHpRatio, float burstDamageRatio) {
            this.id = id;
            this.labelZh = labelZh;
            this.retreatHpRatio = retreatHpRatio;
            this.reengageHpRatio = reengageHpRatio;
            this.burstDamageRatio = burstDamageRatio;
        }

        public String id() {
            return id;
        }

        public String labelZh() {
            return labelZh;
        }

        public float retreatHpRatio() {
            return retreatHpRatio;
        }

        public float reengageHpRatio() {
            return reengageHpRatio;
        }

        public float burstDamageRatio() {
            return burstDamageRatio;
        }

        public CombatStance next() {
            return switch (this) {
                case BALANCED -> DEFENSIVE;
                case DEFENSIVE -> AGGRESSIVE;
                case AGGRESSIVE -> BALANCED;
            };
        }

        public static CombatStance parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return BALANCED;
            }
            String s = raw.strip().toLowerCase(Locale.ROOT);
            if (s.equals("defensive") || s.equals("safe") || s.equals("passive")
                    || s.contains("保守") || s.contains("保命") || s.contains("谨慎")) {
                return DEFENSIVE;
            }
            if (s.equals("aggressive") || s.equals("attack") || s.equals("active")
                    || s.contains("主动") || s.contains("激进") || s.contains("清怪")) {
                return AGGRESSIVE;
            }
            return BALANCED;
        }
    }

    public enum ThreatLevel {
        LOW("弱敌·可战"),
        EVEN("势均·可战"),
        DANGEROUS("强敌·宜风筝"),
        LETHAL("不可力敌·勿单挑");

        private final String labelZh;

        ThreatLevel(String labelZh) {
            this.labelZh = labelZh;
        }

        public String labelZh() {
            return labelZh;
        }
    }

    public record ThreatAssessment(
            ThreatLevel level,
            String reasonZh,
            String enemyRealmName,
            float enemyMaxHp,
            int realmGap) {
        public boolean isHighThreat() {
            return level == ThreatLevel.DANGEROUS || level == ThreatLevel.LETHAL;
        }
    }

    private record OwnerFocus(UUID targetUuid, long expireGameTime) {}

    private record ObservedHit(float maxRatio, long lastGameTime) {}

    private static final class CompanionCombatState {
        boolean retreating;
        long retreatStartedTick;
        long rescueGraceUntilTick;
        long lastWarnTick = -10000L;
        UUID lastThreatUuid;
        final Map<UUID, Long> avoidUntil = new ConcurrentHashMap<>();
        final Map<UUID, ObservedHit> observedHits = new ConcurrentHashMap<>();
    }

    private XiaoxiangCombatTactics() {
    }

    public static void clearFor(UUID id) {
        if (id == null) {
            COMPANION_STATES.clear();
            OWNER_FOCUS.clear();
        } else {
            COMPANION_STATES.remove(id);
            OWNER_FOCUS.remove(id);
        }
    }

    // -------------------------------------------------------------------------
    // Stance lookup & persistence
    // -------------------------------------------------------------------------
    public static String resolveSlotKey(CompanionAgent companion) {
        if (companion == null) {
            return "";
        }
        if (companion.isPlayerAgent() && companion.apiSlotId() != null && !companion.apiSlotId().isBlank()) {
            return companion.apiSlotId();
        }
        if (companion.persona() != null) {
            return "maid:" + companion.persona().id();
        }
        return companion.asEntity().getUUID().toString();
    }

    public static CombatStance getStance(CompanionAgent companion) {
        return getStanceForSlot(resolveSlotKey(companion));
    }

    public static CombatStance getStanceForSlot(String slotId) {
        if (slotId == null || slotId.isBlank()) {
            return CombatStance.BALANCED;
        }
        return CombatStance.parse(CompanionRosterStore.getCombatStance(slotId));
    }

    public static CombatStance setStanceForSlot(String slotId, CombatStance stance) {
        CombatStance resolved = stance == null ? CombatStance.BALANCED : stance;
        if (slotId != null && !slotId.isBlank()) {
            CompanionRosterStore.setCombatStance(slotId, resolved.id());
        }
        return resolved;
    }

    public static CombatStance cycleStanceForSlot(String slotId) {
        CombatStance next = getStanceForSlot(slotId).next();
        return setStanceForSlot(slotId, next);
    }

    // -------------------------------------------------------------------------
    // Channel B: Owner attack focus tracking & Rescue/Hurt hooks
    // -------------------------------------------------------------------------
    public static void markOwnerEngagedTarget(ServerPlayer owner, LivingEntity target) {
        if (owner == null || target == null || !target.isAlive() || owner instanceof AiPlayerEntity) {
            return;
        }
        if (!(owner.level() instanceof ServerLevel sl)) {
            return;
        }
        OWNER_FOCUS.put(owner.getUUID(), new OwnerFocus(target.getUUID(), sl.getGameTime() + OWNER_FOCUS_DURATION_TICKS));
    }

    public static boolean isOwnerFocusedTarget(ServerPlayer owner, LivingEntity target, long nowTick) {
        if (owner == null || target == null) {
            return false;
        }
        OwnerFocus focus = OWNER_FOCUS.get(owner.getUUID());
        return focus != null && nowTick <= focus.expireGameTime() && focus.targetUuid().equals(target.getUUID());
    }

    public static void onLethalRescueTriggered(CompanionAgent companion, DamageSource source) {
        if (companion == null) {
            return;
        }
        LivingEntity actor = companion.asEntity();
        if (!(actor.level() instanceof ServerLevel level)) {
            return;
        }
        long now = level.getGameTime();
        CompanionCombatState st = stateOf(actor.getUUID());
        st.rescueGraceUntilTick = now + RESCUE_GRACE_TICKS;
        st.retreating = false;
        Entity attacker = unwrapAttacker(source);
        if (attacker instanceof LivingEntity living && living != actor) {
            st.avoidUntil.put(living.getUUID(), now + AVOID_ENTITY_TICKS);
            st.observedHits.put(living.getUUID(), new ObservedHit(1.0f, now));
        }
    }

    /**
     * Immediate 0-tick response right after an AiPlayerEntity takes damage:
     * - Replaces vanilla's broken 8.0 HP eat check with max-HP percentage care (shield + pill + food)
     * - Records observed hit damage ratio for instant threat escalation
     * - Aborts suicidal retaliation and triggers immediate retreat on burst hits or low HP%
     */
    public static void onCompanionHurt(AiPlayerEntity aiPlayer, DamageSource source, float rawDamage) {
        if (aiPlayer == null || !aiPlayer.isAlive() || !(aiPlayer.level() instanceof ServerLevel level)) {
            return;
        }
        long now = level.getGameTime();
        float maxHp = Math.max(20.0f, aiPlayer.getMaxHealth());
        float curHp = aiPlayer.getHealth();
        float hpRatio = curHp / maxHp;
        float dmgRatio = Math.max(0.0f, rawDamage) / maxHp;
        CombatStance stance = getStance(aiPlayer);
        CompanionCombatState st = stateOf(aiPlayer.getUUID());

        Entity attackerEntity = unwrapAttacker(source);
        LivingEntity attacker = (attackerEntity instanceof LivingEntity lv && lv != aiPlayer
                && !CultivationCompanionGuards.isFriendlyPair(aiPlayer, lv)) ? lv : null;
        if (attacker != null) {
            st.lastThreatUuid = attacker.getUUID();
            ObservedHit prev = st.observedHits.get(attacker.getUUID());
            float worst = (prev != null && now - prev.lastGameTime() <= OBSERVED_HIT_EXPIRY_TICKS)
                    ? Math.max(prev.maxRatio(), dmgRatio)
                    : dmgRatio;
            st.observedHits.put(attacker.getUUID(), new ObservedHit(worst, now));
        }

        // 1. Instant defensive protection & percentage-based recovery (0 tick!)
        if (hpRatio <= 0.78f) {
            XiaoxiangCombatBridge.triggerDefensiveShields(aiPlayer, hpRatio <= 0.55f);
        }
        if (hpRatio <= 0.55f) {
            XiaoxiangCombatBridge.tryEmergencyRecovery(aiPlayer, level, true);
        }

        // 2. Check if this hit demands immediate retreat / canceling suicidal counterattack
        ServerPlayer owner = resolveHumanOwner(aiPlayer);
        ThreatAssessment threat = attacker != null ? assessThreat(aiPlayer, attacker, level) : null;
        boolean burstHit = dmgRatio >= stance.burstDamageRatio();
        boolean lowHp = hpRatio <= stance.retreatHpRatio();
        boolean lethalAttacker = threat != null && threat.level() == ThreatLevel.LETHAL;
        boolean ownerFocusing = attacker != null && isOwnerFocusedTarget(owner, attacker, now);

        if (lowHp || burstHit || (lethalAttacker && !ownerFocusing)) {
            st.retreating = true;
            st.retreatStartedTick = now;
            if (attacker != null && (burstHit || lethalAttacker)) {
                st.avoidUntil.put(attacker.getUUID(), now + AVOID_ENTITY_TICKS);
            }
            // Cancel any automatic melee retaliation vanilla hurt() may have just assigned!
            AiActionCommand cur = aiPlayer.action();
            boolean inCombatAction = cur != null && (cur.type() == AiActionCommand.ActionType.DEFEND_PLAYER
                    || cur.type() == AiActionCommand.ActionType.ATTACK_HOSTILE);
            if (inCombatAction && (lowHp || (lethalAttacker && !ownerFocusing))) {
                aiPlayer.assign(AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER));
            }
            // Launch Sword Flight immediately to break melee lock if Foundation Building+!
            tryLaunchEscapeFlight(aiPlayer, level);
            if (owner != null && now - st.lastWarnTick >= WARN_COOLDOWN_TICKS) {
                st.lastWarnTick = now;
                String who = attacker != null ? attacker.getName().getString() : "强敌";
                String reason = lethalAttacker && threat != null
                        ? threat.reasonZh()
                        : (burstHit ? String.format(Locale.ROOT, "单次承伤%.0f%%", dmgRatio * 100f)
                                : String.format(Locale.ROOT, "血量仅剩%.0f%%", hpRatio * 100f));
                String msg = "遭遇「" + who + "」（" + reason + "），立刻开盾吃丹向你撤退避险！";
                aiPlayer.showSpeechBubble(msg, 120);
                owner.sendSystemMessage(Component.literal("[AI战术] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
        }
    }

    // -------------------------------------------------------------------------
    // Core Threat Assessment (O(1), pure in-memory, < 0.05ms)
    // -------------------------------------------------------------------------
    public static ThreatAssessment assessThreat(CompanionAgent companion, LivingEntity target, ServerLevel level) {
        if (companion == null || target == null) {
            return new ThreatAssessment(ThreatLevel.EVEN, "常规敌怪", "", 20.0f, 0);
        }
        LivingEntity self = companion.asEntity();
        long now = level != null ? level.getGameTime() : 0L;
        float selfMaxHp = Math.max(20.0f, self.getMaxHealth());
        int selfPowerIdx = 0;
        if (self instanceof AiPlayerEntity aiPlayer) {
            Realm r = CultivationCapability.get((Player) aiPlayer).map(CultivationData::getRealm).orElse(Realm.MORTAL);
            selfPowerIdx = r != null ? r.powerIndex() : 0;
        }

        // Read enemy realm & effective max HP (supports all Xiaoxiang cultivators, beasts, and modded mobs)
        Realm enemyRealm = null;
        float enemyMaxHp = Math.max(1.0f, target.getMaxHealth());
        if (target instanceof CultivatorLike cl) {
            enemyRealm = cl.getRealm();
            enemyMaxHp = Math.max(enemyMaxHp, cl.effectiveMaxHealth());
        } else if (BeastCombatant.isBeast(target)) {
            BeastCombatant bc = BeastCombatant.of(target);
            if (bc != null) {
                enemyRealm = bc.getRealm();
                enemyMaxHp = Math.max(enemyMaxHp, bc.effectiveMaxHealth());
            }
        }
        String enemyRealmName = enemyRealm != null ? enemyRealm.displayName().getString() : "";
        int realmGap = enemyRealm != null ? (enemyRealm.powerIndex() - selfPowerIdx) : 0;

        boolean isBoss = isBossLike(target);
        float hpRatioVsSelf = enemyMaxHp / selfMaxHp;

        // Check observed damage ratio from recent combat memory
        CompanionCombatState st = COMPANION_STATES.get(self.getUUID());
        float observedRatio = 0.0f;
        boolean avoidedRecently = false;
        if (st != null && level != null) {
            ObservedHit hit = st.observedHits.get(target.getUUID());
            if (hit != null && now - hit.lastGameTime() <= OBSERVED_HIT_EXPIRY_TICKS) {
                observedRatio = hit.maxRatio();
            }
            Long until = st.avoidUntil.get(target.getUUID());
            avoidedRecently = until != null && now < until;
        }

        double enemyAtk = 0.0;
        if (target.getAttribute(Attributes.ATTACK_DAMAGE) != null) {
            enemyAtk = target.getAttributeValue(Attributes.ATTACK_DAMAGE);
        }

        // 1. LETHAL tier: huge realm gap, boss with much higher HP, huge HP/damage ratio, or recently killed/chunked us
        if (observedRatio >= 0.40f || avoidedRecently) {
            return new ThreatAssessment(ThreatLevel.LETHAL,
                    avoidedRecently ? "刚重创过我的强敌" : String.format(Locale.ROOT, "单击可打掉我%.0f%%血", observedRatio * 100f),
                    enemyRealmName, enemyMaxHp, realmGap);
        }
        if (enemyRealm != null && realmGap >= 2) {
            return new ThreatAssessment(ThreatLevel.LETHAL,
                    "境界碾压(" + enemyRealmName + ")", enemyRealmName, enemyMaxHp, realmGap);
        }
        if (isBoss && (hpRatioVsSelf >= 2.5f || enemyMaxHp >= 150.0f)) {
            return new ThreatAssessment(ThreatLevel.LETHAL,
                    String.format(Locale.ROOT, "BOSS级强敌(%.0f血)", enemyMaxHp), enemyRealmName, enemyMaxHp, realmGap);
        }
        if ((hpRatioVsSelf >= 4.5f && enemyMaxHp >= 100.0f) || enemyAtk >= selfMaxHp * 0.45) {
            return new ThreatAssessment(ThreatLevel.LETHAL,
                    String.format(Locale.ROOT, "战力悬殊(%.0f血)", enemyMaxHp), enemyRealmName, enemyMaxHp, realmGap);
        }

        // 2. DANGEROUS tier: 1 major realm higher, boss, or 2.2x+ HP / heavy attack
        if (enemyRealm != null && realmGap == 1) {
            return new ThreatAssessment(ThreatLevel.DANGEROUS,
                    "高一境界(" + enemyRealmName + ")", enemyRealmName, enemyMaxHp, realmGap);
        }
        if (isBoss || hpRatioVsSelf >= 2.2f || enemyAtk >= selfMaxHp * 0.25 || observedRatio >= 0.25f) {
            return new ThreatAssessment(ThreatLevel.DANGEROUS,
                    String.format(Locale.ROOT, "高危强敌(%.0f血)", enemyMaxHp), enemyRealmName, enemyMaxHp, realmGap);
        }

        // 3. LOW vs EVEN
        if (hpRatioVsSelf <= 0.75f && (enemyRealm == null || realmGap < 0)) {
            return new ThreatAssessment(ThreatLevel.LOW, "弱敌", enemyRealmName, enemyMaxHp, realmGap);
        }
        return new ThreatAssessment(ThreatLevel.EVEN, "常规敌怪", enemyRealmName, enemyMaxHp, realmGap);
    }

    // -------------------------------------------------------------------------
    // Channel A & Channel B: Target Acceptance Filter (validEnemy & passive threat)
    // -------------------------------------------------------------------------
    public static boolean isExplicitHuntAction(AiActionCommand action) {
        if (action == null || action.type() != AiActionCommand.ActionType.ATTACK_HOSTILE) {
            return false;
        }
        String raw = action.target();
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String norm = raw.strip().toLowerCase(Locale.ROOT);
        return !GENERIC_HOSTILE_WORDS.contains(norm);
    }

    public static boolean matchesHuntQuery(LivingEntity target, String query) {
        if (target == null || query == null || query.isBlank()) {
            return true;
        }
        String norm = query.strip().toLowerCase(Locale.ROOT);
        String name = target.getName().getString().toLowerCase(Locale.ROOT);
        if (name.contains(norm)) {
            return true;
        }
        ResourceLocation id = ForgeRegistries.ENTITY_TYPES.getKey(target.getType());
        if (id != null && (id.toString().toLowerCase(Locale.ROOT).contains(norm)
                || id.getPath().toLowerCase(Locale.ROOT).contains(norm))) {
            return true;
        }
        // Common Chinese hunting aliases for vanilla & cultivation material farming
        return (norm.contains("蜘蛛") && id != null && id.getPath().contains("spider"))
                || (norm.contains("僵尸") && id != null && id.getPath().contains("zombie"))
                || (norm.contains("骷髅") && id != null && id.getPath().contains("skeleton"))
                || (norm.contains("苦力怕") && id != null && id.getPath().contains("creeper"))
                || (norm.contains("烈焰") && id != null && id.getPath().contains("blaze"))
                || (norm.contains("末影") && id != null && id.getPath().contains("enderman"))
                || (norm.contains("史莱姆") && id != null && id.getPath().contains("slime"))
                || (norm.contains("女巫") && id != null && id.getPath().contains("witch"))
                || (norm.contains("猪灵") && id != null && id.getPath().contains("piglin"))
                || (norm.contains("妖兽") && BeastCombatant.isBeast(target));
    }

    /**
     * Master engagement filter hooked into {@code AiActionExecutor.validEnemy} and passive retaliation.
     * Decides in microseconds whether the companion should engage {@code candidate}.
     */
    public static boolean shouldEngageTarget(
            CompanionAgent companion,
            AiActionCommand action,
            LivingEntity candidate,
            ServerPlayer owner,
            boolean defendMode) {
        if (companion == null || candidate == null || !candidate.isAlive()) {
            return false;
        }
        LivingEntity self = companion.asEntity();
        if (!(self.level() instanceof ServerLevel level)) {
            return true;
        }
        if (CultivationCompanionGuards.isFriendlyPair(self, candidate)) {
            return false;
        }

        long now = level.getGameTime();
        CombatStance stance = getStance(companion);
        CompanionCombatState st = stateOf(self.getUUID());
        float hpRatio = self.getHealth() / Math.max(20.0f, self.getMaxHealth());

        // 1. Calm recovery grace after Guardian Rescue (15s) or active low-HP retreat
        if (now < st.rescueGraceUntilTick) {
            return false;
        }
        if (updateRetreatFlag(st, hpRatio, stance, now)) {
            return false;
        }

        // 2. Never accidentally attack neutral/friendly WanderingCultivators unless they are hostile or owner focused them!
        boolean ownerFocused = isOwnerFocusedTarget(owner, candidate, now);
        boolean activelyAggro = isActivelyTargetingTeam(candidate, self, owner);
        if (candidate instanceof WanderingCultivatorEntity wc && !wc.isHostileToPlayer()
                && !activelyAggro && !ownerFocused) {
            return false;
        }

        ThreatAssessment threat = assessThreat(companion, candidate, level);

        // 3. Channel A: Explicit hunting / material farming command (ATTACK_HOSTILE with specific target query)
        boolean explicitHunt = !defendMode && isExplicitHuntAction(action);
        if (explicitHunt) {
            String query = action.target();
            if (!matchesHuntQuery(candidate, query)) {
                return false;
            }
            if (threat.level() == ThreatLevel.LETHAL && !ownerFocused) {
                notifyOwnerBossWarning(companion, owner, candidate, threat, now, st);
                return false;
            }
            return true;
        }

        // 4. Channel B: Human owner manually engaged this target -> cooperative focus (ranged kiting for bosses!)
        if (ownerFocused) {
            if (threat.level() == ThreatLevel.LETHAL && !canContributeSafelyAtRange(companion, self)) {
                // Only back off if companion has zero ranged spells and is critically vulnerable
                if (hpRatio < 0.65f) {
                    return false;
                }
            }
            return true;
        }

        // 5. Avoided lethal attacker cooldown (unless owner is actively focusing it, handled above)
        Long avoidUntil = st.avoidUntil.get(candidate.getUUID());
        if (avoidUntil != null && now < avoidUntil) {
            return false;
        }

        // 6. Normal autonomous / follow / defend / wander behavior:
        //    NEVER proactively pick a fight with unaggroed DANGEROUS or LETHAL enemies!
        if (threat.level() == ThreatLevel.LETHAL) {
            if (!activelyAggro) {
                return false;
            }
            // Even if aggroed, never solo-brawl a LETHAL threat unless we can kite with spells & healthy HP
            if (!canContributeSafelyAtRange(companion, self) || hpRatio < 0.70f) {
                notifyOwnerBossWarning(companion, owner, candidate, threat, now, st);
                return false;
            }
            return true;
        }

        if (threat.level() == ThreatLevel.DANGEROUS) {
            // Only engage DANGEROUS enemies if they are actually attacking us/owner
            return activelyAggro;
        }

        // LOW / EVEN normal mobs:
        // - DEFENSIVE: never provoke unaggroed mobs (only defend if aggroed onto team)
        // - BALANCED: engage if aggroed onto team, or if in explicit DEFEND/ATTACK_HOSTILE mode,
        //   or only when very close (<= 5.5 blocks) during WANDER_EXPLORE so companions stop chasing random distant mobs
        // - AGGRESSIVE: engage freely (except animals unless hunting food)
        if (candidate instanceof Animal) {
            return true; // vanilla already gates Animal by hunger/food hunt
        }
        return switch (stance) {
            case DEFENSIVE -> activelyAggro;
            case BALANCED -> activelyAggro
                    || defendMode
                    || (action != null && action.type() == AiActionCommand.ActionType.ATTACK_HOSTILE)
                    || self.distanceToSqr(candidate) <= 30.25;
            case AGGRESSIVE -> true;
        };
    }

    /**
     * Checks whether passive retaliation during FOLLOW_PLAYER should be allowed.
     */
    public static boolean shouldEngagePassiveThreat(
            CompanionAgent companion, ServerPlayer owner, LivingEntity threatEntity) {
        if (companion == null) {
            return false;
        }
        LivingEntity self = companion.asEntity();
        if (!(self.level() instanceof ServerLevel level)) {
            return true;
        }
        long now = level.getGameTime();
        CombatStance stance = getStance(companion);
        CompanionCombatState st = stateOf(self.getUUID());
        float hpRatio = self.getHealth() / Math.max(20.0f, self.getMaxHealth());
        if (now < st.rescueGraceUntilTick || updateRetreatFlag(st, hpRatio, stance, now)) {
            return false;
        }
        if (threatEntity == null) {
            return true;
        }
        if (CultivationCompanionGuards.isFriendlyPair(self, threatEntity)) {
            return false;
        }
        ThreatAssessment threat = assessThreat(companion, threatEntity, level);
        if (threat.level() == ThreatLevel.LETHAL && !isOwnerFocusedTarget(owner, threatEntity, now)) {
            return false;
        }
        return true;
    }

    /**
     * Pre-fight tactical controller hooked at the HEAD of {@code AiActionExecutor.fight}.
     *
     * @return {@code true} if tactics took full control of this tick (caller should cancel vanilla melee rush)
     */
    public static boolean handleFightTick(
            CompanionAgent companion,
            AiActionCommand action,
            LivingEntity currentEnemy,
            ServerLevel level,
            ServerPlayer owner,
            int actionAge,
            Runnable clearEnemy) {
        if (companion == null || level == null) {
            return false;
        }
        LivingEntity self = companion.asEntity();
        long now = level.getGameTime();
        CombatStance stance = getStance(companion);
        CompanionCombatState st = stateOf(self.getUUID());
        float maxHp = Math.max(20.0f, self.getMaxHealth());
        float hpRatio = self.getHealth() / maxHp;

        // 1. Rescue calm recovery grace or active percentage-based retreat
        boolean inGrace = now < st.rescueGraceUntilTick;
        boolean retreating = updateRetreatFlag(st, hpRatio, stance, now);
        if (inGrace || retreating) {
            if (self instanceof AiPlayerEntity aiPlayer) {
                XiaoxiangCombatBridge.triggerDefensiveShields(aiPlayer, true);
                XiaoxiangCombatBridge.tryEmergencyRecovery(aiPlayer, level, true);
                tryLaunchEscapeFlight(aiPlayer, level);
            } else {
                companion.eatIfNeeded();
            }
            if (currentEnemy != null) {
                clearEnemy.run();
            }
            performSmartRetreatMovement(companion, self, currentEnemy, owner, level, actionAge, inGrace, hpRatio);
            return true;
        }

        // 2. If we have a live enemy, validate it against tactical rules & apply ranged spell kiting
        if (currentEnemy == null || !currentEnemy.isAlive()) {
            return false;
        }
        boolean defendMode = action != null && action.type() == AiActionCommand.ActionType.DEFEND_PLAYER;
        if (!shouldEngageTarget(companion, action, currentEnemy, owner, defendMode)) {
            clearEnemy.run();
            return false;
        }

        // Always drive cultivation spells, Natal Sword, shields & pills first
        XiaoxiangCombatBridge.tickCombat(companion, level, owner, currentEnemy);

        // Keep vanilla Creeper dodge untouched
        if (currentEnemy instanceof Creeper) {
            return false;
        }

        // 3. Ranged Spell Kiting:
        //    For DANGEROUS/LETHAL enemies (or when wounded < 70% HP), if companion has a ready active spell
        //    (or bound Natal Sword), stay at 5.5..13 blocks instead of charging face-first into lethal melee!
        ThreatAssessment threat = assessThreat(companion, currentEnemy, level);
        boolean shouldKite = (threat.isHighThreat() || hpRatio < 0.70f)
                && canContributeSafelyAtRange(companion, self);
        if (!shouldKite) {
            return false;
        }

        double distSq = self.distanceToSqr(currentEnemy);
        companion.lookAtEntity(currentEnemy);

        if (distSq < 30.25) { // closer than 5.5 blocks -> kite away while casting!
            if (actionAge % 5 == 0) {
                Vec3 dest = computeRetreatPoint(self, currentEnemy.position(), owner, 9.0);
                companion.setAgentSprinting(true);
                companion.moveToward(dest.x, dest.y, dest.z, 1.22);
            }
            companion.setTaskStatusText("法术风筝拉扯：" + currentEnemy.getName().getString());
            return true;
        }
        if (distSq <= 169.0 && self.hasLineOfSight(currentEnemy)) { // 5.5..13 blocks ideal spell range
            companion.setAgentSprinting(false);
            companion.stopMoving();
            companion.setTaskStatusText("远程法术压制：" + currentEnemy.getName().getString());
            return true;
        }
        // Too far (> 13 blocks) or blocked LOS -> approach gently until ~10 blocks
        if (actionAge % 8 == 0) {
            companion.setAgentSprinting(false);
            companion.moveTowardEntity(currentEnemy, 1.05);
        }
        return true;
    }

    /**
     * Checks whether a monster interrupting meditation should trigger combat or smart retreat.
     *
     * @return {@code true} if safe to defend; {@code false} if monster is too dangerous (retreat to owner instead)
     */
    public static boolean shouldDefendMeditationThreat(
            AiPlayerEntity aiPlayer, ServerLevel level, ServerPlayer owner, LivingEntity threat) {
        if (aiPlayer == null || threat == null || level == null) {
            return false;
        }
        CombatStance stance = getStance(aiPlayer);
        float hpRatio = aiPlayer.getHealth() / Math.max(20.0f, aiPlayer.getMaxHealth());
        if (hpRatio <= stance.retreatHpRatio()) {
            return false;
        }
        ThreatAssessment assess = assessThreat(aiPlayer, threat, level);
        return assess.level() != ThreatLevel.LETHAL;
    }

    /**
     * Summarizes nearby hostile threats with HP, realm, and tactical rating for the LLM sensory snapshot.
     */
    public static String summarizeNearbyThreats(CompanionAgent companion, ServerLevel level, boolean zh) {
        if (companion == null || level == null) {
            return "";
        }
        LivingEntity self = companion.asEntity();
        ServerPlayer owner = self instanceof AiPlayerEntity ap ? resolveHumanOwner(ap) : null;
        List<LivingEntity> hostiles = level.getEntitiesOfClass(
                LivingEntity.class,
                self.getBoundingBox().inflate(16.0),
                e -> e.isAlive()
                        && e != self
                        && !CultivationCompanionGuards.isFriendlyPair(self, e)
                        && ModCompatibilityBridge.isHostileTarget(companion, e, owner));
        if (hostiles.isEmpty()) {
            return "";
        }
        hostiles.sort(Comparator.comparingDouble(self::distanceToSqr));
        List<String> items = new ArrayList<>();
        for (int i = 0; i < Math.min(4, hostiles.size()); i++) {
            LivingEntity h = hostiles.get(i);
            ThreatAssessment a = assessThreat(companion, h, level);
            int dist = (int) Math.round(Math.sqrt(self.distanceToSqr(h)));
            String realmPart = a.enemyRealmName().isEmpty() ? "" : ("·" + a.enemyRealmName());
            if (zh) {
                items.add(h.getName().getString() + "(" + dist + "m," + Math.round(h.getHealth())
                        + "之" + Math.round(a.enemyMaxHp()) + "血" + realmPart + "," + a.level().labelZh() + ")");
            } else {
                items.add(h.getName().getString() + "(" + dist + "m,hp=" + Math.round(a.enemyMaxHp())
                        + "," + a.level().name() + ")");
            }
        }
        return String.join("; ", items);
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------
    private static boolean updateRetreatFlag(CompanionCombatState st, float hpRatio, CombatStance stance, long now) {
        if (hpRatio <= stance.retreatHpRatio()) {
            if (!st.retreating) {
                st.retreating = true;
                st.retreatStartedTick = now;
            }
            return true;
        }
        if (st.retreating) {
            if (hpRatio >= stance.reengageHpRatio() || now - st.retreatStartedTick >= RETREAT_MAX_TICKS) {
                st.retreating = false;
                return false;
            }
            return true;
        }
        return false;
    }

    private static void performSmartRetreatMovement(
            CompanionAgent companion,
            LivingEntity self,
            LivingEntity danger,
            ServerPlayer owner,
            ServerLevel level,
            int actionAge,
            boolean inGrace,
            float hpRatio) {
        String status = inGrace
                ? "替身灵光调息中…"
                : String.format(Locale.ROOT, "残血撤退调息(HP %.0f%%)…", hpRatio * 100f);
        companion.setTaskStatusText(status);

        if (actionAge % 6 != 0) {
            return;
        }
        Vec3 dangerPos = danger != null ? danger.position() : null;
        if (dangerPos == null && owner != null && owner.level() == level) {
            // Pull back gently toward owner
            if (self.distanceToSqr(owner) > 12.25) {
                companion.setAgentSprinting(true);
                companion.moveTowardEntity(owner, 1.2);
            } else {
                companion.setAgentSprinting(false);
                companion.stopMoving();
            }
            return;
        }
        if (dangerPos != null) {
            Vec3 dest = computeRetreatPoint(self, dangerPos, owner, 11.0);
            companion.setAgentSprinting(true);
            companion.moveToward(dest.x, dest.y, dest.z, 1.25);
        }
    }

    private static Vec3 computeRetreatPoint(LivingEntity self, Vec3 dangerPos, ServerPlayer owner, double stepDist) {
        Vec3 away = self.position().subtract(dangerPos);
        Vec3 horizAway = new Vec3(away.x, 0.0, away.z);
        if (horizAway.lengthSqr() < 1.0e-4) {
            horizAway = new Vec3(1.0, 0.0, 0.0);
        } else {
            horizAway = horizAway.normalize();
        }
        // Blend away-from-enemy with toward-owner if owner is reasonably safe (> 6 blocks from danger)
        Vec3 dir = horizAway;
        if (owner != null && owner.level() == self.level() && owner.position().distanceToSqr(dangerPos) > 36.0) {
            Vec3 toOwner = owner.position().subtract(self.position());
            Vec3 horizOwner = new Vec3(toOwner.x, 0.0, toOwner.z);
            if (horizOwner.lengthSqr() > 4.0) {
                dir = horizAway.scale(0.55).add(horizOwner.normalize().scale(0.45)).normalize();
            }
        }
        return self.position().add(dir.scale(stepDist));
    }

    private static boolean canContributeSafelyAtRange(CompanionAgent companion, LivingEntity self) {
        if (!(self instanceof AiPlayerEntity aiPlayer)) {
            return false;
        }
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null) {
            return false;
        }
        Spell sp = XiaoxiangCombatBridge.pickCombatSpell(aiPlayer, data);
        if (sp != null && data.getCurrentQi() >= Math.max(1L, sp.qiCost())) {
            return true;
        }
        return com.xiaoxiang.cultivation.cultivation.sword.NatalSwordRules.slotHasBoundSword(data);
    }

    private static void tryLaunchEscapeFlight(AiPlayerEntity aiPlayer, ServerLevel level) {
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null || data.isMeditating() || aiPlayer.isPassenger()) {
            return;
        }
        if (!SwordFlightHandler.isActive(data) && XiaoxiangFlightAndSwordService.canSwordFlyNow(aiPlayer, data)
                && data.getCurrentQi() >= 30) {
            SwordFlightHandler.start(aiPlayer);
        }
    }

    private static boolean isActivelyTargetingTeam(LivingEntity enemy, LivingEntity self, ServerPlayer owner) {
        if (enemy instanceof Mob mob) {
            LivingEntity mobTarget = mob.getTarget();
            if (mobTarget == self || (owner != null && mobTarget == owner)) {
                return true;
            }
        }
        if (self.getLastHurtByMob() == enemy && self.tickCount - self.getLastHurtByMobTimestamp() <= 140) {
            return true;
        }
        if (owner != null && owner.getLastHurtByMob() == enemy
                && owner.tickCount - owner.getLastHurtByMobTimestamp() <= 140) {
            return true;
        }
        return false;
    }

    private static boolean isBossLike(LivingEntity entity) {
        if (entity.getType().is(Tags.EntityTypes.BOSSES)) {
            return true;
        }
        ResourceLocation id = ForgeRegistries.ENTITY_TYPES.getKey(entity.getType());
        if (id != null) {
            String path = id.getPath().toLowerCase(Locale.ROOT);
            for (String hint : BOSS_ID_HINTS) {
                if (path.contains(hint)) {
                    return true;
                }
            }
        }
        return entity.getMaxHealth() >= 200.0f;
    }

    private static void notifyOwnerBossWarning(
            CompanionAgent companion,
            ServerPlayer owner,
            LivingEntity enemy,
            ThreatAssessment threat,
            long now,
            CompanionCombatState st) {
        if (now - st.lastWarnTick < WARN_COOLDOWN_TICKS) {
            return;
        }
        st.lastWarnTick = now;
        String msg = "「" + enemy.getName().getString() + "」属于" + threat.reasonZh()
                + "，我单挑打不过！你先开怪或过来一起打，我就在中远距离配合你法术输出！";
        companion.showSpeechBubble(msg, 140);
        if (owner != null) {
            owner.sendSystemMessage(Component.literal("[AI战术] 「" + companion.asEntity().getName().getString() + "」" + msg)
                    .withStyle(ChatFormatting.YELLOW));
        }
    }

    private static Entity unwrapAttacker(DamageSource source) {
        if (source == null) {
            return null;
        }
        Entity e = source.getEntity();
        return e != null ? e : source.getDirectEntity();
    }

    private static ServerPlayer resolveHumanOwner(AiPlayerEntity aiPlayer) {
        if (aiPlayer == null || aiPlayer.getServer() == null || aiPlayer.ownerId() == null) {
            return null;
        }
        ServerPlayer sp = aiPlayer.getServer().getPlayerList().getPlayer(aiPlayer.ownerId());
        return (sp != null && !(sp instanceof AiPlayerEntity)) ? sp : null;
    }

    private static CompanionCombatState stateOf(UUID id) {
        return COMPANION_STATES.computeIfAbsent(id, ignored -> new CompanionCombatState());
    }
}
