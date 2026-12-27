package com.aicompanion.xiaoxiang.roster;

import com.aicompanion.AiCompanionMod;
import com.aicompanion.config.AiCompanionConfig;
import com.aicompanion.config.LlmApiProfile;
import com.aicompanion.config.LlmProtocol;
import com.aicompanion.config.LlmProviderPreset;
import com.aicompanion.entity.AiCompanionEntity;
import com.aicompanion.entity.AiCompanionManager;
import com.aicompanion.entity.AiPlayerEntity;
import com.aicompanion.entity.CompanionAgent;
import com.aicompanion.llm.AiActionCommand;
import com.aicompanion.persona.AiGirlPersona;
import com.aicompanion.persona.AiGirlPersonaResolver;
import com.aicompanion.xiaoxiang.bridge.CompanionStudyService;
import com.aicompanion.xiaoxiang.bridge.CultivationCompanionGuards;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangActionHandler;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangCombatTactics;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangGrowthService;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangSquadService;
import com.aicompanion.xiaoxiang.bridge.XiaoxiangZhenyuanService;
import com.aicompanion.xiaoxiang.inventory.CompanionEquipmentMenu;
import com.aicompanion.xiaoxiang.network.C2SRosterActionPacket;
import com.aicompanion.xiaoxiang.network.S2CRosterSnapshotPacket;
import com.aicompanion.xiaoxiang.network.XiaoxiangNetwork;
import com.xiaoxiang.cultivation.cultivation.BreakthroughChance;
import com.xiaoxiang.cultivation.cultivation.CultivationCapability;
import com.xiaoxiang.cultivation.cultivation.CultivationData;
import com.xiaoxiang.cultivation.cultivation.QiElement;
import com.xiaoxiang.cultivation.cultivation.qi.consumer.PlayerQiConsumer;
import com.xiaoxiang.cultivation.cultivation.sect.SectSavedData;
import com.xiaoxiang.cultivation.cultivation.spell.Spell;
import com.xiaoxiang.cultivation.cultivation.spell.SpellType;
import com.xiaoxiang.cultivation.cultivation.technique.Technique;
import com.xiaoxiang.cultivation.event.NaturalQiSpawner;
import com.xiaoxiang.cultivation.event.SwordFlightHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Server-side handler for companion roster management, adding/editing/removing companions,
 * and instant direct teleport-to-player actions.
 */
public final class CompanionRosterService {
    private CompanionRosterService() {
    }

    public static void sendRosterSnapshot(ServerPlayer player, boolean openScreen, String feedback) {
        sendRosterSnapshot(player, openScreen, false, feedback);
    }

    public static void sendRosterSnapshot(
            ServerPlayer player, boolean openScreen, boolean openCultivationDirectly, String feedback) {
        if (player == null || player.getServer() == null || AiCompanionMod.instance() == null) {
            return;
        }
        S2CRosterSnapshotPacket pkt = buildSnapshot(player, openScreen, openCultivationDirectly, feedback);
        XiaoxiangNetwork.sendToPlayer(player, pkt);
    }

    public static void handlePacket(ServerPlayer player, C2SRosterActionPacket pkt) {
        if (player == null || pkt == null || player.getServer() == null || AiCompanionMod.instance() == null) {
            return;
        }
        switch (pkt.action()) {
            case REQUEST_ROSTER -> sendRosterSnapshot(player, false, false, "");
            case TELEPORT_TO_ME -> handleTeleportToMe(player, pkt.slotId(), pkt.targetEntityId());
            case ADD_COMPANION -> handleAddCompanion(player, pkt);
            case UPDATE_COMPANION -> handleUpdateCompanion(player, pkt);
            case TOGGLE_ENABLED -> handleToggleEnabled(player, pkt.slotId());
            case TOGGLE_API -> handleToggleApi(player, pkt.slotId());
            case TOGGLE_SQUAD_AUTO -> handleToggleSquadAuto(player);
            case REMOVE_COMPANION -> handleRemoveCompanion(player, pkt.slotId());
            case QUICK_ORDER -> handleQuickOrder(player, pkt.slotId(), pkt.targetEntityId(), pkt.orderCode());
            case TOGGLE_TECHNIQUE -> handleToggleTechnique(player, pkt.slotId(), pkt.targetEntityId(), pkt.orderCode());
            case CULTIVATION_CMD -> handleCultivationCmd(player, pkt.slotId(), pkt.targetEntityId(), pkt.orderCode());
        }
    }

    private static void handleToggleTechnique(ServerPlayer player, String slotId, int targetEntityId, String techId) {
        List<CompanionAgent> allOwned = CultivationCompanionGuards.findAllOwnedCompanions(player.getServer(), player.getUUID());
        CompanionAgent specific = resolveSpecificCompanion(allOwned, slotId, targetEntityId);
        if (specific == null && !allOwned.isEmpty()) {
            specific = allOwned.get(0);
        }
        if (!(specific instanceof AiPlayerEntity ap)) {
            sendRosterSnapshot(player, false, false, "该伙伴不是修仙真玩家形态，无法切换功法。");
            return;
        }
        String msg = CompanionStudyService.toggleTechnique(ap, techId);
        player.sendSystemMessage(Component.literal("[AI修仙] " + msg).withStyle(ChatFormatting.AQUA));
        sendRosterSnapshot(player, false, false, msg);
    }

    private static void handleCultivationCmd(ServerPlayer player, String slotId, int targetEntityId, String xxAction) {
        List<CompanionAgent> allOwned = CultivationCompanionGuards.findAllOwnedCompanions(player.getServer(), player.getUUID());
        CompanionAgent specific = resolveSpecificCompanion(allOwned, slotId, targetEntityId);
        if (specific == null && !allOwned.isEmpty()) {
            specific = allOwned.get(0);
        }
        if (specific == null) {
            sendRosterSnapshot(player, false, false, "当前没有可用的在线伙伴。");
            return;
        }
        String raw = xxAction == null ? "" : xxAction.strip();
        if (raw.isBlank()) {
            sendRosterSnapshot(player, false, false, "");
            return;
        }
        if ("study".equalsIgnoreCase(raw) || "xx:study".equalsIgnoreCase(raw)) {
            if (specific instanceof AiPlayerEntity ap) {
                String msg = CompanionStudyService.studyInventory(ap, player, true);
                sendRosterSnapshot(player, false, false, msg);
                return;
            }
            sendRosterSnapshot(player, false, false, "离线灵侍无法参悟功法秘籍。");
            return;
        }
        String lowRaw = raw.toLowerCase(Locale.ROOT);
        if (lowRaw.equals("stance") || lowRaw.equals("xx:stance")
                || lowRaw.startsWith("stance:") || lowRaw.startsWith("xx:stance:")) {
            String stanceArg = "";
            int idx = raw.lastIndexOf(':');
            if (idx >= 0 && !lowRaw.equals("xx:stance")) {
                stanceArg = raw.substring(idx + 1).strip();
            }
            String key = (slotId != null && !slotId.isBlank()) ? slotId : XiaoxiangCombatTactics.resolveSlotKey(specific);
            XiaoxiangCombatTactics.CombatStance next = (stanceArg.isEmpty() || "cycle".equalsIgnoreCase(stanceArg))
                    ? XiaoxiangCombatTactics.cycleStanceForSlot(key)
                    : XiaoxiangCombatTactics.setStanceForSlot(key, XiaoxiangCombatTactics.CombatStance.parse(stanceArg));
            String msg = "已将「" + specific.asEntity().getName().getString() + "」战斗姿态切换为：" + next.labelZh();
            player.sendSystemMessage(Component.literal("[AI战术] " + msg).withStyle(ChatFormatting.AQUA));
            sendRosterSnapshot(player, false, false, msg);
            return;
        }
        if (lowRaw.equals("zhenyuan") || lowRaw.equals("xx:zhenyuan")
                || lowRaw.startsWith("zhenyuan:") || lowRaw.startsWith("xx:zhenyuan:")) {
            String zArg = "";
            int idx = raw.lastIndexOf(':');
            if (idx >= 0 && !lowRaw.equals("xx:zhenyuan")) {
                zArg = raw.substring(idx + 1).strip();
            }
            String key = (slotId != null && !slotId.isBlank()) ? slotId : XiaoxiangZhenyuanService.resolveSlotKey(specific);
            String msg;
            if ("now".equalsIgnoreCase(zArg) || "alloc".equalsIgnoreCase(zArg)) {
                msg = specific instanceof AiPlayerEntity ap
                        ? XiaoxiangZhenyuanService.autoAllocateZhenyuan(ap, player, true)
                        : "离线灵侍无真元属性。";
            } else {
                XiaoxiangZhenyuanService.BuildStyle next = (zArg.isEmpty() || "cycle".equalsIgnoreCase(zArg))
                        ? XiaoxiangZhenyuanService.cycleStyleForSlot(key)
                        : XiaoxiangZhenyuanService.setStyleForSlot(key, XiaoxiangZhenyuanService.BuildStyle.parse(zArg));
                String alloc = (specific instanceof AiPlayerEntity ap && next != XiaoxiangZhenyuanService.BuildStyle.MANUAL)
                        ? XiaoxiangZhenyuanService.autoAllocateZhenyuan(ap, player, false)
                        : "";
                msg = "已将「" + specific.asEntity().getName().getString() + "」真元加点流派切换为："
                        + next.labelZh() + (alloc.isBlank() ? "" : "（已自动分配待分配真元）");
            }
            player.sendSystemMessage(Component.literal("[AI真元] " + msg).withStyle(ChatFormatting.GOLD));
            sendRosterSnapshot(player, false, false, msg);
            return;
        }
        if (lowRaw.equals("sediment") || lowRaw.equals("xx:sediment")
                || lowRaw.startsWith("sediment:") || lowRaw.startsWith("xx:sediment:")) {
            if (!(specific instanceof AiPlayerEntity ap)) {
                sendRosterSnapshot(player, false, false, "离线灵侍无法进行境界沉淀。");
                return;
            }
            String sArg = "";
            int idx = raw.lastIndexOf(':');
            if (idx >= 0 && !lowRaw.equals("xx:sediment")) {
                sArg = raw.substring(idx + 1).strip().toLowerCase(Locale.ROOT);
            }
            String key = (slotId != null && !slotId.isBlank()) ? slotId : XiaoxiangZhenyuanService.resolveSlotKey(ap);
            String msg;
            if ("now".equals(sArg)) {
                msg = XiaoxiangZhenyuanService.sedimentAndAllocateNow(ap, player);
            } else {
                boolean nowOn = XiaoxiangZhenyuanService.toggleAutoSedimentForSlot(ap, key);
                if (nowOn) {
                    XiaoxiangZhenyuanService.autoAllocateZhenyuan(ap, player, false);
                }
                msg = nowOn
                        ? "已为「" + ap.getName().getString() + "」开启自动境界沉淀（突破前会自动将修为沉淀为真元并按流派加点）！"
                        : "已为「" + ap.getName().getString() + "」关闭自动境界沉淀（修为满后将直接突破）。";
            }
            player.sendSystemMessage(Component.literal("[AI沉淀] " + msg).withStyle(ChatFormatting.AQUA));
            sendRosterSnapshot(player, false, false, msg);
            return;
        }
        if (lowRaw.equals("sect_shop") || lowRaw.equals("xx:sect_shop")) {
            if (!(specific instanceof AiPlayerEntity ap)) {
                sendRosterSnapshot(player, false, false, "离线灵侍无法在宗门宝库淘书。");
                return;
            }
            ServerLevel targetLevel = ap.level() instanceof ServerLevel sl ? sl : player.serverLevel();
            String msg = XiaoxiangGrowthService.tryExchangeSectBooks(ap, targetLevel, player, true);
            if (!msg.contains("从宗门宝库换得")) {
                player.sendSystemMessage(Component.literal("[AI宗门] 「" + ap.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            sendRosterSnapshot(player, false, false, msg);
            return;
        }
        if (lowRaw.equals("buy_book") || lowRaw.equals("xx:buy_book")) {
            if (!(specific instanceof AiPlayerEntity ap)) {
                sendRosterSnapshot(player, false, false, "离线灵侍无法向修士购书。");
                return;
            }
            ServerLevel targetLevel = ap.level() instanceof ServerLevel sl ? sl : player.serverLevel();
            String msg = XiaoxiangGrowthService.tryAutoBuyNearbyBooks(ap, targetLevel, player, true);
            if (!msg.contains("购得")) {
                player.sendSystemMessage(Component.literal("[AI淘书] 「" + ap.getName().getString() + "」" + msg)
                        .withStyle(ChatFormatting.YELLOW));
            }
            sendRosterSnapshot(player, false, false, msg);
            return;
        }
        if (specific.asEntity().level() != player.serverLevel()) {
            CultivationCompanionGuards.recallSingleCompanion(player, specific, 0);
        }
        String target = raw.startsWith("xx:") ? raw : "xx:" + raw;
        XiaoxiangSquadService.markPlayerOrder(specific);
        specific.assign(AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, target));
        AiCompanionMod.manager().syncStatus(player);
        String name = specific.asEntity().getName().getString();
        String label = switch (target.toLowerCase(Locale.ROOT)) {
            case "xx:meditate" -> "开始打坐修炼";
            case "xx:meditate:stop" -> "收功停止打坐";
            case "xx:breakthrough" -> "尝试境界突破";
            case "xx:refine" -> "前往炼丹炉守炉炼丹";
            case "xx:forge" -> "前往炼器炉守炉炼器";
            case "xx:farm" -> "前往打理附近灵田灵草";
            case "xx:trade" -> "探查附近散修与交易摊位";
            case "xx:sell" -> "向附近修士出售杂物换灵石";
            case "xx:gift" -> "给附近修士赠礼提升好感";
            case "xx:fly" -> "启动筑基御剑飞行";
            case "xx:fly:stop" -> "收剑降落";
            case "xx:sword" -> "温养绑定本命飞剑";
            case "xx:sect" -> "同步宗门状态";
            case "xx:sect_task" -> "前往宗门任务板自动接交任务";
            case "xx:talisman" -> "前往画符台绘制灵符";
            case "xx:pill" -> "服用背包丹药/灵石";
            case "xx:formation:inspect" -> "查看附近阵盘状态";
            case "xx:autobuild" -> "自动补全附近丹炉/器炉";
            case "xx:loot" -> "探宝搜寻未开奖励箱";
            case "xx:stash" -> "将多余战利品分类归仓存箱";
            default -> target.startsWith("xx:spell")
                    ? "施放修仙法术"
                    : (target.startsWith("xx:hunt:") ? "狩猎刷料：" + target.substring(8) : target);
        };
        String msg = "已令「" + name + "」：" + label;
        player.sendSystemMessage(Component.literal("[AI修仙] " + msg).withStyle(ChatFormatting.GREEN));
        sendRosterSnapshot(player, false, false, msg);
    }

    private static void handleTeleportToMe(ServerPlayer player, String slotId, int targetEntityId) {
        MinecraftServer server = player.getServer();
        CultivationCompanionGuards.purgeDeadOwnedCompanions(server, player.getUUID());
        List<CompanionAgent> allOwned = CultivationCompanionGuards.findAllOwnedCompanions(server, player.getUUID());
        boolean newlySummoned = false;

        if (slotId != null && !slotId.isBlank()) {
            CompanionAgent specific = resolveSpecificCompanion(allOwned, slotId, targetEntityId);
            if (specific == null) {
                AiCompanionMod.manager().spawnOrSummon(player);
                allOwned = CultivationCompanionGuards.findAllOwnedCompanions(server, player.getUUID());
                specific = resolveSpecificCompanion(allOwned, slotId, targetEntityId);
                newlySummoned = specific != null;
            }
            if (specific != null) {
                if (specific instanceof AiPlayerEntity ap) {
                    CultivationCompanionGuards.sanitizeRevivedAiPlayer(ap, "roster-teleport");
                    CultivationCompanionGuards.ensureOriginInitialized(ap);
                }
                String name = specific.asEntity().getName().getString();
                boolean ok = CultivationCompanionGuards.recallSingleCompanion(player, specific, 0);
                String msg;
                if (ok) {
                    msg = newlySummoned
                            ? "已复活/召唤「" + name + "」并直接传送到你身边！"
                            : "已将「" + name + "」直接传送到你身边！";
                } else {
                    msg = "暂时无法将「" + name + "」传送过来，请检查当前位置。";
                }
                player.sendSystemMessage(Component.literal("[AI伙伴] " + msg)
                        .withStyle(ok ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
                sendRosterSnapshot(player, false, msg);
                return;
            }

            String msg = "api-1".equals(slotId)
                    ? (CompanionRosterStore.isPrimarySleeping()
                            ? "主伙伴当前处于休眠状态，请先点击「启用」唤醒后再召唤。"
                            : "主伙伴未能召唤，请检查 API 配置是否有效或尝试 /xxai revive。")
                    : "该槽位伙伴已休眠或 API 未就绪，请先点击「启用」后再复活/召唤。";
            player.sendSystemMessage(Component.literal("[AI伙伴] " + msg).withStyle(ChatFormatting.YELLOW));
            sendRosterSnapshot(player, false, msg);
            return;
        }

        // Recall / revive all enabled companions
        AiCompanionMod.manager().spawnOrSummon(player);
        int moved = CultivationCompanionGuards.recallCompanionsToOwner(player);
        String msg = moved > 0
                ? "已将全部 " + moved + " 位伙伴召唤并直接传送到你身边！"
                : "当前没有可召唤的启用伙伴，请先新增或启用伙伴。";
        player.sendSystemMessage(Component.literal("[AI伙伴] " + msg)
                .withStyle(moved > 0 ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        sendRosterSnapshot(player, false, msg);
    }

    private static void handleAddCompanion(ServerPlayer player, C2SRosterActionPacket pkt) {
        if (!AiCompanionMod.manager().canEditConfig(player)) {
            sendRosterSnapshot(player, false, "权限不足：仅房主或管理员可新增伙伴。");
            return;
        }
        AiCompanionConfig config = loadWorldConfig(player.getServer());
        AiGirlPersona chosenPersona = resolveCore3dPersona(pkt.personaId(), AiGirlPersona.QWEN);
        String customName = cleanShort(pkt.customName(), 32);
        String customPrompt = cleanShort(pkt.customPrompt(), 2048);

        if (pkt.reusePrimaryApi() && !config.isApiMode()) {
            // Offline maid mode: add persona to selectedOfflineMaids
            List<String> maids = new ArrayList<>();
            for (AiGirlPersona p : config.resolvedOfflineMaids()) {
                maids.add(p.id());
            }
            if (maids.size() >= AiCompanionConfig.MAX_COMPANION_SLOTS) {
                sendRosterSnapshot(player, false, "伙伴数量已达上限（12 位）。");
                return;
            }
            if (!maids.contains(chosenPersona.id())) {
                maids.add(chosenPersona.id());
            }
            config.enabled = true;
            config.autoSpawnCompanion = true;
            config.selectedOfflineMaids = maids;
            AiCompanionMod.manager().handleSaveConfig(player, config, false);
            sendRosterSnapshot(player, false, "已新增离线灵侍「" + chosenPersona.defaultNameZh() + "」！");
            return;
        }

        if (config.allApiProfiles().size() >= AiCompanionConfig.MAX_COMPANION_SLOTS) {
            sendRosterSnapshot(player, false, "API 伙伴数量已达上限（12 位）。");
            return;
        }

        LlmApiProfile template = findUsableTemplateProfile(config);
        LlmApiProfile next = new LlmApiProfile();
        String newSlotId = allocateNextSlotId(config);
        next.id = newSlotId;
        next.enabled = true;

        if (pkt.reusePrimaryApi()) {
            if (template == null) {
                sendRosterSnapshot(player, false, "当前尚未配置可用的主 API，请关闭「复用主 API」手动填写，或先在 API 设置中配置。");
                return;
            }
            next.preset = template.preset;
            next.protocol = template.protocol;
            next.baseUrl = template.baseUrl;
            next.apiKey = template.apiKey;
            next.model = template.model;
            next.customHeaders = template.customHeaders == null
                    ? new LinkedHashMap<>()
                    : new LinkedHashMap<>(template.customHeaders);
        } else {
            String url = cleanShort(pkt.customBaseUrl(), 512);
            String key = cleanShort(pkt.customApiKey(), 512);
            String model = cleanShort(pkt.customModel(), 128);
            if (url.isBlank() || model.isBlank()) {
                sendRosterSnapshot(player, false, "自定义 API 需要填写 Base URL 和模型名。");
                return;
            }
            next.preset = LlmProviderPreset.CUSTOM;
            next.protocol = LlmProtocol.OPENAI_COMPATIBLE;
            next.baseUrl = url;
            next.apiKey = key;
            next.model = model;
        }
        next.systemPrompt = customPrompt;

        String freshIdentity = allocateFreshIdentitySlotId(player.getServer(), player.getUUID(), newSlotId, config);
        boolean startLocalOnly = pkt.reusePrimaryApi() && CompanionRosterStore.isApiDisabled("api-1");
        CompanionRosterStore.setOverrideWithIdentity(newSlotId, customName, chosenPersona.id(), freshIdentity, startLocalOnly);

        if (!next.isUsable()) {
            CompanionRosterStore.removeOverride(newSlotId);
            sendRosterSnapshot(player, false, "新增伙伴的 API 配置不完整（请检查 URL / Key / 模型名）。");
            return;
        }

        config.enabled = true;
        config.autoSpawnCompanion = true;
        config.extraApiProfiles.add(next);
        AiCompanionMod.manager().handleSaveConfig(player, config, false);

        // Ensure newly spawned companion is initialized & standing right beside owner
        initializeCompanionForSlot(player.getServer(), player.getUUID(), newSlotId);

        String finalName = customName.isBlank() ? chosenPersona.defaultNameZh() : customName;
        String msg = "已新增伙伴「" + finalName + "」（" + chosenPersona.defaultNameZh() + "），已召唤至你身边！";
        player.sendSystemMessage(Component.literal("[AI伙伴] " + msg).withStyle(ChatFormatting.GREEN));
        sendRosterSnapshot(player, false, msg);
    }

    private static void handleUpdateCompanion(ServerPlayer player, C2SRosterActionPacket pkt) {
        if (!AiCompanionMod.manager().canEditConfig(player)) {
            sendRosterSnapshot(player, false, "权限不足：仅房主或管理员可编辑伙伴。");
            return;
        }
        String slotId = cleanShort(pkt.slotId(), 64);
        if (slotId.isBlank()) {
            sendRosterSnapshot(player, false, "未指定要编辑的伙伴槽位。");
            return;
        }
        AiCompanionConfig config = loadWorldConfig(player.getServer());
        String customName = cleanShort(pkt.customName(), 32);
        String customPrompt = cleanShort(pkt.customPrompt(), 2048);
        AiGirlPersona persona = resolveCore3dPersona(pkt.personaId(), null);
        String personaId = persona == null ? "" : persona.id();

        boolean found = false;
        if ("api-1".equals(slotId)) {
            if (!customPrompt.isBlank()) {
                config.systemPrompt = customPrompt;
            }
            found = true;
        } else {
            for (LlmApiProfile extra : config.extraApiProfiles) {
                if (extra != null && slotId.equals(extra.id)) {
                    extra.systemPrompt = customPrompt;
                    found = true;
                    break;
                }
            }
        }
        if (!found) {
            sendRosterSnapshot(player, false, "未找到槽位：" + slotId);
            return;
        }

        CompanionRosterStore.setOverride(slotId, customName, personaId);
        AiCompanionMod.manager().handleSaveConfig(player, config, false);
        String display = !customName.isBlank()
                ? customName
                : (persona != null ? persona.defaultNameZh() : slotId);
        String msg = "已更新伙伴「" + display + "」的名称、外观与设定！";
        player.sendSystemMessage(Component.literal("[AI伙伴] " + msg).withStyle(ChatFormatting.GREEN));
        sendRosterSnapshot(player, false, msg);
    }

    private static void handleToggleEnabled(ServerPlayer player, String slotId) {
        if (!AiCompanionMod.manager().canEditConfig(player)) {
            sendRosterSnapshot(player, false, "权限不足：仅房主或管理员可切换伙伴状态。");
            return;
        }
        MinecraftServer server = player.getServer();
        AiCompanionConfig config = loadWorldConfig(server);
        if ("api-1".equals(slotId)) {
            boolean nowSleeping = !CompanionRosterStore.isPrimarySleeping();
            CompanionRosterStore.setPrimarySleeping(nowSleeping);
            if (nowSleeping) {
                dismissOwnedSlot(server, player.getUUID(), "api-1");
            }
            AiCompanionMod.manager().handleSaveConfig(player, config, false);
            if (!nowSleeping) {
                initializeCompanionForSlot(server, player.getUUID(), "api-1");
            }
            String name = resolveDisplayName(config.primaryApiProfile(), true);
            String msg = nowSleeping
                    ? "已让主伙伴「" + name + "」进入休眠（修为、功法与背包已保存）。"
                    : "已唤醒主伙伴「" + name + "」，正在赶来你身边！";
            player.sendSystemMessage(Component.literal("[AI伙伴] " + msg).withStyle(ChatFormatting.AQUA));
            sendRosterSnapshot(player, false, msg);
            return;
        }
        for (LlmApiProfile extra : config.extraApiProfiles) {
            if (extra != null && slotId.equals(extra.id)) {
                extra.enabled = !extra.enabled;
                boolean nowEnabled = extra.enabled;
                if (!nowEnabled) {
                    dismissOwnedSlot(server, player.getUUID(), slotId);
                }
                AiCompanionMod.manager().handleSaveConfig(player, config, false);
                if (nowEnabled) {
                    initializeCompanionForSlot(server, player.getUUID(), slotId);
                }
                String name = resolveDisplayName(extra, true);
                String msg = nowEnabled
                        ? "已唤醒伙伴「" + name + "」，正在赶来你身边！"
                        : "已让伙伴「" + name + "」进入休眠（修为、功法与背包已保存）。";
                player.sendSystemMessage(Component.literal("[AI伙伴] " + msg).withStyle(ChatFormatting.AQUA));
                sendRosterSnapshot(player, false, msg);
                return;
            }
        }
        sendRosterSnapshot(player, false, "未找到伙伴槽位：" + slotId);
    }

    private static void handleToggleApi(ServerPlayer player, String slotId) {
        if (!AiCompanionMod.manager().canEditConfig(player)) {
            sendRosterSnapshot(player, false, "权限不足：仅房主或管理员可切换伙伴 API 开关。");
            return;
        }
        if (slotId == null || slotId.isBlank() || slotId.startsWith("maid:")) {
            sendRosterSnapshot(player, false, "离线灵侍不支持切换 API。");
            return;
        }
        MinecraftServer server = player.getServer();
        AiCompanionConfig config = loadWorldConfig(server);
        LlmApiProfile target = null;
        if ("api-1".equals(slotId)) {
            target = config.primaryApiProfile();
        } else {
            for (LlmApiProfile extra : config.extraApiProfiles) {
                if (extra != null && slotId.equals(extra.id)) {
                    target = extra;
                    break;
                }
            }
        }
        if (target == null) {
            sendRosterSnapshot(player, false, "未找到伙伴槽位：" + slotId);
            return;
        }

        boolean currentlyDisabled = CompanionRosterStore.isApiDisabled(slotId);
        boolean nextDisabled = !currentlyDisabled;
        if (!nextDisabled) {
            // Verify real API config exists before enabling cloud API for this slot
            CompanionRosterStore.setApiDisabled(slotId, false);
            LlmApiProfile verify = target.copy();
            verify.enabled = true;
            if (!verify.isUsable()) {
                CompanionRosterStore.setApiDisabled(slotId, true);
                sendRosterSnapshot(player, false, "该伙伴尚未配置可用的 API（URL / Key / 模型），请先前往「打开 API 高级设置」填写后再开启 API。");
                return;
            }
        } else {
            CompanionRosterStore.setApiDisabled(slotId, true);
        }

        AiCompanionMod.manager().handleSaveConfig(player, config, false);
        String name = resolveDisplayName(target, true);
        String msg = nextDisabled
                ? "已关闭「" + name + "」的 API（切换为纯本地修仙模式：0请求、0报错，保留全部修仙/战斗/中文指令）。"
                : "已开启「" + name + "」的 API（恢复大模型自由对话与自主思考）。";
        player.sendSystemMessage(Component.literal("[AI伙伴] " + msg).withStyle(ChatFormatting.AQUA));
        sendRosterSnapshot(player, false, msg);
    }

    private static void handleToggleSquadAuto(ServerPlayer player) {
        boolean next = XiaoxiangSquadService.toggleAutoDispatch();
        String msg = next
                ? "已开启队长空闲自动排班（API 队长会自动帮发呆的纯本地队员安排打坐/收灵草/宗门任务/护卫）！"
                : "已关闭队长空闲自动排班（仅在你吩咐时由队长代为调度队员）。";
        player.sendSystemMessage(Component.literal("[小队指挥] " + msg)
                .withStyle(next ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        sendRosterSnapshot(player, false, msg);
    }

    private static void handleRemoveCompanion(ServerPlayer player, String slotId) {
        if (!AiCompanionMod.manager().canEditConfig(player)) {
            sendRosterSnapshot(player, false, "权限不足：仅房主或管理员可移除伙伴。");
            return;
        }
        MinecraftServer server = player.getServer();
        AiCompanionConfig config = loadWorldConfig(server);
        if (slotId != null && slotId.startsWith("maid:")) {
            String maidId = slotId.substring("maid:".length());
            List<String> maids = new ArrayList<>();
            for (AiGirlPersona p : config.resolvedOfflineMaids()) {
                maids.add(p.id());
            }
            if (maids.size() <= 1) {
                sendRosterSnapshot(player, false, "至少需要保留 1 位离线伙伴。");
                return;
            }
            maids.remove(maidId);
            config.selectedOfflineMaids = maids;
            AiCompanionMod.manager().handleSaveConfig(player, config, false);
            sendRosterSnapshot(player, false, "已移除离线伙伴。");
            return;
        }

        if ("api-1".equals(slotId)) {
            if (config.extraApiProfiles.isEmpty()) {
                sendRosterSnapshot(player, false, "无法删除唯一的主 API 槽位；如需暂时下线请点「休眠」，或点「编辑」修改。");
                return;
            }
            String removedName = resolveDisplayName(config.primaryApiProfile(), true);
            LlmApiProfile promoted = config.extraApiProfiles.remove(0);
            String promotedName = resolveDisplayName(promoted, true);

            // Flush & unload BOTH live entities first so the removed primary is gone and the promoted
            // companion's latest playerdata (cultivation/inventory/spells) is persisted before respawning as api-1.
            dismissOwnedSlot(server, player.getUUID(), "api-1");
            dismissOwnedSlot(server, player.getUUID(), promoted.id);

            config.llmPreset = promoted.preset;
            config.llmProtocol = promoted.protocol;
            config.llmBaseUrl = promoted.baseUrl;
            config.llmApiKey = promoted.apiKey;
            config.llmModel = promoted.model;
            config.customHeaders = promoted.customHeaders == null
                    ? new LinkedHashMap<>()
                    : new LinkedHashMap<>(promoted.customHeaders);
            if (promoted.systemPrompt != null && !promoted.systemPrompt.isBlank()) {
                config.systemPrompt = promoted.systemPrompt;
            }
            CompanionRosterStore.moveOverrideForPromotion(promoted.id, "api-1", !promoted.enabled);
            AiCompanionMod.manager().handleSaveConfig(player, config, false);
            if (!CompanionRosterStore.isPrimarySleeping()) {
                initializeCompanionForSlot(server, player.getUUID(), "api-1");
            }
            String msg = "已移除「" + removedName + "」，并由「" + promotedName + "」带着原有修为与背包接任主槽位！";
            player.sendSystemMessage(Component.literal("[AI伙伴] " + msg).withStyle(ChatFormatting.YELLOW));
            sendRosterSnapshot(player, false, msg);
            return;
        }

        for (int i = 0; i < config.extraApiProfiles.size(); i++) {
            LlmApiProfile extra = config.extraApiProfiles.get(i);
            if (extra != null && slotId.equals(extra.id)) {
                String name = resolveDisplayName(extra, true);
                dismissOwnedSlot(server, player.getUUID(), slotId);
                config.extraApiProfiles.remove(i);
                CompanionRosterStore.removeOverride(slotId);
                AiCompanionMod.manager().handleSaveConfig(player, config, false);
                String msg = "已移除伙伴「" + name + "」。";
                player.sendSystemMessage(Component.literal("[AI伙伴] " + msg).withStyle(ChatFormatting.YELLOW));
                sendRosterSnapshot(player, false, msg);
                return;
            }
        }
        sendRosterSnapshot(player, false, "未找到要移除的伙伴槽位。");
    }

    private static void handleQuickOrder(ServerPlayer player, String slotId, int targetEntityId, String orderCode) {
        List<CompanionAgent> allOwned = CultivationCompanionGuards.findAllOwnedCompanions(player.getServer(), player.getUUID());
        CompanionAgent specific = resolveSpecificCompanion(allOwned, slotId, targetEntityId);
        List<CompanionAgent> targets = specific != null
                ? List.of(specific)
                : (slotId != null && !slotId.isBlank() ? List.of() : allOwned);

        if (targets.isEmpty()) {
            sendRosterSnapshot(player, false, "当前没有可用的在线伙伴可执行该指令。");
            return;
        }

        String code = orderCode == null ? "" : orderCode.strip().toUpperCase(Locale.ROOT);
        if ("OPEN_DIALOG".equals(code)) {
            CompanionAgent target = targets.get(0);
            if (target.asEntity().level() != player.serverLevel()) {
                CultivationCompanionGuards.recallSingleCompanion(player, target, 0);
            }
            AiCompanionMod.manager().openDialog(player, target);
            return;
        }
        if ("OPEN_BACKPACK".equals(code)) {
            CompanionAgent target = targets.get(0);
            if (target.asEntity().level() != player.serverLevel()) {
                CultivationCompanionGuards.recallSingleCompanion(player, target, 0);
            }
            AiCompanionMod.manager().openMaidBackpack(player, target);
            return;
        }
        if ("OPEN_EQUIPMENT".equals(code)) {
            CompanionAgent target = targets.get(0);
            if (target.asEntity().level() != player.serverLevel()) {
                CultivationCompanionGuards.recallSingleCompanion(player, target, 0);
            }
            CompanionEquipmentMenu.openFor(player, target);
            return;
        }
        if ("AUTO_EQUIP_BEST".equals(code)) {
            CompanionAgent target = targets.get(0);
            String msg = CompanionStudyService.autoEquipBestGear(target);
            player.sendSystemMessage(Component.literal("[AI装备] " + msg).withStyle(ChatFormatting.GREEN));
            sendRosterSnapshot(player, false, false, msg);
            return;
        }

        AiActionCommand cmd;
        String label;
        switch (code) {
            case "DEFEND" -> {
                cmd = AiActionCommand.of(AiActionCommand.ActionType.DEFEND_PLAYER);
                label = "贴身护卫";
            }
            case "MEDITATE" -> {
                cmd = AiActionCommand.target(AiActionCommand.ActionType.INTERACT_BLOCK, "xx:meditate");
                label = "打坐修炼";
            }
            case "REST" -> {
                cmd = AiActionCommand.of(AiActionCommand.ActionType.REST_IDLE);
                label = "原地待命";
            }
            default -> {
                cmd = AiActionCommand.of(AiActionCommand.ActionType.FOLLOW_PLAYER);
                label = "跟随";
            }
        }

        for (CompanionAgent c : targets) {
            XiaoxiangSquadService.markPlayerOrder(c);
            c.assign(cmd);
        }
        AiCompanionMod.manager().syncStatus(player);
        String msg = targets.size() == 1
                ? "已令「" + targets.get(0).asEntity().getName().getString() + "」执行：" + label
                : "已令全部 " + targets.size() + " 位伙伴执行：" + label;
        player.sendSystemMessage(Component.literal("[AI伙伴] " + msg).withStyle(ChatFormatting.AQUA));
        sendRosterSnapshot(player, false, msg);
    }

    private static S2CRosterSnapshotPacket buildSnapshot(
            ServerPlayer player, boolean openScreen, boolean openCultivationDirectly, String feedback) {
        MinecraftServer server = player.getServer();
        AiCompanionConfig config = loadWorldConfig(server);
        boolean editable = AiCompanionMod.manager().canEditConfig(player);
        boolean apiMode = config.isApiMode();
        LlmApiProfile template = findUsableTemplateProfile(config);
        boolean hasPrimaryApi = template != null;
        String primaryModelSummary = template == null
                ? "未配置可用 API"
                : template.model + " (" + shortHost(template.baseUrl) + ")";

        List<CompanionAgent> liveOwned = CultivationCompanionGuards.findAllOwnedCompanions(server, player.getUUID());
        Map<String, CompanionAgent> liveBySlot = new HashMap<>();
        List<CompanionAgent> liveMaids = new ArrayList<>();
        for (CompanionAgent agent : liveOwned) {
            if (agent.isPlayerAgent() && agent.apiSlotId() != null && !agent.apiSlotId().isBlank()) {
                liveBySlot.put(agent.apiSlotId(), agent);
            } else {
                liveMaids.add(agent);
            }
        }

        List<S2CRosterSnapshotPacket.RosterEntry> entries = new ArrayList<>();
        if (apiMode || !config.extraApiProfiles.isEmpty()) {
            List<LlmApiProfile> allProfiles = config.allApiProfiles();
            for (int i = 0; i < allProfiles.size(); i++) {
                LlmApiProfile profile = allProfiles.get(i);
                boolean isPrimary = (i == 0);
                CompanionAgent live = liveBySlot.get(profile.id);
                AiGirlPersona resolvedPersona = AiGirlPersonaResolver.resolveProfile(profile);
                if (!resolvedPersona.isCore3d()) {
                    resolvedPersona = AiGirlPersona.OPENAI;
                }
                String customName = CompanionRosterStore.getCustomName(profile.id);
                String displayName = live != null
                        ? live.asEntity().getName().getString()
                        : (!customName.isBlank() ? customName : resolvedPersona.defaultNameZh());
                String prompt = isPrimary ? safe(config.systemPrompt) : safe(profile.systemPrompt);

                boolean effectiveEnabled = isPrimary ? !CompanionRosterStore.isPrimarySleeping() : profile.enabled;
                boolean apiEnabled = !CompanionRosterStore.isApiDisabled(profile.id);
                boolean effectiveUsable = isPrimary ? (profile.isUsable() && effectiveEnabled) : profile.isUsable();

                entries.add(buildEntry(
                        profile.id,
                        isPrimary,
                        effectiveEnabled,
                        apiEnabled,
                        effectiveUsable,
                        live,
                        player,
                        displayName,
                        customName,
                        resolvedPersona.id(),
                        safe(profile.model),
                        prompt));
            }
        } else {
            // Offline maid roster
            for (AiGirlPersona maid : config.resolvedOfflineMaids()) {
                CompanionAgent live = null;
                for (CompanionAgent candidate : liveMaids) {
                    if (candidate.persona() == maid) {
                        live = candidate;
                        break;
                    }
                }
                entries.add(buildEntry(
                        "maid:" + maid.id(),
                        false,
                        true,
                        false,
                        true,
                        live,
                        player,
                        live != null ? live.asEntity().getName().getString() : maid.defaultNameZh(),
                        "",
                        maid.id(),
                        "离线灵侍",
                        ""));
            }
        }

        String squadLeaderSlotId = XiaoxiangSquadService.resolveActiveLeaderSlotId(server, player.getUUID());
        boolean squadAutoDispatch = XiaoxiangSquadService.isAutoDispatchEnabled();

        return new S2CRosterSnapshotPacket(
                openScreen,
                openCultivationDirectly,
                editable,
                apiMode,
                hasPrimaryApi,
                primaryModelSummary,
                safe(feedback),
                squadAutoDispatch,
                squadLeaderSlotId,
                entries);
    }

    private static S2CRosterSnapshotPacket.RosterEntry buildEntry(
            String slotId,
            boolean isPrimary,
            boolean enabled,
            boolean apiEnabled,
            boolean usable,
            CompanionAgent live,
            ServerPlayer owner,
            String displayName,
            String customName,
            String personaId,
            String model,
            String prompt) {
        boolean spawned = live != null;
        boolean sameDim = false;
        int entityId = -1;
        String dimId = "";
        int dist = -1;
        float hp = 0.0f;
        float maxHp = 20.0f;
        String task = enabled ? (usable ? "未召唤" : "API未就绪") : "休眠中";
        String realm = "未初始化";
        long prog = 0L;
        long maxProg = 100L;
        boolean canBreak = false;
        float breakthroughChance = 0.0F;
        String breakthroughHint = "";
        boolean meditating = false;
        boolean onCushion = false;
        boolean inTribulation = false;
        int tribRemaining = 0;
        float ambientQi = 0.0F;
        float qiEfficiency = 1.0F;
        String domQiElement = "纯灵";
        String equipSummary = "未在场";
        long curQi = 0L;
        long maxQi = 100L;
        String rootName = "未知";
        String alchemyRank = "未入门";
        String refiningRank = "未入门";
        String sectSummary = "散修";
        String combatStance = XiaoxiangCombatTactics.getStanceForSlot(slotId).id();
        String zhenyuanStyle = XiaoxiangZhenyuanService.getStyleForSlot(slotId).id();
        boolean autoSediment = XiaoxiangZhenyuanService.isAutoSedimentForSlot(slotId);
        String zhenyuanSummary = "真元:未初始化";
        boolean swordFlying = false;
        boolean canSwordFly = false;
        int techCap = 1;
        List<String> equippedTechs = new ArrayList<>();
        List<String> learnedTechs = new ArrayList<>();
        List<String> learnedSpells = new ArrayList<>();

        if (live != null) {
            LivingEntity actor = live.asEntity();
            sameDim = actor.level() == owner.serverLevel();
            entityId = actor.getId();
            dimId = actor.level().dimension().location().toString();
            dist = sameDim ? Math.round(actor.distanceTo(owner)) : -1;
            hp = actor.getHealth();
            maxHp = actor.getMaxHealth();
            equipSummary = CompanionStudyService.summarizeEquipment(live);
            if (actor.level() instanceof ServerLevel sl) {
                NaturalQiSpawner.LocalQiReading reading = NaturalQiSpawner.localReading(sl, actor.blockPosition());
                ambientQi = (float) reading.orbsPerSecond();
                domQiElement = reading.dominantElement().displayName().getString();
            }
            String statusText = live.taskStatusText();
            task = (statusText != null && !statusText.isBlank())
                    ? statusText
                    : formatActionLabel(live.action().type());
            if (actor instanceof AiPlayerEntity ap) {
                if (ap.level() instanceof ServerLevel sl) {
                    onCushion = XiaoxiangActionHandler.isSeatedOnValidCushion(ap, sl);
                }
                CultivationData data = CultivationCapability.get((Player) ap).orElse(null);
                if (data != null) {
                    realm = CultivationCompanionGuards.formatRealmSummary(data);
                    prog = data.getCultivationProgress();
                    maxProg = Math.max(1L, data.getMaxCultivation());
                    canBreak = data.canBreakthrough();
                    breakthroughChance = (float) BreakthroughChance.displayTotal(data);
                    String blocker = XiaoxiangActionHandler.describeBreakthroughBlocker(ap, data);
                    if (!blocker.isEmpty()) {
                        breakthroughHint = blocker;
                    } else if (breakthroughChance < 80.0F) {
                        String pill = XiaoxiangActionHandler.recommendedBreakthroughPillName(data);
                        if (!pill.isEmpty()) {
                            breakthroughHint = "放「" + pill + "」进背包可自动服丹（每颗+5%成功率）";
                        }
                    }
                    meditating = data.isMeditating();
                    inTribulation = data.isInTribulation();
                    tribRemaining = data.getTribulationStrikesRemaining();
                    qiEfficiency = (float) PlayerQiConsumer.cultivationEfficiencyPerParticleAverage(
                            (Player) ap, data, QiElement.PURE);
                    curQi = data.getCurrentQi();
                    maxQi = Math.max(1L, data.getMaxQi());
                    rootName = Component.translatable(data.getSpiritRoot().translationKey()).getString();
                    alchemyRank = data.getAlchemyRank().displayName().getString();
                    refiningRank = data.getRefiningRank().displayName().getString();
                    swordFlying = SwordFlightHandler.isActive(data);
                    canSwordFly = Spell.canUseAtRealm(Spell.SWORD_FLIGHT, data.getRealm());
                    zhenyuanSummary = XiaoxiangZhenyuanService.buildCompactSummary(data);
                    String sId = data.getSectId();
                    if (sId != null && !sId.isBlank()) {
                        String sName = (data.getSectName() != null && !data.getSectName().isBlank()) ? data.getSectName() : sId;
                        int contrib = ap.level() instanceof ServerLevel sl
                                ? SectSavedData.get(sl).memberContribution(sId, ap.getUUID())
                                : 0;
                        sectSummary = sName + "·贡献" + contrib;
                    } else {
                        sectSummary = "散修";
                    }
                    techCap = Math.max(1, data.humanTechniqueCapacity());
                    for (String tid : data.getEquippedTechniqueIds()) {
                        Technique t = Technique.byId(tid);
                        if (t != null) {
                            equippedTechs.add(t.id() + "|" + t.displayName().getString());
                        }
                    }
                    for (String tid : data.getLearnedTechniques()) {
                        Technique t = Technique.byId(tid);
                        if (t != null) {
                            learnedTechs.add(t.id() + "|" + t.displayName().getString());
                        }
                    }
                    for (String sid : data.getLearnedSpells()) {
                        Spell sp = Spell.byId(sid);
                        if (sp != null) {
                            String spName = sp.displayNameForRealm(data.getRealm()).getString();
                            boolean active = sp.type() == SpellType.ACTIVE && !sp.isEscapeTechnique();
                            learnedSpells.add(sp.id() + "|" + spName + "|" + (active ? "1" : "0"));
                        }
                    }
                } else {
                    realm = "凡人";
                }
            } else if (actor instanceof AiCompanionEntity) {
                realm = "离线灵侍";
            }
        }
        return new S2CRosterSnapshotPacket.RosterEntry(
                slotId,
                isPrimary,
                enabled,
                apiEnabled,
                usable,
                spawned,
                sameDim,
                entityId,
                displayName,
                customName,
                personaId,
                model,
                prompt,
                dimId,
                dist,
                hp,
                maxHp,
                task,
                realm,
                prog,
                maxProg,
                canBreak,
                breakthroughChance,
                breakthroughHint,
                meditating,
                onCushion,
                inTribulation,
                tribRemaining,
                ambientQi,
                qiEfficiency,
                domQiElement,
                equipSummary,
                curQi,
                maxQi,
                rootName,
                alchemyRank,
                refiningRank,
                sectSummary,
                combatStance,
                zhenyuanStyle,
                autoSediment,
                zhenyuanSummary,
                swordFlying,
                canSwordFly,
                techCap,
                equippedTechs,
                learnedTechs,
                learnedSpells);
    }

    private static CompanionAgent resolveSpecificCompanion(
            List<CompanionAgent> owned, String slotId, int targetEntityId) {
        if (slotId != null && !slotId.isBlank()) {
            if (slotId.startsWith("maid:")) {
                String maidId = slotId.substring("maid:".length());
                for (CompanionAgent c : owned) {
                    if (!c.isPlayerAgent() && c.persona().id().equalsIgnoreCase(maidId)) {
                        return c;
                    }
                }
            } else {
                for (CompanionAgent c : owned) {
                    if (slotId.equals(c.apiSlotId())) {
                        return c;
                    }
                }
            }
        }
        if (targetEntityId >= 0) {
            for (CompanionAgent c : owned) {
                if (c.asEntity().getId() == targetEntityId) {
                    return c;
                }
            }
        }
        return null;
    }

    private static AiCompanionConfig loadWorldConfig(MinecraftServer server) {
        return AiCompanionMod.configStore()
                .loadWorldConfig(server.getWorldPath(LevelResource.ROOT))
                .copy()
                .sanitize();
    }

    private static LlmApiProfile findUsableTemplateProfile(AiCompanionConfig config) {
        LlmApiProfile primary = config.primaryApiProfile();
        if (primary.isUsable()) {
            return primary;
        }
        for (LlmApiProfile p : config.usableApiProfiles()) {
            if (p != null && p.isUsable()) {
                return p;
            }
        }
        return null;
    }

    private static String allocateNextSlotId(AiCompanionConfig config) {
        Set<String> used = new HashSet<>();
        used.add("api-1");
        for (LlmApiProfile extra : config.extraApiProfiles) {
            if (extra != null && extra.id != null) {
                used.add(extra.id);
            }
        }
        int n = 2;
        while (!used.add("api-" + n)) {
            n++;
        }
        return "api-" + n;
    }

    private static String allocateFreshIdentitySlotId(
            MinecraftServer server, UUID ownerUuid, String preferredSlotId, AiCompanionConfig config) {
        Set<String> activeIdentities = new HashSet<>();
        if (config != null) {
            for (LlmApiProfile p : config.allApiProfiles()) {
                if (p != null && p.id != null && !p.id.isBlank()) {
                    activeIdentities.add(CompanionRosterStore.resolveIdentitySlotId(p.id));
                }
            }
        }
        Path playerdataDir = server == null
                ? null
                : server.getWorldPath(LevelResource.ROOT).resolve("playerdata");

        if (isIdentityAvailable(preferredSlotId, activeIdentities, playerdataDir, ownerUuid)) {
            return preferredSlotId;
        }
        for (int n = 2; n <= 999; n++) {
            String candidate = "api-" + n;
            if (isIdentityAvailable(candidate, activeIdentities, playerdataDir, ownerUuid)) {
                return candidate;
            }
        }
        return "char-" + Long.toString(System.currentTimeMillis(), 36);
    }

    private static boolean isIdentityAvailable(
            String candidate, Set<String> activeIdentities, Path playerdataDir, UUID ownerUuid) {
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        if (activeIdentities.contains(candidate) || CompanionRosterStore.isIdentitySlotInUse(candidate)) {
            return false;
        }
        if (playerdataDir == null || ownerUuid == null) {
            return true;
        }
        UUID rawUuid = CompanionRosterStore.withoutIdentityRemap(
                () -> AiCompanionManager.deterministicPlayerUuid(ownerUuid, candidate));
        Path datFile = playerdataDir.resolve(rawUuid.toString() + ".dat");
        return !Files.exists(datFile);
    }

    private static void dismissOwnedSlot(MinecraftServer server, UUID ownerUuid, String slotId) {
        if (server == null || ownerUuid == null || slotId == null || slotId.isBlank()) {
            return;
        }
        for (CompanionAgent agent : CultivationCompanionGuards.findAllOwnedCompanions(server, ownerUuid)) {
            if (agent != null && slotId.equals(agent.apiSlotId())) {
                LivingEntity actor = agent.asEntity();
                if (actor != null && actor.isPassenger()) {
                    actor.stopRiding();
                }
                agent.dismissAgent(server);
            }
        }
    }

    private static void initializeCompanionForSlot(MinecraftServer server, UUID ownerUuid, String slotId) {
        if (server == null || ownerUuid == null || slotId == null || slotId.isBlank()) {
            return;
        }
        for (CompanionAgent agent : CultivationCompanionGuards.findAllOwnedCompanions(server, ownerUuid)) {
            if (slotId.equals(agent.apiSlotId()) && agent instanceof AiPlayerEntity ap) {
                CultivationCompanionGuards.sanitizeRevivedAiPlayer(ap, "roster-wake");
                CultivationCompanionGuards.ensureOriginInitialized(ap);
                break;
            }
        }
    }

    private static AiGirlPersona resolveCore3dPersona(String personaId, AiGirlPersona fallback) {
        if (personaId == null || personaId.isBlank()) {
            return fallback;
        }
        AiGirlPersona p = AiGirlPersona.byId(personaId.strip());
        return p.isCore3d() && p.id().equalsIgnoreCase(personaId.strip()) ? p : fallback;
    }

    private static String resolveDisplayName(LlmApiProfile profile, boolean zh) {
        String custom = CompanionRosterStore.getCustomName(profile.id);
        if (!custom.isBlank()) {
            return custom;
        }
        AiGirlPersona p = AiGirlPersonaResolver.resolveProfile(profile);
        return (p.isCore3d() ? p : AiGirlPersona.OPENAI).defaultName(zh);
    }

    private static String formatActionLabel(AiActionCommand.ActionType type) {
        if (type == null) {
            return "空闲";
        }
        return switch (type) {
            case FOLLOW_PLAYER -> "跟随中";
            case DEFEND_PLAYER -> "贴身护卫";
            case ATTACK_HOSTILE -> "战斗中";
            case MINE_BLOCK -> "采集中";
            case INTERACT_BLOCK -> "修仙/交互中";
            case WANDER_EXPLORE -> "探索中";
            case BUILD_HOUSE -> "建造中";
            case ORGANIZE_CHEST -> "整理箱子";
            case REST_IDLE, CHAT_ONLY -> "待命";
            default -> type.name().toLowerCase(Locale.ROOT);
        };
    }

    private static String shortHost(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return "未配置";
        }
        String s = baseUrl.replaceFirst("^https?://", "");
        int slash = s.indexOf('/');
        return slash > 0 ? s.substring(0, slash) : s;
    }

    private static String cleanShort(String s, int maxLen) {
        if (s == null) {
            return "";
        }
        String trimmed = s.strip();
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
