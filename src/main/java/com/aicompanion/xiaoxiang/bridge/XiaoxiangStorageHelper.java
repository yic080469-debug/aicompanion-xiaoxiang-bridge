package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.xiaoxiang.cultivation.block.TalismanTableBlockEntity;
import com.xiaoxiang.cultivation.block.alchemy.AlchemyCoreBlockEntity;
import com.xiaoxiang.cultivation.block.formation.FormationCorePlateBlockEntity;
import com.xiaoxiang.cultivation.block.refining.RefiningCoreBlockEntity;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.item.SpiritStoneItem;
import com.xiaoxiang.cultivation.item.StorageBagItem;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongUnaryOperator;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

/**
 * Shared item-source abstraction across:
 * 1) Companion's main inventory
 * 2) Companion's equipped Xiaoxiang Storage Bag (persisted back to NBT on flush)
 * 3) Nearby chests, double chests, barrels, Iron Chests, and modded IItemHandler containers.
 */
public final class XiaoxiangStorageHelper {
    private XiaoxiangStorageHelper() {
    }

    public static final class InventoryPool {
        private final CompanionAgent companion;
        private final List<ItemSource> sources;
        private final StorageBagSource equippedBagSource;

        private InventoryPool(CompanionAgent companion, List<ItemSource> sources, StorageBagSource equippedBagSource) {
            this.companion = companion;
            this.sources = sources;
            this.equippedBagSource = equippedBagSource;
        }

        public List<ItemSource> sources() {
            return sources;
        }

        public int nearbyChestCount() {
            int n = 0;
            for (ItemSource s : sources) {
                if (s.isWorldChest()) {
                    n++;
                }
            }
            return n;
        }

        public boolean hasStorageBag() {
            return equippedBagSource != null;
        }

        public ItemSource storageBagSource() {
            return equippedBagSource;
        }

        public int countFreeStorageBagSlots() {
            if (equippedBagSource == null) {
                return 0;
            }
            int free = 0;
            int slots = equippedBagSource.slotCount();
            for (int i = 0; i < slots; i++) {
                if (equippedBagSource.peekSlot(i).isEmpty()) {
                    free++;
                }
            }
            return free;
        }

        public List<ItemSource> worldChestSources() {
            List<ItemSource> chests = new ArrayList<>();
            for (ItemSource s : sources) {
                if (s.isWorldChest()) {
                    chests.add(s);
                }
            }
            return chests;
        }

        public static boolean sourceContainsItem(ItemSource src, ItemStack probe) {
            if (src == null || probe == null || probe.isEmpty()) {
                return false;
            }
            int slots = src.slotCount();
            for (int i = 0; i < slots; i++) {
                ItemStack cur = src.peekSlot(i);
                if (!cur.isEmpty() && cur.is(probe.getItem())) {
                    return true;
                }
            }
            return false;
        }

        public int countMatching(Predicate<ItemStack> predicate) {
            int total = 0;
            for (ItemSource src : sources) {
                int slots = src.slotCount();
                for (int i = 0; i < slots; i++) {
                    ItemStack st = src.peekSlot(i);
                    if (!st.isEmpty() && predicate.test(st)) {
                        total += st.getCount();
                    }
                }
            }
            return total;
        }

        public List<ItemStack> extractMatching(Predicate<ItemStack> predicate, int maxCount) {
            List<ItemStack> out = new ArrayList<>();
            int need = maxCount;
            for (ItemSource src : sources) {
                if (need <= 0) {
                    break;
                }
                List<ItemStack> got = src.extractMatching(predicate, need);
                for (ItemStack s : got) {
                    if (!s.isEmpty()) {
                        out.add(s);
                        need -= s.getCount();
                    }
                }
            }
            return out;
        }

        /**
         * Pulls spirit stones from companion bag, equipped storage bag, and nearby chests into companion's
         * main inventory so native Xiaoxiang trade/stall payment APIs (which read player inventory) can pay cleanly.
         */
        public int stageSpiritStonesIntoMainBag(int minStoneItems) {
            Container main = companion.storageInventory();
            int mainSize = Math.min(companion.mainInventorySize(), main.getContainerSize());
            int existing = 0;
            for (int i = 0; i < mainSize; i++) {
                ItemStack s = main.getItem(i);
                if (!s.isEmpty() && s.getItem() instanceof SpiritStoneItem) {
                    existing += s.getCount();
                }
            }
            if (existing >= minStoneItems) {
                return existing;
            }
            int need = minStoneItems - existing;
            for (ItemSource src : sources) {
                if (src.isMainInventory() || need <= 0) {
                    continue;
                }
                List<ItemStack> pulled = src.extractMatching(s -> s.getItem() instanceof SpiritStoneItem, need);
                for (ItemStack s : pulled) {
                    existing += s.getCount();
                    need -= s.getCount();
                    companion.addOrDropItem(s);
                }
            }
            flush();
            return existing;
        }

        /**
         * Feeds spirit stones into any Qi consumer (AlchemyCore, RefiningCore, FormationCorePlate) until targetQi.
         */
        public long supplySpiritStones(long currentQi, long maxQi, long targetQi, LongUnaryOperator addQiFn) {
            long cur = currentQi;
            long totalAdded = 0L;
            for (ItemSource src : sources) {
                if (cur >= targetQi || cur >= maxQi) {
                    break;
                }
                long added = src.supplySpiritStones(cur, maxQi, targetQi, addQiFn);
                cur += added;
                totalAdded += added;
            }
            if (totalAdded > 0L) {
                flush();
            }
            return totalAdded;
        }

        /**
         * Inserts an item into companion's main bag first, then storage bag, then nearby chests, finally dropping.
         */
        public int storePreferBagThenChests(ItemStack stack) {
            if (stack == null || stack.isEmpty()) {
                return 0;
            }
            int freeMain = countFreeMainSlots(companion);
            ItemStack rem = stack.copy();
            int storedInChest = 0;
            if (freeMain >= 2) {
                companion.addOrDropItem(rem);
                return 0;
            }
            if (equippedBagSource != null) {
                rem = equippedBagSource.insertItem(rem);
            }
            for (ItemSource src : sources) {
                if (rem.isEmpty()) {
                    break;
                }
                if (src.isWorldChest()) {
                    int before = rem.getCount();
                    rem = src.insertItem(rem);
                    storedInChest += (before - rem.getCount());
                }
            }
            if (!rem.isEmpty()) {
                companion.addOrDropItem(rem);
            }
            flush();
            return storedInChest;
        }

        public void flush() {
            if (equippedBagSource != null) {
                equippedBagSource.saveBack();
            }
            companion.storageInventory().setChanged();
        }
    }

    public static InventoryPool openPool(
            CompanionAgent companion, ServerLevel level, BlockPos chestOrigin, int chestRadius) {
        List<ItemSource> sources = new ArrayList<>();
        // 1. Companion main inventory
        sources.add(new MainInventorySource(companion));

        // 2. Equipped Xiaoxiang Storage Bag (if any)
        StorageBagSource bagSource = null;
        if (companion instanceof AiPlayerEntity aiPlayer) {
            ItemStack bagStack = CultivationCapability.get((Player) aiPlayer)
                    .map(data -> data.getEquippedStorageBag())
                    .orElse(ItemStack.EMPTY);
            if (!bagStack.isEmpty() && bagStack.getItem() instanceof StorageBagItem bagItem) {
                SimpleContainer loaded = StorageBagItem.loadContainer(bagStack, bagItem.tier());
                if (loaded != null && loaded.getContainerSize() > 0) {
                    bagSource = new StorageBagSource(aiPlayer, bagStack, loaded);
                    sources.add(bagSource);
                }
            }
        }

        // 3. Nearby chests/barrels/storage blocks
        if (level != null && chestOrigin != null && chestRadius > 0) {
            sources.addAll(findNearbyChestSources(level, chestOrigin, chestRadius));
        }
        return new InventoryPool(companion, sources, bagSource);
    }

    public static int countFreeMainSlots(CompanionAgent companion) {
        Container inv = companion.storageInventory();
        int size = Math.min(companion.mainInventorySize(), inv.getContainerSize());
        int free = 0;
        for (int i = 0; i < size; i++) {
            if (inv.getItem(i).isEmpty()) {
                free++;
            }
        }
        return free;
    }

    public static List<ItemSource> findNearbyChestSources(ServerLevel level, BlockPos origin, int radius) {
        List<ItemSource> result = new ArrayList<>();
        Set<BlockPos> seenPositions = new HashSet<>();
        Set<Object> seenBacking = new HashSet<>();
        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-radius, -3, -radius),
                origin.offset(radius, 3, radius))) {
            BlockPos imm = pos.immutable();
            if (imm.equals(origin) || !seenPositions.add(imm) || !level.isLoaded(imm)) {
                continue;
            }
            BlockEntity be = level.getBlockEntity(imm);
            if (be == null
                    || be instanceof AlchemyCoreBlockEntity
                    || be instanceof RefiningCoreBlockEntity
                    || be instanceof FormationCorePlateBlockEntity
                    || be instanceof TalismanTableBlockEntity
                    || be instanceof AbstractFurnaceBlockEntity
                    || be instanceof BrewingStandBlockEntity
                    || be instanceof HopperBlockEntity
                    || be instanceof BeaconBlockEntity
                    || XiaoxiangLootAndStashService.isWildRewardChestBlockEntity(be)) {
                continue;
            }
            BlockState state = level.getBlockState(imm);
            Block block = state.getBlock();
            if (block instanceof ChestBlock chestBlock) {
                if (state.hasProperty(ChestBlock.TYPE) && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
                    seenPositions.add(imm.relative(ChestBlock.getConnectedDirection(state)).immutable());
                }
                Container combined = ChestBlock.getContainer(chestBlock, state, level, imm, true);
                if (combined != null && combined.getContainerSize() >= 9) {
                    result.add(new ContainerSource(combined, true));
                    continue;
                }
            }
            if (be instanceof Container c && c.getContainerSize() >= 9 && seenBacking.add(c)) {
                result.add(new ContainerSource(c, true));
                continue;
            }
            IItemHandler handler = be.getCapability(ForgeCapabilities.ITEM_HANDLER, null).resolve().orElse(null);
            if (handler != null && handler.getSlots() >= 9 && seenBacking.add(handler)) {
                result.add(new ItemHandlerSource(handler, be));
            }
        }
        return result;
    }

    public interface ItemSource {
        int slotCount();

        ItemStack peekSlot(int slot);

        List<ItemStack> extractMatching(Predicate<ItemStack> matcher, int maxCount);

        long supplySpiritStones(long currentQi, long maxQi, long targetQi, LongUnaryOperator addQiFn);

        ItemStack insertItem(ItemStack stack);

        default boolean isMainInventory() {
            return false;
        }

        default boolean isWorldChest() {
            return false;
        }
    }

    private static final class MainInventorySource implements ItemSource {
        private final CompanionAgent companion;

        private MainInventorySource(CompanionAgent companion) {
            this.companion = companion;
        }

        @Override
        public boolean isMainInventory() {
            return true;
        }

        @Override
        public int slotCount() {
            return Math.min(companion.mainInventorySize(), companion.storageInventory().getContainerSize());
        }

        @Override
        public ItemStack peekSlot(int slot) {
            return companion.storageInventory().getItem(slot);
        }

        @Override
        public List<ItemStack> extractMatching(Predicate<ItemStack> matcher, int maxCount) {
            Container inv = companion.storageInventory();
            int size = slotCount();
            List<ItemStack> out = new ArrayList<>();
            int need = maxCount;
            boolean changed = false;
            for (int i = 0; i < size && need > 0; i++) {
                ItemStack s = inv.getItem(i);
                if (s.isEmpty() || !matcher.test(s)) {
                    continue;
                }
                int take = Math.min(s.getCount(), need);
                ItemStack split = s.split(take);
                if (s.isEmpty()) {
                    inv.setItem(i, ItemStack.EMPTY);
                }
                out.add(split);
                need -= take;
                changed = true;
            }
            if (changed) {
                inv.setChanged();
            }
            return out;
        }

        @Override
        public long supplySpiritStones(long currentQi, long maxQi, long targetQi, LongUnaryOperator addQiFn) {
            Container inv = companion.storageInventory();
            int size = slotCount();
            long cur = currentQi;
            long added = 0L;
            boolean changed = false;
            for (int i = 0; i < size && cur < targetQi && cur < maxQi; i++) {
                ItemStack s = inv.getItem(i);
                if (s.isEmpty() || !(s.getItem() instanceof SpiritStoneItem stone)) {
                    continue;
                }
                while (!s.isEmpty() && cur < targetQi && cur < maxQi) {
                    long g = addQiFn.applyAsLong(stone.qiAmount());
                    if (g <= 0L) {
                        break;
                    }
                    s.shrink(1);
                    cur += g;
                    added += g;
                    changed = true;
                }
                if (s.isEmpty()) {
                    inv.setItem(i, ItemStack.EMPTY);
                }
            }
            if (changed) {
                inv.setChanged();
            }
            return added;
        }

        @Override
        public ItemStack insertItem(ItemStack stack) {
            companion.addOrDropItem(stack);
            return ItemStack.EMPTY;
        }
    }

    private static final class StorageBagSource implements ItemSource {
        private final AiPlayerEntity owner;
        private final ItemStack bagStack;
        private final SimpleContainer container;
        private boolean dirty;

        private StorageBagSource(AiPlayerEntity owner, ItemStack bagStack, SimpleContainer container) {
            this.owner = owner;
            this.bagStack = bagStack;
            this.container = container;
        }

        @Override
        public int slotCount() {
            return container.getContainerSize();
        }

        @Override
        public ItemStack peekSlot(int slot) {
            return container.getItem(slot);
        }

        @Override
        public List<ItemStack> extractMatching(Predicate<ItemStack> matcher, int maxCount) {
            List<ItemStack> out = new ArrayList<>();
            int need = maxCount;
            for (int i = 0; i < container.getContainerSize() && need > 0; i++) {
                ItemStack s = container.getItem(i);
                if (s.isEmpty() || !matcher.test(s)) {
                    continue;
                }
                int take = Math.min(s.getCount(), need);
                ItemStack split = s.split(take);
                if (s.isEmpty()) {
                    container.setItem(i, ItemStack.EMPTY);
                }
                out.add(split);
                need -= take;
                dirty = true;
            }
            return out;
        }

        @Override
        public long supplySpiritStones(long currentQi, long maxQi, long targetQi, LongUnaryOperator addQiFn) {
            long cur = currentQi;
            long added = 0L;
            for (int i = 0; i < container.getContainerSize() && cur < targetQi && cur < maxQi; i++) {
                ItemStack s = container.getItem(i);
                if (s.isEmpty() || !(s.getItem() instanceof SpiritStoneItem stone)) {
                    continue;
                }
                while (!s.isEmpty() && cur < targetQi && cur < maxQi) {
                    long g = addQiFn.applyAsLong(stone.qiAmount());
                    if (g <= 0L) {
                        break;
                    }
                    s.shrink(1);
                    cur += g;
                    added += g;
                    dirty = true;
                }
                if (s.isEmpty()) {
                    container.setItem(i, ItemStack.EMPTY);
                }
            }
            return added;
        }

        @Override
        public ItemStack insertItem(ItemStack stack) {
            if (!StorageBagItem.acceptsIntoBag(bagStack, stack)) {
                return stack;
            }
            ItemStack rem = stack.copy();
            for (int i = 0; i < container.getContainerSize() && !rem.isEmpty(); i++) {
                ItemStack cur = container.getItem(i);
                if (!cur.isEmpty() && ItemStack.isSameItemSameTags(cur, rem) && cur.getCount() < cur.getMaxStackSize()) {
                    int add = Math.min(rem.getCount(), cur.getMaxStackSize() - cur.getCount());
                    cur.grow(add);
                    rem.shrink(add);
                    dirty = true;
                }
            }
            for (int i = 0; i < container.getContainerSize() && !rem.isEmpty(); i++) {
                if (container.getItem(i).isEmpty()) {
                    container.setItem(i, rem.copy());
                    rem.setCount(0);
                    dirty = true;
                    break;
                }
            }
            return rem;
        }

        public void saveBack() {
            if (dirty) {
                StorageBagItem.saveContainer(bagStack, container, (Player) owner);
                dirty = false;
            }
        }
    }

    private static final class ContainerSource implements ItemSource {
        private final Container container;
        private final boolean worldChest;

        private ContainerSource(Container container, boolean worldChest) {
            this.container = container;
            this.worldChest = worldChest;
        }

        @Override
        public boolean isWorldChest() {
            return worldChest;
        }

        @Override
        public int slotCount() {
            return container.getContainerSize();
        }

        @Override
        public ItemStack peekSlot(int slot) {
            return container.getItem(slot);
        }

        @Override
        public List<ItemStack> extractMatching(Predicate<ItemStack> matcher, int maxCount) {
            List<ItemStack> out = new ArrayList<>();
            int need = maxCount;
            boolean changed = false;
            for (int i = 0; i < container.getContainerSize() && need > 0; i++) {
                ItemStack s = container.getItem(i);
                if (s.isEmpty() || !matcher.test(s)) {
                    continue;
                }
                int take = Math.min(s.getCount(), need);
                ItemStack split = s.split(take);
                if (s.isEmpty()) {
                    container.setItem(i, ItemStack.EMPTY);
                }
                out.add(split);
                need -= take;
                changed = true;
            }
            if (changed) {
                container.setChanged();
            }
            return out;
        }

        @Override
        public long supplySpiritStones(long currentQi, long maxQi, long targetQi, LongUnaryOperator addQiFn) {
            long cur = currentQi;
            long added = 0L;
            boolean changed = false;
            for (int i = 0; i < container.getContainerSize() && cur < targetQi && cur < maxQi; i++) {
                ItemStack s = container.getItem(i);
                if (s.isEmpty() || !(s.getItem() instanceof SpiritStoneItem stone)) {
                    continue;
                }
                while (!s.isEmpty() && cur < targetQi && cur < maxQi) {
                    long g = addQiFn.applyAsLong(stone.qiAmount());
                    if (g <= 0L) {
                        break;
                    }
                    s.shrink(1);
                    cur += g;
                    added += g;
                    changed = true;
                }
                if (s.isEmpty()) {
                    container.setItem(i, ItemStack.EMPTY);
                }
            }
            if (changed) {
                container.setChanged();
            }
            return added;
        }

        @Override
        public ItemStack insertItem(ItemStack stack) {
            ItemStack rem = stack.copy();
            boolean changed = false;
            for (int i = 0; i < container.getContainerSize() && !rem.isEmpty(); i++) {
                ItemStack cur = container.getItem(i);
                if (!cur.isEmpty() && ItemStack.isSameItemSameTags(cur, rem) && cur.getCount() < cur.getMaxStackSize()) {
                    int add = Math.min(rem.getCount(), cur.getMaxStackSize() - cur.getCount());
                    cur.grow(add);
                    rem.shrink(add);
                    changed = true;
                }
            }
            for (int i = 0; i < container.getContainerSize() && !rem.isEmpty(); i++) {
                if (container.getItem(i).isEmpty()) {
                    container.setItem(i, rem.copy());
                    rem.setCount(0);
                    changed = true;
                    break;
                }
            }
            if (changed) {
                container.setChanged();
            }
            return rem;
        }
    }

    private static final class ItemHandlerSource implements ItemSource {
        private final IItemHandler handler;
        private final BlockEntity ownerBe;

        private ItemHandlerSource(IItemHandler handler, BlockEntity ownerBe) {
            this.handler = handler;
            this.ownerBe = ownerBe;
        }

        @Override
        public boolean isWorldChest() {
            return true;
        }

        @Override
        public int slotCount() {
            return handler.getSlots();
        }

        @Override
        public ItemStack peekSlot(int slot) {
            return handler.getStackInSlot(slot);
        }

        @Override
        public List<ItemStack> extractMatching(Predicate<ItemStack> matcher, int maxCount) {
            List<ItemStack> out = new ArrayList<>();
            int need = maxCount;
            boolean changed = false;
            for (int i = 0; i < handler.getSlots() && need > 0; i++) {
                ItemStack s = handler.getStackInSlot(i);
                if (s.isEmpty() || !matcher.test(s)) {
                    continue;
                }
                ItemStack extracted = handler.extractItem(i, Math.min(s.getCount(), need), false);
                if (!extracted.isEmpty()) {
                    out.add(extracted);
                    need -= extracted.getCount();
                    changed = true;
                }
            }
            if (changed && ownerBe != null) {
                ownerBe.setChanged();
            }
            return out;
        }

        @Override
        public long supplySpiritStones(long currentQi, long maxQi, long targetQi, LongUnaryOperator addQiFn) {
            long cur = currentQi;
            long added = 0L;
            boolean changed = false;
            for (int i = 0; i < handler.getSlots() && cur < targetQi && cur < maxQi; i++) {
                ItemStack s = handler.getStackInSlot(i);
                if (s.isEmpty() || !(s.getItem() instanceof SpiritStoneItem)) {
                    continue;
                }
                while (cur < targetQi && cur < maxQi) {
                    ItemStack curStack = handler.getStackInSlot(i);
                    if (curStack.isEmpty() || !(curStack.getItem() instanceof SpiritStoneItem stone)) {
                        break;
                    }
                    ItemStack one = handler.extractItem(i, 1, false);
                    if (one.isEmpty()) {
                        break;
                    }
                    long g = addQiFn.applyAsLong(stone.qiAmount());
                    if (g <= 0L) {
                        handler.insertItem(i, one, false);
                        break;
                    }
                    cur += g;
                    added += g;
                    changed = true;
                }
            }
            if (changed && ownerBe != null) {
                ownerBe.setChanged();
            }
            return added;
        }

        @Override
        public ItemStack insertItem(ItemStack stack) {
            ItemStack rem = stack.copy();
            boolean changed = false;
            for (int i = 0; i < handler.getSlots() && !rem.isEmpty(); i++) {
                ItemStack next = handler.insertItem(i, rem, false);
                if (next.getCount() != rem.getCount()) {
                    changed = true;
                }
                rem = next;
            }
            if (changed && ownerBe != null) {
                ownerBe.setChanged();
            }
            return rem;
        }
    }
}
