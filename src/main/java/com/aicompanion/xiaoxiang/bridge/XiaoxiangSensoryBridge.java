package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.xiaoxiang.cultivation.block.TalismanTableBlockEntity;
import com.xiaoxiang.cultivation.block.alchemy.AlchemyCoreBlockEntity;
import com.xiaoxiang.cultivation.block.alchemy.AlchemyFurnaceStructure;
import com.xiaoxiang.cultivation.block.formation.FormationCorePlateBlockEntity;
import com.xiaoxiang.cultivation.block.refining.RefiningCoreBlockEntity;
import com.xiaoxiang.cultivation.block.refining.RefiningFurnaceStructure;
import com.xiaoxiang.cultivation.block.spirit.SpiritVeinCoreBlockEntity;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.alchemy.AlchemyRecipe;
import com.xiaoxiang.cultivation.cultivation.alchemy.AlchemyRecipes;
import com.xiaoxiang.cultivation.cultivation.spell.Spell;
import com.xiaoxiang.cultivation.cultivation.spell.SpellType;
import com.xiaoxiang.cultivation.cultivation.technique.Technique;
import com.xiaoxiang.cultivation.item.SectTokenItem;
import com.xiaoxiang.cultivation.item.SpiritStoneItem;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.registries.ForgeRegistries;

public final class XiaoxiangSensoryBridge {
    private static final int SCAN_RADIUS_XZ = 14;
    private static final int SCAN_RADIUS_Y = 5;

    private XiaoxiangSensoryBridge() {
    }

    public static List<String> collectCultivationLines(CompanionAgent companion, boolean zh) {
        if (companion == null) {
            return List.of();
        }
        LivingEntity actor = companion.asEntity();
        Level level = actor.level();
        if (!(level instanceof ServerLevel serverLevel)) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();

        // 0. Non-overworld dimension hint so AI does not obsess over vanilla woodchopping in difu/realms
        if (!Level.OVERWORLD.equals(serverLevel.dimension())) {
            String dimId = serverLevel.dimension().location().toString();
            lines.add(sanitize(zh
                    ? "[当前维度] " + dimId + "（非主世界修仙/特殊维度，可能缺少原版树木，请勿反复执着砍树，优先护卫/跟随/探索/打坐）"
                    : "[Dimension] " + dimId + " (non-overworld realm; vanilla trees may not exist—guard, follow, explore, or meditate instead of chasing logs)"));
        }

        // 1. Companion cultivation state
        if (actor instanceof AiPlayerEntity aiPlayer) {
            CultivationCapability.get((Player) aiPlayer).ifPresent(data -> {
                String summary = formatPlayerCultivation(data, zh);
                lines.add(sanitize((zh ? "[修仙状态] 自身: " : "[Cultivation] Self: ") + summary));
            });
        } else {
            lines.add(sanitize(zh
                    ? "[修仙状态] 离线灵侍形态，可协助炼丹、布阵、自动建炉、收集药材与护道"
                    : "[Cultivation] Offline maid mode: can assist alchemy, formations, furnace build, and guarding"));
        }

        // 2. Human teammate cultivation state
        if (companion.ownerId() != null) {
            ServerPlayer owner = serverLevel.getServer().getPlayerList().getPlayer(companion.ownerId());
            if (owner != null && owner.level() == serverLevel) {
                CultivationCapability.get((Player) owner).ifPresent(data -> {
                    String summary = formatPlayerCultivation(data, zh);
                    lines.add(sanitize((zh ? "[道友修仙] " : "[Teammate Cultivation] ")
                            + owner.getGameProfile().getName() + ": " + summary));
                });
            }
        }

        // 3. Nearby cultivation facilities
        String facilities = scanNearbyFacilities(serverLevel, actor.blockPosition(), zh);
        if (!facilities.isEmpty()) {
            lines.add(sanitize((zh ? "[周围修仙设施] " : "[Nearby Facilities] ") + facilities));
        }

        // 4. Cultivation bag summary + matching alchemy recipe hints
        String supplyAndRecipes = summarizeSuppliesAndRecipes(serverLevel, companion, zh);
        if (!supplyAndRecipes.isEmpty()) {
            lines.add(sanitize((zh ? "[修仙物资与炼丹参考] " : "[Cultivation Supplies & Alchemy] ") + supplyAndRecipes));
        }

        return lines;
    }

    private static String formatPlayerCultivation(CultivationData data, boolean zh) {
        String realm = CultivationCompanionGuards.formatRealmSummary(data);
        long prog = data.getCultivationProgress();
        long maxProg = Math.max(1L, data.getMaxCultivation());
        int pct = (int) Math.min(100L, (prog * 100L) / maxProg);
        String rootName = Component.translatable(data.getSpiritRoot().translationKey()).getString();
        String alchemyRank = data.getAlchemyRank().displayName().getString();

        List<String> techs = new ArrayList<>();
        for (String id : data.getEquippedTechniqueIds()) {
            Technique t = Technique.byId(id);
            if (t != null) {
                techs.add(t.displayName().getString());
            }
        }
        String techStr = techs.isEmpty() ? (zh ? "无" : "none") : String.join("、", techs);

        List<String> spells = new ArrayList<>();
        for (String id : data.getLearnedSpells()) {
            Spell sp = Spell.byId(id);
            if (sp != null && sp.type() == SpellType.ACTIVE && !sp.isEscapeTechnique()) {
                spells.add(sp.displayNameForRealm(data.getRealm()).getString());
                if (spells.size() >= 5) {
                    break;
                }
            }
        }
        String spellStr = spells.isEmpty() ? (zh ? "无" : "none") : String.join("、", spells);

        if (zh) {
            return realm
                    + "，修为" + prog + "之" + maxProg + "(" + pct + "%"
                    + (data.canBreakthrough() ? "可突破" : "") + ")"
                    + "，灵气" + data.getCurrentQi() + "之" + data.getMaxQi()
                    + "，灵根" + rootName
                    + "，功法[" + techStr + "]"
                    + "，丹师" + alchemyRank
                    + (data.isMeditating() ? "，打坐中" : "")
                    + "，法术[" + spellStr + "]";
        }
        return realm
                + ", progress " + prog + " of " + maxProg + " (" + pct + "%"
                + (data.canBreakthrough() ? " BREAKTHROUGH READY" : "") + ")"
                + ", qi " + data.getCurrentQi() + " of " + data.getMaxQi()
                + ", root " + rootName
                + ", techniques [" + techStr + "]"
                + ", alchemy " + alchemyRank
                + (data.isMeditating() ? ", meditating" : "")
                + ", spells [" + spellStr + "]";
    }

    public static String scanNearbyFacilities(ServerLevel level, BlockPos origin, boolean zh) {
        List<String> found = new ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-SCAN_RADIUS_XZ, -SCAN_RADIUS_Y, -SCAN_RADIUS_XZ),
                origin.offset(SCAN_RADIUS_XZ, SCAN_RADIUS_Y, SCAN_RADIUS_XZ))) {
            if (found.size() >= 6 || !level.isLoaded(pos)) {
                continue;
            }
            BlockEntity be = level.getBlockEntity(pos);
            if (be == null) {
                continue;
            }
            int dist = (int) Math.round(Math.sqrt(pos.distSqr(origin)));
            if (be instanceof AlchemyCoreBlockEntity alchemy) {
                boolean complete = AlchemyFurnaceStructure.isComplete(level, pos);
                int outputCount = countSlots(alchemy.getIoContainer(), 6, 12);
                if (zh) {
                    found.add("炼丹炉(" + dist + "m,"
                            + (complete ? "完整" : "缺方块")
                            + ",灵气" + alchemy.getCurrentQi()
                            + (alchemy.isCrafting() ? ",炼制中" : ",空闲")
                            + (outputCount > 0 ? ",成品" + outputCount + "颗" : "") + ")");
                } else {
                    found.add("AlchemyFurnace(" + dist + "m,"
                            + (complete ? "complete" : "incomplete")
                            + ",qi=" + alchemy.getCurrentQi()
                            + (alchemy.isCrafting() ? ",crafting" : ",idle")
                            + (outputCount > 0 ? ",out=" + outputCount : "") + ")");
                }
            } else if (be instanceof FormationCorePlateBlockEntity plate) {
                String name = plate.getCustomName().isBlank() ? (zh ? "未命名阵盘" : "UnnamedPlate") : plate.getCustomName();
                String active = plate.isActivated()
                        ? (plate.getActiveFormation() != null ? plate.getActiveFormation().name() : "ACTIVE")
                        : (zh ? "未开启" : "inactive");
                found.add((zh ? "阵盘[" : "Formation[") + name + "](" + dist + "m," + active
                        + ",灵气" + plate.getCurrentQi() + ")");
            } else if (be instanceof TalismanTableBlockEntity table) {
                found.add((zh ? "画符台(" : "TalismanTable(") + dist + "m,"
                        + (zh ? "符纸" : "paper") + table.paperCount()
                        + "," + (zh ? "朱砂" : "cinnabar") + table.cinnabarCount()
                        + "," + (table.getBrushStack().isEmpty() ? (zh ? "无笔" : "noBrush") : (zh ? "有笔" : "hasBrush")) + ")");
            } else if (be instanceof RefiningCoreBlockEntity) {
                boolean complete = RefiningFurnaceStructure.isComplete(level, pos);
                found.add((zh ? "炼器炉(" : "RefiningFurnace(") + dist + "m,"
                        + (complete ? (zh ? "完整" : "complete") : (zh ? "缺方块" : "incomplete")) + ")");
            } else if (be instanceof SpiritVeinCoreBlockEntity) {
                found.add((zh ? "灵脉泉眼(" : "SpiritVein(") + dist + "m)");
            }
        }
        return String.join("; ", found);
    }

    private static String summarizeSuppliesAndRecipes(ServerLevel level, CompanionAgent companion, boolean zh) {
        Container inv = companion.storageInventory();
        int size = Math.min(companion.mainInventorySize(), inv.getContainerSize());
        int spiritStones = 0;
        int pills = 0;
        int sectTokens = 0;
        List<ItemStack> bagItems = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) {
                continue;
            }
            bagItems.add(s);
            if (s.getItem() instanceof SpiritStoneItem) {
                spiritStones += s.getCount();
            } else if (s.getItem() instanceof SectTokenItem) {
                sectTokens += s.getCount();
            } else {
                var key = ForgeRegistries.ITEMS.getKey(s.getItem());
                if (key != null && "xiaoxiang_cultivation".equals(key.getNamespace())
                        && (key.getPath().contains("pill") || key.getPath().contains("dan"))) {
                    pills += s.getCount();
                }
            }
        }

        List<String> craftable = new ArrayList<>();
        List<AlchemyRecipe> allRecipes = AlchemyRecipes.all(level);
        for (AlchemyRecipe recipe : allRecipes) {
            if (craftable.size() >= 4) {
                break;
            }
            if (hasAtLeastOneIngredient(recipe, bagItems)) {
                craftable.add(recipe.displayName().getString() + "(需灵气" + recipe.qiCostPerPill() + ")");
            }
        }

        StringBuilder sb = new StringBuilder();
        if (zh) {
            sb.append("灵石").append(spiritStones).append("，丹药").append(pills).append("，宗门令").append(sectTokens);
            if (!craftable.isEmpty()) {
                sb.append("；背包药材关联丹方: ").append(String.join("、", craftable));
            }
        } else {
            sb.append("spiritStones=").append(spiritStones).append(", pills=").append(pills).append(", sectTokens=").append(sectTokens);
            if (!craftable.isEmpty()) {
                sb.append("; matching recipes: ").append(String.join(", ", craftable));
            }
        }
        return sb.toString();
    }

    private static boolean hasAtLeastOneIngredient(AlchemyRecipe recipe, List<ItemStack> bagItems) {
        if (bagItems.isEmpty() || recipe.ingredientList().isEmpty()) {
            return false;
        }
        for (AlchemyRecipe.IngredientEntry entry : recipe.ingredientList()) {
            for (ItemStack stack : bagItems) {
                if (entry.test(stack)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int countSlots(Container container, int from, int toExclusive) {
        int total = 0;
        for (int i = from; i < toExclusive && i < container.getContainerSize(); i++) {
            total += container.getItem(i).getCount();
        }
        return total;
    }

    /**
     * Avoids ContextBoundaryGuard redaction patterns (no slash paths, no credential-like "token:" / "key:").
     */
    static String sanitize(String raw) {
        if (raw == null) {
            return "";
        }
        String clean = raw
                .replace('/', ' ')
                .replace('\\', ' ')
                .replaceAll("(?i)(token|secret|password|key)\\s*[:=：]", "$1 ");
        if (clean.length() > 380) {
            return clean.substring(0, 380) + "…";
        }
        return clean;
    }
}
