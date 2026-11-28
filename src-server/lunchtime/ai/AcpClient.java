package lunchtime.ai;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Newline-delimited JSON-RPC 2.0 over a CLI's stdio (Grok {@code agent stdio}, and
 * other ACP-compatible agents). One reader thread; requests are matched by {@code id}.
 */
public final class AcpClient implements AutoCloseable {
    public static final class RpcException extends Exception {
        public final int code;
        public RpcException(int code, String message) {
            super(message == null || message.isBlank() ? "ACP error " + code : message);
            this.code = code;
        }
    }

    private final Process process;
    private final BufferedWriter stdin;
    private final Consumer<JsonObject> onNotification;
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final Map<Integer, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Thread reader;
    private final Thread errDrain;

    public AcpClient(Process process, Consumer<JsonObject> onNotification) {
        this.process = process;
        this.onNotification = onNotification == null ? n -> {} : onNotification;
        this.stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        this.reader = new Thread(this::readLoop, "lunchtime-ai-acp-out");
        this.reader.setDaemon(true);
        this.reader.start();
        this.errDrain = new Thread(this::drainErr, "lunchtime-ai-acp-err");
        this.errDrain.setDaemon(true);
        this.errDrain.start();
    }

    public boolean alive() {
        return !closed.get() && process.isAlive();
    }

    public JsonObject request(String method, JsonObject params, long timeoutMs) throws Exception {
        if (!alive()) throw new IllegalStateException("CLI 行程已結束。");
        int id = nextId.getAndIncrement();
        JsonObject msg = new JsonObject();
        msg.addProperty("jsonrpc", "2.0");
        msg.addProperty("id", id);
        msg.addProperty("method", method);
        if (params != null) msg.add("params", params);
        CompletableFuture<JsonObject> fut = new CompletableFuture<>();
        pending.put(id, fut);
        write(msg);
        try {
            JsonObject env = fut.get(Math.max(1000, timeoutMs), TimeUnit.MILLISECONDS);
            if (env.has("error") && env.get("error").isJsonObject()) {
                JsonObject err = env.getAsJsonObject("error");
                int code = err.has("code") ? err.get("code").getAsInt() : -1;
                String message = err.has("message") ? err.get("message").getAsString() : "ACP error";
                throw new RpcException(code, message);
            }
            if (env.has("result") && env.get("result").isJsonObject()) return env.getAsJsonObject("result");
            if (env.has("result") && env.get("result").isJsonNull()) return new JsonObject();
            return env.has("result") ? box(env.get("result")) : new JsonObject();
        } catch (java.util.concurrent.TimeoutException e) {
            pending.remove(id);
            throw new java.util.concurrent.TimeoutException("CLI 行程在 " + timeoutMs + " ms 內沒有回完。");
        } finally {
            pending.remove(id);
        }
    }

    public void notify(String method, JsonObject params) throws Exception {
        JsonObject msg = new JsonObject();
        msg.addProperty("jsonrpc", "2.0");
        msg.addProperty("method", method);
        if (params != null) msg.add("params", params);
        write(msg);
    }

    private static JsonObject box(JsonElement el) {
        JsonObject o = new JsonObject();
        o.add("value", el);
        return o;
    }

    private synchronized void write(JsonObject msg) throws Exception {
        stdin.write(msg.toString());
        stdin.write("\n");
        stdin.flush();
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
                if (o.has("id") && !o.get("id").isJsonNull() && o.get("id").isJsonPrimitive()) {
                    int id;
                    try { id = o.get("id").getAsInt(); }
                    catch (Exception e) { continue; }
                    CompletableFuture<JsonObject> fut = pending.remove(id);
                    if (fut != null) fut.complete(o);
                    continue;
                }
                if (o.has("method")) {
                    try { onNotification.accept(o); } catch (Exception ignored) {}
                }
            }
        } catch (Exception ignored) {
        } finally {
            for (CompletableFuture<JsonObject> fut : pending.values()) {
                fut.completeExceptionally(new IllegalStateException("CLI 行程已結束。"));
            }
            pending.clear();
        }
    }

    private void drainErr() {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.isBlank()) LunchtimeAi.LOGGER.debug("[lunchtime-ai] cli stderr: {}",
                        line.length() > 240 ? line.substring(0, 240) : line);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        try { stdin.close(); } catch (Exception ignored) {}
        process.destroy();
        try {
            if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly();
        } catch (Exception e) {
            process.destroyForcibly();
        }
        reader.interrupt();
        errDrain.interrupt();
    }
}
