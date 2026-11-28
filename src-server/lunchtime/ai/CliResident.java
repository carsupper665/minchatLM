package lunchtime.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One long-lived CLI process per player so follow-up questions go into the same
 * session instead of spawn + {@code --resume} (which Grok 1.0.92 rejects when
 * combined with {@code --add-dir}).
 *
 * <p>Grok 1.0.92: {@code grok agent --always-approve --no-leader stdio} (ACP).
 * Claude: {@code claude acp} when {@code --help} lists it. Codex has no documented
 * persistent non-interactive mode here, so those asks stay on the spawn path.
 */
public final class CliResident {
    public static final long IDLE_MS = 15 * 60 * 1000L;

    private static final class Slot {
        final UUID player;
        final String kind;
        final CliResolver.Resolved cli;
        Process process;
        AcpClient acp;
        String sessionId = "";
        long lastUsed = System.currentTimeMillis();
        final Object lock = new Object();
        StringBuilder _answer;
        StringBuilder _thinking;
        StreamEvents.Progress _progress;

        Slot(UUID player, String kind, CliResolver.Resolved cli) {
            this.player = player; this.kind = kind; this.cli = cli;
        }
    }

    private static final Map<UUID, Slot> SLOTS = new ConcurrentHashMap<>();
    private static final AtomicBoolean REAPER = new AtomicBoolean(false);
    private static final ConcurrentHashMap<String, Boolean> SUPPORT = new ConcurrentHashMap<>();

    private CliResident() {}

    public static boolean supported(CliResolver.Resolved cli, String kind) {
        if (cli == null || !cli.usable() || kind == null) return false;
        String invoke = cli.invoke == null ? "" : cli.invoke.toLowerCase(java.util.Locale.ROOT);
        if ("mock".equals(kind) || invoke.contains("mock")) return true;
        if ("grok".equals(kind)) return helpMentions(cli, "agent", "stdio");
        if ("claude".equals(kind)) return helpMentions(cli, "acp");
        return false;
    }

    private static boolean helpMentions(CliResolver.Resolved cli, String... needles) {
        String key = cli.invoke + "\0" + String.join(",", needles);
        Boolean cached = SUPPORT.get(key);
        if (cached != null) return cached;
        boolean ok = false;
        try {
            ProcessBuilder pb = new ProcessBuilder(cli.invoke, "--help");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String help = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            p.waitFor(5, TimeUnit.SECONDS);
            String lower = help.toLowerCase(java.util.Locale.ROOT);
            ok = true;
            for (String n : needles) if (!lower.contains(n.toLowerCase(java.util.Locale.ROOT))) ok = false;
        } catch (Exception e) {
            ok = false;
        }
        SUPPORT.put(key, ok);
        return ok;
    }

    public static CliBackend.Result ask(UUID player, CliResolver.Resolved cli, String kind,
                                        String prompt, List<Pictures.Saved> images,
                                        StreamEvents.Progress progress) {
        if (player == null) return fail("沒有玩家身分，無法使用常駐 CLI。");
        try {
            Slot slot = ensure(player, cli, kind, progress);
            synchronized (slot.lock) {
                if (slot.acp == null || !slot.acp.alive()) {
                    open(slot, null, progress);
                }
                slot.lastUsed = System.currentTimeMillis();
                return prompt(slot, prompt, images, progress);
            }
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] resident ask failed: {}", e.toString());
            end(player);
            return fail(CliBackend.sanitizeError(e.getMessage()));
        }
    }

    public static CliBackend.Result compact(UUID player, CliResolver.Resolved cli, String kind) {
        if (player == null) return fail("沒有玩家身分，無法 compact。");
        try {
            Slot slot = SLOTS.get(player);
            if (slot == null || slot.acp == null || !slot.acp.alive() || slot.sessionId.isBlank()) {
                return fail("還沒有常駐 CLI session 可以 compact。");
            }
            synchronized (slot.lock) {
                slot.lastUsed = System.currentTimeMillis();
                JsonObject params = new JsonObject();
                params.addProperty("sessionId", slot.sessionId);
                try {
                    JsonObject r = slot.acp.request("x.ai/compact_conversation", params, timeoutMs());
                    return ok(slot, textFrom(r, "已用 CLI 原生 compact 壓縮目前的對話。"), false);
                } catch (AcpClient.RpcException e) {
                    LunchtimeAi.LOGGER.info("[lunchtime-ai] x.ai/compact_conversation unavailable, trying /compact: {}", e.getMessage());
                }
                return prompt(slot, "/compact", List.of(), null);
            }
        } catch (Exception e) {
            return fail(CliBackend.sanitizeError(e.getMessage()));
        }
    }

    public static void end(UUID player) {
        if (player == null) return;
        Slot slot = SLOTS.remove(player);
        if (slot == null) return;
        synchronized (slot.lock) { closeQuietly(slot); }
    }

    public static void shutdown() {
        for (Iterator<Map.Entry<UUID, Slot>> it = SLOTS.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, Slot> e = it.next();
            it.remove();
            synchronized (e.getValue().lock) { closeQuietly(e.getValue()); }
        }
    }

    public static int liveCount() { return SLOTS.size(); }

    public static boolean isLive(UUID player) {
        if (player == null) return false;
        Slot s = SLOTS.get(player);
        return s != null && s.acp != null && s.acp.alive();
    }

    private static Slot ensure(UUID player, CliResolver.Resolved cli, String kind,
                               StreamEvents.Progress progress) throws Exception {
        startReaper();
        Slot slot = SLOTS.computeIfAbsent(player, u -> new Slot(u, kind, cli));
        synchronized (slot.lock) {
            if (slot.acp == null || !slot.acp.alive()) open(slot, slot.sessionId, progress);
            return slot;
        }
    }

    private static void open(Slot slot, String loadId, StreamEvents.Progress progress) throws Exception {
        closeQuietly(slot);
        Path work = AiConfig.get().workDir();
        Files.createDirectories(work);
        try { McpSupport.writeProjectConfig(work); } catch (Exception ignored) {}
        List<String> argv = new java.util.ArrayList<>();
        argv.add(slot.cli.invoke);
        if ("claude".equals(slot.kind)) {
            argv.add("acp");
        } else {
            // grok and mock-grok: `agent --always-approve --no-leader stdio`
            argv.add("agent");
            argv.add("--always-approve");
            argv.add("--no-leader");
            argv.add("stdio");
        }
        ProcessBuilder pb = new ProcessBuilder(argv);
        pb.directory(work.toFile());
        pb.redirectError(ProcessBuilder.Redirect.PIPE);
        WslSupport.enrichPath(pb, slot.cli.path, AiConfig.get());
        slot.process = pb.start();
        slot.acp = new AcpClient(slot.process, n -> handleNotice(slot, n, progress));
        if (!slot.process.isAlive()) throw new IllegalStateException("CLI 常駐行程立刻結束了。");

        JsonObject init = new JsonObject();
        init.addProperty("protocolVersion", 1);
        JsonObject caps = new JsonObject();
        JsonObject fs = new JsonObject();
        fs.addProperty("readTextFile", false);
        fs.addProperty("writeTextFile", false);
        caps.add("fs", fs);
        caps.addProperty("terminal", false);
        init.add("clientCapabilities", caps);
        JsonObject info = new JsonObject();
        info.addProperty("name", "lunchtime-ai");
        info.addProperty("version", LunchtimeAi.VERSION);
        init.add("clientInfo", info);
        slot.acp.request("initialize", init, 20_000);

        JsonObject sess = new JsonObject();
        sess.addProperty("cwd", work.toAbsolutePath().normalize().toString());
        sess.add("mcpServers", new JsonArray());
        JsonObject meta = new JsonObject();
        meta.addProperty("yoloMode", true);
        sess.add("_meta", meta);
        JsonObject created;
        if (loadId != null && !loadId.isBlank()) {
            sess.addProperty("sessionId", loadId);
            try {
                created = slot.acp.request("session/load", sess, 20_000);
            } catch (Exception e) {
                LunchtimeAi.LOGGER.info("[lunchtime-ai] session/load failed, opening a new one: {}", e.toString());
                sess.remove("sessionId");
                created = slot.acp.request("session/new", sess, 20_000);
            }
        } else {
            created = slot.acp.request("session/new", sess, 20_000);
        }
        if (created.has("sessionId")) slot.sessionId = created.get("sessionId").getAsString();
        if (slot.sessionId == null) slot.sessionId = "";
        slot.lastUsed = System.currentTimeMillis();
        LunchtimeAi.LOGGER.info("[lunchtime-ai] resident CLI up kind={} player={} session={}",
                slot.kind, slot.player, slot.sessionId.isBlank() ? "-" : slot.sessionId);
    }

    private static CliBackend.Result prompt(Slot slot, String prompt, List<Pictures.Saved> images,
                                            StreamEvents.Progress progress) throws Exception {
        if (slot.sessionId == null || slot.sessionId.isBlank()) {
            open(slot, null, progress);
        }
        if (progress != null) progress.stage("正在詢問 AI…");
        StringBuilder answer = new StringBuilder();
        StringBuilder thinking = new StringBuilder();
        slot._answer = answer;
        slot._thinking = thinking;
        slot._progress = progress;
        JsonObject params = new JsonObject();
        params.addProperty("sessionId", slot.sessionId);
        params.add("prompt", promptBlocks(prompt, images));
        try {
            JsonObject result = slot.acp.request("session/prompt", params, timeoutMs());
            String text = answer.toString().trim();
            if (text.isBlank()) text = textFrom(result, "");
            if (text.isBlank()) return fail("CLI 沒有產出文字。");
            return ok(slot, text, false);
        } finally {
            slot._answer = null;
            slot._thinking = null;
            slot._progress = null;
        }
    }

    private static JsonArray promptBlocks(String prompt, List<Pictures.Saved> images) {
        JsonArray arr = new JsonArray();
        JsonObject text = new JsonObject();
        text.addProperty("type", "text");
        text.addProperty("text", prompt == null ? "" : prompt);
        arr.add(text);
        if (images == null) return arr;
        for (Pictures.Saved img : images) {
            if (img == null || img.path == null || !Files.isRegularFile(img.path)) continue;
            try {
                byte[] raw = Files.readAllBytes(img.path);
                if (raw.length == 0 || raw.length > 2_000_000) continue;
                JsonObject o = new JsonObject();
                o.addProperty("type", "image");
                o.addProperty("mimeType", img.mime == null || img.mime.isBlank() ? "image/png" : img.mime);
                o.addProperty("data", Base64.getEncoder().encodeToString(raw));
                arr.add(o);
            } catch (Exception e) {
                LunchtimeAi.LOGGER.warn("[lunchtime-ai] resident image skip: {}", e.toString());
            }
        }
        return arr;
    }

    private static void handleNotice(Slot slot, JsonObject msg, StreamEvents.Progress fallback) {
        String method = msg.has("method") ? msg.get("method").getAsString() : "";
        if (!"session/update".equals(method) && !"x.ai/session/update".equals(method)) return;
        JsonObject params = msg.has("params") && msg.get("params").isJsonObject()
                ? msg.getAsJsonObject("params") : msg;
        JsonObject update = params.has("update") && params.get("update").isJsonObject()
                ? params.getAsJsonObject("update")
                : params.has("sessionUpdate") ? params : null;
        if (update == null && params.has("sessionUpdate")) update = params;
        if (update == null) return;
        String kind = update.has("sessionUpdate") ? update.get("sessionUpdate").getAsString() : "";
        StreamEvents.Progress p = slot._progress != null ? slot._progress : fallback;
        String delta = "";
        if (update.has("content") && update.get("content").isJsonObject()) {
            JsonObject c = update.getAsJsonObject("content");
            if (c.has("text")) delta = c.get("text").getAsString();
        } else if (update.has("content") && update.get("content").isJsonPrimitive()) {
            delta = update.get("content").getAsString();
        }
        switch (kind) {
            case "agent_message_chunk" -> {
                if (slot._answer != null && delta != null) slot._answer.append(delta);
                if (p != null && delta != null && !delta.isEmpty()) p.answer(delta);
            }
            case "agent_thought_chunk" -> {
                if (slot._thinking != null && delta != null) slot._thinking.append(delta);
                if (p != null && delta != null && !delta.isEmpty()) p.think(delta);
            }
            case "tool_call", "tool_call_update" -> {
                String title = update.has("title") ? update.get("title").getAsString()
                        : update.has("toolCallId") ? "工具 " + update.get("toolCallId").getAsString() : "工具";
                if (p != null) p.tool(title);
            }
            default -> { }
        }
    }

    private static String textFrom(JsonObject r, String fallback) {
        if (r == null) return fallback;
        if (r.has("text")) return r.get("text").getAsString();
        if (r.has("message")) return r.get("message").getAsString();
        if (r.has("stopReason") && r.has("value") ) { /* ignore */ }
        return fallback;
    }

    private static CliBackend.Result ok(Slot slot, String text, boolean usedFallback) {
        return new CliBackend.Result(false, false, 0, text, "", text,
                slot.sessionId, 0, true, slot.kind, usedFallback);
    }

    private static CliBackend.Result fail(String msg) {
        return new CliBackend.Result(false, false, 1, "", "", msg, null, 0, false, "", false);
    }

    private static long timeoutMs() {
        int sec = Math.max(10, AiConfig.get().timeoutSeconds);
        return sec * 1000L;
    }

    private static void closeQuietly(Slot slot) {
        if (slot.acp != null) {
            try { slot.acp.close(); } catch (Exception ignored) {}
            slot.acp = null;
        }
        if (slot.process != null) {
            try {
                slot.process.destroy();
                if (!slot.process.waitFor(2, TimeUnit.SECONDS)) slot.process.destroyForcibly();
            } catch (Exception e) {
                try { slot.process.destroyForcibly(); } catch (Exception ignored) {}
            }
            slot.process = null;
        }
    }

    private static void startReaper() {
        if (!REAPER.compareAndSet(false, true)) return;
        Thread t = new Thread(CliResident::reapLoop, "lunchtime-ai-cli-reaper");
        t.setDaemon(true);
        t.start();
    }

    private static void reapLoop() {
        while (true) {
            try { Thread.sleep(30_000); } catch (InterruptedException e) { return; }
            long now = System.currentTimeMillis();
            for (Iterator<Map.Entry<UUID, Slot>> it = SLOTS.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<UUID, Slot> e = it.next();
                Slot s = e.getValue();
                boolean dead = s.acp == null || !s.acp.alive();
                boolean idle = now - s.lastUsed > IDLE_MS;
                if (!dead && !idle) continue;
                it.remove();
                synchronized (s.lock) { closeQuietly(s); }
                LunchtimeAi.LOGGER.info("[lunchtime-ai] resident CLI {} player={}", dead ? "died" : "idle-reaped", e.getKey());
            }
        }
    }
}
