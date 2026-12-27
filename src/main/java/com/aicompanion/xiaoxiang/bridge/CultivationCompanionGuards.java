package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.AiCompanionMod;
import com.aicompanion.config.AiCompanionConfig;
import com.aicompanion.config.LlmApiProfile;
import com.aicompanion.entity.AiCompanionEntity;
import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.entity.ModEntities;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.xiaoxiang.AiCompanionXiaoxiangMod;
import com.aicompanion.xiaoxiang.roster.CompanionRosterStore;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.FoundationDao;
import com.xiaoxiang.cultivation.cultivation.Identity;
import com.xiaoxiang.cultivation.cultivation.ImmortalForce;
import com.xiaoxiang.cultivation.cultivation.Physique;
import com.xiaoxiang.cultivation.cultivation.SpiritRoot;
import com.xiaoxiang.cultivation.cultivation.equipment.EquipmentProcCooldowns;
import com.xiaoxiang.cultivation.cultivation.equipment.TreasureAbility;
import com.xiaoxiang.cultivation.cultivation.equipment.TreasureAbilityService;
import com.xiaoxiang.cultivation.cultivation.race.Race;
import com.xiaoxiang.cultivation.entity.SeatEntity;
import com.xiaoxiang.cultivation.event.CapabilityEvents;
import com.xiaoxiang.cultivation.event.DifuDeathTransferQueue;
import com.xiaoxiang.cultivation.event.IdentityDrawHandler;
import com.xiaoxiang.cultivation.event.SoulStateHandler;
import com.xiaoxiang.cultivation.event.TribulationHandler;
import com.xiaoxiang.cultivation.event.UnbreakableShieldOrbitHandler;
import com.xiaoxiang.cultivation.item.equipment.ActiveTreasureEquipment;
import com.xiaoxiang.cultivation.registry.ModItems;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.ProjectileImpactEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.ExplosionEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Resolves conflicts between AI Companion's simulated ServerPlayer (AiPlayerEntity)
 * and Xiaoxiang Cultivation / StarterKit lifecycle hooks, and ensures owned AI
 * companions automatically follow their human owner across cultivation dimensions
 * (e.g. difu, sect realms, dongtian, nether, end, overworld).
 */
public final class CultivationCompanionGuards {
    private static final String STARTER_KIT_TAG = "collective.firstJoin.starterkit";
    private static final String ORIGIN_PROTECTION_START_TAG = "xiaoxiangCultivationOriginProtectionStart";
    private static final int DIM_PULL_SETTLE_TICKS = 20;
    private static final int TELEPORT_RETRY_COOLDOWN_TICKS = 100;
    private static final int MAX_DIM_RETRIES = 3;
    private static final int RESCUE_NOTIFY_COOLDOWN_TICKS = 60;
    private static final int AUTO_REVIVE_COOLDOWN_TICKS = 200;

    private static final Map<UUID, Integer> PENDING_DIM_PULL_TICK = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> COMPANION_TP_COOLDOWN = new ConcurrentHashMap<>();
    private static final Map<UUID, DimFailureTracker> COMPANION_DIM_FAILURES = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> LAST_RESCUE_NOTIFY_TICK = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> OWNER_AUTO_REVIVE_COOLDOWN = new ConcurrentHashMap<>();

    private record DimFailureTracker(ResourceKey<Level> targetDim, int attempts) {
    }

    private CultivationCompanionGuards() {
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingDeath(LivingDeathEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity == null || entity.level().isClientSide()) {
            return;
        }
        if (entity instanceof AiPlayerEntity aiPlayer) {
            if (handleLethalRescue(aiPlayer, event.getSource())) {
                event.setCanceled(true);
            }
        } else if (entity instanceof AiCompanionEntity maid) {
            if (handleMaidLethalRescue(maid, event.getSource())) {
                event.setCanceled(true);
            }
        }
    }

    /**
     * Restores alive HP/DeathTime on an AiPlayerEntity that was loaded from a poisoned
     * playerdata/<uuid>.dat (Health=0.0, DeathTime>=20).
     */
    public static boolean sanitizeRevivedAiPlayer(AiPlayerEntity aiPlayer, String reason) {
        if (aiPlayer == null) {
            return false;
        }
        if (aiPlayer.getHealth() > 0.0F && aiPlayer.deathTime <= 0 && !aiPlayer.isDeadOrDying()) {
            return false;
        }
        float safeHp = Math.max(20.0F, aiPlayer.getMaxHealth());
        aiPlayer.deathTime = 0;
        aiPlayer.hurtTime = 0;
        aiPlayer.fallDistance = 0.0F;
        aiPlayer.clearFire();
        aiPlayer.setHealth(safeHp);
        aiPlayer.getFoodData().setFoodLevel(20);
        aiPlayer.getFoodData().setSaturation(5.0F);
        if (!aiPlayer.level().isClientSide()) {
            aiPlayer.removeAllEffects();
        }
        AiCompanionXiaoxiangMod.LOGGER.info(
                "[AI Companion x Xiaoxiang] Sanitized dead AiPlayerEntity {} ({}) -> restored HP={}",
                aiPlayer.getName().getString(), reason, safeHp);
        return true;
    }

    /**
     * Cultivation-style guardian talisman rescue ("护道替身灵光"):
     * Intercepts lethal blows on AI companions before vanilla death / difu / spirit-root penalty
     * can trigger, restores full vitality + brief invulnerability, and safely recalls the companion
     * right beside her human owner with inventory and cultivation completely intact.
     */
    public static boolean handleLethalRescue(AiPlayerEntity aiPlayer, DamageSource source) {
        if (aiPlayer == null || aiPlayer.level().isClientSide()) {
            return false;
        }
        MinecraftServer server = aiPlayer.getServer();
        int nowTick = server != null ? server.getTickCount() : aiPlayer.tickCount;

        float maxHp = Math.max(20.0F, aiPlayer.getMaxHealth());
        aiPlayer.deathTime = 0;
        aiPlayer.hurtTime = 0;
        aiPlayer.fallDistance = 0.0F;
        aiPlayer.invulnerableTime = 80;
        aiPlayer.clearFire();
        aiPlayer.setHealth(maxHp);
        aiPlayer.getFoodData().setFoodLevel(20);
        aiPlayer.getFoodData().setSaturation(5.0F);
        aiPlayer.removeAllEffects();
        aiPlayer.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 120, 2, false, true));
        aiPlayer.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 120, 1, false, true));
        aiPlayer.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 240, 0, false, true));
        boolean wasTribulation = TribulationHandler.isTribulationDamage(source);
        if (wasTribulation) {
            CultivationCapability.get((Player) aiPlayer).ifPresent(data -> {
                if (data.isInTribulation()) {
                    data.clearTribulation();
                    CapabilityEvents.syncToClient(aiPlayer);
                }
            });
        }
        if (aiPlayer.getVehicle() instanceof SeatEntity) {
            aiPlayer.stopRiding();
        }
        aiPlayer.setLastHurtByMob(null);
        aiPlayer.stopWork();
        XiaoxiangCombatTactics.onLethalRescueTriggered(aiPlayer, source);
        aiPlayer.assign(AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER));
        cureSoulStateIfNeeded(aiPlayer);

        UUID compId = aiPlayer.getUUID();
        int lastNotify = LAST_RESCUE_NOTIFY_TICK.getOrDefault(compId, -10000);
        if (nowTick - lastNotify < RESCUE_NOTIFY_COOLDOWN_TICKS) {
            return true;
        }
        LAST_RESCUE_NOTIFY_TICK.put(compId, nowTick);

        String killer = wasTribulation ? "天劫雷劫" : describeDamageCause(source);
        String name = aiPlayer.getName().getString();
        boolean zh = aiPlayer.prefersChinese();
        aiPlayer.worldMemory().recordEvent(zh
                ? "遭遇重伤(" + killer + ")，触发护道替身灵光遁回队友身边"
                : "Rescued from lethal blow (" + killer + ") and returned to owner");

        ServerPlayer owner = resolveReadyOwner(server, aiPlayer.ownerId());
        if (owner != null) {
            Vec3 safePos = findSafeNearbyPosition(owner, aiPlayer, 0);
            try {
                aiPlayer.teleportToLevel(owner.serverLevel(), safePos.x, safePos.y, safePos.z, owner.getYRot(), 0.0F);
            } catch (RuntimeException ex) {
                AiCompanionXiaoxiangMod.LOGGER.warn(
                        "[AI Companion x Xiaoxiang] Failed rescue teleport for {}: {}", name, ex.getMessage());
            }
            aiPlayer.setHealth(Math.max(20.0F, aiPlayer.getMaxHealth()));
            aiPlayer.deathTime = 0;
            aiPlayer.invulnerableTime = 80;
            aiPlayer.assign(AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER));

            String chatMsg;
            if (wasTribulation) {
                chatMsg = zh
                        ? "[AI伙伴] 「" + name + "」未能扛住天劫，已触发护道替身灵光保住性命（渡劫中断）！建议给他装备更好护甲/护盾法宝/丹药或在护宗大阵、避雷石旁再渡劫。"
                        : "[AI Companion] " + name + " could not withstand the tribulation; guardian light saved them (tribulation interrupted).";
            } else {
                chatMsg = zh
                        ? "[AI伙伴] 「" + name + "」遭遇致命重伤（" + killer + "），已触发护道替身灵光遁回你身边满血复原！（背包与修为完好无损）"
                        : "[AI Companion] " + name + " suffered a lethal blow (" + killer + ") and returned safely to your side at full HP!";
            }
            owner.sendSystemMessage(Component.literal(chatMsg).withStyle(ChatFormatting.GOLD));
            if (AiCompanionMod.instance() != null) {
                AiCompanionMod.manager().syncStatus(owner);
            }
        }

        ServerLevel fxLevel = aiPlayer.serverLevel();
        fxLevel.playSound(
                null,
                aiPlayer.getX(),
                aiPlayer.getY(),
                aiPlayer.getZ(),
                SoundEvents.TOTEM_USE,
                SoundSource.PLAYERS,
                0.55F,
                1.15F);
        fxLevel.sendParticles(
                ParticleTypes.TOTEM_OF_UNDYING,
                aiPlayer.getX(),
                aiPlayer.getY() + 1.0,
                aiPlayer.getZ(),
                24,
                0.45,
                0.65,
                0.45,
                0.12);
        aiPlayer.showSpeechBubble(
                zh ? "好险！刚才差点陨落，已触发护道灵光遁回你身边调息！" : "Whoa, close call! Guardian light pulled me back safely!",
                110);
        return true;
    }

    private static boolean handleMaidLethalRescue(AiCompanionEntity maid, DamageSource source) {
        if (maid == null || maid.level().isClientSide()) {
            return false;
        }
        float maxHp = Math.max(20.0F, maid.getMaxHealth());
        maid.deathTime = 0;
        maid.hurtTime = 0;
        maid.fallDistance = 0.0F;
        maid.invulnerableTime = 80;
        maid.clearFire();
        maid.setHealth(maxHp);
        maid.removeAllEffects();
        maid.addEffect(new MobEffectInstance(MobEffects.DAMAGE_RESISTANCE, 120, 2, false, true));
        maid.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 240, 0, false, true));
        maid.setLastHurtByMob(null);
        maid.stopWork();
        XiaoxiangCombatTactics.onLethalRescueTriggered(maid, source);
        maid.assign(AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER));

        MinecraftServer server = maid.getServer();
        ServerPlayer owner = resolveReadyOwner(server, maid.ownerId());
        if (owner != null) {
            recallSingleCompanion(owner, maid, 0);
            owner.sendSystemMessage(Component.literal(
                    "[AI伙伴] 「" + maid.getName().getString() + "」遭遇致命重伤（"
                            + describeDamageCause(source) + "），已触发护道替身灵光遁回你身边满血复原！")
                    .withStyle(ChatFormatting.GOLD));
        }
        return true;
    }

    private static String describeDamageCause(DamageSource source) {
        if (source == null) {
            return "未知伤害";
        }
        Entity attacker = source.getEntity();
        if (attacker == null) {
            attacker = source.getDirectEntity();
        }
        if (attacker != null) {
            return attacker.getName().getString();
        }
        String msgId = source.getMsgId();
        return switch (msgId == null ? "" : msgId) {
            case "fall" -> "高空坠落";
            case "lava", "inFire", "onFire" -> "火焰/岩浆";
            case "drown" -> "溺水";
            case "inWall", "cramming" -> "窒息";
            case "outOfWorld", "fellOutOfWorld" -> "跌落虚空";
            case "magic", "indirectMagic" -> "法术伤害";
            case "lightningBolt" -> "天雷";
            default -> (msgId == null || msgId.isBlank()) ? "致命伤害" : msgId;
        };
    }

    private static ServerPlayer resolveReadyOwner(MinecraftServer server, UUID ownerId) {
        if (server == null) {
            return null;
        }
        if (ownerId != null) {
            ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
            if (isReadyHumanOwner(owner)) {
                return owner;
            }
        }
        for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
            if (isReadyHumanOwner(sp)) {
                return sp;
            }
        }
        return null;
    }

    /**
     * Dismisses any dead/corrupt AiPlayerEntity zombies lingering in PlayerList for the given owner
     * so spawnOrSummon can immediately respawn them fresh and alive.
     */
    public static int purgeDeadOwnedCompanions(MinecraftServer server, UUID ownerId) {
        if (server == null) {
            return 0;
        }
        int purged = 0;
        for (ServerPlayer sp : List.copyOf(server.getPlayerList().getPlayers())) {
            if (!(sp instanceof AiPlayerEntity ap)) {
                continue;
            }
            if (ownerId != null && !ownerId.equals(ap.ownerId())) {
                continue;
            }
            if (!ap.isAlive() || ap.getHealth() <= 0.0F || ap.deathTime > 0 || ap.isRemoved()) {
                AiCompanionXiaoxiangMod.LOGGER.info(
                        "[AI Companion x Xiaoxiang] Purging dead/zombie AiPlayerEntity {} (hp={}, deathTime={})",
                        ap.getName().getString(), ap.getHealth(), ap.deathTime);
                ap.dismissAgent(server);
                purged++;
            }
        }
        return purged;
    }

    /**
     * Revives/summons all enabled companions for the owner, ensures full HP & healthy state,
     * and teleports them right beside the owner. Returns live companion count.
     */
    public static int reviveAndRecallAll(ServerPlayer owner) {
        if (!isReadyHumanOwner(owner) || owner.getServer() == null || AiCompanionMod.instance() == null) {
            return 0;
        }
        MinecraftServer server = owner.getServer();
        purgeDeadOwnedCompanions(server, owner.getUUID());
        AiCompanionMod.manager().spawnOrSummon(owner);
        List<CompanionAgent> live = findAllOwnedCompanions(server, owner.getUUID());
        for (int i = 0; i < live.size(); i++) {
            CompanionAgent c = live.get(i);
            LivingEntity actor = c.asEntity();
            if (actor instanceof AiPlayerEntity ap) {
                sanitizeRevivedAiPlayer(ap, "manual-revive");
                float maxHp = Math.max(20.0F, ap.getMaxHealth());
                if (ap.getHealth() < maxHp) {
                    ap.setHealth(maxHp);
                }
                ap.clearFire();
                ap.getFoodData().setFoodLevel(20);
                ensureOriginInitialized(ap);
            } else {
                actor.setHealth(Math.max(20.0F, actor.getMaxHealth()));
            }
            recallSingleCompanion(owner, c, i);
        }
        AiCompanionMod.manager().syncStatus(owner);
        return live.size();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onAttackEntity(AttackEntityEvent event) {
        if (isFriendlyPair(event.getEntity(), event.getTarget())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingAttack(LivingAttackEvent event) {
        if (isFriendlyDamage(event.getSource(), event.getEntity())) {
            event.setCanceled(true);
            return;
        }
        // Channel B: Record manual owner engagement so companions can cooperatively assist with ranged kiting
        if (event.getSource() != null && event.getEntity() != null && !event.getEntity().level().isClientSide()) {
            Entity attacker = unwrapProjectileOwner(event.getSource().getEntity());
            if (attacker instanceof ServerPlayer humanOwner && !(humanOwner instanceof AiPlayerEntity)) {
                XiaoxiangCombatTactics.markOwnerEngagedTarget(humanOwner, event.getEntity());
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingHurt(LivingHurtEvent event) {
        if (isFriendlyDamage(event.getSource(), event.getEntity())) {
            event.setAmount(0.0f);
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onLivingDamage(LivingDamageEvent event) {
        if (isFriendlyDamage(event.getSource(), event.getEntity())) {
            event.setAmount(0.0f);
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onProjectileImpact(ProjectileImpactEvent event) {
        HitResult hitResult = event.getRayTraceResult();
        if (!(hitResult instanceof EntityHitResult hit)) {
            return;
        }
        Projectile projectile = event.getProjectile();
        if (projectile == null) {
            return;
        }
        Entity shooter = projectile.getOwner();
        if (isFriendlyPair(shooter, hit.getEntity())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onExplosionDetonate(ExplosionEvent.Detonate event) {
        if (event.getExplosion() == null) {
            return;
        }
        Entity source = event.getExplosion().getIndirectSourceEntity();
        if (source == null) {
            source = event.getExplosion().getDirectSourceEntity();
        }
        if (source == null) {
            return;
        }
        final Entity attacker = source;
        event.getAffectedEntities().removeIf(victim -> isFriendlyPair(attacker, victim));
    }

    /**
     * Bidirectional friendly-fire immunity:
     * - Human owner cannot damage their AI companions (melee, spells, projectiles, explosions)
     * - AI companions cannot damage their human owner
     * - Multiple AI companions owned by the same player cannot damage each other
     */
    public static boolean isFriendlyDamage(DamageSource source, Entity victim) {
        if (source == null || victim == null) {
            return false;
        }
        Entity attacker = source.getEntity();
        if (attacker == null) {
            attacker = source.getDirectEntity();
        }
        return isFriendlyPair(attacker, victim);
    }

    public static boolean isFriendlyPair(Entity a, Entity b) {
        if (a == null || b == null || a == b) {
            return false;
        }
        Entity resolvedA = unwrapProjectileOwner(a);
        Entity resolvedB = unwrapProjectileOwner(b);
        if (resolvedA == null || resolvedB == null || resolvedA == resolvedB) {
            return false;
        }
        boolean involvesCompanion = (resolvedA instanceof CompanionAgent) || (resolvedB instanceof CompanionAgent);
        if (!involvesCompanion) {
            return false;
        }
        UUID teamA = resolveTeamOwnerId(resolvedA);
        UUID teamB = resolveTeamOwnerId(resolvedB);
        return teamA != null && teamA.equals(teamB);
    }

    private static Entity unwrapProjectileOwner(Entity entity) {
        Entity cur = entity;
        for (int depth = 0; depth < 4 && cur instanceof Projectile proj; depth++) {
            Entity owner = proj.getOwner();
            if (owner == null) {
                break;
            }
            cur = owner;
        }
        return cur;
    }

    private static UUID resolveTeamOwnerId(Entity entity) {
        if (entity instanceof AiPlayerEntity ap) {
            return ap.ownerId();
        }
        if (entity instanceof AiCompanionEntity maid) {
            return maid.ownerId();
        }
        if (entity instanceof Player player) {
            return player.getUUID();
        }
        return null;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) {
            return;
        }
        if (event.getEntity() instanceof AiPlayerEntity aiPlayer) {
            if (!aiPlayer.getTags().contains(STARTER_KIT_TAG)) {
                aiPlayer.addTag(STARTER_KIT_TAG);
            }
            ensureOriginInitialized(aiPlayer);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof AiPlayerEntity aiPlayer) {
            if (!aiPlayer.getTags().contains(STARTER_KIT_TAG)) {
                aiPlayer.addTag(STARTER_KIT_TAG);
            }
            ensureOriginInitialized(aiPlayer);
        } else if (event.getEntity() instanceof ServerPlayer human && human.getServer() != null) {
            PENDING_DIM_PULL_TICK.put(human.getUUID(), human.getServer().getTickCount() + DIM_PULL_SETTLE_TICKS);
        }
    }

    @SubscribeEvent
    public static void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer human
                && !(human instanceof AiPlayerEntity)
                && human.getServer() != null) {
            if (isRestrictedDuelDimension(event.getTo())) {
                PENDING_DIM_PULL_TICK.remove(human.getUUID());
                return;
            }
            PENDING_DIM_PULL_TICK.put(human.getUUID(), human.getServer().getTickCount() + DIM_PULL_SETTLE_TICKS);
        }
    }

    @SubscribeEvent
    public static void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer human
                && !(human instanceof AiPlayerEntity)
                && human.getServer() != null) {
            PENDING_DIM_PULL_TICK.put(human.getUUID(), human.getServer().getTickCount() + DIM_PULL_SETTLE_TICKS);
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        UUID id = event.getEntity().getUUID();
        PENDING_DIM_PULL_TICK.remove(id);
        COMPANION_TP_COOLDOWN.remove(id);
        COMPANION_DIM_FAILURES.remove(id);
        LAST_RESCUE_NOTIFY_TICK.remove(id);
        OWNER_AUTO_REVIVE_COOLDOWN.remove(id);
        CompanionStudyService.clearFor(id);
        XiaoxiangActionHandler.clearBreakthroughCaches(id);
        XiaoxiangFlightAndSwordService.clearState(id);
        XiaoxiangCombatTactics.clearFor(id);
        XiaoxiangSquadService.clearFor(id);
        XiaoxiangLootAndStashService.clearFor(id);
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        PENDING_DIM_PULL_TICK.clear();
        COMPANION_TP_COOLDOWN.clear();
        COMPANION_DIM_FAILURES.clear();
        LAST_RESCUE_NOTIFY_TICK.clear();
        OWNER_AUTO_REVIVE_COOLDOWN.clear();
        CompanionStudyService.clearCache();
        XiaoxiangActionHandler.clearBreakthroughCaches(null);
        XiaoxiangCombatTactics.clearFor(null);
        XiaoxiangSquadService.clearFor(null);
        XiaoxiangLootAndStashService.clearFor(null);
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        MinecraftServer server = event.getServer();
        int nowTick = server.getTickCount();

        if (!PENDING_DIM_PULL_TICK.isEmpty()) {
            for (Map.Entry<UUID, Integer> entry : List.copyOf(PENDING_DIM_PULL_TICK.entrySet())) {
                if (nowTick < entry.getValue()) {
                    continue;
                }
                UUID ownerId = entry.getKey();
                PENDING_DIM_PULL_TICK.remove(ownerId);
                ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
                if (isReadyHumanOwner(owner)) {
                    pullCrossDimensionCompanions(server, owner, nowTick, true);
                }
            }
        }

        if (nowTick % 2 == 0) {
            for (ServerPlayer sp : List.copyOf(server.getPlayerList().getPlayers())) {
                if (sp instanceof AiPlayerEntity aiPlayer && aiPlayer.isAlive()
                        && aiPlayer.level() instanceof ServerLevel sl) {
                    ServerPlayer owner = resolveReadyOwner(server, aiPlayer.ownerId());
                    XiaoxiangFlightAndSwordService.tickPassiveFlightAndNatalSword(aiPlayer, owner, sl);
                }
            }
        }

        if (nowTick % 10 == 0) {
            for (ServerPlayer sp : List.copyOf(server.getPlayerList().getPlayers())) {
                if (sp instanceof AiPlayerEntity aiPlayer && aiPlayer.isAlive()) {
                    CultivationCapability.get((Player) aiPlayer).ifPresent(data -> {
                        if (data.isInTribulation()) {
                            tickTribulationCare(aiPlayer, data);
                        }
                    });
                }
            }
        }

        if (nowTick % 20 == 0) {
            for (ServerPlayer sp : List.copyOf(server.getPlayerList().getPlayers())) {
                if (sp instanceof AiPlayerEntity aiPlayer && aiPlayer.isAlive()) {
                    XiaoxiangZhenyuanService.tickOneSecondSedimentation(aiPlayer);
                }
            }
        }

        if (nowTick % 40 != 0) {
            return;
        }
        Set<UUID> ownersNeedingRevive = new HashSet<>();
        for (ServerPlayer sp : List.copyOf(server.getPlayerList().getPlayers())) {
            if (sp instanceof AiPlayerEntity aiPlayer) {
                if (!aiPlayer.isAlive() || aiPlayer.getHealth() <= 0.0F || aiPlayer.deathTime > 0 || aiPlayer.isRemoved()) {
                    UUID ownerId = aiPlayer.ownerId();
                    AiCompanionXiaoxiangMod.LOGGER.info(
                            "[AI Companion x Xiaoxiang] Watchdog detected dead AiPlayerEntity {} (hp={}, deathTime={}); auto-reviving",
                            aiPlayer.getName().getString(), aiPlayer.getHealth(), aiPlayer.deathTime);
                    aiPlayer.dismissAgent(server);
                    if (ownerId != null) {
                        ownersNeedingRevive.add(ownerId);
                    }
                    continue;
                }
                ensureOriginInitialized(aiPlayer);
                CompanionStudyService.studyInventory(aiPlayer, null, false);
                XiaoxiangZhenyuanService.autoAllocateZhenyuan(aiPlayer, null, false);
                applyOutOfCombatQiRegen(aiPlayer);
                if (nowTick % 400 == 0) {
                    CompanionStudyService.autoEquipRealTreasuresFromBag(aiPlayer);
                }
                if (nowTick % 600 == 0 && aiPlayer.level() instanceof ServerLevel sl) {
                    ServerPlayer stashOwner = resolveReadyOwner(server, aiPlayer.ownerId());
                    XiaoxiangLootAndStashService.tryAutoCompactAndStash(aiPlayer, sl, stashOwner, nowTick);
                }
                if (nowTick % 200 == 0) {
                    ServerPlayer sectOwner = resolveReadyOwner(server, aiPlayer.ownerId());
                    if (sectOwner != null) {
                        XiaoxiangFarmAndSectService.syncCompanionToOwnerSect(aiPlayer, sectOwner, false);
                        if (aiPlayer.level() instanceof ServerLevel sl) {
                            XiaoxiangSquadService.tickAutoSquadDispatch(aiPlayer, sl, sectOwner, nowTick);
                        }
                    }
                }
                if (nowTick % 1800 == 0 && aiPlayer.level() instanceof ServerLevel sl) {
                    ServerPlayer owner = resolveReadyOwner(server, aiPlayer.ownerId());
                    XiaoxiangGrowthService.tryExchangeSectBooks(aiPlayer, sl, owner, false);
                }
                if (nowTick % 2400 == 0 && aiPlayer.level() instanceof ServerLevel sl) {
                    ServerPlayer owner = resolveReadyOwner(server, aiPlayer.ownerId());
                    XiaoxiangGrowthService.tryAutoBuyNearbyBooks(aiPlayer, sl, owner, false);
                }
                if (nowTick % 120 == 0 && aiPlayer.level() instanceof ServerLevel sl) {
                    CultivationCapability.get((Player) aiPlayer).ifPresent(data -> {
                        if (data.canBreakthrough()
                                && !XiaoxiangZhenyuanService.shouldDeferAutoBreakthroughForSediment(aiPlayer, data)) {
                            AiActionCommand cur = aiPlayer.action();
                            boolean idleOrFollow = cur == null
                                    || cur.type() == AiActionCommand.ActionType.FOLLOW_PLAYER
                                    || cur.type() == AiActionCommand.ActionType.REST_IDLE
                                    || cur.type() == AiActionCommand.ActionType.CHAT_ONLY;
                            if (idleOrFollow) {
                                ServerPlayer owner = resolveReadyOwner(server, aiPlayer.ownerId());
                                XiaoxiangActionHandler.tryAutoBreakthrough(aiPlayer, data, sl, owner, false);
                            }
                        }
                    });
                }
            } else if (isReadyHumanOwner(sp) && !PENDING_DIM_PULL_TICK.containsKey(sp.getUUID())) {
                pullCrossDimensionCompanions(server, sp, nowTick, false);
            }
        }

        // Immediate auto-revive for any owner whose companion was purged by the dead-zombie watchdog
        if (!ownersNeedingRevive.isEmpty() && AiCompanionMod.instance() != null) {
            for (UUID ownerId : ownersNeedingRevive) {
                ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
                if (isReadyHumanOwner(owner)) {
                    OWNER_AUTO_REVIVE_COOLDOWN.put(ownerId, nowTick + AUTO_REVIVE_COOLDOWN_TICKS);
                    AiCompanionMod.manager().spawnOrSummon(owner);
                }
            }
        }

        // Periodic safety net (every 6s): if any enabled API companion is missing, auto-summon/revive her
        if (nowTick % 120 == 0 && AiCompanionMod.instance() != null) {
            checkMissingEnabledCompanions(server, nowTick);
        }
    }

    /**
     * Protects an AI cultivator during heavenly tribulation:
     * - Automatically activates equipped Unbreakable Shield Bastion treasure if available
     * - Automatically consumes food / recovery items when HP drops below 75%
     */
    public static void tickTribulationCare(AiPlayerEntity aiPlayer, CultivationData data) {
        if (aiPlayer == null || data == null || !data.isInTribulation() || !aiPlayer.isAlive()) {
            return;
        }
        // 1. Activate defensive bastion treasure shield (mirrors Xiaoxiang's MaidTribulationCare)
        if (UnbreakableShieldOrbitHandler.remainingShields(aiPlayer) <= 0) {
            ItemStack shield = findBastionTreasure(aiPlayer, data);
            if (!shield.isEmpty()) {
                TreasureAbility ability = TreasureAbility.UNBREAKABLE_SHIELD_BASTION;
                if (EquipmentProcCooldowns.isReady(aiPlayer, shield, ability)
                        && ImmortalForce.canUse(aiPlayer, shield)
                        && TreasureAbilityService.canAffordActivation(aiPlayer, ability)
                        && TreasureAbilityService.canBeginActivation(aiPlayer)) {
                    TreasureAbilityService.ActivationResult res = TreasureAbilityService.activate(aiPlayer, ability, shield);
                    if (res.success()) {
                        CapabilityEvents.syncToClient(aiPlayer);
                    }
                }
            }
        }
        // 2. Drink healing / recovery food or pills if wounded during lightning waves
        if (aiPlayer.getHealth() < aiPlayer.getMaxHealth() * 0.75F) {
            aiPlayer.eatIfNeeded();
        }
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

    private static void applyOutOfCombatQiRegen(AiPlayerEntity aiPlayer) {
        float maxHp = aiPlayer.getMaxHealth();
        if (aiPlayer.getHealth() >= maxHp || aiPlayer.hurtTime > 0 || aiPlayer.isOnFire()) {
            return;
        }
        int sinceLastHurt = aiPlayer.tickCount - aiPlayer.getLastHurtByMobTimestamp();
        if (sinceLastHurt > 100 || aiPlayer.getLastHurtByMobTimestamp() <= 0) {
            aiPlayer.heal(Math.max(1.0F, maxHp * 0.03F));
        }
    }

    private static void checkMissingEnabledCompanions(MinecraftServer server, int nowTick) {
        AiCompanionConfig config;
        try {
            config = AiCompanionMod.configStore()
                    .loadWorldConfig(server.getWorldPath(LevelResource.ROOT))
                    .copy()
                    .sanitize();
        } catch (RuntimeException ex) {
            return;
        }
        if (!config.enabled || !config.autoSpawnCompanion || !config.isApiMode()) {
            return;
        }
        List<LlmApiProfile> usable = config.usableApiProfiles();
        if (usable.isEmpty()) {
            return;
        }
        for (ServerPlayer sp : List.copyOf(server.getPlayerList().getPlayers())) {
            if (!isReadyHumanOwner(sp)) {
                continue;
            }
            UUID ownerId = sp.getUUID();
            int nextAllowed = OWNER_AUTO_REVIVE_COOLDOWN.getOrDefault(ownerId, 0);
            if (nowTick < nextAllowed) {
                continue;
            }
            List<CompanionAgent> live = findAllOwnedCompanions(server, ownerId);
            Set<String> liveSlots = new HashSet<>();
            for (CompanionAgent agent : live) {
                if (agent.isPlayerAgent() && agent.apiSlotId() != null) {
                    liveSlots.add(agent.apiSlotId());
                }
            }
            boolean missingAny = false;
            for (LlmApiProfile profile : usable) {
                if (profile == null) {
                    continue;
                }
                if ("api-1".equals(profile.id) && CompanionRosterStore.isPrimarySleeping()) {
                    continue;
                }
                if (!liveSlots.contains(profile.id)) {
                    missingAny = true;
                    break;
                }
            }
            if (missingAny) {
                OWNER_AUTO_REVIVE_COOLDOWN.put(ownerId, nowTick + AUTO_REVIVE_COOLDOWN_TICKS);
                purgeDeadOwnedCompanions(server, ownerId);
                AiCompanionMod.manager().spawnOrSummon(sp);
            }
        }
    }

    /**
     * Immediately recalls all owned companions (cross-dimension or far away) to the owner's side.
     * Returns the number of companions recalled.
     */
    public static int recallCompanionsToOwner(ServerPlayer owner) {
        if (!isReadyHumanOwner(owner) || owner.getServer() == null) {
            return 0;
        }
        MinecraftServer server = owner.getServer();
        int nowTick = server.getTickCount();
        List<CompanionAgent> owned = findAllOwnedCompanions(server, owner.getUUID());
        int movedCount = 0;
        for (int i = 0; i < owned.size(); i++) {
            CompanionAgent companion = owned.get(i);
            if (recallSingleCompanion(owner, companion, i)) {
                movedCount++;
            }
        }
        if (AiCompanionMod.instance() != null) {
            AiCompanionMod.manager().syncStatus(owner);
        }
        return movedCount;
    }

    /**
     * Immediately teleports one specific owned companion directly to the owner's side,
     * supporting both same-dimension and cross-dimension transfers.
     */
    public static boolean recallSingleCompanion(ServerPlayer owner, CompanionAgent companion, int slotIndex) {
        if (!isReadyHumanOwner(owner) || owner.getServer() == null || companion == null) {
            return false;
        }
        MinecraftServer server = owner.getServer();
        int nowTick = server.getTickCount();
        UUID compId = companion.asEntity().getUUID();
        COMPANION_DIM_FAILURES.remove(compId);
        COMPANION_TP_COOLDOWN.remove(compId);
        boolean ok = teleportCompanionToOwner(server, owner, companion, slotIndex, nowTick);
        if (AiCompanionMod.instance() != null) {
            AiCompanionMod.manager().syncStatus(owner);
        }
        return ok;
    }

    private static boolean isRestrictedDuelDimension(ResourceKey<Level> dim) {
        if (dim == null || dim.location() == null) {
            return false;
        }
        String path = dim.location().getPath().toLowerCase(java.util.Locale.ROOT);
        return path.equals("heaven_ladder")
                || path.equals("sect_arena")
                || path.equals("tournament_realm")
                || path.equals("battle_history")
                || path.contains("arena")
                || path.contains("tournament");
    }

    private static boolean isReadyHumanOwner(ServerPlayer player) {
        return player != null
                && !(player instanceof AiPlayerEntity)
                && player.isAlive()
                && !player.isSpectator()
                && !player.isRemoved();
    }

    private static void pullCrossDimensionCompanions(MinecraftServer server, ServerPlayer owner, int nowTick, boolean force) {
        ServerLevel targetLevel = owner.serverLevel();
        ResourceKey<Level> targetDim = targetLevel.dimension();
        if (isRestrictedDuelDimension(targetDim)) {
            return;
        }
        List<CompanionAgent> owned = findAllOwnedCompanions(server, owner.getUUID());
        if (owned.isEmpty()) {
            return;
        }
        boolean anyMoved = false;
        int slot = 0;
        for (CompanionAgent companion : owned) {
            LivingEntity actor = companion.asEntity();
            if (actor.level() == targetLevel) {
                COMPANION_DIM_FAILURES.remove(actor.getUUID());
                continue;
            }
            UUID compId = actor.getUUID();
            if (!force) {
                int cooldownUntil = COMPANION_TP_COOLDOWN.getOrDefault(compId, 0);
                if (nowTick < cooldownUntil) {
                    continue;
                }
                DimFailureTracker tracker = COMPANION_DIM_FAILURES.get(compId);
                if (tracker != null && tracker.targetDim().equals(targetDim) && tracker.attempts() >= MAX_DIM_RETRIES) {
                    continue;
                }
            }
            COMPANION_TP_COOLDOWN.put(compId, nowTick + TELEPORT_RETRY_COOLDOWN_TICKS);
            if (teleportCompanionToOwner(server, owner, companion, slot++, nowTick)) {
                COMPANION_DIM_FAILURES.remove(compId);
                anyMoved = true;
            } else {
                DimFailureTracker prev = COMPANION_DIM_FAILURES.get(compId);
                int attempts = (prev != null && prev.targetDim().equals(targetDim)) ? prev.attempts() + 1 : 1;
                COMPANION_DIM_FAILURES.put(compId, new DimFailureTracker(targetDim, attempts));
                AiCompanionXiaoxiangMod.LOGGER.warn(
                        "[AI Companion x Xiaoxiang] Cross-dimension follow attempt {}/{} did not transfer {} to {}",
                        attempts, MAX_DIM_RETRIES, actor.getName().getString(), targetDim.location());
            }
        }
        if (anyMoved && AiCompanionMod.instance() != null) {
            AiCompanionMod.manager().syncStatus(owner);
        }
    }

    private static boolean teleportCompanionToOwner(
            MinecraftServer server, ServerPlayer owner, CompanionAgent companion, int slotIndex, int nowTick) {
        ServerLevel targetLevel = owner.serverLevel();
        LivingEntity actor = companion.asEntity();
        UUID compId = actor.getUUID();
        String fromDim = actor.level().dimension().location().toString();
        boolean crossDim = actor.level() != targetLevel;

        Vec3 pos = findSafeNearbyPosition(owner, actor, slotIndex);
        if (actor instanceof AiPlayerEntity ap) {
            if (ap.getVehicle() instanceof SeatEntity) {
                ap.stopRiding();
            }
            cureSoulStateIfNeeded(ap);
        }
        companion.stopWork();
        boolean moved;
        try {
            moved = companion.teleportToLevel(targetLevel, pos.x, pos.y, pos.z, owner.getYRot(), 0.0f);
        } catch (RuntimeException ex) {
            AiCompanionXiaoxiangMod.LOGGER.error(
                    "[AI Companion x Xiaoxiang] Failed to teleport companion {} from {} to {}",
                    actor.getName().getString(), fromDim, targetLevel.dimension().location(), ex);
            return false;
        }
        if (!moved) {
            return false;
        }
        CompanionAgent arrived = findAgentAfterTeleport(server, targetLevel, compId, companion);
        if (arrived == null || arrived.asEntity().level() != targetLevel) {
            return false;
        }
        arrived.assign(AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER));
        boolean zh = arrived.prefersChinese();
        if (crossDim) {
            arrived.showSpeechBubble(zh ? "我也跟过来啦！" : "Right behind you!", 90);
            AiCompanionXiaoxiangMod.LOGGER.info(
                    "[AI Companion x Xiaoxiang] Pulled companion {} across dimensions: {} -> {} (tick={})",
                    arrived.asEntity().getName().getString(), fromDim, targetLevel.dimension().location(), nowTick);
        } else {
            arrived.showSpeechBubble(zh ? "我赶回来啦！" : "I'm right here!", 70);
        }
        if (arrived instanceof AiPlayerEntity ap) {
            ensureOriginInitialized(ap);
        }
        return true;
    }

    private static CompanionAgent findAgentAfterTeleport(
            MinecraftServer server, ServerLevel targetLevel, UUID uuid, CompanionAgent fallback) {
        ServerPlayer sp = server.getPlayerList().getPlayer(uuid);
        if (sp instanceof AiPlayerEntity ap) {
            return ap;
        }
        Entity entity = targetLevel.getEntity(uuid);
        if (entity instanceof CompanionAgent agent) {
            return agent;
        }
        return fallback;
    }

    private static Vec3 findSafeNearbyPosition(ServerPlayer owner, LivingEntity entity, int slotIndex) {
        ServerLevel level = owner.serverLevel();
        List<Vec3> candidates = new ArrayList<>();
        for (BlockPos feet : BlockPos.withinManhattan(owner.blockPosition(), 4, 2, 4)) {
            if (!level.isLoaded(feet)
                    || !level.isInWorldBounds(feet)
                    || !level.getWorldBorder().isWithinBounds(feet)) {
                continue;
            }
            if (!level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), Direction.UP)) {
                continue;
            }
            if (!level.getFluidState(feet).isEmpty()) {
                continue;
            }
            Vec3 pos = Vec3.atBottomCenterOf(feet);
            if (pos.distanceToSqr(owner.position()) < 1.8) {
                continue;
            }
            if (!level.noCollision(entity, entity.getDimensions(entity.getPose()).makeBoundingBox(pos))) {
                continue;
            }
            candidates.add(pos);
        }
        if (candidates.isEmpty()) {
            return owner.position();
        }
        return candidates.get(Math.floorMod(slotIndex * 3, candidates.size()));
    }

    public static List<CompanionAgent> findAllOwnedCompanions(MinecraftServer server, UUID ownerId) {
        List<CompanionAgent> result = new ArrayList<>();
        if (server == null || ownerId == null) {
            return result;
        }
        for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
            if (sp instanceof AiPlayerEntity ap && ap.isAlive() && ownerId.equals(ap.ownerId())) {
                result.add(ap);
            }
        }
        for (ServerLevel level : server.getAllLevels()) {
            result.addAll(level.getEntities(
                    ModEntities.AI_COMPANION.get(),
                    companion -> companion.isAlive() && ownerId.equals(companion.ownerId())));
        }
        return result;
    }

    public static void ensureOriginInitialized(AiPlayerEntity aiPlayer) {
        if (aiPlayer == null || aiPlayer.level().isClientSide()) {
            return;
        }
        CultivationCapability.get((Player) aiPlayer).ifPresent(data -> {
            boolean modified = false;
            if (!data.hasChosenIdentity()) {
                data.setIdentityId(Identity.FARMER.id());
                data.setRace(Race.HUMAN);
                SpiritRoot chosenRoot = pickDeterministicSpiritRoot(aiPlayer);
                data.setSpiritRoot(chosenRoot);
                data.ensureSpiritRootForRace(aiPlayer.getUUID().getMostSignificantBits());
                data.setPhysique(Physique.MORTAL_BODY);
                data.setMortalLifespan(100);
                data.setBoneAge(16.0);
                data.initializeChronologicalAge();
                data.setFoundationDao(FoundationDao.NONE);
                data.markInitialFatePlateIssued();
                data.ensureSpellsForRealm();
                modified = true;
                AiCompanionXiaoxiangMod.LOGGER.info(
                        "[AI Companion x Xiaoxiang] Initialized cultivation origin for AI teammate {} (root={})",
                        aiPlayer.getName().getString(),
                        data.getSpiritRoot().id());
            } else if (!data.isInitialFatePlateIssued()) {
                data.markInitialFatePlateIssued();
                modified = true;
            }

            boolean removedFatePlate = stripReincarnationFatePlates(aiPlayer);
            boolean clearedProtection = clearOriginProtectionState(aiPlayer);
            boolean curedSoul = cureSoulStateData(aiPlayer, data);
            boolean equippedStarter = CompanionStudyService.ensureStarterTechnique(aiPlayer, data);
            if (modified || removedFatePlate || clearedProtection || curedSoul || equippedStarter) {
                CapabilityEvents.syncToClient(aiPlayer);
            }
            if (curedSoul) {
                SoulStateHandler.broadcastSouls(aiPlayer.getServer());
            }
        });
    }

    public static boolean cureSoulStateIfNeeded(AiPlayerEntity aiPlayer) {
        if (aiPlayer == null || aiPlayer.level().isClientSide()) {
            return false;
        }
        boolean[] cured = new boolean[]{false};
        CultivationCapability.get((Player) aiPlayer).ifPresent(data -> {
            if (cureSoulStateData(aiPlayer, data)) {
                cured[0] = true;
                CapabilityEvents.syncToClient(aiPlayer);
                SoulStateHandler.broadcastSouls(aiPlayer.getServer());
            }
        });
        return cured[0];
    }

    private static boolean cureSoulStateData(AiPlayerEntity aiPlayer, CultivationData data) {
        CompoundTag pd = aiPlayer.getPersistentData();
        boolean hadBridgeReturn = pd.getBoolean(DifuDeathTransferQueue.RETURN_TO_BRIDGE);
        boolean hadPhase = pd.getBoolean("xxcSoulPhaseApplied");
        boolean stuck = data.isSoulState()
                || data.isReincarnationPending()
                || data.isSoulDeathChoicePending()
                || hadBridgeReturn
                || hadPhase;
        if (!stuck) {
            return false;
        }
        DifuDeathTransferQueue.cancelPlayer(aiPlayer.getUUID());
        DifuDeathTransferQueue.clearLegacyDeathState(data);
        data.setSoulState(false);
        data.setReincarnationPending(false);
        data.setReincarnationReady(false);
        data.setDifuTicks(0);
        pd.remove(DifuDeathTransferQueue.RETURN_TO_BRIDGE);
        pd.remove("xxcSoulPhaseApplied");
        pd.remove("xxcSoulPhasePrevNoGravity");
        pd.remove("xxcSoulPhasePrevNoPhysics");
        aiPlayer.noPhysics = false;
        aiPlayer.setNoGravity(false);
        AiCompanionXiaoxiangMod.LOGGER.info(
                "[AI Companion x Xiaoxiang] Cured stuck difu/soul state on AI teammate {}",
                aiPlayer.getName().getString());
        return true;
    }

    private static SpiritRoot pickDeterministicSpiritRoot(AiPlayerEntity aiPlayer) {
        List<SpiritRoot> selectable = new ArrayList<>();
        for (SpiritRoot root : SpiritRoot.values()) {
            if (root.isSelectableRoot()) {
                selectable.add(root);
            }
        }
        if (selectable.isEmpty()) {
            return SpiritRoot.HEAVENLY_HIDDEN;
        }
        int idx = Math.floorMod(aiPlayer.getUUID().hashCode(), selectable.size());
        return selectable.get(idx);
    }

    private static boolean stripReincarnationFatePlates(AiPlayerEntity aiPlayer) {
        Item fatePlate = ModItems.REINCARNATION_FATE_PLATE.get();
        boolean removed = false;
        Inventory inv = aiPlayer.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.is(fatePlate)) {
                inv.setItem(i, ItemStack.EMPTY);
                removed = true;
            }
        }
        return removed;
    }

    private static boolean clearOriginProtectionState(AiPlayerEntity aiPlayer) {
        CompoundTag pd = aiPlayer.getPersistentData();
        boolean hadTag = pd.contains(ORIGIN_PROTECTION_START_TAG)
                || pd.contains(IdentityDrawHandler.ORIGIN_PROTECTION_PREVIOUS_INVULNERABLE_TAG);
        if (hadTag) {
            pd.remove(ORIGIN_PROTECTION_START_TAG);
            pd.remove(IdentityDrawHandler.ORIGIN_PROTECTION_PREVIOUS_INVULNERABLE_TAG);
            aiPlayer.setInvulnerable(false);
            aiPlayer.setInvisible(false);
        }
        return hadTag;
    }

    public static String formatRealmSummary(CultivationData data) {
        if (data == null) {
            return "凡人";
        }
        String realmName = data.getRealm().displayName().getString();
        if (data.getRealm().name().equals("QI_REFINING")) {
            return realmName + "第" + data.getQiLayer() + "层";
        }
        if (data.getRealm().name().equals("MORTAL")) {
            return realmName;
        }
        return realmName + data.getSubStage().displayName().getString();
    }
}
