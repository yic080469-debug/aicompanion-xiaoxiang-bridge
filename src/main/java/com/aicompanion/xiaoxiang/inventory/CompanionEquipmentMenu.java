package com.aicompanion.xiaoxiang.inventory;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.xiaoxiang.bridge.CultivationCompanionGuards;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.HongmengPurpleQi;
import com.xiaoxiang.cultivation.cultivation.technique.Technique;
import com.xiaoxiang.cultivation.event.CapabilityEvents;
import com.xiaoxiang.cultivation.event.NaturalQiSpawner;
import com.xiaoxiang.cultivation.inventory.TreasureItemPredicate;
import com.xiaoxiang.cultivation.util.SectTokenAccessCache;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkHooks;
import org.jetbrains.annotations.NotNull;

/**
 * Full interactive container menu to inspect and swap BOTH:
 * - Vanilla equipment (HEAD, CHEST, LEGS, FEET, MAINHAND, OFFHAND) — slots 0..5
 * - Xiaoxiang Cultivation equipment (4 Treasures, 8 Accessories, Natal Treasure, Storage Bag) — slots 6..19
 * directly with the owner's 36-slot inventory (slots 20..55).
 */
public final class CompanionEquipmentMenu extends AbstractContainerMenu {
    public static final int IMAGE_WIDTH = 256;
    public static final int IMAGE_HEIGHT = 234;

    public static final int VANILLA_SLOT_COUNT = 6;
    public static final int CULTIVATION_SLOT_COUNT = 14; // 0..3 treasure, 4..11 accessory, 12 natal, 13 storage bag
    public static final int TOTAL_EQUIP_SLOTS = VANILLA_SLOT_COUNT + CULTIVATION_SLOT_COUNT; // 20

    public static final EquipmentSlot[] VANILLA_SLOTS = {
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET,
            EquipmentSlot.MAINHAND,
            EquipmentSlot.OFFHAND
    };

    private final LivingEntity targetEntity;
    private final int targetEntityId;
    private final String slotId;
    private final String companionName;
    private final String realmSummary;
    private final String mainTechniqueName;
    private final boolean isCultivator;
    private final ContainerData syncedData;
    private boolean cultivationDirty;

    public static void openFor(ServerPlayer viewer, CompanionAgent companion) {
        if (viewer == null || companion == null) {
            return;
        }
        LivingEntity actor = companion.asEntity();
        String name = actor.getName().getString();
        String slotId = companion.isPlayerAgent() ? safe(companion.apiSlotId()) : "maid:" + companion.persona().id();
        String realm = "离线灵侍";
        String mainTech = "无";
        boolean cultivator = false;
        int unlockedMask = 0;
        int qiTenths = 0;

        if (actor.level() instanceof ServerLevel sl) {
            double qi = NaturalQiSpawner.localReading(sl, actor.blockPosition()).orbsPerSecond();
            qiTenths = (int) Math.min(32000L, Math.round(qi * 10.0));
        }

        if (actor instanceof AiPlayerEntity ap) {
            CultivationCompanionGuards.ensureOriginInitialized(ap);
            CultivationData data = CultivationCapability.get((Player) ap).orElse(null);
            if (data != null) {
                cultivator = true;
                realm = CultivationCompanionGuards.formatRealmSummary(data);
                Technique main = data.getMainTechnique();
                mainTech = main != null ? main.displayName().getString() : "无";
                for (int i = 0; i < CULTIVATION_SLOT_COUNT; i++) {
                    if (data.isEquipmentSlotUnlocked(i) && !HongmengPurpleQi.locked(data, i)) {
                        unlockedMask |= (1 << i);
                    }
                }
            } else {
                realm = "凡人";
            }
        }

        final String finalSlotId = slotId;
        final String finalName = name;
        final String finalRealm = realm;
        final String finalMainTech = mainTech;
        final boolean finalCultivator = cultivator;
        final int finalMask = unlockedMask;
        final int finalQiTenths = qiTenths;

        NetworkHooks.openScreen(
                viewer,
                new SimpleMenuProvider(
                        (id, inv, p) -> new CompanionEquipmentMenu(
                                id, inv, actor, actor.getId(), finalSlotId, finalName, finalRealm, finalMainTech, finalCultivator, finalQiTenths),
                        Component.literal("伙伴装备 · " + name)),
                buf -> {
                    buf.writeVarInt(actor.getId());
                    buf.writeUtf(finalSlotId, 64);
                    buf.writeUtf(finalName, 64);
                    buf.writeUtf(finalRealm, 64);
                    buf.writeUtf(finalMainTech, 64);
                    buf.writeBoolean(finalCultivator);
                    buf.writeVarInt(finalMask);
                    buf.writeVarInt(finalQiTenths);
                });
    }

    public static CompanionEquipmentMenu fromNetwork(int id, Inventory playerInventory, FriendlyByteBuf buf) {
        int entityId = buf.readVarInt();
        String slotId = buf.readUtf(64);
        String name = buf.readUtf(64);
        String realm = buf.readUtf(64);
        String mainTech = buf.readUtf(64);
        boolean cultivator = buf.readBoolean();
        int unlockedMask = buf.readVarInt();
        int qiTenths = buf.readVarInt();
        SimpleContainerData clientData = new SimpleContainerData(5);
        clientData.set(0, unlockedMask);
        clientData.set(4, qiTenths);
        return new CompanionEquipmentMenu(
                id, playerInventory, null, entityId, slotId, name, realm, mainTech, cultivator, clientData);
    }

    private CompanionEquipmentMenu(
            int id,
            Inventory playerInventory,
            LivingEntity serverTarget,
            int entityId,
            String slotId,
            String companionName,
            String realmSummary,
            String mainTechniqueName,
            boolean isCultivator,
            int initialQiTenths) {
        this(id, playerInventory, serverTarget, entityId, slotId, companionName, realmSummary, mainTechniqueName,
                isCultivator, createServerData(serverTarget, initialQiTenths));
    }

    private CompanionEquipmentMenu(
            int id,
            Inventory playerInventory,
            LivingEntity serverTarget,
            int entityId,
            String slotId,
            String companionName,
            String realmSummary,
            String mainTechniqueName,
            boolean isCultivator,
            ContainerData syncedData) {
        super(XiaoxiangMenus.COMPANION_EQUIPMENT.get(), id);
        this.targetEntity = serverTarget;
        this.targetEntityId = entityId;
        this.slotId = safe(slotId);
        this.companionName = safe(companionName);
        this.realmSummary = safe(realmSummary);
        this.mainTechniqueName = safe(mainTechniqueName);
        this.isCultivator = isCultivator;
        this.syncedData = syncedData;
        this.addDataSlots(this.syncedData);

        Container vanillaContainer = serverTarget != null
                ? new VanillaEquipContainer(serverTarget)
                : new SimpleContainer(VANILLA_SLOT_COUNT);
        Container cultivationContainer = (serverTarget instanceof AiPlayerEntity ap && isCultivator)
                ? new CultivationEquipContainer(ap)
                : new SimpleContainer(CULTIVATION_SLOT_COUNT);

        // Slots 0..5: Vanilla Armor + Hands
        int[][] vanillaPos = {
                {14, 34}, // 0 HEAD
                {14, 54}, // 1 CHEST
                {14, 74}, // 2 LEGS
                {14, 94}, // 3 FEET
                {36, 54}, // 4 MAINHAND
                {36, 74}  // 5 OFFHAND
        };
        for (int i = 0; i < VANILLA_SLOT_COUNT; i++) {
            final EquipmentSlot eqSlot = VANILLA_SLOTS[i];
            this.addSlot(new VanillaEquipSlot(vanillaContainer, i, vanillaPos[i][0], vanillaPos[i][1], eqSlot));
        }

        // Slots 6..9: Xiaoxiang 4 Treasure slots (index 0..3)
        for (int i = 0; i < 4; i++) {
            this.addSlot(new CultivationSlot(cultivationContainer, i, 66 + i * 20, 34, i));
        }
        // Slots 10..17: Xiaoxiang 8 Accessory slots (index 4..11)
        for (int i = 0; i < 8; i++) {
            int row = i / 4;
            int col = i % 4;
            this.addSlot(new CultivationSlot(cultivationContainer, 4 + i, 66 + col * 20, 72 + row * 20, 4 + i));
        }
        // Slot 18: Natal Treasure (index 12)
        this.addSlot(new CultivationSlot(cultivationContainer, 12, 152, 34, 12));
        // Slot 19: Storage Bag (index 13)
        this.addSlot(new CultivationSlot(cultivationContainer, 13, 152, 72, 13));

        // Slots 20..46: Player main inventory (3x9)
        int invLeft = 47;
        int invTop = 146;
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(playerInventory, 9 + row * 9 + col, invLeft + col * 18, invTop + row * 18));
            }
        }
        // Slots 47..55: Player hotbar (1x9)
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(playerInventory, col, invLeft + col * 18, 204));
        }
    }

    private static ContainerData createServerData(LivingEntity target, int initialQiTenths) {
        return new ContainerData() {
            private int cachedQiTenths = initialQiTenths;

            @Override
            public int get(int index) {
                if (target == null) {
                    return 0;
                }
                return switch (index) {
                    case 0 -> computeUnlockedMask(target);
                    case 1 -> Math.max(0, Math.min(32000, Math.round(target.getHealth())));
                    case 2 -> Math.max(1, Math.min(32000, Math.round(target.getMaxHealth())));
                    case 3 -> Math.max(0, Math.min(32000, target.getArmorValue()));
                    case 4 -> cachedQiTenths;
                    default -> 0;
                };
            }

            @Override
            public void set(int index, int value) {
                if (index == 4) {
                    cachedQiTenths = value;
                }
            }

            @Override
            public int getCount() {
                return 5;
            }
        };
    }

    private static int computeUnlockedMask(LivingEntity target) {
        if (!(target instanceof AiPlayerEntity ap)) {
            return 0;
        }
        CultivationData data = CultivationCapability.get((Player) ap).orElse(null);
        if (data == null) {
            return 0;
        }
        int mask = 0;
        for (int i = 0; i < CULTIVATION_SLOT_COUNT; i++) {
            if (data.isEquipmentSlotUnlocked(i) && !HongmengPurpleQi.locked(data, i)) {
                mask |= (1 << i);
            }
        }
        return mask;
    }

    public int targetEntityId() {
        return targetEntityId;
    }

    public String slotId() {
        return slotId;
    }

    public String companionName() {
        return companionName;
    }

    public String realmSummary() {
        return realmSummary;
    }

    public String mainTechniqueName() {
        return mainTechniqueName;
    }

    public boolean isCultivator() {
        return isCultivator;
    }

    public boolean isCultivationSlotUnlocked(int equipIdx) {
        if (!isCultivator || equipIdx < 0 || equipIdx >= CULTIVATION_SLOT_COUNT) {
            return false;
        }
        return (this.syncedData.get(0) & (1 << equipIdx)) != 0;
    }

    public int syncedHealth() {
        return this.syncedData.get(1);
    }

    public int syncedMaxHealth() {
        return Math.max(1, this.syncedData.get(2));
    }

    public int syncedArmor() {
        return this.syncedData.get(3);
    }

    public float syncedQiPerSec() {
        return this.syncedData.get(4) / 10.0F;
    }

    @Override
    public boolean stillValid(@NotNull Player player) {
        if (this.targetEntity == null) {
            return true;
        }
        return this.targetEntity.isAlive()
                && !this.targetEntity.isRemoved()
                && this.targetEntity.level() == player.level()
                && this.targetEntity.distanceToSqr(player) <= 256.0;
    }

    @Override
    public void broadcastChanges() {
        super.broadcastChanges();
        if (this.cultivationDirty && this.targetEntity instanceof AiPlayerEntity ap) {
            this.cultivationDirty = false;
            SectTokenAccessCache.invalidatePlayer(ap);
            CapabilityEvents.syncToClient(ap);
        }
    }

    @Override
    public void removed(@NotNull Player player) {
        super.removed(player);
        if (this.cultivationDirty && this.targetEntity instanceof AiPlayerEntity ap) {
            this.cultivationDirty = false;
            SectTokenAccessCache.invalidatePlayer(ap);
            CapabilityEvents.syncToClient(ap);
        }
    }

    @Override
    @NotNull
    public ItemStack quickMoveStack(@NotNull Player player, int index) {
        Slot slot = this.slots.get(index);
        if (!slot.hasItem() || !slot.mayPickup(player)) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = slot.getItem();
        ItemStack original = stack.copy();

        if (index < TOTAL_EQUIP_SLOTS) {
            // Move from companion equipment -> player inventory
            if (!this.moveItemStackTo(stack, TOTAL_EQUIP_SLOTS, this.slots.size(), true)) {
                return ItemStack.EMPTY;
            }
        } else {
            // Smartly move from player inventory -> matching companion equipment slot
            boolean moved = false;
            // 1. Vanilla armor
            if (stack.getItem() instanceof ArmorItem armor) {
                int targetIdx = switch (armor.getEquipmentSlot()) {
                    case HEAD -> 0;
                    case CHEST -> 1;
                    case LEGS -> 2;
                    case FEET -> 3;
                    default -> -1;
                };
                if (targetIdx >= 0) {
                    moved = this.moveItemStackTo(stack, targetIdx, targetIdx + 1, false);
                }
            }
            // 2. Xiaoxiang Storage Bag -> slot 19
            if (!moved && this.isCultivator && TreasureItemPredicate.isStorageBag(stack)) {
                moved = this.moveItemStackTo(stack, 19, 20, false);
            }
            // 3. Xiaoxiang Accessory -> slots 10..17
            if (!moved && this.isCultivator && TreasureItemPredicate.isAccessory(stack)) {
                moved = this.moveItemStackTo(stack, 10, 18, false);
            }
            // 4. Xiaoxiang Treasure -> slots 6..9
            if (!moved && this.isCultivator && TreasureItemPredicate.isTreasure(stack)) {
                moved = this.moveItemStackTo(stack, 6, 10, false);
            }
            // 5. Fallback: mainhand (4) or offhand (5)
            if (!moved) {
                moved = this.moveItemStackTo(stack, 4, 6, false);
            }
            if (!moved) {
                return ItemStack.EMPTY;
            }
        }

        if (stack.isEmpty()) {
            slot.setByPlayer(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }
        if (stack.getCount() == original.getCount()) {
            return ItemStack.EMPTY;
        }
        slot.onTake(player, stack);
        return original;
    }

    private final class VanillaEquipSlot extends Slot {
        private final EquipmentSlot eqSlot;

        VanillaEquipSlot(Container container, int index, int x, int y, EquipmentSlot eqSlot) {
            super(container, index, x, y);
            this.eqSlot = eqSlot;
        }

        @Override
        public boolean mayPlace(@NotNull ItemStack stack) {
            if (eqSlot == EquipmentSlot.MAINHAND || eqSlot == EquipmentSlot.OFFHAND) {
                return true;
            }
            if (targetEntity != null) {
                return stack.canEquip(eqSlot, targetEntity);
            }
            return stack.getItem() instanceof ArmorItem armor && armor.getEquipmentSlot() == eqSlot;
        }

        @Override
        public int getMaxStackSize() {
            return (eqSlot == EquipmentSlot.MAINHAND || eqSlot == EquipmentSlot.OFFHAND) ? 64 : 1;
        }
    }

    private final class CultivationSlot extends Slot {
        private final int equipIdx;

        CultivationSlot(Container container, int index, int x, int y, int equipIdx) {
            super(container, index, x, y);
            this.equipIdx = equipIdx;
        }

        @Override
        public boolean mayPlace(@NotNull ItemStack stack) {
            return isCultivationSlotUnlocked(this.equipIdx)
                    && TreasureItemPredicate.mayPlaceInEquipmentSlot(this.equipIdx, stack);
        }

        @Override
        public boolean mayPickup(@NotNull Player player) {
            if (targetEntity instanceof AiPlayerEntity ap) {
                return CultivationCapability.get((Player) ap)
                        .map(d -> !HongmengPurpleQi.locked(d, this.equipIdx))
                        .orElse(true);
            }
            return true;
        }

        @Override
        public int getMaxStackSize() {
            return 1;
        }

        @Override
        public int getMaxStackSize(@NotNull ItemStack stack) {
            return 1;
        }
    }

    private static final class VanillaEquipContainer implements Container {
        private final LivingEntity target;

        VanillaEquipContainer(LivingEntity target) {
            this.target = target;
        }

        @Override
        public int getContainerSize() {
            return VANILLA_SLOT_COUNT;
        }

        @Override
        public boolean isEmpty() {
            for (EquipmentSlot s : VANILLA_SLOTS) {
                if (!target.getItemBySlot(s).isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        @Override
        @NotNull
        public ItemStack getItem(int index) {
            if (index < 0 || index >= VANILLA_SLOTS.length) {
                return ItemStack.EMPTY;
            }
            return target.getItemBySlot(VANILLA_SLOTS[index]);
        }

        @Override
        @NotNull
        public ItemStack removeItem(int index, int count) {
            if (index < 0 || index >= VANILLA_SLOTS.length || count <= 0) {
                return ItemStack.EMPTY;
            }
            ItemStack cur = target.getItemBySlot(VANILLA_SLOTS[index]);
            if (cur.isEmpty()) {
                return ItemStack.EMPTY;
            }
            ItemStack split = cur.split(count);
            if (cur.isEmpty()) {
                target.setItemSlot(VANILLA_SLOTS[index], ItemStack.EMPTY);
            }
            return split;
        }

        @Override
        @NotNull
        public ItemStack removeItemNoUpdate(int index) {
            if (index < 0 || index >= VANILLA_SLOTS.length) {
                return ItemStack.EMPTY;
            }
            ItemStack cur = target.getItemBySlot(VANILLA_SLOTS[index]);
            target.setItemSlot(VANILLA_SLOTS[index], ItemStack.EMPTY);
            return cur;
        }

        @Override
        public void setItem(int index, @NotNull ItemStack stack) {
            if (index < 0 || index >= VANILLA_SLOTS.length) {
                return;
            }
            target.setItemSlot(VANILLA_SLOTS[index], stack);
        }

        @Override
        public void setChanged() {
        }

        @Override
        public boolean stillValid(@NotNull Player player) {
            return target.isAlive();
        }

        @Override
        public void clearContent() {
            for (EquipmentSlot s : VANILLA_SLOTS) {
                target.setItemSlot(s, ItemStack.EMPTY);
            }
        }
    }

    private final class CultivationEquipContainer implements Container {
        private final AiPlayerEntity target;

        CultivationEquipContainer(AiPlayerEntity target) {
            this.target = target;
        }

        private CultivationData data() {
            return CultivationCapability.get((Player) target).orElse(null);
        }

        @Override
        public int getContainerSize() {
            return CULTIVATION_SLOT_COUNT;
        }

        @Override
        public int getMaxStackSize() {
            return 1;
        }

        @Override
        public boolean isEmpty() {
            CultivationData d = data();
            return d == null || d.isEquipmentEmpty();
        }

        @Override
        @NotNull
        public ItemStack getItem(int index) {
            CultivationData d = data();
            if (d == null || index < 0 || index >= CULTIVATION_SLOT_COUNT) {
                return ItemStack.EMPTY;
            }
            return d.getEquipmentSlot(index);
        }

        @Override
        @NotNull
        public ItemStack removeItem(int index, int count) {
            CultivationData d = data();
            if (d == null || index < 0 || index >= CULTIVATION_SLOT_COUNT || count <= 0 || HongmengPurpleQi.locked(d, index)) {
                return ItemStack.EMPTY;
            }
            ItemStack stack = d.getEquipmentSlot(index);
            if (stack.isEmpty()) {
                return ItemStack.EMPTY;
            }
            ItemStack split = stack.split(count);
            if (stack.isEmpty()) {
                d.setEquipmentSlot(index, ItemStack.EMPTY);
            }
            if (!split.isEmpty()) {
                setChanged();
            }
            return split;
        }

        @Override
        @NotNull
        public ItemStack removeItemNoUpdate(int index) {
            CultivationData d = data();
            if (d == null || index < 0 || index >= CULTIVATION_SLOT_COUNT || HongmengPurpleQi.locked(d, index)) {
                return ItemStack.EMPTY;
            }
            ItemStack stack = d.getEquipmentSlot(index);
            d.setEquipmentSlot(index, ItemStack.EMPTY);
            setChanged();
            return stack;
        }

        @Override
        public void setItem(int index, @NotNull ItemStack stack) {
            CultivationData d = data();
            if (d == null || index < 0 || index >= CULTIVATION_SLOT_COUNT || HongmengPurpleQi.locked(d, index)) {
                return;
            }
            d.setEquipmentSlot(index, stack);
            setChanged();
        }

        @Override
        public void setChanged() {
            SectTokenAccessCache.invalidatePlayer(target);
            cultivationDirty = true;
        }

        @Override
        public boolean stillValid(@NotNull Player player) {
            return target.isAlive();
        }

        @Override
        public void clearContent() {
            CultivationData d = data();
            if (d == null) {
                return;
            }
            for (int i = 0; i < CULTIVATION_SLOT_COUNT; i++) {
                if (!HongmengPurpleQi.locked(d, i)) {
                    d.setEquipmentSlot(i, ItemStack.EMPTY);
                }
            }
            setChanged();
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
