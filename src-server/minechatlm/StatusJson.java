package minechatlm;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import net.minecraft.server.level.ServerPlayer;

public final class StatusJson {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private StatusJson() {}

    public static String of(ServerPlayer player) {
        return of(ServerPeer.of(player));
    }

    /** Minimal status telling a 2.6.0+ client that this server does not provide AI to it. */
    public static String notProvided(String reason) {
        JsonObject o = new JsonObject();
        o.addProperty("serverAi", false);
        o.addProperty("serverAiReason", reason == null ? "" : reason);
        o.addProperty("serverAiReasonCode", AiConfig.get().serverAiEnabled ? "not_allowed" : "disabled");
        o.addProperty("mode", "server");
        return GSON.toJson(o);
    }

    public static String of(AiPeer player) {
        return of(player, false);
    }

    static String of(AiPeer player, boolean accessChanged) {
        String unavailable = AiDispatch.notProvidedReason(player);
        if (!unavailable.isEmpty()) return notProvided(unavailable);
        AiConfig cfg = AiConfig.get();
        PlayerSession s = SessionStore.get(player.uuid(), player.name());
        s.rollDaily(PlayerSession.today(cfg));
        int window = cfg.modelContextWindow;
        int used = s.tokensUsed;
        int threshold = cfg.compactThresholdTokens();
        int until = Math.max(0, threshold - used);
        int pct = window <= 0 ? 0 : (int) Math.round(used * 100.0 / window);
        long now = System.currentTimeMillis();
        int coolLeft = 0;
        if (cfg.cooldownSeconds > 0 && s.lastAskEpochMs > 0) {
            long remain = cfg.cooldownSeconds * 1000L - (now - s.lastAskEpochMs);
            if (remain > 0) coolLeft = (int) ((remain + 999) / 1000);
        }
        JsonObject o = new JsonObject();
        o.addProperty("tokensUsed", used);
        o.addProperty("window", window);
        o.addProperty("usedPercent", pct);
        o.addProperty("compactThresholdPercent", cfg.compactThresholdPercent);
        o.addProperty("compactThresholdTokens", threshold);
        o.addProperty("tokensUntilCompact", until);
        o.addProperty("compactRemainderPercent", cfg.compactRemainderPercent);
        o.addProperty("compactCount", s.compactCount);
        o.addProperty("lastCompactEpochMs", s.lastCompactEpochMs);
        o.addProperty("lastCompactNote", s.lastCompactNote == null ? "" : s.lastCompactNote);
        o.addProperty("sessionId", s.hasGrokSession() ? s.grokSessionId : "");
        o.addProperty("sessionIdShort", s.hasGrokSession()
                ? (s.grokSessionId.length() >= 8 ? s.grokSessionId.substring(0, 8) : s.grokSessionId)
                : "");
        o.addProperty("turns", s.turns);
        o.addProperty("asksToday", s.asksToday);
        o.addProperty("dailyCap", cfg.dailyCap);
        o.addProperty("asksRemaining", cfg.dailyCap > 0 ? Math.max(0, cfg.dailyCap - s.asksToday) : -1);
        o.addProperty("cooldownSeconds", cfg.cooldownSeconds);
        o.addProperty("cooldownRemainingSec", coolLeft);
        o.addProperty("imagesToday", s.imagesToday);
        o.addProperty("imageDailyCap", cfg.imagesPerDay);
        o.addProperty("imagesRemaining", cfg.imagesPerDay > 0 ? Math.max(0, cfg.imagesPerDay - s.imagesToday) : -1);
        o.addProperty("maxImageBytes", cfg.maxImageBytes);
        o.addProperty("maxImagesPerAsk", cfg.maxImagesPerAsk);
        o.addProperty("fallback", s.lastUsedLocalFallback);
        CliResolver.Resolved cli = CliResolver.cached(cfg); // 2.6.3: never spawns on the main thread
        o.addProperty("cliPending", cli == null && CliResolver.pending(cfg));
        String kind = CliResolver.kindOf(cfg, cli);
        o.addProperty("backend", kind);
        o.addProperty("backendConfig", cfg.backend == null ? "" : cfg.backend);
        o.addProperty("backendLabel", CliResolver.labelOf(kind));
        o.addProperty("wslJvm", WslSupport.isWsl());
        o.addProperty("wslVia", cli != null && cli.viaWsl);
        o.addProperty("cliFound", cli != null && cli.usable());
        o.addProperty("cliPath", cli == null ? "" : cli.toString());
        String toolNote = McpSupport.toolStatus();
        o.addProperty("knowledge", KnowledgeBase.status() + (toolNote.isEmpty() ? "" : "；" + toolNote));
        o.addProperty("kbToolsOk", toolNote.isEmpty());
        o.addProperty("structures", minechatlm.locate.StructureService.statusLine());
        o.addProperty("playerName", s.playerName);
        o.addProperty("canEditSettings", player.canEdit());
        o.addProperty("serverAi", true);
        if (accessChanged) o.addProperty("serverAiReasonCode", "allowed");
        o.addProperty("mode", player.local() ? "local" : "server");
        o.addProperty("modVersion", MineChatLm.VERSION);
        return GSON.toJson(o);
    }
}
