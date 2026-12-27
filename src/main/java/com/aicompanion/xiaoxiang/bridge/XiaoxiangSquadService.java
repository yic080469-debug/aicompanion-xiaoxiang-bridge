package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.AiCompanionMod;
import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.xiaoxiang.roster.CompanionRosterStore;
import com.xiaoxiang.cultivation.block.SectTaskBoardBlockEntity;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.event.BreakthroughAnimationHandler;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;

/**
 * "1 API Leader + N Pure-Local Squad" commander & Mode-B autonomous scheduler:
 * - Automatically designates an online API-enabled companion (or user-pinned slot) as the Squad Leader.
 * - Injects a concise [小队成员状态] summary into the leader's LLM sensory context so one API brain
 *   can see every teammate's realm, HP, activity, stance, and build style.
 * - Executes compound single-turn delegation commands (`xx:squad:self=refine;哈吉米=meditate;all=stance:defensive`
 *   and `xx:team:<name|all>:<order>`), dispatching to pure-local teammates instantly with 0 extra API calls.
 * - Mode B (toggleable in UI & chat): when the leader sees an API-disabled teammate standing idle while
 *   near base (or near a fightable threat), automatically assigns productive tasks (cushion meditation,
 *   ripe spirit herb harvesting, sect task board, or defense) without ever interrupting tribulations,
 *   active combat, active cultivation chores, or recent human-issued orders.
 */
public final class XiaoxiangSquadService {
    private static final int PLAYER_ORDER_PROTECT_TICKS = 2400; // 120s protection after direct human command
    private static final int IDLE_BEFORE_CHORE_TICKS = 500;     // 25s idle before assigning cushion/farm/board
    private static final int IDLE_BEFORE_GROUND_MED_TICKS = 900; // 45s idle before ground meditation
    private static final int AUTO_DISPATCH_COOLDOWN_TICKS = 1800; // 90s per-teammate auto-dispatch cooldown
    private static final int SECT_BOARD_COOLDOWN_TICKS = 6000;    // 5m per-teammate task-board cooldown

    private static final Map<UUID, Integer> PLAYER_ORDER_UNTIL_TICK = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> IDLE_SINCE_TICK = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> LAST_AUTO_DISPATCH_TICK = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> LAST_BOARD_DISPATCH_TICK = new ConcurrentHashMap<>();
    private static final Map<UUID, OwnerAnchor> OWNER_ANCHORS = new ConcurrentHashMap<>();

    private record OwnerAnchor(Vec3 pos, int sinceTick) {
    }

    private XiaoxiangSquadService() {
    }

    public static void clearFor(UUID uuid) {
        if (uuid == null) {
            PLAYER_ORDER_UNTIL_TICK.clear();
            IDLE_SINCE_TICK.clear();
            LAST_AUTO_DISPATCH_TICK.clear();
            LAST_BOARD_DISPATCH_TICK.clear();
            OWNER_ANCHORS.clear();
        } else {
            PLAYER_ORDER_UNTIL_TICK.remove(uuid);
            IDLE_SINCE_TICK.remove(uuid);
            LAST_AUTO_DISPATCH_TICK.remove(uuid);
            LAST_BOARD_DISPATCH_TICK.remove(uuid);
            OWNER_ANCHORS.remove(uuid);
        }
    }

    public static void markPlayerOrder(CompanionAgent companion) {
        if (companion == null) {
            return;
        }
        LivingEntity actor = companion.asEntity();
        MinecraftServer server = actor.getServer();
        int nowTick = server != null ? server.getTickCount() : actor.tickCount;
        PLAYER_ORDER_UNTIL_TICK.put(actor.getUUID(), nowTick + PLAYER_ORDER_PROTECT_TICKS);
        IDLE_SINCE_TICK.remove(actor.getUUID());
    }

    public static boolean isAutoDispatchEnabled() {
        return CompanionRosterStore.isSquadAutoDispatch();
    }

    public static boolean toggleAutoDispatch() {
        boolean next = !CompanionRosterStore.isSquadAutoDispatch();
        CompanionRosterStore.setSquadAutoDispatch(next);
        return next;
    }

    public static void setAutoDispatchEnabled(boolean enabled) {
        CompanionRosterStore.setSquadAutoDispatch(enabled);
    }

    /**
     * Resolves the active API-enabled squad leader's slotId for this human owner.
     * Prefers the user-pinned slot if it is online and has API enabled; otherwise picks
     * the first online companion with API enabled (typically api-1).
     */
    public static String resolveActiveLeaderSlotId(MinecraftServer server, UUID ownerId) {
        if (server == null || ownerId == null) {
            return "";
        }
        List<CompanionAgent> owned = CultivationCompanionGuards.findAllOwnedCompanions(server, ownerId);
        if (owned.size() < 2) {
            // Still allow reporting the sole API companion as leader in UI when pinned/enabled
            for (CompanionAgent c : owned) {
                if (isEligibleApiLeader(c)) {
                    return c.apiSlotId();
                }
            }
            return "";
        }
        String pinned = CompanionRosterStore.getPinnedSquadLeaderSlot();
        if (!pinned.isBlank()) {
            for (CompanionAgent c : owned) {
                if (pinned.equals(c.apiSlotId()) && isEligibleApiLeader(c)) {
                    return pinned;
                }
            }
        }
        for (CompanionAgent c : owned) {
            if ("api-1".equals(c.apiSlotId()) && isEligibleApiLeader(c)) {
                return "api-1";
            }
        }
        for (CompanionAgent c : owned) {
            if (isEligibleApiLeader(c)) {
                return c.apiSlotId();
            }
        }
        return "";
    }

    public static boolean isSquadLeader(CompanionAgent companion) {
        if (!isEligibleApiLeader(companion)) {
            return false;
        }
        LivingEntity actor = companion.asEntity();
        MinecraftServer server = actor.getServer();
        UUID ownerId = companion.ownerId();
        if (server == null || ownerId == null) {
            return false;
        }
        String leaderSlot = resolveActiveLeaderSlotId(server, ownerId);
        return !leaderSlot.isBlank() && leaderSlot.equals(companion.apiSlotId());
    }

    private static boolean isEligibleApiLeader(CompanionAgent c) {
        if (c == null || !(c instanceof AiPlayerEntity ap) || !ap.isAlive()) {
            return false;
        }
        String slot = c.apiSlotId();
        return slot != null && !slot.isBlank() && !CompanionRosterStore.isApiDisabled(slot);
    }

    /**
     * Builds the [小队成员状态] sensory line for the API Squad Leader.
     * Returns empty string if this companion is not the leader or has no online teammates.
     */
    public static String buildSquadStatusLine(CompanionAgent self, ServerLevel level, boolean zh) {
        if (self == null || level == null || !isSquadLeader(self)) {
            return "";
        }
        MinecraftServer server = level.getServer();
        UUID ownerId = self.ownerId();
        if (server == null || ownerId == null) {
            return "";
        }
        UUID selfUuid = self.asEntity().getUUID();
        List<CompanionAgent> all = CultivationCompanionGuards.findAllOwnedCompanions(server, ownerId);
        List<String> members = new ArrayList<>();
        for (CompanionAgent mate : all) {
            LivingEntity mActor = mate.asEntity();
            if (mActor.getUUID().equals(selfUuid) || !mActor.isAlive()) {
                continue;
            }
            String mName = mActor.getName().getString();
            String distStr = mActor.level() == level
                    ? Math.round(mActor.distanceTo(self.asEntity())) + "m"
                    : (zh ? "异维" : "otherDim");
            String hpStr = String.format(Locale.ROOT, "HP%.0f/%.0f", mActor.getHealth(), mActor.getMaxHealth());
            String realmStr = zh ? "灵侍" : "maid";
            String busyTag = describeActivityState(mate, zh);
            String extra = "";
            if (mActor instanceof AiPlayerEntity map) {
                CultivationData d = CultivationCapability.get((Player) map).orElse(null);
                if (d != null) {
                    long maxP = Math.max(1L, d.getMaxCultivation());
                    int pct = (int) Math.min(100L, (d.getCultivationProgress() * 100L) / maxP);
                    realmStr = CultivationCompanionGuards.formatRealmSummary(d) + " " + pct + "%"
                            + (d.canBreakthrough() ? "(可突破)" : "");
                }
                String slotKey = XiaoxiangCombatTactics.resolveSlotKey(map);
                String stance = XiaoxiangCombatTactics.getStanceForSlot(slotKey).labelZh();
                String style = XiaoxiangZhenyuanService.getStyleForSlot(slotKey).labelZh();
                boolean localOnly = CompanionRosterStore.isApiDisabled(map.apiSlotId());
                extra = zh
                        ? "," + stance + ",流派:" + style + (localOnly ? ",纯本地" : ",API开")
                        : "," + stance + (localOnly ? ",local" : ",api");
            }
            members.add(mName + "(" + distStr + "," + realmStr + "," + hpStr + "," + busyTag + extra + ")");
        }
        if (members.isEmpty()) {
            return "";
        }
        boolean autoOn = CompanionRosterStore.isSquadAutoDispatch();
        if (zh) {
            return "[小队成员状态(你是API队长·自动排班:" + (autoOn ? "开" : "关")
                    + "·可用 xx:squad:名字=指令 调度全队)] " + String.join("; ", members);
        }
        return "[Squad Roster (You are API Leader, autoSchedule=" + (autoOn ? "ON" : "OFF")
                + ", use xx:squad:name=order)] " + String.join("; ", members);
    }

    /**
     * Executes compound or single-target squad commands:
     * - `xx:squad:self=refine;哈吉米=meditate;all=stance:defensive`
     * - `xx:team:哈吉米:meditate` or `xx:team:all:defend`
     */
    public static void executeSquadCommand(
            CompanionAgent caller,
            String verb,
            String rawArg,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        LivingEntity callerActor = caller.asEntity();
        MinecraftServer server = level.getServer();
        UUID ownerId = caller.ownerId();
        ServerPlayer notifyOwner = owner != null ? owner : resolveHumanOwner(server, ownerId);

        if (rawArg == null || rawArg.isBlank()) {
            caller.showSpeechBubble("请告诉我需要分派哪位队友做什么，比如「让哈吉米去打坐」或「全队护卫」～", 140);
            caller.setTaskStatusText("");
            finish.run();
            return;
        }

        List<CompanionAgent> allOwned = ownerId != null
                ? CultivationCompanionGuards.findAllOwnedCompanions(server, ownerId)
                : List.of(caller);
        UUID callerUuid = callerActor.getUUID();
        String callerName = callerActor.getName().getString();

        // Parse segments separated by ';' or '|' or Chinese '；'
        List<String> segments = new ArrayList<>();
        if ("team".equalsIgnoreCase(verb) && !rawArg.contains("=") && !rawArg.contains(";") && !rawArg.contains("|")) {
            // Single shorthand form: xx:team:<target>:<order>
            int colon = rawArg.indexOf(':');
            if (colon > 0 && colon < rawArg.length() - 1) {
                segments.add(rawArg.substring(0, colon).strip() + "=" + rawArg.substring(colon + 1).strip());
            } else {
                segments.add("all=" + rawArg.strip());
            }
        } else {
            String normalized = rawArg.replace('；', ';').replace('|', ';');
            for (String part : normalized.split(";")) {
                String clean = part.strip();
                if (!clean.isEmpty()) {
                    segments.add(clean);
                }
            }
        }

        String selfOrder = null;
        Map<UUID, String> dispatchedSummary = new LinkedHashMap<>();
        List<String> missingTargets = new ArrayList<>();

        for (String seg : segments) {
            String targetSpec;
            String orderSpec;
            int eq = seg.indexOf('=');
            if (eq > 0 && eq < seg.length() - 1) {
                targetSpec = seg.substring(0, eq).strip();
                orderSpec = seg.substring(eq + 1).strip();
            } else {
                int colon = seg.indexOf(':');
                if (colon > 0 && colon < seg.length() - 1) {
                    targetSpec = seg.substring(0, colon).strip();
                    orderSpec = seg.substring(colon + 1).strip();
                } else {
                    targetSpec = "all";
                    orderSpec = seg.strip();
                }
            }
            if (orderSpec.isEmpty()) {
                continue;
            }

            if (isSelfSpec(targetSpec, callerName)) {
                selfOrder = orderSpec;
                continue;
            }

            boolean includeAll = isAllSpec(targetSpec);
            boolean includeOthersOnly = isOthersSpec(targetSpec);
            List<CompanionAgent> matched = new ArrayList<>();
            for (CompanionAgent mate : allOwned) {
                LivingEntity mActor = mate.asEntity();
                if (!mActor.isAlive()) {
                    continue;
                }
                boolean isCaller = mActor.getUUID().equals(callerUuid);
                if (includeOthersOnly) {
                    if (!isCaller) {
                        matched.add(mate);
                    }
                } else if (includeAll) {
                    if (!isCaller) {
                        matched.add(mate);
                    } else if (selfOrder == null) {
                        selfOrder = orderSpec;
                    }
                } else if (matchesTargetName(mate, targetSpec)) {
                    if (isCaller) {
                        selfOrder = orderSpec;
                    } else {
                        matched.add(mate);
                    }
                }
            }

            if (matched.isEmpty() && !includeAll && !includeOthersOnly) {
                missingTargets.add(targetSpec);
                continue;
            }

            for (CompanionAgent mate : matched) {
                String resultLabel = applyOrderToCompanion(
                        mate, orderSpec, callerName, level, notifyOwner, true);
                if (!resultLabel.isBlank()) {
                    dispatchedSummary.put(mate.asEntity().getUUID(),
                            mate.asEntity().getName().getString() + "→" + resultLabel);
                }
            }
        }

        if (!dispatchedSummary.isEmpty()) {
            String summary = String.join("；", dispatchedSummary.values());
            caller.showSpeechBubble("小队已安排妥当：" + summary + "！", 140);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal(
                        "[小队指挥] 「" + callerName + "」分派：" + summary)
                        .withStyle(ChatFormatting.AQUA));
                if (AiCompanionMod.instance() != null) {
                    AiCompanionMod.manager().syncStatus(notifyOwner);
                }
            }
        } else if (!missingTargets.isEmpty() && selfOrder == null) {
            String msg = "没找到名为「" + String.join("、", missingTargets) + "」的在线队友。";
            caller.showSpeechBubble(msg, 130);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[小队指挥] " + msg).withStyle(ChatFormatting.YELLOW));
            }
        }

        // Execute leader's own follow-up order if specified, otherwise finish cleanly
        if (selfOrder != null && !selfOrder.isBlank()) {
            String selfRes = applyOrderToCompanion(caller, selfOrder, "", level, notifyOwner, true);
            if (!selfRes.isBlank() && dispatchedSummary.isEmpty()) {
                caller.showSpeechBubble("好，我这就去" + selfRes + "！", 120);
            }
            return;
        }
        caller.setTaskStatusText("");
        finish.run();
    }

    /**
     * Mode-B Autonomous Squad Scheduler:
     * Periodically inspects pure-local (API:关) teammates when the API leader is online and
     * auto-dispatch is enabled, assigning useful base/guard tasks to idle teammates without
     * interrupting combat, tribulations, ongoing cultivation chores, or recent player orders.
     */
    public static void tickAutoSquadDispatch(
            AiPlayerEntity leader, ServerLevel level, ServerPlayer owner, int nowTick) {
        if (leader == null || level == null || owner == null || !leader.isAlive()
                || !CompanionRosterStore.isSquadAutoDispatch()
                || !isSquadLeader(leader)) {
            return;
        }
        if (owner.serverLevel() != level) {
            return;
        }
        CultivationData leaderData = CultivationCapability.get((Player) leader).orElse(null);
        if (leaderData != null && (leaderData.isInTribulation() || leaderData.isSoulState())) {
            return;
        }

        // Track whether the human owner is relatively stationary (near base / meditating / sorting chests)
        UUID ownerId = owner.getUUID();
        Vec3 ownerPos = owner.position();
        OwnerAnchor prevAnchor = OWNER_ANCHORS.get(ownerId);
        if (prevAnchor == null || prevAnchor.pos().distanceToSqr(ownerPos) > 49.0) {
            OWNER_ANCHORS.put(ownerId, new OwnerAnchor(ownerPos, nowTick));
            prevAnchor = OWNER_ANCHORS.get(ownerId);
        }
        boolean ownerStationary = (nowTick - prevAnchor.sinceTick()) >= 320; // ~16s within 7 blocks

        MinecraftServer server = level.getServer();
        List<CompanionAgent> all = CultivationCompanionGuards.findAllOwnedCompanions(server, ownerId);
        if (all.size() < 2) {
            return;
        }

        // Check if there is an immediate fightable hostile threat near the owner/leader
        List<Monster> threats = level.getEntitiesOfClass(
                Monster.class,
                owner.getBoundingBox().inflate(14.0, 6.0, 14.0),
                m -> m.isAlive() && !m.isRemoved());
        boolean hasNearThreat = !threats.isEmpty();

        // Check if someone is already farming so we don't send 3 teammates onto the same small garden
        boolean someoneFarming = false;
        for (CompanionAgent c : all) {
            AiActionCommand cmd = c.action();
            if (cmd != null && cmd.type() == AiActionCommand.ActionType.INTERACT_BLOCK
                    && cmd.target() != null && cmd.target().toLowerCase(Locale.ROOT).startsWith("xx:farm")) {
                someoneFarming = true;
                break;
            }
        }

        UUID leaderUuid = leader.getUUID();
        String leaderName = leader.getName().getString();
        int dispatchedThisTick = 0;

        for (CompanionAgent mate : all) {
            if (dispatchedThisTick >= 1) {
                break; // Dispatch at most 1 teammate per cycle for natural, unhurried rhythm
            }
            LivingEntity mActor = mate.asEntity();
            UUID mId = mActor.getUUID();
            if (mId.equals(leaderUuid) || !mActor.isAlive() || mActor.level() != level) {
                continue;
            }
            // Only auto-schedule pure-local (API:关) or offline-maid teammates; API-enabled teammates think for themselves
            if (mate instanceof AiPlayerEntity map && !CompanionRosterStore.isApiDisabled(map.apiSlotId())) {
                continue;
            }
            if (!isTeammateIdleAndFree(mate, nowTick)) {
                IDLE_SINCE_TICK.remove(mId);
                continue;
            }

            int idleSince = IDLE_SINCE_TICK.computeIfAbsent(mId, k -> nowTick);
            int idleDuration = nowTick - idleSince;
            int lastDispatch = LAST_AUTO_DISPATCH_TICK.getOrDefault(mId, -100000);
            if (nowTick - lastDispatch < AUTO_DISPATCH_COOLDOWN_TICKS) {
                continue;
            }

            // Priority 0: Immediate threat near owner -> send idle teammate to guard (if fightable!)
            if (hasNearThreat && idleDuration >= 60) {
                boolean fightable = false;
                for (Monster m : threats) {
                    if (!(mate instanceof AiPlayerEntity map)
                            || XiaoxiangCombatTactics.shouldDefendMeditationThreat(map, level, owner, m)) {
                        fightable = true;
                        break;
                    }
                }
                if (fightable) {
                    dispatchAutoChore(leader, leaderName, mate, "defend", "贴身护卫", level, owner, nowTick);
                    dispatchedThisTick++;
                    continue;
                }
            }

            // Priority 0.5: Unopened Lootr chest right nearby (even while exploring!) -> claim free per-player share!
            if (mate instanceof AiPlayerEntity map && idleDuration >= 80
                    && XiaoxiangLootAndStashService.countTotalFreeSlots(map, level) > 2) {
                XiaoxiangLootAndStashService.RewardTarget lootrChest =
                        XiaoxiangLootAndStashService.findNearestRewardChest(map, level, 20, 8, true);
                if (lootrChest != null) {
                    dispatchAutoChore(leader, leaderName, map, "loot", "开启附近 Lootr 独立宝箱", level, owner, nowTick);
                    dispatchedThisTick++;
                    continue;
                }
            }

            // Only assign stationary base chores when the owner isn't actively travelling across the map
            if (!ownerStationary || idleDuration < IDLE_BEFORE_CHORE_TICKS) {
                continue;
            }

            if (mate instanceof AiPlayerEntity map) {
                CultivationData mData = CultivationCapability.get((Player) map).orElse(null);
                if (mData == null || mData.isSoulState()) {
                    continue;
                }

                // Priority 0.8: Bag nearly full near home chests -> auto-stash into base chests
                if (XiaoxiangStorageHelper.countFreeMainSlots(map) <= 6
                        && !XiaoxiangStorageHelper.findNearbyChestSources(level, map.blockPosition(), 10).isEmpty()) {
                    dispatchAutoChore(leader, leaderName, map, "stash", "将满袋战利品归仓存箱", level, owner, nowTick);
                    dispatchedThisTick++;
                    continue;
                }

                // Priority 1: Free unoccupied cushion nearby -> cushion meditation
                BlockPos freeCushion = XiaoxiangActionHandler.findBestQiCushion(
                        level, map.blockPosition(), map, 16, 6);
                if (freeCushion != null) {
                    dispatchAutoChore(leader, leaderName, map, "meditate", "蒲团打坐修炼", level, owner, nowTick);
                    dispatchedThisTick++;
                    continue;
                }

                // Priority 2: Mature spirit crops nearby (and nobody else already farming)
                if (!someoneFarming) {
                    BlockPos mature = XiaoxiangFarmAndSectService.findNextMatureCrop(level, map.blockPosition(), "");
                    if (mature != null) {
                        dispatchAutoChore(leader, leaderName, map, "farm", "采收并补种成熟灵草", level, owner, nowTick);
                        someoneFarming = true;
                        dispatchedThisTick++;
                        continue;
                    }
                }

                // Priority 3: Nearby Sect Task Board (if in a sect & 5-minute board cooldown ready)
                String sectId = mData.getSectId();
                int lastBoard = LAST_BOARD_DISPATCH_TICK.getOrDefault(mId, -100000);
                if (sectId != null && !sectId.isBlank()
                        && nowTick - lastBoard >= SECT_BOARD_COOLDOWN_TICKS
                        && hasNearbySectTaskBoard(level, map.blockPosition(), 20)) {
                    LAST_BOARD_DISPATCH_TICK.put(mId, nowTick);
                    dispatchAutoChore(leader, leaderName, map, "sect_task", "前往宗门任务板接交悬赏", level, owner, nowTick);
                    dispatchedThisTick++;
                    continue;
                }

                // Priority 4: Idle >= 45s while owner is stationary at base -> ground meditation
                if (idleDuration >= IDLE_BEFORE_GROUND_MED_TICKS) {
                    dispatchAutoChore(leader, leaderName, map, "meditate", "原地盘膝吐纳修炼", level, owner, nowTick);
                    dispatchedThisTick++;
                }
            }
        }
    }

    private static void dispatchAutoChore(
            AiPlayerEntity leader,
            String leaderName,
            CompanionAgent mate,
            String orderSpec,
            String choreLabel,
            ServerLevel level,
            ServerPlayer owner,
            int nowTick) {
        UUID mId = mate.asEntity().getUUID();
        LAST_AUTO_DISPATCH_TICK.put(mId, nowTick);
        IDLE_SINCE_TICK.remove(mId);
        applyOrderToCompanion(mate, orderSpec, leaderName, level, owner, false);
        String mateName = mate.asEntity().getName().getString();
        leader.showSpeechBubble("看「" + mateName + "」闲着，先安排她去" + choreLabel + "啦～", 120);
        if (owner != null) {
            owner.sendSystemMessage(Component.literal(
                    "[队长排班] 「" + leaderName + "」安排空闲队员「" + mateName + "」前往：" + choreLabel)
                    .withStyle(ChatFormatting.GRAY));
        }
    }

    private static boolean isTeammateIdleAndFree(CompanionAgent mate, int nowTick) {
        LivingEntity actor = mate.asEntity();
        UUID id = actor.getUUID();
        if (nowTick < PLAYER_ORDER_UNTIL_TICK.getOrDefault(id, 0)) {
            return false;
        }
        if (actor.hurtTime > 0 || actor.getHealth() < actor.getMaxHealth() * 0.55F) {
            return false;
        }
        if (mate instanceof AiPlayerEntity ap) {
            CultivationData data = CultivationCapability.get((Player) ap).orElse(null);
            if (data != null && (data.isMeditating() || data.isInTribulation()
                    || BreakthroughAnimationHandler.pending(data) || data.isSoulState())) {
                return false;
            }
        }
        AiActionCommand cmd = mate.action();
        if (cmd == null) {
            return true;
        }
        return switch (cmd.type()) {
            case FOLLOW_PLAYER, REST_IDLE, CHAT_ONLY -> true;
            default -> false;
        };
    }

    /**
     * Parses a human/LLM sub-order and applies it directly to a target companion.
     * Instant toggles (stance / zhenyuan / sediment / study / sect_shop / buy_book) apply
     * immediately without interrupting an active meditation or task.
     */
    public static String applyOrderToCompanion(
            CompanionAgent target,
            String rawOrder,
            String commanderName,
            ServerLevel level,
            ServerPlayer owner,
            boolean explicitFromPlayer) {
        if (target == null || rawOrder == null || rawOrder.isBlank()) {
            return "";
        }
        LivingEntity actor = target.asEntity();
        if (!actor.isAlive()) {
            return "";
        }
        // Never interrupt an ongoing Heavenly Tribulation!
        if (target instanceof AiPlayerEntity ap) {
            CultivationData d = CultivationCapability.get((Player) ap).orElse(null);
            if (d != null && d.isInTribulation()) {
                return "正在渡劫中（不可打断）";
            }
        }

        if (explicitFromPlayer) {
            markPlayerOrder(target);
        }

        String clean = rawOrder.strip();
        if (clean.startsWith("xx:")) {
            clean = clean.substring(3).strip();
        }
        String low = clean.toLowerCase(Locale.ROOT);

        // 1. Instant non-interrupting toggles & quick services
        if (low.startsWith("stance") || low.contains("姿态") || low.equals("保守") || low.equals("均衡") || low.equals("主动")) {
            String arg = extractSubArg(clean, "stance");
            String slotKey = XiaoxiangCombatTactics.resolveSlotKey(target);
            XiaoxiangCombatTactics.CombatStance st = (arg.isEmpty() || "cycle".equalsIgnoreCase(arg))
                    ? XiaoxiangCombatTactics.cycleStanceForSlot(slotKey)
                    : XiaoxiangCombatTactics.setStanceForSlot(slotKey, XiaoxiangCombatTactics.CombatStance.parse(arg));
            ack(target, commanderName, "切换为「" + st.labelZh() + "」姿态");
            return "姿态:" + st.labelZh();
        }
        if (low.startsWith("zhenyuan") || low.startsWith("build") || low.contains("流派") || low.contains("加点")) {
            String arg = extractSubArg(clean, "zhenyuan");
            String slotKey = XiaoxiangZhenyuanService.resolveSlotKey(target);
            if (arg.isEmpty() || "now".equalsIgnoreCase(arg) || "alloc".equalsIgnoreCase(arg)) {
                if (target instanceof AiPlayerEntity ap) {
                    XiaoxiangZhenyuanService.autoAllocateZhenyuan(ap, owner, true);
                }
                ack(target, commanderName, "分配待分配真元");
                return "真元加点";
            }
            XiaoxiangZhenyuanService.BuildStyle st = "cycle".equalsIgnoreCase(arg)
                    ? XiaoxiangZhenyuanService.cycleStyleForSlot(slotKey)
                    : XiaoxiangZhenyuanService.setStyleForSlot(slotKey, XiaoxiangZhenyuanService.BuildStyle.parse(arg));
            if (target instanceof AiPlayerEntity ap && st != XiaoxiangZhenyuanService.BuildStyle.MANUAL) {
                XiaoxiangZhenyuanService.autoAllocateZhenyuan(ap, owner, false);
            }
            ack(target, commanderName, "真元流派改为「" + st.labelZh() + "」");
            return "流派:" + st.labelZh();
        }
        if (low.startsWith("sediment") || low.contains("沉淀")) {
            if (target instanceof AiPlayerEntity ap) {
                String arg = extractSubArg(clean, "sediment").toLowerCase(Locale.ROOT);
                String slotKey = XiaoxiangZhenyuanService.resolveSlotKey(ap);
                if ("off".equals(arg) || low.contains("关") || low.contains("停")) {
                    if (XiaoxiangZhenyuanService.isAutoSedimentForSlot(slotKey)) {
                        XiaoxiangZhenyuanService.toggleAutoSedimentForSlot(ap, slotKey);
                    }
                    ack(target, commanderName, "关闭自动境界沉淀");
                    return "自动沉淀:关";
                } else if ("on".equals(arg) || low.contains("开")) {
                    if (!XiaoxiangZhenyuanService.isAutoSedimentForSlot(slotKey)) {
                        XiaoxiangZhenyuanService.toggleAutoSedimentForSlot(ap, slotKey);
                    }
                    XiaoxiangZhenyuanService.autoAllocateZhenyuan(ap, owner, false);
                    ack(target, commanderName, "开启自动境界沉淀");
                    return "自动沉淀:开";
                } else {
                    XiaoxiangZhenyuanService.sedimentAndAllocateNow(ap, owner);
                    ack(target, commanderName, "立即沉淀真元并加点");
                    return "境界沉淀";
                }
            }
            return "";
        }
        if (low.equals("study") || low.equals("learn") || low.contains("参悟")) {
            if (target instanceof AiPlayerEntity ap) {
                CompanionStudyService.studyInventory(ap, owner, true);
                return "参悟背包秘籍";
            }
            return "";
        }
        if (low.equals("sect_shop") || low.equals("sectshop") || low.contains("宗门淘书") || low.contains("宗门换功法")) {
            if (target instanceof AiPlayerEntity ap) {
                XiaoxiangGrowthService.tryExchangeSectBooks(ap, level, owner, true);
                return "宗门宝库淘书";
            }
            return "";
        }
        if (low.equals("buy_book") || low.equals("buybook") || low.contains("买功法") || low.contains("买法术")) {
            if (target instanceof AiPlayerEntity ap) {
                XiaoxiangGrowthService.tryAutoBuyNearbyBooks(ap, level, owner, true);
                return "向附近修士淘书";
            }
            return "";
        }
        if (low.equals("equip") || low.equals("auto_equip") || low.contains("穿装")) {
            CompanionStudyService.autoEquipBestGear(target);
            ack(target, commanderName, "整理并换上最优装备");
            return "自动穿装";
        }

        // 2. Core AiActionCommand orders
        if (low.equals("follow") || low.equals("跟随") || low.equals("过来") || low.equals("集合")) {
            target.assign(AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER));
            ack(target, commanderName, "立刻跟随道友");
            return "跟随";
        }
        if (low.equals("defend") || low.equals("guard") || low.equals("护卫") || low.equals("保护") || low.equals("贴身护卫")) {
            target.assign(AiActionCommand.of(AiActionCommand.ActionType.DEFEND_PLAYER));
            ack(target, commanderName, "进入贴身护卫状态");
            return "贴身护卫";
        }
        if (low.equals("rest") || low.equals("idle") || low.equals("待命") || low.equals("休息")) {
            target.assign(AiActionCommand.of(AiActionCommand.ActionType.REST_IDLE));
            ack(target, commanderName, "原地待命");
            return "原地待命";
        }
        if (low.equals("explore") || low.equals("wander") || low.equals("探索")) {
            target.assign(AiActionCommand.of(AiActionCommand.ActionType.WANDER_EXPLORE));
            ack(target, commanderName, "外出自由探索");
            return "探索";
        }
        if (low.equals("organize") || low.equals("chest") || low.contains("整理箱子")) {
            target.assign(AiActionCommand.of(AiActionCommand.ActionType.ORGANIZE_CHEST));
            ack(target, commanderName, "整理附近箱子");
            return "整理箱子";
        }
        if (low.startsWith("mine:") || low.startsWith("挖:")) {
            String block = clean.substring(clean.indexOf(':') + 1).strip();
            target.assign(AiActionCommand.target(AiActionCommand.ActionType.MINE_BLOCK, block));
            ack(target, commanderName, "采集 " + block);
            return "采集:" + block;
        }
        if (low.startsWith("attack:")) {
            String mob = clean.substring(clean.indexOf(':') + 1).strip();
            target.assign(AiActionCommand.target(AiActionCommand.ActionType.ATTACK_HOSTILE, mob));
            ack(target, commanderName, "讨伐 " + mob);
            return "讨伐:" + mob;
        }

        // 3. Map Chinese shorthands -> xx:* cultivation commands
        String xxTarget = normalizeToXxTarget(clean, low);
        target.assign(AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, xxTarget));
        String label = describeXxTarget(xxTarget);
        ack(target, commanderName, label);
        return label;
    }

    private static String normalizeToXxTarget(String clean, String low) {
        if (low.equals("打坐") || low.equals("修炼") || low.equals("坐蒲团")) return "xx:meditate";
        if (low.equals("停止打坐") || low.equals("起身") || low.equals("收功")) return "xx:meditate:stop";
        if (low.equals("突破") || low.equals("渡劫") || low.equals("破境")) return "xx:breakthrough";
        if (low.equals("炼丹") || low.equals("守炉炼丹")) return "xx:refine";
        if (low.equals("取丹")) return "xx:refine:collect";
        if (low.equals("炼器")) return "xx:forge";
        if (low.equals("灵田") || low.equals("收灵草") || low.equals("打理灵田")) return "xx:farm";
        if (low.equals("宗门任务") || low.equals("任务板")) return "xx:sect_task";
        if (low.equals("同步宗门") || low.equals("加入宗门")) return "xx:sect";
        if (low.equals("画符")) return "xx:talisman";
        if (low.equals("服丹") || low.equals("吃丹")) return "xx:pill";
        if (low.equals("御剑") || low.equals("御剑飞行")) return "xx:fly";
        if (low.equals("落地") || low.equals("收剑")) return "xx:fly:stop";
        if (low.equals("本命剑")) return "xx:sword";
        if (low.equals("卖杂物")) return "xx:sell";
        if (low.equals("交易") || low.equals("看摊位")) return "xx:trade";
        if (low.equals("开阵")) return "xx:formation:on";
        if (low.equals("关阵")) return "xx:formation:off";
        if (low.equals("探宝") || low.equals("摸箱") || low.equals("摸箱子") || low.equals("找宝箱")) return "xx:loot";
        if (low.equals("归仓") || low.equals("存箱子") || low.equals("存箱")) return "xx:stash";
        if (low.startsWith("刷") && clean.length() > 1) return "xx:hunt:" + clean.substring(1).strip();
        return "xx:" + clean;
    }

    private static String describeXxTarget(String xxTarget) {
        String low = xxTarget.toLowerCase(Locale.ROOT);
        if (low.equals("xx:meditate")) return "蒲团打坐修炼";
        if (low.equals("xx:meditate:stop")) return "起身收功";
        if (low.equals("xx:breakthrough")) return "渡劫突破";
        if (low.startsWith("xx:refine")) return "守炉炼丹";
        if (low.startsWith("xx:forge")) return "守炉炼器";
        if (low.startsWith("xx:farm")) return "打理灵田灵草";
        if (low.startsWith("xx:sect_task")) return "宗门任务板接交";
        if (low.startsWith("xx:talisman")) return "画符台绘符";
        if (low.startsWith("xx:pill")) return "服丹回灵";
        if (low.startsWith("xx:fly:stop")) return "收剑降落";
        if (low.startsWith("xx:fly")) return "御剑飞行";
        if (low.startsWith("xx:hunt:")) return "狩猎刷料(" + xxTarget.substring(8) + ")";
        if (low.startsWith("xx:trade")) return "修士交易";
        if (low.startsWith("xx:sell")) return "出售杂物换灵石";
        if (low.startsWith("xx:formation")) return "操作阵盘";
        if (low.startsWith("xx:loot")) return "探宝摸奖励箱";
        if (low.startsWith("xx:stash")) return "归仓存进据点箱子";
        return xxTarget;
    }

    private static void ack(CompanionAgent target, String commanderName, String label) {
        if (commanderName != null && !commanderName.isBlank()) {
            target.showSpeechBubble("收到「" + commanderName + "」指挥！" + label + "～", 120);
        }
    }

    private static String extractSubArg(String clean, String prefix) {
        int colon = clean.indexOf(':');
        if (colon >= 0 && colon < clean.length() - 1) {
            return clean.substring(colon + 1).strip();
        }
        String low = clean.toLowerCase(Locale.ROOT);
        if (low.equals(prefix)) {
            return "";
        }
        return clean;
    }

    private static boolean isSelfSpec(String spec, String callerName) {
        String s = spec.toLowerCase(Locale.ROOT);
        return s.equals("self") || s.equals("me") || s.equals("自己") || s.equals("我")
                || (callerName != null && !callerName.isBlank() && callerName.equalsIgnoreCase(spec));
    }

    private static boolean isAllSpec(String spec) {
        String s = spec.toLowerCase(Locale.ROOT);
        return s.equals("all") || s.equals("everyone") || s.equals("全队") || s.equals("大家")
                || s.equals("所有人") || s.equals("全体");
    }

    private static boolean isOthersSpec(String spec) {
        String s = spec.toLowerCase(Locale.ROOT);
        return s.equals("others") || s.equals("team") || s.equals("mates") || s.equals("队友")
                || s.equals("其他") || s.equals("其余") || s.equals("剩下") || s.equals("剩下的");
    }

    private static boolean matchesTargetName(CompanionAgent mate, String spec) {
        if (spec == null || spec.isBlank()) {
            return false;
        }
        String low = spec.toLowerCase(Locale.ROOT);
        String name = mate.asEntity().getName().getString().toLowerCase(Locale.ROOT);
        if (name.equals(low) || name.contains(low) || low.contains(name)) {
            return true;
        }
        String slot = mate.apiSlotId();
        return slot != null && slot.equalsIgnoreCase(spec);
    }

    private static String describeActivityState(CompanionAgent mate, boolean zh) {
        if (mate instanceof AiPlayerEntity ap) {
            CultivationData d = CultivationCapability.get((Player) ap).orElse(null);
            if (d != null) {
                if (d.isInTribulation()) return zh ? "忙碌:渡劫中" : "busy:tribulation";
                if (d.isMeditating()) return zh ? "忙碌:打坐中" : "busy:meditating";
            }
        }
        AiActionCommand cmd = mate.action();
        if (cmd == null) {
            return zh ? "空闲" : "idle";
        }
        return switch (cmd.type()) {
            case FOLLOW_PLAYER -> zh ? "跟随[空闲]" : "follow[idle]";
            case REST_IDLE, CHAT_ONLY -> zh ? "待命[空闲]" : "rest[idle]";
            case DEFEND_PLAYER -> zh ? "忙碌:护卫中" : "busy:guarding";
            case ATTACK_HOSTILE -> zh ? "忙碌:战斗中" : "busy:combat";
            case MINE_BLOCK -> zh ? "忙碌:采集中" : "busy:mining";
            case ORGANIZE_CHEST -> zh ? "忙碌:理箱子" : "busy:chests";
            case INTERACT_BLOCK -> {
                String t = cmd.target() == null ? "" : cmd.target();
                yield zh ? ("忙碌:" + describeXxTarget(t)) : ("busy:" + t);
            }
            default -> cmd.type().name().toLowerCase(Locale.ROOT);
        };
    }

    private static boolean hasNearbySectTaskBoard(ServerLevel level, BlockPos origin, int radius) {
        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-radius, -6, -radius),
                origin.offset(radius, 6, radius))) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            BlockEntity be = level.getBlockEntity(pos);
            if (be instanceof SectTaskBoardBlockEntity) {
                return true;
            }
        }
        return false;
    }

    private static ServerPlayer resolveHumanOwner(MinecraftServer server, UUID ownerId) {
        if (server == null || ownerId == null) {
            return null;
        }
        ServerPlayer sp = server.getPlayerList().getPlayer(ownerId);
        return (sp != null && !(sp instanceof AiPlayerEntity)) ? sp : null;
    }
}
