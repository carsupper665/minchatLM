package lunchtime.ai.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import net.minecraft.client.gui.GuiGraphics;

/** Status tab of the advisor window. Layout only; it does not own chat or settings. */
final class StatusView {
    private static final DateTimeFormatter TIME_FULL =
            DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Taipei"));

    private StatusView() {}

    /** @return max scroll after the lines are laid out */
    static int render(GuiGraphics g, int bodyX, int bodyY, int bodyW, int bodyH, int scroll, String modePref) {
        UiPx.scissor(g, bodyX, bodyY, bodyW + 10, bodyH);
        int y = bodyY + 8 - scroll;
        y = line(g, bodyX, bodyW, y, "模式：" + AiMode.label() + "（設定：" + modePref + "）", UiFonts.Style.BOLD, UiTheme.ACCENT);
        if (!AiMode.reason().isBlank()) y = line(g, bodyX, bodyW, y, AiMode.reason(), UiFonts.Style.REGULAR, UiTheme.TEXT_DIM);
        JsonObject o;
        try {
            o = JsonParser.parseString(ClientState.statusJson).getAsJsonObject();
            if (!o.has("tokensUsed")) throw new IllegalStateException("no status yet");
        } catch (Exception e) {
            line(g, bodyX, bodyW, y, AiMode.isLocal() ? "本地 AI 啟動中…" : "尚未收到伺服器狀態（開著視窗時會自動刷新）。",
                    UiFonts.Style.REGULAR, UiTheme.TEXT_DIM);
            g.disableScissor();
            return 0;
        }
        String kb = s(o, "knowledge");
        if (!kb.isBlank()) y = line(g, bodyX, bodyW, y, "知識庫：" + kb, UiFonts.Style.REGULAR, UiTheme.TEXT_DIM);
        String st = s(o, "structures");
        if (!st.isBlank()) y = line(g, bodyX, bodyW, y, "結構搜尋：" + st, UiFonts.Style.REGULAR, UiTheme.TEXT_DIM);
        String backend = s(o, "backendLabel");
        if (backend.isBlank()) backend = s(o, "backend");
        if (!backend.isBlank()) {
            String extra = "";
            if (o.has("wslVia") && o.get("wslVia").getAsBoolean()) extra = "（經 WSL）";
            else if (o.has("wslJvm") && o.get("wslJvm").getAsBoolean()) extra = "（WSL 內的伺服器）";
            y = line(g, bodyX, bodyW, y, "後端：" + backend + extra, UiFonts.Style.BOLD, UiTheme.ACCENT);
        }
        int used = i(o, "tokensUsed");
        int window = Math.max(1, i(o, "window"));
        int pct = i(o, "usedPercent");
        int thresh = i(o, "compactThresholdTokens");
        int until = i(o, "tokensUntilCompact");
        y = line(g, bodyX, bodyW, y, "權杖用量（我們自己追蹤）", UiFonts.Style.BOLD, UiTheme.ACCENT);
        y = bar(g, bodyX, bodyW, y, used, window, thresh);
        y = line(g, bodyX, bodyW, y, used + " / " + window + "（" + pct + "%，視窗 " + (window / 1000) + "k）",
                UiFonts.Style.REGULAR, UiTheme.TEXT);
        y = line(g, bodyX, bodyW, y, "Compact 門檻：" + i(o, "compactThresholdPercent") + "%  = " + thresh
                + "　距門檻還有 " + until, UiFonts.Style.REGULAR, UiTheme.TEXT_DIM);
        String compact = "已 compact：" + i(o, "compactCount") + " 次" + compactTime(o);
        y = line(g, bodyX, bodyW, y, compact, UiFonts.Style.REGULAR, UiTheme.TEXT);
        String sid = s(o, "sessionIdShort");
        y = line(g, bodyX, bodyW, y, "Session：" + (sid.isBlank() ? "（尚未建立）" : sid), UiFonts.Style.REGULAR, UiTheme.TEXT);
        int cap = i(o, "dailyCap");
        int asks = i(o, "asksToday");
        y = line(g, bodyX, bodyW, y, "今日提問：" + asks + (cap > 0 ? " / " + cap + "（剩 " + i(o, "asksRemaining") + "）" : "（無上限）"),
                UiFonts.Style.REGULAR, UiTheme.TEXT);
        int cool = i(o, "cooldownRemainingSec");
        y = line(g, bodyX, bodyW, y, "冷卻剩餘：" + (cool > 0 ? cool + " 秒" : "無") + "　（設定 " + i(o, "cooldownSeconds") + " 秒）",
                UiFonts.Style.REGULAR, UiTheme.TEXT);
        int imgCap = i(o, "imageDailyCap");
        int imgs = i(o, "imagesToday");
        y = line(g, bodyX, bodyW, y, "今日圖片：" + imgs + (imgCap > 0 ? " / " + imgCap + "（剩 " + i(o, "imagesRemaining") + "）" : "（無上限）")
                + "　單張上限 " + (i(o, "maxImageBytes") / 1024) + " KB", UiFonts.Style.REGULAR, UiTheme.TEXT);
        y = line(g, bodyX, bodyW, y, "佇列：" + i(o, "queue")
                + (o.has("fallback") && o.get("fallback").getAsBoolean() ? "　最近一次走本地知識庫" : ""),
                UiFonts.Style.REGULAR, UiTheme.TEXT_DIM);
        String note = s(o, "lastCompactNote");
        if (!note.isBlank()) {
            y = line(g, bodyX, bodyW, y, "最近 compact：" + note, UiFonts.Style.REGULAR, UiTheme.TEXT_DIM);
        }
        int maxScroll = Math.max(0, (y + scroll) - (bodyY + bodyH) + 12);
        g.disableScissor();
        return maxScroll;
    }

    private static int line(GuiGraphics g, int bodyX, int bodyW, int y, String text, UiFonts.Style st, int color) {
        int lh = UiFonts.lineHeight(st, UiTheme.BODY);
        for (String row : UiFonts.wrapLines(text, st, UiTheme.BODY, Math.max(8, bodyW))) {
            UiFonts.draw(g, row, bodyX, y, st, UiTheme.BODY, color);
            y += lh + 4;
        }
        return y;
    }

    private static int bar(GuiGraphics g, int bodyX, int bodyW, int y, int used, int window, int thresh) {
        int bw = bodyW;
        int bh = 12;
        UiDraw.rounded(g, bodyX, y, bw, bh, 6, UiTheme.BAR_TRACK);
        int fill = (int) Math.round(bw * Math.min(1.0, used / (double) window));
        if (fill > 0) UiDraw.rounded(g, bodyX, y, Math.max(6, fill), bh, 6, UiTheme.BAR_FILL);
        if (thresh > 0 && window > 0) {
            int tx = bodyX + (int) Math.round(bw * (thresh / (double) window));
            g.fill(tx, y - 2, tx + 2, y + bh + 2, UiTheme.ACCENT);
        }
        return y + 22;
    }

    private static String compactTime(JsonObject o) {
        long ms = o.has("lastCompactEpochMs") ? o.get("lastCompactEpochMs").getAsLong() : 0;
        if (ms <= 0) return "";
        return "　上次 " + TIME_FULL.format(Instant.ofEpochMilli(ms)) + "（台北時間）";
    }

    private static int i(JsonObject o, String k) {
        try {
            if (o != null && o.has(k) && o.get(k).isJsonPrimitive()) return o.get(k).getAsInt();
        } catch (Exception ignored) {}
        return 0;
    }

    private static String s(JsonObject o, String k) {
        try {
            if (o != null && o.has(k) && o.get(k).isJsonPrimitive()) return o.get(k).getAsString();
        } catch (Exception ignored) {}
        return "";
    }
}
