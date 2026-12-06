package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import static minechatlm.util.JsonUtil.str;

/**
 * One long-lived CLI process per player so follow-up questions go into the same
 * session instead of spawn + {@code --resume} (which Grok 1.0.92 rejects when
 * combined with {@code --add-dir}).
 *
 * <p>Grok 1.0.92: {@code grok agent --no-leader stdio} (ACP; permission requests go through ToolPolicy).
 * Claude: {@code claude acp} when {@code --help} lists it. Codex: {@code codex app-server} (JSON-RPC).
 *
 * <p>2.6.3 threading: {@link #ask} / {@link #compact} run only on the AI worker and hold the
 * slot's turn lock for one prompt. {@link #end} / {@link #shutdown} are called from game main
 * threads (logout, /new, 清空, leaving a world) and never take that lock: they unlist the slot and
 * kill the process, which fails the in-flight request immediately.
 */
public final class CliResident {
    public static final long IDLE_MS = 15 * 60 * 1000L;
    /** Raw image bytes sent as one ACP content block (base64 ≈ 1.33×). Larger images are re-encoded. */
    /** 2.6.3: originals go to grok untouched up to the shared cap (grok ACP measured to accept > 22 MB; see ImageFit). */
    public static final int MAX_IMAGE_BYTES = minechatlm.net.ImageFit.MAX_BYTES;

    private static final class Slot {
        final UUID player;
        final String kind;
        final CliResolver.Resolved cli;
        final String signature;
        final ReentrantLock turn = new ReentrantLock();
        volatile String boundMcpKey;
        volatile String askId;
        volatile AcpClient acp;
        volatile CodexAppServer codex;
        volatile String sessionId = "";
        volatile CodexAppServer.Turn codexTurn;
        volatile long lastUsed = System.currentTimeMillis();
        /** Last session/update seen during a turn; the turn times out only after timeoutSeconds of silence. */
        volatile long lastActivity = System.currentTimeMillis();
        volatile boolean busy;
        volatile boolean ended;
        boolean reaped; // guarded by turn
        volatile boolean imageOk;
        /** Session created by us and not prompted yet (AskService will send the full system prompt). */
        volatile boolean fresh;
        final ArrayDeque<Long> deaths = new ArrayDeque<>(); // guarded by turn
        volatile int starts;
        volatile String modelWarning = "";
        volatile boolean cancelSent;
        volatile StringBuilder answer;
        volatile StringBuilder thinking;
        volatile StreamEvents.Progress progress;

        Slot(UUID player, String kind, CliResolver.Resolved cli, String signature) {
            this.player = player; this.kind = kind; this.cli = cli;
            this.signature = signature;
        }

        // Each ACP session or Codex process receives its own key.
        String bindMcpKey() {
            boundMcpKey = UUID.randomUUID().toString();
            return boundMcpKey;
        }

        boolean alive() {
            AcpClient a = acp;
            CodexAppServer c = codex;
            return (a != null && a.alive()) || (c != null && c.alive());
        }
        boolean logExit(AcpClient a) { return a.logExitOnce(player, lastUsed, starts); }
        void kill() {
            ended = true;
            AcpClient a = acp;
            if (a != null) {
                logExit(a);
                a.close(); // non-blocking
            }
            CodexAppServer c = codex;
            if (c != null) c.close();
        }
    }

    private static final Map<UUID, Slot> SLOTS = new ConcurrentHashMap<>();
    private static final AtomicBoolean REAPER = new AtomicBoolean(false);
    private CliResident() {}

    static String askIdForKey(String key) {
        for (Slot slot : SLOTS.values()) {
            String id = slot.askId;
            if (id != null && key.equals(slot.boundMcpKey) && !slot.ended) return id;
        }
        return null;
    }

    private static final ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<Boolean>> PROBES = new ConcurrentHashMap<>();

    /**
     * Worker thread only. Grok 1.0.92 lists {@code stdio} only in {@code grok agent --help}
     * (the top-level help never did, so 2.6.2 never used the resident path on real grok).
     * The probe runs on its own thread (warmed at server start) and is awaited for at most 6 s.
     */
    public static boolean supported(CliResolver.Resolved cli, String kind) {
        if (cli == null || !cli.usable() || kind == null) return false;
        if ("codex".equals(kind)) return true;
        String invoke = cli.invoke == null ? "" : cli.invoke.toLowerCase(java.util.Locale.ROOT);
        if ("mock".equals(kind) || invoke.contains("mock")) return true;
        if (!"grok".equals(kind) && !"claude".equals(kind)) return false;
        try {
            return probeAsync(cli, kind).get(6, TimeUnit.SECONDS);
        } catch (Exception e) {
            MineChatLm.LOGGER.info("[mine-chat-lm] resident probe not ready: {}", e.toString());
            return false;
        }
    }

    public static boolean approve(String method, JsonObject detail) {
        boolean acp = "session/request_permission".equals(method);
        String sessionId = str(detail, acp ? "sessionId" : "threadId", "");
        Slot slot = sessionId.isBlank() ? null : SLOTS.values().stream()
                .filter(s -> sessionId.equals(s.sessionId) && acp != "codex".equals(s.kind))
                .findFirst().orElse(null);
        String cli = slot == null ? (acp ? "acp" : "codex") : slot.kind;
        String tool = switch (method) {
            case "item/commandExecution/requestApproval" -> "commandExecution";
            case "item/fileChange/requestApproval" -> "fileChange";
            default -> method;
        };
        String command = str(detail, "command", "");
        String path = "";
        if (acp && detail.get("toolCall") instanceof JsonObject call) {
            tool = str(call, "name", "");
            if (call.get("rawInput") instanceof JsonObject input) {
                command = str(input, "command", "");
                path = str(input, "file_path", "");
            }
            if (path.isBlank() && call.get("locations") instanceof JsonArray locations && locations.size() == 1
                    && locations.get(0) instanceof JsonObject location) {
                path = str(location, "path", "");
            }
            if (tool.isBlank()) tool = str(call, "kind", "unknown");
            if (slot != null && slot.cli.viaWsl && WslSupport.isWindows() && path.matches("/mnt/[a-z]/.*")) {
                path = path.charAt(5) + ":" + path.substring(6);
            }
        }
        var decision = ToolPolicy.review(AiConfig.get().workDir(), tool, command, path);
        if (!decision.allowed()) ToolPolicy.record(slot == null ? null : slot.player, cli, tool, decision.reason());
        return decision.allowed();
    }
    /** Any thread; never blocks. */
    public static java.util.concurrent.CompletableFuture<Boolean> probeAsync(CliResolver.Resolved cli, String kind) {
        if ("codex".equals(kind)) return CompletableFuture.completedFuture(true);
        String key = cli.invoke + "\0" + kind + "\0" + cli.viaWsl;
        java.util.concurrent.CompletableFuture<Boolean> f = PROBES.compute(key, (k, old) -> {
            // Keep a pending or positive probe; a negative / failed one is retried after 5 min
            // (first launch on Windows with Defender scanning can exceed the 5 s cap).
            if (old != null && (!old.isDone() || Boolean.TRUE.equals(old.getNow(false))
                    || System.currentTimeMillis() - PROBED_AT.getOrDefault(k, 0L) < 300_000)) return old;
            return java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                List<String> cmd = new ArrayList<>();
                cmd.add(cli.invoke);
                if ("grok".equals(kind)) { cmd.add("agent"); cmd.add("--help"); } else cmd.add("--help");
                if (cli.viaWsl) cmd = WslSupport.wrapForWsl(AiConfig.get(), cmd, AiConfig.get().workDir());
                if ("grok".equals(kind)) MineChatLm.LOGGER.info("[mine-chat-lm] grok launch at={} agent --help", java.time.Instant.now());
                String help = runHelp(cmd.toArray(new String[0]), 8000).toLowerCase(java.util.Locale.ROOT);
                boolean ok = "grok".equals(kind) ? help.contains("stdio") : help.contains("acp");
                PROBED_AT.put(k, System.currentTimeMillis());
                MineChatLm.LOGGER.info("[mine-chat-lm] resident CLI probe kind={} wsl={} supported={}", kind, cli.viaWsl, ok);
                return ok;
            }, PROBE_POOL);
        });
        return f;
    }

    private static final ConcurrentHashMap<String, Long> PROBED_AT = new ConcurrentHashMap<>();

    private static final java.util.concurrent.ExecutorService PROBE_POOL =
            java.util.concurrent.Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "mine-chat-lm-cli-probe");
                t.setDaemon(true);
                return t;
            });

    /** {@code cli --help} with a hard deadline. Output is drained off-thread, then waitFor. */
    static String runHelp(String[] argv, long timeoutMs) {
        CliExec.Out out = CliExec.run(java.util.Arrays.asList(argv), null, timeoutMs, true, pb -> {
            try { WslSupport.enrichPath(pb, null, AiConfig.get()); } catch (Exception ignored) {}
        });
        return out.stdout;
    }

    private static java.io.File nullFile() {
        return new java.io.File(System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win") ? "NUL" : "/dev/null");
    }

    /** Worker thread only. */
    public static CliBackend.Result ask(UUID player, CliResolver.Resolved cli, String kind,
                                        String prompt, List<Pictures.Saved> images,
                                        StreamEvents.Progress progress) {
        return ask(player, cli, kind, prompt, images, progress, null);
    }

    /** Text in a failure that {@link CliBackend#isResumeMiss} recognizes. */
    static final String RESUME_MISS = "session not found（常駐 CLI 無法載入舊 session，已開新 session）";

    /**
     * @param resumeId the session AskService believes is current ({@code PlayerSession.grokSessionId});
     *        null/blank means AskService is sending a first-turn prompt (full system prompt).
     */
    public static CliBackend.Result ask(UUID player, CliResolver.Resolved cli, String kind,
                                        String prompt, List<Pictures.Saved> images,
                                        StreamEvents.Progress progress, String resumeId) {
        return ask(player, player, cli, kind, prompt, images, progress, resumeId, "", () -> false);
    }

    static CliBackend.Result ask(UUID conversationId, UUID player, CliResolver.Resolved cli, String kind,
                                 String prompt, List<Pictures.Saved> images, StreamEvents.Progress progress,
                                 String resumeId, String askId, BooleanSupplier closed) {
        if (conversationId == null) return fail(kind, "沒有玩家身分，無法使用常駐 CLI。");
        Slot slot = acquireTurn(conversationId, player, cli, kind, closed);
        if (slot == null) return fail(kind, "這段對話已結束（/new、清空或離線）。");
        try {
            slot.busy = true;
            if (slot.ended) return fail(kind, "這段對話已結束（/new、清空或離線）。");
            if (!slot.alive()) open(slot, progress);
            if (slot.ended) return fail(kind, "這段對話已結束（/new、清空或離線）。");
            if (!ensureSession(slot, resumeId, progress, true)) return fail(kind, RESUME_MISS);
            // Session setup and history replay run before the position becomes visible.
            slot.askId = askId.isEmpty() ? null : askId;
            return prompt(slot, prompt, images, progress);
        } catch (SoftFail sf) {
            return fail(kind, sf.getMessage()); // the process is fine; keep it (and its context)
        } catch (Exception e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] resident ask failed: {}", e.toString());
            boolean endedByPlayer = slot.ended;
            SLOTS.remove(conversationId, slot);
            slot.kill();
            return fail(kind, endedByPlayer && !(e instanceof java.util.concurrent.TimeoutException)
                    ? "這段對話已結束（/new、清空或離線），CLI 已停止。"
                    : CliBackend.sanitizeError(e.getMessage()));
        } finally {
            slot.askId = null;
            slot.busy = false;
            slot.lastUsed = System.currentTimeMillis();
            slot.turn.unlock();
        }
    }

    private static Slot acquireTurn(UUID conversationId, UUID player, CliResolver.Resolved cli, String kind, BooleanSupplier closed) {
        startReaper();
        String sig = String.join("\u0001", argv(kind, cli));
        while (true) {
            Slot slot = SLOTS.compute(conversationId, (key, old) -> {
                if (closed.getAsBoolean()) return old;
                return old != null && !old.ended && old.kind.equals(kind) && old.signature.equals(sig)
                        ? old : replace(old, player, kind, cli, sig);
            });
            if (slot == null || closed.getAsBoolean()) return null;
            slot.turn.lock();
            if (!slot.reaped) return slot;
            // The reaper won between slot selection and the turn lock. Open with the saved session.
            slot.turn.unlock();
        }
    }

    private static Slot replace(Slot old, UUID u, String kind, CliResolver.Resolved cli, String signature) {
        if (old != null) old.kill();
        return new Slot(u, kind, cli, signature);
    }

    /** A failure that does not mean the process is broken (model error, refusal, cancelled turn). */
    static final class SoftFail extends Exception {
        SoftFail(String m) { super(m); }
    }

    /** Same WSL handling as the spawn path: {@code wsl.exe [-d distro] -e bash -lc 'cd <work> && exec …'}. */
    private static List<String> launchCommand(Slot slot, Path work) {
        CliResolver.Resolved cli = slot.cli;
        String mcpKey = "codex".equals(slot.kind) ? slot.bindMcpKey() : "";
        List<String> a = argv(slot.kind, cli, mcpKey);
        return cli != null && cli.viaWsl ? WslSupport.wrapForWsl(AiConfig.get(), a, work) : a;
    }

    static List<String> argv(String kind, CliResolver.Resolved cli) {
        return argv(kind, cli, "");
    }

    private static List<String> argv(String kind, CliResolver.Resolved cli, String mcpKey) {
        List<String> argv = new ArrayList<>();
        String executable = cli == null ? "" : cli.invoke;
        if ("codex".equals(kind)) {
            argv.addAll(CodexAppServer.launchArgs(executable));
            CliWebSearch.addOptions(argv, "codex", false);
            String m = AiConfig.get().model;
            if (m != null && !m.isBlank()) codexConfig(argv, "model", new com.google.gson.JsonPrimitive(m.trim()).toString());
            String e = AiConfig.get().reasoningEffort;
            if (e != null && !e.isBlank()) codexConfig(argv, "model_reasoning_effort", new com.google.gson.JsonPrimitive(e.trim()).toString());
            addCodexMcpOptions(argv, cli != null && cli.viaWsl, mcpKey);
            return argv;
        }
        argv.add(executable);
        if ("claude".equals(kind)) {
            CliWebSearch.addOptions(argv, "claude", false);
            argv.add("acp");
            return argv;
        }
        argv.add("agent");
        argv.add("--no-leader");
        // 2.6.3: the player's model / effort choice (grok agent has -m and --reasoning-effort).
        if (!"mock".equals(kind)) CliBackend.addModelEffort(argv, "grok");
        argv.add("stdio");
        return argv;
    }

    private static void addCodexMcpOptions(List<String> argv, boolean viaWsl, String mcpKey) {
        JsonArray servers = McpSupport.acpServers(AiConfig.get().workDir(), viaWsl, mcpKey);
        if (servers.isEmpty()) return;
        JsonObject server = servers.get(0).getAsJsonObject();
        String prefix = "mcp_servers." + McpSupport.SERVER_NAME + ".";
        codexConfig(argv, prefix + "command", server.get("command").toString());
        codexConfig(argv, prefix + "args", server.get("args").toString());
        for (var entry : server.getAsJsonArray("env")) {
            JsonObject variable = entry.getAsJsonObject();
            codexConfig(argv, prefix + "env." + variable.get("name").getAsString(), variable.get("value").toString());
        }
    }

    private static void codexConfig(List<String> argv, String key, String value) {
        argv.addAll(List.of("-c", key + "=" + value));
    }

    public static CliBackend.Result compact(UUID player, CliResolver.Resolved cli, String kind) {
        return compact(player, cli, kind, null);
    }

    /**
     * Worker thread only. After a restart / reap there is no live process: open one and
     * session/load the player's saved session ({@code resumeId}) first, then compact (review F).
     */
    public static CliBackend.Result compact(UUID player, CliResolver.Resolved cli, String kind, String resumeId) {
        return compact(player, player, cli, kind, resumeId, () -> false);
    }

    static CliBackend.Result compact(UUID conversationId, UUID player, CliResolver.Resolved cli, String kind, String resumeId,
                                     BooleanSupplier closed) {
        if (conversationId == null) return fail(kind, "沒有玩家身分，無法 compact。");
        Slot existing = SLOTS.get(conversationId);
        boolean live = existing != null && !existing.ended && existing.alive()
                && !existing.sessionId.isBlank();
        if (!live && (resumeId == null || resumeId.isBlank())) return fail(kind, "還沒有常駐 CLI session 可以 compact。");
        Slot slot = acquireTurn(conversationId, player, cli, kind, closed);
        if (slot == null) return fail(kind, "這段對話已結束（/new、清空或離線）。");
        try {
            slot.busy = true;
            if (slot.ended) return fail(kind, "CLI 行程已結束。");
            if (!slot.alive()) open(slot, null);
            if (slot.sessionId.isBlank() || (resumeId != null && !resumeId.isBlank() && !resumeId.equals(slot.sessionId))) {
                if (resumeId == null || resumeId.isBlank() || !ensureSession(slot, resumeId, null, true)) {
                    return fail(kind, "找不到可以 compact 的舊 session（已開新 session）。");
                }
            }
            if (!slot.alive() || slot.ended) return fail(kind, "CLI 行程已結束。");
            if (slot.codex != null) return codexTurn(slot, null, null, null);
            AcpClient a = slot.acp;
            JsonObject params = new JsonObject();
            params.addProperty("sessionId", slot.sessionId);
            try {
                // ACP extension methods start with "_" (grok: _x.ai/compact_conversation → result {}).
                JsonObject r = a.request("_x.ai/compact_conversation", params, timeoutMs());
                return ok(slot, textFrom(r, "已用 CLI 原生 compact 壓縮目前的對話。"), false);
            } catch (AcpClient.RpcException e) {
                MineChatLm.LOGGER.info("[mine-chat-lm] _x.ai/compact_conversation unavailable, trying /compact: {}", e.getMessage());
            }
            return promptTurn(slot, "/compact", List.of(), null, true);
        } catch (SoftFail sf) {
            return fail(kind, sf.getMessage());
        } catch (Exception e) {
            SLOTS.remove(conversationId, slot);
            slot.kill();
            return fail(kind, CliBackend.sanitizeError(e.getMessage()));
        } finally {
            slot.busy = false;
            slot.lastUsed = System.currentTimeMillis();
            slot.turn.unlock();
        }
    }

    /** Any thread, never blocks: unlist and kill (the in-flight request fails at once). */
    public static void end(UUID player) {
        if (player == null) return;
        Slot slot = SLOTS.remove(player);
        if (slot != null) slot.kill();
    }

    /** Any thread, never blocks. */
    public static void shutdown() {
        for (Iterator<Map.Entry<UUID, Slot>> it = SLOTS.entrySet().iterator(); it.hasNext(); ) {
            Slot s = it.next().getValue();
            it.remove();
            s.kill();
        }
    }

    public static int liveCount() { return SLOTS.size(); }

    public static boolean isLive(UUID player) {
        if (player == null) return false;
        Slot s = SLOTS.get(player);
        return s != null && !s.ended && s.alive();
    }

    private static void open(Slot slot, StreamEvents.Progress progress) throws Exception {
        AcpClient old = slot.acp;
        if (old != null) {
            recordDeath(slot, old);
            old.close();
        }
        if (slot.codex != null) slot.codex.close();
        slot.acp = null;
        slot.codex = null;
        slot.sessionId = "";
        slot.fresh = false;
        Path work = AiConfig.get().workDir();
        Files.createDirectories(work);
        try { McpSupport.writeProjectConfig(work); } catch (Exception ignored) {}
        ProcessBuilder pb = new ProcessBuilder(launchCommand(slot, work));
        pb.environment().remove("MINE_CHAT_LM_ASK_ID"); // A resident spans multiple asks.
        if (!slot.cli.viaWsl) pb.directory(work.toFile()); // wsl.exe: wrapForWsl does `cd <linux work>`
        pb.redirectError(ProcessBuilder.Redirect.PIPE);
        WslSupport.enrichPath(pb, slot.cli.path, AiConfig.get());
        if ("grok".equals(slot.kind)) CliBackend.addGrokEnvironment(pb, slot.cli.viaWsl);
        if (progress != null) progress.stage("正在啟動常駐 CLI…");
        if ("grok".equals(slot.kind)) MineChatLm.LOGGER.info("[mine-chat-lm] grok launch at={} agent stdio player={}", java.time.Instant.now(), slot.player);
        Process process = pb.start();
        slot.starts++;
        if ("codex".equals(slot.kind)) {
            CodexAppServer codex = new CodexAppServer(process, notice -> {
                var turn = slot.codexTurn;
                if (turn != null && turn.accept(notice)) slot.lastActivity = System.currentTimeMillis();
            }, CliResident::approve, line -> MineChatLm.LOGGER.debug("[mine-chat-lm] codex stderr: {}", line));
            slot.codex = codex;
            if (slot.ended) { codex.close(); throw new IllegalStateException("對話已結束。"); }
            JsonObject init = CodexAppServer.object(Map.of("clientInfo", Map.of("name", "mine-chat-lm", "version", MineChatLm.VERSION)));
            codex.request("initialize", init, 20_000);
            codex.notify("initialized");
            return;
        }
        AcpClient acp = new AcpClient(process, n -> handleNotice(slot, n));
        slot.acp = acp;
        if (slot.ended) { acp.close(); throw new IllegalStateException("對話已結束。"); }
        if ("grok".equals(slot.kind)) process.onExit().thenRunAsync(() -> restartGrok(slot, acp), PROBE_POOL);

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
        info.addProperty("name", "mine-chat-lm");
        info.addProperty("version", MineChatLm.VERSION);
        init.add("clientInfo", info);
        JsonObject initResult = acp.request("initialize", init, 20_000);
        slot.imageOk = imageCapable(initResult);
        MineChatLm.LOGGER.info("[mine-chat-lm] resident CLI up kind={} player={} image={}", slot.kind, slot.player, slot.imageOk);
    }

    private static JsonObject sessionParams(Path work, boolean viaWsl, String mcpKey) {
        JsonObject sess = new JsonObject();
        sess.addProperty("cwd", WslSupport.toCliPath(work, viaWsl));
        sess.add("mcpServers", McpSupport.acpServers(work, viaWsl, mcpKey));
        JsonObject meta = new JsonObject();
        meta.addProperty("yoloMode", true);
        sess.add("_meta", meta);
        return sess;
    }

    /**
     * Line the ACP session up with what AskService believes (see {@link #ask} resumeId).
     * Returns false when the requested session could not be loaded (a fresh one is open instead;
     * AskService then rebuilds a first-turn prompt and calls again with resumeId=null).
     */
    private static boolean ensureSession(Slot slot, String resumeId, StreamEvents.Progress progress, boolean allowNew) throws Exception {
        if (slot.codex != null) return ensureCodexThread(slot, resumeId, progress);
        AcpClient acp = slot.acp;
        Path work = AiConfig.get().workDir();
        if (resumeId == null || resumeId.isBlank()) {
            if (slot.fresh && !slot.sessionId.isBlank()) return true;
            JsonObject created = acp.request("session/new", sessionParams(work, slot.cli.viaWsl, slot.bindMcpKey()), 30_000);
            slot.sessionId = created.has("sessionId") ? created.get("sessionId").getAsString() : "";
            slot.fresh = true;
            setModel(slot, created);
            MineChatLm.LOGGER.info("[mine-chat-lm] resident session/new {} player={}", slot.sessionId, slot.player);
            return true;
        }
        if (resumeId.equals(slot.sessionId)) return true;
        // Restart / reaped / died: reload the player's saved session. Replayed history arrives as
        // session/update while no prompt is running; handleNotice drops it (2.6.3).
        if (progress != null) progress.stage("正在載入先前的對話…");
        JsonObject sess = sessionParams(work, slot.cli.viaWsl, slot.bindMcpKey());
        sess.addProperty("sessionId", resumeId);
        try {
            JsonObject loaded = acp.request("session/load", sess, 60_000);
            slot.sessionId = resumeId;
            slot.fresh = false;
            setModel(slot, loaded);
            MineChatLm.LOGGER.info("[mine-chat-lm] resident session/load {} player={}", resumeId, slot.player);
            return true;
        } catch (AcpClient.RpcException | java.util.concurrent.TimeoutException e) {
            if (!allowNew) throw e;
            // A long history can make load slow; never kill the process for it (2.6.3 review E).
            MineChatLm.LOGGER.info("[mine-chat-lm] session/load {} failed ({}), opening a new one", resumeId, e.getMessage());
            JsonObject created = acp.request("session/new", sessionParams(work, slot.cli.viaWsl, slot.bindMcpKey()), 30_000);
            slot.sessionId = created.has("sessionId") ? created.get("sessionId").getAsString() : "";
            slot.fresh = true;
            setModel(slot, created);
            return false;
        }
    }

    private static void setModel(Slot slot, JsonObject session) {
        String model = AiConfig.get().model;
        slot.modelWarning = "";
        if (!"grok".equals(slot.kind) || model == null || model.isBlank() || slot.sessionId.isBlank()) return;
        JsonObject models = session.get("models") instanceof JsonObject state ? state : null;
        String current = str(models, "currentModelId", "CLI 預設模型（未回報名稱）");
        JsonArray choices = models != null && models.get("availableModels") instanceof JsonArray list ? list : null;
        String wanted = model.trim();
        boolean available = choices == null || java.util.stream.StreamSupport.stream(choices.spliterator(), false)
                .anyMatch(choice -> choice instanceof JsonObject entry && wanted.equals(str(entry, "modelId", "")));
        JsonObject params = CodexAppServer.object(Map.of("sessionId", slot.sessionId, "modelId", wanted));
        AcpClient.Pending change = null;
        try {
            change = slot.acp.send("session/set_model", params);
            JsonObject result = change.await(5_000);
            if (available) return;
            current = str(result, "currentModelId", "CLI 接受的模型（尚未回報名稱）");
        } catch (Exception e) {
            if (change != null) change.abandon();
        }
        slot.modelWarning = "Grok " + (available ? "無法切換到 " : "的可用模型清單未列出 ")
                + wanted + "，本對話使用 " + current + "。";
        MineChatLm.LOGGER.warn("[mine-chat-lm] resident session/set_model player={} {}", slot.player, slot.modelWarning);
    }

    private static boolean ensureCodexThread(Slot slot, String resumeId, StreamEvents.Progress progress) throws Exception {
        boolean resume = resumeId != null && !resumeId.isBlank();
        if (resume ? resumeId.equals(slot.sessionId) : slot.fresh) return true;
        if (resume) {
            if (progress != null) progress.stage("正在載入先前的對話…");
            try {
                slot.codex.request("thread/resume", CodexAppServer.object(Map.of("threadId", resumeId)), 60_000);
                slot.sessionId = resumeId;
                slot.fresh = false;
                return true;
            } catch (CodexAppServer.RpcException | TimeoutException e) {
                // The caller will retry with a full first-turn prompt.
            }
        }
        JsonObject thread = slot.codex.request("thread/start", new JsonObject(), 30_000).getAsJsonObject("thread");
        slot.sessionId = thread.get("id").getAsString();
        slot.fresh = true;
        return !resume;
    }

    private static CliBackend.Result codexTurn(Slot slot, String prompt, List<Pictures.Saved> images,
                                               StreamEvents.Progress progress) throws Exception {
        boolean compact = prompt == null;
        JsonObject params = CodexAppServer.object(Map.of("threadId", slot.sessionId));
        List<String> notes = new ArrayList<>();
        if (!compact) {
            params.add("input", codexInput(promptBlocks(prompt, images, true, notes)));
            if (progress != null) progress.stage(images != null && !images.isEmpty() ? "正在把圖片交給 AI…" : "正在詢問 AI…");
        }
        slot.lastActivity = System.currentTimeMillis();
        var stream = new CodexAppServer.Turn(slot.sessionId, progress);
        slot.codexTurn = stream;
        try {
            var outcome = slot.codex.untilStopped(stream.done);
            slot.codex.request(compact ? "thread/compact/start" : "turn/start", params, timeoutMs());
            slot.fresh = false;
            JsonObject turn;
            try {
                turn = awaitWhileActive(ms -> outcome.get(ms, TimeUnit.MILLISECONDS), slot);
            } catch (TimeoutException e) {
                if (stream.id.isBlank()) throw e;
                var interrupt = CodexAppServer.object(Map.of("threadId", slot.sessionId, "turnId", stream.id));
                slot.codex.request("turn/interrupt", interrupt, 5_000);
                outcome.get(5, TimeUnit.SECONDS);
                throw new SoftFail("AI 逾時，已取消這一輪（對話仍保留）。");
            }
            String status = str(turn, "status", "");
            if ("interrupted".equals(status)) throw new SoftFail("這一輪已取消。");
            if (!"completed".equals(status)) {
                var error = turn.get("error");
                String message = error != null && error.isJsonObject() ? str(error.getAsJsonObject(), "message", "") : "";
                throw new SoftFail(CliBackend.sanitizeError(message.isBlank() ? "Codex 沒有完成這一輪。" : message));
            }
            if (compact) return ok(slot, "已用 CLI 原生 compact 壓縮目前的對話。", false);
            String text = stream.answer.toString().trim();
            if (text.isBlank()) return fail(slot.kind, "CLI 沒有產出文字。");
            if (!notes.isEmpty()) text = String.join("\n", notes) + "\n\n" + text;
            return new CliBackend.Result(false, false, 0, text, "", text, slot.sessionId,
                    stream.usage, true, slot.kind, false).withSessionUsage(stream.sessionUsage);
        } catch (CodexAppServer.RpcException e) {
            if (!stream.id.isBlank()) throw e;
            throw new SoftFail(CliBackend.sanitizeError(e.getMessage()));
        } finally {
            slot.codexTurn = null;
        }
    }

    private static JsonArray codexInput(JsonArray blocks) {
        for (var element : blocks) {
            JsonObject block = element.getAsJsonObject();
            if ("text".equals(str(block, "type", ""))) {
                block.add("text_elements", new JsonArray());
            } else {
                block.addProperty("url", "data:" + block.remove("mimeType").getAsString()
                        + ";base64," + block.remove("data").getAsString());
            }
        }
        return blocks;
    }

    /** ACP: images are allowed only when {@code agentCapabilities.promptCapabilities.image} is true. */
    static boolean imageCapable(JsonObject initResult) {
        try {
            JsonObject pc = initResult.getAsJsonObject("agentCapabilities").getAsJsonObject("promptCapabilities");
            return pc != null && pc.has("image") && pc.get("image").getAsBoolean();
        } catch (Exception e) {
            return false;
        }
    }

    private static CliBackend.Result prompt(Slot slot, String prompt, List<Pictures.Saved> images,
                                            StreamEvents.Progress progress) throws Exception {
        if (slot.codex != null) return codexTurn(slot, prompt == null ? "" : prompt, images, progress);
        return promptTurn(slot, prompt, images, progress, false);
    }

    private static CliBackend.Result promptTurn(Slot slot, String prompt, List<Pictures.Saved> images,
                                                StreamEvents.Progress progress, boolean emptyOk) throws Exception {
        AcpClient acp = slot.acp;
        if (acp == null || slot.ended || slot.sessionId.isBlank()) throw new IllegalStateException("CLI 行程已結束。");
        List<String> notes = new ArrayList<>();
        JsonArray blocks = promptBlocks(prompt, images, slot.imageOk, notes);
        for (String n : notes) if (progress != null) progress.stage(n);
        if (progress != null) progress.stage(images != null && !images.isEmpty() ? "正在把圖片交給 AI…" : "正在詢問 AI…");
        StringBuilder answer = new StringBuilder();
        StringBuilder thinking = new StringBuilder();
        slot.thinking = thinking;
        slot.progress = progress;
        slot.cancelSent = false;
        slot.answer = answer; // set last: handleNotice treats a non-null answer as "turn in progress"
        JsonObject params = new JsonObject();
        params.addProperty("sessionId", slot.sessionId);
        params.add("prompt", blocks);
        try {
            slot.lastActivity = System.currentTimeMillis();
            AcpClient.Pending turn = acp.send("session/prompt", params);
            JsonObject result;
            try {
                result = awaitWhileActive(turn::await, slot);
            } catch (java.util.concurrent.TimeoutException te) {
                // ACP cancellation: ask the agent to stop and keep the process if it does.
                sendCancel(slot);
                try {
                    turn.await(5_000);
                } catch (java.util.concurrent.TimeoutException te2) {
                    turn.abandon();
                    throw te;
                }
                throw new SoftFail("AI 已 " + (timeoutMs() / 1000) + " 秒沒有任何回應（或超過 " + (CliBackend.HARD_CAP_MS / 60_000) + " 分鐘上限），已取消這一輪（對話仍保留）。");
            } catch (AcpClient.RpcException re) {
                throw new SoftFail(friendly(re, slot.kind));
            }
            slot.fresh = false;
            String stop = result.has("stopReason") && result.get("stopReason").isJsonPrimitive()
                    ? result.get("stopReason").getAsString() : "end_turn";
            String text;
            synchronized (answer) { text = answer.toString().trim(); }
            if (text.isBlank()) text = textFrom(result, "");
            switch (stop) {
                case "cancelled" -> throw new SoftFail(slot.ended ? "這段對話已結束。" : "這一輪已取消（模型連線重試過多或逾時）。");
                case "refusal" -> {
                    if (text.isBlank()) throw new SoftFail("模型拒絕回答這個問題。");
                }
                case "max_tokens", "max_turn_requests" -> text = text + "\n\n（回答因長度或工具次數上限被截斷。）";
                default -> { }
            }
            if (text.isBlank()) {
                if (emptyOk) return ok(slot, "已用 CLI 原生 /compact 壓縮目前的對話。", false);
                return fail(slot.kind, "CLI 沒有產出文字。");
            }
            if (!slot.modelWarning.isEmpty()) notes.add(slot.modelWarning);
            if (!notes.isEmpty()) text = String.join("\n", notes) + "\n\n" + text;
            return ok(slot, text, false);
        } finally {
            slot.answer = null;
            slot.thinking = null;
            slot.progress = null;
        }
    }

    private static void sendCancel(Slot slot) {
        if (slot.cancelSent) return;
        slot.cancelSent = true;
        AcpClient a = slot.acp;
        if (a == null) return;
        JsonObject cancel = new JsonObject();
        cancel.addProperty("sessionId", slot.sessionId);
        a.notify("session/cancel", cancel);
        MineChatLm.LOGGER.info("[mine-chat-lm] resident session/cancel {}", slot.sessionId);
    }

    static String friendly(AcpClient.RpcException e, String kind) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        String low = m.toLowerCase(java.util.Locale.ROOT);
        if (low.contains("authentication required") || low.contains("no auth method") || CliBackend.looksLoggedOut(low)) {
            return CliBackend.loginHint(kind);
        }
        if (e.code == -32003 || low.contains("rate limit")) return "模型目前限流（Rate limited），請稍後再試。";
        return "AI 回傳錯誤：" + CliBackend.sanitizeError(m);
    }

    /** Worker thread: reads, re-encodes when needed, base64-encodes. Never silently drops an image. */
    static JsonArray promptBlocks(String prompt, List<Pictures.Saved> images, boolean imageOk, List<String> notes) {
        JsonArray arr = new JsonArray();
        StringBuilder text = new StringBuilder(prompt == null ? "" : prompt);
        List<JsonObject> imgs = new ArrayList<>();
        if (images != null && !images.isEmpty()) {
            if (!imageOk) {
                notes.add("（這個 CLI 的常駐模式沒有宣告支援圖片，" + images.size() + " 張圖片沒有送出。）");
            } else {
                int i = 0;
                for (Pictures.Saved img : images) {
                    i++;
                    try {
                        byte[] raw = img == null || img.path == null ? null : Files.readAllBytes(img.path);
                        String mime = img == null || img.mime == null || img.mime.isBlank() ? "image/png" : img.mime;
                        if (raw != null && raw.length > MAX_IMAGE_BYTES) {
                            // only when over the cap (normally already enforced on upload)
                            minechatlm.net.ImageFit.Result fit = minechatlm.net.ImageFit.fit(raw, MAX_IMAGE_BYTES);
                            raw = fit.data;
                            mime = fit.mime;
                            if (fit.note() != null) notes.add("（" + fit.note() + "）");
                        }
                        if (raw == null || raw.length == 0 || raw.length > MAX_IMAGE_BYTES) {
                            notes.add("（第 " + i + " 張圖片壓縮後仍太大或讀不到，沒有送出。）");
                            continue;
                        }
                        JsonObject o = new JsonObject();
                        o.addProperty("type", "image");
                        o.addProperty("mimeType", mime);
                        o.addProperty("data", Base64.getEncoder().encodeToString(raw));
                        imgs.add(o);
                    } catch (Exception e) {
                        MineChatLm.LOGGER.warn("[mine-chat-lm] resident image skip: {}", e.toString());
                        notes.add("（第 " + i + " 張圖片處理失敗，沒有送出。）");
                    }
                }
            }
            if (!imgs.isEmpty()) rewriteImageNote(text, imgs.size());
            if (!notes.isEmpty()) text.append("\n\n").append(String.join("\n", notes));
        }
        JsonObject t = new JsonObject();
        t.addProperty("type", "text");
        t.addProperty("text", text.toString());
        arr.add(t);
        for (JsonObject o : imgs) arr.add(o);
        return arr;
    }

    /**
     * The shared prompt tells spawn-path CLIs to read the image files. Here the images are
     * content blocks already, so a read_file would only send the picture a second time.
     */
    static void rewriteImageNote(StringBuilder text, int n) {
        String marker = "【玩家這次附上的圖片】";
        int at = text.indexOf(marker);
        if (at < 0) return;
        int end = at;
        int nl = text.indexOf("\n", at);
        end = nl < 0 ? text.length() : nl + 1;
        while (end < text.length() && text.charAt(end) == '-') {
            int next = text.indexOf("\n", end);
            end = next < 0 ? text.length() : next + 1;
        }
        text.replace(at, end, marker + "共 " + n + " 張，已直接附在這則訊息裡；請直接看圖回答，不要再用 read_file 讀檔。\n");
    }

    /** ACP reader thread. Only acts while a prompt turn is running (drops session/load replays). */
    private static void handleNotice(Slot slot, JsonObject msg) {
        String method = msg.has("method") ? msg.get("method").getAsString() : "";
        if (!"session/update".equals(method) && !"_x.ai/session/update".equals(method)
                && !"_x.ai/session_notification".equals(method) && !"x.ai/session/update".equals(method)) return;
        StringBuilder ans = slot.answer;
        if (ans == null) return; // no turn in progress: replay from session/load, late chunks, etc.
        JsonObject params = msg.has("params") && msg.get("params").isJsonObject()
                ? msg.getAsJsonObject("params") : msg;
        JsonObject update = params.has("update") && params.get("update").isJsonObject()
                ? params.getAsJsonObject("update")
                : params.has("sessionUpdate") ? params : null;
        if (update == null) return;
        slot.lastActivity = System.currentTimeMillis();
        String kind = update.has("sessionUpdate") ? update.get("sessionUpdate").getAsString() : "";
        StreamEvents.Progress p = slot.progress;
        StringBuilder th = slot.thinking;
        String delta = "";
        if (update.has("content") && update.get("content").isJsonObject()) {
            JsonObject c = update.getAsJsonObject("content");
            if (c.has("text") && c.get("text").isJsonPrimitive()) delta = c.get("text").getAsString();
        } else if (update.has("content") && update.get("content").isJsonPrimitive()) {
            delta = update.get("content").getAsString();
        }
        switch (kind) {
            case "agent_message_chunk" -> {
                synchronized (ans) { ans.append(delta); }
                if (p != null && !delta.isEmpty()) p.answer(delta);
            }
            case "agent_thought_chunk" -> {
                if (th != null) synchronized (th) { th.append(delta); }
                if (p != null && !delta.isEmpty()) p.think(delta);
            }
            case "tool_call" -> {
                // Text before a tool call is narration ("我先查一下資料庫。"), not the answer.
                String narration;
                synchronized (ans) { narration = ans.toString(); ans.setLength(0); }
                if (!narration.isBlank()) {
                    if (th != null) synchronized (th) { th.append(narration).append('\n'); }
                    if (p != null) { p.answerReset(); p.think(narration + "\n"); }
                }
                String title = update.has("title") && update.get("title").isJsonPrimitive() ? update.get("title").getAsString()
                        : update.has("toolCallId") ? "工具 " + update.get("toolCallId").getAsString() : "工具";
                if (p != null) p.tool(title);
            }
            case "retry_state" -> {
                AcpClient acp = slot.acp;
                if (acp == null || !acp.hasPendingPrompt()) return;
                int attempt = update.has("attempt") && update.get("attempt").isJsonPrimitive() ? update.get("attempt").getAsInt() : 0;
                int max = update.has("max_retries") && update.get("max_retries").isJsonPrimitive() ? update.get("max_retries").getAsInt() : 0;
                String reason = update.has("reason") && update.get("reason").isJsonPrimitive() ? update.get("reason").getAsString() : "";
                if (p != null) p.stage("模型連線失敗，重試中（第 " + attempt + (max > 0 ? "／" + max : "") + " 次）"
                        + (reason.isBlank() ? "" : "：" + CliBackend.sanitizeError(reason)));
                if (attempt > 3) sendCancel(slot);
            }
            default -> { }
        }
    }

    private static String textFrom(JsonObject r, String fallback) {
        if (r == null) return fallback;
        if (r.has("text") && r.get("text").isJsonPrimitive()) return r.get("text").getAsString();
        if (r.has("message") && r.get("message").isJsonPrimitive()) return r.get("message").getAsString();
        return fallback;
    }

    private static CliBackend.Result ok(Slot slot, String text, boolean usedFallback) {
        return new CliBackend.Result(false, false, 0, text, "", text,
                slot.sessionId, 0, true, slot.kind, usedFallback);
    }

    private static CliBackend.Result fail(String kind, String msg) {
        return new CliBackend.Result(false, false, 1, "", "", msg, null, 0, false, kind, false);
    }

    private interface TurnWait { JsonObject await(long timeoutMs) throws Exception; }
    /** Waits while the agent keeps sending updates; times out after timeoutMs() of silence or the hard cap. */
    private static JsonObject awaitWhileActive(TurnWait turn, Slot slot) throws Exception {
        long started = System.currentTimeMillis();
        while (true) {
            try {
                return turn.await(1_000);
            } catch (java.util.concurrent.TimeoutException te) {
                long now = System.currentTimeMillis();
                if (now - slot.lastActivity > timeoutMs() || now - started > CliBackend.HARD_CAP_MS) throw te;
            }
        }
    }

    private static long timeoutMs() {
        int sec = Math.max(10, AiConfig.get().timeoutSeconds);
        return sec * 1000L;
    }

    private static void recordDeath(Slot slot, AcpClient acp) {
        if (!slot.logExit(acp) || !"grok".equals(slot.kind)) return;
        long now = System.nanoTime();
        slot.deaths.removeIf(death -> now - death >= TimeUnit.MINUTES.toNanos(10));
        slot.deaths.addLast(now);
    }

    private static void restartGrok(Slot slot, AcpClient dead) {
        slot.turn.lock();
        try {
            if (slot.ended || slot.acp != dead) return;
            recordDeath(slot, dead);
            if (slot.sessionId.isBlank() || System.currentTimeMillis() - slot.lastUsed > IDLE_MS) return;
            if (slot.deaths.size() > 3) {
                MineChatLm.LOGGER.info("[mine-chat-lm] grok background restart paused player={} deaths={}", slot.player, slot.deaths.size());
                return;
            }
            String resumeId = slot.sessionId;
            try {
                open(slot, null);
                ensureSession(slot, resumeId, null, false);
            } catch (Exception e) {
                if (slot.acp != null) {
                    recordDeath(slot, slot.acp);
                    slot.acp.close();
                    slot.acp = null;
                }
                MineChatLm.LOGGER.warn("[mine-chat-lm] grok background reload failed player={}", slot.player);
            }
        } finally {
            slot.turn.unlock();
        }
    }

    private static void startReaper() {
        if (!REAPER.compareAndSet(false, true)) return;
        Thread t = new Thread(CliResident::reapLoop, "mine-chat-lm-cli-reaper");
        t.setDaemon(true);
        t.start();
    }

    private static void reapLoop() {
        while (true) {
            try { Thread.sleep(30_000); } catch (InterruptedException e) { return; }
            reapOnce(System.currentTimeMillis());
        }
    }

    /** Never touches a slot that is mid-turn (or still opening, which is also mid-turn). */
    static void reapOnce(long now) {
        for (Map.Entry<UUID, Slot> e : SLOTS.entrySet()) {
            Slot s = e.getValue();
            if (s.busy || !s.turn.tryLock()) continue;
            try {
                AcpClient acp = s.acp;
                boolean dead = !s.alive();
                boolean idle = now - s.lastUsed > IDLE_MS;
                if (!idle && (!dead || "grok".equals(s.kind) || (acp == null && s.codex == null))) continue;
                if (!SLOTS.remove(e.getKey(), s)) continue;
                s.reaped = true;
                boolean reported = dead && acp != null && s.logExit(acp);
                s.kill();
                if (!reported) MineChatLm.LOGGER.info("[mine-chat-lm] resident CLI {} player={}",
                        dead ? "died" : "idle-reaped", s.player);
            } finally {
                s.turn.unlock();
            }
        }
    }
}
