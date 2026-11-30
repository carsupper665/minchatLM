package minechatlm;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import static minechatlm.util.JsonUtil.intOf;
import static minechatlm.util.JsonUtil.shorten;
import static minechatlm.util.JsonUtil.str;

/** Codex app-server JSON-RPC over stdio, as described by generate-ts. */
final class CodexAppServer implements AutoCloseable {
    private static final Gson GSON = new Gson();
    static List<String> launchArgs(String executable) {
        return List.of(executable, "app-server",
                "-c", "approval_policy=\"on-request\"",
                "-c", "sandbox_mode=\"read-only\"");
    }

    static JsonObject object(Map<String, ?> fields) {
        return GSON.toJsonTree(fields).getAsJsonObject();
    }

    static final class RpcException extends Exception {
        RpcException(JsonObject error) { super(str(error, "message", "Codex RPC error")); }
    }

    static final class Turn {
        final CompletableFuture<JsonObject> done = new CompletableFuture<>();
        final StringBuilder answer = new StringBuilder();
        private final String threadId;
        private final StreamEvents.Progress progress;
        volatile String id = "";
        int usage;
        int sessionUsage;

        Turn(String threadId, StreamEvents.Progress progress) {
            this.threadId = threadId;
            this.progress = progress;
        }

        boolean accept(JsonObject notice) {
            JsonObject params = notice.getAsJsonObject("params");
            if (done.isDone() || !threadId.equals(str(params, "threadId", ""))) return false;
            String method = str(notice, "method", "");
            JsonObject turn = params.getAsJsonObject("turn");
            if ("turn/started".equals(method)) id = str(turn, "id", "");
            if (id.isBlank() || !id.equals(str(turn, "id", str(params, "turnId", "")))) return false;
            switch (method) {
                case "item/agentMessage/delta" -> {
                    String delta = str(params, "delta", "");
                    answer.append(delta);
                    if (progress != null) progress.answer(delta);
                }
                case "thread/tokenUsage/updated" -> {
                    JsonObject counts = params.getAsJsonObject("tokenUsage");
                    usage = intOf(counts.getAsJsonObject("last"), "totalTokens", 0);
                    sessionUsage = intOf(counts.getAsJsonObject("total"), "totalTokens", 0);
                }
                case "turn/completed" -> done.complete(turn);
                case "item/started", "item/completed" ->
                        itemProgress(params.getAsJsonObject("item"), "item/started".equals(method));
                default -> {}
            }
            return true;
        }

        private void itemProgress(JsonObject item, boolean started) {
            if (progress == null) return;
            switch (str(item, "type", "")) {
                case "reasoning" -> {
                    if (started) progress.stage("思考中");
                    else {
                        var parts = item.getAsJsonArray("summary");
                        if (parts.isEmpty()) parts = item.getAsJsonArray("content");
                        parts.forEach(part -> progress.think(part.getAsString() + "\n"));
                    }
                }
                case "commandExecution" -> {
                    String command = shorten(str(item, "command", ""), 80);
                    progress.tool("指令「" + command + "」（" + str(item, "status", "") + "）");
                    progress.stage(started ? "執行指令" : "指令結束");
                }
                case "mcpToolCall", "dynamicToolCall", "collabAgentToolCall" -> {
                    String server = str(item, "server", "");
                    progress.tool("工具：" + (server.isBlank() ? "" : server + "/") + str(item, "tool", ""));
                    progress.stage("呼叫工具");
                }
                case "webSearch" -> {
                    progress.tool("搜尋：" + shorten(str(item, "query", "（進行中）"), 80));
                    progress.stage("網路搜尋");
                }
                default -> {}
            }
        }
    }

    private final Process process;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());
    private final Map<String, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<>();
    private final AtomicInteger nextId = new AtomicInteger();
    private final CompletableFuture<Void> stopped = new CompletableFuture<>();

    CodexAppServer(Process process, Consumer<JsonObject> notices, BiPredicate<String, JsonObject> approve,
                   Consumer<String> stderr) {
        this.process = process;
        Thread.ofPlatform().daemon().name("mine-chat-lm-codex-read").start(() -> read(notices, approve, stderr));
        Thread.ofPlatform().daemon().name("mine-chat-lm-codex-stderr").start(() -> drainStderr(stderr));
    }

    boolean alive() { return !stopped.isDone() && process.isAlive(); }
    JsonObject request(String method, JsonObject params, long timeoutMs) throws Exception {
        int id = nextId.incrementAndGet();
        JsonObject message = object(Map.of("method", method, "id", id));
        if (params != null) message.add("params", params);
        var future = new CompletableFuture<JsonObject>();
        String key = Integer.toString(id);
        pending.put(key, future);
        try {
            write(message);
            JsonObject reply = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            if (reply.has("error")) throw new RpcException(reply.getAsJsonObject("error"));
            return reply.getAsJsonObject("result");
        } finally {
            pending.remove(key);
        }
    }

    void notify(String method) { write(object(Map.of("method", method))); }
    private void write(JsonObject message) {
        writer.execute(() -> {
            try {
                var out = process.getOutputStream();
                out.write((message + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (java.io.IOException e) { close(); }
        });
    }

    private void read(Consumer<JsonObject> notices, BiPredicate<String, JsonObject> approve, Consumer<String> stderr) {
        try (var reader = process.inputReader(StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                JsonObject message = JsonParser.parseString(line).getAsJsonObject();
                String id = str(message, "id", null);
                if (message.has("method")) {
                    if (id == null) notices.accept(message);
                    else answer(message, approve);
                } else if (id != null) {
                    var future = pending.get(id);
                    if (future != null) future.complete(message);
                }
            }
        } catch (Exception e) { stderr.accept(e.toString()); }
        finally { close(); }
    }

    private void answer(JsonObject request, BiPredicate<String, JsonObject> approve) {
        String method = request.get("method").getAsString();
        var id = request.get("id");
        if ("item/commandExecution/requestApproval".equals(method) || "item/fileChange/requestApproval".equals(method)) {
            String decision = approve.test(method, request.getAsJsonObject("params")) ? "accept" : "decline";
            write(object(Map.of("id", id, "result", Map.of("decision", decision))));
        } else {
            write(object(Map.of("id", id, "error", Map.of("code", -32601, "message", "Unsupported method: " + method))));
        }
    }

    private void drainStderr(Consumer<String> stderr) {
        try (var reader = process.errorReader(StandardCharsets.UTF_8)) {
            reader.lines().forEach(stderr);
        } catch (java.io.IOException | java.io.UncheckedIOException ignored) {}
    }
    CompletableFuture<JsonObject> untilStopped(CompletableFuture<JsonObject> turn) {
        return CompletableFuture.anyOf(stopped, turn).thenApply(JsonObject.class::cast);
    }

    @Override
    public void close() {
        var error = new IllegalStateException("CLI 行程已結束。");
        if (!stopped.completeExceptionally(error)) return;
        writer.shutdownNow();
        process.destroyForcibly();
        pending.values().forEach(future -> future.completeExceptionally(error));
    }
}
