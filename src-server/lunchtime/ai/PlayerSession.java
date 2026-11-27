package lunchtime.ai;

import java.time.LocalDate;
import java.util.UUID;

public class PlayerSession {
    public String playerUuid = "";
    public String playerName = "";
    /** Native Grok CLI session id (UUID). Null/blank means the next ask starts a new CLI session. */
    public String grokSessionId = "";
    /** Our running estimate of tokens consumed by this CLI session (prompt+reply, or parsed usage totals added per turn). */
    public int tokensUsed = 0;
    /** Last usage.total_tokens reported by the CLI for a single invocation, if any. */
    public int lastCliUsage = 0;
    public int turns = 0;
    public int compactCount = 0;
    public long lastAskEpochMs = 0;
    public int asksToday = 0;
    public String asksDay = "";
    public String lastCompactNote = "";
    public long lastCompactEpochMs = 0;
    public boolean lastUsedLocalFallback = false;
    public int imagesToday = 0;

    public UUID uuid() {
        return UUID.fromString(playerUuid);
    }

    public boolean hasGrokSession() {
        return grokSessionId != null && !grokSessionId.isBlank();
    }

    public void resetCliSession() {
        grokSessionId = "";
        tokensUsed = 0;
        lastCliUsage = 0;
        turns = 0;
        compactCount = 0;
        lastCompactNote = "";
        lastCompactEpochMs = 0;
        lastUsedLocalFallback = false;
        // imagesToday / asksToday are daily caps, not reset with the CLI session
    }

    public void rollDaily(String today) {
        if (asksDay == null || !asksDay.equals(today)) {
            asksDay = today;
            asksToday = 0;
            imagesToday = 0;
        }
    }

    public String statusLine(AiConfig cfg) {
        int window = cfg.modelContextWindow;
        int used = tokensUsed;
        int pct = window <= 0 ? 0 : (int) Math.round(used * 100.0 / window);
        String session = hasGrokSession() ? grokSessionId : "（尚未建立 CLI session）";
        return "玩家 " + playerName
                + "\nGrok session： " + session
                + "\n我們追蹤的用量：" + used + " / " + window + " tokens（" + pct + "%）"
                + "；自動 compact 門檻 " + cfg.compactThresholdPercent + "%（" + cfg.compactThresholdTokens() + "）"
                + "\n回合數：" + turns + "  已 compact：" + compactCount
                + (lastCliUsage > 0 ? "  上次 CLI 回報 usage.total_tokens=" + lastCliUsage : "  上次 CLI 未回報 usage（本次用估算）")
                + "\n今日次數：" + asksToday + (cfg.dailyCap > 0 ? " / " + cfg.dailyCap : "（無上限）")
                + (lastCompactNote.isBlank() ? "" : "\n最近 compact：" + lastCompactNote)
                + (lastUsedLocalFallback ? "\n最近一次因 CLI 不可用而改走本地知識庫。" : "");
    }

    public static String today(AiConfig cfg) {
        try {
            return LocalDate.now(java.time.ZoneId.of(cfg.dailyCapZone)).toString();
        } catch (Exception e) {
            return LocalDate.now().toString();
        }
    }
}
