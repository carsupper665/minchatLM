package lunchtime.ai.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import org.lwjgl.glfw.GLFW;

/** Dark web-chat style 設定 form drawn in framebuffer pixels. */
public final class SettingsView {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final String[] BACKENDS = {"grok", "codex", "claude", "auto"};
    private static final String[] BACKEND_LABELS = {"Grok", "Codex", "Claude", "自動"};
    private static final String[] WSL_MODES = {"off", "on", "auto"};
    private static final String[] WSL_LABELS = {"Windows", "WSL", "自動"};

    static final class ModelOpt {
        String id = "";
        String label = "";
        String defaultEffort = "";
        boolean hint;
        final List<String> efforts = new ArrayList<>();
    }

    static final class WlRow {
        String name = "";
        String uuid = "";
    }

    String backend = "auto";
    String cliPath = "";
    String useWsl = "auto";
    String wslDistro = "";
    String extraPath = "";
    String model = "";
    String reasoningEffort = "";
    String cooldownSeconds = "8";
    String dailyCap = "40";
    String imagesPerDay = "20";
    String maxImagesPerAsk = "3";
    String maxImageBytes = String.valueOf(lunchtime.ai.net.ImageFit.MAX_BYTES);
    String maxImageDimension = "1600";
    String modelContextWindow = "128000";
    String compactThresholdPercent = "60";
    String compactRemainderPercent = "20";
    String compactMaxTokens = "0";
    String timeoutSeconds = "180";
    boolean whitelistEnabled = true;
    final List<WlRow> whitelist = new ArrayList<>();
    final List<String> online = new ArrayList<>();
    String resolvedCli = "";
    boolean canEdit;
    boolean integrated;
    /** Settings belong to the client-side local brain (2.6.0 本地模式). */
    boolean local;
    boolean loaded;
    boolean dirty;
    String addName = "";
    String focused = "";
    int caret;
    boolean backendOpen;
    boolean modelOpen;
    boolean effortOpen;
    boolean modelsPending;
    boolean modelsRequestDue;
    String modelsStatus = "";
    String modelsKind = "";
    boolean modelsFetched;
    final List<ModelOpt> modelOptions = new ArrayList<>();
    final List<String> effortOptions = new ArrayList<>();
    String testDetail = "";
    String testVersion = "";
    String testLogin = "";
    Boolean testOk;
    boolean testing;
    int contentH;

    private int bx, by, bw, bh, scroll;
    private final List<Hit> hits = new ArrayList<>();

    private static final class Hit {
        final String id;
        final int x, y, w, h;
        Hit(String id, int x, int y, int w, int h) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
        boolean contains(int mx, int my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    /** SAVE, RELOAD, TEST, ADD, REMOVE:<query>, or empty. */
    private boolean hitVisible(Hit h) {
        if ("save".equals(h.id) || "reload".equals(h.id) || "test".equals(h.id) || "modelsRefresh".equals(h.id)
                || h.id.startsWith("backendPick:") || h.id.startsWith("modelPick:") || h.id.startsWith("effortPick:")) {
            return true;
        }
        int mid = h.y + h.h / 2;
        return mid >= by && mid < by + bh - footerBarH();
    }

    public String click(int mx, int my) {
        if (backendOpen || modelOpen || effortOpen) {
            for (Hit h : hits) {
                if (h.id.startsWith("backendPick:") && h.contains(mx, my)) {
                    backend = h.id.substring("backendPick:".length());
                    dirty = true;
                    backendOpen = false;
                    modelOpen = false;
                    effortOpen = false;
                    modelsRequestDue = true;
                    modelsStatus = "正在讀取此後端的模型清單…";
                    modelsPending = true;
                    return "models";
                }
                if (h.id.startsWith("modelPick:") && h.contains(mx, my)) {
                    model = h.id.substring("modelPick:".length());
                    dirty = true;
                    modelOpen = false;
                    applyEffortsForModel();
                    return "";
                }
                if (h.id.startsWith("effortPick:") && h.contains(mx, my)) {
                    reasoningEffort = h.id.substring("effortPick:".length());
                    dirty = true;
                    effortOpen = false;
                    return "";
                }
            }
            backendOpen = false;
            modelOpen = false;
            effortOpen = false;
            return "";
        }
        // Bottom bar first so scrolled fields cannot steal those clicks.
        for (Hit h : hits) {
            if (!h.contains(mx, my) || !hitVisible(h)) continue;
            if (!("save".equals(h.id) || "reload".equals(h.id) || "test".equals(h.id))) continue;
            focused = "";
            return h.id;
        }
        for (Hit h : hits) {
            if (!h.contains(mx, my) || !hitVisible(h)) continue;
            String id = h.id;
            if ("backend".equals(id)) {
                if (canEdit) {
                    backendOpen = !backendOpen;
                    modelOpen = false;
                    effortOpen = false;
                }
                focused = "";
                return "";
            }
            if ("modelMenu".equals(id)) {
                if (canEdit) {
                    modelOpen = !modelOpen;
                    backendOpen = false;
                    effortOpen = false;
                }
                focused = "";
                return "";
            }
            if ("effortMenu".equals(id)) {
                if (canEdit) {
                    effortOpen = !effortOpen;
                    backendOpen = false;
                    modelOpen = false;
                }
                focused = "";
                return "";
            }
            if ("modelsRefresh".equals(id)) {
                focused = "";
                if (canEdit) {
                    modelsPending = true;
                    modelsStatus = "正在重新整理模型清單…";
                    return "modelsRefresh";
                }
                return "";
            }
            if (id.startsWith("wsl:")) {
                if (canEdit) {
                    useWsl = id.substring(4);
                    dirty = true;
                }
                focused = "";
                return "";
            }
            if (id.startsWith("aimode:")) {
                String m = id.substring(7);
                focused = "";
                if (!m.equals(ClientDisplay.aiMode())) {
                    ClientDisplay.setAiMode(m);
                    AiMode.preferenceChanged();
                }
                return "aimode";
            }
            if (id.startsWith("win:")) {
                ClientDisplay.setWindowScale(Float.parseFloat(id.substring(4)));
                focused = "";
                return "display";
            }
            if (id.startsWith("fontSize:")) {
                ClientDisplay.setFontSize(Integer.parseInt(id.substring(9)));
                focused = "";
                return "display";
            }
            if (id.startsWith("family:")) {
                ClientDisplay.setFamily(id.substring(7));
                focused = "";
                return "display";
            }
            if ("whitelistEnabled".equals(id)) {
                if (canEdit) {
                    whitelistEnabled = !whitelistEnabled;
                    dirty = true;
                }
                focused = "";
                return "";
            }
            if ("save".equals(id) || "reload".equals(id) || "test".equals(id) || "add".equals(id)) {
                focused = "";
                return id;
            }
            if (id.startsWith("remove:")) {
                focused = "";
                return id;
            }
            if (id.startsWith("online:")) {
                addName = id.substring(7);
                caret = addName.length();
                focused = "addName";
                return "";
            }
            focused = id;
            caret = field(id).length();
            return "";
        }
        focused = "";
        return "";
    }

    public boolean charTyped(char code) {
        if (!canEdit || focused.isEmpty()) return false;
        if (code == 0 || Character.isISOControl(code)) return false;
        String cur = field(focused);
        if (cur.length() >= 240) return true;
        if (isNumeric(focused) && !(Character.isDigit(code) || (code == '-' && cur.isEmpty()))) return true;
        String left = cur.substring(0, Math.min(caret, cur.length()));
        String right = cur.substring(Math.min(caret, cur.length()));
        setField(focused, left + code + right);
        caret++;
        dirty = true;
        return true;
    }

    public boolean closeMenuIfOpen() {
        if (backendOpen || modelOpen || effortOpen) {
            backendOpen = false;
            modelOpen = false;
            effortOpen = false;
            return true;
        }
        return false;
    }

    public boolean keyPressed(int key, String clipboard) {
        if (key == GLFW.GLFW_KEY_ESCAPE && closeMenuIfOpen()) return true;
        if (focused.isEmpty()) return false;
        if (key == GLFW.GLFW_KEY_V && clipboard != null && canEdit) {
            String clip = clipboard;
            if (isNumeric(focused)) clip = clip.replaceAll("[^0-9-]", "");
            String cur = field(focused);
            if (cur.length() + clip.length() > 240) clip = clip.substring(0, Math.max(0, 240 - cur.length()));
            setField(focused, cur.substring(0, caret) + clip + cur.substring(caret));
            caret += clip.length();
            dirty = true;
            return true;
        }
        if (key == GLFW.GLFW_KEY_BACKSPACE) {
            String cur = field(focused);
            if (caret > 0 && !cur.isEmpty() && canEdit) {
                setField(focused, cur.substring(0, caret - 1) + cur.substring(caret));
                caret--;
                dirty = true;
            }
            return true;
        }
        if (key == GLFW.GLFW_KEY_DELETE) {
            String cur = field(focused);
            if (caret < cur.length() && canEdit) {
                setField(focused, cur.substring(0, caret) + cur.substring(caret + 1));
                dirty = true;
            }
            return true;
        }
        if (key == GLFW.GLFW_KEY_LEFT) { caret = Math.max(0, caret - 1); return true; }
        if (key == GLFW.GLFW_KEY_RIGHT) { caret = Math.min(field(focused).length(), caret + 1); return true; }
        if (key == GLFW.GLFW_KEY_HOME) { caret = 0; return true; }
        if (key == GLFW.GLFW_KEY_END) { caret = field(focused).length(); return true; }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            if ("addName".equals(focused)) return true; // AdvisorScreen treats as ADD
        }
        return focused.equals("addName") && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER);
    }

    public boolean enterMeansAdd() {
        return "addName".equals(focused) && !addName.isBlank();
    }

    public void load(String json, boolean force) {
        if (!force && dirty) return;
        if (json == null || json.isBlank()) {
            if (force) { loaded = false; canEdit = false; local = false; dirty = false; }
            return;
        }
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            canEdit = bool(o, "canEdit", false);
            backend = normBackend(str(o, "backend", backend));
            cliPath = str(o, "cliPath", cliPath);
            useWsl = normWsl(str(o, "useWsl", useWsl));
            wslDistro = str(o, "wslDistro", wslDistro);
            extraPath = str(o, "extraPath", extraPath);
            model = str(o, "model", model);
            reasoningEffort = str(o, "reasoningEffort", reasoningEffort);
            cooldownSeconds = num(o, "cooldownSeconds", cooldownSeconds);
            dailyCap = num(o, "dailyCap", dailyCap);
            imagesPerDay = num(o, "imagesPerDay", imagesPerDay);
            maxImagesPerAsk = num(o, "maxImagesPerAsk", maxImagesPerAsk);
            maxImageBytes = num(o, "maxImageBytes", maxImageBytes);
            maxImageDimension = num(o, "maxImageDimension", maxImageDimension);
            modelContextWindow = num(o, "modelContextWindow", modelContextWindow);
            compactThresholdPercent = num(o, "compactThresholdPercent", compactThresholdPercent);
            compactRemainderPercent = num(o, "compactRemainderPercent", compactRemainderPercent);
            compactMaxTokens = num(o, "compactMaxTokens", compactMaxTokens);
            timeoutSeconds = num(o, "timeoutSeconds", timeoutSeconds);
            whitelistEnabled = bool(o, "whitelistEnabled", whitelistEnabled);
            resolvedCli = str(o, "resolvedCli", "");
            integrated = bool(o, "integrated", false);
            local = bool(o, "local", false);
            whitelist.clear();
            if (o.has("whitelist") && o.get("whitelist").isJsonArray()) {
                JsonArray arr = o.getAsJsonArray("whitelist");
                for (int i = 0; i < arr.size(); i++) {
                    JsonObject row = arr.get(i).getAsJsonObject();
                    WlRow r = new WlRow();
                    r.name = str(row, "name", "");
                    r.uuid = str(row, "uuid", "");
                    whitelist.add(r);
                }
            }
            online.clear();
            if (o.has("onlinePlayers") && o.get("onlinePlayers").isJsonArray()) {
                JsonArray arr = o.getAsJsonArray("onlinePlayers");
                for (int i = 0; i < arr.size(); i++) online.add(arr.get(i).getAsString());
            }
            loaded = true;
            dirty = false;
            focused = "";
            backendOpen = false;
            modelOpen = false;
            effortOpen = false;
            if (canEdit) modelsRequestDue = true;
        } catch (Exception ignored) {}
    }

    public void applyTest(String json) {
        testing = false;
        if (json == null || json.isBlank()) return;
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            testOk = bool(o, "ok", false);
            testDetail = str(o, "detail", "");
            testVersion = str(o, "version", "");
            testLogin = str(o, "login", "");
        } catch (Exception e) {
            testOk = false;
            testDetail = "無法解析測試結果。";
        }
    }

    public String toSaveJson() {
        JsonObject o = new JsonObject();
        o.addProperty("backend", backend);
        o.addProperty("cliPath", cliPath.trim());
        o.addProperty("useWsl", useWsl);
        o.addProperty("wslDistro", wslDistro.trim());
        o.addProperty("extraPath", extraPath.trim());
        o.addProperty("model", model.trim());
        o.addProperty("reasoningEffort", reasoningEffort.trim());
        o.addProperty("cooldownSeconds", parseInt(cooldownSeconds, 8));
        o.addProperty("dailyCap", parseInt(dailyCap, 40));
        o.addProperty("imagesPerDay", parseInt(imagesPerDay, 20));
        o.addProperty("maxImagesPerAsk", parseInt(maxImagesPerAsk, 3));
        o.addProperty("maxImageBytes", parseInt(maxImageBytes, lunchtime.ai.net.ImageFit.MAX_BYTES));
        o.addProperty("maxImageDimension", parseInt(maxImageDimension, 1600));
        o.addProperty("modelContextWindow", parseInt(modelContextWindow, 128000));
        o.addProperty("compactThresholdPercent", parseInt(compactThresholdPercent, 60));
        o.addProperty("compactRemainderPercent", parseInt(compactRemainderPercent, 20));
        o.addProperty("compactMaxTokens", parseInt(compactMaxTokens, 0));
        o.addProperty("timeoutSeconds", parseInt(timeoutSeconds, 180));
        o.addProperty("whitelistEnabled", whitelistEnabled);
        return GSON.toJson(o);
    }

    public String addPayload() {
        JsonObject o = new JsonObject();
        o.addProperty("whitelistAdd", addName.trim());
        return GSON.toJson(o);
    }

    public String removePayload(String query) {
        JsonObject o = new JsonObject();
        o.addProperty("whitelistRemove", query);
        return GSON.toJson(o);
    }

    public int contentHeight() { return Math.max(contentH, 1); }

    /** Wrapped notice/lead-in so long CJK lines stay inside the form at 更大×GUI3. */
    private int drawWrapped(GuiGraphics g, String text, int x, int y, int maxW,
                            UiFonts.Style st, int px, int color) {
        int rowH = lh(px);
        for (String line : UiFonts.wrapLines(text, st, px, Math.max(8, maxW))) {
            UiFonts.draw(g, line, x, y, st, px, color);
            y += rowH + 4;
        }
        return y;
    }

    public void render(GuiGraphics g, int x, int y, int w, int h, int scrollY, int mx, int my) {
        this.bx = x;
        this.by = y;
        this.bw = w;
        this.bh = h;
        this.scroll = scrollY;
        hits.clear();

        int barH = footerBarH();
        int formH = Math.max(1, h - barH - 16);
        int cx = x;
        int cy = y - scrollY;
        int cw = w - 14;

        // Clip form so long CLI paths never paint through the bottom button row.
        UiPx.scissor(g, x, y, w, Math.max(1, formH));

        if (!loaded) {
            cy = drawWrapped(g, AiMode.state() == AiMode.State.UNAVAILABLE
                            ? "目前沒有可用的 AI：" + AiMode.reason()
                            : "顯示設定可立即調整。正在讀取 AI 設定（" + AiMode.label() + "）…",
                    cx, cy, cw, UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_DIM);
            cy += 4;
        } else if (local) {
            cy = drawWrapped(g, "本地模式：AI 在你這台電腦上執行（用你自己的 CLI 與登入）。下方 AI 設定存於 config/lunchtime-ai/local/config.json，儲存後立即生效。",
                    cx, cy, cw, UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_DIM);
            cy += 4;
        } else if (canEdit && integrated) {
            cy = drawWrapped(g, "單人世界（整合伺服器）：伺服器設定儲存後立即生效，無需重開。",
                    cx, cy, cw, UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_DIM);
            cy += 4;
        } else if (canEdit) {
            cy = drawWrapped(g, "伺服器設定儲存後立即套用，無需重啟。",
                    cx, cy, cw, UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_DIM);
            cy += 4;
        }

        cy += 8;
        cy = section(g, cx, cy, cw, "AI 模式（僅此裝置）");
        cy = pills(g, cx, cy, cw, "AI 來源", "aimode",
                ClientDisplay.AI_MODES, ClientDisplay.AI_MODE_LABELS, ClientDisplay.aiMode(), mx, my);
        cy = drawWrapped(g, "目前：" + AiMode.label() + (AiMode.reason().isBlank() ? "" : "　" + AiMode.reason())
                        + "。自動＝伺服器有提供就用伺服器，沒有就在本機執行。",
                cx, cy, cw, UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_MUTED);
        cy += 8;
        cy = section(g, cx, cy, cw, "顯示（僅此裝置，立即生效）");
        cy = pills(g, cx, cy, cw, "視窗大小", "win",
                toIds(ClientDisplay.WINDOW_SCALES), ClientDisplay.WINDOW_LABELS,
                winId(ClientDisplay.get().windowScale), mx, my);
        cy = pills(g, cx, cy, cw, "字級", "fontSize",
                toIds(ClientDisplay.FONT_SIZES), ClientDisplay.FONT_SIZE_LABELS,
                String.valueOf(ClientDisplay.get().fontSize), mx, my);
        cy = pills(g, cx, cy, cw, "字型", "family",
                ClientDisplay.FAMILIES, ClientDisplay.FAMILY_LABELS,
                ClientDisplay.family(), mx, my);
        cy += 8;

        if (!canEdit && loaded) {
            cy = drawWrapped(g, "伺服器 AI 設定僅管理者（OP 等級 2 以上，單人世界開檔玩家視為管理者）可查看與修改。",
                    cx, cy, cw, UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_MUTED);
            cy += 8;
        }

        if (canEdit) {
        cy = section(g, cx, cy, cw, "後端");
        cy = dropdown(g, cx, cy, cw, "backend", "AI 後端", backendLabel(backend), mx, my);
        cy = comboRow(g, cx, cy, cw, "model", "modelMenu", "模型（空白＝CLI 預設；可手動輸入）",
                model.isBlank() ? "（CLI 預設）" : model, mx, my);
        String st = modelsPending ? "正在讀取模型清單…" : (modelsStatus == null || modelsStatus.isBlank()
                ? "切換後端或 CLI 後會自動讀取模型與思考力。" : modelsStatus);
        List<String> stLines = wrapHint(st, cw);
        int hintLh = lh(UiTheme.META);
        for (String line : stLines) {
            UiFonts.draw(g, line, cx, cy, UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_MUTED);
            cy += hintLh + 2;
        }
        int btnH = Math.max(26, lh(UiTheme.BODY) + 10);
        int btnW = Math.max(110, UiFonts.width(modelsPending ? "讀取中…" : "重新整理", UiFonts.Style.REGULAR, UiTheme.BODY) + 24);
        button(g, cx, cy, btnW, btnH, "modelsRefresh", modelsPending ? "讀取中…" : "重新整理", mx, my, canEdit && !modelsPending);
        cy += btnH + 8;
        String effortShown = reasoningEffort.isBlank() ? "（CLI 預設）" : reasoningEffort;
        cy = comboRow(g, cx, cy, cw, "reasoningEffort", "effortMenu", "思考力 / 推理程度",
                effortShown, mx, my);
        cy += 10;
        cy = section(g, cx, cy, cw, "CLI 位置");
        cy = pills(g, cx, cy, cw, "執行位置", "wsl", WSL_MODES, WSL_LABELS, useWsl, mx, my);
        cy = fieldRow(g, cx, cy, cw, "cliPath", "CLI 路徑（例如 grok、wsl:grok 或完整路徑）", cliPath, false);
        cy = fieldRow(g, cx, cy, cw, "wslDistro", "WSL 發行版（空白＝預設）", wslDistro, false);
        cy = fieldRow(g, cx, cy, cw, "extraPath", "額外 PATH", extraPath, false);
        if (!resolvedCli.isBlank()) {
            cy = drawWrapped(g, "目前解析到：" + resolvedCli, cx, cy, cw,
                    UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_MUTED);
        }
        cy += rowGap();
        cy = section(g, cx, cy, cw, "用量限制");
        int col = (cw - 12) / 2;
        int rowY = cy;
        int leftBottom = numCell(g, cx, rowY, col, "cooldownSeconds", "冷卻（秒）", cooldownSeconds);
        int rightBottom = numCell(g, cx + col + 12, rowY, col, "dailyCap", "每日次數上限", dailyCap);
        cy = Math.max(leftBottom, rightBottom);
        rowY = cy;
        leftBottom = numCell(g, cx, rowY, col, "timeoutSeconds", "逾時（秒）", timeoutSeconds);
        rightBottom = numCell(g, cx + col + 12, rowY, col, "imagesPerDay", "每日圖片上限", imagesPerDay);
        cy = Math.max(leftBottom, rightBottom);
        rowY = cy;
        leftBottom = numCell(g, cx, rowY, col, "maxImagesPerAsk", "每次最多圖片", maxImagesPerAsk);
        rightBottom = numCell(g, cx + col + 12, rowY, col, "maxImageDimension", "圖片最長邊（2.6.3 起停用）", maxImageDimension);
        cy = Math.max(leftBottom, rightBottom);
        cy = fieldRow(g, cx, cy, cw, "maxImageBytes", "單張圖片上限（超過才壓縮）", maxImageBytes, true);
        cy += 8;
        cy = section(g, cx, cy, cw, "上下文與壓縮");
        rowY = cy;
        leftBottom = numCell(g, cx, rowY, col, "modelContextWindow", "上下文視窗（token）", modelContextWindow);
        rightBottom = numCell(g, cx + col + 12, rowY, col, "compactThresholdPercent", "壓縮門檻（%）", compactThresholdPercent);
        cy = Math.max(leftBottom, rightBottom);
        rowY = cy;
        leftBottom = numCell(g, cx, rowY, col, "compactRemainderPercent", "壓縮後保留（%）", compactRemainderPercent);
        rightBottom = numCell(g, cx + col + 12, rowY, col, "compactMaxTokens", "壓縮門檻（token，0=用%）", compactMaxTokens);
        cy = Math.max(leftBottom, rightBottom);
        cy += 8;
        if (!local) {
        cy = section(g, cx, cy, cw, "白名單");
        cy = checkbox(g, cx, cy, cw, "whitelistEnabled", "啟用白名單（關閉後所有人可用）", whitelistEnabled, mx, my);
        int addBtnW = Math.max(fieldBoxH() + 8, UiFonts.width("加入", UiFonts.Style.REGULAR, UiTheme.BODY) + 24);
        int addBoxH = fieldBoxH();
        int addFieldW = Math.max(40, cw - addBtnW - 8);
        cy = fieldRow(g, cx, cy, addFieldW, "addName", "加入玩家（名稱）", addName, false);
        int addY = cy - rowGap() - addBoxH;
        button(g, cx + addFieldW + 8, addY, addBtnW, addBoxH, "add", "加入", mx, my, canEdit && !addName.isBlank());
        if (!online.isEmpty()) {
            cy = drawWrapped(g, "線上玩家（點一下填入）", cx, cy, cw,
                    UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_MUTED);
            int chipH = Math.max(lh(UiTheme.META) + 10, 22);
            int ox = cx;
            rowY = cy;
            int used = 0;
            for (String name : online) {
                int tw = UiFonts.width(name, UiFonts.Style.REGULAR, UiTheme.META) + 16;
                if (used > 0 && ox + tw > cx + cw) { ox = cx; rowY += chipH + 6; used = 0; }
                boolean hot = inVis(ox, rowY, tw, chipH);
                UiDraw.rounded(g, ox, rowY, tw, chipH, Math.max(8, chipH / 2),
                        hot ? UiTheme.CHIP_BG : 0xFF1A1A22);
                int ty = rowY + Math.max(2, (chipH - lh(UiTheme.META)) / 2);
                UiFonts.draw(g, name, ox + 8, ty, UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT);
                hits.add(new Hit("online:" + name, ox, rowY, tw, chipH));
                ox += tw + 8;
                used++;
            }
            cy = rowY + chipH + rowGap();
        }
        if (whitelist.isEmpty()) {
            cy = drawWrapped(g, "名單是空的。", cx, cy, cw,
                    UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_MUTED);
        } else {
            int remW = Math.max(fieldBoxH() + 8, UiFonts.width("移除", UiFonts.Style.REGULAR, UiTheme.BODY) + 20);
            int remH = Math.max(24, lh(UiTheme.BODY) + 8);
            int rowH = Math.max(lh(UiTheme.BODY) + 16, remH + 8);
            for (WlRow row : whitelist) {
                String label = row.name.isBlank() ? row.uuid : row.name;
                String sub = row.uuid;
                UiDraw.rounded(g, cx, cy, cw, rowH, 8, UiTheme.CHIP_BG);
                int ty = cy + Math.max(4, (rowH - lh(UiTheme.BODY)) / 2);
                UiFonts.draw(g, label, cx + 10, ty, UiFonts.Style.REGULAR, UiTheme.BODY, UiTheme.TEXT);
                if (!sub.isBlank() && !sub.equals(label)) {
                    int lw = UiFonts.width(label, UiFonts.Style.REGULAR, UiTheme.BODY) + 16;
                    UiFonts.draw(g, shortUuid(sub), cx + lw, ty, UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_MUTED);
                }
                button(g, cx + cw - remW - 6, cy + Math.max(4, (rowH - remH) / 2), remW, remH,
                        "remove:" + (row.name.isBlank() ? row.uuid : row.name),
                        "移除", mx, my, canEdit);
                cy += rowH + 6;
            }
        }
        cy += rowGap();
        } // !local whitelist
        } // canEdit server fields
        if (canEdit && (testing || testOk != null)) {
            cy = section(g, cx, cy, cw, "連線測試");
            String line = testing ? "正在測試 CLI 版本與登入狀態，請稍候…"
                    : (Boolean.TRUE.equals(testOk) ? "測試成功" : "測試未通過");
            int color = testing ? UiTheme.TEXT_DIM : (Boolean.TRUE.equals(testOk) ? UiTheme.BAR_FILL : UiTheme.DANGER);
            cy = drawWrapped(g, line, cx, cy, cw, UiFonts.Style.BOLD, UiTheme.BODY, color);
            if (!testVersion.isBlank()) {
                cy = drawWrapped(g, "版本：" + testVersion, cx, cy, cw,
                        UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_DIM);
            }
            if (!testLogin.isBlank()) {
                cy = drawWrapped(g, "登入：" + testLogin, cx, cy, cw,
                        UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_DIM);
            }
            if (!testDetail.isBlank()) {
                cy = drawWrapped(g, testDetail, cx, cy, cw,
                        UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_DIM);
            }
            cy += rowGap();
        }

        // Bottom padding equals the sticky footer height (plus a small gap for
        // the bar's 4 px bleed) so the last row can be scrolled fully into view.
        cy += footerBarH() + 8;
        contentH = Math.max(1, (cy + scrollY) - y);
        g.disableScissor();

        int barY = y + h - barH;
        int btnH = footerBtnH();
        int btnY = barY + Math.max(6, (barH - btnH) / 2);
        int saveW = Math.max(120, UiFonts.width("儲存並套用*", UiFonts.Style.REGULAR, UiTheme.BODY) + 24);
        int reloadW = Math.max(92, UiFonts.width("重新載入", UiFonts.Style.REGULAR, UiTheme.BODY) + 24);
        int testW = Math.max(92, UiFonts.width("測試連線", UiFonts.Style.REGULAR, UiTheme.BODY) + 24);
        int gap = 8;
        // Fully opaque so form text cannot peek through the bar (BG is 0xF0…).
        g.fill(x - 4, barY - 4, x + w + 4, y + h + 4, 0xFF121218);
        g.fill(x - 4, barY - 5, x + w + 4, barY - 4, UiTheme.BORDER_SOFT);
        int bx = x;
        button(g, bx, btnY, saveW, btnH, "save", dirty ? "儲存並套用*" : "儲存並套用", mx, my, canEdit);
        bx += saveW + gap;
        button(g, bx, btnY, reloadW, btnH, "reload", "重新載入", mx, my, true);
        bx += reloadW + gap;
        button(g, bx, btnY, testW, btnH, "test", testing ? "測試中…" : "測試連線", mx, my, canEdit && !testing);
        bx += testW + gap;
        if (dirty) {
            int ty = btnY + Math.max(4, (btnH - lh(UiTheme.META)) / 2);
            UiFonts.draw(g, "尚未儲存", bx, ty, UiFonts.Style.REGULAR, UiTheme.META, UiTheme.ACCENT);
        }

        if (backendOpen) redrawBackendMenu(g, mx, my);
        if (modelOpen) redrawStringMenu(g, mx, my, "modelMenu", "modelPick:", modelMenuItems(), model);
        if (effortOpen) redrawStringMenu(g, mx, my, "effortMenu", "effortPick:", effortMenuItems(), reasoningEffort);
    }

    private void redrawBackendMenu(GuiGraphics g, int mx, int my) {
        for (Hit h : new ArrayList<>(hits)) {
            if (!h.id.equals("backend")) continue;
            int menuY = h.y + h.h + 4;
            int itemH = menuItemH();
            int menuH = BACKENDS.length * itemH + 8;
            UiDraw.rounded(g, h.x, menuY, h.w, menuH, 10, 0xF01A1A22);
            int iy = menuY + 4;
            // drop previous pick hits then re-add at overlay coords
            hits.removeIf(x -> x.id.startsWith("backendPick:"));
            for (int i = 0; i < BACKENDS.length; i++) {
                boolean on = BACKENDS[i].equals(backend);
                boolean hot = mx >= h.x && mx < h.x + h.w && my >= iy && my < iy + itemH;
                if (on || hot) UiDraw.rounded(g, h.x + 4, iy, h.w - 8, itemH - 2, 8, on ? 0xFF2C3348 : UiTheme.CHIP_BG);
                int ty = iy + Math.max(2, (itemH - lh(UiTheme.BODY)) / 2);
                UiFonts.draw(g, BACKEND_LABELS[i], h.x + 12, ty, UiFonts.Style.REGULAR, UiTheme.BODY,
                        on ? UiTheme.ACCENT : UiTheme.TEXT);
                hits.add(new Hit("backendPick:" + BACKENDS[i], h.x, iy, h.w, itemH));
                iy += itemH;
            }
        }
    }


    private static int lh(int themePx) {
        return UiFonts.lineHeight(UiFonts.Style.REGULAR, themePx);
    }

    private static int rowGap() {
        return Math.max(8, lh(UiTheme.BODY) / 3);
    }

    /** Draw a (possibly wrapped) field label and return the y under it. */
    private int drawLabel(GuiGraphics g, String text, int x, int y, int maxW) {
        return drawWrapped(g, text, x, y, Math.max(8, maxW),
                UiFonts.Style.REGULAR, UiTheme.META, UiTheme.TEXT_DIM);
    }

    private static int headingH() {
        return UiFonts.lineHeight(UiFonts.Style.BOLD, UiTheme.HEADING2);
    }

    static int footerBtnH() {
        return Math.max(32, lh(UiTheme.BODY) + 16);
    }

    private static int menuItemH() {
        return Math.max(26, lh(UiTheme.BODY) + 10);
    }

    static int footerBarH() {
        return Math.max(52, footerBtnH() + 28);
    }

    private int fieldBoxH() {
        return Math.max(30, lh(UiTheme.BODY) + 12);
    }

    private int section(GuiGraphics g, int x, int y, int w, String title) {
        int hh = headingH();
        UiFonts.draw(g, title, x, y, UiFonts.Style.BOLD, UiTheme.HEADING2, UiTheme.ACCENT);
        int lineY = y + hh + 2;
        g.fill(x, lineY, x + w, lineY + 1, UiTheme.BORDER_SOFT);
        return lineY + 10;
    }

    private int comboRow(GuiGraphics g, int x, int y, int w, String fieldId, String menuId, String label,
                         String shown, int mx, int my) {
        y = drawLabel(g, label, x, y, w);
        int boxH = fieldBoxH();
        int menuW = Math.max(36, lh(UiTheme.BODY) + 16);
        int fieldW = w - menuW - 6;
        boolean focus = fieldId.equals(focused);
        UiDraw.rounded(g, x, y, fieldW, boxH, 10, UiTheme.INPUT_BG);
        UiDraw.roundedStroke(g, x, y, fieldW, boxH, 10, focus ? UiTheme.INPUT_BORDER_F : UiTheme.INPUT_BORDER, 1.2f);
        String val = field(fieldId);
        String paint = val == null || val.isBlank() ? shown : val;
        int textY = y + Math.max(4, (boxH - lh(UiTheme.BODY)) / 2);
        UiFonts.draw(g, paint, x + 10, textY, UiFonts.Style.REGULAR, UiTheme.BODY, UiTheme.TEXT);
        if (focus && canEdit) {
            int cx = x + 10 + UiFonts.width((val == null ? "" : val).substring(0, Math.min(caret, val == null ? 0 : val.length())), UiFonts.Style.REGULAR, UiTheme.BODY);
            g.fill(cx, y + 6, cx + 1, y + boxH - 6, UiTheme.ACCENT);
        }
        hits.add(new Hit(fieldId, x, y, fieldW, boxH));
        boolean hot = mx >= x + fieldW + 6 && mx < x + w && my >= y && my < y + boxH;
        UiDraw.rounded(g, x + fieldW + 6, y, menuW, boxH, 10, hot ? UiTheme.CHIP_BG : UiTheme.INPUT_BG);
        UiDraw.roundedStroke(g, x + fieldW + 6, y, menuW, boxH, 10, UiTheme.INPUT_BORDER, 1.2f);
        UiFonts.draw(g, "▾", x + fieldW + 14, textY, UiFonts.Style.REGULAR, UiTheme.BODY, UiTheme.TEXT_DIM);
        hits.add(new Hit(menuId, x + fieldW + 6, y, menuW, boxH));
        return y + boxH + rowGap();
    }

    private void redrawStringMenu(GuiGraphics g, int mx, int my, String anchorId, String prefix, List<String> items, String current) {
        if (items == null || items.isEmpty()) return;
        for (Hit h : new ArrayList<>(hits)) {
            if (!h.id.equals(anchorId) && !h.id.equals(anchorId.replace("Menu", ""))) continue;
            // Prefer the chevron hit (menu id)
        }
        Hit anchor = null;
        for (Hit h : hits) if (h.id.equals(anchorId)) { anchor = h; break; }
        if (anchor == null) {
            for (Hit h : hits) if (h.id.equals(anchorId.replace("Menu", ""))) { anchor = h; break; }
        }
        if (anchor == null) return;
        int cap = Math.min(items.size(), 8);
        int itemH = menuItemH();
        int menuH = cap * itemH + 8;
        // Width fits the longest label, then clamp to the settings pane / screen.
        int menuW = Math.max(anchor.w, 220);
        for (int i = 0; i < items.size(); i++) {
            String raw = items.get(i);
            String label = raw;
            int sep = raw.indexOf('\t');
            if (sep >= 0) label = raw.substring(sep + 1);
            menuW = Math.max(menuW, UiFonts.width(label, UiFonts.Style.REGULAR, UiTheme.BODY) + 28);
        }
        int maxW = Math.max(120, Math.min(bw - 8, UiPx.fbW() - 24));
        if (menuW > maxW) menuW = maxW;
        int menuX = anchor.x + anchor.w - menuW;
        if (menuX < bx) menuX = bx;
        if (menuX + menuW > bx + bw) menuX = Math.max(bx, bx + bw - menuW);
        int barTop = by + bh - footerBarH();
        int menuY = anchor.y + anchor.h + 4;
        if (menuY + menuH > barTop) {
            // Open upward so the list does not cover the save bar.
            menuY = anchor.y - 4 - menuH;
        }
        if (menuY < by) menuY = Math.max(by, barTop - menuH);
        if (menuY + menuH > barTop) menuY = Math.max(by, barTop - menuH);
        UiDraw.rounded(g, menuX, menuY, menuW, menuH, 10, 0xFF1A1A22);
        hits.removeIf(x -> x.id.startsWith(prefix));
        int iy = menuY + 4;
        for (int i = 0; i < cap; i++) {
            String raw = items.get(i);
            String id = raw;
            String label = raw;
            int sep = raw.indexOf('\t');
            if (sep >= 0) { id = raw.substring(0, sep); label = raw.substring(sep + 1); }
            boolean on = id.equals(current) || (id.isEmpty() && (current == null || current.isBlank()));
            boolean hot = mx >= menuX && mx < menuX + menuW && my >= iy && my < iy + itemH;
            if (on || hot) UiDraw.rounded(g, menuX + 4, iy, menuW - 8, itemH - 2, 8, on ? 0xFF2C3348 : UiTheme.CHIP_BG);
            int ty = iy + Math.max(2, (itemH - lh(UiTheme.BODY)) / 2);
            UiFonts.draw(g, label, menuX + 12, ty, UiFonts.Style.REGULAR, UiTheme.BODY,
                    on ? UiTheme.ACCENT : UiTheme.TEXT);
            hits.add(new Hit(prefix + id, menuX, iy, menuW, itemH));
            iy += itemH;
        }
    }

    private List<String> modelMenuItems() {
        List<String> out = new ArrayList<>();
        out.add("\t（CLI 預設）");
        for (ModelOpt m : modelOptions) {
            out.add(m.id + "\t" + (m.label == null || m.label.isBlank() ? m.id : m.label));
        }
        return out;
    }

    private List<String> effortMenuItems() {
        List<String> ids = currentEfforts();
        List<String> out = new ArrayList<>();
        out.add("\t（CLI 預設）");
        for (String e : ids) out.add(e + "\t" + e);
        return out;
    }

    private List<String> currentEfforts() {
        for (ModelOpt m : modelOptions) {
            if (m.id.equals(model) && !m.efforts.isEmpty()) return m.efforts;
        }
        return effortOptions;
    }

    private void applyEffortsForModel() {
        // Copy first: when the model field is blank, currentEfforts() returns
        // effortOptions itself, so clear() would wipe the list we are about to add.
        List<String> ids = new ArrayList<>(currentEfforts());
        effortOptions.clear();
        effortOptions.addAll(ids);
        if (!reasoningEffort.isBlank() && !ids.isEmpty() && !ids.contains(reasoningEffort)) {
            // keep the typed value; user may still save it
        }
    }

    public String modelsQueryJson() {
        JsonObject o = new JsonObject();
        o.addProperty("backend", backend);
        o.addProperty("cliPath", cliPath == null ? "" : cliPath.trim());
        o.addProperty("useWsl", useWsl);
        o.addProperty("wslDistro", wslDistro == null ? "" : wslDistro.trim());
        o.addProperty("extraPath", extraPath == null ? "" : extraPath.trim());
        return GSON.toJson(o);
    }

    public boolean consumeModelsRequest() {
        if (!modelsRequestDue || modelsPending) return false;
        modelsRequestDue = false;
        modelsPending = true;
        return true;
    }

    public void applyModels(String json) {
        modelsPending = false;
        modelsRequestDue = false;
        modelOptions.clear();
        effortOptions.clear();
        modelsFetched = false;
        modelsKind = "";
        modelsStatus = "";
        if (json == null || json.isBlank()) {
            modelsStatus = "沒有收到模型清單。";
            return;
        }
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            modelsFetched = bool(o, "fetched", false) || bool(o, "ok", false);
            modelsKind = str(o, "kind", "");
            modelsStatus = str(o, "status", "");
            if (o.has("models") && o.get("models").isJsonArray()) {
                for (var el : o.getAsJsonArray("models")) {
                    if (!el.isJsonObject()) continue;
                    JsonObject m = el.getAsJsonObject();
                    ModelOpt opt = new ModelOpt();
                    opt.id = str(m, "id", "");
                    opt.label = str(m, "label", opt.id);
                    opt.defaultEffort = str(m, "defaultEffort", "");
                    opt.hint = bool(m, "hint", false);
                    if (m.has("efforts") && m.get("efforts").isJsonArray()) {
                        for (var e : m.getAsJsonArray("efforts")) {
                            try { opt.efforts.add(e.getAsString()); } catch (Exception ignored) {}
                        }
                    }
                    if (!opt.id.isBlank()) modelOptions.add(opt);
                }
            }
            if (o.has("efforts") && o.get("efforts").isJsonArray()) {
                for (var e : o.getAsJsonArray("efforts")) {
                    try {
                        String v = e.getAsString();
                        if (!v.isBlank()) effortOptions.add(v);
                    } catch (Exception ignored) {}
                }
            }
            applyEffortsForModel();
        } catch (Exception e) {
            modelsStatus = "無法解析模型清單。";
        }
    }

    private static List<String> wrapHint(String text, int maxW) {
        return UiFonts.wrapLines(text, UiFonts.Style.REGULAR, UiTheme.META, maxW);
    }

    private int fieldRow(GuiGraphics g, int x, int y, int w, String id, String label, String value, boolean numeric) {
        y = drawLabel(g, label, x, y, w);
        boolean focus = id.equals(focused);
        int boxH = fieldBoxH();
        UiDraw.rounded(g, x, y, w, boxH, 10, UiTheme.INPUT_BG);
        UiDraw.roundedStroke(g, x, y, w, boxH, 10, focus ? UiTheme.INPUT_BORDER_F : UiTheme.INPUT_BORDER, 1.2f);
        String shown = value == null ? "" : value;
        int textY = y + Math.max(4, (boxH - lh(UiTheme.BODY)) / 2);
        UiFonts.draw(g, shown, x + 10, textY, UiFonts.Style.REGULAR, UiTheme.BODY, UiTheme.TEXT);
        if (focus && canEdit) {
            int cx = x + 10 + UiFonts.width(shown.substring(0, Math.min(caret, shown.length())), UiFonts.Style.REGULAR, UiTheme.BODY);
            g.fill(cx, y + 6, cx + 1, y + boxH - 6, UiTheme.ACCENT);
        }
        hits.add(new Hit(id, x, y, w, boxH));
        return y + boxH + rowGap();
    }

    private int numCell(GuiGraphics g, int x, int y, int w, String id, String label, String value) {
        return fieldRow(g, x, y, w, id, label, value, true);
    }

    private int dropdown(GuiGraphics g, int x, int y, int w, String id, String label, String shown, int mx, int my) {
        y = drawLabel(g, label, x, y, w);
        int boxH = fieldBoxH();
        boolean hot = mx >= x && mx < x + w && my >= y && my < y + boxH;
        UiDraw.rounded(g, x, y, w, boxH, 10, hot ? UiTheme.CHIP_BG : UiTheme.INPUT_BG);
        UiDraw.roundedStroke(g, x, y, w, boxH, 10, UiTheme.INPUT_BORDER, 1.2f);
        int textY = y + Math.max(4, (boxH - lh(UiTheme.BODY)) / 2);
        UiFonts.draw(g, shown, x + 10, textY, UiFonts.Style.REGULAR, UiTheme.BODY, UiTheme.TEXT);
        UiFonts.draw(g, "▾", x + w - 22, textY, UiFonts.Style.REGULAR, UiTheme.BODY, UiTheme.TEXT_DIM);
        hits.add(new Hit(id, x, y, w, boxH));
        return y + boxH + rowGap();
    }

    private int pills(GuiGraphics g, int x, int y, int w, String label, String prefix, String[] ids, String[] labels,
                      String current, int mx, int my) {
        y = drawLabel(g, label, x, y, w);
        int pillH = Math.max(28, lh(UiTheme.BODY) + 10);
        int px = x;
        int rowY = y;
        for (int i = 0; i < ids.length; i++) {
            int tw = UiFonts.width(labels[i], UiFonts.Style.REGULAR, UiTheme.BODY) + 24;
            if (i > 0 && px + tw > x + w) { px = x; rowY += pillH + 6; }
            boolean on = ids[i].equals(current);
            boolean hot = mx >= px && mx < px + tw && my >= rowY && my < rowY + pillH;
            int bg = on ? 0xFF2C3348 : (hot ? UiTheme.CHIP_BG : UiTheme.INPUT_BG);
            UiDraw.rounded(g, px, rowY, tw, pillH, Math.max(10, pillH / 2), bg);
            if (on) UiDraw.roundedStroke(g, px, rowY, tw, pillH, Math.max(10, pillH / 2), UiTheme.ACCENT_DIM, 1.2f);
            int ty = rowY + Math.max(3, (pillH - lh(UiTheme.BODY)) / 2);
            UiFonts.draw(g, labels[i], px + 12, ty, UiFonts.Style.REGULAR, UiTheme.BODY,
                    on ? UiTheme.ACCENT : UiTheme.TEXT);
            hits.add(new Hit(prefix + ":" + ids[i], px, rowY, tw, pillH));
            px += tw + 8;
        }
        return rowY + pillH + rowGap();
    }

    private int checkbox(GuiGraphics g, int x, int y, int w, String id, String label, boolean on, int mx, int my) {
        // Theme size, not a pre-scaled pixel count — UiFonts.draw applies ClientDisplay.px().
        int markTheme = UiTheme.BODY;
        int mw = UiFonts.width("✓", UiFonts.Style.BOLD, markTheme);
        int mh = UiFonts.lineHeight(UiFonts.Style.BOLD, markTheme);
        int box = Math.max(18, Math.max(mw, mh) + 8);
        int labelW = Math.max(8, w - box - 10);
        java.util.List<String> lines = UiFonts.wrapLines(label, UiFonts.Style.REGULAR, UiTheme.BODY, labelW);
        if (lines.isEmpty()) lines = java.util.List.of(label == null ? "" : label);
        int lineH = lh(UiTheme.BODY);
        int textH = lines.size() * lineH + Math.max(0, lines.size() - 1) * 2;
        int rowH = Math.max(box, textH) + 4;
        boolean hot = mx >= x && mx < x + w && my >= y && my < y + rowH;
        int boxY = y + Math.max(0, (rowH - box) / 2);
        UiDraw.rounded(g, x, boxY, box, box, 4, on ? 0xFF2C3348 : UiTheme.INPUT_BG);
        UiDraw.roundedStroke(g, x, boxY, box, box, 4, on ? UiTheme.ACCENT_DIM : UiTheme.INPUT_BORDER, 1.2f);
        if (on) {
            UiFonts.draw(g, "✓", x + Math.max(0, (box - mw) / 2), boxY + Math.max(0, (box - mh) / 2),
                    UiFonts.Style.BOLD, markTheme, UiTheme.ACCENT);
        }
        int ty = y + Math.max(0, (rowH - textH) / 2);
        for (String line : lines) {
            UiFonts.draw(g, line, x + box + 8, ty, UiFonts.Style.REGULAR, UiTheme.BODY,
                    hot ? UiTheme.TEXT : UiTheme.TEXT_DIM);
            ty += lineH + 2;
        }
        hits.add(new Hit(id, x, y, w, rowH));
        return y + rowH + rowGap();
    }

    private void button(GuiGraphics g, int x, int y, int w, int h, String id, String label, int mx, int my, boolean enabled) {
        boolean hot = enabled && mx >= x && mx < x + w && my >= y && my < y + h;
        int bg = !enabled ? 0xFF1A1A22 : (hot ? 0xFF3A3A28 : ("save".equals(id) ? 0xFF2C3348 : UiTheme.CHIP_BG));
        int fg = !enabled ? UiTheme.TEXT_MUTED : ("save".equals(id) ? UiTheme.ACCENT : UiTheme.TEXT);
        UiDraw.rounded(g, x, y, w, h, 10, bg);
        int tw = UiFonts.width(label, UiFonts.Style.REGULAR, UiTheme.BODY);
        UiFonts.draw(g, label, x + Math.max(6, (w - tw) / 2), y + (h - UiFonts.lineHeight(UiFonts.Style.REGULAR, UiTheme.BODY)) / 2,
                UiFonts.Style.REGULAR, UiTheme.BODY, fg);
        hits.add(new Hit(id, x, y, w, h));
    }

    private boolean inVis(int x, int y, int w, int h) {
        return y + h >= by && y <= by + bh;
    }

    private String field(String id) {
        return switch (id) {
            case "cliPath" -> cliPath;
            case "wslDistro" -> wslDistro;
            case "extraPath" -> extraPath;
            case "model" -> model;
            case "reasoningEffort" -> reasoningEffort;
            case "cooldownSeconds" -> cooldownSeconds;
            case "dailyCap" -> dailyCap;
            case "imagesPerDay" -> imagesPerDay;
            case "maxImagesPerAsk" -> maxImagesPerAsk;
            case "maxImageBytes" -> maxImageBytes;
            case "maxImageDimension" -> maxImageDimension;
            case "modelContextWindow" -> modelContextWindow;
            case "compactThresholdPercent" -> compactThresholdPercent;
            case "compactRemainderPercent" -> compactRemainderPercent;
            case "compactMaxTokens" -> compactMaxTokens;
            case "timeoutSeconds" -> timeoutSeconds;
            case "addName" -> addName;
            default -> "";
        };
    }

    private void setField(String id, String v) {
        switch (id) {
            case "cliPath" -> cliPath = v;
            case "wslDistro" -> wslDistro = v;
            case "extraPath" -> extraPath = v;
            case "model" -> model = v;
            case "reasoningEffort" -> reasoningEffort = v;
            case "cooldownSeconds" -> cooldownSeconds = v;
            case "dailyCap" -> dailyCap = v;
            case "imagesPerDay" -> imagesPerDay = v;
            case "maxImagesPerAsk" -> maxImagesPerAsk = v;
            case "maxImageBytes" -> maxImageBytes = v;
            case "maxImageDimension" -> maxImageDimension = v;
            case "modelContextWindow" -> modelContextWindow = v;
            case "compactThresholdPercent" -> compactThresholdPercent = v;
            case "compactRemainderPercent" -> compactRemainderPercent = v;
            case "compactMaxTokens" -> compactMaxTokens = v;
            case "timeoutSeconds" -> timeoutSeconds = v;
            case "addName" -> addName = v;
            default -> {}
        }
    }

    private static boolean isNumeric(String id) {
        return id.equals("cooldownSeconds") || id.equals("dailyCap") || id.equals("imagesPerDay")
                || id.equals("maxImagesPerAsk") || id.equals("maxImageBytes") || id.equals("maxImageDimension")
                || id.equals("modelContextWindow") || id.equals("compactThresholdPercent")
                || id.equals("compactRemainderPercent") || id.equals("compactMaxTokens") || id.equals("timeoutSeconds");
    }

    private static String backendLabel(String v) {
        for (int i = 0; i < BACKENDS.length; i++) if (BACKENDS[i].equals(v)) return BACKEND_LABELS[i];
        return v;
    }

    private static String normBackend(String v) {
        String s = v == null ? "auto" : v.trim().toLowerCase(Locale.ROOT);
        for (String b : BACKENDS) if (b.equals(s)) return b;
        return "auto";
    }

    private static String normWsl(String v) {
        String s = v == null ? "auto" : v.trim().toLowerCase(Locale.ROOT);
        if (s.equals("true") || s.equals("1") || s.equals("always")) return "on";
        if (s.equals("false") || s.equals("0") || s.equals("never")) return "off";
        if (s.equals("on") || s.equals("off") || s.equals("auto")) return s;
        return "auto";
    }

    private static String str(JsonObject o, String k, String fb) {
        try {
            if (o.has(k) && o.get(k).isJsonPrimitive()) return o.get(k).getAsString();
        } catch (Exception ignored) {}
        return fb == null ? "" : fb;
    }

    private static String num(JsonObject o, String k, String fb) {
        try {
            if (o.has(k) && o.get(k).isJsonPrimitive()) return String.valueOf(o.get(k).getAsInt());
        } catch (Exception ignored) {}
        return fb;
    }

    private static boolean bool(JsonObject o, String k, boolean fb) {
        try {
            if (o.has(k) && o.get(k).isJsonPrimitive()) return o.get(k).getAsBoolean();
        } catch (Exception ignored) {}
        return fb;
    }

    private static int parseInt(String s, int fb) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return fb; }
    }

    private static String shortUuid(String u) {
        if (u == null || u.length() < 8) return u == null ? "" : u;
        return u.substring(0, 8) + "…";
    }


    private static String[] toIds(float[] v) {
        String[] out = new String[v.length];
        for (int i = 0; i < v.length; i++) out[i] = Float.toString(v[i]);
        return out;
    }

    private static String[] toIds(int[] v) {
        String[] out = new String[v.length];
        for (int i = 0; i < v.length; i++) out[i] = Integer.toString(v[i]);
        return out;
    }

    private static String winId(float v) {
        for (float s : ClientDisplay.WINDOW_SCALES) {
            if (Math.abs(s - v) < 0.01f) return Float.toString(s);
        }
        return "1.0";
    }

    private static List<String> wrap(String text, int width, int size) {
        return UiFonts.wrapLines(text == null ? "" : text, UiFonts.Style.REGULAR, size, width);
    }

}
