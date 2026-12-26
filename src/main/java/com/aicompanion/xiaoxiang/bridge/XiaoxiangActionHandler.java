package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.persona.AiGirlAnimState;
import com.aicompanion.util.AiLocale;
import com.aicompanion.xiaoxiang.AiCompanionXiaoxiangMod;
import com.xiaoxiang.cultivation.block.BlockVariantMatcher;
import com.xiaoxiang.cultivation.block.CushionBlock;
import com.xiaoxiang.cultivation.block.TalismanTableBlockEntity;
import com.xiaoxiang.cultivation.block.alchemy.AlchemyCoreBlockEntity;
import com.xiaoxiang.cultivation.block.alchemy.AlchemyFurnaceStructure;
import com.xiaoxiang.cultivation.block.formation.FormationCorePlateBlock;
import com.xiaoxiang.cultivation.block.formation.FormationCorePlateBlockEntity;
import com.xiaoxiang.cultivation.block.formation.FormationFlagBlock;
import com.xiaoxiang.cultivation.block.refining.RefiningCoreBlockEntity;
import com.xiaoxiang.cultivation.block.refining.RefiningFurnaceStructure;
import com.xiaoxiang.cultivation.cultivation.BreakthroughAdmission;
import com.xiaoxiang.cultivation.cultivation.BreakthroughChance;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.PhysiqueBonusHelper;
import com.xiaoxiang.cultivation.cultivation.QiElement;
import com.xiaoxiang.cultivation.cultivation.alchemy.AlchemyBatchResult;
import com.xiaoxiang.cultivation.cultivation.alchemy.AlchemyOutcomeProfile;
import com.xiaoxiang.cultivation.cultivation.alchemy.AlchemyOutputCapacity;
import com.xiaoxiang.cultivation.cultivation.alchemy.AlchemyRank;
import com.xiaoxiang.cultivation.cultivation.alchemy.AlchemyRecipe;
import com.xiaoxiang.cultivation.cultivation.alchemy.AlchemyRecipes;
import com.xiaoxiang.cultivation.cultivation.qi.consumer.PlayerQiConsumer;
import com.xiaoxiang.cultivation.cultivation.realm.Realm;
import com.xiaoxiang.cultivation.cultivation.spell.Spell;
import com.xiaoxiang.cultivation.cultivation.spell.SpellPrerequisites;
import com.xiaoxiang.cultivation.cultivation.spell.SpellType;
import com.xiaoxiang.cultivation.cultivation.talisman.TalismanCompileResult;
import com.xiaoxiang.cultivation.cultivation.talisman.TalismanCompiler;
import com.xiaoxiang.cultivation.cultivation.talisman.TalismanDraft;
import com.xiaoxiang.cultivation.cultivation.talisman.TalismanGlyphCatalog;
import com.xiaoxiang.cultivation.cultivation.talisman.TalismanPlan;
import com.xiaoxiang.cultivation.cultivation.talisman.TalismanUseMode;
import com.xiaoxiang.cultivation.cultivation.technique.TechniqueBonusHelper;
import com.xiaoxiang.cultivation.entity.SeatEntity;
import com.xiaoxiang.cultivation.event.BreakthroughAnimationHandler;
import com.xiaoxiang.cultivation.event.CapabilityEvents;
import com.xiaoxiang.cultivation.event.NaturalQiSpawner;
import com.xiaoxiang.cultivation.inventory.TalismanDrawingMenu;
import com.xiaoxiang.cultivation.item.ProgressionPillItem;
import com.xiaoxiang.cultivation.item.SectTokenItem;
import com.xiaoxiang.cultivation.item.SpiritStoneItem;
import com.xiaoxiang.cultivation.item.talisman.TalismanBrushItem;
import com.xiaoxiang.cultivation.network.CastSpellPacket;
import com.xiaoxiang.cultivation.network.ExecuteAlchemyPacket;
import com.xiaoxiang.cultivation.network.RequestBreakthroughPacket;
import com.xiaoxiang.cultivation.registry.ModItems;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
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
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Executes all "xx:..." cultivation commands routed through AiActionExecutor.interactBlock.
 */
public final class XiaoxiangActionHandler {
    private static final double REACH_DIST_SQ = 16.0;
    private static final int SEARCH_RADIUS_XZ = 16;
    private static final int SEARCH_RADIUS_Y = 6;
    private static final int PATH_TIMEOUT_TICKS = 360;

    private static final Map<UUID, TaskState> STATES = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> AUTO_BT_COOLDOWN_TICK = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> AUTO_BT_REMINDER_TICK = new ConcurrentHashMap<>();
    private static final Map<UUID, Boolean> RESUME_MEDITATE_AFTER_BT = new ConcurrentHashMap<>();

    private XiaoxiangActionHandler() {
    }

    public static void onStopWork(CompanionAgent companion) {
        if (companion == null) {
            return;
        }
        STATES.remove(companion.asEntity().getUUID());
        XiaoxiangRefiningService.clearState(companion);
        XiaoxiangFarmAndSectService.clearState(companion);
        if (companion instanceof AiPlayerEntity aiPlayer) {
            if (aiPlayer.getVehicle() instanceof SeatEntity) {
                aiPlayer.stopRiding();
            }
            CultivationCapability.get((Player) aiPlayer).ifPresent(data -> {
                if (data.isMeditating()) {
                    data.setMeditating(false);
                    CapabilityEvents.syncToClient(aiPlayer);
                }
            });
        }
    }

    public static void handleError(CompanionAgent companion, Throwable error, Runnable finish) {
        AiCompanionXiaoxiangMod.LOGGER.warn("[AI Companion x Xiaoxiang] Cultivation action error", error);
        if (companion != null) {
            boolean zh = companion.prefersChinese();
            companion.showSpeechBubble(AiLocale.tr(zh, "修仙操作遇到了一点灵力波动，我先收功歇会儿～", "Cultivation action hit a snag, pausing for now."), 120);
            companion.setTaskStatusText("");
        }
        if (finish != null) {
            finish.run();
        }
    }

    public static void tick(
            CompanionAgent companion,
            AiActionCommand command,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        String raw = command.target() == null ? "" : command.target().strip();
        String body = raw.startsWith("xx:") ? raw.substring(3).strip() : raw;
        int colon = body.indexOf(':');
        String verb = (colon >= 0 ? body.substring(0, colon) : body).toLowerCase(Locale.ROOT).strip();
        String arg = (colon >= 0 ? body.substring(colon + 1) : "").strip();

        switch (verb) {
            case "meditate" -> handleMeditate(companion, arg, actionAge, level, owner, finish);
            case "breakthrough", "tribulation" -> handleBreakthrough(companion, actionAge, level, owner, finish);
            case "refine", "alchemy" -> handleRefine(companion, arg, actionAge, level, owner, finish);
            case "forge", "refining" -> XiaoxiangRefiningService.handleForge(companion, arg, actionAge, level, owner, finish);
            case "trade", "buy", "shop" -> XiaoxiangTradeService.handleTrade(companion, arg, actionAge, level, owner, finish);
            case "sell" -> XiaoxiangTradeService.handleSell(companion, arg, actionAge, level, owner, finish);
            case "gift" -> XiaoxiangTradeService.handleGift(companion, arg, actionAge, level, owner, finish);
            case "farm", "harvest", "plant", "herb" -> XiaoxiangFarmAndSectService.handleFarm(companion, arg, actionAge, level, owner, finish);
            case "sect" -> XiaoxiangFarmAndSectService.handleSect(companion, arg, level, owner, finish);
            case "fly", "swordflight", "flight" -> XiaoxiangFlightAndSwordService.handleFly(companion, arg, level, owner, finish);
            case "sword", "natalsword" -> XiaoxiangFlightAndSwordService.handleNatalSword(companion, arg, level, owner, finish);
            case "craft" -> {
                if (!XiaoxiangSmartCraftService.trySmartCraft(companion, level, owner, arg, 1, false, finish)) {
                    say(companion, AiLocale.tr(companion.prefersChinese(), "配方表里没找到「" + arg + "」的合成配方～", "No crafting recipe found for " + arg), 140);
                    companion.setTaskStatusText("");
                    finish.run();
                }
            }
            case "gather", "autocraft" -> {
                if (!XiaoxiangSmartCraftService.trySmartCraft(companion, level, owner, arg, 1, true, finish)) {
                    say(companion, AiLocale.tr(companion.prefersChinese(), "配方表里没找到「" + arg + "」的合成配方～", "No crafting recipe found for " + arg), 140);
                    companion.setTaskStatusText("");
                    finish.run();
                }
            }
            case "talisman" -> handleTalisman(companion, arg, actionAge, level, owner, finish);
            case "formation" -> handleFormation(companion, arg, actionAge, level, owner, finish);
            case "pill" -> handlePill(companion, arg, level, owner, finish);
            case "spell" -> handleSpell(companion, arg, level, owner, finish);
            case "autobuild" -> handleAutoBuild(companion, arg, actionAge, level, owner, finish);
            case "study", "learn" -> {
                if (companion instanceof AiPlayerEntity ap) {
                    String msg = CompanionStudyService.studyInventory(ap, owner, true);
                    if (!msg.isBlank()) {
                        say(companion, msg, 130);
                    }
                }
                companion.setTaskStatusText("");
                finish.run();
            }
            case "inspect", "status" -> handleInspect(companion, level, owner, finish);
            default -> {
                say(companion, AiLocale.tr(companion.prefersChinese(), "未知的修仙指令：" + raw, "Unknown cultivation command: " + raw), 100);
                companion.setTaskStatusText("");
                finish.run();
            }
        }
    }

    // -------------------------------------------------------------------------
    // 1. Ambient-Qi-Aware Meditation & Cushion Mounting (蒲团打坐)
    // -------------------------------------------------------------------------
    private static void handleMeditate(
            CompanionAgent companion,
            String arg,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            say(companion, AiLocale.tr(zh, "离线灵侍形态无法直接打坐修炼，接入大模型API后我就能和你一起打坐突破啦！", "Offline maid mode can't meditate directly; connect an LLM API to cultivate together!"), 150);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        CultivationCompanionGuards.ensureOriginInitialized(aiPlayer);
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null) {
            finish.run();
            return;
        }
        if ("stop".equalsIgnoreCase(arg)) {
            if (aiPlayer.getVehicle() instanceof SeatEntity) {
                aiPlayer.stopRiding();
            }
            if (data.isMeditating()) {
                data.setMeditating(false);
                CapabilityEvents.syncToClient(aiPlayer);
            }
            aiPlayer.setAnimState(AiGirlAnimState.IDLE);
            say(companion, AiLocale.tr(zh, "已起身收功停止打坐。", "Stood up and stopped meditating."), 100);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        // Self-defense safety check: stop meditating if a hostile monster is right next to us (unless in tribulation)
        if (actionAge % 20 == 0 && !data.isInTribulation()) {
            List<Monster> nearbyThreats = level.getEntitiesOfClass(
                    Monster.class,
                    aiPlayer.getBoundingBox().inflate(4.5),
                    m -> m.isAlive() && aiPlayer.hasLineOfSight(m));
            if (!nearbyThreats.isEmpty()) {
                if (aiPlayer.getVehicle() instanceof SeatEntity) {
                    aiPlayer.stopRiding();
                }
                data.setMeditating(false);
                CapabilityEvents.syncToClient(aiPlayer);
                say(companion, AiLocale.tr(zh, "附近有敌袭，我先起身迎敌！", "Hostile nearby! Ending meditation to defend!"), 120);
                companion.interruptWith(AiActionCommand.of(AiActionCommand.ActionType.DEFEND_PLAYER));
                return;
            }
        }

        TaskState st = stateOf(companion);
        boolean onCushion = isSeatedOnValidCushion(aiPlayer, level);

        // Step A: Seek the highest-Qi unoccupied CushionBlock (or place one from backpack)
        if (!onCushion && !st.cushionSearchExhausted) {
            if (st.targetPos == null || !isUnoccupiedCushion(level, st.targetPos, aiPlayer)) {
                BlockPos bestCushion = findBestQiCushion(level, aiPlayer.blockPosition(), aiPlayer, 20, 6);
                if (bestCushion == null) {
                    bestCushion = tryPlaceCushionFromBag(aiPlayer, level, owner);
                }
                st.targetPos = bestCushion;
                if (st.targetPos == null) {
                    st.cushionSearchExhausted = true;
                    // No cushion available: seek the highest ambient Qi spot nearby instead
                    st.highQiSpot = findHighestQiSpotNearby(level, aiPlayer.blockPosition(), aiPlayer);
                }
            }
            if (st.targetPos != null) {
                double distSq = aiPlayer.getEyePosition().distanceToSqr(Vec3.atCenterOf(st.targetPos));
                if (distSq > 9.0) {
                    if (actionAge > PATH_TIMEOUT_TICKS) {
                        st.targetPos = null;
                        st.cushionSearchExhausted = true;
                    } else {
                        companion.setTaskStatusText(AiLocale.tr(zh, "寻找灵气蒲团打坐…", "Walking to Qi cushion…"));
                        Vec3 center = Vec3.atCenterOf(st.targetPos);
                        companion.lookAtPos(center.x, center.y, center.z);
                        if (actionAge % 10 == 0) {
                            companion.moveToward(center.x, st.targetPos.getY(), center.z, 1.05);
                        }
                        return;
                    }
                } else {
                    if (mountCushion(aiPlayer, level, st.targetPos)) {
                        onCushion = true;
                        NaturalQiSpawner.LocalQiReading reading = NaturalQiSpawner.localReading(level, st.targetPos);
                        double eff = PlayerQiConsumer.cultivationEfficiencyPerParticleAverage((Player) aiPlayer, data, QiElement.PURE);
                        say(companion, AiLocale.tr(zh,
                                String.format(Locale.ROOT, "已坐上蒲团打坐！此处灵气 %.1f/秒（%s），吸收效率 x%.1f～",
                                        reading.orbsPerSecond(), describeQiLevel(reading.orbsPerSecond()), eff),
                                String.format(Locale.ROOT, "Seated on cushion! Ambient Qi %.1f/s (x%.1f efficiency).",
                                        reading.orbsPerSecond(), eff)), 140);
                    } else {
                        st.targetPos = null;
                        st.cushionSearchExhausted = true;
                    }
                }
            }
        }

        // Step B: If no cushion found, walk to the highest ambient Qi spot nearby (once)
        if (!onCushion && st.highQiSpot != null && !st.reachedQiSpot) {
            double distSq = aiPlayer.position().distanceToSqr(Vec3.atBottomCenterOf(st.highQiSpot));
            if (distSq > 4.0 && actionAge < 140) {
                companion.setTaskStatusText(AiLocale.tr(zh, "前往灵气浓郁处修炼…", "Moving to richer Qi spot…"));
                if (actionAge % 10 == 0) {
                    companion.moveToward(st.highQiSpot.getX() + 0.5, st.highQiSpot.getY(), st.highQiSpot.getZ() + 0.5, 1.05);
                }
                return;
            }
            st.reachedQiSpot = true;
        }

        // Periodically re-check if the player placed a new cushion nearby while ground-meditating
        if (!onCushion && actionAge > 0 && actionAge % 120 == 0) {
            BlockPos newCushion = findBestQiCushion(level, aiPlayer.blockPosition(), aiPlayer, 16, 5);
            if (newCushion != null) {
                st.targetPos = newCushion;
                st.cushionSearchExhausted = false;
                return;
            }
        }

        aiPlayer.stopMoving();
        if (!data.isMeditating()) {
            data.setMeditating(true);
            CapabilityEvents.syncToClient(aiPlayer);
            aiPlayer.setAnimState(AiGirlAnimState.SITTING);
            NaturalQiSpawner.LocalQiReading reading = NaturalQiSpawner.localReading(level, aiPlayer.blockPosition());
            if (!onCushion) {
                say(companion, AiLocale.tr(zh,
                        String.format(Locale.ROOT, "此处灵气 %.1f/秒（%s），我先盘膝吐纳修炼（放个蒲团给我效率更高哦！）",
                                reading.orbsPerSecond(), describeQiLevel(reading.orbsPerSecond())),
                        String.format(Locale.ROOT, "Meditating here (Qi %.1f/s). Place a cushion nearby for bonus speed!",
                                reading.orbsPerSecond())), 140);
            }
        } else {
            aiPlayer.setAnimState(AiGirlAnimState.SITTING);
        }

        // Keep tribulation care active if meditating during a tribulation
        if (data.isInTribulation() && actionAge % 10 == 0) {
            CultivationCompanionGuards.tickTribulationCare(aiPlayer, data);
        }

        if (actionAge % 40 == 0) {
            String realm = CultivationCompanionGuards.formatRealmSummary(data);
            long maxProg = Math.max(1L, data.getMaxCultivation());
            int pct = (int) Math.min(100L, (data.getCultivationProgress() * 100L) / maxProg);
            NaturalQiSpawner.LocalQiReading reading = NaturalQiSpawner.localReading(level, aiPlayer.blockPosition());
            String prefix = onCushion ? "蒲团打坐" : "原地吐纳";
            companion.setTaskStatusText(AiLocale.tr(zh,
                    String.format(Locale.ROOT, "%s · %s %d%% · 灵气%.1f/s", prefix, realm, pct, reading.orbsPerSecond()),
                    String.format(Locale.ROOT, "%s · %s %d%% · Qi %.1f/s", onCushion ? "Cushion" : "Meditating", realm, pct, reading.orbsPerSecond())));
            level.sendParticles(ParticleTypes.ENCHANT, aiPlayer.getX(), aiPlayer.getY() + 1.1, aiPlayer.getZ(), onCushion ? 6 : 4, 0.35, 0.25, 0.35, 0.02);

            if (data.canBreakthrough()) {
                if (tryAutoBreakthrough(aiPlayer, data, level, owner, true)) {
                    return;
                }
                if (!st.notifiedBreakthrough) {
                    st.notifiedBreakthrough = true;
                    String blocker = describeBreakthroughBlocker(aiPlayer, data);
                    if (!blocker.isEmpty()) {
                        say(companion, AiLocale.tr(zh, "修为已满，但" + blocker + "！", "Progress full, blocked: " + blocker), 160);
                    } else {
                        say(companion, AiLocale.tr(zh,
                                String.format(Locale.ROOT, "我修为已经圆满啦（当前突破率 %.1f%%），随时可以渡劫突破！",
                                        BreakthroughChance.displayTotal(data)),
                                "My cultivation progress is full—ready for breakthrough!"), 160);
                    }
                }
            } else {
                st.notifiedBreakthrough = false;
            }
        }
    }

    // -------------------------------------------------------------------------
    // 2. Breakthrough & Cushion Tribulation (蒲团渡劫 / 破境守护 / 概率转发)
    // -------------------------------------------------------------------------
    private static void handleBreakthrough(
            CompanionAgent companion,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            say(companion, AiLocale.tr(zh, "离线灵侍形态无法渡劫突破，接入大模型API后就可以一起破境啦！", "Offline maid mode can't break through; connect an LLM API first!"), 150);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        CultivationCompanionGuards.ensureOriginInitialized(aiPlayer);
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null) {
            finish.run();
            return;
        }

        TaskState st = stateOf(companion);
        ServerPlayer notifyOwner = owner != null ? owner : resolveHumanOwner(aiPlayer);

        // Phase 2: Actively monitoring ongoing tribulation or breakthrough lotus animation
        if (st.breakthroughTriggered || data.isInTribulation() || BreakthroughAnimationHandler.pending(data)) {
            st.breakthroughTriggered = true;
            aiPlayer.stopMoving();
            if (data.isInTribulation()) {
                if (actionAge % 10 == 0) {
                    CultivationCompanionGuards.tickTribulationCare(aiPlayer, data);
                }
                int waves = data.getTribulationStrikesRemaining();
                companion.setTaskStatusText(AiLocale.tr(zh,
                        "渡劫中 · 剩余 " + waves + " 波天劫",
                        "Tribulation · " + waves + " waves left"));
                return;
            }
            if (BreakthroughAnimationHandler.pending(data)) {
                companion.setTaskStatusText(AiLocale.tr(zh, "破境凝聚中…", "Ascending…"));
                return;
            }
            // Finished tribulation / ascension animation!
            String after = CultivationCompanionGuards.formatRealmSummary(data);
            int failuresNow = data.progression().failures();
            if (st.realmBeforeBreakthrough != null && !st.realmBeforeBreakthrough.equals(after)) {
                String msg = AiLocale.tr(zh, "渡劫破境成功！已晋升至「" + after + "」！", "Breakthrough succeeded! Reached " + after + "!");
                say(companion, msg, 180);
                companion.triggerHappy(90);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI修仙] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.GOLD));
                }
            } else if (failuresNow > st.failuresBeforeBreakthrough) {
                double nextChance = BreakthroughChance.displayTotal(data);
                String pillHint = recommendedBreakthroughPillName(data);
                String msg = AiLocale.tr(zh,
                        String.format(Locale.ROOT,
                                "本次突破失败（原概率 %.1f%%），修为已清空重练；保底已累加，下次成功率 %.1f%%%s！",
                                st.chanceBeforeBreakthrough,
                                nextChance,
                                pillHint.isEmpty() ? "" : "（喂「" + pillHint + "」每颗可再 +5%）"),
                        String.format(Locale.ROOT,
                                "Breakthrough roll failed (was %.1f%%); pity stacked, next chance %.1f%%.",
                                st.chanceBeforeBreakthrough, nextChance));
                say(companion, msg, 180);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal("[AI修仙] 「" + aiPlayer.getName().getString() + "」" + msg)
                            .withStyle(ChatFormatting.YELLOW));
                }
            } else {
                say(companion, AiLocale.tr(zh, "本次突破尝试已结束（当前境界：" + after + "）。", "Breakthrough attempt finished (currently " + after + ")."), 150);
            }
            CapabilityEvents.syncToClient(aiPlayer);
            companion.setTaskStatusText("");
            boolean shouldResume = Boolean.TRUE.equals(RESUME_MEDITATE_AFTER_BT.remove(aiPlayer.getUUID()));
            if (shouldResume && isSeatedOnValidCushion(aiPlayer, level)) {
                STATES.remove(aiPlayer.getUUID());
                aiPlayer.assign(AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:meditate"));
                return;
            }
            finish.run();
            return;
        }

        // Phase 0: Check cultivation readiness first
        if (!data.canBreakthrough()) {
            long maxProg = Math.max(1L, data.getMaxCultivation());
            int pct = (int) Math.min(100L, (data.getCultivationProgress() * 100L) / maxProg);
            say(companion, AiLocale.tr(zh,
                    "修为还差一点（" + pct + "%），再坐蒲团打坐或服丹积累些修为就能突破了！",
                    "Not ready to break through yet (" + pct + "% progress)."), 150);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        // Automatically consume matching breakthrough / preparation pills from bag if locked or chance < 80%
        autoConsumePreparationPills(aiPlayer, data, notifyOwner, 80.0);

        // Explicit Hidden Spirit Root lock check (天道隐灵根必须先服一颗聚气丹启灵！)
        if (isHiddenRootLocked(data)) {
            String msg = AiLocale.tr(zh,
                    "天道隐灵根尚未启灵（当前成功率 0%），请先往我背包放一颗「聚气丹」启灵后再突破！",
                    "Hidden Spirit Root is locked (0%): place a Qi Gathering Pill in my bag first!");
            say(companion, msg, 180);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI修仙] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.RED));
            }
            companion.setTaskStatusText("");
            RESUME_MEDITATE_AFTER_BT.remove(aiPlayer.getUUID());
            finish.run();
            return;
        }

        if (!BreakthroughAdmission.ready((Player) aiPlayer, data)) {
            Component req = BreakthroughAdmission.requirementText((Player) aiPlayer, data);
            String detail = req != null ? req.getString() : "缺少突破丹药或破境材料";
            String msg = AiLocale.tr(zh,
                    "暂时无法突破：" + detail + "（把对应丹药/材料放进我的背包即可！）",
                    "Cannot break through yet: " + detail);
            say(companion, msg, 170);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI修仙] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            companion.setTaskStatusText("");
            RESUME_MEDITATE_AFTER_BT.remove(aiPlayer.getUUID());
            finish.run();
            return;
        }

        // Phase 1: Prefer sitting on an unoccupied CushionBlock for breakthrough / tribulation!
        boolean onCushion = isSeatedOnValidCushion(aiPlayer, level);
        if (!onCushion && !st.cushionSearchExhausted) {
            if (st.targetPos == null || !isUnoccupiedCushion(level, st.targetPos, aiPlayer)) {
                st.targetPos = findBestQiCushion(level, aiPlayer.blockPosition(), aiPlayer, 16, 6);
                if (st.targetPos == null) {
                    st.targetPos = tryPlaceCushionFromBag(aiPlayer, level, notifyOwner);
                }
                if (st.targetPos == null) {
                    st.cushionSearchExhausted = true;
                }
            }
            if (st.targetPos != null) {
                double distSq = aiPlayer.getEyePosition().distanceToSqr(Vec3.atCenterOf(st.targetPos));
                if (distSq > 9.0 && actionAge < 140) {
                    companion.setTaskStatusText(AiLocale.tr(zh, "前往蒲团准备渡劫突破…", "Walking to cushion for breakthrough…"));
                    Vec3 center = Vec3.atCenterOf(st.targetPos);
                    if (actionAge % 10 == 0) {
                        companion.moveToward(center.x, st.targetPos.getY(), center.z, 1.05);
                    }
                    return;
                }
                if (distSq <= 9.0) {
                    mountCushion(aiPlayer, level, st.targetPos);
                }
                st.cushionSearchExhausted = true;
            }
        }

        // Trigger the real Xiaoxiang breakthrough / tribulation while remaining seated on the cushion!
        st.realmBeforeBreakthrough = CultivationCompanionGuards.formatRealmSummary(data);
        st.failuresBeforeBreakthrough = data.progression().failures();
        st.chanceBeforeBreakthrough = BreakthroughChance.displayTotal(data);
        st.breakthroughTriggered = true;
        RequestBreakthroughPacket.handleServerForGameTest(aiPlayer, new RequestBreakthroughPacket());
        CapabilityEvents.syncToClient(aiPlayer);

        if (data.isInTribulation()) {
            int waves = data.getTribulationStrikesRemaining();
            String msg = AiLocale.tr(zh,
                    String.format(Locale.ROOT, "天劫降临（共 %d 波，突破率 %.1f%%）！我正稳坐蒲团全力渡劫！",
                            waves, st.chanceBeforeBreakthrough),
                    "Heavenly Tribulation started (" + waves + " waves)! Holding steady!");
            say(companion, msg, 180);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI修仙] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.LIGHT_PURPLE));
            }
            CultivationCompanionGuards.tickTribulationCare(aiPlayer, data);
            companion.setTaskStatusText(AiLocale.tr(zh, "渡劫中 · 剩余 " + waves + " 波天劫", "Tribulation · " + waves + " waves"));
            return;
        }
        if (BreakthroughAnimationHandler.pending(data)) {
            say(companion, AiLocale.tr(zh,
                    String.format(Locale.ROOT, "灵力涌动，正在凝聚破境（当前成功率 %.1f%%）！", st.chanceBeforeBreakthrough),
                    "Qi surging—channeling breakthrough!"), 120);
            companion.setTaskStatusText(AiLocale.tr(zh, "破境凝聚中…", "Ascending…"));
            return;
        }

        String after = CultivationCompanionGuards.formatRealmSummary(data);
        if (!st.realmBeforeBreakthrough.equals(after)) {
            String msg = AiLocale.tr(zh, "突破成功！我已晋升至「" + after + "」！", "Breakthrough succeeded! Now at " + after + "!");
            say(companion, msg, 180);
            companion.triggerHappy(80);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI修仙] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.GOLD));
            }
        } else {
            String blocker = describeBreakthroughBlocker(aiPlayer, data);
            String msg = !blocker.isEmpty()
                    ? AiLocale.tr(zh, "无法突破：" + blocker, "Breakthrough blocked: " + blocker)
                    : AiLocale.tr(zh,
                            String.format(Locale.ROOT, "本次未能突破（当前 %s，成功率 %.1f%%），请检查丹药/破境条件。",
                                    after, BreakthroughChance.displayTotal(data)),
                            "Breakthrough did not advance yet (currently " + after + ").");
            say(companion, msg, 160);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal("[AI修仙] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
        }
        companion.setTaskStatusText("");
        RESUME_MEDITATE_AFTER_BT.remove(aiPlayer.getUUID());
        finish.run();
    }

    // -------------------------------------------------------------------------
    // 3. Alchemy Furnace (Continuous Tend + Nearby Chest Supply)
    // -------------------------------------------------------------------------
    private static void handleRefine(
            CompanionAgent companion,
            String arg,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        boolean collectOnly = "collect".equalsIgnoreCase(arg);
        ServerPlayer notifyOwner = owner != null ? owner
                : (companion instanceof AiPlayerEntity ap ? resolveHumanOwner(ap) : null);
        TaskState st = stateOf(companion);
        if (st.targetPos == null) {
            st.targetPos = findNearestBlockEntity(level, companion, AlchemyCoreBlockEntity.class);
            if (st.targetPos == null) {
                say(companion, AiLocale.tr(zh, "附近 16 格内没找到炼丹核心，请先放好丹炉或带我过去！", "No Alchemy Core found within 16 blocks!"), 140);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
        }
        BlockEntity be = level.getBlockEntity(st.targetPos);
        if (!(be instanceof AlchemyCoreBlockEntity core)) {
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        if (!st.reachedAlchemyFurnace) {
            if (!approachBlock(companion, st.targetPos, actionAge, zh ? "前往炼丹炉…" : "Walking to Alchemy Furnace…", finish)) {
                return;
            }
            st.reachedAlchemyFurnace = true;
        } else {
            Vec3 center = Vec3.atCenterOf(st.targetPos);
            double distSq = companion.asEntity().getEyePosition().distanceToSqr(center);
            companion.lookAtPos(center.x, center.y, center.z);
            if (distSq > 25.0) {
                if (actionAge % 15 == 0) {
                    companion.moveToward(center.x, st.targetPos.getY(), center.z, 1.05);
                }
                return;
            }
            companion.stopMoving();
        }

        // Complete furnace structure first if incomplete
        if (!AlchemyFurnaceStructure.isComplete(level, st.targetPos)) {
            int placed = tryAutoCompleteFurnace(companion, level, st.targetPos, true);
            if (!AlchemyFurnaceStructure.isComplete(level, st.targetPos)) {
                say(companion, AiLocale.tr(zh,
                        placed > 0 ? "我补了" + placed + "块丹炉方块，但背包材料还不够搭完炼丹炉。" : "这座炼丹炉结构还不完整，需要补齐外围方块后才能炼丹。",
                        "The Alchemy Furnace structure is incomplete."), 160);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
        }

        List<NearbyStorage> nearbyStorages = findNearbyStorages(level, st.targetPos, 8);

        // If furnace is actively crafting: stay beside it and tend the fire until pills finish!
        if (core.isCrafting()) {
            int total = Math.max(1, core.getCraftingTotalTicks());
            int pct = Math.min(100, (core.getCraftingTicks() * 100) / total);
            if (collectOnly) {
                AlchemyCollectResult col = collectAlchemyOutputs(companion, core, nearbyStorages);
                say(companion, AiLocale.tr(zh,
                        "丹炉正在炼制中（进度 " + pct + "%）" + (col.totalCount > 0 ? "，先取出了 " + col.totalCount + " 颗成丹！" : "，成丹后再来取！"),
                        "Furnace is crafting (" + pct + "%)."), 140);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
            st.waitingForAlchemyFinish = true;
            if (actionAge - st.alchemyLastStatusTick >= 20 || st.alchemyLastStatusTick == 0) {
                st.alchemyLastStatusTick = actionAge;
                String label = st.alchemyActiveRecipeName != null && !st.alchemyActiveRecipeName.isEmpty()
                        ? st.alchemyActiveRecipeName : (zh ? "丹药" : "pills");
                String batchTag = st.alchemyBatchesStarted > 0 ? "（第" + st.alchemyBatchesStarted + "炉）" : "";
                companion.setTaskStatusText(AiLocale.tr(zh,
                        "守炉炼丹：" + label + " " + pct + "%" + batchTag,
                        "Tending alchemy: " + label + " " + pct + "%"));
                if (actionAge % 80 == 0) {
                    companion.swingAgentHand(InteractionHand.MAIN_HAND);
                }
            }
            return;
        }

        // Furnace is idle: collect any finished output pills first!
        AlchemyCollectResult col = collectAlchemyOutputs(companion, core, nearbyStorages);
        if (col.totalCount > 0) {
            st.alchemyTotalCollected += col.totalCount;
            if (st.waitingForAlchemyFinish) {
                String rankNote = "";
                if (companion instanceof AiPlayerEntity ap) {
                    rankNote = CultivationCapability.get((Player) ap)
                            .map(d -> " | 丹师:" + d.getAlchemyRank().displayName().getString())
                            .orElse("");
                }
                String chestNote = col.depositedToChest > 0
                        ? "（背包较满，其中 " + col.depositedToChest + " 颗已自动存入附近箱子）" : "";
                String batchPrefix = st.alchemyBatchesStarted > 0 ? "第 " + st.alchemyBatchesStarted + " 炉" : "";
                String doneMsg = AiLocale.tr(zh,
                        batchPrefix + "成丹出炉！收得 " + col.summary + chestNote + rankNote,
                        "Finished refining! Collected " + col.summary);
                say(companion, doneMsg, 140);
                companion.triggerHappy(55);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal(
                            "[AI炼丹] 「" + companion.asEntity().getName().getString() + "」" + doneMsg)
                            .withStyle(ChatFormatting.GOLD));
                }
            }
        }
        st.waitingForAlchemyFinish = false;

        if (collectOnly) {
            say(companion, AiLocale.tr(zh,
                    col.totalCount > 0 ? "已从丹炉取出 " + col.summary + "！" : "丹炉出丹格里暂时没有成品丹药。",
                    col.totalCount > 0 ? "Collected " + col.summary + " from the furnace!" : "No finished pills in the furnace."), 140);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        // Supply spirit stones from companion bag + nearby chests if furnace Qi is low
        long addedQi = supplySpiritStonesToAlchemy(companion, core, nearbyStorages, 600L);

        SimpleContainer io = core.getIoContainer();
        AlchemyRecipe recipe = findMatchingInputRecipe(level, io);
        boolean usedNearbyChest = false;
        if (recipe == null) {
            recipe = chooseAlchemyRecipe(level, companion, nearbyStorages, arg);
            if (recipe == null) {
                String missingDetail = "";
                if (!arg.isEmpty()) {
                    String lowArg = arg.toLowerCase(Locale.ROOT);
                    XiaoxiangStorageHelper.InventoryPool pool = XiaoxiangStorageHelper.openPool(companion, level, st.targetPos, 8);
                    for (AlchemyRecipe candidate : AlchemyRecipes.all(level)) {
                        if (candidate.displayName().getString().toLowerCase(Locale.ROOT).contains(lowArg)
                                || candidate.id().toLowerCase(Locale.ROOT).contains(lowArg)) {
                            String miss = XiaoxiangSmartCraftService.describeMissingAlchemyIngredients(candidate, pool);
                            if (!miss.isEmpty()) {
                                missingDetail = "炼制「" + candidate.displayName().getString() + "」缺材料：" + miss + "（已查背包、储物袋和周围 8 格箱子）";
                            }
                            break;
                        }
                    }
                }
                finishContinuousAlchemy(companion, notifyOwner, st, zh, col.totalCount, nearbyStorages.size(),
                        !missingDetail.isEmpty()
                                ? missingDetail
                                : (arg.isEmpty()
                                        ? "背包、丹炉和周围 8 格箱子里已凑不齐可炼丹方的药材，随时补药材或灵石再喊我！"
                                        : "找不到或缺少炼制「" + arg + "」所需药材！"),
                        finish);
                return;
            }
            int availBatches = Math.min(6, countAvailableBatches(companion, nearbyStorages, recipe));
            int loadBatches = Math.max(1, availBatches);
            int loadedFromChest = loadIngredientsIntoFurnace(companion, nearbyStorages, io, recipe, loadBatches);
            if (loadedFromChest < 0) {
                finishContinuousAlchemy(companion, notifyOwner, st, zh, col.totalCount, nearbyStorages.size(),
                        "药材装入丹炉失败（输入槽位可能已有其他不匹配的材料，请先清理输入格）。",
                        finish);
                return;
            }
            usedNearbyChest = loadedFromChest > 0;
        }

        // Top up Qi specifically for the chosen recipe (up to 6 pills per batch)
        long desiredQi = Math.max(recipe.qiCostPerPill() * 6L, recipe.qiCostPerPill() * 2L);
        if (core.getCurrentQi() < desiredQi) {
            addedQi += supplySpiritStonesToAlchemy(companion, core, nearbyStorages, desiredQi);
        }

        Player actorPlayer = companion instanceof AiPlayerEntity ap ? ap : owner;
        double qiMult = PhysiqueBonusHelper.alchemyQiCostMultiplier(actorPlayer);
        long effectiveQi = qiMult <= 0.0 ? core.getCurrentQi() : (long) Math.floor((double) core.getCurrentQi() / qiMult);
        int pillCount = recipe.countPossiblePills(io, effectiveQi, 6);
        if (pillCount <= 0) {
            finishContinuousAlchemy(companion, notifyOwner, st, zh, col.totalCount, nearbyStorages.size(),
                    "丹炉灵气不足（当前 " + core.getCurrentQi() + "，单颗需 " + recipe.qiCostPerPill()
                            + "），背包和附近箱子已无可用灵石，请补充灵石！",
                    finish);
            return;
        }
        if (!AlchemyOutputCapacity.canFitAnyOutcome(io, 6, 6, recipe, pillCount)) {
            finishContinuousAlchemy(companion, notifyOwner, st, zh, col.totalCount, nearbyStorages.size(),
                    "丹炉出丹格已满且背包/附近箱子放不下更多丹药，请先整理空间！",
                    finish);
            return;
        }

        AlchemyRank rank = CultivationCapability.get(actorPlayer).map(CultivationData::getAlchemyRank).orElse(AlchemyRank.APPRENTICE);
        double techBonus = TechniqueBonusHelper.alchemyTierUpChance(actorPlayer);
        double physiqueBonus = PhysiqueBonusHelper.alchemySuccessChanceBonus(actorPlayer);
        AlchemyOutcomeProfile profile = AlchemyOutcomeProfile.forRecipe(recipe, rank, techBonus, physiqueBonus);
        AlchemyBatchResult batch = profile.rollBatch(pillCount, level.random);
        long qiCost = ExecuteAlchemyPacket.calculateQiCost(recipe.qiCostPerPill(), pillCount, qiMult);

        if (core.tryBeginCrafting(recipe, pillCount, batch, qiCost, actorPlayer.getUUID(), 0.0)) {
            st.alchemyBatchesStarted++;
            st.waitingForAlchemyFinish = true;
            st.alchemyActiveRecipeName = recipe.displayName().getString();
            st.alchemyLastStatusTick = 0;
            companion.swingAgentHand(InteractionHand.MAIN_HAND);
            companion.triggerHappy(60);
            level.sendParticles(ParticleTypes.FLAME, st.targetPos.getX() + 0.5, st.targetPos.getY() + 1.0, st.targetPos.getZ() + 0.5, 16, 0.4, 0.3, 0.4, 0.03);
            String extra = (usedNearbyChest ? "·自动从箱子补药" : "")
                    + (addedQi > 0 ? "·补灵气" + addedQi : "");
            String startMsg = AiLocale.tr(zh,
                    "第 " + st.alchemyBatchesStarted + " 炉开炼「" + st.alchemyActiveRecipeName + "」×" + pillCount
                            + (extra.isEmpty() ? "" : "（" + extra.substring(1) + "）") + "，我会守炉并自动连炼！",
                    "Started batch #" + st.alchemyBatchesStarted + " of " + st.alchemyActiveRecipeName + " x" + pillCount + " (tending furnace)!");
            say(companion, startMsg, 150);
            if (notifyOwner != null && st.alchemyBatchesStarted == 1) {
                notifyOwner.sendSystemMessage(Component.literal(
                        "[AI炼丹] 「" + companion.asEntity().getName().getString() + "」" + startMsg)
                        .withStyle(ChatFormatting.AQUA));
            }
            companion.setTaskStatusText(AiLocale.tr(zh,
                    "守炉连炼：" + st.alchemyActiveRecipeName + " ×" + pillCount + "（第" + st.alchemyBatchesStarted + "炉）",
                    "Tending alchemy: " + st.alchemyActiveRecipeName + " x" + pillCount));
            // Keep task running so companion tends the furnace, collects pills, and starts the next batch!
            return;
        }
        finishContinuousAlchemy(companion, notifyOwner, st, zh, col.totalCount, nearbyStorages.size(),
                "开炉未能启动，请检查丹炉灵气与药材。", finish);
    }

    private static void finishContinuousAlchemy(
            CompanionAgent companion,
            ServerPlayer notifyOwner,
            TaskState st,
            boolean zh,
            int justCollected,
            int chestCount,
            String stopReasonZh,
            Runnable finish) {
        String msg;
        if (st.alchemyBatchesStarted > 0) {
            msg = AiLocale.tr(zh,
                    "守炉连炼收工！共炼成 " + st.alchemyBatchesStarted + " 炉、收获 " + st.alchemyTotalCollected
                            + " 颗丹药（" + stopReasonZh + "）",
                    "Finished continuous alchemy (" + st.alchemyBatchesStarted + " batches, " + st.alchemyTotalCollected + " pills).");
        } else {
            msg = AiLocale.tr(zh,
                    (justCollected > 0 ? "先收了 " + justCollected + " 颗成丹。" : "")
                            + stopReasonZh
                            + (chestCount > 0 ? "（已检查周围 " + chestCount + " 个箱子）" : ""),
                    "Cannot start alchemy: missing ingredients or Qi.");
        }
        say(companion, msg, 160);
        if (notifyOwner != null) {
            notifyOwner.sendSystemMessage(Component.literal(
                    "[AI炼丹] 「" + companion.asEntity().getName().getString() + "」" + msg)
                    .withStyle(st.alchemyBatchesStarted > 0 ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        }
        companion.setTaskStatusText("");
        finish.run();
    }

    // -------------------------------------------------------------------------
    // 4. Talisman Drawing
    // -------------------------------------------------------------------------
    private static void handleTalisman(
            CompanionAgent companion,
            String arg,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            say(companion, AiLocale.tr(zh, "画符需要消耗修仙者自身灵气，请接入大模型API开启修仙道友形态！", "Talisman drawing requires a cultivator player agent (LLM API mode)."), 150);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        TaskState st = stateOf(companion);
        if (st.targetPos == null) {
            st.targetPos = findNearestBlockEntity(level, companion, TalismanTableBlockEntity.class);
            if (st.targetPos == null) {
                say(companion, AiLocale.tr(zh, "附近 16 格内没找到画符台！", "No Talisman Table found within 16 blocks!"), 140);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
        }
        BlockEntity be = level.getBlockEntity(st.targetPos);
        if (!(be instanceof TalismanTableBlockEntity table)) {
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        if (!approachBlock(companion, st.targetPos, actionAge, zh ? "前往画符台…" : "Walking to Talisman Table…", finish)) {
            return;
        }

        // Deposit paper, cinnabar, and brush from companion bag into table if needed
        depositTalismanMaterials(aiPlayer, table);
        if (table.paperCount() <= 0 || table.cinnabarCount() <= 0 || table.getBrushStack().isEmpty()) {
            say(companion, AiLocale.tr(zh,
                    "画符台缺材料（符纸:" + table.paperCount() + " 朱砂:" + table.cinnabarCount()
                            + " 符笔:" + (table.getBrushStack().isEmpty() ? "缺" : "有") + "），请先放材料或丢给我！",
                    "Talisman table is missing materials (paper/cinnabar/brush)."), 160);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        ResourceLocation glyph = resolveTalismanGlyph(arg);
        TalismanUseMode mode = TalismanUseMode.ACTIVE;
        List<ResourceLocation> glyphs = List.of(glyph);
        TalismanCompileResult compiled = TalismanCompiler.compile(TalismanPlan.current(mode, glyphs));
        if (!compiled.isSuccess()) {
            glyph = TalismanGlyphCatalog.FIREBALL;
            glyphs = List.of(glyph);
        }

        table.setDraft(TalismanDraft.of(mode, glyphs));
        long nonce = Math.max(1L, level.getGameTime() ^ aiPlayer.getUUID().getLeastSignificantBits());
        AbstractContainerMenu prev = aiPlayer.containerMenu;
        boolean ok = false;
        try {
            TalismanDrawingMenu menu = new TalismanDrawingMenu(0, aiPlayer.getInventory(), table, nonce);
            aiPlayer.containerMenu = menu;
            ok = menu.tryComplete(aiPlayer, mode, glyphs, menu.revision(), nonce, false, "");
        } finally {
            aiPlayer.containerMenu = prev;
        }

        if (ok) {
            companion.swingAgentHand(InteractionHand.MAIN_HAND);
            companion.triggerHappy(60);
            level.sendParticles(ParticleTypes.ENCHANT, st.targetPos.getX() + 0.5, st.targetPos.getY() + 1.0, st.targetPos.getZ() + 0.5, 16, 0.35, 0.3, 0.35, 0.03);
            say(companion, AiLocale.tr(zh, "符成！已绘制一张「" + glyphLabel(glyph) + "」放入背包！", "Crafted a " + glyph.getPath() + " talisman!"), 160);
        } else {
            say(companion, AiLocale.tr(zh, "此次绘符未能成符（可能是灵气不足、符纹感悟未解锁或背包已满）。", "Could not complete talisman (check qi, rune insight, or bag space)."), 160);
        }
        companion.setTaskStatusText("");
        finish.run();
    }

    // -------------------------------------------------------------------------
    // 5. Formation Management
    // -------------------------------------------------------------------------
    private static void handleFormation(
            CompanionAgent companion,
            String arg,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        String sub = arg.isEmpty() ? "inspect" : arg.toLowerCase(Locale.ROOT).strip();
        TaskState st = stateOf(companion);

        if ("setup".equals(sub)) {
            BlockPos existing = findNearestBlockEntity(level, companion, FormationCorePlateBlockEntity.class);
            if (existing == null) {
                existing = tryPlaceFormationPlate(companion, level);
                if (existing == null) {
                    say(companion, AiLocale.tr(zh, "附近没有阵盘，我背包里也没有阵盘可以放置！", "No formation plate nearby or in my bag!"), 150);
                    companion.setTaskStatusText("");
                    finish.run();
                    return;
                }
            }
            st.targetPos = existing;
            if (!approachBlock(companion, st.targetPos, actionAge, zh ? "布置阵法中…" : "Setting up formation…", finish)) {
                return;
            }
            BlockEntity be = level.getBlockEntity(st.targetPos);
            if (be instanceof FormationCorePlateBlockEntity plate) {
                if (plate.getCustomName().isBlank()) {
                    plate.setCustomName(owner.getGameProfile().getName() + "之阵");
                }
                int placedFlags = placeAndLinkFlagsFromBag(companion, level, plate);
                int linkedExisting = linkNearbyFlags(level, plate);
                long qi = supplySpiritStonesToFormation(companion, plate, 1000L);
                say(companion, AiLocale.tr(zh,
                        "阵法布置完成：新插阵旗 " + placedFlags + " 面、连接阵旗 " + (placedFlags + linkedExisting)
                                + " 面" + (qi > 0 ? "、注入灵气 " + qi : "") + "。说「开阵」即可启动！",
                        "Formation setup complete: placed " + placedFlags + " flags, linked " + (placedFlags + linkedExisting) + "."), 180);
            }
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        if (st.targetPos == null) {
            st.targetPos = findNearestBlockEntity(level, companion, FormationCorePlateBlockEntity.class);
            if (st.targetPos == null) {
                say(companion, AiLocale.tr(zh, "附近 16 格内没有找到阵盘！", "No Formation Core Plate found within 16 blocks!"), 140);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
        }
        BlockEntity be = level.getBlockEntity(st.targetPos);
        if (!(be instanceof FormationCorePlateBlockEntity plate)) {
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        if (!approachBlock(companion, st.targetPos, actionAge, zh ? "前往阵盘…" : "Walking to Formation Plate…", finish)) {
            return;
        }

        switch (sub) {
            case "off", "stop", "deactivate" -> {
                if (!plate.isActivated()) {
                    say(companion, AiLocale.tr(zh, "这个阵盘本来就是关闭状态。", "This formation plate is already inactive."), 120);
                } else {
                    plate.deactivate();
                    companion.swingAgentHand(InteractionHand.MAIN_HAND);
                    say(companion, AiLocale.tr(zh, "已安全关闭阵法并撤除屏障！", "Formation safely deactivated!"), 150);
                }
            }
            case "supply", "charge" -> {
                long added = supplySpiritStonesToFormation(companion, plate, 5000L);
                say(companion, AiLocale.tr(zh,
                        added > 0 ? "已向阵盘注入灵气 " + added + "（当前 " + plate.getCurrentQi() + "）！" : "背包里没有灵石，或者阵盘灵气已满啦！",
                        added > 0 ? "Supplied " + added + " qi to the formation plate!" : "No spirit stones in bag or plate is full."), 150);
            }
            case "bind", "token" -> {
                if (plate.getCustomName().isBlank()) {
                    plate.setCustomName(owner.getGameProfile().getName() + "护宗大阵");
                }
                ItemStack token = findSectToken(companion, owner);
                if (token.isEmpty()) {
                    say(companion, AiLocale.tr(zh, "我背包和你手里都没找到宗门令牌，请先拿一块宗门令牌！", "No Sect Token found in my bag or your hands!"), 150);
                } else {
                    SectTokenItem.linkToCore(token, level, st.targetPos, plate.getCustomName(), owner.getGameProfile().getName(), false);
                    companion.swingAgentHand(InteractionHand.MAIN_HAND);
                    say(companion, AiLocale.tr(zh, "已将宗门令牌绑定到阵盘「" + plate.getCustomName() + "」（持有人：" + owner.getGameProfile().getName() + "）！", "Linked Sect Token to " + plate.getCustomName() + "!"), 160);
                }
            }
            case "on", "start", "activate" -> {
                if (plate.isActivated()) {
                    say(companion, AiLocale.tr(zh, "阵法已经处于开启状态啦！", "The formation is already active!"), 120);
                } else {
                    if (plate.getCustomName().isBlank()) {
                        plate.setCustomName(owner.getGameProfile().getName() + "护宗大阵");
                    }
                    linkNearbyFlags(level, plate);
                    if (plate.getCurrentQi() <= 0L) {
                        supplySpiritStonesToFormation(companion, plate, 1000L);
                    }
                    // CRITICAL SAFETY: Always pass human owner so owner is activationOwner and NEVER locked out!
                    FormationCorePlateBlockEntity.ActivationResult result = plate.tryActivate(owner);
                    String kind = result.kind().name();
                    if ("SUCCESS".equals(kind)) {
                        companion.swingAgentHand(InteractionHand.MAIN_HAND);
                        companion.triggerHappy(60);
                        level.sendParticles(ParticleTypes.HAPPY_VILLAGER, st.targetPos.getX() + 0.5, st.targetPos.getY() + 0.8, st.targetPos.getZ() + 0.5, 16, 0.5, 0.3, 0.5, 0.03);
                        say(companion, AiLocale.tr(zh,
                                "阵法已开启（阵主已设为 " + owner.getGameProfile().getName() + "，你和我都能自由进出）！",
                                "Formation activated with " + owner.getGameProfile().getName() + " as owner!"), 180);
                    } else if ("NO_QI".equals(kind)) {
                        say(companion, AiLocale.tr(zh, "阵盘灵气不足，给我几块灵石就能开阵！", "Formation plate has no Qi; give me spirit stones!"), 150);
                    } else if ("NO_FLAGS".equals(kind) || "TOO_FEW_FLAGS".equals(kind)) {
                        say(companion, AiLocale.tr(zh, "周围连接的阵旗数量不够，请多插几面阵旗！", "Not enough linked formation flags!"), 150);
                    } else if ("CONFLICT".equals(kind)) {
                        say(companion, AiLocale.tr(zh, "连接的阵旗类型互相冲突，请调整阵旗组合。", "Linked formation flags conflict with each other."), 150);
                    } else {
                        say(companion, AiLocale.tr(zh, "阵法启动失败（原因：" + kind + "）。", "Could not activate formation (" + kind + ")."), 150);
                    }
                }
            }
            default -> {
                String name = plate.getCustomName().isBlank() ? (zh ? "未命名阵盘" : "Unnamed") : plate.getCustomName();
                String status = plate.isActivated() ? (zh ? "已开启" : "ACTIVE") : (zh ? "未开启" : "INACTIVE");
                String type = plate.getActiveFormation() != null ? plate.getActiveFormation().name() : "-";
                say(companion, AiLocale.tr(zh,
                        "阵盘「" + name + "」：" + status + "，主阵=" + type + "，灵气 " + plate.getCurrentQi() + "/" + plate.getMaxQi(),
                        "Plate [" + name + "]: " + status + ", type=" + type + ", qi=" + plate.getCurrentQi() + "/" + plate.getMaxQi()), 180);
            }
        }
        companion.setTaskStatusText("");
        finish.run();
    }

    // -------------------------------------------------------------------------
    // 6. Consume Pill / Spirit Stone
    // -------------------------------------------------------------------------
    private static void handlePill(
            CompanionAgent companion,
            String arg,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            say(companion, AiLocale.tr(zh, "离线灵侍形态无法服用修仙丹药，接入大模型API后就能服丹修炼啦！", "Offline maid mode can't consume cultivation pills."), 140);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        Inventory inv = aiPlayer.getInventory();
        String query = arg.toLowerCase(Locale.ROOT).strip();
        int bestSlot = -1;
        int bestScore = 0;

        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) {
                continue;
            }
            ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
            if (key == null || !"xiaoxiang_cultivation".equals(key.getNamespace())) {
                continue;
            }
            String path = key.getPath().toLowerCase(Locale.ROOT);
            String display = stack.getHoverName().getString().toLowerCase(Locale.ROOT);
            boolean isPillOrStone = path.contains("pill") || path.contains("dan") || stack.getItem() instanceof SpiritStoneItem;
            if (!isPillOrStone) {
                continue;
            }
            int score = 10;
            if (!query.isEmpty()) {
                if (display.contains(query) || path.contains(query)) {
                    score = 120;
                } else {
                    continue;
                }
            } else {
                if (aiPlayer.getHealth() < aiPlayer.getMaxHealth() * 0.7f
                        && (path.contains("rejuvenation") || path.contains("heal") || path.contains("huichun"))) {
                    score = 100;
                } else if (path.contains("qi_gathering") || path.contains("cultivation")) {
                    score = 70;
                } else if (stack.getItem() instanceof SpiritStoneItem) {
                    score = 40;
                }
            }
            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }

        if (bestSlot < 0) {
            say(companion, AiLocale.tr(zh,
                    query.isEmpty() ? "我背包里暂时没有可服用的修仙丹药或灵石！" : "我背包里没找到「" + arg + "」！",
                    "No matching pill or spirit stone found in my bag!"), 140);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        ItemStack stack = inv.getItem(bestSlot);
        String name = stack.getHoverName().getString();
        ItemStack after = stack.finishUsingItem(level, aiPlayer);
        inv.setItem(bestSlot, after);
        CapabilityEvents.syncToClient(aiPlayer);
        level.playSound(null, aiPlayer.getX(), aiPlayer.getY(), aiPlayer.getZ(), SoundEvents.GENERIC_EAT, SoundSource.PLAYERS, 0.8f, 1.0f);
        say(companion, AiLocale.tr(zh, "已服下「" + name + "」，灵力充盈！", "Consumed " + name + "!"), 140);
        companion.triggerHappy(40);
        companion.setTaskStatusText("");
        finish.run();
    }

    // -------------------------------------------------------------------------
    // 7. Cast Spell
    // -------------------------------------------------------------------------
    private static void handleSpell(
            CompanionAgent companion,
            String arg,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        if (!(companion instanceof AiPlayerEntity aiPlayer)) {
            say(companion, AiLocale.tr(zh, "离线灵侍形态无法施放修仙法术，接入大模型API后就能施法御敌啦！", "Offline maid mode can't cast cultivation spells."), 140);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        CultivationCompanionGuards.ensureOriginInitialized(aiPlayer);
        CultivationData data = CultivationCapability.get((Player) aiPlayer).orElse(null);
        if (data == null) {
            finish.run();
            return;
        }
        if (data.getLearnedSpells().isEmpty()) {
            data.ensureSpellsForRealm();
        }
        Spell chosen = null;
        String query = arg.toLowerCase(Locale.ROOT).strip();
        if (!query.isEmpty()) {
            for (String id : data.getLearnedSpells()) {
                Spell sp = Spell.byId(id);
                if (sp == null || sp.type() != SpellType.ACTIVE) {
                    continue;
                }
                String name = sp.displayNameForRealm(data.getRealm()).getString().toLowerCase(Locale.ROOT);
                if (name.contains(query) || sp.id().toLowerCase(Locale.ROOT).contains(query)) {
                    chosen = sp;
                    break;
                }
            }
        }
        if (chosen == null) {
            chosen = XiaoxiangCombatBridge.pickCombatSpell(aiPlayer, data);
        }
        if (chosen == null) {
            say(companion, AiLocale.tr(zh, "我目前还没学会可施放的主动法术，或灵气不足～", "No castable active spell learned yet, or not enough Qi!"), 150);
            companion.setTaskStatusText("");
            finish.run();
            return;
        }

        // Aim at nearest hostile monster if one is nearby, else cast along look direction
        Monster nearest = level.getEntitiesOfClass(Monster.class, aiPlayer.getBoundingBox().inflate(18.0), LivingEntity::isAlive)
                .stream()
                .min(Comparator.comparingDouble(aiPlayer::distanceToSqr))
                .orElse(null);
        Vec3 dir;
        if (nearest != null) {
            aiPlayer.lookAtEntity(nearest);
            dir = nearest.getEyePosition().subtract(aiPlayer.getEyePosition()).normalize();
        } else {
            dir = aiPlayer.getLookAngle();
        }

        if (CastSpellPacket.tryExecutePlayerActiveSpell(aiPlayer, chosen, dir)) {
            aiPlayer.swingAgentHand(InteractionHand.MAIN_HAND);
            say(companion, AiLocale.tr(zh, "看招！「" + chosen.displayNameForRealm(data.getRealm()).getString() + "」！", "Cast " + chosen.displayNameForRealm(data.getRealm()).getString() + "!"), 130);
        } else {
            say(companion, AiLocale.tr(zh, "法术「" + chosen.displayNameForRealm(data.getRealm()).getString() + "」暂时无法施放（灵气不足或冷却中）。", "Could not cast spell right now."), 140);
        }
        companion.setTaskStatusText("");
        finish.run();
    }

    // -------------------------------------------------------------------------
    // 8. Auto-Build Alchemy / Refining Furnace
    // -------------------------------------------------------------------------
    private static void handleAutoBuild(
            CompanionAgent companion,
            String arg,
            int actionAge,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        boolean preferRefining = "refining".equalsIgnoreCase(arg);
        TaskState st = stateOf(companion);
        if (st.targetPos == null) {
            st.targetPos = preferRefining
                    ? findNearestBlockEntity(level, companion, RefiningCoreBlockEntity.class)
                    : findNearestBlockEntity(level, companion, AlchemyCoreBlockEntity.class);
            if (st.targetPos == null) {
                st.targetPos = preferRefining
                        ? findNearestBlockEntity(level, companion, AlchemyCoreBlockEntity.class)
                        : findNearestBlockEntity(level, companion, RefiningCoreBlockEntity.class);
            }
            if (st.targetPos == null) {
                say(companion, AiLocale.tr(zh, "附近 16 格内没找到炼丹核心或炼器核心！", "No Alchemy or Refining Core found nearby!"), 140);
                companion.setTaskStatusText("");
                finish.run();
                return;
            }
        }
        BlockEntity be = level.getBlockEntity(st.targetPos);
        boolean isAlchemy = be instanceof AlchemyCoreBlockEntity;
        boolean isRefining = be instanceof RefiningCoreBlockEntity;
        if (!isAlchemy && !isRefining) {
            companion.setTaskStatusText("");
            finish.run();
            return;
        }
        if (!approachBlock(companion, st.targetPos, actionAge, zh ? "前往炉芯自动搭建…" : "Walking to furnace core…", finish)) {
            return;
        }
        if (isAlchemy ? AlchemyFurnaceStructure.isComplete(level, st.targetPos) : RefiningFurnaceStructure.isComplete(level, st.targetPos)) {
            say(companion, AiLocale.tr(zh, "这座炉子已经搭建完整啦！", "This furnace is already complete!"), 120);
        } else {
            int placed = tryAutoCompleteFurnace(companion, level, st.targetPos, isAlchemy);
            boolean complete = isAlchemy ? AlchemyFurnaceStructure.isComplete(level, st.targetPos) : RefiningFurnaceStructure.isComplete(level, st.targetPos);
            if (complete) {
                companion.triggerHappy(60);
                level.sendParticles(ParticleTypes.HAPPY_VILLAGER, st.targetPos.getX() + 0.5, st.targetPos.getY() + 1.0, st.targetPos.getZ() + 0.5, 20, 0.8, 0.5, 0.8, 0.04);
                say(companion, AiLocale.tr(zh, "搞定！已自动补全" + (isAlchemy ? "炼丹炉" : "炼器炉") + "（放置 " + placed + " 块）！", "Furnace auto-build complete!"), 160);
            } else {
                say(companion, AiLocale.tr(zh, "已放置 " + placed + " 块，背包缺少剩余搭建材料或有方块阻挡。", "Placed " + placed + " blocks, missing remaining materials or obstructed."), 160);
            }
        }
        companion.setTaskStatusText("");
        finish.run();
    }

    // -------------------------------------------------------------------------
    // 9. Inspect Cultivation Status
    // -------------------------------------------------------------------------
    private static void handleInspect(
            CompanionAgent companion,
            ServerLevel level,
            ServerPlayer owner,
            Runnable finish) {
        boolean zh = companion.prefersChinese();
        List<String> lines = XiaoxiangSensoryBridge.collectCultivationLines(companion, zh);
        String msg = lines.isEmpty()
                ? AiLocale.tr(zh, "暂时读取不到修仙信息。", "Unable to read cultivation info.")
                : String.join(" | ", lines.subList(0, Math.min(2, lines.size())));
        say(companion, msg, 180);
        if (owner != null) {
            for (String line : lines) {
                owner.sendSystemMessage(net.minecraft.network.chat.Component.literal("[" + companion.asEntity().getName().getString() + "] " + line));
            }
        }
        companion.setTaskStatusText("");
        finish.run();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private static boolean approachBlock(
            CompanionAgent companion,
            BlockPos target,
            int actionAge,
            String statusText,
            Runnable finish) {
        companion.setTaskStatusText(statusText);
        Vec3 center = Vec3.atCenterOf(target);
        companion.lookAtPos(center.x, center.y, center.z);
        if (companion.asEntity().getEyePosition().distanceToSqr(center) <= REACH_DIST_SQ) {
            companion.stopMoving();
            return true;
        }
        if (actionAge > PATH_TIMEOUT_TICKS) {
            say(companion, AiLocale.tr(companion.prefersChinese(), "走不到目标位置，路径可能被挡住了。", "Couldn't reach the target block."), 130);
            companion.setTaskStatusText("");
            finish.run();
            return false;
        }
        if (actionAge % 10 == 0) {
            companion.moveToward(center.x, target.getY(), center.z, 1.05);
        }
        return false;
    }

    private static <T extends BlockEntity> BlockPos findNearestBlockEntity(
            ServerLevel level,
            CompanionAgent companion,
            Class<T> type) {
        BlockPos pointed = companion.pointedBlockPos();
        if (pointed != null && level.isLoaded(pointed) && type.isInstance(level.getBlockEntity(pointed))) {
            return pointed.immutable();
        }
        BlockPos origin = companion.asEntity().blockPosition();
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-SEARCH_RADIUS_XZ, -SEARCH_RADIUS_Y, -SEARCH_RADIUS_XZ),
                origin.offset(SEARCH_RADIUS_XZ, SEARCH_RADIUS_Y, SEARCH_RADIUS_XZ))) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            BlockEntity be = level.getBlockEntity(pos);
            if (!type.isInstance(be)) {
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

    private record AlchemyCollectResult(int totalCount, int depositedToChest, String summary) {}

    private static AlchemyCollectResult collectAlchemyOutputs(
            CompanionAgent companion, AlchemyCoreBlockEntity core, List<NearbyStorage> nearbyStorages) {
        SimpleContainer io = core.getIoContainer();
        int count = 0;
        int toChest = 0;
        Map<String, Integer> countsByName = new LinkedHashMap<>();
        for (int slot = 6; slot < 12; slot++) {
            ItemStack out = io.getItem(slot);
            if (out.isEmpty()) {
                continue;
            }
            int taken = out.getCount();
            String name = out.getHoverName().getString();
            ItemStack copy = out.copy();
            io.setItem(slot, ItemStack.EMPTY);

            // If companion bag has < 2 free slots, store overflow finished pills cleanly in nearby chests
            int freeSlots = countFreeMainSlots(companion);
            if (freeSlots < 2 && !nearbyStorages.isEmpty()) {
                ItemStack leftover = insertIntoNearbyStorages(nearbyStorages, copy);
                int stored = taken - leftover.getCount();
                toChest += stored;
                if (!leftover.isEmpty()) {
                    companion.addOrDropItem(leftover);
                }
            } else {
                companion.addOrDropItem(copy);
            }
            countsByName.merge(name, taken, Integer::sum);
            count += taken;
        }
        if (count > 0) {
            io.setChanged();
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> e : countsByName.entrySet()) {
            parts.add(e.getKey() + "×" + e.getValue());
        }
        String summary = parts.isEmpty() ? (count + " 颗丹药") : String.join("、", parts);
        return new AlchemyCollectResult(count, toChest, summary);
    }

    private static int countFreeMainSlots(CompanionAgent companion) {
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

    private static long supplySpiritStonesToAlchemy(
            CompanionAgent companion, AlchemyCoreBlockEntity core, List<NearbyStorage> nearbyStorages, long targetQi) {
        Container inv = companion.storageInventory();
        int size = Math.min(companion.mainInventorySize(), inv.getContainerSize());
        long added = 0L;
        for (int i = 0; i < size && core.getCurrentQi() < targetQi; i++) {
            ItemStack stack = inv.getItem(i);
            if (!(stack.getItem() instanceof SpiritStoneItem stone) || stack.isEmpty()) {
                continue;
            }
            while (!stack.isEmpty() && core.getCurrentQi() < targetQi && core.getCurrentQi() < core.getMaxQi()) {
                long gained = core.addQi(stone.qiAmount());
                if (gained <= 0L) {
                    break;
                }
                stack.shrink(1);
                added += gained;
            }
            if (stack.isEmpty()) {
                inv.setItem(i, ItemStack.EMPTY);
            }
        }
        // Pull spirit stones from nearby chests if still below targetQi
        for (NearbyStorage storage : nearbyStorages) {
            if (core.getCurrentQi() >= targetQi || core.getCurrentQi() >= core.getMaxQi()) {
                break;
            }
            added += storage.supplySpiritStones(core, targetQi);
        }
        return added;
    }

    private static long supplySpiritStonesToFormation(CompanionAgent companion, FormationCorePlateBlockEntity plate, long targetQi) {
        Container inv = companion.storageInventory();
        int size = Math.min(companion.mainInventorySize(), inv.getContainerSize());
        long added = 0L;
        for (int i = 0; i < size && plate.getCurrentQi() < targetQi; i++) {
            ItemStack stack = inv.getItem(i);
            if (!(stack.getItem() instanceof SpiritStoneItem stone) || stack.isEmpty()) {
                continue;
            }
            while (!stack.isEmpty() && plate.getCurrentQi() < targetQi && plate.getCurrentQi() < plate.getMaxQi()) {
                long gained = plate.addQi(stone.qiAmount());
                if (gained <= 0L) {
                    break;
                }
                stack.shrink(1);
                added += gained;
            }
            if (stack.isEmpty()) {
                inv.setItem(i, ItemStack.EMPTY);
            }
        }
        return added;
    }

    private static AlchemyRecipe findMatchingInputRecipe(ServerLevel level, SimpleContainer io) {
        for (AlchemyRecipe r : AlchemyRecipes.all(level)) {
            if (r.matchesIngredients(io, 6)) {
                return r;
            }
        }
        return null;
    }

    private static AlchemyRecipe chooseAlchemyRecipe(
            ServerLevel level, CompanionAgent companion, List<NearbyStorage> nearbyStorages, String query) {
        String norm = query == null ? "" : query.toLowerCase(Locale.ROOT).strip();
        for (AlchemyRecipe r : AlchemyRecipes.all(level)) {
            if (!norm.isEmpty()) {
                String name = r.displayName().getString().toLowerCase(Locale.ROOT);
                if (!name.contains(norm) && !r.id().toLowerCase(Locale.ROOT).contains(norm)) {
                    continue;
                }
            }
            if (countAvailableBatches(companion, nearbyStorages, r) >= 1) {
                return r;
            }
        }
        return null;
    }

    private static int countAvailableBatches(
            CompanionAgent companion, List<NearbyStorage> nearbyStorages, AlchemyRecipe recipe) {
        if (recipe.ingredientList().isEmpty()) {
            return 0;
        }
        Container inv = companion.storageInventory();
        int size = Math.min(companion.mainInventorySize(), inv.getContainerSize());
        int maxBatches = 6;
        // Track exact slot usage per batch step so overlapping ingredient predicates never double-count
        int[] bagUsed = new int[size];
        int[][] chestUsed = new int[nearbyStorages.size()][];
        for (int c = 0; c < nearbyStorages.size(); c++) {
            chestUsed[c] = new int[nearbyStorages.get(c).slotCount()];
        }
        int batches = 0;
        for (int b = 0; b < maxBatches; b++) {
            boolean ok = true;
            for (AlchemyRecipe.IngredientEntry entry : recipe.ingredientList()) {
                int need = entry.count();
                for (int i = 0; i < size && need > 0; i++) {
                    ItemStack s = inv.getItem(i);
                    int avail = s.getCount() - bagUsed[i];
                    if (avail <= 0 || !entry.test(s)) {
                        continue;
                    }
                    int take = Math.min(avail, need);
                    bagUsed[i] += take;
                    need -= take;
                }
                for (int c = 0; c < nearbyStorages.size() && need > 0; c++) {
                    NearbyStorage storage = nearbyStorages.get(c);
                    int slots = storage.slotCount();
                    for (int sIdx = 0; sIdx < slots && need > 0; sIdx++) {
                        ItemStack s = storage.peekSlot(sIdx);
                        int avail = s.getCount() - chestUsed[c][sIdx];
                        if (avail <= 0 || !entry.test(s)) {
                            continue;
                        }
                        int take = Math.min(avail, need);
                        chestUsed[c][sIdx] += take;
                        need -= take;
                    }
                }
                if (need > 0) {
                    ok = false;
                    break;
                }
            }
            if (!ok) {
                break;
            }
            batches++;
        }
        return batches;
    }

    /**
     * Loads ingredients for {@code batchCount} pills from companion bag first, then nearby chests.
     * Returns number of items pulled from nearby chests, or -1 if loading failed.
     */
    private static int loadIngredientsIntoFurnace(
            CompanionAgent companion,
            List<NearbyStorage> nearbyStorages,
            SimpleContainer io,
            AlchemyRecipe recipe,
            int batchCount) {
        Container inv = companion.storageInventory();
        int size = Math.min(companion.mainInventorySize(), inv.getContainerSize());
        int pulledFromChest = 0;
        for (AlchemyRecipe.IngredientEntry entry : recipe.ingredientList()) {
            int need = entry.count() * Math.max(1, batchCount);
            // 1. Pull from companion bag first
            for (int i = 0; i < size && need > 0; i++) {
                ItemStack s = inv.getItem(i);
                if (s.isEmpty() || !entry.test(s)) {
                    continue;
                }
                int take = Math.min(s.getCount(), need);
                ItemStack moving = s.split(take);
                if (!insertIntoInputSlots(io, moving)) {
                    companion.addOrDropItem(moving);
                    return -1;
                }
                if (s.isEmpty()) {
                    inv.setItem(i, ItemStack.EMPTY);
                }
                need -= take;
            }
            // 2. Top up remaining ingredients from nearby chests/barrels
            for (NearbyStorage storage : nearbyStorages) {
                if (need <= 0) {
                    break;
                }
                List<ItemStack> extracted = storage.extractMatching(entry::test, need);
                for (ItemStack moving : extracted) {
                    int movedCount = moving.getCount();
                    if (!insertIntoInputSlots(io, moving)) {
                        companion.addOrDropItem(moving);
                        return -1;
                    }
                    need -= movedCount;
                    pulledFromChest += movedCount;
                }
            }
            if (need > 0) {
                return -1;
            }
        }
        io.setChanged();
        return pulledFromChest;
    }

    private static List<NearbyStorage> findNearbyStorages(ServerLevel level, BlockPos origin, int radius) {
        List<NearbyStorage> result = new ArrayList<>();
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
                    || be instanceof BeaconBlockEntity) {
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
                    result.add(new ContainerNearbyStorage(combined, imm));
                    continue;
                }
            }
            if (be instanceof Container c && c.getContainerSize() >= 9 && seenBacking.add(c)) {
                result.add(new ContainerNearbyStorage(c, imm));
                continue;
            }
            IItemHandler handler = be.getCapability(ForgeCapabilities.ITEM_HANDLER, null).resolve().orElse(null);
            if (handler != null && handler.getSlots() >= 9 && seenBacking.add(handler)) {
                result.add(new ItemHandlerNearbyStorage(handler, be));
            }
        }
        return result;
    }

    private static ItemStack insertIntoNearbyStorages(List<NearbyStorage> storages, ItemStack stack) {
        ItemStack rem = stack.copy();
        for (NearbyStorage s : storages) {
            if (rem.isEmpty()) {
                break;
            }
            rem = s.insertItem(rem);
        }
        return rem;
    }

    private interface NearbyStorage {
        int slotCount();

        ItemStack peekSlot(int slot);

        List<ItemStack> extractMatching(Predicate<ItemStack> matcher, int maxCount);

        long supplySpiritStones(AlchemyCoreBlockEntity core, long targetQi);

        ItemStack insertItem(ItemStack stack);
    }

    private static final class ContainerNearbyStorage implements NearbyStorage {
        private final Container container;
        private final BlockPos pos;

        private ContainerNearbyStorage(Container container, BlockPos pos) {
            this.container = container;
            this.pos = pos;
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
        public long supplySpiritStones(AlchemyCoreBlockEntity core, long targetQi) {
            long added = 0L;
            boolean changed = false;
            for (int i = 0; i < container.getContainerSize() && core.getCurrentQi() < targetQi; i++) {
                ItemStack stack = container.getItem(i);
                if (stack.isEmpty() || !(stack.getItem() instanceof SpiritStoneItem stone)) {
                    continue;
                }
                while (!stack.isEmpty() && core.getCurrentQi() < targetQi && core.getCurrentQi() < core.getMaxQi()) {
                    long gained = core.addQi(stone.qiAmount());
                    if (gained <= 0L) {
                        break;
                    }
                    stack.shrink(1);
                    added += gained;
                    changed = true;
                }
                if (stack.isEmpty()) {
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

    private static final class ItemHandlerNearbyStorage implements NearbyStorage {
        private final IItemHandler handler;
        private final BlockEntity ownerBe;

        private ItemHandlerNearbyStorage(IItemHandler handler, BlockEntity ownerBe) {
            this.handler = handler;
            this.ownerBe = ownerBe;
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
        public long supplySpiritStones(AlchemyCoreBlockEntity core, long targetQi) {
            long added = 0L;
            boolean changed = false;
            for (int i = 0; i < handler.getSlots() && core.getCurrentQi() < targetQi; i++) {
                ItemStack stack = handler.getStackInSlot(i);
                if (stack.isEmpty() || !(stack.getItem() instanceof SpiritStoneItem stone)) {
                    continue;
                }
                while (core.getCurrentQi() < targetQi && core.getCurrentQi() < core.getMaxQi()) {
                    ItemStack cur = handler.getStackInSlot(i);
                    if (cur.isEmpty() || !(cur.getItem() instanceof SpiritStoneItem curStone)) {
                        break;
                    }
                    ItemStack one = handler.extractItem(i, 1, false);
                    if (one.isEmpty()) {
                        break;
                    }
                    long gained = core.addQi(curStone.qiAmount());
                    if (gained <= 0L) {
                        handler.insertItem(i, one, false);
                        break;
                    }
                    added += gained;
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

    private static boolean insertIntoInputSlots(SimpleContainer io, ItemStack moving) {
        for (int slot = 0; slot < 6 && !moving.isEmpty(); slot++) {
            ItemStack cur = io.getItem(slot);
            if (!cur.isEmpty() && ItemStack.isSameItemSameTags(cur, moving) && cur.getCount() < cur.getMaxStackSize()) {
                int add = Math.min(moving.getCount(), cur.getMaxStackSize() - cur.getCount());
                cur.grow(add);
                moving.shrink(add);
            }
        }
        for (int slot = 0; slot < 6 && !moving.isEmpty(); slot++) {
            if (io.getItem(slot).isEmpty()) {
                io.setItem(slot, moving.copy());
                moving.setCount(0);
                return true;
            }
        }
        return moving.isEmpty();
    }

    private static void depositTalismanMaterials(AiPlayerEntity aiPlayer, TalismanTableBlockEntity table) {
        Inventory inv = aiPlayer.getInventory();
        Item paper = ModItems.TALISMAN_PAPER.get();
        Item cinnabar = ModItems.CINNABAR.get();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) {
                continue;
            }
            if (table.paperCount() < 16 && s.is(paper)) {
                table.depositPaper(s);
                if (s.isEmpty()) {
                    inv.setItem(i, ItemStack.EMPTY);
                }
            } else if (table.cinnabarCount() < 16 && s.is(cinnabar)) {
                table.depositCinnabar(s);
                if (s.isEmpty()) {
                    inv.setItem(i, ItemStack.EMPTY);
                }
            } else if (table.getBrushStack().isEmpty() && s.getItem() instanceof TalismanBrushItem
                    && s.isDamageableItem() && s.getDamageValue() < s.getMaxDamage()) {
                table.getBrushContainer().setItem(0, s.split(1));
                if (s.isEmpty()) {
                    inv.setItem(i, ItemStack.EMPTY);
                }
            }
        }
    }

    private static ResourceLocation resolveTalismanGlyph(String arg) {
        String key = arg == null ? "" : arg.toLowerCase(Locale.ROOT).strip();
        if (key.contains("lightning") || key.contains("雷")) {
            return TalismanGlyphCatalog.LIGHTNING_ARC;
        }
        if (key.contains("ice") || key.contains("冰") || key.contains("剑")) {
            return TalismanGlyphCatalog.ICE_SWORD;
        }
        if (key.contains("regen") || key.contains("回春") || key.contains("疗")) {
            return TalismanGlyphCatalog.REGENERATION;
        }
        if (key.contains("swift") || key.contains("神行") || key.contains("速")) {
            return TalismanGlyphCatalog.SWIFTNESS;
        }
        if (key.contains("explo") || key.contains("爆")) {
            return TalismanGlyphCatalog.EXPLOSION;
        }
        if (key.contains("shield") || key.contains("盾") || key.contains("护")) {
            return TalismanGlyphCatalog.FIRE_LOTUS_SHIELD;
        }
        return TalismanGlyphCatalog.FIREBALL;
    }

    private static String glyphLabel(ResourceLocation glyph) {
        if (glyph.equals(TalismanGlyphCatalog.LIGHTNING_ARC)) return "雷弧符";
        if (glyph.equals(TalismanGlyphCatalog.ICE_SWORD)) return "冰剑符";
        if (glyph.equals(TalismanGlyphCatalog.REGENERATION)) return "回春符";
        if (glyph.equals(TalismanGlyphCatalog.SWIFTNESS)) return "神行符";
        if (glyph.equals(TalismanGlyphCatalog.EXPLOSION)) return "爆裂符";
        if (glyph.equals(TalismanGlyphCatalog.FIRE_LOTUS_SHIELD)) return "火莲护盾符";
        return "火球符";
    }

    private static BlockPos tryPlaceFormationPlate(CompanionAgent companion, ServerLevel level) {
        Container inv = companion.storageInventory();
        int size = Math.min(companion.mainInventorySize(), inv.getContainerSize());
        for (int i = 0; i < size; i++) {
            ItemStack s = inv.getItem(i);
            if (!(s.getItem() instanceof BlockItem bi) || !(bi.getBlock() instanceof FormationCorePlateBlock)) {
                continue;
            }
            BlockPos base = companion.asEntity().blockPosition();
            BlockPos[] candidates = new BlockPos[]{
                    base.north(), base.south(), base.east(), base.west(), base
            };
            for (BlockPos pos : candidates) {
                if (level.getBlockState(pos).isAir() && !level.getBlockState(pos.below()).isAir()) {
                    if (level.setBlock(pos, bi.getBlock().defaultBlockState(), 3)) {
                        s.shrink(1);
                        if (s.isEmpty()) {
                            inv.setItem(i, ItemStack.EMPTY);
                        }
                        return pos.immutable();
                    }
                }
            }
        }
        return null;
    }

    private static int placeAndLinkFlagsFromBag(CompanionAgent companion, ServerLevel level, FormationCorePlateBlockEntity plate) {
        Container inv = companion.storageInventory();
        int size = Math.min(companion.mainInventorySize(), inv.getContainerSize());
        BlockPos corePos = plate.getBlockPos();
        BlockPos[] offsets = new BlockPos[]{
                corePos.offset(2, 0, 0), corePos.offset(-2, 0, 0),
                corePos.offset(0, 0, 2), corePos.offset(0, 0, -2),
                corePos.offset(2, 0, 2), corePos.offset(-2, 0, -2)
        };
        int placed = 0;
        int idx = 0;
        for (int i = 0; i < size && idx < offsets.length; i++) {
            ItemStack s = inv.getItem(i);
            if (!(s.getItem() instanceof BlockItem bi) || !(bi.getBlock() instanceof FormationFlagBlock flagBlock)) {
                continue;
            }
            while (!s.isEmpty() && idx < offsets.length) {
                BlockPos pos = offsets[idx++];
                if (!level.getBlockState(pos).isAir() || level.getBlockState(pos.below()).isAir()) {
                    continue;
                }
                if (level.setBlock(pos, flagBlock.defaultBlockState(), 3)) {
                    s.shrink(1);
                    plate.linkFlag(pos, flagBlock);
                    placed++;
                }
            }
            if (s.isEmpty()) {
                inv.setItem(i, ItemStack.EMPTY);
            }
        }
        return placed;
    }

    private static int linkNearbyFlags(ServerLevel level, FormationCorePlateBlockEntity plate) {
        BlockPos corePos = plate.getBlockPos();
        int linked = 0;
        for (BlockPos pos : BlockPos.betweenClosed(corePos.offset(-6, -2, -6), corePos.offset(6, 2, 6))) {
            Block b = level.getBlockState(pos).getBlock();
            if (b instanceof FormationFlagBlock flag) {
                FormationCorePlateBlockEntity.LinkFlagResult res = plate.linkFlag(pos.immutable(), flag);
                if ("SUCCESS".equals(res.name())) {
                    linked++;
                }
            }
        }
        return linked;
    }

    private static ItemStack findSectToken(CompanionAgent companion, ServerPlayer owner) {
        Container inv = companion.storageInventory();
        int size = Math.min(companion.mainInventorySize(), inv.getContainerSize());
        for (int i = 0; i < size; i++) {
            ItemStack s = inv.getItem(i);
            if (s.getItem() instanceof SectTokenItem) {
                return s;
            }
        }
        if (owner != null) {
            if (owner.getMainHandItem().getItem() instanceof SectTokenItem) {
                return owner.getMainHandItem();
            }
            if (owner.getOffhandItem().getItem() instanceof SectTokenItem) {
                return owner.getOffhandItem();
            }
        }
        return ItemStack.EMPTY;
    }

    static int tryAutoCompleteFurnace(CompanionAgent companion, ServerLevel level, BlockPos corePos, boolean alchemy) {
        Container inv = companion.storageInventory();
        int size = Math.min(companion.mainInventorySize(), inv.getContainerSize());
        int placed = 0;
        if (alchemy) {
            for (var missing : AlchemyFurnaceStructure.missingBlocks(level, corePos)) {
                if (!level.getBlockState(missing.pos()).isAir()) {
                    continue;
                }
                int slot = findMatchingBlockSlot(inv, size, missing.expected());
                if (slot < 0) {
                    continue;
                }
                if (level.setBlockAndUpdate(missing.pos(), missing.displayState())) {
                    ItemStack st = inv.getItem(slot);
                    st.shrink(1);
                    if (st.isEmpty()) {
                        inv.setItem(slot, ItemStack.EMPTY);
                    }
                    placed++;
                }
            }
        } else {
            for (var missing : RefiningFurnaceStructure.missingBlocks(level, corePos)) {
                if (!level.getBlockState(missing.pos()).isAir()) {
                    continue;
                }
                int slot = findMatchingBlockSlot(inv, size, missing.expected());
                if (slot < 0) {
                    continue;
                }
                if (level.setBlockAndUpdate(missing.pos(), missing.displayState())) {
                    ItemStack st = inv.getItem(slot);
                    st.shrink(1);
                    if (st.isEmpty()) {
                        inv.setItem(slot, ItemStack.EMPTY);
                    }
                    placed++;
                }
            }
        }
        return placed;
    }

    private static int findMatchingBlockSlot(Container inv, int size, Block expected) {
        for (int i = 0; i < size; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) {
                continue;
            }
            Block b = Block.byItem(s.getItem());
            if (BlockVariantMatcher.matches(b.defaultBlockState(), expected)) {
                return i;
            }
        }
        return -1;
    }

    // -------------------------------------------------------------------------
    // Cushion, Ambient Qi & Breakthrough Helpers
    // -------------------------------------------------------------------------
    public static boolean isSeatedOnValidCushion(AiPlayerEntity aiPlayer, ServerLevel level) {
        if (aiPlayer == null || level == null) {
            return false;
        }
        if (aiPlayer.getVehicle() instanceof SeatEntity seat) {
            return level.getBlockState(seat.cushionPosition()).getBlock() instanceof CushionBlock;
        }
        return false;
    }

    public static String describeQiLevel(double orbsPerSec) {
        if (orbsPerSec >= 25.0) return "极浓";
        if (orbsPerSec >= 12.0) return "浓郁";
        if (orbsPerSec >= 5.0) return "充沛";
        if (orbsPerSec >= 1.5) return "温和";
        return "稀薄";
    }

    public static BlockPos findBestQiCushion(
            ServerLevel level, BlockPos origin, AiPlayerEntity seeker, int radiusXZ, int radiusY) {
        List<BlockPos> candidates = new ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(
                origin.offset(-radiusXZ, -radiusY, -radiusXZ),
                origin.offset(radiusXZ, radiusY, radiusXZ))) {
            if (!level.isLoaded(pos)) {
                continue;
            }
            if (!(level.getBlockState(pos).getBlock() instanceof CushionBlock)) {
                continue;
            }
            if (!isUnoccupiedCushion(level, pos, seeker)) {
                continue;
            }
            candidates.add(pos.immutable());
            if (candidates.size() >= 12) {
                break;
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        if (candidates.size() == 1) {
            return candidates.get(0);
        }
        BlockPos best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (BlockPos pos : candidates) {
            double qi = NaturalQiSpawner.localReading(level, pos).orbsPerSecond();
            double dist = Math.sqrt(pos.distSqr(origin));
            double score = qi - dist * 0.15;
            if (score > bestScore) {
                bestScore = score;
                best = pos;
            }
        }
        return best;
    }

    private static boolean isUnoccupiedCushion(ServerLevel level, BlockPos pos, AiPlayerEntity seeker) {
        if (!level.isLoaded(pos) || !(level.getBlockState(pos).getBlock() instanceof CushionBlock)) {
            return false;
        }
        List<SeatEntity> seats = level.getEntitiesOfClass(SeatEntity.class, new AABB(pos).inflate(0.5));
        for (SeatEntity seat : seats) {
            if (!seat.cushionPosition().equals(pos)) {
                continue;
            }
            for (var passenger : seat.getPassengers()) {
                if (passenger != seeker) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean mountCushion(AiPlayerEntity aiPlayer, ServerLevel level, BlockPos cushionPos) {
        if (!isUnoccupiedCushion(level, cushionPos, aiPlayer)) {
            return false;
        }
        if (aiPlayer.getVehicle() instanceof SeatEntity existingSeat) {
            if (existingSeat.cushionPosition().equals(cushionPos)) {
                return true;
            }
            aiPlayer.stopRiding();
        }
        SeatEntity seat = new SeatEntity(level, cushionPos);
        if (!level.addFreshEntity(seat)) {
            return false;
        }
        aiPlayer.stopMoving();
        boolean mounted = aiPlayer.startRiding(seat, true);
        if (!mounted) {
            seat.discard();
            return false;
        }
        CultivationCapability.get((Player) aiPlayer).ifPresent(data -> {
            if (!data.isMeditating()) {
                data.setMeditating(true);
                CapabilityEvents.syncToClient(aiPlayer);
            }
        });
        aiPlayer.setAnimState(AiGirlAnimState.SITTING);
        return true;
    }

    private static BlockPos tryPlaceCushionFromBag(AiPlayerEntity aiPlayer, ServerLevel level, ServerPlayer owner) {
        Inventory inv = aiPlayer.getInventory();
        int bagSlot = -1;
        BlockItem cushionItem = null;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.getItem() instanceof BlockItem bi && bi.getBlock() instanceof CushionBlock) {
                bagSlot = i;
                cushionItem = bi;
                break;
            }
        }
        if (bagSlot < 0 || cushionItem == null) {
            return null;
        }
        BlockPos anchor = owner != null && owner.level() == level ? owner.blockPosition() : aiPlayer.blockPosition();
        BlockPos bestPos = null;
        double bestQi = Double.NEGATIVE_INFINITY;
        for (BlockPos pos : BlockPos.betweenClosed(anchor.offset(-4, -1, -4), anchor.offset(4, 1, 4))) {
            if (!level.isLoaded(pos) || !level.getBlockState(pos).isAir()) {
                continue;
            }
            if (!level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP)) {
                continue;
            }
            if (!level.getBlockState(pos.above()).isAir()) {
                continue;
            }
            if (pos.distSqr(anchor) < 2.0) {
                continue;
            }
            double qi = NaturalQiSpawner.localReading(level, pos).orbsPerSecond();
            if (qi > bestQi) {
                bestQi = qi;
                bestPos = pos.immutable();
            }
        }
        if (bestPos != null && level.setBlock(bestPos, cushionItem.getBlock().defaultBlockState(), 3)) {
            ItemStack s = inv.getItem(bagSlot);
            s.shrink(1);
            if (s.isEmpty()) {
                inv.setItem(bagSlot, ItemStack.EMPTY);
            }
            return bestPos;
        }
        return null;
    }

    private static BlockPos findHighestQiSpotNearby(ServerLevel level, BlockPos origin, AiPlayerEntity aiPlayer) {
        double currentQi = NaturalQiSpawner.localReading(level, origin).orbsPerSecond();
        BlockPos best = null;
        double bestQi = currentQi + 2.0;
        int[][] offsets = {
                {5, 0}, {-5, 0}, {0, 5}, {0, -5},
                {5, 5}, {-5, 5}, {5, -5}, {-5, -5},
                {9, 0}, {-9, 0}, {0, 9}, {0, -9}
        };
        for (int[] off : offsets) {
            BlockPos base = origin.offset(off[0], 0, off[1]);
            BlockPos stand = findStandableNearY(level, base);
            if (stand == null) {
                continue;
            }
            double qi = NaturalQiSpawner.localReading(level, stand).orbsPerSecond();
            if (qi > bestQi) {
                bestQi = qi;
                best = stand;
            }
        }
        return best;
    }

    private static BlockPos findStandableNearY(ServerLevel level, BlockPos base) {
        for (int dy = 2; dy >= -2; dy--) {
            BlockPos p = base.offset(0, dy, 0);
            if (!level.isLoaded(p)) {
                continue;
            }
            if (level.getBlockState(p).isAir()
                    && level.getBlockState(p.above()).isAir()
                    && level.getBlockState(p.below()).isFaceSturdy(level, p.below(), Direction.UP)) {
                return p.immutable();
            }
        }
        return null;
    }

    public static boolean isHiddenRootLocked(CultivationData data) {
        return data != null
                && data.getRealm() == Realm.MORTAL
                && BreakthroughChance.column(data) == 6
                && BreakthroughChance.total(data) <= 0.0
                && data.progression().pills() == 0;
    }

    public static String recommendedBreakthroughPillName(CultivationData data) {
        if (data == null) {
            return "";
        }
        String pillId = BreakthroughChance.pillId(data);
        if (pillId == null || pillId.isBlank()) {
            return "";
        }
        Item item = ForgeRegistries.ITEMS.getValue(new ResourceLocation("xiaoxiang_cultivation", pillId));
        if (item != null) {
            return item.getDescription().getString();
        }
        return switch (pillId) {
            case "qi_gathering_pill" -> "聚气丹";
            case "zhuji_dan" -> "筑基丹";
            case "jiedan_pill" -> "结丹丸";
            default -> pillId;
        };
    }

    public static String describeBreakthroughBlocker(AiPlayerEntity aiPlayer, CultivationData data) {
        if (aiPlayer == null || data == null) {
            return "";
        }
        if (isHiddenRootLocked(data)) {
            return "天道隐灵根未启灵：需先服一颗「聚气丹」";
        }
        String ceiling = data.worldCeilingMessageKey();
        if (ceiling != null && !ceiling.isBlank()) {
            return Component.translatable(ceiling).getString();
        }
        if (!BreakthroughAdmission.ready((Player) aiPlayer, data)) {
            Component req = BreakthroughAdmission.requirementText((Player) aiPlayer, data);
            return req != null ? "缺少破境条件：" + req.getString() : "缺少突破丹药或破境材料";
        }
        return "";
    }

    /**
     * Smart autonomous breakthrough check:
     * - Auto-consumes matching breakthrough/preparation pills from backpack when available
     * - Automatically initiates breakthrough when cultivation is full & safe (resuming cushion meditation afterward)
     * - Notifies owner once (with cooldown) if hidden-root locked or missing required materials
     */
    public static boolean tryAutoBreakthrough(
            AiPlayerEntity aiPlayer,
            CultivationData data,
            ServerLevel level,
            ServerPlayer owner,
            boolean fromMeditation) {
        if (aiPlayer == null || data == null || level == null || !aiPlayer.isAlive()
                || !data.canBreakthrough() || data.isInTribulation()
                || BreakthroughAnimationHandler.pending(data) || data.isSoulState()) {
            return false;
        }
        int nowTick = level.getServer().getTickCount();
        UUID id = aiPlayer.getUUID();
        if (nowTick < AUTO_BT_COOLDOWN_TICK.getOrDefault(id, 0)) {
            return false;
        }
        // Wait if hostile monsters are nearby
        List<Monster> nearby = level.getEntitiesOfClass(
                Monster.class, aiPlayer.getBoundingBox().inflate(8.0), LivingEntity::isAlive);
        if (!nearby.isEmpty()) {
            return false;
        }

        ServerPlayer notifyOwner = owner != null ? owner : resolveHumanOwner(aiPlayer);
        // Auto-consume preparation / ticket pills from bag first
        autoConsumePreparationPills(aiPlayer, data, notifyOwner, 80.0);

        String blocker = describeBreakthroughBlocker(aiPlayer, data);
        if (!blocker.isEmpty()) {
            if (nowTick >= AUTO_BT_REMINDER_TICK.getOrDefault(id, 0)) {
                AUTO_BT_REMINDER_TICK.put(id, nowTick + 2400);
                if (notifyOwner != null) {
                    notifyOwner.sendSystemMessage(Component.literal(
                            "[AI修仙] 「" + aiPlayer.getName().getString() + "」修为已满，但" + blocker + "（放入背包后会自动服用并突破）。")
                            .withStyle(ChatFormatting.YELLOW));
                }
            }
            return false;
        }

        double chance = BreakthroughChance.displayTotal(data);
        boolean isMinor = data.getRealm() == Realm.MORTAL
                || (data.getRealm() == Realm.QI_REFINING && data.getQiLayer() < 13L);
        if (isMinor) {
            // Minor breakthroughs (Mortal -> Qi Refining, Qi Refining 1..12) have no deadly tribulation:
            // auto-attempt when chance >= 20% OR while actively meditating (safely builds +5% pity on fail)
            if (chance <= 0.0 || (!fromMeditation && chance < 20.0)) {
                return false;
            }
        } else {
            // Major realm tribulation (Foundation/Golden Core/etc.): auto-attempt only at >= 60% odds
            if (chance < 60.0) {
                if (nowTick >= AUTO_BT_REMINDER_TICK.getOrDefault(id, 0)) {
                    AUTO_BT_REMINDER_TICK.put(id, nowTick + 2400);
                    String pillName = recommendedBreakthroughPillName(data);
                    if (notifyOwner != null) {
                        notifyOwner.sendSystemMessage(Component.literal(String.format(Locale.ROOT,
                                "[AI修仙] 「%s」已达大圆满，但当前渡劫成功率仅 %.1f%%，暂未自动渡劫；建议先给「%s」提升概率或手动点「渡劫突破」。",
                                aiPlayer.getName().getString(), chance, pillName.isEmpty() ? "突破丹" : pillName))
                                .withStyle(ChatFormatting.YELLOW));
                    }
                }
                return false;
            }
        }

        AUTO_BT_COOLDOWN_TICK.put(id, nowTick + 200);
        if (fromMeditation || isSeatedOnValidCushion(aiPlayer, level)) {
            RESUME_MEDITATE_AFTER_BT.put(id, true);
        }
        STATES.remove(id);
        aiPlayer.assign(AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:breakthrough"));
        return true;
    }

    public static void clearBreakthroughCaches(UUID uuid) {
        if (uuid == null) {
            AUTO_BT_COOLDOWN_TICK.clear();
            AUTO_BT_REMINDER_TICK.clear();
            RESUME_MEDITATE_AFTER_BT.clear();
        } else {
            AUTO_BT_COOLDOWN_TICK.remove(uuid);
            AUTO_BT_REMINDER_TICK.remove(uuid);
            RESUME_MEDITATE_AFTER_BT.remove(uuid);
        }
    }

    private static int autoConsumePreparationPills(
            AiPlayerEntity aiPlayer, CultivationData data, ServerPlayer notifyOwner, double targetChance) {
        int eaten = 0;
        String lastPillName = "";
        Inventory inv = aiPlayer.getInventory();

        // 1. Ticket / requirement pill (e.g. nascent_breakthrough_pill, question_heart_pill)
        if (!BreakthroughAdmission.ready((Player) aiPlayer, data)) {
            Item req = BreakthroughAdmission.requirementItem(data);
            if (req != null && req instanceof ProgressionPillItem) {
                if (consumeOneItemFromBag(aiPlayer, inv, req)) {
                    eaten++;
                    lastPillName = req.getDescription().getString();
                }
            }
        }

        // 2. Realm progression pills (e.g. qi_gathering_pill / zhuji_dan / jiedan_pill)
        String recPillId = BreakthroughChance.pillId(data);
        Item recItem = (recPillId != null && !recPillId.isBlank())
                ? ForgeRegistries.ITEMS.getValue(new ResourceLocation("xiaoxiang_cultivation", recPillId))
                : null;

        for (int attempt = 0; attempt < 6; attempt++) {
            boolean locked = isHiddenRootLocked(data);
            double chance = BreakthroughChance.displayTotal(data);
            if (!locked && chance >= targetChance) {
                break;
            }
            int foundSlot = -1;
            for (int i = 0; i < 36; i++) {
                ItemStack s = inv.getItem(i);
                if (s.isEmpty()) {
                    continue;
                }
                Item item = s.getItem();
                if (item instanceof ProgressionPillItem pp && !pp.isTicket() && pp.canApply(data)) {
                    foundSlot = i;
                    break;
                }
                if (recItem != null && s.is(recItem)) {
                    foundSlot = i;
                    break;
                }
            }
            if (foundSlot < 0) {
                break;
            }
            ItemStack stack = inv.getItem(foundSlot);
            String pillName = stack.getHoverName().getString();
            int beforeCount = stack.getCount();
            int beforePills = data.progression().pills();
            ItemStack after = stack.getItem().finishUsingItem(stack, aiPlayer.level(), aiPlayer);
            inv.setItem(foundSlot, after);
            if (after.getCount() < beforeCount || data.progression().pills() > beforePills) {
                eaten++;
                lastPillName = pillName;
                CapabilityEvents.syncToClient(aiPlayer);
            } else {
                break;
            }
        }

        if (eaten > 0) {
            double newChance = BreakthroughChance.displayTotal(data);
            String msg = String.format(Locale.ROOT,
                    "自动服用了 %d 颗「%s」，当前突破成功率提升至 %.1f%%！",
                    eaten, lastPillName.isEmpty() ? "突破丹" : lastPillName, newChance);
            aiPlayer.showSpeechBubble(msg, 130);
            if (notifyOwner != null) {
                notifyOwner.sendSystemMessage(Component.literal(
                        "[AI修仙] 「" + aiPlayer.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.GREEN));
            }
        }
        return eaten;
    }

    private static boolean consumeOneItemFromBag(AiPlayerEntity aiPlayer, Inventory inv, Item target) {
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.is(target)) {
                int before = s.getCount();
                ItemStack after = s.getItem().finishUsingItem(s, aiPlayer.level(), aiPlayer);
                inv.setItem(i, after);
                CapabilityEvents.syncToClient(aiPlayer);
                return after.getCount() < before;
            }
        }
        return false;
    }

    private static ServerPlayer resolveHumanOwner(AiPlayerEntity aiPlayer) {
        if (aiPlayer == null || aiPlayer.getServer() == null || aiPlayer.ownerId() == null) {
            return null;
        }
        ServerPlayer sp = aiPlayer.getServer().getPlayerList().getPlayer(aiPlayer.ownerId());
        return (sp != null && !(sp instanceof AiPlayerEntity)) ? sp : null;
    }

    private static TaskState stateOf(CompanionAgent companion) {
        return STATES.computeIfAbsent(companion.asEntity().getUUID(), ignored -> new TaskState());
    }

    private static void say(CompanionAgent companion, String msg, int ticks) {
        companion.showSpeechBubble(msg, ticks);
    }

    private static final class TaskState {
        BlockPos targetPos;
        BlockPos highQiSpot;
        boolean cushionSearchExhausted;
        boolean reachedQiSpot;
        boolean reachedAlchemyFurnace;
        boolean waitingForAlchemyFinish;
        int alchemyBatchesStarted;
        int alchemyTotalCollected;
        int alchemyLastStatusTick;
        String alchemyActiveRecipeName;
        boolean notifiedBreakthrough;
        boolean breakthroughTriggered;
        String realmBeforeBreakthrough;
        int failuresBeforeBreakthrough;
        double chanceBeforeBreakthrough;
    }
}
