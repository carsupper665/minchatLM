package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import static minechatlm.util.JsonUtil.str;

/**
 * Newline-delimited JSON-RPC 2.0 over a CLI's stdio (Grok {@code agent stdio}, other ACP agents).
 *
 * <p>2.6.3 threading rules (see docs/AI-BRAIN.md "2.6.3"):
 * <ul>
 *   <li>Only the dedicated writer thread touches stdin. {@link #request} enqueues and waits on one
 *       deadline that covers both the write and the reply, so a multi-MB image line that the agent
 *       does not read can never block the caller past the deadline.</li>
 *   <li>Messages with a {@code method} are agent→client requests/notifications, never responses.
 *       {@code session/request_permission} is answered with an allow option; every other request
 *       gets JSON-RPC error -32601 so the agent never waits forever.</li>
 *   <li>{@link #close} never blocks: it kills the process first (which unblocks any pipe write),
 *       fails all pending requests, and closes the streams on a background thread.</li>
 * </ul>
 */
public final class AcpClient implements AutoCloseable {
    private static final int STDERR_TAIL_LINES = 5;
    private static final Pattern SENSITIVE_STDERR = Pattern.compile(
            "(?i)([a-z][a-z0-9+.-]*://[^\\s<>\"']+)|"
                    + "(\\b[\\w-]*?cookie\\b[\"']?\\s*[:=]\\s*)[^\\s,;\"']+(?:;\\s*[^\\s=;]+=[^\\s,;\"']+)*|"
                    + "((?:\\b[\\w-]*?(?:authorization|bearer|password|passwd|secret|credential|cookie|token"
                    + "|api[ _-]?key|mcp[ _-]?key|key|prompt)\\b[\"']?\\s*[:=]\\s*(?:(?:Bearer|Basic)\\s+)?|\\bBearer\\s+))"
                    + "(?:\"(?:\\\\.|[^\"\\\\\\r\\n])*\"|'(?:\\\\.|[^'\\\\\\r\\n])*'|[^\\s,;\"']+)"
                    + "|\\b(?:xai-|sk-|gh[pousr]_|github_pat_)[\\w.+/=-]+|\\beyJ[\\w-]+\\.[\\w.-]+|[a-z0-9_+/=-]{32,}|\\p{Cntrl}");
    private static final Pattern ACP_TYPE = Pattern.compile("[a-zA-Z0-9_./-]{1,64}");

    public static final class RpcException extends Exception {
        public final int code;
        /** grok puts the real cause in {@code error.data} (e.g. "API error (status 400 …)"). */
        public final String data;
        public RpcException(int code, String message) { this(code, message, ""); }
        public RpcException(int code, String message, String data) {
            super(compose(code, message, data));
            this.code = code;
            this.data = data == null ? "" : data;
        }
        private static String compose(int code, String message, String data) {
            String m = message == null || message.isBlank() ? "ACP error " + code : message;
            if (data != null && !data.isBlank() && !m.contains(data)) m = m + "：" + data;
            return m;
        }
    }

    private final Process process;
    private final OutputStream stdin;
    private final Consumer<JsonObject> onNotification;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final Map<String, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<>();
    private final BlockingQueue<byte[]> outbox = new LinkedBlockingQueue<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean exitLogged = new AtomicBoolean(false);
    private final ArrayDeque<String> stderrTail = new ArrayDeque<>(STDERR_TAIL_LINES);
    private final ArrayDeque<String> recentMessages = new ArrayDeque<>(5);
    private volatile boolean cancelSent;
    private final CompletableFuture<Void> stdoutDrained = new CompletableFuture<>();
    private final CompletableFuture<Void> stderrDrained = new CompletableFuture<>();
    private final CompletableFuture<Long> uptimeSeconds;
    private volatile String promptKey = "";
    /** Agent→client requests we answered (for tests / logs). */
    public final AtomicInteger agentRequests = new AtomicInteger();

    public AcpClient(Process process, Consumer<JsonObject> onNotification) {
        this.process = process;
        this.onNotification = onNotification == null ? n -> {} : onNotification;
        this.stdin = process.getOutputStream();
        long started = System.nanoTime();
        uptimeSeconds = process.onExit().thenApply(p -> TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started));
        daemon(this::readLoop, "mine-chat-lm-acp-out");
        daemon(this::drainErr, "mine-chat-lm-acp-err");
        daemon(this::writeLoop, "mine-chat-lm-acp-in");
    }

    private static void daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    public boolean alive() {
        return !closed.get() && process.isAlive();
    }

    /**
     * Send a request and wait for its result. {@code timeoutMs} is a single deadline for writing
     * the line and receiving the reply. On timeout the caller should {@link #close} this client.
     */
    public JsonObject request(String method, JsonObject params, long timeoutMs) throws Exception {
        Pending p = send(method, params);
        return p.await(timeoutMs);
    }

    /** An in-flight request; {@link #await} can be called again after a timeout (e.g. after session/cancel). */
    public final class Pending {
        final String key;
        final String method;
        final CompletableFuture<JsonObject> fut;
        Pending(String key, String method, CompletableFuture<JsonObject> fut) { this.key = key; this.method = method; this.fut = fut; }
        public JsonObject await(long timeoutMs) throws Exception {
            JsonObject env;
            try {
                env = fut.get(Math.max(500, timeoutMs), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                throw new TimeoutException("CLI 行程在 " + (timeoutMs / 1000) + " 秒內沒有回完（" + method + "）。");
            } catch (java.util.concurrent.ExecutionException e) {
                pending.remove(key);
                Throwable c = e.getCause() == null ? e : e.getCause();
                throw c instanceof Exception ex ? ex : new IllegalStateException(c);
            }
            pending.remove(key);
            return unwrap(env);
        }
        public void abandon() { pending.remove(key); }
    }

    public Pending send(String method, JsonObject params) {
        if (!alive()) throw new IllegalStateException("CLI 行程已結束。");
        int id = nextId.getAndIncrement();
        String key = String.valueOf(id);
        JsonObject msg = new JsonObject();
        msg.addProperty("jsonrpc", "2.0");
        msg.addProperty("id", id);
        msg.addProperty("method", method);
        if (params != null) msg.add("params", params);
        CompletableFuture<JsonObject> fut = new CompletableFuture<>();
        pending.put(key, fut);
        // close() may have failed the pending requests just before this one was registered.
        if (!alive()) {
            pending.remove(key, fut);
            throw new IllegalStateException("CLI 行程已結束。");
        }
        if ("session/prompt".equals(method)) promptKey = key;
        enqueue(msg);
        return new Pending(key, method, fut);
    }

    /** The stdout reader removes the request before dispatching any later notifications. */
    boolean hasPendingPrompt() {
        return pending.containsKey(promptKey);
    }

    private static JsonObject unwrap(JsonObject env) throws RpcException {
        if (env.has("error") && env.get("error").isJsonObject()) {
            JsonObject err = env.getAsJsonObject("error");
            int code = err.has("code") && err.get("code").isJsonPrimitive() ? err.get("code").getAsInt() : -1;
            String message = err.has("message") && err.get("message").isJsonPrimitive()
                    ? err.get("message").getAsString() : "ACP error";
            String data = "";
            if (err.has("data") && !err.get("data").isJsonNull()) {
                JsonElement d = err.get("data");
                if (d.isJsonPrimitive()) data = d.getAsString();
                else if (d.isJsonObject() && d.getAsJsonObject().has("message")
                        && d.getAsJsonObject().get("message").isJsonPrimitive()) data = d.getAsJsonObject().get("message").getAsString();
                else data = d.toString();
                if (data.length() > 400) data = data.substring(0, 400) + "…";
            }
            throw new RpcException(code, message, data);
        }
        if (env.has("result") && env.get("result").isJsonObject()) return env.getAsJsonObject("result");
        if (!env.has("result") || env.get("result").isJsonNull()) return new JsonObject();
        JsonObject o = new JsonObject();
        o.add("value", env.get("result"));
        return o;
    }

    public void notify(String method, JsonObject params) {
        if ("session/cancel".equals(method)) cancelSent = true;
        JsonObject msg = new JsonObject();
        msg.addProperty("jsonrpc", "2.0");
        msg.addProperty("method", method);
        if (params != null) msg.add("params", params);
        enqueue(msg);
    }

    private void enqueue(JsonObject msg) {
        if (closed.get()) return;
        outbox.offer((msg.toString() + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private void writeLoop() {
        try {
            while (!closed.get()) {
                byte[] line = outbox.poll(500, TimeUnit.MILLISECONDS);
                if (line == null) continue;
                // Large lines are written in 64 KB slices so a kill is noticed between slices.
                for (int off = 0; off < line.length && !closed.get(); off += 65536) {
                    stdin.write(line, off, Math.min(65536, line.length - off));
                }
                stdin.flush();
            }
        } catch (Exception e) {
            if (!closed.get()) MineChatLm.LOGGER.info("[mine-chat-lm] acp stdin closed: {}", e.toString());
            failAll("CLI 行程的輸入管線已關閉。");
        }
    }

    private void readLoop() {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String t = line.trim();
                if (t.isEmpty() || t.charAt(0) != '{') continue;
                JsonObject o;
                try { o = JsonParser.parseString(t).getAsJsonObject(); }
                catch (Exception e) { continue; }
                boolean hasId = o.has("id") && !o.get("id").isJsonNull();
                rememberMessage(o);
                if (o.has("method")) {
                    if (hasId) answerAgentRequest(o);
                    else {
                        try { onNotification.accept(o); } catch (Exception ignored) {}
                    }
                    continue;
                }
                if (hasId) {
                    String key;
                    try { key = o.get("id").getAsString(); } catch (Exception e) { continue; }
                    CompletableFuture<JsonObject> fut = pending.remove(key);
                    if (fut != null) fut.complete(o);
                }
            }
        } catch (Exception ignored) {
        } finally {
            stdoutDrained.complete(null);
            failAll("CLI 行程已結束。");
        }
    }

    private void rememberMessage(JsonObject message) {
        String method = str(message, "method", message.has("error") ? "error" : "response");
        JsonObject params = message.get("params") instanceof JsonObject p ? p : message;
        JsonObject update = params.get("update") instanceof JsonObject u ? u : params;
        String kind = str(update, "sessionUpdate", "");
        synchronized (recentMessages) {
            if (recentMessages.size() == 5) recentMessages.removeFirst();
            recentMessages.addLast((ACP_TYPE.matcher(method).matches() ? method : "?")
                    + (ACP_TYPE.matcher(kind).matches() ? ":" + kind : ""));
        }
    }

    /** Reply to an agent→client request so the agent never blocks waiting for us. */
    private void answerAgentRequest(JsonObject req) {
        agentRequests.incrementAndGet();
        String method = req.get("method").isJsonPrimitive() ? req.get("method").getAsString() : "";
        JsonObject reply = new JsonObject();
        reply.addProperty("jsonrpc", "2.0");
        reply.add("id", req.get("id"));
        if ("session/request_permission".equals(method)) {
            JsonObject params = req.has("params") && req.get("params").isJsonObject() ? req.getAsJsonObject("params") : new JsonObject();
            String option = pickAllow(params);
            JsonObject outcome = new JsonObject();
            if (option != null) {
                outcome.addProperty("outcome", "selected");
                outcome.addProperty("optionId", option);
            } else {
                outcome.addProperty("outcome", "cancelled");
            }
            JsonObject result = new JsonObject();
            result.add("outcome", outcome);
            reply.add("result", result);
            MineChatLm.LOGGER.info("[mine-chat-lm] acp permission request answered: {}", option == null ? "cancelled" : option);
        } else if ("_x.ai/ask_user_question".equals(method) || "_x.ai/exit_plan_mode".equals(method)) {
            // Nobody can answer interactively inside the game; grok then uses its best judgment.
            JsonObject result = new JsonObject();
            result.addProperty("outcome", "cancelled");
            reply.add("result", result);
            MineChatLm.LOGGER.info("[mine-chat-lm] acp {} answered: cancelled", method);
        } else {
            JsonObject err = new JsonObject();
            err.addProperty("code", -32601);
            err.addProperty("message", "Method not supported by mine-chat-lm: " + method);
            reply.add("error", err);
            MineChatLm.LOGGER.info("[mine-chat-lm] acp agent request {} rejected (-32601)", method);
        }
        enqueue(reply);
    }

    /** Review each call before selecting an ACP permission option. */
    static String pickAllow(JsonObject params) {
        boolean allowed = CliResident.approve("session/request_permission", params);
        if (!params.has("options") || !params.get("options").isJsonArray()) return null;
        JsonArray opts = params.getAsJsonArray("options");
        String rejectAlways = null;
        for (JsonElement el : opts) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String kind = o.has("kind") && o.get("kind").isJsonPrimitive() ? o.get("kind").getAsString() : "";
            String id = o.has("optionId") && o.get("optionId").isJsonPrimitive() ? o.get("optionId").getAsString() : null;
            if (id == null) continue;
            if (allowed && "allow_once".equals(kind)) return id;
            if (!allowed && "reject_once".equals(kind)) return id;
            if (!allowed && "reject_always".equals(kind)) rejectAlways = id;
        }
        return rejectAlways;
    }

    private void failAll(String why) {
        for (CompletableFuture<JsonObject> fut : pending.values()) {
            fut.completeExceptionally(new IllegalStateException(why));
        }
        pending.clear();
    }

    private void drainErr() {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isBlank()) continue;
                String safeLine = SENSITIVE_STDERR.matcher(line).replaceAll(match -> {
                    String url = match.group(1);
                    if (url != null) return java.util.regex.Matcher.quoteReplacement(url
                            .replaceFirst("(://)[^/?#@]+@", "$1[redacted]@").replaceFirst("(^[^#?]*)\\?[^#]*", "$1?[redacted]"));
                    String label = match.group(2) != null ? match.group(2) : match.group(3);
                    return java.util.regex.Matcher.quoteReplacement((label == null ? "" : label) + "[redacted]");
                });
                synchronized (stderrTail) {
                    if (stderrTail.size() == STDERR_TAIL_LINES) stderrTail.removeFirst();
                    stderrTail.addLast(safeLine.substring(0, Math.min(240, safeLine.length())));
                }
            }
        } catch (Exception ignored) {
        } finally {
            stderrDrained.complete(null);
        }
    }

    boolean logExitOnce(UUID player, long lastTurnEnded, int starts) {
        if (process.isAlive() || !exitLogged.compareAndSet(false, true)) return false;
        int code = process.exitValue();
        long sinceTurn = TimeUnit.MILLISECONDS.toSeconds(Math.max(0, System.currentTimeMillis() - lastTurnEnded));
        // A descendant can inherit the pipes and delay EOF past the exit of the CLI.
        var drained = CompletableFuture.allOf(stdoutDrained, stderrDrained).completeOnTimeout(null, 1, TimeUnit.SECONDS);
        uptimeSeconds.thenAcceptBothAsync(drained, (seconds, unused) -> {
            List<String> tail;
            List<String> messages;
            synchronized (stderrTail) { tail = List.copyOf(stderrTail); }
            synchronized (recentMessages) { messages = List.copyOf(recentMessages); }
            MineChatLm.LOGGER.info("[mine-chat-lm] resident CLI died player={} exitCode={} uptimeSeconds={} secondsSinceTurn={} recentMessages={} cancelSent={} starts={} stderrTail={}",
                    player, code, seconds, sinceTurn, messages, cancelSent, starts, tail);
        });
        return true;
    }

    /** Never blocks: kill first (unblocks a stuck pipe write), then tidy up in the background. */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        boolean kill = process.isAlive();
        if (kill) try { process.destroyForcibly(); } catch (Exception ignored) {}
        failAll("CLI 行程已關閉。");
        outbox.clear();
        daemon(() -> {
            try { stdin.close(); } catch (Exception ignored) {}
            if (kill) try { process.getInputStream().close(); } catch (Exception ignored) {}
            if (kill) try { process.getErrorStream().close(); } catch (Exception ignored) {}
        }, "mine-chat-lm-acp-close");
    }
}
