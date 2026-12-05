package minechatlm.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import minechatlm.client.recipe.RecipePanel;
import org.lwjgl.glfw.GLFW;

/**
 * F7 advisor: a dark, web-chat style window (Grok/ChatGPT/Claude layout):
 * left-aligned AI replies with avatar, right-aligned user bubbles, rounded
 * composer, chips, typing indicator. Drawn in framebuffer pixels with
 * antialiased fonts so GUI scale no longer pixelates the UI.
 */
public class AdvisorScreen extends Screen {
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.of("Asia/Taipei"));
    private int tab; // 0 chat, 1 status, 2 settings
    private final Screen parent;
    private final SettingsView settings = new SettingsView();
    private final ClipboardController clipboard = new ClipboardController(new ClipHost());
    private EditBox composerBox;
    private int selBubble = -1, selStart = -1, selEnd = -1;
    private boolean draggingSelect;
    private long lastClickMs;
    private int lastClickBubble = -1, lastClickIndex = -1;
    private static final int HIT_COPY = 300;
    private int seenConfigSeq;
    private int seenTestSeq;
    private int seenModelsSeq;
    private int scroll;
    private int maxScroll;
    /** Chat tab: follow new content only while the user is at the bottom. */
    private boolean stickToBottom = true;
    private boolean laidRecipesOpen;
    private static final int HIT_SLASH = 260; // + index
    /** Unsent composer text kept across F7 close/open; memory only, cleared by send. */
    private static String draft = "";
    private String inputText = "";
    private int caret;
    private boolean inputFocused = true;
    private String toast = "";
    private long toastUntil;
    private int hover = 0; // hit-test ids
    private boolean draggingScroll;
    private boolean draggingDivider;
    private int dragWinRight;
    private int dividerX, dividerW, dividerH, tabY, tabH;
    private long resizeCursor;
    private boolean resizeCursorOn;
    private final ItemNames.AutoOpenTracker autoOpen = new ItemNames.AutoOpenTracker();
    private int autoOpenAnswerRevision;

    private int px, py, pw, ph;
    private int bodyX, bodyY, bodyW, bodyH;
    private int inputX, inputY, inputW, inputH;
    private int attachX, shotX, sendX, tabChatX, tabStatX, tabSetX, tabW, headerH;
    /** Header tab id captured on mouse down so the first click always registers on release. */
    private int pressedTab = HIT_NONE;

    private final java.util.IdentityHashMap<ClientState.Msg, Bubble> bubbleCache = new java.util.IdentityHashMap<>();
    private final List<Bubble> bubbles = new ArrayList<>();
    private String laidHash = "";
    private final Map<String, UiDraw.Tex> thumbs = new HashMap<>();
    private final RecipePanel recipes = new RecipePanel();
    private boolean confirmClear;
    private int clearBtnX, clearBtnY, clearBtnW, clearBtnH;
    private int clearYesX, clearNoX, clearConfirmW;

    private static final int HIT_NONE = 0, HIT_TAB_CHAT = 1, HIT_TAB_STAT = 2,
            HIT_ATTACH = 3, HIT_SHOT = 4, HIT_SEND = 5, HIT_INPUT = 6,
            HIT_SCROLL = 7, HIT_CHIP_X = 8, HIT_DIVIDER = 9, HIT_TAB_SET = 200,
            HIT_CLEAR = 250, HIT_CLEAR_YES = 251, HIT_CLEAR_NO = 252, HIT_UNDO = 253,
            HIT_LATEST = 254, HIT_THINK = 400;
    private static final int LATEST_SIZE = 36;
    private static final int DIVIDER_W = 10;
    private static final int MIN_CHAT_FB = 240;

    private static final class Bubble {
        final ClientState.Msg msg;
        final MarkdownView view;
        int bubbleX, bubbleY, bubbleW, bubbleH;
        int contentX, contentY, contentW;
        int thinkHeaderY, thinkH, thinkX, thinkW;
        int metaRowH, avatarSize;
        final boolean user;
        String laidText, laidThink, laidStage, laidFontEnv;
        boolean laidThinkOpen, laidStreaming, laidSawAnswer;
        int laidBodyW, laidImgVer;
        List<String> thinkingLines = List.of();

        boolean matches(int bodyW, String fontEnv, int imgVer) {
            return bodyW == laidBodyW && fontEnv.equals(laidFontEnv) && imgVer == laidImgVer
                    && java.util.Objects.equals(msg.text, laidText)
                    && java.util.Objects.equals(msg.thinking, laidThink)
                    && java.util.Objects.equals(msg.stage, laidStage)
                    && msg.thinkingOpen == laidThinkOpen && msg.streaming == laidStreaming
                    && msg.sawAnswer == laidSawAnswer;
        }

        void rememberLayout(int bodyW, String fontEnv, int imgVer) {
            laidBodyW = bodyW;
            laidFontEnv = fontEnv;
            laidImgVer = imgVer;
            laidText = msg.text;
            laidThink = msg.thinking;
            laidStage = msg.stage;
            laidThinkOpen = msg.thinkingOpen;
            laidStreaming = msg.streaming;
            laidSawAnswer = msg.sawAnswer;
        }

        Bubble(ClientState.Msg msg) {
            this.msg = msg;
            this.view = new MarkdownView();
            this.user = "user".equals(msg.role);
        }
    }

    public AdvisorScreen() {
        this(null, 0);
    }

    public AdvisorScreen(Screen parent, int tab) {
        super(Component.literal("Mine Chat LM"));
        this.parent = parent;
        this.tab = tab;
        // Restore in the constructor: ClientEvents.toggle inserts [item:...] after construction.
        this.inputText = draft;
        this.caret = draft.length();
    }

    /** Previous screen, if F7 was opened over a container (used by EMI fill). */
    public Screen previousScreen() { return parent; }

    @Override
    public void onClose() {
        applyResizeCursor(false);
        destroyResizeCursor();
        if (parent != null && minecraft != null) minecraft.setScreen(parent);
        else super.onClose();
    }

    private boolean showSettingsTab() {
        return true; // 顯示設定對所有玩家開放（伺服器欄位仍僅管理者可改）
    }

    @Override
    protected void init() {
        UiFonts.ensure();
        inputFocused = tab == 0;
        ClientDisplay.load();
        ClientNet.refresh();
        if (tab == 2) ClientNet.requestConfig();
        relayout(true);
        ensureComposerBox();
    }

    /**
     * Hidden vanilla {@link EditBox} sitting on the composer. IMBlocker mixins
     * EditBox focus to enable IME; we keep our HD drawing and let the box
     * receive charTyped (including CJK committed by the IME).
     */
    private void ensureComposerBox() {
        if (minecraft == null) return;
        if (composerBox == null) {
            composerBox = new EditBox(minecraft.font, 0, 0, 10, 12, Component.literal("Mine Chat LM 輸入")) {
                @Override
                public void renderWidget(GuiGraphics g, int mx, int my, float partial) {
                    // Invisible: AdvisorScreen paints the composer in framebuffer pixels.
                }
            };
            composerBox.setMaxLength(500);
            composerBox.setBordered(false);
            composerBox.setTextColor(0x00FFFFFF);
            composerBox.setTextColorUneditable(0x00FFFFFF);
            composerBox.setCanLoseFocus(true);
            composerBox.setHint(Component.empty());
            composerBox.setValue(inputText == null ? "" : inputText);
            composerBox.setResponder(s -> {
                inputText = s;
                caret = composerBox.getCursorPosition();
            });
            addRenderableWidget(composerBox);
        }
        syncComposerBox();
        if (tab == 0 && inputFocused) {
            setImeFocus(true);
        } else {
            setImeFocus(false);
        }
    }

    private void setImeFocus(boolean on) {
        if (composerBox == null) return;
        boolean was = composerBox.isFocused();
        composerBox.setEditable(on);
        composerBox.setVisible(tab == 0);
        if (on) {
            composerBox.setFocused(true);
            setFocused(composerBox);
            inputFocused = true;
        } else {
            composerBox.setFocused(false);
            if (getFocused() == composerBox) setFocused(null);
            if (tab != 0) inputFocused = false;
        }
        if (was != composerBox.isFocused()) {
            MineChatLmClient.LOGGER.info("[mine-chat-lm-client] IME/EditBox focus={} (inputFocused={}, tab={})",
                    composerBox.isFocused(), inputFocused, tab);
        }
    }

    private void syncComposerBox() {
        if (composerBox == null) return;
        double s = Math.max(1.0, UiPx.scale());
        composerBox.setX((int) Math.round(inputX / s));
        composerBox.setY((int) Math.round(inputY / s));
        composerBox.setWidth(Math.max(8, (int) Math.round(inputW / s)));
        composerBox.setHeight(Math.max(8, (int) Math.round(inputH / s)));
        composerBox.setVisible(tab == 0);
        if (!composerBox.getValue().equals(inputText == null ? "" : inputText)) {
            int c = caret;
            composerBox.setValue(inputText == null ? "" : inputText);
            composerBox.setCursorPosition(Math.max(0, Math.min(c, composerBox.getValue().length())));
            composerBox.setHighlightPos(composerBox.getCursorPosition());
        }
        if (composerBox.isFocused()) caret = composerBox.getCursorPosition();
    }

    private void layoutChrome() {
        int sw = UiPx.fbW();
        int sh = UiPx.fbH();
        int margin = Math.max(16, Math.min(sw, sh) / 28);
        float ws = ClientDisplay.windowScale();
        int maxWin = sw - margin * 2;
        // Leave room so a constant 176-GUI recipe panel can be added by growing the
        // window, without shrinking the chat column (no reflow jump).
        int minChat = MIN_CHAT_FB;
        int sidePad = 40 + 10;
        int panelGap = Math.max(8, DIVIDER_W);
        boolean settings = tab == 2;
        boolean chatTab = tab == 0;
        // Only reserve the recipe column while it is actually open. Reserving
        // 176 GUI px × guiScale while the panel is closed shrinks the chat at
        // guiScale 3 enough that 更大 typography pushes 設定 off-screen.
        int reservedPanel = (settings || !recipes.isOpen()) ? 0
                : recipes.preferredFbWidth(Math.max(0, maxWin - sidePad - minChat - panelGap));
        int maxChatWin = settings ? maxWin
                : Math.max(sidePad + minChat, maxWin - reservedPanel - panelGap);
        pw = settings ? maxWin : Math.min(maxChatWin, Math.round(920 * ws));
        ph = Math.min(sh - margin * 2, Math.round(680 * ws));
        headerH = Math.max(54, UiFonts.lineHeight(UiFonts.Style.BOLD, UiTheme.TITLE) + 22);
        tabH = Math.max(30, UiFonts.lineHeight(UiFonts.Style.BOLD, UiTheme.BODY) + 10);
        inputH = chatTab ? Math.max(44, UiFonts.lineHeight(UiFonts.Style.REGULAR, UiTheme.BODY) + 20) : 0;
        int composerH = chatTab ? inputH + 14 : 0;
        int chipH = (!chatTab || ClientState.attachments.isEmpty()) ? 0 : (CHIP_H + 16);
        int panelW = 0;
        int closedPw = pw;
        int closedBodyW = closedPw - sidePad;
        if (!settings && recipes.isOpen()) {
            panelW = reservedPanel;
            pw = Math.min(maxWin, closedPw + panelGap + panelW);
        }
        if (draggingDivider) {
            px = Math.max(margin, Math.min(sw - margin - pw, dragWinRight - pw));
        } else {
            px = (sw - pw) / 2;
        }
        py = (sh - ph) / 2;
        bodyX = px + 20;
        bodyY = py + headerH;
        bodyW = settings ? (pw - sidePad) : closedBodyW;
        bodyH = ph - headerH - composerH - chipH - (chatTab ? 18 : 8);
        inputY = py + ph - 14 - inputH;
        // Recipe panel is independent of the paste-chip row (chat column).
        // It must end above the composer so the workstation tray stays inside
        // the grey chrome and never overlaps the input bar. Tabs hang in the
        // header band, which recovers enough height to pack a native-like count.
        int panelTop = py;
        int panelBottom = inputY - 8;
        int panelBodyH = Math.max(64, panelBottom - panelTop);
        dividerX = 0;
        dividerW = DIVIDER_W;
        dividerH = 0;
        if (!settings && recipes.isOpen()) {
            int panelLeft = bodyX + bodyW + panelGap;
            recipes.layout(panelLeft, panelTop, panelW, panelBodyH);
            dividerX = bodyX + bodyW + Math.max(0, (panelGap - DIVIDER_W) / 2);
            dividerH = Math.max(1, panelBottom - py);
        }
        attachX = px + 18;
        shotX = attachX + 40;
        sendX = px + pw - 18 - 40;
        inputX = shotX + 40 + 8;
        inputW = sendX - 12 - inputX;
        tabW = Math.max(72, UiFonts.width("設定", UiFonts.Style.BOLD, UiTheme.BODY) + 28);
        tabY = py + Math.max(8, (headerH - tabH) / 2);
        int titleW = UiFonts.width("Mine Chat LM", UiFonts.Style.BOLD, UiTheme.TITLE);
        tabChatX = px + 22 + titleW + 28;
        tabStatX = tabChatX + tabW + 8;
        tabSetX = tabStatX + tabW + 8;
        // 清空 / 復原 sits on the right of the header, clear of the tabs.
        clearBtnH = tabH;
        clearBtnY = tabY;
        String clearLabel = confirmClear ? "確定清空" : (ClientState.canUndoClear() ? "復原" : "清空");
        clearBtnW = Math.max(tabH, UiFonts.width(clearLabel, UiFonts.Style.REGULAR, UiTheme.META) + 20);
        clearConfirmW = Math.max(tabH, UiFonts.width("取消", UiFonts.Style.REGULAR, UiTheme.META) + 20);
        int clearRight = px + pw - 16;
        if (confirmClear) {
            clearNoX = clearRight - clearConfirmW;
            clearYesX = clearNoX - 8 - clearBtnW;
            clearBtnX = clearYesX;
        } else {
            clearBtnX = clearRight - clearBtnW;
            clearYesX = clearBtnX;
            clearNoX = clearBtnX;
        }
        if (composerBox != null) syncComposerBox();
    }

    /** AiMode switched source: reload settings from the new brain when that tab is open. */
    public void onModeChanged() {
        onData();
        AiMode.State st = AiMode.state();
        if (tab == 2 && (st == AiMode.State.SERVER || st == AiMode.State.LOCAL)) ClientNet.requestConfig();
    }

    /** Streaming delta arrived: keep following the bottom; layout happens in the next render(). */
    public void onStreamData() {
        if (tab == 0 && scroll >= maxScroll - 24) stickToBottom = true;
    }

    public void onData() {
        if (seenConfigSeq != ClientState.configSeq) {
            seenConfigSeq = ClientState.configSeq;
            settings.load(ClientState.configJson, true);
        }
        if (seenTestSeq != ClientState.configTestSeq) {
            seenTestSeq = ClientState.configTestSeq;
            settings.applyTest(ClientState.configTestJson);
            if (tab == 2 && settings.testOk != null) {
                toast(Boolean.TRUE.equals(settings.testOk) ? "連線測試成功。" : "連線測試未通過。", 2500);
            }
        }
        if (seenModelsSeq != ClientState.modelsSeq) {
            seenModelsSeq = ClientState.modelsSeq;
            settings.applyModels(ClientState.modelsJson);
        }
        if (tab == 2 && settings.canEdit && settings.consumeModelsRequest()) {
            ClientNet.requestModels(settings.modelsQueryJson());
        }
        if (tab == 2 && ClientState.lastError != null && !ClientState.lastError.isBlank()) {
            toast(ClientState.lastError, 3200);
            ClientState.lastError = "";
        }
        if (tab == 0 && scroll >= maxScroll - 24) stickToBottom = true;
        retryAutoOpenRecipes();
        relayout(false);
        pinIfSticky();
    }

    private void relayout(boolean force) {
        layoutChrome();
        String fontEnv = UiPx.scale() + "|" + ClientDisplay.windowScale() + "|"
                + ClientDisplay.get().fontSize + "|" + ClientDisplay.family();
        int imgVer = HttpImages.version();
        String hash = tab + "|" + ClientState.history.size() + "|"
                + ClientState.history.stream().mapToInt(m -> (m.text == null ? 0 : m.text.hashCode())
                        + 31 * (m.thinking == null ? 0 : m.thinking.hashCode())
                        + (m.thinkingOpen ? 17 : 0)
                        + (m.streaming ? 13 : 0) + (m.sawAnswer ? 19 : 0)
                        + 31 * java.util.Objects.hashCode(m.stage) + System.identityHashCode(m)).sum()
                + "|" + ClientState.statusJson.hashCode()
                + "|" + ClientState.awaiting
                + "|" + ClientState.attachments.size()
                + "|" + bodyW + "|" + bodyH + "|" + recipes.isOpen()
                + "|" + fontEnv
                + "|" + confirmClear + "|" + ClientState.canUndoClear()
                + "|" + ClientDisplay.recipePanelGuiW()
                + "|" + imgVer;
        if (!force && hash.equals(laidHash)) {
            pinIfSticky();
            return;
        }
        laidHash = hash;
        Bubble anchor = null;
        int anchorOffset = 0;
        int anchorHeight = 0;
        int anchorText = -1;
        int anchorTextOffset = 0;
        boolean reflow = tab == 0 && !bubbles.isEmpty()
                && (bodyW != bubbles.getFirst().laidBodyW || !fontEnv.equals(bubbles.getFirst().laidFontEnv));
        // Opening or closing the recipe panel narrows the body: keep the reading position even when pinned.
        boolean panelToggled = recipes.isOpen() != laidRecipesOpen;
        laidRecipesOpen = recipes.isOpen();
        boolean pinReflow = reflow && !panelToggled && scroll == maxScroll;
        if (reflow && !pinReflow && (!stickToBottom || panelToggled)) {
            for (Bubble b : bubbles) {
                if (scroll < b.bubbleY + b.bubbleH) {
                    anchor = b;
                    anchorOffset = scroll - b.bubbleY;
                    anchorHeight = b.bubbleH;
                    // Wrapping changes line counts, so anchor on the text under the top edge instead.
                    int[] at = scroll >= b.contentY ? b.view.anchorAt(scroll - b.contentY) : null;
                    if (at != null) {
                        anchorText = at[0];
                        anchorTextOffset = at[1];
                    }
                    break;
                }
            }
        }
        bubbles.clear();
        bubbleCache.keySet().retainAll(ClientState.history);
        if (tab == 0) {
            int y = 8;
            for (ClientState.Msg m : ClientState.history) {
                Bubble b = bubbleCache.computeIfAbsent(m, Bubble::new);
                boolean user = b.user;
                int padX = 14, padY = 10;
                if (!b.matches(bodyW, fontEnv, imgVer)) {
                    int metaPx = UiTheme.META;
                    int metaLh = UiFonts.lineHeight(UiFonts.Style.REGULAR, metaPx);
                    b.avatarSize = user ? 0 : Math.max(26, metaLh + 8);
                    b.metaRowH = Math.max(b.avatarSize, metaLh) + 8;
                    int maxBubble = Math.min(bodyW - b.avatarSize - 16, (int) (bodyW * (user ? 0.72 : 0.82)));
                    int inner = maxBubble - padX * 2;
                    boolean pendingAnswer = !user && m.streaming && !m.sawAnswer;
                    b.view.layout(pendingAnswer || m.text == null ? "" : m.text, inner);
                    int cw = inner;
                    int ch = pendingAnswer
                            ? UiFonts.lineHeight(UiFonts.Style.REGULAR, UiTheme.BODY)
                            : b.view.height();
                    b.contentW = cw;
                    b.thinkW = cw;
                    b.thinkH = 0;
                    b.thinkingLines = List.of();
                    int thinkHeadH = Math.max(16, metaLh + 4);
                    if (!user && ((m.thinking != null && !m.thinking.isBlank()) || m.streaming)) {
                        b.thinkH = thinkHeadH;
                        String body = thinkBody(m);
                        if (m.thinkingOpen) {
                            if (!body.isBlank()) {
                                b.thinkingLines = wrapLines(body, inner, metaPx);
                                b.thinkH += Math.max(1, b.thinkingLines.size()) * (metaLh + 1) + 4;
                            }
                        } else if (!body.isBlank()) {
                            b.thinkH += thinkHeadH;
                        }
                    }
                    b.bubbleW = cw + padX * 2;
                    b.bubbleH = b.thinkH + ch + padY * 2;
                    b.rememberLayout(bodyW, fontEnv, imgVer);
                }
                if (user) {
                    b.bubbleX = bodyX + bodyW - b.bubbleW;
                } else {
                    b.bubbleX = bodyX + b.avatarSize + 10;
                }
                b.bubbleY = y + b.metaRowH;
                b.thinkX = b.bubbleX + padX;
                b.thinkHeaderY = b.bubbleY + padY;
                b.contentX = b.bubbleX + padX;
                b.contentY = b.bubbleY + padY + b.thinkH;
                bubbles.add(b);
                y = b.bubbleY + b.bubbleH + 14;
            }
            if (ClientState.awaiting) {
                boolean stream = !bubbles.isEmpty() && bubbles.get(bubbles.size() - 1).msg.streaming;
                if (!stream) y += 36;
            }
            maxScroll = Math.max(0, y + 8 - bodyH);
            if (pinReflow) {
                scroll = maxScroll;
            } else if (anchor != null && bubbles.contains(anchor)) {
                int textY = anchorText >= 0 ? anchor.view.yOfTextStart(anchorText) : -1;
                scroll = textY >= 0 ? anchor.contentY + textY + anchorTextOffset
                        : anchor.bubbleY + (anchorOffset < 0 ? anchorOffset
                        : (int) Math.round(anchorOffset * (double) anchor.bubbleH / anchorHeight));
                if (panelToggled) noteUserScroll();
            }
        } else if (tab == 2) {
            maxScroll = settingsMaxScroll();
        }
        // tab 1 (status): renderStatus updates maxScroll after laying out wrapped lines.
        pinIfSticky();
    }

    private void clampScroll() {
        if (scroll > maxScroll) scroll = maxScroll;
        if (scroll < 0) scroll = 0;
    }

    /** After layout or incoming data: stay pinned if the user was reading the latest message. */
    private void pinIfSticky() {
        if (stickToBottom && tab == 0) scroll = maxScroll;
        else clampScroll();
    }

    private void noteUserScroll() {
        clampScroll();
        stickToBottom = tab == 0 && scroll >= Math.max(0, maxScroll - 24);
    }

    @Override
    public void tick() {
        super.tick();
        if (recipes.isOpen()) recipes.tick();
        retryAutoOpenRecipes();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // Blur world first (GUI coords), then draw our HD overlay in framebuffer pixels.
        this.renderBackground(g, mouseX, mouseY, partial);
        relayout(false);
        int mx = UiPx.toFb(mouseX);
        int my = UiPx.toFb(mouseY);
        hover = hitTest(mx, my);

        UiPx.begin(g);
        UiDraw.rounded(g, px, py, pw, ph, UiTheme.RADIUS_PANEL, UiTheme.BG);
        UiDraw.rounded(g, px, py, pw, headerH, UiTheme.RADIUS_PANEL, UiTheme.HEADER);
        // square off the header bottom so only the top of the panel is rounded
        g.fill(px, py + headerH - 12, px + pw, py + headerH, UiTheme.HEADER);
        g.fill(px, py + headerH, px + pw, py + headerH + 1, UiTheme.BORDER_SOFT);

        int titleY = py + Math.max(8, (headerH - UiFonts.lineHeight(UiFonts.Style.BOLD, UiTheme.TITLE)) / 2);
        UiFonts.draw(g, "Mine Chat LM", px + 22, titleY, UiFonts.Style.BOLD, UiTheme.TITLE, UiTheme.ACCENT);
        drawTab(g, tabChatX, tabY, tabW, tabH, "對話", tab == 0, hover == HIT_TAB_CHAT);
        drawTab(g, tabStatX, tabY, tabW, tabH, "狀態", tab == 1, hover == HIT_TAB_STAT);
        if (showSettingsTab()) {
            drawTab(g, tabSetX, tabY, tabW, tabH, "設定", tab == 2, hover == HIT_TAB_SET);
        }
        renderModeBadge(g);
        if (tab == 0) renderClearControls(g, mx, my);

        if (tab == 0) renderChat(g, mx, my);
        else if (tab == 2) renderSettings(g, mx, my);
        else renderStatus(g);

        if (tab == 0 && recipes.isOpen()) recipes.render(g, mx, my, partial);
        if (tab == 0 && recipes.isOpen()) {
            drawDivider(g, mx, my);
            applyResizeCursor(hover == HIT_DIVIDER || draggingDivider);
        } else {
            applyResizeCursor(false);
        }

        if (tab == 0) {
            renderChips(g, mx, my);
            renderComposer(g, mx, my);
        }
        if (maxScroll > 0 && (tab == 0 || tab == 1 || tab == 2)) {
            drawScrollBar(g);
        }

        if (System.currentTimeMillis() < toastUntil && !toast.isBlank()) {
            // Composer chrome only — never centered over the message list.
            int tw = Math.min(pw - 28, UiFonts.width(toast, UiFonts.Style.REGULAR, UiTheme.META) + 24);
            int th = 26;
            int tx, ty;
            if (!ClientState.attachments.isEmpty()) {
                // Same row as chips, to their right (or right-aligned if tight).
                int n = ClientState.attachments.size();
                int after = px + 18 + n * (CHIP_W + CHIP_GAP);
                tx = after + 8;
                if (tx + tw > px + pw - 18) tx = px + pw - 18 - tw;
                ty = inputY - CHIP_H - 8 + (CHIP_H - th) / 2;
            } else {
                tx = px + (pw - tw) / 2;
                ty = inputY - th - 6;
            }
            UiDraw.rounded(g, tx, ty, tw, th, 13, 0xF01A1A14);
            UiFonts.draw(g, toast, tx + 12, ty + 5, UiFonts.Style.REGULAR, UiTheme.META, UiTheme.ACCENT);
        }
        UiPx.end(g);
        // Recipe tooltips after flush + scissor pop so min-width panels cannot clip them.
        if (tab == 0 && recipes.isOpen()) {
            recipes.renderTooltip(g, mx, my);
        }
    }

    private void drawTab(GuiGraphics g, int x, int y, int w, int h, String label, boolean on, boolean hovered) {
        if (hovered && !on) {
            UiDraw.rounded(g, x, y, w, h, 10, 0x22FFFFFF);
        }
        int color = on ? UiTheme.ACCENT : (hovered ? UiTheme.TEXT : UiTheme.TEXT_DIM);
        int tw = UiFonts.width(label, UiFonts.Style.BOLD, UiTheme.BODY);
        UiFonts.draw(g, label, x + (w - tw) / 2, y + 6, UiFonts.Style.BOLD, UiTheme.BODY, color);
        if (on) {
            g.fill(x + 10, y + h - 3, x + w - 10, y + h - 1, UiTheme.ACCENT);
        }
    }

    private void renderChat(GuiGraphics g, int mx, int my) {
        UiPx.scissor(g, bodyX, bodyY, bodyW + 10, bodyH);
        if (ClientState.history.isEmpty()) {
            String hint = "還沒有對話。在下方輸入問題，按 Enter 送出。";
            int hy = bodyY + 16;
            int lh = UiFonts.lineHeight(UiFonts.Style.REGULAR, UiTheme.BODY);
            for (String line : UiFonts.wrapLines(hint, UiFonts.Style.REGULAR, UiTheme.BODY, Math.max(8, bodyW))) {
                UiFonts.draw(g, line, bodyX, hy, UiFonts.Style.REGULAR, UiTheme.BODY, UiTheme.TEXT_DIM);
                hy += lh + 4;
            }
        }
        for (Bubble b : bubbles) {
            int by = b.bubbleY - scroll;
            if (by + b.bubbleH < 0 || by > bodyH + 24) {
                // still need name above; skip if fully outside
                if (by + b.bubbleH + 24 < 0 || by - 24 > bodyH) continue;
            }
            int[] meta = metaRow(b);
            int nameY = meta[0], avatarY = meta[1], copyH = meta[2];
            String copy = "複製";
            int cw = UiFonts.width(copy, UiFonts.Style.REGULAR, UiTheme.META) + 14;
            int copyY = nameY - 1;
            int copyX;
            if (b.user) {
                String label = "你  " + TIME.format(Instant.ofEpochMilli(b.msg.ts));
                int lw = UiFonts.width(label, UiFonts.Style.REGULAR, UiTheme.META);
                copyX = b.bubbleX + b.bubbleW - cw;
                int labelX = copyX - 6 - lw;
                UiFonts.draw(g, label, labelX, nameY,
                        UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_MUTED);
                UiDraw.rounded(g, b.bubbleX, bodyY + by, b.bubbleW, b.bubbleH, UiTheme.RADIUS_BUBBLE, UiTheme.USER_BUBBLE);
            } else {
                UiDraw.circle(g, bodyX, avatarY, b.avatarSize, 0xFF2A2618);
                int aw = UiFonts.width("AI", UiFonts.Style.BOLD, 10);
                int ah = UiFonts.lineHeight(UiFonts.Style.BOLD, 10);
                UiFonts.draw(g, "AI", bodyX + (b.avatarSize - aw) / 2, avatarY + Math.max(0, (b.avatarSize - ah) / 2),
                        UiFonts.Style.BOLD, 10, UiTheme.ACCENT);
                String who = "Mine Chat LM";
                String label = who + "  " + TIME.format(Instant.ofEpochMilli(b.msg.ts));
                int labelX = bodyX + b.avatarSize + 8;
                int lw = UiFonts.width(label, UiFonts.Style.REGULAR, UiTheme.META);
                copyX = labelX + lw + 8;
                UiFonts.draw(g, label, labelX, nameY, UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_MUTED);
                UiDraw.rounded(g, b.bubbleX, bodyY + by, b.bubbleW, b.bubbleH, UiTheme.RADIUS_BUBBLE, UiTheme.AI_BUBBLE);
            }
            if (!b.user && b.thinkH > 0) {
                int hy = bodyY + b.thinkHeaderY - scroll;
                boolean open = b.msg.thinkingOpen;
                int metaPx = UiTheme.META;
                int thinkHeadH = Math.max(16, UiFonts.lineHeight(UiFonts.Style.REGULAR, metaPx) + 4);
                String head = (open ? "▾ " : "▸ ") + "思考過程";
                if (b.msg.streaming && b.msg.stage != null && !b.msg.stage.isBlank()) {
                    head = head + "  ·  " + b.msg.stage;
                }
                UiFonts.draw(g, head, b.thinkX, hy, UiFonts.Style.REGULAR, metaPx,
                        open ? UiTheme.ACCENT : UiTheme.TEXT_MUTED);
                if (open) {
                    int lh = UiFonts.lineHeight(UiFonts.Style.REGULAR, metaPx) + 1;
                    int startY = hy + thinkHeadH;
                    int first = Math.max(0, (bodyY - startY) / lh - 1);
                    for (int i = first; i < b.thinkingLines.size(); i++) {
                        int lineY = startY + i * lh;
                        if (lineY > bodyY + bodyH) break;
                        UiFonts.draw(g, b.thinkingLines.get(i), b.thinkX, lineY,
                                UiFonts.Style.REGULAR, metaPx, UiTheme.TEXT_DIM);
                    }
                } else {
                    String body = thinkBody(b.msg);
                    if (!body.isBlank()) {
                        String preview = ellipsize(lastThinkLine(body), b.thinkW, metaPx);
                        UiFonts.draw(g, preview, b.thinkX, hy + thinkHeadH, UiFonts.Style.REGULAR, metaPx, UiTheme.TEXT_DIM);
                    }
                }
            }
            int originY = bodyY + b.contentY - scroll;
            int bi = bubbles.indexOf(b);
            if (!b.user && b.msg.streaming && !b.msg.sawAnswer) {
                drawTyping(g, b.contentX, originY + 2);
            } else {
                b.view.render(g, b.contentX, originY, bodyX, bodyY, bodyW, bodyH, 0);
            }
            // After the view: code-block / table backgrounds are near-opaque and used to hide the highlight.
            if (selBubble == bi) {
                b.view.renderSelection(g, b.contentX, originY, 0, selStart, selEnd);
            }
            boolean copyHot = mx >= copyX && mx < copyX + cw && my >= copyY && my < copyY + copyH;
            if (copyHot) UiDraw.rounded(g, copyX, copyY, cw, copyH, 6, UiTheme.CHIP_BG);
            UiFonts.draw(g, copy, copyX + 7, copyY + Math.max(0, (copyH - UiFonts.lineHeight(UiFonts.Style.REGULAR, UiTheme.META)) / 2),
                    UiFonts.Style.REGULAR, UiTheme.META,
                    copyHot ? UiTheme.ACCENT : UiTheme.TEXT_MUTED);
        }
        boolean showSpinner = ClientState.awaiting && (bubbles.isEmpty()
                || !bubbles.get(bubbles.size() - 1).msg.streaming);
        if (showSpinner) {
            int y = bodyY + 8;
            if (!bubbles.isEmpty()) {
                Bubble last = bubbles.get(bubbles.size() - 1);
                y = bodyY + last.bubbleY + last.bubbleH + 16 - scroll;
            }
            UiDraw.circle(g, bodyX, y, 26, 0xFF2A2618);
            int aw = UiFonts.width("AI", UiFonts.Style.BOLD, 10);
            UiFonts.draw(g, "AI", bodyX + (26 - aw) / 2, y + 6, UiFonts.Style.BOLD, 10, UiTheme.ACCENT);
            int bx = bodyX + 36;
            UiDraw.rounded(g, bx, y, 64, 28, 14, UiTheme.AI_BUBBLE);
            drawTyping(g, bx + 16, y + 10);
        }
        g.disableScissor();
        if (scroll < maxScroll) {
            int x = latestX(), y = latestY();
            int size = 20;
            var style = UiFonts.Style.BOLD;
            boolean hot = hover == HIT_LATEST;
            UiDraw.circle(g, x, y, LATEST_SIZE, hot ? UiTheme.ACCENT : UiTheme.CHIP_BG);
            UiFonts.draw(g, "↓", x + (LATEST_SIZE - UiFonts.width("↓", style, size)) / 2,
                    y + (LATEST_SIZE - UiFonts.lineHeight(style, size)) / 2,
                    style, size, hot ? UiTheme.BG : UiTheme.TEXT);
        }
        if (hover != HIT_LATEST) renderChatItemTooltip(g, mx, my);
    }

    private int latestX() { return bodyX + bodyW - LATEST_SIZE - 12; }
    private int latestY() { return bodyY + bodyH - LATEST_SIZE - 8; }

    private void drawScrollBar(GuiGraphics g) {
        if (maxScroll <= 0) return;
        int trackX = px + pw - 14;
        int trackY = bodyY + 4;
        int trackH = Math.max(8, bodyH - 8);
        UiDraw.rounded(g, trackX, trackY, 5, trackH, 3, UiTheme.SCROLL_TRACK);
        int thumbH = Math.max(24, (int) (trackH * (bodyH / (double) (bodyH + maxScroll))));
        int thumbY = trackY + (int) ((trackH - thumbH) * (scroll / (double) maxScroll));
        UiDraw.rounded(g, trackX, thumbY, 5, thumbH, 3, UiTheme.SCROLL_THUMB);
    }

    private void drawTyping(GuiGraphics g, int x, int y) {
        long t = System.currentTimeMillis();
        for (int i = 0; i < 3; i++) {
            double phase = ((t / 180.0) - i) % 3.0;
            if (phase < 0) phase += 3;
            int bounce = phase < 1 ? (int) (Math.sin(phase * Math.PI) * 3) : 0;
            UiDraw.circle(g, x + i * 12, y - bounce, 7, 0xFFB0A888);
        }
    }

    private static String modePrefLabel() {
        String p = ClientDisplay.aiMode();
        for (int i = 0; i < ClientDisplay.AI_MODES.length; i++) {
            if (ClientDisplay.AI_MODES[i].equals(p)) return ClientDisplay.AI_MODE_LABELS[i];
        }
        return p;
    }

    /** Small pill after the tabs: 伺服器 / 本地 / 偵測中… / 無 AI. */
    private void renderModeBadge(GuiGraphics g) {
        String text = "● " + AiMode.label();
        int w = UiFonts.width(text, UiFonts.Style.REGULAR, UiTheme.META) + 18;
        int h = tabH;
        int x = (showSettingsTab() ? tabSetX : tabStatX) + tabW + 12;
        int limit = tab == 0 ? clearBtnX - 8 : px + pw - 16;
        if (x + w > limit) return; // too narrow; the 狀態 tab still shows the mode
        int color = switch (AiMode.state()) {
            case LOCAL -> 0xFF7FC8A9;
            case SERVER -> 0xFF8AB4F8;
            case PROBING -> 0xFFE0C068;
            default -> 0xFFE08080;
        };
        UiDraw.rounded(g, x, tabY, w, h, Math.max(8, h / 2), 0xFF2A2C38); // opaque: blend state may be off here
        int ty = tabY + Math.max(0, (h - UiFonts.lineHeight(UiFonts.Style.REGULAR, UiTheme.META)) / 2);
        UiFonts.draw(g, text, x + 9, ty, UiFonts.Style.REGULAR, UiTheme.META, color);
    }

    private void renderStatus(GuiGraphics g) {
        int reviewHeight = 0;
        JsonObject fields = null;
        try {
            if (JsonParser.parseString(ClientState.statusJson) instanceof JsonObject status) fields = status;
        } catch (JsonParseException ignored) {}
        if (fields != null && fields.has("toolBlockedCount")) {
            String text = "工具審核被擋次數：" + minechatlm.util.JsonUtil.str(fields, "toolBlockedCount", "0");
            String latest = minechatlm.util.JsonUtil.str(fields, "toolBlockedLatest", "");
            if (!latest.isBlank()) text += "\n最近一筆：" + latest;
            var style = UiFonts.Style.REGULAR;
            int lineHeight = UiFonts.lineHeight(style, UiTheme.BODY) + 4;
            var lines = UiFonts.wrapLines(text, style, UiTheme.BODY, Math.max(8, bodyW));
            reviewHeight = 8 + lines.size() * lineHeight;
            UiPx.scissor(g, bodyX, bodyY, bodyW + 10, bodyH);
            int y = bodyY + 8;
            for (String line : lines) {
                UiFonts.draw(g, line, bodyX, y, style, UiTheme.BODY, UiTheme.TEXT_DIM);
                y += lineHeight;
            }
            g.disableScissor();
        }
        maxScroll = StatusView.render(g, bodyX, bodyY + reviewHeight, bodyW,
                Math.max(0, bodyH - reviewHeight), scroll, modePrefLabel());
    }

    // Compact chat-app tiles above the composer: square preview + corner ×.
    private static final int CHIP_H = 56;
    private static final int CHIP_W = 56;
    private static final int CHIP_CLOSE = 16;
    private static final int CHIP_GAP = 8;
    private static final int CHIP_RADIUS = 12;

    private int chipX(int index) { return px + 18 + index * (CHIP_W + CHIP_GAP); }
    private int chipY() { return inputY - CHIP_H - 8; }
    private int chipCloseX(int index) { return chipX(index) + CHIP_W - CHIP_CLOSE + 4; }
    private int chipCloseY() { return chipY() - 4; }

    private static String thumbKey(ClientState.Attachment a) {
        return a.name + "|" + a.data.length + "|" + System.identityHashCode(a);
    }

    /** Off-thread decode; failures are remembered so nothing is retried every frame. */
    private void prepareThumb(ClientState.Attachment a) {
        if (a.thumbDone) return;
        a.thumbDone = true;
        clipboard.execute(() -> a.thumb = UiDraw.roundedArgb(a.data, CHIP_W, CHIP_RADIUS));
    }

    private void pruneThumbs() {
        if (thumbs.isEmpty()) return;
        java.util.Set<String> live = new java.util.HashSet<>();
        for (ClientState.Attachment a : ClientState.attachments) live.add(thumbKey(a));
        thumbs.entrySet().removeIf(e -> {
            if (live.contains(e.getKey())) return false;
            e.getValue().close();
            return true;
        });
    }

    @Override
    public void removed() {
        draft = inputText;
        for (UiDraw.Tex t : thumbs.values()) t.close();
        thumbs.clear();
        super.removed();
    }

    private void renderChips(GuiGraphics g, int mx, int my) {
        if (thumbs.size() > ClientState.attachments.size()) pruneThumbs();
        if (ClientState.attachments.isEmpty()) return;
        int y = chipY();
        int i = 0;
        for (ClientState.Attachment a : ClientState.attachments) {
            int x = chipX(i);
            String key = thumbKey(a);
            UiDraw.Tex th = thumbs.get(key);
            if (th == null && a.thumb != null) {
                // 2.6.3: decode happened on the clipboard thread; only the 56px upload is here.
                th = UiDraw.registerRounded(a.thumb);
                a.thumb = null;
                thumbs.put(key, th);
            } else if (th == null && !a.thumbDone) {
                prepareThumb(a);
            }
            if (th != null) {
                UiDraw.blitImage(g, th.loc, x, y, CHIP_W, CHIP_H);
            } else {
                UiDraw.rounded(g, x, y, CHIP_W, CHIP_H, CHIP_RADIUS, 0xFF14141A);
            }
            UiDraw.rounded(g, x, y, CHIP_W, CHIP_H, CHIP_RADIUS, 0x22000000);
            int cx = chipCloseX(i);
            int cy = chipCloseY();
            boolean over = mx >= cx && mx <= cx + CHIP_CLOSE && my >= cy && my <= cy + CHIP_CLOSE;
            UiDraw.rounded(g, cx, cy, CHIP_CLOSE, CHIP_CLOSE, CHIP_CLOSE / 2,
                    over ? 0xE0C04545 : 0xE022221C);
            UiDraw.iconClose(g, cx + 3, cy + 3, CHIP_CLOSE - 6, over ? 0xFFFFFFFF : UiTheme.TEXT);
            i++;
        }
    }

    private void renderComposer(GuiGraphics g, int mx, int my) {
        boolean focus = inputFocused;
        UiDraw.rounded(g, px + 14, inputY, pw - 28, inputH, UiTheme.RADIUS_INPUT, UiTheme.INPUT_BG);
        UiDraw.roundedStroke(g, px + 14, inputY, pw - 28, inputH, UiTheme.RADIUS_INPUT,
                focus ? UiTheme.INPUT_BORDER_F : UiTheme.INPUT_BORDER, focus ? 1.4f : 1f);

        drawPlusButton(g, attachX, inputY + Math.max(0, (inputH - 36) / 2), 36, 36, hover == HIT_ATTACH);
        drawShotButton(g, shotX, inputY + Math.max(0, (inputH - 36) / 2), 36, 36, hover == HIT_SHOT);
        // send
        UiDraw.circle(g, sendX, inputY + Math.max(0, (inputH - 36) / 2), 36, hover == HIT_SEND ? 0xFFF0E0A8 : UiTheme.SEND_BG);
        UiDraw.iconSend(g, sendX + 6, inputY + Math.max(0, (inputH - 36) / 2) + 6, 24, UiTheme.SEND_FG);

        String shown = inputText;
        String placeholder = "輸入訊息，Enter 送出";
        boolean empty = shown.isEmpty();
        int textX = inputX;
        int textY = inputY + 12;
        int textMax = inputW;
        if (empty) {
            String ph = placeholder;
            while (ph.length() > 1 && UiFonts.width(ph, UiFonts.Style.REGULAR, UiTheme.BODY) > textMax) {
                ph = ph.substring(0, ph.length() - 1);
            }
            if (!ph.equals(placeholder) && ph.length() > 1) {
                ph = ph.substring(0, Math.max(1, ph.length() - 1)) + "…";
            }
            UiPx.scissor(g, textX, inputY, Math.max(1, textMax), inputH);
            UiFonts.draw(g, ph, textX, textY, UiFonts.Style.REGULAR, UiTheme.BODY, UiTheme.TEXT_MUTED);
            g.disableScissor();
        } else {
            // scroll text if too long
            String vis = shown;
            int caretPx = UiFonts.width(shown.substring(0, Math.min(caret, shown.length())), UiFonts.Style.REGULAR, UiTheme.BODY);
            int off = 0;
            if (caretPx > textMax - 8) off = caretPx - (textMax - 8);
            // naive: cut left characters
            while (off > 0 && !vis.isEmpty() && UiFonts.width(vis, UiFonts.Style.REGULAR, UiTheme.BODY) > textMax) {
                vis = vis.substring(1);
                off -= 8;
            }
            UiFonts.draw(g, vis, textX, textY, UiFonts.Style.REGULAR, UiTheme.BODY, UiTheme.TEXT);
        }
        if (focus && (System.currentTimeMillis() / 500) % 2 == 0) {
            int cx = textX + (empty ? 0 : UiFonts.width(visiblePrefix(shown, textMax), UiFonts.Style.REGULAR, UiTheme.BODY));
            g.fill(cx, textY + 1, cx + 1, textY + 18, UiTheme.ACCENT);
        }
        renderSlashHints(g, mx, my);
    }

    private String visiblePrefix(String shown, int textMax) {
        String prefix = shown.substring(0, Math.min(caret, shown.length()));
        if (UiFonts.width(prefix, UiFonts.Style.REGULAR, UiTheme.BODY) <= textMax - 8) return prefix;
        while (prefix.length() > 0 && UiFonts.width(prefix, UiFonts.Style.REGULAR, UiTheme.BODY) > textMax - 8) {
            prefix = prefix.substring(1);
        }
        return prefix;
    }

    private java.util.List<SlashCommands.Cmd> slashSuggestions() {
        if (tab != 0 || inputText == null || !inputText.startsWith("/")) return List.of();
        if (inputText.contains("\n")) return List.of();
        return SlashCommands.suggestions(inputText);
    }

    private void renderSlashHints(GuiGraphics g, int mx, int my) {
        var list = slashSuggestions();
        if (list.isEmpty()) return;
        int meta = UiTheme.META;
        int lh = UiFonts.lineHeight(UiFonts.Style.REGULAR, meta);
        int rowH = lh + 10;
        int boxH = 8 + list.size() * rowH;
        int boxW = Math.min(bodyW, pw - 28);
        int boxX = px + 14;
        int boxY = inputY - boxH - 6;
        if (boxY < bodyY) boxY = bodyY;
        UiDraw.rounded(g, boxX, boxY, boxW, boxH, 10, 0xF01A1A22);
        UiDraw.roundedStroke(g, boxX, boxY, boxW, boxH, 10, 0xFF3A3A46, 1f);
        int y = boxY + 4;
        for (int i = 0; i < list.size(); i++) {
            SlashCommands.Cmd c = list.get(i);
            boolean hot = in(mx, my, boxX, y, boxW, rowH);
            if (hot) UiDraw.rounded(g, boxX + 4, y, boxW - 8, rowH, 8, 0x22FFFFFF);
            UiFonts.draw(g, c.name(), boxX + 10, y + 4, UiFonts.Style.BOLD, meta, UiTheme.ACCENT);
            int nw = UiFonts.width(c.name(), UiFonts.Style.BOLD, meta) + 16;
            String hint = c.hint();
            int budget = boxW - nw - 16;
            if (budget > 40 && hint != null) {
                String h = hint;
                while (h.length() > 1 && UiFonts.width(h, UiFonts.Style.REGULAR, meta) > budget) h = h.substring(0, h.length() - 1);
                if (!h.equals(hint)) h = h.substring(0, Math.max(1, h.length() - 1)) + "…";
                UiFonts.draw(g, h, boxX + nw, y + 4, UiFonts.Style.REGULAR, meta, UiTheme.TEXT_DIM);
            }
            y += rowH;
        }
    }

    private int slashHit(int mx, int my) {
        var list = slashSuggestions();
        if (list.isEmpty()) return HIT_NONE;
        int meta = UiTheme.META;
        int lh = UiFonts.lineHeight(UiFonts.Style.REGULAR, meta);
        int rowH = lh + 10;
        int boxH = 8 + list.size() * rowH;
        int boxW = Math.min(bodyW, pw - 28);
        int boxX = px + 14;
        int boxY = inputY - boxH - 6;
        if (boxY < bodyY) boxY = bodyY;
        if (!in(mx, my, boxX, boxY, boxW, boxH)) return HIT_NONE;
        int y = boxY + 4;
        for (int i = 0; i < list.size(); i++) {
            if (in(mx, my, boxX, y, boxW, rowH)) return HIT_SLASH + i;
            y += rowH;
        }
        return HIT_NONE;
    }

    private void drawPlusButton(GuiGraphics g, int x, int y, int w, int h, boolean hovered) {
        if (hovered) UiDraw.rounded(g, x, y, w, h, 12, 0x22FFFFFF);
        UiDraw.iconPlus(g, x + (w - 18) / 2, y + (h - 18) / 2, 18,
                hovered ? UiTheme.ACCENT : UiTheme.TEXT_DIM);
    }

    private void drawShotButton(GuiGraphics g, int x, int y, int w, int h, boolean hovered) {
        if (hovered) UiDraw.rounded(g, x, y, w, h, 12, 0x22FFFFFF);
        UiDraw.iconShot(g, x + (w - 18) / 2, y + (h - 18) / 2, 18,
                hovered ? UiTheme.ACCENT : UiTheme.TEXT_DIM);
    }

    private int hitTest(int mx, int my) {
        if (tab == 0) {
            int sh = slashHit(mx, my);
            if (sh != HIT_NONE) return sh;
            if (confirmClear) {
                if (in(mx, my, clearYesX, clearBtnY, clearBtnW, clearBtnH)) return HIT_CLEAR_YES;
                if (in(mx, my, clearNoX, clearBtnY, clearConfirmW, clearBtnH)) return HIT_CLEAR_NO;
            } else if (ClientState.canUndoClear()) {
                if (in(mx, my, clearBtnX, clearBtnY, clearBtnW, clearBtnH)) return HIT_UNDO;
            } else if (in(mx, my, clearBtnX, clearBtnY, clearBtnW, clearBtnH)) {
                return HIT_CLEAR;
            }
        }
        if (in(mx, my, tabChatX, tabY, tabW, tabH + 8)) return HIT_TAB_CHAT;
        if (in(mx, my, tabStatX, tabY, tabW, tabH + 8)) return HIT_TAB_STAT;
        if (showSettingsTab() && in(mx, my, tabSetX, tabY, tabW, tabH + 8)) return HIT_TAB_SET;
        if (tab == 0 && recipes.isOpen() && dividerH > 0
                && in(mx, my, dividerX, py, dividerW, dividerH)) return HIT_DIVIDER;
        if (tab == 0) {
        int btnY = inputY + Math.max(0, (inputH - 36) / 2);
        if (in(mx, my, attachX, btnY, 36, 36)) return HIT_ATTACH;
        if (in(mx, my, shotX, btnY, 36, 36)) return HIT_SHOT;
        if (in(mx, my, sendX, btnY, 36, 36)) return HIT_SEND;
        if (!ClientState.attachments.isEmpty()) {
            int n = 0;
            for (ClientState.Attachment ignored : ClientState.attachments) {
                if (in(mx, my, chipCloseX(n), chipCloseY(), CHIP_CLOSE, CHIP_CLOSE)) return HIT_CHIP_X + n * 10;
                n++;
            }
        }
        if (in(mx, my, px + 14, inputY, pw - 28, inputH)) return HIT_INPUT;
        }
        if (tab == 0) {
            if (scroll < maxScroll && in(mx, my, latestX(), latestY(), LATEST_SIZE, LATEST_SIZE)) return HIT_LATEST;
            for (int i = 0; i < bubbles.size(); i++) {
                Bubble b = bubbles.get(i);
                if (!b.user && b.thinkH > 0) {
                    int hy = bodyY + b.thinkHeaderY - scroll;
                    if (in(mx, my, b.thinkX, hy - 2, b.thinkW, Math.max(22, b.thinkH + 2))) return HIT_THINK + i;
                }
                int[] meta = metaRow(b);
                int[] rect = copyButtonRect(b, meta[0], meta[2]);
                if (in(mx, my, rect[0], rect[1], rect[2], rect[3])) return HIT_COPY + i;
            }
        }
        if (maxScroll > 0 && in(mx, my, px + pw - 16, bodyY, 12, bodyH)) return HIT_SCROLL;
        return HIT_NONE;
    }

    /** nameY, avatarY, copyH in framebuffer pixels. */
    private int[] metaRow(Bubble b) {
        int metaLh = UiFonts.lineHeight(UiFonts.Style.REGULAR, UiTheme.META);
        int rowTop = bodyY + b.bubbleY - b.metaRowH - scroll;
        int rowInner = Math.max(metaLh, b.metaRowH - 8);
        int nameY = rowTop + Math.max(0, (rowInner - metaLh) / 2);
        int avatarY = rowTop + Math.max(0, (rowInner - b.avatarSize) / 2);
        int copyH = Math.max(16, metaLh + 4);
        return new int[] { nameY, avatarY, copyH };
    }

    private int[] copyButtonRect(Bubble b, int nameY, int copyH) {
        String copy = "複製";
        int cw = UiFonts.width(copy, UiFonts.Style.REGULAR, UiTheme.META) + 14;
        int copyY = nameY - 1;
        int copyX;
        if (b.user) {
            copyX = b.bubbleX + b.bubbleW - cw;
        } else {
            String label = "Mine Chat LM  " + TIME.format(Instant.ofEpochMilli(b.msg.ts));
            int lw = UiFonts.width(label, UiFonts.Style.REGULAR, UiTheme.META);
            copyX = bodyX + b.avatarSize + 8 + lw + 8;
        }
        return new int[] { copyX, copyY, cw, copyH };
    }

    private MarkdownView.Hit hoveredChatHit(int mx, int my) {
        if (tab != 0) return null;
        for (Bubble b : bubbles) {
            int originY = bodyY + b.contentY - scroll;
            MarkdownView.Hit hit = b.view.hit(b.contentX, originY, 0, mx, my);
            if (hit != null && hit.item != null && !hit.item.isEmpty()) return hit;
        }
        return null;
    }

    /** Vanilla tooltip at GUI scale, parked above the icon so it does not cover the row. */
    private void renderChatItemTooltip(GuiGraphics g, int fmx, int fmy) {
        MarkdownView.Hit hit = hoveredChatHit(fmx, fmy);
        if (hit == null || hit.item == null || hit.item.isEmpty()) return;
        double s = Math.max(1.0, UiPx.scale());
        int gx = (int) Math.floor(fmx / s);
        int gy = (int) Math.floor(fmy / s);
        int ax = (int) Math.floor(hit.x / s);
        int ay = (int) Math.floor(hit.y / s);
        int aw = Math.max(1, (int) Math.ceil(hit.w / s));
        int ah = Math.max(1, (int) Math.ceil(hit.h / s));
        UiPx.itemTooltip(g, hit.item, gx, gy, ax, ay, aw, ah);
    }

    private static boolean in(int mx, int my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        int fmx = UiPx.toFb(mx), fmy = UiPx.toFb(my);
        if (recipes.mouseScrolled(fmx, fmy, sy)) return true;
        if (in(fmx, fmy, px, py, pw, ph)) {
            int step = Math.max(36, UiFonts.lineHeight(UiFonts.Style.REGULAR, UiTheme.BODY) + 8);
            scroll -= (int) Math.round(sy * step);
            noteUserScroll();
            return true;
        }
        return super.mouseScrolled(mx, my, sx, sy);
    }

    private boolean selectHeaderTab(int id) {
        if (id == HIT_TAB_CHAT) {
            tab = 0;
            stickToBottom = true;
            relayout(true);
            scroll = maxScroll;
            setImeFocus(true);
            return true;
        }
        if (id == HIT_TAB_STAT) {
            tab = 1;
            setImeFocus(false);
            ClientNet.refresh();
            relayout(true);
            return true;
        }
        if (id == HIT_TAB_SET) {
            tab = 2;
            setImeFocus(false);
            if (!settings.dirty) ClientNet.requestConfig();
            relayout(true);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        int fmx = UiPx.toFb(mx), fmy = UiPx.toFb(my);
        // Header tabs first, before the focused EditBox or recipe panel can eat
        // the first click. Also remember the press so mouseReleased can finish it.
        int header = hitTest(fmx, fmy);
        if (header == HIT_TAB_CHAT || header == HIT_TAB_STAT || header == HIT_TAB_SET) {
            pressedTab = header;
            if (composerBox != null) {
                composerBox.setFocused(false);
                if (getFocused() == composerBox) setFocused(null);
            }
            setImeFocus(false);
            return selectHeaderTab(header);
        }
        pressedTab = HIT_NONE;
        if (tab == 0 && recipes.isOpen() && (header == HIT_DIVIDER || in(fmx, fmy, dividerX, py, dividerW, dividerH))) {
            draggingDivider = true;
            dragWinRight = px + pw;
            return true;
        }
        if (tab == 0 && recipes.isOpen() && recipes.contains(fmx, fmy)) {
            boolean was = recipes.isOpen();
            if (recipes.mouseClicked(fmx, fmy, button)) {
                relayout(true);
                return true;
            }
            if (was && !recipes.isOpen()) relayout(true);
        }
        int chrome = hitTest(fmx, fmy);
        if (chrome == HIT_LATEST) {
            if (button == 0) {
                stickToBottom = true;
                pinIfSticky();
            }
            return true;
        }
        // Tabs/composer must win: scrolled bubbles can draw under the header.
        if (tab == 0 && chrome == HIT_NONE && in(fmx, fmy, bodyX, bodyY, bodyW, bodyH)) {
            for (int i = 0; i < bubbles.size(); i++) {
                Bubble b = bubbles.get(i);
                MarkdownView.Hit hit = b.view.hit(b.contentX, bodyY + b.contentY - scroll, 0, fmx, fmy);
                if (hit != null && hit.url != null && button == 0) {
                    MarkdownView.openLink(this, hit.url);
                    return true;
                }
                if (hit != null && hit.item != null && !hit.item.isEmpty()) {
                    boolean forceFallback = hasAltDown();
                    if (!recipes.open(hit.item, button == 1, forceFallback)) {
                        toast(recipes.lastStatus(), 4500);
                    } else {
                        setImeFocus(false);
                        relayout(true);
                    }
                    return true;
                }
            }
            if (button != 0) return false;
            for (int i = 0; i < bubbles.size(); i++) {
                Bubble b = bubbles.get(i);
                int oy = bodyY + b.contentY - scroll;
                if (in(fmx, fmy, b.bubbleX, bodyY + b.bubbleY - scroll, b.bubbleW, b.bubbleH)) {
                    int idx = b.view.charIndexAt(b.contentX, oy, 0, fmx, fmy);
                    if (idx < 0) idx = 0;
                    long now = System.currentTimeMillis();
                    if (lastClickBubble == i && now - lastClickMs < 350 && Math.abs(idx - lastClickIndex) <= 2) {
                        selBubble = i;
                        selStart = b.view.wordStart(idx);
                        selEnd = b.view.wordEnd(idx);
                        draggingSelect = false;
                    } else {
                        selBubble = i;
                        selStart = selEnd = idx;
                        draggingSelect = true;
                    }
                    lastClickMs = now;
                    lastClickBubble = i;
                    lastClickIndex = idx;
                    setImeFocus(false);
                    return true;
                }
            }
        }
        int id = hitTest(fmx, fmy);
        hover = id;
        if (id >= HIT_SLASH && id < HIT_SLASH + 16) {
            var list = slashSuggestions();
            int i = id - HIT_SLASH;
            if (i >= 0 && i < list.size()) {
                inputText = list.get(i).name();
                caret = inputText.length();
                if (composerBox != null) { composerBox.setValue(inputText); composerBox.setCursorPosition(caret); }
                send();
            }
            return true;
        }
        if (id == HIT_CLEAR) {
            confirmClear = true;
            relayout(true);
            return true;
        }
        if (id == HIT_CLEAR_NO) {
            confirmClear = false;
            relayout(true);
            return true;
        }
        if (id == HIT_CLEAR_YES) {
            confirmClear = false;
            ClientNet.clearSession();
            toast("正在清空你目前的對話…", 1500);
            relayout(true);
            return true;
        }
        if (id == HIT_UNDO) {
            ClientNet.undoClear();
            toast("正在復原…", 1500);
            relayout(true);
            return true;
        }
        if (id >= HIT_COPY && id < HIT_THINK) {
            copyBubble(id - HIT_COPY);
            return true;
        }
        if (id >= HIT_THINK) {
            int idx = id - HIT_THINK;
            if (idx >= 0 && idx < bubbles.size()) {
                ClientState.Msg m = bubbles.get(idx).msg;
                m.thinkingOpen = !m.thinkingOpen;
                relayout(true);
            }
            return true;
        }
        if (tab == 2) {
            handleSettings(settings.click(fmx, fmy));
            return true;
        }
        if (id == HIT_ATTACH) { pasteImage(); return true; }
        if (id == HIT_SHOT) { attachShot(); return true; }
        if (id == HIT_SEND) { send(); return true; }
        if (id == HIT_INPUT) { setImeFocus(true); return true; }
        if (id >= HIT_CHIP_X) {
            int idx = (id - HIT_CHIP_X) / 10;
            if (idx >= 0 && idx < ClientState.attachments.size()) {
                ClientState.attachments.remove(idx);
                relayout(true);
            }
            return true;
        }
        if (id == HIT_SCROLL) {
            draggingScroll = true;
            jumpScroll(fmy);
            return true;
        }
        setImeFocus(false);
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        int fmx = UiPx.toFb(mx), fmy = UiPx.toFb(my);
        if (draggingSelect && button == 0 && selBubble >= 0 && selBubble < bubbles.size()) {
            Bubble b = bubbles.get(selBubble);
            int oy = bodyY + b.contentY - scroll;
            int idx = b.view.charIndexAt(b.contentX, oy, 0, fmx, fmy);
            if (idx >= 0) selEnd = idx;
            return true;
        }
        if (draggingScroll && button == 0) {
            jumpScroll(UiPx.toFb(my));
            return true;
        }
        if (draggingDivider && button == 0) {
            dragDividerTo(fmx);
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (draggingDivider) {
            draggingDivider = false;
            int fmx = UiPx.toFb(mx);
            dragDividerTo(fmx);
            recipes.applyDragFbWidth(currentPanelFbWidth(), true);
            relayout(true);
        }
        draggingScroll = false;
        draggingSelect = false;
        int fmx = UiPx.toFb(mx), fmy = UiPx.toFb(my);
        int header = hitTest(fmx, fmy);
        // If press was eaten by focus transfer, still honor a release on the tab.
        if (pressedTab == HIT_TAB_CHAT || pressedTab == HIT_TAB_STAT || pressedTab == HIT_TAB_SET) {
            int want = (header == pressedTab) ? header : pressedTab;
            pressedTab = HIT_NONE;
            if (want == HIT_TAB_CHAT && tab != 0
                    || want == HIT_TAB_STAT && tab != 1
                    || want == HIT_TAB_SET && tab != 2) {
                selectHeaderTab(want);
            }
            return true;
        }
        pressedTab = HIT_NONE;
        return super.mouseReleased(mx, my, button);
    }

    private void jumpScroll(int fmy) {
        int trackY = bodyY + 4;
        int trackH = bodyH - 8;
        double t = (fmy - trackY) / (double) trackH;
        scroll = (int) Math.round(t * maxScroll);
        noteUserScroll();
    }

    @Override
    public boolean charTyped(char code, int mods) {
        if (tab == 2) return settings.charTyped(code) || super.charTyped(code, mods);
        if (composerBox != null && composerBox.isFocused()) {
            boolean ok = composerBox.charTyped(code, mods);
            syncFromBox();
            return ok || true;
        }
        if (!inputFocused) return super.charTyped(code, mods);
        if (code == 0 || Character.isISOControl(code)) return false;
        if (inputText.length() >= 500) return true;
        String left = inputText.substring(0, caret);
        String right = inputText.substring(caret);
        inputText = left + code + right;
        caret++;
        if (composerBox != null) {
            composerBox.setValue(inputText);
            composerBox.setCursorPosition(caret);
        }
        return true;
    }

    private void syncFromBox() {
        if (composerBox == null) return;
        inputText = composerBox.getValue();
        caret = composerBox.getCursorPosition();
    }

    private void renderClearControls(GuiGraphics g, int mx, int my) {
        int meta = UiTheme.META;
        int lh = UiFonts.lineHeight(UiFonts.Style.REGULAR, meta);
        if (confirmClear) {
            boolean yesHot = hover == HIT_CLEAR_YES;
            boolean noHot = hover == HIT_CLEAR_NO;
            UiDraw.rounded(g, clearYesX, clearBtnY, clearBtnW, clearBtnH, 10,
                    yesHot ? 0x44C45C26 : 0x33FFFFFF);
            String yes = "確定清空";
            int yw = UiFonts.width(yes, UiFonts.Style.REGULAR, meta);
            UiFonts.draw(g, yes, clearYesX + (clearBtnW - yw) / 2,
                    clearBtnY + Math.max(2, (clearBtnH - lh) / 2),
                    UiFonts.Style.REGULAR, meta, yesHot ? UiTheme.ACCENT : UiTheme.TEXT);
            UiDraw.rounded(g, clearNoX, clearBtnY, clearConfirmW, clearBtnH, 10,
                    noHot ? 0x22FFFFFF : 0x18FFFFFF);
            String no = "取消";
            int nw = UiFonts.width(no, UiFonts.Style.REGULAR, meta);
            UiFonts.draw(g, no, clearNoX + (clearConfirmW - nw) / 2,
                    clearBtnY + Math.max(2, (clearBtnH - lh) / 2),
                    UiFonts.Style.REGULAR, meta, noHot ? UiTheme.ACCENT : UiTheme.TEXT_DIM);
            return;
        }
        boolean hot = hover == HIT_CLEAR || hover == HIT_UNDO;
        String label = ClientState.canUndoClear() ? "復原" : "清空";
        UiDraw.rounded(g, clearBtnX, clearBtnY, clearBtnW, clearBtnH, 10,
                hot ? 0x22FFFFFF : 0x00000000);
        int lw = UiFonts.width(label, UiFonts.Style.REGULAR, meta);
        UiFonts.draw(g, label, clearBtnX + (clearBtnW - lw) / 2,
                clearBtnY + Math.max(2, (clearBtnH - lh) / 2),
                UiFonts.Style.REGULAR, meta, hot ? UiTheme.ACCENT : UiTheme.TEXT_MUTED);
    }

    private void copyBubble(int index) {
        if (index < 0 || index >= bubbles.size()) return;
        Bubble b = bubbles.get(index);
        String text;
        if (selBubble == index && selStart != selEnd) text = b.view.slice(selStart, selEnd);
        else text = b.view.plainText();
        if (text == null || text.isBlank()) text = b.msg.text == null ? "" : b.msg.text;
        setClipboard(text);
        toast("已複製。", 1200);
    }

    private void setClipboard(String text) { clipboard.setClipboard(text); }

    private String selectedText() {
        if (selBubble < 0 || selBubble >= bubbles.size() || selStart == selEnd) return "";
        return bubbles.get(selBubble).view.slice(selStart, selEnd);
    }

    @Override
    public boolean keyPressed(int key, int scancode, int mods) {
        long win = minecraft.getWindow().getWindow();
        boolean ctrl = (mods & GLFW.GLFW_MOD_CONTROL) != 0
                || InputConstants.isKeyDown(win, InputConstants.KEY_LCONTROL)
                || InputConstants.isKeyDown(win, InputConstants.KEY_LWIN);
        if (ctrl && (key == InputConstants.KEY_C || key == GLFW.GLFW_KEY_C)) {
            String sel = selectedText();
            if (!sel.isEmpty()) {
                setClipboard(sel);
                toast("已複製選取文字。", 1200);
                return true;
            }
        }
        if (tab == 0 && key == GLFW.GLFW_KEY_TAB) {
            var list = slashSuggestions();
            if (!list.isEmpty()) {
                inputText = list.get(0).name();
                caret = inputText.length();
                if (composerBox != null) { composerBox.setValue(inputText); composerBox.setCursorPosition(caret); }
                return true;
            }
        }
        if (key == GLFW.GLFW_KEY_ESCAPE && tab == 2 && settings.closeMenuIfOpen()) {
            return true;
        }
        if (recipes.isOpen() && key == GLFW.GLFW_KEY_ESCAPE) {
            recipes.close();
            relayout(true);
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) { // the focused composer would otherwise swallow Esc
            onClose();
            return true;
        }
        boolean typing = composerBox != null && composerBox.isFocused() && GLFW.glfwGetKeyName(key, scancode) != null;
        if (!typing && ClientEvents.OPEN.matches(key, scancode)) {
            onClose();
            return true;
        }
        if (tab == 2) {
            String clip = null;
            if (ctrl && (key == InputConstants.KEY_V || key == GLFW.GLFW_KEY_V)) {
                clip = clipboardText();
            }
            if (settings.keyPressed(key, clip)) {
                if (settings.enterMeansAdd() && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)) {
                    handleSettings("add");
                }
                return true;
            }
            return super.keyPressed(key, scancode, mods);
        }
        if (ctrl && (key == InputConstants.KEY_V || key == GLFW.GLFW_KEY_V)) {
            // 2.6.3: image first, but read + compress on the clipboard thread (no PowerShell on
            // Ctrl+V). If there is no image, the text paste runs back on the Render thread.
            pasteImageAsync(false, true);
            return true;
        }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            if ((mods & GLFW.GLFW_MOD_SHIFT) == 0) {
                send();
                return true;
            }
        }
        if (composerBox != null && composerBox.isFocused()) {
            boolean ok = composerBox.keyPressed(key, scancode, mods);
            syncFromBox();
            return ok || true;
        }
        if (!inputFocused) return super.keyPressed(key, scancode, mods);
        if (key == GLFW.GLFW_KEY_BACKSPACE) {
            if (caret > 0 && !inputText.isEmpty()) {
                inputText = inputText.substring(0, caret - 1) + inputText.substring(caret);
                caret--;
            }
            return true;
        }
        if (key == GLFW.GLFW_KEY_DELETE) {
            if (caret < inputText.length()) {
                inputText = inputText.substring(0, caret) + inputText.substring(caret + 1);
            }
            return true;
        }
        if (key == GLFW.GLFW_KEY_LEFT) { caret = Math.max(0, caret - 1); return true; }
        if (key == GLFW.GLFW_KEY_RIGHT) { caret = Math.min(inputText.length(), caret + 1); return true; }
        if (key == GLFW.GLFW_KEY_HOME) { caret = 0; return true; }
        if (key == GLFW.GLFW_KEY_END) { caret = inputText.length(); return true; }
        if (ctrl && key == GLFW.GLFW_KEY_A) { caret = inputText.length(); return true; }
        return super.keyPressed(key, scancode, mods);
    }

    private boolean pasteImage() {
        pasteImageAsync(true, false);
        return true;
    }

    private void pasteImageAsync(boolean fromButton, boolean textFallback) {
        clipboard.pasteImageAsync(fromButton, textFallback);
    }

    private void addAttachments(List<ClientState.Attachment> incoming) {
        int cap = maxAttachments();
        int added = 0;
        for (var att : incoming) {
            if (ClientState.attachments.size() >= cap) {
                toast("一次最多附上 " + cap + " 張圖片。", 2500);
                break;
            }
            ClientState.attachments.add(att);
            added++;
            // 2.6.3: originals are sent untouched; tell the player when one had to be shrunk.
            if (att.note != null) toast(att.note + "。", 4000);
        }
        if (added > 0) relayout(true);
    }

    private int maxAttachments() {
        try {
            return Math.max(1, Math.min(8, Integer.parseInt(settings.field("maxImagesPerAsk").trim())));
        } catch (Exception e) {
            return 3;
        }
    }

    private void attachShot() { clipboard.attachShot(); }

    private void send() {
        String q = inputText == null ? "" : inputText.trim();
        String seedArg = SlashCommands.seedArg(q);
        if (seedArg != null) {
            clearComposer();
            LocalStructures.handleSeedCommand(seedArg);
            return;
        }
        SlashCommands.Kind slash = SlashCommands.parse(q);
        if (slash != SlashCommands.Kind.NONE) {
            clearComposer();
            runSlash(slash, q);
            return;
        }
        if (q.isEmpty() && ClientState.attachments.isEmpty()) {
            toast("請先輸入問題或附上圖片。", 2000);
            return;
        }
        var imgs = new ArrayList<>(ClientState.attachments);
        ClientState.attachments.clear();
        inputText = "";
        caret = 0;
        if (composerBox != null) {
            composerBox.setValue("");
            composerBox.setCursorPosition(0);
        }
        setImeFocus(true);
        autoOpen.clear();
        autoOpenAnswerRevision = 0;
        boolean howTo = ItemQuery.isHowTo(q);
        int idxGen = howTo ? ItemQuery.indexGeneration() : 0;
        ItemStack resolved = howTo ? ItemQuery.resolve(q, null) : ItemStack.EMPTY;
        if (!resolved.isEmpty()) recipes.open(resolved, false);
        int reqId = ClientNet.sendAsk(q, imgs, howTo, resolved, resolved.isEmpty() ? null : recipes.currentBook());
        if (howTo && resolved.isEmpty() && reqId > 0) autoOpen.start(reqId, q, idxGen > 0 ? idxGen : -1);
        if (reqId > 0) toast("已送出。", 1200);
        stickToBottom = true;
        relayout(true);
        scroll = maxScroll;
    }

    private void clearComposer() {
        inputText = "";
        caret = 0;
        if (composerBox != null) { composerBox.setValue(""); composerBox.setCursorPosition(0); }
    }

    private void runSlash(SlashCommands.Kind kind, String typed) {
        switch (kind) {
            case COMPACT -> {
                ClientNet.compactSession();
                toast("正在壓縮 CLI 對話…", 2000);
            }
            case NEW -> {
                confirmClear = false;
                ClientNet.clearSession();
                toast("正在開新對話…（60 秒內可按「復原」）", 2500);
            }
            case UNDO -> {
                if (ClientState.canUndoClear()) {
                    ClientNet.undoClear();
                    toast("正在復原…", 1500);
                } else {
                    toast("沒有可復原的對話（可能已超過 60 秒）。", 2500);
                }
            }
            case SERVER -> {
                var connection = minecraft.getConnection();
                if (connection == null) {
                    toast("尚未連線，無法送出指令。", 4000);
                } else if (AiMode.isLocal() || !ClientNet.serverHasUiChannel()) {
                    toast("這個 /ai 指令需要在有安裝 Mine Chat LM 的伺服器模式使用。", 4000);
                } else {
                    connection.sendCommand(SlashCommands.serverCommand(typed));
                    toast("已送出指令。", 1200);
                }
            }
            case UNKNOWN -> toast("未知指令「" + typed.trim() + "」。可用：/compact、/new（清空並開新對話，60 秒內可復原）、/復原、/ai seed。", 4000);
            default -> { }
        }
        stickToBottom = true;
        relayout(true);
        scroll = maxScroll;
    }

    private void renderSettings(GuiGraphics g, int mx, int my) {
        settings.testing = ClientState.configTestPending;
        if (seenConfigSeq != ClientState.configSeq) {
            seenConfigSeq = ClientState.configSeq;
            settings.load(ClientState.configJson, true);
        }
        UiPx.scissor(g, bodyX, bodyY, bodyW + 10, bodyH);
        settings.render(g, bodyX, bodyY, bodyW, bodyH, scroll, mx, my);
        g.disableScissor();
        maxScroll = settingsMaxScroll();
        clampScroll();
    }

    /** Scroll range uses the area above the sticky footer bar. */
    private int settingsMaxScroll() {
        int vis = Math.max(1, bodyH - SettingsView.footerBarH());
        return Math.max(0, settings.contentHeight() - vis);
    }

    private void handleSettings(String action) {
        if (action == null || action.isBlank()) return;
        if ("display".equals(action)) {
            relayout(true);
            toast("顯示設定已套用。", 1200);
            return;
        }
        if ("aimode".equals(action)) {
            relayout(true);
            toast("AI 模式：" + AiMode.label(), 1600);
            return;
        }
        if ("save".equals(action)) {
            if (!settings.canEdit) { toast("需要管理者權限才能儲存。", 2500); return; }
            ClientNet.saveConfig(settings.toSaveJson());
            toast("正在儲存…", 1200);
            return;
        }
        if ("reload".equals(action)) {
            settings.dirty = false;
            ClientNet.requestConfigReload();
            toast("正在從磁碟重新載入…", 1200);
            return;
        }
        if ("test".equals(action)) {
            if (!settings.canEdit) { toast("需要管理者權限才能測試連線。", 2500); return; }
            settings.testing = true;
            ClientNet.testConfig();
            toast("正在測試連線…", 1500);
            return;
        }
        if ("models".equals(action) || "modelsRefresh".equals(action)) {
            if (!settings.canEdit) { toast("需要管理者權限才能讀取模型清單。", 2500); return; }
            settings.modelsPending = true;
            ClientNet.requestModels(settings.modelsQueryJson());
            if ("modelsRefresh".equals(action)) toast("正在重新整理模型清單…", 1500);
            return;
        }
        if ("add".equals(action)) {
            if (!settings.canEdit) { toast("需要管理者權限才能更改白名單。", 2500); return; }
            if (settings.field("addName").isBlank()) { toast("請先輸入玩家名稱。", 2000); return; }
            ClientNet.saveConfig(settings.addPayload());
            settings.setField("addName", "");
            toast("正在加入白名單…", 1200);
            return;
        }
        if (action.startsWith("remove:")) {
            if (!settings.canEdit) { toast("需要管理者權限才能更改白名單。", 2500); return; }
            ClientNet.saveConfig(settings.removePayload(action.substring(7)));
            toast("正在移除…", 1200);
        }
    }



    private String clipboardText() { return clipboard.clipboardText(); }

    void insertAtCaret(String text) {
        if (inputText.length() + text.length() > 500) text = text.substring(0, Math.max(0, 500 - inputText.length()));
        inputText = inputText.substring(0, caret) + text + inputText.substring(caret);
        caret += text.length();
    }

    private final class ClipHost implements ClipboardController.Host {
        public boolean isShowing() { return net.minecraft.client.Minecraft.getInstance().screen == AdvisorScreen.this; }
        public void toast(String msg, long ms) { AdvisorScreen.this.toast(msg, ms); }
        public void addAttachments(List<ClientState.Attachment> incoming) { AdvisorScreen.this.addAttachments(incoming); }
        public boolean inputFocused() { return AdvisorScreen.this.inputFocused; }
        public void insertAtCaret(String clip) { AdvisorScreen.this.insertAtCaret(clip); }
        public net.minecraft.client.Minecraft minecraft() { return minecraft; }
        public int chipW() { return CHIP_W; }
        public int chipRadius() { return CHIP_RADIUS; }
        public int maxAttachments() { return AdvisorScreen.this.maxAttachments(); }
        public Path gameDir() { return minecraft.gameDirectory.toPath(); }
    }

    private void drawDivider(GuiGraphics g, int mx, int my) {
        if (dividerH <= 0) return;
        boolean hot = hover == HIT_DIVIDER || draggingDivider;
        int x = dividerX + dividerW / 2;
        int y0 = py + 10;
        int y1 = py + dividerH - 10;
        int color = hot ? UiTheme.ACCENT : UiTheme.BORDER_SOFT;
        g.fill(x - 1, y0, x + 1, y1, color);
        int handleH = 28;
        int hy = (y0 + y1 - handleH) / 2;
        UiDraw.rounded(g, x - 3, hy, 6, handleH, 3, hot ? UiTheme.ACCENT : 0x88FFFFFF);
    }

    private void applyResizeCursor(boolean on) {
        if (resizeCursorOn == on) return;
        resizeCursorOn = on;
        try {
            if (minecraft == null) return;
            long win = minecraft.getWindow().getWindow();
            if (on) {
                if (resizeCursor == 0) {
                    resizeCursor = GLFW.glfwCreateStandardCursor(GLFW.GLFW_HRESIZE_CURSOR);
                }
                if (resizeCursor != 0) GLFW.glfwSetCursor(win, resizeCursor);
            } else {
                GLFW.glfwSetCursor(win, 0);
            }
        } catch (Throwable ignored) {}
    }

    private void destroyResizeCursor() {
        applyResizeCursor(false);
        if (resizeCursor != 0) {
            try { GLFW.glfwDestroyCursor(resizeCursor); } catch (Throwable ignored) {}
            resizeCursor = 0;
        }
    }

    private int currentPanelFbWidth() {
        int gap = Math.max(8, DIVIDER_W);
        return Math.max(0, (px + pw) - (bodyX + bodyW + gap));
    }

    private void dragDividerTo(int fmx) {
        int sw = UiPx.fbW();
        int margin = Math.max(16, Math.min(sw, UiPx.fbH()) / 28);
        int maxWin = sw - margin * 2;
        int gap = Math.max(8, DIVIDER_W);
        int minPanel = recipes.minFbWidth();
        int maxPanel = Math.max(minPanel, maxWin - 50 - MIN_CHAT_FB - gap);
        int right = draggingDivider ? dragWinRight : (px + pw);
        int want = right - fmx - gap / 2;
        if (want < minPanel) want = minPanel;
        if (want > maxPanel) want = maxPanel;
        recipes.applyDragFbWidth(want, false);
        relayout(true);
    }

    private void retryAutoOpenRecipes() {
        if (!autoOpen.isActive()) return;
        ClientState.Msg msg = null;
        for (int i = ClientState.history.size() - 1; i >= 0; i--) {
            ClientState.Msg candidate = ClientState.history.get(i);
            if (candidate.requestId == autoOpen.requestId()) {
                msg = candidate;
                break;
            }
        }
        ItemStack resolved = ItemStack.EMPTY;
        int gen = ItemQuery.indexGeneration();
        if (autoOpen.needsQuestionLookup(gen)) {
            resolved = ItemQuery.resolve(autoOpen.question(), null);
            autoOpen.markQuestionChecked(gen);
        }
        if (resolved.isEmpty()) {
            if (msg != null && msg.answerRevision != autoOpenAnswerRevision) {
                autoOpen.nextExtraTag("");
                autoOpenAnswerRevision = msg.answerRevision;
            }
            String tag = autoOpen.nextExtraTag(msg == null ? null : msg.text);
            if (tag != null) resolved = ItemQuery.fromTagId(tag);
        }
        if (!resolved.isEmpty()) {
            recipes.open(resolved, false);
            autoOpen.clear();
            relayout(true);
            return;
        }
        if (!ClientState.awaiting && (msg == null || !msg.streaming)) autoOpen.clear();
    }

    private static String lastThinkLine(String body) {
        if (body == null) return "";
        String t = body.strip();
        if (t.isBlank()) return "";
        int nl = Math.max(t.lastIndexOf('\n'), t.lastIndexOf('\r'));
        return nl >= 0 ? t.substring(nl + 1).strip() : t;
    }

    private static String ellipsize(String text, int maxW, int px) {
        if (text == null) return "";
        if (UiFonts.width(text, UiFonts.Style.REGULAR, px) <= maxW) return text;
        String dots = "…";
        int dw = UiFonts.width(dots, UiFonts.Style.REGULAR, px);
        int lo = 0, hi = text.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (UiFonts.width(text.substring(0, mid), UiFonts.Style.REGULAR, px) + dw <= maxW) lo = mid;
            else hi = mid - 1;
        }
        return lo <= 0 ? dots : text.substring(0, lo) + dots;
    }


    private static String thinkBody(ClientState.Msg m) {
        String t = m.thinking == null ? "" : m.thinking.trim();
        if (t.isBlank() && m.streaming && m.stage != null && !m.stage.isBlank()) return m.stage;
        return t;
    }

    private static java.util.List<String> wrapLines(String text, int maxW, int px) {
        return UiFonts.wrapLines(text, UiFonts.Style.REGULAR, px, maxW);
    }

    void toast(String msg, long ms) {
        toast = msg;
        toastUntil = System.currentTimeMillis() + ms;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
