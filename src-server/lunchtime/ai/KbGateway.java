package lunchtime.ai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Localhost-only HTTP front for {@link KbTools}. The MCP stdio proxy calls this
 * so a CLI never binds or scrapes anything off-box.
 */
public final class KbGateway {
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static HttpServer server;
    private static ExecutorService httpPool;
    private static String token = "";
    private static int port = 0;

    private KbGateway() {}

    public static synchronized void start() {
        stop();
        try {
            token = UUID.randomUUID().toString();
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/health", KbGateway::health);
            s.createContext("/tool", KbGateway::tool);
            // 4 threads: a structure search waits on its own executor (StructureService) for up to ~14 s;
            // it must not starve search_items / get_recipe calls.
            httpPool = Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "lunchtime-ai-kb-http");
                t.setDaemon(true);
                return t;
            });
            s.setExecutor(httpPool);
            s.start();
            server = s;
            port = s.getAddress().getPort();
            writeEndpoint();
            STARTED.set(true);
            LunchtimeAi.LOGGER.info("[lunchtime-ai] KB gateway on 127.0.0.1:{}", port);
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] KB gateway failed to start: {}", e.toString());
            stop();
        }
    }

    public static synchronized void stop() {
        STARTED.set(false);
        if (server != null) {
            try { server.stop(0); } catch (Exception ignored) {}
            server = null;
        }
        ExecutorService pool = httpPool;
        httpPool = null;
        if (pool != null) {
            pool.shutdownNow();
            try {
                pool.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        port = 0;
        token = "";
    }

    public static boolean isRunning() { return STARTED.get() && port > 0; }
    public static int port() { return port; }
    public static String token() { return token; }

    public static String url() {
        return port > 0 ? "http://127.0.0.1:" + port : "";
    }

    public static Path endpointFile() {
        Path root = AiConfig.root();
        if (root == null) return null;
        return root.resolve("work").resolve("kb-endpoint.json");
    }

    private static void writeEndpoint() {
        Path f = endpointFile();
        if (f == null) return;
        try {
            Files.createDirectories(f.getParent());
            JsonObject o = new JsonObject();
            o.addProperty("url", url());
            o.addProperty("token", token);
            o.addProperty("bind", "127.0.0.1");
            Path snap = AiConfig.root().resolve("kb").resolve("snapshot");
            o.addProperty("snapshot", snap.toAbsolutePath().normalize().toString());
            Files.writeString(f, o.toString(), StandardCharsets.UTF_8);
            McpSupport.writeProjectConfig(AiConfig.get().workDir());
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] KB endpoint file failed: {}", e.toString());
        }
    }

    private static void health(HttpExchange ex) {
        try {
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
        } catch (Exception ignored) {
        } finally {
            ex.close();
        }
    }

    private static void tool(HttpExchange ex) {
        try {
            if (!"POST".equalsIgnoreCase(ex.getRequestMethod()) && !"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                send(ex, 405, err("method not allowed"));
                return;
            }
            if (!authOk(ex)) {
                send(ex, 401, err("unauthorized"));
                return;
            }
            String path = ex.getRequestURI().getPath();
            String prefix = "/tool/";
            String name = path.startsWith(prefix) ? path.substring(prefix.length()) : "";
            if (name.isBlank()) {
                send(ex, 400, err("missing tool name"));
                return;
            }
            JsonObject args = new JsonObject();
            if ("POST".equalsIgnoreCase(ex.getRequestMethod())) {
                byte[] raw;
                try (InputStream in = ex.getRequestBody()) { raw = in.readAllBytes(); }
                if (raw.length > 0) {
                    args = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8)).getAsJsonObject();
                }
            }
            String askHeader = ex.getRequestHeaders().getFirst("X-Lunchtime-Ask");
            JsonObject result = KbTools.dispatch(name, args, askHeader == null ? "" : askHeader);
            send(ex, 200, result.toString());
        } catch (Exception e) {
            try { send(ex, 500, err(String.valueOf(e))); } catch (Exception ignored) {}
        } finally {
            ex.close();
        }
    }

    private static boolean authOk(HttpExchange ex) {
        if (token == null || token.isBlank()) return false;
        String h = ex.getRequestHeaders().getFirst("Authorization");
        if (h != null && h.equals("Bearer " + token)) return true;
        String q = ex.getRequestURI().getRawQuery();
        return q != null && (q.equals("token=" + token) || q.contains("token=" + token));
    }

    private static String err(String m) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", m);
        return o.toString();
    }

    private static void send(HttpExchange ex, int code, String body) throws Exception {
        byte[] raw = (body == null ? "{}" : body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, raw.length);
        ex.getResponseBody().write(raw);
    }
}
