package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.xiaoxiang.cultivation.block.HerbCropBlock;
import com.xiaoxiang.cultivation.block.SpiritPlantCropBlock;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.sect.SectSavedData;
import com.xiaoxiang.cultivation.event.CapabilityEvents;
import com.xiaoxiang.cultivation.item.SpiritPlantItem;
import com.xiaoxiang.cultivation.worldgen.lingjie.LingjieCropBlock;
import com.xiaoxiang.cultivation.worldgen.mojie.MojieSpiritCrop;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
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
    private static final Map<UUID, FarmState> FARM_STATES = new ConcurrentHashMap<>();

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
            FARM_STATES.remove(companion.asEntity().getUUID());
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
    // 2. Sect Auto-Sync & Status (xx:sect)
    // -------------------------------------------------------------------------
    public static void handleSect(
            CompanionAgent companion,
            String arg,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        ServerPlayer notifyOwner = resolveOwner(companion, owner);
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            companion.showSpeechBubble("加入宗门需要修仙道友形态！", 130);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        String msg = syncCompanionToOwnerSect(aiPlayer, notifyOwner, true);
        aiPlayer.showSpeechBubble(msg, 160);
        if (notifyOwner != null) {
            notifyOwner.sendSystemMessage(Component.literal("[AI宗门] 「" + aiPlayer.getName().getString() + "」" + msg)
                    .withStyle(ChatFormatting.AQUA));
        }
        companion.setTaskStatusText("");
        finish.run();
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
