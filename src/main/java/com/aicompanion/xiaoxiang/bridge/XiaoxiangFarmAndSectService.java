package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.xiaoxiang.cultivation.block.HerbCropBlock;
import com.xiaoxiang.cultivation.block.SectTaskBoardBlock;
import com.xiaoxiang.cultivation.block.SectTaskBoardBlockEntity;
import com.xiaoxiang.cultivation.block.SpiritPlantCropBlock;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.sect.SectSavedData;
import com.xiaoxiang.cultivation.event.CapabilityEvents;
import com.xiaoxiang.cultivation.item.SpiritPlantItem;
import com.xiaoxiang.cultivation.worldgen.lingjie.LingjieCropBlock;
import com.xiaoxiang.cultivation.worldgen.mojie.MojieSpiritCrop;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Handles:
 * 1) {@code xx:farm} / {@code xx:farm:<herb>}: Spirit Plant & Herb garden harvesting, replanting, and planting
 *    (works cleanly even inside protected base zones so companions can tend your home herb garden!).
 * 2) {@code xx:sect} / {@code xx:sect:join}: Syncs AI companions into the human owner's Xiaoxiang Sect
 *    so they share sect identity, sect blueprint knowledge, and sect harmony.
 */
public final class XiaoxiangFarmAndSectService {
    private static final int FARM_RADIUS_XZ = 18;
    private static final int FARM_RADIUS_Y = 5;
    private static final int BOARD_SEARCH_RADIUS_XZ = 24;
    private static final int BOARD_SEARCH_RADIUS_Y = 8;
    private static final int MAX_AUTO_TURN_INS = 5;
    private static final Map<UUID, FarmState> FARM_STATES = new ConcurrentHashMap<>();
    private static final Map<UUID, BlockPos> TASK_BOARD_TARGETS = new ConcurrentHashMap<>();

    private static final class FarmState {
        BlockPos targetCrop;
        int harvestedCount;
        int replantedCount;
        int plantedEmptyCount;
        int idleTicks;
    }

    private XiaoxiangFarmAndSectService() {
    }

    public static void clearState(CompanionAgent companion) {
        if (companion != null) {
            UUID id = companion.asEntity().getUUID();
            FARM_STATES.remove(id);
            TASK_BOARD_TARGETS.remove(id);
        }
    }

    // -------------------------------------------------------------------------
    // 1. Spirit Plant & Herb Garden Farming (xx:farm)
    // -------------------------------------------------------------------------
    public static void handleFarm(
            CompanionAgent companion,
            String arg,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        FarmState st = FARM_STATES.computeIfAbsent(companion.asEntity().getUUID(), ignored -> new FarmState());
        LivingEntity actor = companion.asEntity();
        String filter = arg == null ? "" : arg.strip().toLowerCase(Locale.ROOT);
        boolean plantMode = "plant".equals(filter) || "种".equals(filter) || "种植".equals(filter);
        String cropFilter = plantMode ? "" : filter;

        if (st.targetCrop == null || !isValidFarmTarget(level, st.targetCrop, cropFilter, plantMode)) {
            st.targetCrop = findNextMatureCrop(level, actor.blockPosition(), cropFilter);
            if (st.targetCrop == null) {
                // Also try planting seeds on empty farmland / spirit soil if companion has spirit seeds!
                BlockPos emptySoil = findEmptyPlantableSoil(level, actor.blockPosition(), companion);
                if (emptySoil != null) {
                    st.targetCrop = emptySoil;
                }
            }
            if (st.targetCrop == null) {
                String msg;
                if (st.harvestedCount > 0 || st.plantedEmptyCount > 0) {
                    msg = "灵田打理完成！共采收 " + st.harvestedCount + " 株成熟灵草/作物"
                            + (st.replantedCount > 0 ? "、补种 " + st.replantedCount + " 株" : "")
                            + (st.plantedEmptyCount > 0 ? "、新种 " + st.plantedEmptyCount + " 株" : "") + "！";
                } else {
                    msg = "附近 18 格内暂时没有成熟的灵草/作物，也没有可补种的空灵田。";
                }
                companion.showSpeechBubble(msg, 150);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI灵田] 「" + actor.getName().getString() + "」" + msg)
                            .withStyle((st.harvestedCount > 0 || st.plantedEmptyCount > 0) ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
                }
                clearState(companion);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
            st.idleTicks = 0;
        }

        Vec3 targetCenter = Vec3.atCenterOf(st.targetCrop);
        companion.lookAtPos(targetCenter.x, targetCenter.y, targetCenter.z);
        if (actor.getEyePosition().distanceToSqr(targetCenter) > 16.0) {
            st.idleTicks++;
            if (st.idleTicks > 160) {
                st.targetCrop = null;
                return;
            }
            companion.setTaskStatusText("打理灵田（已收 " + st.harvestedCount + " 株）…");
            if (actionAge % 8 == 0) {
                companion.moveToward(targetCenter.x, st.targetCrop.getY(), targetCenter.z, 1.1);
            }
            return;
        }

        companion.stopMoving();
        BlockState state = level.getBlockState(st.targetCrop);
        if (state.getBlock() instanceof CropBlock crop && crop.isMaxAge(state)) {
            harvestAndReplant(companion, level, st.targetCrop, crop, state, st);
        } else if (state.isAir()) {
            if (tryPlantSeedAt(companion, level, st.targetCrop)) {
                st.plantedEmptyCount++;
            }
        }
        st.targetCrop = null;
        if (st.harvestedCount + st.plantedEmptyCount >= 48) {
            String msg = "灵田打理完成！采收 " + st.harvestedCount + " 株、补种/新种 "
                    + (st.replantedCount + st.plantedEmptyCount) + " 株！";
            companion.showSpeechBubble(msg, 150);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI灵田] 「" + actor.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.GREEN));
            }
            clearState(companion);
            companion.setTaskStatusText("");
            finish.run();
        }
    }

    private static void harvestAndReplant(
            CompanionAgent companion,
            ServerLevel level,
            BlockPos pos,
            CropBlock crop,
            BlockState state,
            FarmState st) {
        LivingEntity actor = companion.asEntity();
        ItemStack seedRef = crop instanceof SpiritPlantCropBlock sp ? sp.seedStack() : crop.getCloneItemStack(level, pos, state);
        companion.swingAgentHand(InteractionHand.MAIN_HAND);
        if (!level.destroyBlock(pos, true, actor)) {
            return;
        }
        st.harvestedCount++;
        // Pick up all harvested herbs & seeds immediately
        XiaoxiangStorageHelper.InventoryPool pool = XiaoxiangStorageHelper.openPool(companion, level, pos, 8);
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, actor.getBoundingBox().inflate(4.5))) {
            if (drop.isAlive() && !drop.getItem().isEmpty()) {
                ItemStack copy = drop.getItem().copy();
                drop.discard();
                pool.storePreferBagThenChests(copy);
            }
        }
        // Replant the exact same crop cleanly if seed/plant is available in bag/storage bag
        if (!seedRef.isEmpty()) {
            Item seedItem = seedRef.getItem();
            List<ItemStack> pulled = pool.extractMatching(s -> s.is(seedItem), 1);
            if (!pulled.isEmpty()) {
                BlockState fresh = crop.getStateForAge(0);
                if (fresh.canSurvive(level, pos)) {
                    level.setBlock(pos, fresh, 3);
                    st.replantedCount++;
                } else {
                    pool.storePreferBagThenChests(pulled.get(0));
                }
            }
        }
        pool.flush();
    }

    private static boolean tryPlantSeedAt(CompanionAgent companion, ServerLevel level, BlockPos pos) {
        BlockState below = level.getBlockState(pos.below());
        XiaoxiangStorageHelper.InventoryPool pool = XiaoxiangStorageHelper.openPool(companion, level, pos, 0);
        for (XiaoxiangStorageHelper.ItemSource src : pool.sources()) {
            int slots = src.slotCount();
            for (int i = 0; i < slots; i++) {
                ItemStack s = src.peekSlot(i);
                if (s.isEmpty()) {
                    continue;
                }
                if (s.getItem() instanceof BlockItem bi && bi.getBlock() instanceof CropBlock crop) {
                    BlockState fresh = crop.getStateForAge(0);
                    if (fresh.canSurvive(level, pos)) {
                        List<ItemStack> one = src.extractMatching(st -> st.is(s.getItem()), 1);
                        if (!one.isEmpty()) {
                            level.setBlock(pos, fresh, 3);
                            companion.swingAgentHand(InteractionHand.MAIN_HAND);
                            pool.flush();
                            return true;
                        }
                    }
                } else if (s.getItem() instanceof SpiritPlantItem && SpiritPlantCropBlock.canPlantMatureItemOn(below)) {
                    // Mature spirit plant items can be planted directly on spirit field soil
                    Block matched = findCropBlockForSpiritPlantItem(s.getItem());
                    if (matched != null) {
                        BlockState fresh = matched instanceof CropBlock cb ? cb.getStateForAge(0) : matched.defaultBlockState();
                        if (fresh.canSurvive(level, pos)) {
                            List<ItemStack> one = src.extractMatching(st -> st.is(s.getItem()), 1);
                            if (!one.isEmpty()) {
                                level.setBlock(pos, fresh, 3);
                                companion.swingAgentHand(InteractionHand.MAIN_HAND);
                                pool.flush();
                                return true;
                            }
                        }
                    }
                }
            }
        }
        pool.flush();
        return false;
    }

    private static Block findCropBlockForSpiritPlantItem(Item item) {
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(item);
        if (id == null) {
            return null;
        }
        Block b = ForgeRegistries.BLOCKS.getValue(id);
        return (b != null && b != Blocks.AIR) ? b : null;
    }

    public static boolean hasNearbyMatureCropMatching(ServerLevel level, BlockPos origin, String query) {
        return findNextMatureCrop(level, origin, query == null ? "" : query.toLowerCase(Locale.ROOT)) != null;
    }

    public static String summarizeNearbySpiritGarden(ServerLevel level, BlockPos origin, boolean zh) {
        int matureSpirit = 0;
        int matureVanilla = 0;
        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-14, -4, -14),
                origin.offset(14, 4, 14))) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            BlockState state = level.getBlockState(pos);
            if (state.getBlock() instanceof CropBlock crop && crop.isMaxAge(state)) {
                if (isCultivationCrop(crop)) {
                    matureSpirit++;
                } else {
                    matureVanilla++;
                }
            }
        }
        if (matureSpirit == 0 && matureVanilla == 0) {
            return "";
        }
        if (zh) {
            return "成熟灵草" + matureSpirit + "株" + (matureVanilla > 0 ? "/作物" + matureVanilla + "株" : "");
        }
        return "matureSpiritHerbs=" + matureSpirit + (matureVanilla > 0 ? ", crops=" + matureVanilla : "");
    }

    private static boolean isCultivationCrop(CropBlock crop) {
        return crop instanceof SpiritPlantCropBlock
                || crop instanceof HerbCropBlock
                || crop instanceof LingjieCropBlock
                || crop instanceof MojieSpiritCrop;
    }

    private static boolean isValidFarmTarget(ServerLevel level, BlockPos pos, String filter, boolean plantMode) {
        if (!level.isLoaded(pos)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof CropBlock crop && crop.isMaxAge(state)) {
            return matchesCropFilter(crop, filter);
        }
        return plantMode && state.isAir() && isFarmableSoil(level.getBlockState(pos.below()));
    }

    private static BlockPos findNextMatureCrop(ServerLevel level, BlockPos origin, String filter) {
        BlockPos bestSpirit = null;
        double bestSpiritDist = Double.MAX_VALUE;
        BlockPos bestOther = null;
        double bestOtherDist = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-FARM_RADIUS_XZ, -FARM_RADIUS_Y, -FARM_RADIUS_XZ),
                origin.offset(FARM_RADIUS_XZ, FARM_RADIUS_Y, FARM_RADIUS_XZ))) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            BlockState state = level.getBlockState(pos);
            if (!(state.getBlock() instanceof CropBlock crop) || !crop.isMaxAge(state)) {
                continue;
            }
            if (!matchesCropFilter(crop, filter)) {
                continue;
            }
            double d = pos.distSqr(origin);
            if (isCultivationCrop(crop)) {
                if (d < bestSpiritDist) {
                    bestSpiritDist = d;
                    bestSpirit = pos.immutable();
                }
            } else if (d < bestOtherDist) {
                bestOtherDist = d;
                bestOther = pos.immutable();
            }
        }
        return bestSpirit != null ? bestSpirit : bestOther;
    }

    private static BlockPos findEmptyPlantableSoil(ServerLevel level, BlockPos origin, CompanionAgent companion) {
        if (!hasAnySeedInBag(companion)) {
            return null;
        }
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-12, -3, -12),
                origin.offset(12, 3, 12))) {
            if (!level.isLoaded(pos) || !level.getBlockState(pos).isAir()) {
                continue;
            }
            if (!isFarmableSoil(level.getBlockState(pos.below()))) {
                continue;
            }
            double d = pos.distSqr(origin);
            if (d < bestDist) {
                bestDist = d;
                best = pos.immutable();
            }
        }
        return best;
    }

    private static boolean isFarmableSoil(BlockState state) {
        if (state.is(Blocks.FARMLAND)) {
            return true;
        }
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(state.getBlock());
        return id != null && "xiaoxiang_cultivation".equals(id.getNamespace())
                && (id.getPath().contains("spirit_field") || id.getPath().contains("farmland") || id.getPath().contains("soil"));
    }

    private static boolean hasAnySeedInBag(CompanionAgent companion) {
        XiaoxiangStorageHelper.InventoryPool pool = XiaoxiangStorageHelper.openPool(companion, null, null, 0);
        return pool.countMatching(s -> (s.getItem() instanceof BlockItem bi && bi.getBlock() instanceof CropBlock)
                || s.getItem() instanceof SpiritPlantItem) > 0;
    }

    private static boolean matchesCropFilter(CropBlock crop, String filter) {
        if (filter == null || filter.isEmpty()) {
            return true;
        }
        String name = crop.getName().getString().toLowerCase(Locale.ROOT);
        ResourceLocation id = ForgeRegistries.BLOCKS.getKey(crop);
        String path = id != null ? id.getPath().toLowerCase(Locale.ROOT) : "";
        return name.contains(filter) || path.contains(filter);
    }

    // -------------------------------------------------------------------------
    // 2. Sect Auto-Sync, Status & Task Board Auto Accept/Turn-In (xx:sect / xx:sect_task)
    // -------------------------------------------------------------------------
    public static void handleSect(
            CompanionAgent companion,
            String arg,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        String sub = arg == null ? "" : arg.strip();
        String low = sub.toLowerCase(Locale.ROOT);
        if (low.startsWith("task") || low.startsWith("board") || low.startsWith("quest")
                || low.equals("list") || low.equals("tasks")) {
            int colon = sub.indexOf(':');
            String taskArg = colon >= 0 ? sub.substring(colon + 1).strip()
                    : (low.equals("list") ? "list" : "");
            handleSectTask(companion, taskArg, actionAge, level, owner, finish);
            return;
        }
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            companion.showSpeechBubble("加入宗门需要修仙道友形态！", 130);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        String msg = syncCompanionToOwnerSect(aiPlayer, notifyOwner, true);
        CultivationData aiData = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (aiData != null && aiData.getSectId() != null && !aiData.getSectId().isBlank()) {
            int contrib = SectSavedData.get(level).memberContribution(aiData.getSectId(), aiPlayer.getUUID());
            msg += "（当前宗门贡献：" + contrib + "）";
        }
        aiPlayer.showSpeechBubble(msg, 160);
        if (notifyOwner != null) {
            notifyOwner.sendSystemMessage(Component.literal("[AI宗门] 「" + aiPlayer.getName().getString() + "」" + msg)
                    .withStyle(ChatFormatting.AQUA));
        }
        companion.setTaskStatusText("");
        finish.run();
    }

    /**
     * Walks to the sect's Task Board, opens a native {@link com.xiaoxiang.cultivation.cultivation.sect.SectTaskBoards}
     * session, turns in all fulfillable tasks (pulling required items from main bag, equipped Storage Bag, and nearby
     * chests), or auto-accepts the best available task and reports missing materials.
     */
    public static void handleSectTask(
            CompanionAgent companion,
            String arg,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            companion.showSpeechBubble("接交宗门任务需要修仙道友形态！", 130);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        CultivationData aiData = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (aiData == null) {
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        // Automatically sync companion into owner's sect first if not in one yet
        if (aiData.getSectId() == null || aiData.getSectId().isBlank()) {
            syncCompanionToOwnerSect(aiPlayer, notifyOwner, false);
        }
        String sectId = aiData.getSectId();
        if (sectId == null || sectId.isBlank()) {
            String msg = "你和我目前都尚未加入宗门，请先加入或创建宗门后再前往任务板接交任务！";
            aiPlayer.showSpeechBubble(msg, 160);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI宗门任务] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            clearState(companion);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        SectSavedData sectData = SectSavedData.get(level);
        UUID id = aiPlayer.getUUID();
        BlockPos boardPos = TASK_BOARD_TARGETS.get(id);
        if (boardPos == null || !isLoadedTaskBoard(level, boardPos)) {
            boardPos = findNearestSectTaskBoard(level, sectData, sectId, aiPlayer.blockPosition());
            if (boardPos == null) {
                List<BlockPos> registered = sectData.taskBoards.positions(level, sectId, true);
                String hint = "";
                if (!registered.isEmpty()) {
                    BlockPos nearest = registered.get(0);
                    double bestD = nearest.distSqr(aiPlayer.blockPosition());
                    for (BlockPos p : registered) {
                        double d = p.distSqr(aiPlayer.blockPosition());
                        if (d < bestD) {
                            bestD = d;
                            nearest = p;
                        }
                    }
                    hint = "（本宗门最近的任务板位于 " + nearest.getX() + "," + nearest.getY() + "," + nearest.getZ() + "，可带我过去！）";
                }
                String msg = "附近 32 格内没找到宗门任务板！" + hint;
                aiPlayer.showSpeechBubble(msg, 160);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI宗门任务] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.YELLOW));
                }
                clearState(companion);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
            TASK_BOARD_TARGETS.put(id, boardPos);
        }

        Vec3 center = Vec3.atCenterOf(boardPos);
        companion.lookAtPos(center.x, center.y, center.z);
        if (aiPlayer.distanceToSqr(center.x, center.y, center.z) > 25.0) {
            if (actionAge > 320) {
                companion.stopMoving();
                String msg = "走不到宗门任务板附近，我先停下来等你～";
                aiPlayer.showSpeechBubble(msg, 130);
                clearState(companion);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
            companion.setTaskStatusText("前往宗门任务板…");
            if (actionAge % 10 == 0) {
                companion.moveToward(center.x, boardPos.getY(), center.z, 1.08);
            }
            return;
        }
        companion.stopMoving();

        String rawArg = arg == null ? "" : arg.strip();
        String normArg = rawArg.toLowerCase(Locale.ROOT);
        boolean listOnly = "list".equals(normArg) || "inspect".equals(normArg) || "查看".equals(normArg);
        String query = listOnly ? "" : normArg;

        try {
            try {
                sectData.taskBoards.open(aiPlayer, boardPos);
            } catch (Throwable ignored) {
                // open() populates the board session before sending the client packet
            }
            String sessionSect = sectData.taskBoards.sessionSect(aiPlayer);
            if (sessionSect == null || sessionSect.isBlank() || !sectData.taskBoards.authorized(aiPlayer, sessionSect)) {
                String msg = "这块宗门任务板目前不可用（可能不属于本宗门，或任务板结构未生效）。";
                aiPlayer.showSpeechBubble(msg, 160);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI宗门任务] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.YELLOW));
                }
                return;
            }

            ListTag tasks = sectData.boardTasksSnapshot(aiPlayer);
            int contribBefore = sectData.memberContribution(sessionSect, aiPlayer.getUUID());
            XiaoxiangStorageHelper.InventoryPool pool =
                    XiaoxiangStorageHelper.openPool(aiPlayer, level, boardPos, 10);

            if (tasks.isEmpty()) {
                String msg = "宗门任务板目前暂无挂单任务（当前宗门贡献：" + contribBefore + "）。";
                aiPlayer.showSpeechBubble(msg, 140);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI宗门任务] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.AQUA));
                }
                return;
            }

            if (listOnly) {
                reportBoardTasks(aiPlayer, notifyOwner, tasks, pool, contribBefore);
                return;
            }

            // Phase 1: Auto-turn-in all tasks whose required items can be fulfilled across main bag + storage bag + nearby chests!
            List<String> completedNotes = new ArrayList<>();
            int completedCount = 0;
            String selfName = aiPlayer.getGameProfile().getName();

            for (int idx = 0; idx < tasks.size() && completedCount < MAX_AUTO_TURN_INS; idx++) {
                if (tasks.get(idx).getId() != Tag.TAG_COMPOUND) {
                    continue;
                }
                CompoundTag t = tasks.getCompound(idx);
                if (t.getBoolean("completed")) {
                    continue;
                }
                String taskId = t.getString("id");
                if (taskId.isBlank()) {
                    continue;
                }
                boolean accepted = t.getBoolean("accepted");
                boolean marketReserved = t.getBoolean("marketReserved");
                if (!accepted && marketReserved) {
                    continue;
                }
                if ("PLAYER_POST".equals(t.getString("source")) && selfName.equals(t.getString("posterName"))) {
                    continue;
                }
                ItemStack reqStack = ItemStack.of(t.getCompound("requiredStack"));
                int reqCount = Math.max(1, t.getInt("requiredCount"));
                if (reqStack.isEmpty()) {
                    continue;
                }
                if (!matchesTaskQuery(t, reqStack, query)) {
                    continue;
                }
                int totalAvail = pool.countMatching(s -> ItemStack.isSameItemSameTags(s, reqStack));
                if (totalAvail < reqCount) {
                    continue;
                }

                // Stage missing portion from Storage Bag / nearby chests into main inventory so native turnInTask can consume it
                List<ItemStack> staged = stageTaskItemsIntoMainBag(aiPlayer, pool, reqStack, reqCount);
                if (countInMainInventory(aiPlayer, reqStack) < reqCount) {
                    rollbackStagedItems(aiPlayer, pool, staged);
                    continue;
                }

                boolean canTurnIn = accepted;
                if (!accepted) {
                    SectSavedData.TaskActionResult accRes = sectData.acceptTask(aiPlayer, null, taskId);
                    canTurnIn = accRes != null && accRes.changed();
                }
                if (!canTurnIn) {
                    rollbackStagedItems(aiPlayer, pool, staged);
                    continue;
                }

                SectSavedData.TaskActionResult turnRes = sectData.turnInTask(aiPlayer, null, taskId);
                if (turnRes != null && turnRes.changed()) {
                    completedCount++;
                    int contribGain = t.getInt("contribution");
                    String itemName = reqStack.getHoverName().getString();
                    completedNotes.add(itemName + "×" + reqCount + (contribGain > 0 ? "(+" + contribGain + "贡献)" : ""));
                    aiPlayer.swingAgentHand(InteractionHand.MAIN_HAND);
                } else {
                    rollbackStagedItems(aiPlayer, pool, staged);
                }
            }
            pool.flush();

            // Refresh board snapshot after turn-ins to see remaining active / available tasks
            ListTag afterTasks = sectData.boardTasksSnapshot(aiPlayer);
            int contribAfter = sectData.memberContribution(sessionSect, aiPlayer.getUUID());
            CapabilityEvents.syncToClient(aiPlayer);

            if (completedCount > 0) {
                aiPlayer.triggerHappy(70);
                int delta = Math.max(0, contribAfter - contribBefore);
                String msg = "宗门任务交付完成 " + completedCount + " 单：" + String.join("、", completedNotes)
                        + "！贡献 +" + delta + "（累计 " + contribAfter + "）";
                aiPlayer.showSpeechBubble(msg, 170);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI宗门任务] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.GOLD));
                }
                return;
            }

            // Phase 2: No task was immediately turn-in-ready -> check active accepted tasks or accept the best new task!
            CompoundTag activeTask = null;
            CompoundTag bestNewTask = null;
            int bestNewScore = Integer.MIN_VALUE;

            for (int idx = 0; idx < afterTasks.size(); idx++) {
                if (afterTasks.get(idx).getId() != Tag.TAG_COMPOUND) {
                    continue;
                }
                CompoundTag t = afterTasks.getCompound(idx);
                if (t.getBoolean("completed")) {
                    continue;
                }
                ItemStack reqStack = ItemStack.of(t.getCompound("requiredStack"));
                if (reqStack.isEmpty() || !matchesTaskQuery(t, reqStack, query)) {
                    continue;
                }
                if (t.getBoolean("accepted")) {
                    if (activeTask == null) {
                        activeTask = t;
                    }
                    continue;
                }
                if (t.getBoolean("marketReserved")) {
                    continue;
                }
                if ("PLAYER_POST".equals(t.getString("source")) && selfName.equals(t.getString("posterName"))) {
                    continue;
                }
                int reqCount = Math.max(1, t.getInt("requiredCount"));
                int have = pool.countMatching(s -> ItemStack.isSameItemSameTags(s, reqStack));
                int score = (have > 0 ? 500 + Math.min(400, have * 400 / reqCount) : 0)
                        + t.getInt("contribution") * 5
                        - reqCount;
                if (score > bestNewScore) {
                    bestNewScore = score;
                    bestNewTask = t;
                }
            }

            if (activeTask != null && query.isEmpty()) {
                ItemStack reqStack = ItemStack.of(activeTask.getCompound("requiredStack"));
                int reqCount = Math.max(1, activeTask.getInt("requiredCount"));
                int have = pool.countMatching(s -> ItemStack.isSameItemSameTags(s, reqStack));
                int miss = Math.max(0, reqCount - have);
                String msg = "当前已接宗门任务还差「" + reqStack.getHoverName().getString() + "」×" + miss
                        + "（背包/储物袋/箱子已有 " + have + "/" + reqCount + "，交任务奖 "
                        + activeTask.getInt("contribution") + " 贡献）！凑齐后喊我再去交！";
                aiPlayer.showSpeechBubble(msg, 170);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI宗门任务] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.AQUA));
                }
                return;
            }

            if (bestNewTask != null) {
                String taskId = bestNewTask.getString("id");
                SectSavedData.TaskActionResult acc = sectData.acceptTask(aiPlayer, null, taskId);
                ItemStack reqStack = ItemStack.of(bestNewTask.getCompound("requiredStack"));
                int reqCount = Math.max(1, bestNewTask.getInt("requiredCount"));
                int have = pool.countMatching(s -> ItemStack.isSameItemSameTags(s, reqStack));
                int miss = Math.max(0, reqCount - have);
                if (acc != null && acc.changed()) {
                    aiPlayer.swingAgentHand(InteractionHand.MAIN_HAND);
                    String msg = "已在任务板接取宗门任务：需「" + reqStack.getHoverName().getString() + "」×" + reqCount
                            + "（已有 " + have + "，还差 " + miss + "；奖 " + bestNewTask.getInt("contribution")
                            + " 贡献），收集好物资后随时喊我去交付！";
                    aiPlayer.showSpeechBubble(msg, 170);
                    if (notifyOwner != null) {
                        notifyOwner.sendSystemMessage(Component.literal("[AI宗门任务] 「" + aiPlayer.getName().getString() + "」" + msg)
                                .withStyle(ChatFormatting.GREEN));
                    }
                } else {
                    String err = acc != null && acc.message() != null ? acc.message().getString() : "暂时无法接取任务";
                    String msg = "接取宗门任务受限：" + err;
                    aiPlayer.showSpeechBubble(msg, 150);
                    if (notifyOwner != null) {
                        notifyOwner.sendSystemMessage(Component.literal("[AI宗门任务] 「" + aiPlayer.getName().getString() + "」" + msg)
                                .withStyle(ChatFormatting.YELLOW));
                    }
                }
                return;
            }

            String msg = query.isEmpty()
                    ? "宗门任务板当前没有可接取或可交付的新任务（累计贡献：" + contribAfter + "）。"
                    : "任务板上未找到与「" + rawArg + "」相关的可接交任务。";
            aiPlayer.showSpeechBubble(msg, 150);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI宗门任务] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
        } finally {
            try {
                sectData.taskBoards.close(aiPlayer);
            } catch (Throwable ignored) {
            }
            clearState(companion);
            companion.setTaskStatusText("");
            finish.run();
        }
    }

    private static void reportBoardTasks(
            AiPlayerEntity aiPlayer,
            ServerPlayer notifyOwner,
            ListTag tasks,
            XiaoxiangStorageHelper.InventoryPool pool,
            int contrib) {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < tasks.size() && lines.size() < 6; i++) {
            if (tasks.get(i).getId() != Tag.TAG_COMPOUND) {
                continue;
            }
            CompoundTag t = tasks.getCompound(i);
            if (t.getBoolean("completed")) {
                continue;
            }
            ItemStack req = ItemStack.of(t.getCompound("requiredStack"));
            if (req.isEmpty()) {
                continue;
            }
            int need = Math.max(1, t.getInt("requiredCount"));
            int have = pool.countMatching(s -> ItemStack.isSameItemSameTags(s, req));
            String tag = t.getBoolean("accepted")
                    ? (have >= need ? "[已接·可交]" : "[已接·缺" + (need - have) + "]")
                    : (have >= need ? "[可接可交]" : "[可接]");
            lines.add(tag + " " + req.getHoverName().getString() + "×" + need
                    + " (有" + have + ", +" + t.getInt("contribution") + "贡献)");
        }
        String summary = lines.isEmpty()
                ? "任务板上暂无未完成悬赏（当前贡献：" + contrib + "）。"
                : "任务板共有 " + lines.size() + " 项可看任务（当前贡献 " + contrib + "），详细已发至聊天栏！";
        aiPlayer.showSpeechBubble(summary, 150);
        if (notifyOwner != null) {
            notifyOwner.sendSystemMessage(Component.literal("=== 宗门任务板（" + aiPlayer.getName().getString()
                    + " · 贡献 " + contrib + "）===").withStyle(ChatFormatting.GOLD));
            for (String line : lines) {
                notifyOwner.sendSystemMessage(Component.literal("  • " + line).withStyle(ChatFormatting.AQUA));
            }
        }
    }

    private static boolean matchesTaskQuery(CompoundTag taskTag, ItemStack reqStack, String normQuery) {
        if (normQuery == null || normQuery.isEmpty()) {
            return true;
        }
        String itemName = reqStack.getHoverName().getString().toLowerCase(Locale.ROOT);
        if (itemName.contains(normQuery)) {
            return true;
        }
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(reqStack.getItem());
        if (key != null && key.toString().toLowerCase(Locale.ROOT).contains(normQuery)) {
            return true;
        }
        return taskTag.getString("id").toLowerCase(Locale.ROOT).contains(normQuery);
    }

    private static int countInMainInventory(AiPlayerEntity aiPlayer, ItemStack required) {
        Inventory inv = aiPlayer.getInventory();
        int total = 0;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && ItemStack.isSameItemSameTags(s, required)) {
                total += s.getCount();
            }
        }
        return total;
    }

    private static List<ItemStack> stageTaskItemsIntoMainBag(
            AiPlayerEntity aiPlayer,
            XiaoxiangStorageHelper.InventoryPool pool,
            ItemStack required,
            int requiredCount) {
        List<ItemStack> staged = new ArrayList<>();
        int existing = countInMainInventory(aiPlayer, required);
        int need = requiredCount - existing;
        if (need <= 0) {
            return staged;
        }
        Inventory inv = aiPlayer.getInventory();
        for (XiaoxiangStorageHelper.ItemSource src : pool.sources()) {
            if (src.isMainInventory() || need <= 0) {
                continue;
            }
            List<ItemStack> pulled = src.extractMatching(s -> ItemStack.isSameItemSameTags(s, required), need);
            for (ItemStack s : pulled) {
                if (s.isEmpty()) {
                    continue;
                }
                int before = s.getCount();
                inv.add(s);
                int added = before - s.getCount();
                if (added > 0) {
                    ItemStack record = required.copy();
                    record.setCount(added);
                    staged.add(record);
                    need -= added;
                }
                if (!s.isEmpty()) {
                    // Main bag full: return uninserted remainder cleanly back to source (never drop on ground!)
                    ItemStack rem = src.insertItem(s);
                    if (!rem.isEmpty()) {
                        aiPlayer.addOrDropItem(rem);
                    }
                    inv.setChanged();
                    return staged;
                }
            }
        }
        inv.setChanged();
        return staged;
    }

    private static void rollbackStagedItems(
            AiPlayerEntity aiPlayer,
            XiaoxiangStorageHelper.InventoryPool pool,
            List<ItemStack> staged) {
        if (staged == null || staged.isEmpty()) {
            return;
        }
        Inventory inv = aiPlayer.getInventory();
        for (ItemStack expected : staged) {
            int rem = expected.getCount();
            for (int i = 0; i < inv.getContainerSize() && rem > 0; i++) {
                ItemStack cur = inv.getItem(i);
                if (!cur.isEmpty() && ItemStack.isSameItemSameTags(cur, expected)) {
                    int take = Math.min(cur.getCount(), rem);
                    ItemStack split = cur.split(take);
                    if (cur.isEmpty()) {
                        inv.setItem(i, ItemStack.EMPTY);
                    }
                    rem -= take;
                    // Push back into Storage Bag or nearby chests first (skip main inventory)
                    ItemStack leftover = split;
                    for (XiaoxiangStorageHelper.ItemSource src : pool.sources()) {
                        if (src.isMainInventory() || leftover.isEmpty()) {
                            continue;
                        }
                        leftover = src.insertItem(leftover);
                    }
                    if (!leftover.isEmpty()) {
                        aiPlayer.addOrDropItem(leftover);
                    }
                }
            }
        }
        inv.setChanged();
        pool.flush();
    }

    private static boolean isLoadedTaskBoard(ServerLevel level, BlockPos pos) {
        return pos != null
                && level.isLoaded(pos)
                && level.getBlockState(pos).getBlock() instanceof SectTaskBoardBlock
                && level.getBlockEntity(pos) instanceof SectTaskBoardBlockEntity;
    }

    private static BlockPos findNearestSectTaskBoard(
            ServerLevel level, SectSavedData sectData, String sectId, BlockPos origin) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        // 1. Registered boards of companion's own sect within 36 blocks
        for (BlockPos pos : sectData.taskBoards.positions(level, sectId, true)) {
            if (!isLoadedTaskBoard(level, pos)) {
                continue;
            }
            double d = pos.distSqr(origin);
            if (d <= 36.0 * 36.0 && d < bestDist) {
                bestDist = d;
                best = pos.immutable();
            }
        }
        if (best != null) {
            return best;
        }
        // 2. Local scan fallback around companion (handles freshly placed boards before validation)
        Set<BlockPos> seenAnchors = new HashSet<>();
        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-BOARD_SEARCH_RADIUS_XZ, -BOARD_SEARCH_RADIUS_Y, -BOARD_SEARCH_RADIUS_XZ),
                origin.offset(BOARD_SEARCH_RADIUS_XZ, BOARD_SEARCH_RADIUS_Y, BOARD_SEARCH_RADIUS_XZ))) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            BlockState state = level.getBlockState(pos);
            if (!(state.getBlock() instanceof SectTaskBoardBlock)) {
                continue;
            }
            BlockPos anchor = SectTaskBoardBlock.anchor(pos, state).immutable();
            if (!seenAnchors.add(anchor) || !isLoadedTaskBoard(level, anchor)) {
                continue;
            }
            double d = anchor.distSqr(origin);
            if (d < bestDist) {
                bestDist = d;
                best = anchor;
            }
        }
        return best;
    }

    /**
     * Passively or explicitly aligns an AI companion into the human owner's Xiaoxiang Sect.
     */
    public static String syncCompanionToOwnerSect(AiPlayerEntity aiPlayer, ServerPlayer owner, boolean verbose) {
        if (aiPlayer == null || owner == null || !(aiPlayer.level() instanceof ServerLevel level)) {
            return "未检测到主人在线，无法同步宗门。";
        }
        CultivationData ownerData = CultivationCapability.get((Player) owner).orElse(null);
        CultivationData aiData = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (ownerData == null || aiData == null) {
            return "修仙数据尚未初始化。";
        }
        String ownerSectId = ownerData.getSectId();
        String ownerSectName = ownerData.getSectName();
        if (ownerSectId == null || ownerSectId.isBlank()) {
            if (!verbose) {
                return "";
            }
            String aiSect = aiData.getSectName();
            return (aiSect != null && !aiSect.isBlank())
                    ? "你目前尚未加入宗门；我当前在「" + aiSect + "」。"
                    : "你当前尚未加入任何宗门；加入或创建宗门后，我会自动随你同入宗门！";
        }
        if (ownerSectId.equals(aiData.getSectId())) {
            return verbose
                    ? "我已与你同属宗门「" + (ownerSectName != null && !ownerSectName.isBlank() ? ownerSectName : ownerSectId)
                            + "」（身份：" + (aiData.getSectRoleId() == null ? "弟子" : aiData.getSectRoleId()) + "），可共享宗门炼器典籍与护宗大阵！"
                    : "";
        }
        try {
            SectSavedData sectData = SectSavedData.get(level);
            sectData.joinPlayer(aiPlayer, ownerSectId);
            sectData.syncPlayerSectDisplay(aiPlayer);
            CapabilityEvents.syncToClient(aiPlayer);
            String label = (ownerSectName != null && !ownerSectName.isBlank()) ? ownerSectName : ownerSectId;
            return "已自动随你加入宗门「" + label + "」！现在我们可以共享宗门炼器典籍与护宗大阵通行权啦！";
        } catch (Throwable ex) {
            return verbose ? "同步加入宗门时遇到限制：" + ex.getMessage() : "";
        }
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
