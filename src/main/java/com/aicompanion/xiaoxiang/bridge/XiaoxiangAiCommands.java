package com.aicompanion.xiaoxiang.bridge;

import com.aicompanion.entity.AiCompanionEntity;
import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.xiaoxiang.inventory.CompanionEquipmentMenu;
import com.aicompanion.xiaoxiang.roster.CompanionRosterService;
import com.aicompanion.xiaoxiang.roster.CompanionRosterStore;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.xiaoxiang.cultivation.block.formation.DomeShellScheduler;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.QiElement;
import com.xiaoxiang.cultivation.cultivation.qi.consumer.PlayerQiConsumer;
import com.xiaoxiang.cultivation.event.NaturalQiSpawner;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Convenience commands under /xxai for inspecting AI cultivation status,
 * directly triggering cultivation actions, and auditing orphan formation barriers.
 */
public final class XiaoxiangAiCommands {
    private XiaoxiangAiCommands() {
    }

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("xxai")
                        .then(Commands.literal("status").executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            List<CompanionAgent> companions = CultivationCompanionGuards.findAllOwnedCompanions(
                                    player.getServer(), player.getUUID());
                            if (companions.isEmpty()) {
                                player.sendSystemMessage(Component.literal("[AI修仙桥接] 当前没有已召唤的AI伙伴。可按 F6 打开对话窗或 /aicompanion spawn 召唤。").withStyle(ChatFormatting.YELLOW));
                                return 1;
                            }
                            for (CompanionAgent c : companions) {
                                String dim = c.asEntity().level().dimension().location().toString();
                                boolean sameDim = c.asEntity().level() == player.serverLevel();
                                player.sendSystemMessage(Component.literal("=== " + c.asEntity().getName().getString()
                                        + " [" + dim + (sameDim ? "" : " - 跨维度，可用 /xxai recall 召回") + "] ===")
                                        .withStyle(sameDim ? ChatFormatting.GOLD : ChatFormatting.YELLOW));
                                for (String line : XiaoxiangSensoryBridge.collectCultivationLines(c, true)) {
                                    player.sendSystemMessage(Component.literal("  " + line).withStyle(ChatFormatting.AQUA));
                                }
                            }
                            return 1;
                        }))
                        .then(Commands.literal("recall").executes(ctx -> recallAll(ctx.getSource().getPlayerOrException())))
                        .then(Commands.literal("revive").executes(ctx -> reviveAll(ctx.getSource().getPlayerOrException())))
                        .then(Commands.literal("tp")
                                .executes(ctx -> recallAll(ctx.getSource().getPlayerOrException()))
                                .then(Commands.argument("name", StringArgumentType.greedyString()).executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    String query = StringArgumentType.getString(ctx, "name").strip().toLowerCase(Locale.ROOT);
                                    List<CompanionAgent> all = CultivationCompanionGuards.findAllOwnedCompanions(
                                            player.getServer(), player.getUUID());
                                    for (CompanionAgent c : all) {
                                        if (c.asEntity().getName().getString().toLowerCase(Locale.ROOT).contains(query)) {
                                            boolean ok = CultivationCompanionGuards.recallSingleCompanion(player, c, 0);
                                            player.sendSystemMessage(Component.literal(ok
                                                    ? "[AI伙伴] 已将「" + c.asEntity().getName().getString() + "」直接传送到你身边！"
                                                    : "[AI伙伴] 传送失败，请检查当前位置。")
                                                    .withStyle(ok ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
                                            return ok ? 1 : 0;
                                        }
                                    }
                                    player.sendSystemMessage(Component.literal("[AI伙伴] 未找到名称包含「" + query + "」的在线伙伴。")
                                            .withStyle(ChatFormatting.YELLOW));
                                    return 0;
                                })))
                        .then(Commands.literal("roster").executes(ctx -> {
                            CompanionRosterService.sendRosterSnapshot(ctx.getSource().getPlayerOrException(), true, false, "");
                            return 1;
                        }))
                        .then(Commands.literal("ui").executes(ctx -> {
                            CompanionRosterService.sendRosterSnapshot(ctx.getSource().getPlayerOrException(), true, false, "");
                            return 1;
                        }))
                        .then(Commands.literal("cult").executes(ctx -> {
                            CompanionRosterService.sendRosterSnapshot(ctx.getSource().getPlayerOrException(), true, true, "");
                            return 1;
                        }))
                        .then(Commands.literal("equip")
                                .executes(ctx -> openEquipment(ctx.getSource().getPlayerOrException(), ""))
                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                        .executes(ctx -> openEquipment(
                                                ctx.getSource().getPlayerOrException(),
                                                StringArgumentType.getString(ctx, "name")))))
                        .then(Commands.literal("qi").executes(ctx -> inspectAmbientQi(ctx.getSource().getPlayerOrException())))
                        .then(Commands.literal("study").executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            List<CompanionAgent> all = CultivationCompanionGuards.findAllOwnedCompanions(
                                    player.getServer(), player.getUUID());
                            int studied = 0;
                            for (CompanionAgent c : all) {
                                if (c instanceof AiPlayerEntity ap) {
                                    String msg = CompanionStudyService.studyInventory(ap, player, true);
                                    if (!msg.isBlank()) {
                                        player.sendSystemMessage(Component.literal("[AI修仙] " + ap.getName().getString() + "：" + msg)
                                                .withStyle(ChatFormatting.AQUA));
                                    }
                                    studied++;
                                }
                            }
                            if (studied == 0) {
                                player.sendSystemMessage(Component.literal("[AI修仙] 当前没有在线的修仙 AI 伙伴。")
                                        .withStyle(ChatFormatting.YELLOW));
                            }
                            return studied;
                        }))
                        .then(Commands.literal("cmd")
                                .then(Commands.argument("action", StringArgumentType.greedyString()).executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    String raw = StringArgumentType.getString(ctx, "action").strip();
                                    String target = raw.startsWith("xx:") ? raw : "xx:" + raw;
                                    return dispatchXxAction(player, target);
                                })))
                        .then(Commands.literal("craft")
                                .then(Commands.argument("item", StringArgumentType.greedyString()).executes(ctx ->
                                        dispatchXxAction(ctx.getSource().getPlayerOrException(),
                                                "xx:craft:" + StringArgumentType.getString(ctx, "item").strip()))))
                        .then(Commands.literal("gather")
                                .then(Commands.argument("item", StringArgumentType.greedyString()).executes(ctx ->
                                        dispatchXxAction(ctx.getSource().getPlayerOrException(),
                                                "xx:gather:" + StringArgumentType.getString(ctx, "item").strip()))))
                        .then(Commands.literal("trade")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:trade"))
                                .then(Commands.argument("item", StringArgumentType.greedyString()).executes(ctx ->
                                        dispatchXxAction(ctx.getSource().getPlayerOrException(),
                                                "xx:trade:" + StringArgumentType.getString(ctx, "item").strip()))))
                        .then(Commands.literal("sell")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:sell"))
                                .then(Commands.argument("item", StringArgumentType.greedyString()).executes(ctx ->
                                        dispatchXxAction(ctx.getSource().getPlayerOrException(),
                                                "xx:sell:" + StringArgumentType.getString(ctx, "item").strip()))))
                        .then(Commands.literal("forge")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:forge"))
                                .then(Commands.argument("item", StringArgumentType.greedyString()).executes(ctx ->
                                        dispatchXxAction(ctx.getSource().getPlayerOrException(),
                                                "xx:forge:" + StringArgumentType.getString(ctx, "item").strip()))))
                        .then(Commands.literal("farm")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:farm"))
                                .then(Commands.argument("herb", StringArgumentType.greedyString()).executes(ctx ->
                                        dispatchXxAction(ctx.getSource().getPlayerOrException(),
                                                "xx:farm:" + StringArgumentType.getString(ctx, "herb").strip()))))
                        .then(Commands.literal("sect")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:sect"))
                                .then(Commands.literal("shop")
                                        .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:sect_shop")))
                                .then(Commands.literal("task")
                                        .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:sect_task"))
                                        .then(Commands.argument("arg", StringArgumentType.greedyString()).executes(ctx ->
                                                dispatchXxAction(ctx.getSource().getPlayerOrException(),
                                                        "xx:sect_task:" + StringArgumentType.getString(ctx, "arg").strip())))))
                        .then(Commands.literal("shop")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:sect_shop")))
                        .then(Commands.literal("buybook")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:buy_book")))
                        .then(Commands.literal("loot")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:loot")))
                        .then(Commands.literal("stash")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:stash")))
                        .then(Commands.literal("zhenyuan")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:zhenyuan:now"))
                                .then(Commands.argument("style", StringArgumentType.greedyString()).executes(ctx ->
                                        dispatchXxAction(ctx.getSource().getPlayerOrException(),
                                                "xx:zhenyuan:" + StringArgumentType.getString(ctx, "style").strip()))))
                        .then(Commands.literal("sediment")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:sediment:now"))
                                .then(Commands.argument("mode", StringArgumentType.greedyString()).executes(ctx ->
                                        dispatchXxAction(ctx.getSource().getPlayerOrException(),
                                                "xx:sediment:" + StringArgumentType.getString(ctx, "mode").strip()))))
                        .then(Commands.literal("squad")
                                .executes(ctx -> inspectSquad(ctx.getSource().getPlayerOrException()))
                                .then(Commands.literal("auto")
                                        .executes(ctx -> toggleSquadAuto(ctx.getSource().getPlayerOrException(), "toggle"))
                                        .then(Commands.argument("state", StringArgumentType.word()).executes(ctx ->
                                                toggleSquadAuto(ctx.getSource().getPlayerOrException(),
                                                        StringArgumentType.getString(ctx, "state")))))
                                .then(Commands.literal("leader")
                                        .executes(ctx -> setSquadLeader(ctx.getSource().getPlayerOrException(), "auto"))
                                        .then(Commands.argument("name", StringArgumentType.greedyString()).executes(ctx ->
                                                setSquadLeader(ctx.getSource().getPlayerOrException(),
                                                        StringArgumentType.getString(ctx, "name")))))
                                .then(Commands.literal("cmd")
                                        .then(Commands.argument("expr", StringArgumentType.greedyString()).executes(ctx ->
                                                dispatchSquadOrder(ctx.getSource().getPlayerOrException(),
                                                        StringArgumentType.getString(ctx, "expr"))))))
                        .then(Commands.literal("task")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:sect_task"))
                                .then(Commands.argument("arg", StringArgumentType.greedyString()).executes(ctx ->
                                        dispatchXxAction(ctx.getSource().getPlayerOrException(),
                                                "xx:sect_task:" + StringArgumentType.getString(ctx, "arg").strip()))))
                        .then(Commands.literal("fly")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:fly")))
                        .then(Commands.literal("land")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:fly:stop")))
                        .then(Commands.literal("sword")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:sword")))
                        .then(Commands.literal("hunt")
                                .then(Commands.argument("target", StringArgumentType.greedyString()).executes(ctx ->
                                        dispatchXxAction(ctx.getSource().getPlayerOrException(),
                                                "xx:hunt:" + StringArgumentType.getString(ctx, "target").strip()))))
                        .then(Commands.literal("stance")
                                .executes(ctx -> dispatchXxAction(ctx.getSource().getPlayerOrException(), "xx:stance:cycle"))
                                .then(Commands.argument("mode", StringArgumentType.greedyString()).executes(ctx ->
                                        dispatchXxAction(ctx.getSource().getPlayerOrException(),
                                                "xx:stance:" + StringArgumentType.getString(ctx, "mode").strip()))))
                        .then(Commands.literal("purgebarriers")
                                .executes(ctx -> purgeBarriers(ctx.getSource().getPlayerOrException(), 64))
                                .then(Commands.argument("radius", IntegerArgumentType.integer(4, 256))
                                        .executes(ctx -> purgeBarriers(ctx.getSource().getPlayerOrException(), IntegerArgumentType.getInteger(ctx, "radius")))))
                        .then(Commands.literal("protect")
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    player.sendSystemMessage(Component.literal(
                                            "[AI保护] 当前永久禁挖名单：" + ProtectedBlockStore.formatListForPlayer()
                                                    + "（可用 /xxai protect <方块名> 添加，/xxai allow <方块名|all> 解除，或在聊天框直接说「别挖XX」）")
                                            .withStyle(ChatFormatting.AQUA));
                                    return 1;
                                })
                                .then(Commands.argument("block", StringArgumentType.greedyString()).executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    String added = ProtectedBlockStore.addEntry(StringArgumentType.getString(ctx, "block"));
                                    if (added.isEmpty()) {
                                        player.sendSystemMessage(Component.literal("[AI保护] 请输入要保护的方块名（例如 /xxai protect 紫水晶）。")
                                                .withStyle(ChatFormatting.YELLOW));
                                        return 0;
                                    }
                                    int stopped = ProtectedBlockStore.cancelProtectedMiningForOwner(player);
                                    String extra = stopped > 0 ? "，并已叫停 " + stopped + " 位伙伴的挖掘任务" : "";
                                    player.sendSystemMessage(Component.literal(
                                            "[AI保护] 已永久禁挖「" + ProtectedBlockStore.displayEntryLabel(added) + "」" + extra + "！当前名单："
                                                    + ProtectedBlockStore.formatListForPlayer())
                                            .withStyle(ChatFormatting.GREEN));
                                    return 1;
                                })))
                        .then(Commands.literal("allow")
                                .executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    player.sendSystemMessage(Component.literal(
                                            "[AI保护] 用法：/xxai allow <方块名> 或 /xxai allow all。当前名单："
                                                    + ProtectedBlockStore.formatListForPlayer())
                                            .withStyle(ChatFormatting.YELLOW));
                                    return 1;
                                })
                                .then(Commands.argument("block", StringArgumentType.greedyString()).executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    String query = StringArgumentType.getString(ctx, "block");
                                    boolean removed = ProtectedBlockStore.removeEntry(query);
                                    player.sendSystemMessage(Component.literal(removed
                                            ? "[AI保护] 已解除禁挖「" + query.strip() + "」。当前名单：" + ProtectedBlockStore.formatListForPlayer()
                                            : "[AI保护] 保护名单中未找到「" + query.strip() + "」。当前名单：" + ProtectedBlockStore.formatListForPlayer())
                                            .withStyle(removed ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
                                    return removed ? 1 : 0;
                                })))
                        .then(Commands.literal("zone")
                                .executes(ctx -> listProtectedZones(ctx.getSource().getPlayerOrException()))
                                .then(Commands.literal("list")
                                        .executes(ctx -> listProtectedZones(ctx.getSource().getPlayerOrException())))
                                .then(Commands.literal("add")
                                        .executes(ctx -> addProtectedZone(ctx.getSource().getPlayerOrException(), ProtectedBlockStore.DEFAULT_ZONE_RADIUS, "据点"))
                                        .then(Commands.argument("radius", IntegerArgumentType.integer(ProtectedBlockStore.MIN_ZONE_RADIUS, ProtectedBlockStore.MAX_ZONE_RADIUS))
                                                .executes(ctx -> addProtectedZone(ctx.getSource().getPlayerOrException(), IntegerArgumentType.getInteger(ctx, "radius"), "据点"))
                                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                                        .executes(ctx -> addProtectedZone(
                                                                ctx.getSource().getPlayerOrException(),
                                                                IntegerArgumentType.getInteger(ctx, "radius"),
                                                                StringArgumentType.getString(ctx, "name"))))))
                                .then(Commands.literal("remove")
                                        .executes(ctx -> removeProtectedZone(ctx.getSource().getPlayerOrException(), "here"))
                                        .then(Commands.argument("target", StringArgumentType.greedyString())
                                                .executes(ctx -> removeProtectedZone(
                                                        ctx.getSource().getPlayerOrException(),
                                                        StringArgumentType.getString(ctx, "target"))))))
        );
    }

    private static int inspectSquad(ServerPlayer player) {
        String leaderSlot = XiaoxiangSquadService.resolveActiveLeaderSlotId(player.getServer(), player.getUUID());
        boolean autoOn = XiaoxiangSquadService.isAutoDispatchEnabled();
        List<CompanionAgent> all = CultivationCompanionGuards.findAllOwnedCompanions(player.getServer(), player.getUUID());
        String leaderName = "无（请先给至少 1 位伙伴开启 API:开）";
        for (CompanionAgent c : all) {
            if (!leaderSlot.isBlank() && leaderSlot.equals(c.apiSlotId())) {
                leaderName = c.asEntity().getName().getString() + " [" + leaderSlot + "]";
                break;
            }
        }
        player.sendSystemMessage(Component.literal(
                "[小队指挥] 当前 API 队长：" + leaderName + " | 空闲自动排班：" + (autoOn ? "开" : "关")
                        + "（用法：/xxai squad auto [on|off] | /xxai squad leader <名字|auto> | /xxai squad cmd 哈吉米=meditate）")
                .withStyle(ChatFormatting.AQUA));
        return 1;
    }

    private static int toggleSquadAuto(ServerPlayer player, String state) {
        String s = state == null ? "" : state.strip().toLowerCase(Locale.ROOT);
        boolean next;
        if ("on".equals(s) || "true".equals(s)) {
            XiaoxiangSquadService.setAutoDispatchEnabled(true);
            next = true;
        } else if ("off".equals(s) || "false".equals(s)) {
            XiaoxiangSquadService.setAutoDispatchEnabled(false);
            next = false;
        } else {
            next = XiaoxiangSquadService.toggleAutoDispatch();
        }
        player.sendSystemMessage(Component.literal(next
                ? "[小队指挥] 已开启队长空闲自动排班（发呆的纯本地队员将自动被安排打坐/灵田/宗门任务/护卫）。"
                : "[小队指挥] 已关闭队长空闲自动排班（仅在你下令时由队长调度）。")
                .withStyle(next ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        return 1;
    }

    private static int setSquadLeader(ServerPlayer player, String query) {
        String clean = query == null ? "" : query.strip();
        if (clean.isEmpty() || "auto".equalsIgnoreCase(clean)) {
            CompanionRosterStore.setPinnedSquadLeaderSlot("");
            String resolved = XiaoxiangSquadService.resolveActiveLeaderSlotId(player.getServer(), player.getUUID());
            player.sendSystemMessage(Component.literal(
                    "[小队指挥] 已恢复自动选举 API 队长（当前：" + (resolved.isBlank() ? "无" : resolved) + "）。")
                    .withStyle(ChatFormatting.AQUA));
            return 1;
        }
        String low = clean.toLowerCase(Locale.ROOT);
        for (CompanionAgent c : CultivationCompanionGuards.findAllOwnedCompanions(player.getServer(), player.getUUID())) {
            String name = c.asEntity().getName().getString();
            String slot = c.apiSlotId();
            if (slot != null && !slot.isBlank()
                    && (name.toLowerCase(Locale.ROOT).contains(low) || slot.equalsIgnoreCase(clean))) {
                if (CompanionRosterStore.isApiDisabled(slot)) {
                    player.sendSystemMessage(Component.literal(
                            "[小队指挥] 「" + name + "」当前是 API:关（纯本地模式），请先在人员管理中为她开启 API:开 再设为队长。")
                            .withStyle(ChatFormatting.YELLOW));
                    return 0;
                }
                CompanionRosterStore.setPinnedSquadLeaderSlot(slot);
                player.sendSystemMessage(Component.literal(
                        "[小队指挥] 已将「" + name + "」[" + slot + "] 指定为小队 API 队长！")
                        .withStyle(ChatFormatting.GREEN));
                return 1;
            }
        }
        player.sendSystemMessage(Component.literal("[小队指挥] 未找到匹配的在线伙伴：" + clean).withStyle(ChatFormatting.YELLOW));
        return 0;
    }

    private static int dispatchSquadOrder(ServerPlayer player, String expr) {
        String leaderSlot = XiaoxiangSquadService.resolveActiveLeaderSlotId(player.getServer(), player.getUUID());
        List<CompanionAgent> all = CultivationCompanionGuards.findAllOwnedCompanions(player.getServer(), player.getUUID());
        if (all.isEmpty()) {
            player.sendSystemMessage(Component.literal("[小队指挥] 当前没有在线伙伴。").withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        CompanionAgent leader = all.get(0);
        for (CompanionAgent c : all) {
            if (!leaderSlot.isBlank() && leaderSlot.equals(c.apiSlotId())) {
                leader = c;
                break;
            }
        }
        leader.assign(AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:squad:" + expr.strip()));
        return 1;
    }

    private static int dispatchXxAction(ServerPlayer player, String target) {
        List<CompanionAgent> companions = findOwnedCompanions(player);
        if (companions.isEmpty()) {
            player.sendSystemMessage(Component.literal("[AI修仙桥接] 未找到已召唤的AI伙伴。").withStyle(ChatFormatting.RED));
            return 0;
        }
        for (CompanionAgent c : companions) {
            c.assign(AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, target));
        }
        player.sendSystemMessage(Component.literal("[AI修仙桥接] 已向 " + companions.size() + " 位伙伴下达指令：" + target)
                .withStyle(ChatFormatting.GREEN));
        return 1;
    }

    private static int recallAll(ServerPlayer player) {
        int moved = CultivationCompanionGuards.recallCompanionsToOwner(player);
        if (moved == 0) {
            moved = CultivationCompanionGuards.reviveAndRecallAll(player);
        }
        if (moved > 0) {
            player.sendSystemMessage(Component.literal("[AI伙伴] 已将 " + moved + " 位伙伴直接传送到你身边！").withStyle(ChatFormatting.GREEN));
            return moved;
        }
        player.sendSystemMessage(Component.literal("[AI伙伴] 当前没有可召回的启用伙伴，可按 F6 点「人员管理」或输入 /xxai revive。").withStyle(ChatFormatting.YELLOW));
        return 0;
    }

    private static int reviveAll(ServerPlayer player) {
        int count = CultivationCompanionGuards.reviveAndRecallAll(player);
        if (count > 0) {
            player.sendSystemMessage(Component.literal("[AI伙伴] 已满血复活并召回全部 " + count + " 位伙伴到你身边！").withStyle(ChatFormatting.GREEN));
            return count;
        }
        player.sendSystemMessage(Component.literal("[AI伙伴] 未找到可复活的启用伙伴，请检查 F6 → 人员管理 或 API 设置。").withStyle(ChatFormatting.YELLOW));
        return 0;
    }

    private static int openEquipment(ServerPlayer player, String nameQuery) {
        List<CompanionAgent> all = CultivationCompanionGuards.findAllOwnedCompanions(player.getServer(), player.getUUID());
        if (all.isEmpty()) {
            player.sendSystemMessage(Component.literal("[AI装备] 当前没有在线伙伴，可先输入 /xxai revive 召唤。")
                    .withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        CompanionAgent chosen = all.get(0);
        String q = nameQuery == null ? "" : nameQuery.strip().toLowerCase(Locale.ROOT);
        if (!q.isEmpty()) {
            for (CompanionAgent c : all) {
                if (c.asEntity().getName().getString().toLowerCase(Locale.ROOT).contains(q)) {
                    chosen = c;
                    break;
                }
            }
        }
        if (chosen.asEntity().level() != player.serverLevel()) {
            CultivationCompanionGuards.recallSingleCompanion(player, chosen, 0);
        }
        CompanionEquipmentMenu.openFor(player, chosen);
        return 1;
    }

    private static int inspectAmbientQi(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        NaturalQiSpawner.LocalQiReading selfReading = NaturalQiSpawner.localReading(level, player.blockPosition());
        player.sendSystemMessage(Component.literal(String.format(Locale.ROOT,
                "[灵气检测] 你当前位置：%.1f 灵气球/秒（%s · 主灵气：%s）",
                selfReading.orbsPerSecond(),
                XiaoxiangActionHandler.describeQiLevel(selfReading.orbsPerSecond()),
                selfReading.dominantElement().displayName().getString()))
                .withStyle(ChatFormatting.AQUA));
        BlockPos bestCushion = XiaoxiangActionHandler.findBestQiCushion(level, player.blockPosition(), null, 20, 6);
        if (bestCushion != null) {
            double cQi = NaturalQiSpawner.localReading(level, bestCushion).orbsPerSecond();
            player.sendSystemMessage(Component.literal(String.format(Locale.ROOT,
                    "  附近灵气最浓空闲蒲团：(%d, %d, %d)，灵气 %.1f/秒（%s）",
                    bestCushion.getX(), bestCushion.getY(), bestCushion.getZ(),
                    cQi, XiaoxiangActionHandler.describeQiLevel(cQi)))
                    .withStyle(ChatFormatting.GREEN));
        } else {
            player.sendSystemMessage(Component.literal("  附近 20 格内暂无空闲蒲团（放上蒲团可让伙伴坐上去修炼/渡劫）。")
                    .withStyle(ChatFormatting.GRAY));
        }
        for (CompanionAgent c : CultivationCompanionGuards.findAllOwnedCompanions(player.getServer(), player.getUUID())) {
            if (c instanceof AiPlayerEntity ap && ap.level() instanceof ServerLevel sl) {
                double aQi = NaturalQiSpawner.localReading(sl, ap.blockPosition()).orbsPerSecond();
                boolean onCushion = XiaoxiangActionHandler.isSeatedOnValidCushion(ap, sl);
                String eff = CultivationCapability.get((Player) ap)
                        .map(d -> String.format(Locale.ROOT, "x%.1f", PlayerQiConsumer.cultivationEfficiencyPerParticleAverage((Player) ap, d, QiElement.PURE)))
                        .orElse("x1.0");
                player.sendSystemMessage(Component.literal(String.format(Locale.ROOT,
                        "  伙伴「%s」：环境灵气 %.1f/秒（%s）| 吸灵效率 %s | %s",
                        ap.getName().getString(), aQi, XiaoxiangActionHandler.describeQiLevel(aQi),
                        eff, onCushion ? "正坐于蒲团上" : "未坐蒲团"))
                        .withStyle(ChatFormatting.GOLD));
            }
        }
        return 1;
    }

    private static int listProtectedZones(ServerPlayer player) {
        List<ProtectedBlockStore.ProtectedZone> zones = ProtectedBlockStore.listZones();
        if (zones.isEmpty()) {
            player.sendSystemMessage(Component.literal(
                    "[AI保护] 当前未设置任何据点保护区。可直接打字说「这里是据点不能破坏」或输入 /xxai zone add [半径] [名称]。")
                    .withStyle(ChatFormatting.YELLOW));
            return 1;
        }
        player.sendSystemMessage(Component.literal("=== 永久据点保护区（共 " + zones.size() + " 个）===")
                .withStyle(ChatFormatting.GOLD));
        ProtectedBlockStore.ProtectedZone current = ProtectedBlockStore.findZoneContaining(
                player.serverLevel(), player.blockPosition());
        for (ProtectedBlockStore.ProtectedZone z : zones) {
            boolean here = current == z || (current != null && current.name.equals(z.name)
                    && current.x == z.x && current.z == z.z && current.dimension.equals(z.dimension));
            player.sendSystemMessage(Component.literal("  • " + z.describe() + (here ? " [你当前在此据点内]" : ""))
                    .withStyle(here ? ChatFormatting.GREEN : ChatFormatting.AQUA));
        }
        player.sendSystemMessage(Component.literal("  用法：/xxai zone add [半径] [名称] | /xxai zone remove [here|名称|all]")
                .withStyle(ChatFormatting.GRAY));
        return zones.size();
    }

    private static int addProtectedZone(ServerPlayer player, int radius, String name) {
        ProtectedBlockStore.ProtectedZone zone = ProtectedBlockStore.addOrUpdateZone(
                name, player.serverLevel(), player.blockPosition(), radius);
        int stopped = ProtectedBlockStore.cancelProtectedMiningForOwner(player);
        String stopNote = stopped > 0 ? "，并立刻叫停了 " + stopped + " 位伙伴的挖掘" : "";
        player.sendSystemMessage(Component.literal(
                "[AI保护] 已设置永久据点保护区 " + zone.describe() + stopNote
                        + "！据点内伙伴绝不会挖掘/破坏任何方块，但可正常打坐、炼丹、画符、整理箱子与护卫。")
                .withStyle(ChatFormatting.GREEN));
        return 1;
    }

    private static int removeProtectedZone(ServerPlayer player, String target) {
        int removed = ProtectedBlockStore.removeZoneAtOrByName(player.serverLevel(), player.blockPosition(), target);
        if (removed > 0) {
            player.sendSystemMessage(Component.literal(
                    "[AI保护] 已移除 " + removed + " 个据点保护区（剩余 " + ProtectedBlockStore.listZones().size() + " 个）。")
                    .withStyle(ChatFormatting.GREEN));
            return removed;
        }
        player.sendSystemMessage(Component.literal(
                "[AI保护] 未找到匹配的据点保护区（" + target + "）。可用 /xxai zone 查看全部列表。")
                .withStyle(ChatFormatting.YELLOW));
        return 0;
    }

    private static int purgeBarriers(ServerPlayer player, int radius) {
        ServerLevel level = player.serverLevel();
        DomeShellScheduler.auditNear(level, player.blockPosition(), radius);
        player.sendSystemMessage(Component.literal("[AI修仙桥接] 已触发周围 " + radius + " 格护宗大阵残留屏障清理审计。").withStyle(ChatFormatting.GREEN));
        return 1;
    }

    private static List<CompanionAgent> findOwnedCompanions(ServerPlayer owner) {
        List<CompanionAgent> result = new ArrayList<>();
        ServerLevel level = owner.serverLevel();
        for (ServerPlayer sp : level.getServer().getPlayerList().getPlayers()) {
            if (sp instanceof AiPlayerEntity ap && owner.getUUID().equals(ap.ownerId()) && ap.isAlive()) {
                result.add(ap);
            }
        }
        for (AiCompanionEntity mob : level.getEntitiesOfClass(AiCompanionEntity.class, owner.getBoundingBox().inflate(64.0))) {
            if (owner.getUUID().equals(mob.ownerId()) && mob.isAlive()) {
                result.add(mob);
            }
        }
        return result;
    }
}
