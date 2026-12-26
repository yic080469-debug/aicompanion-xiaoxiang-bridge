package com.aicompanion.xiaoxiang.client;

import com.aicompanion.persona.AiGirlPersona;
import com.aicompanion.xiaoxiang.network.C2SRosterActionPacket;
import com.aicompanion.xiaoxiang.network.S2CRosterSnapshotPacket;
import com.aicompanion.xiaoxiang.network.XiaoxiangNetwork;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * Interactive Companion Roster & Teleport Manager Screen:
 * - View all AI companions (realm, HP, task, dimension, distance)
 * - 1-click teleport any or all companions directly to the player's side (including cross-dimension)
 * - 1-click add new companions reusing the existing API key (or custom API) with 12 selectable 3D skins
 * - Rename, switch 3D skin, edit prompt, sleep/wake, open chat/backpack, or remove companions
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
        ADD,
        EDIT
    }

    private final Screen parent;
    private S2CRosterSnapshotPacket snapshot;
    private Mode mode = Mode.LIST;

    private int left;
    private int right;
    private int panelWidth;
    private int top;
    private int listTop;
    private int listBottom;
    private int scrollIndex;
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
        this(parent, null);
    }

    public CompanionRosterScreen(Screen parent, S2CRosterSnapshotPacket initialSnapshot) {
        super(Component.literal("AI 伙伴人员管理"));
        this.parent = parent;
        this.snapshot = initialSnapshot;
    }

    public void applySnapshot(S2CRosterSnapshotPacket pkt) {
        this.snapshot = pkt;
        if (pkt != null && pkt.feedbackMessage() != null && !pkt.feedbackMessage().isBlank()) {
            this.localFeedback = pkt.feedbackMessage();
        }
        this.pendingDeleteSlotId = "";
        if (this.mode != Mode.LIST && pkt != null && pkt.feedbackMessage() != null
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

        if (this.mode == Mode.LIST) {
            initListMode();
        } else {
            initFormMode();
        }
    }

    private void initListMode() {
        int toolbarY = this.top + 28;
        boolean editable = this.snapshot != null && this.snapshot.editable();
        int count = this.snapshot == null ? 0 : this.snapshot.entries().size();
        boolean canAdd = editable && count < 12;

        Button addBtn = addRowButton(
                Component.literal("+ 新增伙伴").withStyle(canAdd ? ChatFormatting.GREEN : ChatFormatting.GRAY),
                toolbarY, 0, 4,
                b -> openAddForm());
        addBtn.active = canAdd;

        addRowButton(
                Component.literal("全体到我身边").withStyle(ChatFormatting.AQUA),
                toolbarY, 1, 4,
                b -> {
                    this.localFeedback = "正在将全部在线伙伴传送到你身边…";
                    XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.teleportToMe("", -1));
                });

        addRowButton(
                Component.literal("全员护卫"),
                toolbarY, 2, 4,
                b -> XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.quickOrder("", -1, "DEFEND")));

        addRowButton(
                Component.literal("刷新列表"),
                toolbarY, 3, 4,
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

        // Scroll arrows if list overflows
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
        boolean apiMode = this.snapshot != null && this.snapshot.apiMode();
        boolean isMaid = entry.slotId().startsWith("maid:");
        boolean showToggle = editable && !isMaid && !entry.isPrimary();
        boolean showEdit = editable && !isMaid;
        boolean showDelete = editable && (!entry.isPrimary() || totalCount > 1);

        int btnY = cardY + 31;
        int btnH = 18;
        int availW = this.panelWidth - 26;
        int x = this.left + 6;
        int gap = 3;

        int tpW = 58;
        int chatW = 38;
        int bagW = 38;
        int medW = 38;
        int toggleW = showToggle ? 42 : 0;
        int editW = showEdit ? 40 : 0;
        int delW = showDelete ? (entry.slotId().equals(this.pendingDeleteSlotId) ? 58 : 38) : 0;

        // Compact fit check for narrow windows
        int needed = tpW + chatW + bagW + medW + toggleW + editW + delW + gap * 6;
        if (needed > availW) {
            tpW = 48;
            chatW = 32;
            bagW = 32;
            medW = 32;
            if (showToggle) toggleW = 34;
            if (showEdit) editW = 34;
            if (showDelete) delW = entry.slotId().equals(this.pendingDeleteSlotId) ? 50 : 32;
        }

        Button tpBtn = Button.builder(
                Component.literal("到身边").withStyle(ChatFormatting.AQUA),
                b -> {
                    this.localFeedback = "正在将「" + entry.displayName() + "」传送到你身边…";
                    XiaoxiangNetwork.sendToServer(C2SRosterActionPacket.teleportToMe(entry.slotId(), entry.entityId()));
                }).bounds(x, btnY, tpW, btnH).build();
        tpBtn.active = entry.enabled() && entry.usable();
        this.addRenderableWidget(tpBtn);
        x += tpW + gap;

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

        Button medBtn = Button.builder(
                Component.literal("打坐"),
                b -> XiaoxiangNetwork.sendToServer(
                        C2SRosterActionPacket.quickOrder(entry.slotId(), entry.entityId(), "MEDITATE")))
                .bounds(x, btnY, medW, btnH).build();
        medBtn.active = entry.spawned();
        this.addRenderableWidget(medBtn);
        x += medW + gap;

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

    private void initFormMode() {
        int y = this.top + 32;
        int innerX = this.left + 8;
        int innerW = this.panelWidth - 16;

        // 1. Custom Name EditBox
        this.nameBox = new EditBox(this.font, innerX, y + 11, innerW, 18, Component.literal("自定义名称"));
        this.nameBox.setMaxLength(32);
        this.nameBox.setValue(this.formName);
        this.nameBox.setHint(Component.literal("留空则自动使用所选角色默认名，例如：小师妹 / 青莲剑侍"));
        this.nameBox.setResponder(v -> this.formName = v);
        this.addRenderableWidget(this.nameBox);
        y += 35;

        // 2. 12 3D Persona selector grid (6 cols x 2 rows on wide screens, 4 cols x 3 rows on narrower screens)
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

        // 3. Role preset quick buttons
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

        // 4. Personality / System Prompt input
        this.promptBox = new EditBox(this.font, innerX, y + 11, innerW, 18, Component.literal("性格与职责设定"));
        this.promptBox.setMaxLength(1024);
        this.promptBox.setValue(this.formPrompt);
        this.promptBox.setHint(Component.literal("可自定义性格/修仙职责提示词（留空则沿用默认设定）"));
        this.promptBox.setResponder(v -> this.formPrompt = v);
        this.addRenderableWidget(this.promptBox);
        y += 35;

        // 5. API Source (ADD mode only)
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
                this.modelBox.setHint(Component.literal("模型名 (如 deepseek-ai/DeepSeek-V3)"));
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

        // Submit & Cancel buttons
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

        // Main panel backdrop
        graphics.fill(this.left - 4, this.top - 2, this.right + 4, this.height - 2, 0xCC111622);
        graphics.fill(this.left, this.top, this.right, this.top + 24, 0xDD1A2538);

        if (this.mode == Mode.LIST) {
            renderListOverlay(graphics);
        } else {
            renderFormOverlay(graphics);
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

        // Status / feedback bar
        int bannerY = this.top + 51;
        graphics.fill(this.left, bannerY, this.right, bannerY + 13, 0xAA162030);
        String msg = !this.localFeedback.isBlank()
                ? this.localFeedback
                : "提示：点「到身边」可立刻跨维度拉回；点「+ 新增伙伴」可直接复用现有 API 添加新队友。";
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

            // Line 1: status dot + name + persona + slot tag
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
            String personaLabel = p.defaultNameZh();
            String slotTag = e.isPrimary() ? "[主槽位]" : "[" + e.slotId() + "]";

            int tx = this.left + 6;
            graphics.drawString(this.font, statusText, tx, y + 5, statusColor);
            tx += this.font.width(statusText) + 6;

            graphics.drawString(this.font, e.displayName(), tx, y + 5, 0xFFFFFF);
            tx += this.font.width(e.displayName()) + 6;

            String meta = "外观:" + personaLabel + " " + slotTag;
            graphics.drawString(this.font, fitText(meta, Math.max(40, cardRight - tx - 6)), tx, y + 5, 0x88CCFF);

            // Line 2: realm + HP + task + distance/dimension
            String locPart = !e.spawned()
                    ? "位置: 未在场"
                    : (e.sameDimension()
                            ? "距离 " + e.distanceMeters() + "m"
                            : "在维度 " + shortDim(e.dimensionId()));
            String hpPart = e.spawned()
                    ? String.format("HP %.0f/%.0f", e.health(), e.maxHealth())
                    : "HP --";
            String line2 = "境界: " + e.realmSummary()
                    + " | " + hpPart
                    + " | " + e.taskLabel()
                    + " | " + locPart;
            graphics.drawString(this.font, fitText(line2, cardRight - this.left - 12), this.left + 6, y + 17, 0xC8D4E6);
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
        if (this.mode != Mode.LIST) {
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
