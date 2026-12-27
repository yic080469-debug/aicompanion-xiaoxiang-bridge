package com.aicompanion.xiaoxiang.client;

import com.aicompanion.persona.AiGirlPersona;
import com.aicompanion.xiaoxiang.network.C2SRosterActionPacket;
import com.aicompanion.xiaoxiang.network.S2CRosterSnapshotPacket;
import com.aicompanion.xiaoxiang.network.XiaoxiangNetwork;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * Interactive Companion Roster, Direct Teleport & Cultivation Control Screen:
 * - LIST: View all companions (up to 12), 1-click teleport to player, open cultivation/chat/backpack, sleep/wake, edit, remove
 * - CULTIVATION: Visual realm/progress/qi bars, equipped & learned techniques (click to equip/switch),
 *   learned spells (click to cast), and 1-click meditate/breakthrough/study books/alchemy/talisman/pill/formation buttons
 * - ADD / EDIT: 1-click add new companion reusing primary API (or custom API) with 12 selectable 3D skins & role presets
 */
public final class CompanionRosterScreen extends Screen {
    private static final int CARD_HEIGHT = 54;
    private static final int CARD_GAP = 4;
    private static final int CARD_STEP = CARD_HEIGHT + CARD_GAP;

    private static final AiGirlPersona[] CORE_PERSONAS = AiGirlPersona.core3dPersonas().toArray(AiGirlPersona[]::new);

    private static final String[] PRESET_LABELS = {
            "全能修仙道友",
            "剑修护道使",
            "丹符灵侍",
            "采集挖矿搭子"
    };
    private static final String[] PRESET_PROMPTS = {
            "你是玩家的修仙道友，默契活泼，主动跟随探索、护道战斗，并协助打坐修炼、炼丹、画符与布阵，说话简洁自然。",
            "你是玩家的贴身剑修护道伙伴，果断沉稳，优先贴身保护玩家安全、清理周围敌怪妖兽，空闲时打坐修炼。",
            "你是温柔细心的丹符灵侍，优先协助炼丹、画符、整理箱子、收集药材与灵石，战斗时适时服丹施法支援。",
            "你是勤劳开朗的采矿与灵材收集搭子，主动挖矿、收集掉落物、搭建据点，发现稀有矿石或遗迹及时提醒队友。"
    };

    private enum Mode {
        LIST,
        CULTIVATION,
        ADD,
        EDIT
    }

    private final Screen parent;
    private S2CRosterSnapshotPacket snapshot;
    private Mode mode = Mode.LIST;
    private String selectedCultSlotId = "";
    private int preferredEntityId = -1;

    private int left;
    private int right;
    private int panelWidth;
    private int top;
    private int listTop;
    private int listBottom;
    private int scrollIndex;
    private int techPage;
    private int spellPage;
    private String pendingDeleteSlotId = "";

    // Form state (persisted across resize / rebuildWidgets)
    private String editingSlotId = "";
    private String formName = "";
    private String formPersonaId = AiGirlPersona.QWEN.id();
    private String formPrompt = PRESET_PROMPTS[0];
    private boolean formReusePrimaryApi = true;
    private String formCustomUrl = "";
    private String formCustomKey = "";
    private String formCustomModel = "";
    private String localFeedback = "";

    private EditBox nameBox;
    private EditBox promptBox;
    private EditBox urlBox;
    private EditBox keyBox;
    private EditBox modelBox;

    public CompanionRosterScreen(Screen parent) {
        this(parent, null, false, -1);
    }

    public CompanionRosterScreen(Screen parent, S2CRosterSnapshotPacket initialSnapshot) {
        this(parent, initialSnapshot, initialSnapshot != null && initialSnapshot.openCultivationDirectly(), -1);
    }

    public static CompanionRosterScreen openCultivation(Screen parent, int preferredEntityId) {
        return new CompanionRosterScreen(parent, null, true, preferredEntityId);
    }

    private CompanionRosterScreen(
            Screen parent, S2CRosterSnapshotPacket initialSnapshot, boolean startInCultivation, int preferredEntityId) {
        super(Component.literal("AI 伙伴人员与修仙管理"));
        this.parent = parent;
        this.snapshot = initialSnapshot;
        this.preferredEntityId = preferredEntityId;
        if (startInCultivation) {
            this.mode = Mode.CULTIVATION;
        }
    }

    public void applySnapshot(S2CRosterSnapshotPacket pkt) {
        this.snapshot = pkt;
        if (pkt != null && pkt.feedbackMessage() != null && !pkt.feedbackMessage().isBlank()) {
            this.localFeedback = pkt.feedbackMessage();
        }
        this.pendingDeleteSlotId = "";
        if (pkt != null && pkt.openCultivationDirectly()) {
            this.mode = Mode.CULTIVATION;
        }
        if ((this.mode == Mode.ADD || this.mode == Mode.EDIT) && pkt != null && pkt.feedbackMessage() != null
                && (pkt.feedbackMessage().startsWith("已新增") || pkt.feedbackMessage().startsWith("已更新"))) {
            this.mode = Mode.LIST;
        }
        this.rebuildWidgets();
    }

    @Override
    protected void init() {
        this.panelWidth = Math.min(580, this.width - 16);
        this.left = (this.width - this.panelWidth) / 2;
        this.right = this.left + this.panelWidth;
        this.top = Math.min(16, Math.max(6, this.height / 24));

        if (this.snapshot == null) {
            XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.requestRoster());
        }

        switch (this.mode) {
            case LIST -> initListMode();
            case CULTIVATION -> initCultivationMode();
            case ADD, EDIT -> initFormMode();
        }
    }

    private void initListMode() {
        int toolbarY = this.top + 28;
        boolean editable = this.snapshot != null && this.snapshot.editable();
        int count = this.snapshot == null ? 0 : this.snapshot.entries().size();
        boolean canAdd = editable && count < 12;

        Button addBtn = addRowButton(
                Component.literal("+ 新增伙伴").withStyle(canAdd ? ChatFormatting.GREEN : ChatFormatting.GRAY),
                toolbarY, 0, 5,
                b -> openAddForm());
        addBtn.active = canAdd;

        addRowButton(
                Component.literal("全体到我身边").withStyle(ChatFormatting.AQUA),
                toolbarY, 1, 5,
                b -> {
                    this.localFeedback = "正在复活/召唤并传送全部启用伙伴到你身边…";
                    XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.teleportToMe("", -1));
                });

        addRowButton(
                Component.literal("全员护卫"),
                toolbarY, 2, 5,
                b -> XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.quickOrder("", -1, "DEFEND")));

        boolean squadAuto = this.snapshot == null || this.snapshot.squadAutoDispatch();
        Component autoLabel = squadAuto
                ? Component.literal("自动排班:开").withStyle(ChatFormatting.GREEN)
                : Component.literal("自动排班:关").withStyle(ChatFormatting.GRAY);
        addRowButton(
                autoLabel,
                toolbarY, 3, 5,
                b -> {
                    this.localFeedback = squadAuto ? "正在关闭队长空闲自动排班…" : "正在开启队长空闲自动排班…";
                    XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.toggleSquadAuto());
                });

        addRowButton(
                Component.literal("刷新列表"),
                toolbarY, 4, 5,
                b -> {
                    this.localFeedback = "正在刷新伙伴状态…";
                    XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.requestRoster());
                });

        this.listTop = this.top + 66;
        this.listBottom = this.height - 32;

        List<S2CRosterSnapshotPacket.RosterEntry> entries =
                this.snapshot == null ? List.of() : this.snapshot.entries();
        int visible = Math.max(1, (this.listBottom - this.listTop) / CARD_STEP);
        int maxScroll = Math.max(0, entries.size() - visible);
        this.scrollIndex = Mth.clamp(this.scrollIndex, 0, maxScroll);

        int end = Math.min(entries.size(), this.scrollIndex + visible);
        for (int i = this.scrollIndex; i < end; i++) {
            S2CRosterSnapshotPacket.RosterEntry entry = entries.get(i);
            int cardY = this.listTop + (i - this.scrollIndex) * CARD_STEP;
            addCardButtons(entry, cardY, editable, entries.size());
        }

        if (maxScroll > 0) {
            int scrollX = this.right - 16;
            Button upBtn = Button.builder(Component.literal("▲"), b -> {
                if (this.scrollIndex > 0) {
                    this.scrollIndex--;
                    this.rebuildWidgets();
                }
            }).bounds(scrollX, this.listTop, 14, 16).build();
            upBtn.active = this.scrollIndex > 0;
            this.addRenderableWidget(upBtn);

            Button downBtn = Button.builder(Component.literal("▼"), b -> {
                if (this.scrollIndex < maxScroll) {
                    this.scrollIndex++;
                    this.rebuildWidgets();
                }
            }).bounds(scrollX, Math.max(this.listTop + 20, this.listBottom - 18), 14, 16).build();
            downBtn.active = this.scrollIndex < maxScroll;
            this.addRenderableWidget(downBtn);
        }

        int footerY = this.height - 26;
        addRowButton(Component.literal("打开 API 高级设置"), footerY, 0, 2, b -> {
            Minecraft mc = this.minecraft;
            if (mc != null && mc.player != null) {
                mc.setScreen(null);
                mc.player.connection.sendCommand("aicompanion config");
            }
        });
        addRowButton(Component.literal("返回"), footerY, 1, 2, b -> this.onClose());
    }

    private void addCardButtons(
            S2CRosterSnapshotPacket.RosterEntry entry, int cardY, boolean editable, int totalCount) {
        boolean isMaid = entry.slotId().startsWith("maid:");
        boolean showApiToggle = editable && !isMaid;
        boolean showToggle = editable && !isMaid;
        boolean showEdit = editable && !isMaid;
        boolean showDelete = editable && (!entry.isPrimary() || totalCount > 1);

        int btnY = cardY + 31;
        int btnH = 18;
        int availW = this.panelWidth - 26;
        int x = this.left + 6;
        int gap = 3;

        boolean needsRevive = !entry.spawned() && entry.enabled() && entry.usable();
        int tpW = needsRevive ? 54 : 44;
        int equipW = 34;
        int cultW = 34;
        int chatW = 32;
        int bagW = 32;
        int apiW = showApiToggle ? 44 : 0;
        int toggleW = showToggle ? 34 : 0;
        int editW = showEdit ? 32 : 0;
        int delW = showDelete ? (entry.slotId().equals(this.pendingDeleteSlotId) ? 50 : 32) : 0;

        int needed = tpW + equipW + cultW + chatW + bagW + apiW + toggleW + editW + delW + gap * 8;
        if (needed > availW) {
            gap = 2;
            tpW = needsRevive ? 48 : 38;
            equipW = 29;
            cultW = 29;
            chatW = 28;
            bagW = 28;
            if (showApiToggle) apiW = 38;
            if (showToggle) toggleW = 29;
            if (showEdit) editW = 28;
            if (showDelete) delW = entry.slotId().equals(this.pendingDeleteSlotId) ? 44 : 28;
        }

        Component tpLabel = needsRevive
                ? Component.literal("复活/召唤").withStyle(ChatFormatting.GREEN)
                : Component.literal("到身边").withStyle(ChatFormatting.AQUA);
        Button tpBtn = Button.builder(
                tpLabel,
                b -> {
                    this.localFeedback = needsRevive
                            ? "正在复活/召唤「" + entry.displayName() + "」到你身边…"
                            : "正在将「" + entry.displayName() + "」传送到你身边…";
                    XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.teleportToMe(entry.slotId(), entry.entityId()));
                }).bounds(x, btnY, tpW, btnH).build();
        tpBtn.active = entry.enabled() && entry.usable();
        this.addRenderableWidget(tpBtn);
        x += tpW + gap;

        Button equipBtn = Button.builder(
                Component.literal("装备").withStyle(ChatFormatting.LIGHT_PURPLE),
                b -> XiaoxiangNetwork.sendToServer(
                        C2SRosterActionPacket.quickOrder(entry.slotId(), entry.entityId(), "OPEN_EQUIPMENT")))
                .bounds(x, btnY, equipW, btnH).build();
        equipBtn.active = entry.spawned();
        this.addRenderableWidget(equipBtn);
        x += equipW + gap;

        Button cultBtn = Button.builder(
                Component.literal("修仙").withStyle(ChatFormatting.GOLD),
                b -> {
                    this.selectedCultSlotId = entry.slotId();
                    this.techPage = 0;
                    this.spellPage = 0;
                    this.mode = Mode.CULTIVATION;
                    this.localFeedback = "";
                    this.rebuildWidgets();
                }).bounds(x, btnY, cultW, btnH).build();
        cultBtn.active = entry.spawned();
        this.addRenderableWidget(cultBtn);
        x += cultW + gap;

        Button chatBtn = Button.builder(
                Component.literal("对话"),
                b -> XiaoxiangNetwork.sendToServer(
                        C2SRosterActionPacket.quickOrder(entry.slotId(), entry.entityId(), "OPEN_DIALOG")))
                .bounds(x, btnY, chatW, btnH).build();
        chatBtn.active = entry.spawned();
        this.addRenderableWidget(chatBtn);
        x += chatW + gap;

        Button bagBtn = Button.builder(
                Component.literal("背包"),
                b -> XiaoxiangNetwork.sendToServer(
                        C2SRosterActionPacket.quickOrder(entry.slotId(), entry.entityId(), "OPEN_BACKPACK")))
                .bounds(x, btnY, bagW, btnH).build();
        bagBtn.active = entry.spawned();
        this.addRenderableWidget(bagBtn);
        x += bagW + gap;

        if (showApiToggle) {
            Component apiLabel = entry.apiEnabled()
                    ? Component.literal("API:开").withStyle(ChatFormatting.AQUA)
                    : Component.literal("API:关").withStyle(ChatFormatting.GRAY);
            this.addRenderableWidget(Button.builder(apiLabel, b -> {
                this.localFeedback = entry.apiEnabled()
                        ? "正在关闭「" + entry.displayName() + "」的 API（切为纯本地修仙）…"
                        : "正在开启「" + entry.displayName() + "」的 API…";
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.toggleApi(entry.slotId()));
            }).bounds(x, btnY, apiW, btnH).build());
            x += apiW + gap;
        }

        if (showToggle) {
            Component toggleLabel = entry.enabled()
                    ? Component.literal("休眠").withStyle(ChatFormatting.YELLOW)
                    : Component.literal("启用").withStyle(ChatFormatting.GREEN);
            this.addRenderableWidget(Button.builder(toggleLabel, b -> {
                this.localFeedback = entry.enabled()
                        ? "正在让「" + entry.displayName() + "」休眠…"
                        : "正在唤醒「" + entry.displayName() + "」…";
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.toggleEnabled(entry.slotId()));
            }).bounds(x, btnY, toggleW, btnH).build());
            x += toggleW + gap;
        }

        if (showEdit) {
            this.addRenderableWidget(Button.builder(Component.literal("编辑"), b -> openEditForm(entry))
                    .bounds(x, btnY, editW, btnH).build());
            x += editW + gap;
        }

        if (showDelete) {
            boolean confirming = entry.slotId().equals(this.pendingDeleteSlotId);
            Component delLabel = confirming
                    ? Component.literal("确认删除?").withStyle(ChatFormatting.RED)
                    : Component.literal("删除").withStyle(ChatFormatting.GRAY);
            this.addRenderableWidget(Button.builder(delLabel, b -> {
                if (!confirming) {
                    this.pendingDeleteSlotId = entry.slotId();
                    this.localFeedback = "再次点击「确认删除?」将移除「" + entry.displayName() + "」。";
                    this.rebuildWidgets();
                } else {
                    this.pendingDeleteSlotId = "";
                    this.localFeedback = "正在移除「" + entry.displayName() + "」…";
                    XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.removeCompanion(entry.slotId()));
                }
            }).bounds(x, btnY, delW, btnH).build());
        }
    }

    private S2CRosterSnapshotPacket.RosterEntry resolveCultivationEntry() {
        if (this.snapshot == null || this.snapshot.entries().isEmpty()) {
            return null;
        }
        List<S2CRosterSnapshotPacket.RosterEntry> entries = this.snapshot.entries();
        if (!this.selectedCultSlotId.isBlank()) {
            for (S2CRosterSnapshotPacket.RosterEntry e : entries) {
                if (this.selectedCultSlotId.equals(e.slotId())) {
                    return e;
                }
            }
        }
        if (this.preferredEntityId >= 0) {
            for (S2CRosterSnapshotPacket.RosterEntry e : entries) {
                if (e.entityId() == this.preferredEntityId) {
                    this.selectedCultSlotId = e.slotId();
                    return e;
                }
            }
        }
        for (S2CRosterSnapshotPacket.RosterEntry e : entries) {
            if (e.spawned()) {
                this.selectedCultSlotId = e.slotId();
                return e;
            }
        }
        this.selectedCultSlotId = entries.get(0).slotId();
        return entries.get(0);
    }

    private void initCultivationMode() {
        S2CRosterSnapshotPacket.RosterEntry entry = resolveCultivationEntry();
        int footerY = this.height - 26;
        if (entry == null) {
            addRowButton(Component.literal("返回伙伴列表"), footerY, 0, 1, b -> {
                this.mode = Mode.LIST;
                this.rebuildWidgets();
            });
            return;
        }

        // Row 1..Row 4: 16 one-click cultivation, sect & growth strategy buttons (4x4 compact grid)
        int row1Y = this.top + 85;
        int row2Y = row1Y + 19;
        int row3Y = row2Y + 19;
        int row4Y = row3Y + 19;
        boolean online = entry.spawned();

        Component medLabel = entry.meditating()
                ? Component.literal("起身收功").withStyle(ChatFormatting.YELLOW)
                : Component.literal("蒲团打坐").withStyle(ChatFormatting.GREEN);
        Button medBtn = addCompactRowButton(medLabel, row1Y, 0, 4, b -> {
            String cmd = entry.meditating() ? "meditate:stop" : "meditate";
            XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), cmd));
        });
        medBtn.active = online;

        boolean lockedRoot = entry.breakthroughHint().contains("未启灵") || entry.breakthroughHint().contains("缺少");
        Component brkLabel = entry.inTribulation()
                ? Component.literal("⚡ 渡劫中(" + entry.tribulationRemaining() + ")").withStyle(ChatFormatting.LIGHT_PURPLE)
                : (lockedRoot
                        ? Component.literal(String.format(Locale.ROOT, "需破境丹 (%.0f%%)", entry.breakthroughChancePct())).withStyle(ChatFormatting.RED)
                        : (entry.canBreakthrough()
                                ? Component.literal(String.format(Locale.ROOT, "★ 渡劫突破 (%.0f%%)", entry.breakthroughChancePct())).withStyle(ChatFormatting.GOLD)
                                : Component.literal(String.format(Locale.ROOT, "渡劫突破 (%.0f%%)", entry.breakthroughChancePct()))));
        Button brkBtn = addCompactRowButton(brkLabel, row1Y, 1, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "breakthrough")));
        brkBtn.active = online;

        Button equipBtn = addCompactRowButton(Component.literal("查看/换装备").withStyle(ChatFormatting.LIGHT_PURPLE), row1Y, 2, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.quickOrder(entry.slotId(), entry.entityId(), "OPEN_EQUIPMENT")));
        equipBtn.active = online;

        Button studyBtn = addCompactRowButton(Component.literal("参悟背包秘籍").withStyle(ChatFormatting.AQUA), row1Y, 3, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "study")));
        studyBtn.active = online;

        Button refineBtn = addCompactRowButton(Component.literal("开炉炼丹"), row2Y, 0, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "refine")));
        refineBtn.active = online;

        Button forgeBtn = addCompactRowButton(Component.literal("开炉炼器").withStyle(ChatFormatting.GOLD), row2Y, 1, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "forge")));
        forgeBtn.active = online;

        Button talismanBtn = addCompactRowButton(Component.literal("画灵符"), row2Y, 2, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "talisman")));
        talismanBtn.active = online;

        Button pillBtn = addCompactRowButton(Component.literal("服丹 / 灵石"), row2Y, 3, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "pill")));
        pillBtn.active = online;

        Button farmBtn = addCompactRowButton(Component.literal("打理灵田").withStyle(ChatFormatting.GREEN), row3Y, 0, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "farm")));
        farmBtn.active = online;

        Button tradeBtn = addCompactRowButton(Component.literal("修士交易").withStyle(ChatFormatting.YELLOW), row3Y, 1, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "trade")));
        tradeBtn.active = online;

        Component flyLabel = entry.swordFlying()
                ? Component.literal("收剑落地").withStyle(ChatFormatting.YELLOW)
                : (entry.canSwordFly()
                        ? Component.literal("御剑飞行").withStyle(ChatFormatting.AQUA)
                        : Component.literal("御剑(需筑基)").withStyle(ChatFormatting.GRAY));
        Button flyBtn = addCompactRowButton(flyLabel, row3Y, 2, 4, b -> {
            String cmd = entry.swordFlying() ? "fly:stop" : "fly";
            XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), cmd));
        });
        flyBtn.active = online;

        Button sectTaskBtn = addCompactRowButton(Component.literal("宗门任务").withStyle(ChatFormatting.GOLD), row3Y, 3, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "sect_task")));
        sectTaskBtn.active = online;

        Button zhenyuanBtn = addCompactRowButton(formatZhenyuanStyleLabel(entry.zhenyuanStyle()), row4Y, 0, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "zhenyuan:cycle")));
        zhenyuanBtn.active = online;

        Component sedLabel = entry.autoSediment()
                ? Component.literal("自动沉淀:开").withStyle(ChatFormatting.GREEN)
                : Component.literal("自动沉淀:关").withStyle(ChatFormatting.GRAY);
        Button sedBtn = addCompactRowButton(sedLabel, row4Y, 1, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "sediment:toggle")));
        sedBtn.active = online;

        Button sectShopBtn = addCompactRowButton(Component.literal("宗门淘书").withStyle(ChatFormatting.GOLD), row4Y, 2, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "sect_shop")));
        sectShopBtn.active = online;

        Button stanceBtn = addCompactRowButton(formatStanceButtonLabel(entry.combatStance()), row4Y, 3, 4, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "stance:cycle")));
        stanceBtn.active = online;

        // Learned Techniques paginated grid (left-click: equip / promote to main; Shift+click: unequip)
        Map<String, Integer> equippedRank = new HashMap<>();
        List<String> eqList = entry.equippedTechniques();
        for (int i = 0; i < eqList.size(); i++) {
            equippedRank.put(splitPart(eqList.get(i), 0), i);
        }

        int innerX = this.left + 6;
        int innerW = this.panelWidth - 12;
        int techHeaderY = row4Y + 20;
        int techStartY = techHeaderY + 11;
        List<String> learnedTechs = entry.learnedTechniques();
        int techCols = 3;
        int maxTechRows = computeMaxTechRows(techStartY, footerY);
        int techPerPage = maxTechRows * techCols;
        int techTotalPages = Math.max(1, (learnedTechs.size() + techPerPage - 1) / techPerPage);
        this.techPage = Mth.clamp(this.techPage, 0, techTotalPages - 1);
        int techOffset = this.techPage * techPerPage;
        int techCount = Math.min(techPerPage, Math.max(0, learnedTechs.size() - techOffset));
        int techGap = 4;
        int techW = (innerW - (techCols - 1) * techGap) / techCols;
        for (int i = 0; i < techCount; i++) {
            String raw = learnedTechs.get(techOffset + i);
            String tid = splitPart(raw, 0);
            String tName = splitPart(raw, 1);
            Integer slotIdx = equippedRank.get(tid);
            Component label;
            if (slotIdx != null && slotIdx == 0) {
                label = Component.literal("★主 " + tName).withStyle(ChatFormatting.GOLD);
            } else if (slotIdx != null) {
                label = Component.literal("✓辅 " + tName).withStyle(ChatFormatting.GREEN);
            } else {
                label = Component.literal("○ " + tName);
            }
            int r = i / techCols;
            int c = i % techCols;
            Button btn = Button.builder(label, b -> {
                String payload = Screen.hasShiftDown() ? "unequip:" + tid : tid;
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.toggleTechnique(entry.slotId(), entry.entityId(), payload));
            }).bounds(innerX + c * (techW + techGap), techStartY + r * 19, techW, 17).build();
            btn.active = online;
            this.addRenderableWidget(btn);
        }
        if (techTotalPages > 1) {
            int pBtnY = techHeaderY - 2;
            Button prevT = Button.builder(Component.literal("◀"), b -> {
                if (this.techPage > 0) {
                    this.techPage--;
                    this.rebuildWidgets();
                }
            }).bounds(this.right - 38, pBtnY, 15, 12).build();
            prevT.active = this.techPage > 0;
            this.addRenderableWidget(prevT);
            Button nextT = Button.builder(Component.literal("▶"), b -> {
                if (this.techPage < techTotalPages - 1) {
                    this.techPage++;
                    this.rebuildWidgets();
                }
            }).bounds(this.right - 21, pBtnY, 15, 12).build();
            nextT.active = this.techPage < techTotalPages - 1;
            this.addRenderableWidget(nextT);
        }

        // Learned Spells paginated grid (active spells cast directly on click)
        int techRows = Math.max(1, (techCount + techCols - 1) / techCols);
        int spellHeaderY = techStartY + techRows * 19 + 4;
        int spellStartY = spellHeaderY + 11;
        List<String> spells = entry.learnedSpells();
        int spellCols = 4;
        int maxSpellRows = Math.max(1, (footerY - 4 - spellStartY) / 19);
        int spellPerPage = Math.max(4, maxSpellRows * spellCols);
        int spellTotalPages = Math.max(1, (spells.size() + spellPerPage - 1) / spellPerPage);
        this.spellPage = Mth.clamp(this.spellPage, 0, spellTotalPages - 1);
        int spellOffset = this.spellPage * spellPerPage;
        int spellCount = Math.min(spellPerPage, Math.max(0, spells.size() - spellOffset));
        int spellGap = 4;
        int spellW = (innerW - (spellCols - 1) * spellGap) / spellCols;
        for (int i = 0; i < spellCount; i++) {
            String raw = spells.get(spellOffset + i);
            String sName = splitPart(raw, 1);
            boolean activeSpell = "1".equals(splitPart(raw, 2));
            Component label = activeSpell
                    ? Component.literal("⚡ " + sName).withStyle(ChatFormatting.AQUA)
                    : Component.literal("• " + sName).withStyle(ChatFormatting.GRAY);
            int r = i / spellCols;
            int c = i % spellCols;
            Button btn = Button.builder(label, b ->
                    XiaoxiangNetwork.sendToServer(
                            C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "spell:" + sName)))
                    .bounds(innerX + c * (spellW + spellGap), spellStartY + r * 19, spellW, 17).build();
            btn.active = online && activeSpell;
            this.addRenderableWidget(btn);
        }
        if (spellTotalPages > 1) {
            int pBtnY = spellHeaderY - 2;
            Button prevS = Button.builder(Component.literal("◀"), b -> {
                if (this.spellPage > 0) {
                    this.spellPage--;
                    this.rebuildWidgets();
                }
            }).bounds(this.right - 38, pBtnY, 15, 12).build();
            prevS.active = this.spellPage > 0;
            this.addRenderableWidget(prevS);
            Button nextS = Button.builder(Component.literal("▶"), b -> {
                if (this.spellPage < spellTotalPages - 1) {
                    this.spellPage++;
                    this.rebuildWidgets();
                }
            }).bounds(this.right - 21, pBtnY, 15, 12).build();
            nextS.active = this.spellPage < spellTotalPages - 1;
            this.addRenderableWidget(nextS);
        }

        // Footer bar (5 practical buttons including Loot Chests & Smart Stash)
        Button lootBtn = addRowButton(Component.literal("探宝摸箱").withStyle(ChatFormatting.GOLD), footerY, 0, 5, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "loot")));
        lootBtn.active = online;
        Button stashBtn = addRowButton(Component.literal("归仓存箱").withStyle(ChatFormatting.AQUA), footerY, 1, 5, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.cultivationCmd(entry.slotId(), entry.entityId(), "stash")));
        stashBtn.active = online;
        Button bagBtn = addRowButton(Component.literal("打开背包"), footerY, 2, 5, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.quickOrder(entry.slotId(), entry.entityId(), "OPEN_BACKPACK")));
        bagBtn.active = online;
        Button autoEqBtn = addRowButton(Component.literal("自动穿装").withStyle(ChatFormatting.GREEN), footerY, 3, 5, b ->
                XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.quickOrder(entry.slotId(), entry.entityId(), "AUTO_EQUIP_BEST")));
        autoEqBtn.active = online;
        addRowButton(Component.literal("返回列表"), footerY, 4, 5, b -> {
            this.mode = Mode.LIST;
            this.rebuildWidgets();
        });
    }

    private static Component formatZhenyuanStyleLabel(String styleId) {
        String s = styleId == null ? "" : styleId.toUpperCase(Locale.ROOT);
        return switch (s) {
            case "TANK" -> Component.literal("流派:保命").withStyle(ChatFormatting.GREEN);
            case "SWORD" -> Component.literal("流派:剑修").withStyle(ChatFormatting.RED);
            case "SPELL" -> Component.literal("流派:法修").withStyle(ChatFormatting.LIGHT_PURPLE);
            case "BALANCED" -> Component.literal("流派:均衡").withStyle(ChatFormatting.AQUA);
            case "MANUAL" -> Component.literal("流派:手动").withStyle(ChatFormatting.GRAY);
            default -> Component.literal("流派:智能").withStyle(ChatFormatting.GOLD);
        };
    }

    private static Component formatStanceButtonLabel(String stanceId) {
        String s = stanceId == null ? "" : stanceId.toUpperCase(Locale.ROOT);
        if ("DEFENSIVE".equals(s)) {
            return Component.literal("姿态:保守").withStyle(ChatFormatting.GREEN);
        }
        if ("AGGRESSIVE".equals(s)) {
            return Component.literal("姿态:主动").withStyle(ChatFormatting.RED);
        }
        return Component.literal("姿态:均衡").withStyle(ChatFormatting.AQUA);
    }

    private static int computeMaxTechRows(int techStartY, int footerY) {
        // Reserve at least 1 spell header + 1 spell row (~34px) above footer
        int availForTech = footerY - 38 - techStartY;
        return availForTech >= 38 ? 2 : 1;
    }

    private void initFormMode() {
        int y = this.top + 32;
        int innerX = this.left + 8;
        int innerW = this.panelWidth - 16;

        this.nameBox = new EditBox(this.font, innerX, y + 11, innerW, 18, Component.literal("自定义名称"));
        this.nameBox.setMaxLength(32);
        this.nameBox.setValue(this.formName);
        this.nameBox.setHint(Component.literal("留空则自动使用所选角色默认名，例如：小师妹 / 青莲剑侍"));
        this.nameBox.setResponder(v -> this.formName = v);
        this.addRenderableWidget(this.nameBox);
        y += 35;

        int cols = innerW >= 420 ? 6 : 4;
        int rows = (CORE_PERSONAS.length + cols - 1) / cols;
        int cellGap = 3;
        int cellW = (innerW - (cols - 1) * cellGap) / cols;
        int personaTop = y + 11;
        for (int i = 0; i < CORE_PERSONAS.length; i++) {
            AiGirlPersona p = CORE_PERSONAS[i];
            int r = i / cols;
            int c = i % cols;
            boolean selected = p.id().equalsIgnoreCase(this.formPersonaId);
            String shortName = p.defaultNameZh();
            Component label = selected
                    ? Component.literal("✓ " + shortName).withStyle(ChatFormatting.AQUA)
                    : Component.literal(shortName);
            Button btn = Button.builder(label, b -> {
                this.formPersonaId = p.id();
                this.rebuildWidgets();
            }).bounds(innerX + c * (cellW + cellGap), personaTop + r * 20, cellW, 18).build();
            this.addRenderableWidget(btn);
        }
        y = personaTop + rows * 20 + 6;

        int pCols = 4;
        int pGap = 3;
        int pW = (innerW - (pCols - 1) * pGap) / pCols;
        int presetTop = y + 11;
        for (int i = 0; i < PRESET_LABELS.length; i++) {
            final int idx = i;
            this.addRenderableWidget(Button.builder(Component.literal(PRESET_LABELS[i]), b -> {
                this.formPrompt = PRESET_PROMPTS[idx];
                if (this.promptBox != null) {
                    this.promptBox.setValue(this.formPrompt);
                }
            }).bounds(innerX + i * (pW + pGap), presetTop, pW, 18).build());
        }
        y = presetTop + 22;

        this.promptBox = new EditBox(this.font, innerX, y + 11, innerW, 18, Component.literal("性格与职责设定"));
        this.promptBox.setMaxLength(1024);
        this.promptBox.setValue(this.formPrompt);
        this.promptBox.setHint(Component.literal("可自定义性格/修仙职责提示词（留空则沿用默认设定）"));
        this.promptBox.setResponder(v -> this.formPrompt = v);
        this.addRenderableWidget(this.promptBox);
        y += 35;

        if (this.mode == Mode.ADD) {
            boolean hasPrimary = this.snapshot != null && this.snapshot.hasPrimaryApi();
            String primarySummary = this.snapshot == null ? "" : this.snapshot.primaryModelSummary();
            Component reuseLabel = this.formReusePrimaryApi
                    ? Component.literal("[✓] 复用当前主 API（免填密钥，推荐） · " + primarySummary).withStyle(ChatFormatting.GREEN)
                    : Component.literal("[ ] 使用独立自定义 API（点击切换回复用主 API）").withStyle(ChatFormatting.YELLOW);
            Button reuseBtn = Button.builder(reuseLabel, b -> {
                this.formReusePrimaryApi = !this.formReusePrimaryApi;
                this.rebuildWidgets();
            }).bounds(innerX, y, innerW, 18).build();
            if (!hasPrimary && this.snapshot != null && this.snapshot.apiMode()) {
                this.formReusePrimaryApi = false;
            }
            this.addRenderableWidget(reuseBtn);
            y += 22;

            if (!this.formReusePrimaryApi) {
                int halfW = (innerW - 4) / 2;
                this.urlBox = new EditBox(this.font, innerX, y, halfW, 18, Component.literal("Base URL"));
                this.urlBox.setMaxLength(512);
                this.urlBox.setValue(this.formCustomUrl);
                this.urlBox.setHint(Component.literal("Base URL (如 https://api.siliconflow.cn/v1)"));
                this.urlBox.setResponder(v -> this.formCustomUrl = v);
                this.addRenderableWidget(this.urlBox);

                this.modelBox = new EditBox(this.font, innerX + halfW + 4, y, innerW - halfW - 4, 18, Component.literal("模型名"));
                this.modelBox.setMaxLength(128);
                this.modelBox.setValue(this.formCustomModel);
                this.modelBox.setHint(Component.literal("模型名 (如 Pro/deepseek-ai/DeepSeek-V3)"));
                this.modelBox.setResponder(v -> this.formCustomModel = v);
                this.addRenderableWidget(this.modelBox);
                y += 22;

                this.keyBox = new EditBox(this.font, innerX, y, innerW, 18, Component.literal("API Key"));
                this.keyBox.setMaxLength(512);
                this.keyBox.setValue(this.formCustomKey);
                this.keyBox.setHint(Component.literal("API Key（本地 Ollama 可留空）"));
                this.keyBox.setResponder(v -> this.formCustomKey = v);
                this.addRenderableWidget(this.keyBox);
            }
        }

        int footerY = this.height - 26;
        Component submitLabel = this.mode == Mode.ADD
                ? Component.literal("确认新增并召唤到身边").withStyle(ChatFormatting.GREEN)
                : Component.literal("保存修改").withStyle(ChatFormatting.GREEN);
        addRowButton(submitLabel, footerY, 0, 2, b -> submitForm());
        addRowButton(Component.literal("取消并返回列表"), footerY, 1, 2, b -> {
            this.mode = Mode.LIST;
            this.rebuildWidgets();
        });
    }

    private void openAddForm() {
        this.mode = Mode.ADD;
        this.editingSlotId = "";
        this.formName = "";
        this.formPersonaId = pickNextUnusedPersona();
        this.formPrompt = PRESET_PROMPTS[0];
        this.formReusePrimaryApi = this.snapshot == null || this.snapshot.hasPrimaryApi() || !this.snapshot.apiMode();
        this.formCustomUrl = "";
        this.formCustomKey = "";
        this.formCustomModel = "";
        this.localFeedback = "";
        this.rebuildWidgets();
    }

    private void openEditForm(S2CRosterSnapshotPacket.RosterEntry entry) {
        this.mode = Mode.EDIT;
        this.editingSlotId = entry.slotId();
        this.formName = entry.customName();
        this.formPersonaId = entry.personaId();
        this.formPrompt = entry.systemPrompt();
        this.localFeedback = "";
        this.rebuildWidgets();
    }

    private void submitForm() {
        if (this.mode == Mode.ADD) {
            if (!this.formReusePrimaryApi && (this.formCustomUrl.isBlank() || this.formCustomModel.isBlank())) {
                this.localFeedback = "请填写 Base URL 和模型名，或勾选「复用当前主 API」。";
                return;
            }
            this.localFeedback = "正在创建并召唤新伙伴…";
            XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.addCompanion(
                    this.formPersonaId,
                    this.formName,
                    this.formPrompt,
                    this.formReusePrimaryApi,
                    this.formCustomUrl,
                    this.formCustomKey,
                    this.formCustomModel));
        } else if (this.mode == Mode.EDIT) {
            this.localFeedback = "正在保存伙伴设定…";
            XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.updateCompanion(
                    this.editingSlotId,
                    this.formPersonaId,
                    this.formName,
                    this.formPrompt));
        }
    }

    private String pickNextUnusedPersona() {
        if (this.snapshot != null) {
            for (AiGirlPersona p : CORE_PERSONAS) {
                boolean used = false;
                for (S2CRosterSnapshotPacket.RosterEntry e : this.snapshot.entries()) {
                    if (p.id().equalsIgnoreCase(e.personaId())) {
                        used = true;
                        break;
                    }
                }
                if (!used) {
                    return p.id();
                }
            }
        }
        return AiGirlPersona.QWEN.id();
    }

    private Button addRowButton(Component label, int y, int col, int cols, Button.OnPress onPress) {
        int gap = 4;
        int usable = this.panelWidth - (cols - 1) * gap;
        int x = this.left + usable * col / cols + col * gap;
        int w = usable * (col + 1) / cols - usable * col / cols;
        return this.addRenderableWidget(Button.builder(label, onPress).bounds(x, y, w, 20).build());
    }

    private Button addCompactRowButton(Component label, int y, int col, int cols, Button.OnPress onPress) {
        int gap = 4;
        int innerW = this.panelWidth - 12;
        int usable = innerW - (cols - 1) * gap;
        int x = this.left + 6 + usable * col / cols + col * gap;
        int w = usable * (col + 1) / cols - usable * col / cols;
        return this.addRenderableWidget(Button.builder(label, onPress).bounds(x, y, w, 17).build());
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (this.mode == Mode.LIST && this.snapshot != null) {
            int visible = Math.max(1, (this.listBottom - this.listTop) / CARD_STEP);
            int maxScroll = Math.max(0, this.snapshot.entries().size() - visible);
            if (maxScroll > 0) {
                int next = Mth.clamp(this.scrollIndex - (delta > 0 ? 1 : -1), 0, maxScroll);
                if (next != this.scrollIndex) {
                    this.scrollIndex = next;
                    this.rebuildWidgets();
                    return true;
                }
            }
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public void tick() {
        if (this.nameBox != null) this.nameBox.tick();
        if (this.promptBox != null) this.promptBox.tick();
        if (this.urlBox != null) this.urlBox.tick();
        if (this.keyBox != null) this.keyBox.tick();
        if (this.modelBox != null) this.modelBox.tick();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics);
        graphics.fill(this.left - 4, this.top - 2, this.right + 4, this.height - 2, 0xCC111622);
        graphics.fill(this.left, this.top, this.right, this.top + 24, 0xDD1A2538);

        switch (this.mode) {
            case LIST -> renderListOverlay(graphics);
            case CULTIVATION -> renderCultivationOverlay(graphics);
            case ADD, EDIT -> renderFormOverlay(graphics);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void renderListOverlay(GuiGraphics graphics) {
        int count = this.snapshot == null ? 0 : this.snapshot.entries().size();
        String title = "AI 伙伴人员管理  (" + count + " / 12 位)";
        graphics.drawString(this.font, title, this.left + 8, this.top + 8, 0xFFFFFF);

        if (this.snapshot != null) {
            String rightInfo = this.snapshot.apiMode()
                    ? "主 API: " + this.snapshot.primaryModelSummary()
                    : "离线灵侍模式";
            int maxW = Math.max(60, this.panelWidth / 2 - 16);
            String fitted = fitText(rightInfo, maxW);
            graphics.drawString(this.font, fitted, this.right - this.font.width(fitted) - 8, this.top + 8, 0x99CCFF);
        }

        int bannerY = this.top + 51;
        graphics.fill(this.left, bannerY, this.right, bannerY + 13, 0xAA162030);
        String msg = !this.localFeedback.isBlank()
                ? this.localFeedback
                : "提示：只给 1 位开「API:开」即成 ★队长 统筹全队，其余关 API 纯本地执行；点「自动排班」可开关空闲自动派活。";
        int msgColor = this.localFeedback.contains("不足") || this.localFeedback.contains("无法") || this.localFeedback.contains("未")
                ? 0xFFCC66
                : (!this.localFeedback.isBlank() ? 0x66FFAA : 0xB0C4DE);
        graphics.drawString(this.font, fitText(msg, this.panelWidth - 12), this.left + 6, bannerY + 2, msgColor);

        if (this.snapshot == null) {
            graphics.drawCenteredString(this.font, "正在加载伙伴列表…", this.width / 2, this.listTop + 20, 0xCCCCCC);
            return;
        }

        List<S2CRosterSnapshotPacket.RosterEntry> entries = this.snapshot.entries();
        if (entries.isEmpty()) {
            graphics.drawCenteredString(this.font, "当前还没有已配置的伙伴，请点击「+ 新增伙伴」。",
                    this.width / 2, this.listTop + 20, 0xFFCC66);
            return;
        }

        int visible = Math.max(1, (this.listBottom - this.listTop) / CARD_STEP);
        int end = Math.min(entries.size(), this.scrollIndex + visible);
        int cardRight = entries.size() > visible ? this.right - 18 : this.right;

        for (int i = this.scrollIndex; i < end; i++) {
            S2CRosterSnapshotPacket.RosterEntry e = entries.get(i);
            int y = this.listTop + (i - this.scrollIndex) * CARD_STEP;
            int bg = e.spawned() ? (e.sameDimension() ? 0xCC1B283A : 0xCC2C2618) : 0xAA181C24;
            int border = e.spawned() ? (e.sameDimension() ? 0xFF3E6B99 : 0xFFD4A034) : 0xFF3A4252;
            graphics.fill(this.left, y, cardRight, y + CARD_HEIGHT, bg);
            graphics.fill(this.left, y, cardRight, y + 1, border);
            graphics.fill(this.left, y + CARD_HEIGHT - 1, cardRight, y + CARD_HEIGHT, border);

            String statusText;
            int statusColor;
            if (!e.enabled()) {
                statusText = "○ 休眠";
                statusColor = 0x999999;
            } else if (!e.usable()) {
                statusText = "○ API未就绪";
                statusColor = 0xFF6666;
            } else if (!e.spawned()) {
                statusText = "○ 未召唤";
                statusColor = 0xFFCC66;
            } else if (!e.sameDimension()) {
                statusText = "● 跨维度";
                statusColor = 0xFFCC44;
            } else {
                statusText = "● 在线";
                statusColor = 0x55FF88;
            }

            AiGirlPersona p = AiGirlPersona.byId(e.personaId());
            String slotTag = e.isPrimary() ? "[主槽位]" : "[" + e.slotId() + "]";

            int tx = this.left + 6;
            graphics.drawString(this.font, statusText, tx, y + 5, statusColor);
            tx += this.font.width(statusText) + 6;

            graphics.drawString(this.font, e.displayName(), tx, y + 5, 0xFFFFFF);
            tx += this.font.width(e.displayName()) + 4;

            String leaderSlot = this.snapshot.squadLeaderSlotId();
            if (leaderSlot != null && !leaderSlot.isBlank() && leaderSlot.equals(e.slotId())) {
                String badge = "★队长";
                graphics.drawString(this.font, badge, tx, y + 5, 0xFFD966);
                tx += this.font.width(badge) + 5;
            } else {
                tx += 2;
            }

            String mainTech = e.equippedTechniques().isEmpty() ? "无功法" : splitPart(e.equippedTechniques().get(0), 1);
            String stateTag = e.inTribulation()
                    ? " · ⚡渡劫中(" + e.tribulationRemaining() + ")"
                    : (e.swordFlying()
                            ? " · ⚔御剑中"
                            : (e.onCushion() ? " · 坐蒲团" : ""));
            String modeTag = e.slotId().startsWith("maid:")
                    ? ""
                    : (e.apiEnabled() ? " · API开" : " · 纯本地");
            String meta = "功法:" + mainTech + stateTag + modeTag + " · " + p.defaultNameZh() + " " + slotTag;
            graphics.drawString(this.font, fitText(meta, Math.max(40, cardRight - tx - 6)), tx, y + 5, 0x88CCFF);

            String locPart = !e.spawned()
                    ? (e.enabled() && e.usable() ? "未在场（点「复活/召唤」立刻召回）" : "未在场")
                    : (e.sameDimension()
                            ? "距离 " + e.distanceMeters() + "m"
                            : "在维度 " + shortDim(e.dimensionId()));
            String hpPart = e.spawned()
                    ? String.format(Locale.ROOT, "HP %.0f/%.0f", e.health(), e.maxHealth())
                    : "HP --";
            String qiPart = e.spawned()
                    ? String.format(Locale.ROOT, "灵气%.1f/s", e.ambientQiPerSec())
                    : "";
            int pct = (int) Math.min(100L, (e.cultivationProgress() * 100L) / Math.max(1L, e.maxCultivation()));
            String line2 = e.realmSummary() + "(" + pct + "%)"
                    + " | " + hpPart
                    + (qiPart.isEmpty() ? "" : " | " + qiPart)
                    + (e.spawned() && !e.equipmentSummary().isBlank() ? " | " + e.equipmentSummary() : "")
                    + " | " + locPart;
            graphics.drawString(this.font, fitText(line2, cardRight - this.left - 12), this.left + 6, y + 17, 0xC8D4E6);
        }
    }

    private void renderCultivationOverlay(GuiGraphics graphics) {
        S2CRosterSnapshotPacket.RosterEntry e = resolveCultivationEntry();
        if (e == null) {
            graphics.drawString(this.font, "修仙道侣面板", this.left + 8, this.top + 8, 0xFFFFFF);
            graphics.drawCenteredString(this.font, "正在加载伙伴修仙数据…", this.width / 2, this.top + 60, 0xCCCCCC);
            return;
        }

        String title = "修仙面板 · " + e.displayName() + "（" + e.realmSummary() + "）";
        graphics.drawString(this.font, fitText(title, this.panelWidth / 2 + 24), this.left + 8, this.top + 8, 0xFFD966);

        String rightMeta = "灵根:" + e.spiritRoot() + " | 丹:" + e.alchemyRank() + " | 器:" + e.refiningRank();
        String fittedMeta = fitText(rightMeta, this.panelWidth / 2 - 20);
        graphics.drawString(this.font, fittedMeta, this.right - this.font.width(fittedMeta) - 8, this.top + 8, 0x88EEFF);

        // Progress & Qi Bars
        int barTop = this.top + 28;
        int innerX = this.left + 6;
        int innerW = this.panelWidth - 12;
        int halfW = (innerW - 8) / 2;

        // Left: Cultivation progress bar
        long maxProg = Math.max(1L, e.maxCultivation());
        float progRatio = Mth.clamp((float) e.cultivationProgress() / (float) maxProg, 0.0f, 1.0f);
        graphics.fill(innerX, barTop, innerX + halfW, barTop + 26, 0xCC162230);
        graphics.fill(innerX + 4, barTop + 15, innerX + halfW - 4, barTop + 22, 0xFF0B111A);
        int progFill = Math.round((halfW - 8) * progRatio);
        boolean btBlocked = e.breakthroughHint().contains("未启灵") || e.breakthroughHint().contains("缺少");
        int progColor = e.inTribulation()
                ? 0xFFCC66FF
                : (btBlocked ? 0xFFFF6655 : (e.canBreakthrough() ? 0xFFFFCC33 : 0xFF55DD88));
        graphics.fill(innerX + 4, barTop + 15, innerX + 4 + progFill, barTop + 22, progColor);
        String progText = e.inTribulation()
                ? "⚡ 正在渡劫（剩余 " + e.tribulationRemaining() + " 波天劫）"
                : (btBlocked && e.canBreakthrough()
                        ? "修为满 · " + e.breakthroughHint()
                        : (e.canBreakthrough()
                                ? String.format(Locale.ROOT, "修为满 ★可突破 · 成功率 %.1f%%", e.breakthroughChancePct())
                                : String.format(Locale.ROOT, "修为 %d/%d (%d%%) · 突破率 %.0f%%",
                                        e.cultivationProgress(), maxProg, Math.round(progRatio * 100), e.breakthroughChancePct())));
        graphics.drawString(this.font, fitText(progText, halfW - 8), innerX + 5, barTop + 4,
                e.inTribulation() ? 0xEE99FF : (btBlocked && e.canBreakthrough() ? 0xFF7766 : (e.canBreakthrough() ? 0xFFDD55 : 0xFFFFFF)));

        // Right: Qi bar + live ambient Qi density & cushion bonus
        int rightX = innerX + halfW + 8;
        int rightW = innerW - halfW - 8;
        long maxQi = Math.max(1L, e.maxQi());
        float qiRatio = Mth.clamp((float) e.currentQi() / (float) maxQi, 0.0f, 1.0f);
        graphics.fill(rightX, barTop, rightX + rightW, barTop + 26, 0xCC162230);
        graphics.fill(rightX + 4, barTop + 15, rightX + rightW - 4, barTop + 22, 0xFF0B111A);
        int qiFill = Math.round((rightW - 8) * qiRatio);
        graphics.fill(rightX + 4, barTop + 15, rightX + 4 + qiFill, barTop + 22, 0xFF33BBFF);
        String qiState = e.onCushion()
                ? "坐蒲团"
                : (e.meditating() ? "吐纳中" : "站立");
        String qiText = String.format(Locale.ROOT, "灵气 %d/%d · 环境%.1f/s(%s·x%.1f)",
                e.currentQi(), maxQi, e.ambientQiPerSec(), qiState, e.qiEfficiencyMult());
        graphics.drawString(this.font, fitText(qiText, rightW - 8), rightX + 5, barTop + 4,
                e.onCushion() ? 0x66FFAA : 0xB8E4FF);

        // Zhenyuan 5-stats, sect contribution & equipment summary strip
        int eqBarY = this.top + 56;
        graphics.fill(this.left, eqBarY, this.right, eqBarY + 13, 0xCC182032);
        String sectText = (e.sectSummary() == null || e.sectSummary().isBlank()) ? "散修" : e.sectSummary();
        String zyText = (e.zhenyuanSummary() == null || e.zhenyuanSummary().isBlank()) ? "真元:未初始化" : e.zhenyuanSummary();
        String eqLine = String.format(Locale.ROOT, "%s | 宗门:%s | %s",
                zyText,
                sectText,
                e.equipmentSummary().isBlank() ? "无装备" : e.equipmentSummary());
        graphics.drawString(this.font, fitText(eqLine, this.panelWidth - 12), this.left + 6, eqBarY + 2, 0xFFE6C8FF);

        // Feedback / guide banner
        int bannerY = this.top + 70;
        graphics.fill(this.left, bannerY, this.right, bannerY + 13, 0xAA162030);
        String msg = !this.localFeedback.isBlank()
                ? this.localFeedback
                : (!e.breakthroughHint().isBlank()
                        ? "破境提示：" + e.breakthroughHint() + "（修为满后条件满足会自动尝试突破！）"
                        : "点「流派」自动加真元、「自动沉淀」夯实根基、「宗门淘书」用贡献换高阶功法法术！");
        int bannerColor = !this.localFeedback.isBlank()
                ? 0x66FFAA
                : (btBlocked ? 0xFFCC66 : 0xB0C4DE);
        graphics.drawString(this.font, fitText(msg, this.panelWidth - 12), this.left + 6, bannerY + 2, bannerColor);

        // Section headers for Techniques and Spells (aligned with 4-row quick-action grid)
        int footerY = this.height - 26;
        int row4Y = this.top + 85 + 57;
        int techHeaderY = row4Y + 20;
        int techStartY = techHeaderY + 11;
        int maxTechRows = computeMaxTechRows(techStartY, footerY);
        int techPerPage = maxTechRows * 3;
        int techTotalPages = Math.max(1, (e.learnedTechniques().size() + techPerPage - 1) / techPerPage);
        String techTitle = "已学功法（运功 " + e.equippedTechniques().size() + "/" + e.techniqueCapacity()
                + " 槽 · 左键装备/设主修 · Shift+左键卸下"
                + (techTotalPages > 1 ? " · 第" + (this.techPage + 1) + "/" + techTotalPages + "页" : "") + "）";
        graphics.drawString(this.font, fitText(techTitle, innerW - (techTotalPages > 1 ? 42 : 0)), innerX, techHeaderY, 0xFFD966);
        if (e.learnedTechniques().isEmpty()) {
            graphics.drawString(this.font, "暂无功法（点「参悟背包秘籍」或将功法书放入背包）", innerX, techStartY + 2, 0x99AABB);
        }

        int techOffset = this.techPage * techPerPage;
        int techCount = Math.min(techPerPage, Math.max(0, e.learnedTechniques().size() - techOffset));
        int techRows = Math.max(1, (techCount + 2) / 3);
        int spellHeaderY = techStartY + techRows * 19 + 4;
        String spellTitle = "已学法术（共 " + e.learnedSpells().size() + " 门 · 点击 ⚡ 主动法术可直接施放）";
        graphics.drawString(this.font, fitText(spellTitle, innerW - 42), innerX, spellHeaderY, 0x77DDFF);
        if (e.learnedSpells().isEmpty()) {
            graphics.drawString(this.font, "暂无已学法术（把法术书放入背包会自动参悟，提升境界也会自动领悟本命法术）",
                    innerX, spellHeaderY + 13, 0x99AABB);
        }
    }

    private void renderFormOverlay(GuiGraphics graphics) {
        String title = this.mode == Mode.ADD
                ? "+ 新增 AI 伙伴（支持多队友同时在线修仙）"
                : "编辑伙伴 · " + this.editingSlotId;
        graphics.drawString(this.font, title, this.left + 8, this.top + 8, 0xFFFFFF);

        int innerX = this.left + 8;
        int innerW = this.panelWidth - 16;
        int y = this.top + 32;

        graphics.drawString(this.font, "自定义名称（可选，留空用默认名）", innerX, y, 0xB8C8DC);
        y += 35;

        graphics.drawString(this.font, "选择 3D 外观与角色人设（12 套独立模型）", innerX, y, 0xB8C8DC);
        int cols = innerW >= 420 ? 6 : 4;
        int rows = (CORE_PERSONAS.length + cols - 1) / cols;
        y = y + 11 + rows * 20 + 6;

        graphics.drawString(this.font, "快捷职责/性格预设（点击一键填入下方提示词）", innerX, y, 0xB8C8DC);
        y += 33;

        graphics.drawString(this.font, "性格与修仙职责提示词", innerX, y, 0xB8C8DC);

        if (!this.localFeedback.isBlank()) {
            graphics.drawString(
                    this.font,
                    fitText(this.localFeedback, innerW),
                    innerX,
                    this.height - 40,
                    0xFFCC66);
        }
    }

    private static String splitPart(String raw, int index) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String[] parts = raw.split("\\|", -1);
        return index >= 0 && index < parts.length ? parts[index] : "";
    }

    private String fitText(String raw, int maxWidth) {
        if (raw == null) {
            return "";
        }
        if (this.font.width(raw) <= maxWidth) {
            return raw;
        }
        return this.font.plainSubstrByWidth(raw, Math.max(8, maxWidth - this.font.width("…"))) + "…";
    }

    private static String shortDim(String dim) {
        if (dim == null || dim.isBlank()) {
            return "未知";
        }
        int colon = dim.indexOf(':');
        return colon >= 0 ? dim.substring(colon + 1) : dim;
    }

    @Override
    public void onClose() {
        if (this.mode != Mode.LIST && this.parent == null) {
            this.mode = Mode.LIST;
            this.rebuildWidgets();
            return;
        }
        if (this.mode == Mode.ADD || this.mode == Mode.EDIT) {
            this.mode = Mode.LIST;
            this.rebuildWidgets();
            return;
        }
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parent);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
