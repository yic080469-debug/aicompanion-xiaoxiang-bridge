package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.AiCompanionMod;
import com.aicompanion.entity.AiCompanionEntity;
import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.entity.ModEntities;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.xiaoxiang.AiCompanionXiaoxiangMod;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.FoundationDao;
import com.xiaoxiang.cultivation.cultivation.Identity;
import com.xiaoxiang.cultivation.cultivation.Physique;
import com.xiaoxiang.cultivation.cultivation.SpiritRoot;
import com.xiaoxiang.cultivation.cultivation.race.Race;
import com.xiaoxiang.cultivation.event.CapabilityEvents;
import com.xiaoxiang.cultivation.event.DifuDeathTransferQueue;
import com.xiaoxiang.cultivation.event.IdentityDrawHandler;
import com.xiaoxiang.cultivation.event.SoulStateHandler;
import com.xiaoxiang.cultivation.registry.ModItems;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.ProjectileImpactEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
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

    private static final Map<UUID, Integer> PENDING_DIM_PULL_TICK = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> COMPANION_TP_COOLDOWN = new ConcurrentHashMap<>();
    private static final Map<UUID, DimFailureTracker> COMPANION_DIM_FAILURES = new ConcurrentHashMap<>();

    private record DimFailureTracker(ResourceKey<Level> targetDim, int attempts) {
    }

    private CultivationCompanionGuards() {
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
        CompanionStudyService.clearFor(id);
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        PENDING_DIM_PULL_TICK.clear();
        COMPANION_TP_COOLDOWN.clear();
        COMPANION_DIM_FAILURES.clear();
        CompanionStudyService.clearCache();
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

        if (nowTick % 40 != 0) {
            return;
        }
        for (ServerPlayer sp : List.copyOf(server.getPlayerList().getPlayers())) {
            if (sp instanceof AiPlayerEntity aiPlayer) {
                ensureOriginInitialized(aiPlayer);
                CompanionStudyService.studyInventory(aiPlayer, null, false);
            } else if (isReadyHumanOwner(sp) && !PENDING_DIM_PULL_TICK.containsKey(sp.getUUID())) {
                pullCrossDimensionCompanions(server, sp, nowTick, false);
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
