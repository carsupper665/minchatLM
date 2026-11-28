package lunchtime.ai;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import lunchtime.ai.net.AiChannels;
import lunchtime.ai.net.AiS2C;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Live config get/set/test for the in-game 設定 tab. Server-side op check is mandatory. */
public final class ConfigService {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    static ExecutorService worker() { return TEST_WORKER; }

    private static final ExecutorService TEST_WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lunchtime-ai-config-test");
        t.setDaemon(true);
        return t;
    });

    private ConfigService() {}

    public static boolean canEdit(ServerPlayer player) {
        return Whitelist.isManager(player);
    }

    public static String snapshotJson(ServerPlayer player) { return snapshotJson(ServerPeer.of(player)); }
    public static String apply(ServerPlayer player, String json) { return apply(ServerPeer.of(player), json); }
    public static void testAsync(ServerPlayer player) { testAsync(ServerPeer.of(player)); }

    public static String snapshotJson(AiPeer player) {
        AiConfig c = AiConfig.get();
        JsonObject o = new JsonObject();
        boolean edit = player.canEdit();
        o.addProperty("canEdit", edit);
        o.addProperty("local", player.local());
        MinecraftServer server = player.local() ? null : ServerEvents.server();
        o.addProperty("integrated", player.integrated());
        if (!edit) {
            return GSON.toJson(o);
        }
        o.addProperty("backend", c.backend == null ? "auto" : c.backend);
        o.addProperty("cliPath", c.cliPath == null ? "" : c.cliPath);
        o.addProperty("useWsl", c.useWsl == null ? "auto" : c.useWsl);
        o.addProperty("wslDistro", c.wslDistro == null ? "" : c.wslDistro);
        o.addProperty("extraPath", c.extraPath == null ? "" : c.extraPath);
        o.addProperty("model", c.model == null ? "" : c.model);
        o.addProperty("reasoningEffort", c.reasoningEffort == null ? "" : c.reasoningEffort);
        o.addProperty("cooldownSeconds", c.cooldownSeconds);
        o.addProperty("dailyCap", c.dailyCap);
        o.addProperty("imagesPerDay", c.imagesPerDay);
        o.addProperty("maxImagesPerAsk", c.maxImagesPerAsk);
        o.addProperty("maxImageBytes", c.maxImageBytes);
        o.addProperty("maxImageDimension", c.maxImageDimension);
        o.addProperty("modelContextWindow", c.modelContextWindow);
        o.addProperty("compactThresholdPercent", c.compactThresholdPercent);
        o.addProperty("compactRemainderPercent", c.compactRemainderPercent);
        o.addProperty("compactMaxTokens", c.compactMaxTokens);
        o.addProperty("timeoutSeconds", c.timeoutSeconds);
        o.addProperty("serverAiEnabled", c.serverAiEnabled);
        o.addProperty("whitelistEnabled", player.local() ? false : Whitelist.isEnabled());
        JsonArray wl = new JsonArray();
        for (Whitelist.Entry e : player.local() ? java.util.List.<Whitelist.Entry>of() : Whitelist.entries()) {
            JsonObject row = new JsonObject();
            row.addProperty("name", e.name == null ? "" : e.name);
            row.addProperty("uuid", e.uuid == null ? "" : e.uuid);
            wl.add(row);
        }
        o.add("whitelist", wl);
        JsonArray online = new JsonArray();
        if (server != null) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                online.add(p.getGameProfile().getName());
            }
        }
        o.add("onlinePlayers", online);
        CliResolver.Resolved resolved = CliResolver.resolveEx(c);
        o.addProperty("resolvedCli", resolved == null || !resolved.usable() ? "" : resolved.toString());
        return GSON.toJson(o);
    }

    public static String apply(AiPeer player, String json) {
        if (!player.canEdit()) {
            return "需要管理者權限（OP 等級 2 以上）才能更改設定。";
        }
        JsonObject o;
        try {
            o = JsonParser.parseString(json == null ? "{}" : json).getAsJsonObject();
        } catch (Exception e) {
            return "設定內容不是有效的 JSON：" + e.getMessage();
        }
        AiConfig c = AiConfig.get();
        if (has(o, "backend")) c.backend = str(o, "backend");
        if (has(o, "cliPath")) c.cliPath = str(o, "cliPath");
        if (has(o, "useWsl")) c.useWsl = str(o, "useWsl");
        if (has(o, "wslDistro")) c.wslDistro = str(o, "wslDistro");
        if (has(o, "extraPath")) c.extraPath = str(o, "extraPath");
        if (has(o, "model")) c.model = str(o, "model");
        if (has(o, "reasoningEffort")) c.reasoningEffort = str(o, "reasoningEffort");
        if (has(o, "cooldownSeconds")) c.cooldownSeconds = num(o, "cooldownSeconds", c.cooldownSeconds);
        if (has(o, "dailyCap")) c.dailyCap = num(o, "dailyCap", c.dailyCap);
        if (has(o, "imagesPerDay")) c.imagesPerDay = num(o, "imagesPerDay", c.imagesPerDay);
        if (has(o, "maxImagesPerAsk")) c.maxImagesPerAsk = num(o, "maxImagesPerAsk", c.maxImagesPerAsk);
        if (has(o, "maxImageBytes")) c.maxImageBytes = num(o, "maxImageBytes", c.maxImageBytes);
        if (has(o, "maxImageDimension")) c.maxImageDimension = num(o, "maxImageDimension", c.maxImageDimension);
        if (has(o, "modelContextWindow")) c.modelContextWindow = num(o, "modelContextWindow", c.modelContextWindow);
        if (has(o, "compactThresholdPercent")) c.compactThresholdPercent = num(o, "compactThresholdPercent", c.compactThresholdPercent);
        if (has(o, "compactRemainderPercent")) c.compactRemainderPercent = num(o, "compactRemainderPercent", c.compactRemainderPercent);
        if (has(o, "compactMaxTokens")) c.compactMaxTokens = num(o, "compactMaxTokens", c.compactMaxTokens);
        if (has(o, "timeoutSeconds")) c.timeoutSeconds = num(o, "timeoutSeconds", c.timeoutSeconds);
        if (has(o, "serverAiEnabled") && !player.local()) {
            try { c.serverAiEnabled = o.get("serverAiEnabled").getAsBoolean(); } catch (Exception ignored) {}
        }
        c.sanitize();
        AiConfig.save();

        if (player.local()) {
            LunchtimeAi.LOGGER.info("[lunchtime-ai] local config saved backend={} cliPath={}", c.backend, c.cliPath);
            return "ok";
        }
        MinecraftServer server = ServerEvents.server();
        if (has(o, "whitelistEnabled")) {
            Whitelist.setEnabled(o.get("whitelistEnabled").getAsBoolean());
        }
        if (o.has("whitelistAdd") && o.get("whitelistAdd").isJsonPrimitive()) {
            String name = o.get("whitelistAdd").getAsString().trim();
            if (!name.isBlank() && server != null) {
                ServerPlayer online = server.getPlayerList().getPlayerByName(name);
                UUID uuid = online != null ? online.getUUID() : ServerEvents.offlineUuid(name);
                String stored = online != null ? online.getGameProfile().getName() : name;
                Whitelist.add(uuid, stored);
            }
        }
        if (o.has("whitelistRemove") && o.get("whitelistRemove").isJsonPrimitive()) {
            String q = o.get("whitelistRemove").getAsString().trim();
            if (!q.isBlank()) Whitelist.remove(q);
        }
        LunchtimeAi.LOGGER.info("[lunchtime-ai] config saved by {} backend={} cliPath={} cooldown={} dailyCap={}",
                player.name(), c.backend, c.cliPath, c.cooldownSeconds, c.dailyCap);
        return "ok";
    }

    public static void testAsync(AiPeer player) {
        if (!player.canEdit()) {
            player.send(AiS2C.configTest(testJson(false, "需要管理者權限才能測試連線。", "", "")));
            return;
        }
        TEST_WORKER.execute(() -> {
            CliBackend.Probe probe = CliBackend.probe(CliResolver.resolveEx(AiConfig.get()));
            player.runMain(() -> player.send(AiS2C.configTest(testJson(probe.ok, probe.detail, probe.version, probe.login))));
        });
    }

    private static String testJson(boolean ok, String detail, String version, String login) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", ok);
        o.addProperty("detail", detail == null ? "" : detail);
        o.addProperty("version", version == null ? "" : version);
        o.addProperty("login", login == null ? "" : login);
        return GSON.toJson(o);
    }

    private static boolean has(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull();
    }

    private static String str(JsonObject o, String k) {
        try { return o.get(k).getAsString(); } catch (Exception e) { return ""; }
    }

    private static int num(JsonObject o, String k, int fallback) {
        try { return o.get(k).getAsInt(); } catch (Exception e) { return fallback; }
    }
}
