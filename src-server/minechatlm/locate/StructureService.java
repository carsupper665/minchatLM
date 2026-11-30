package minechatlm.locate;

import com.google.gson.JsonObject;
import java.util.concurrent.*;
import java.util.function.LongSupplier;
import minechatlm.ActiveAsk;
import minechatlm.AiConfig;
import minechatlm.MineChatLm;
import net.minecraft.server.MinecraftServer;

/**
 * Owns the structure-search source for this JVM and the dedicated executor the tools run on, so a slow
 * search never occupies the KB gateway's HTTP threads or the server/render thread.
 * <ul>
 *   <li>Server / singleplayer: {@link #useServer} on server start (live registry, server's own seed).</li>
 *   <li>Client local mode: the client sets a {@link ShadowWorld#create} source once the player's seed passed
 *       the hash check and the loaded-chunk biome sample (or an explanatory state when it did not).</li>
 * </ul>
 */
public final class StructureService {
    public enum State { OFF, BUILDING, READY, NEED_SEED, WRONG_SEED, MISMATCH, ERROR }

    public static final class Source {
        final String kind;            // "server" | "local"
        final ShadowWorld world;
        final LongSupplier ticks;     // server ticks (or client ticks) for the TPS log
        final String note;            // e.g. "生態域抽樣 400/400"
        volatile StructureCatalog catalog;

        Source(String kind, ShadowWorld world, LongSupplier ticks, String note) {
            this.kind = kind; this.world = world; this.ticks = ticks; this.note = note == null ? "" : note;
        }

        synchronized StructureCatalog catalog() {
            if (catalog == null) {
                long t0 = System.nanoTime();
                catalog = StructureCatalog.build(world);
                MineChatLm.LOGGER.info("[mine-chat-lm] structure catalog ({}) built: {} structures in {} ms",
                        kind, catalog.size(), (System.nanoTime() - t0) / 1_000_000);
            }
            return catalog;
        }
    }

    private static volatile Source source;
    private static volatile State state = State.OFF;
    private static volatile String message = "";

    private static final ThreadPoolExecutor EXEC = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2), r -> {
                Thread t = new Thread(r, "mine-chat-lm-locate");
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            }, new ThreadPoolExecutor.AbortPolicy());

    static { EXEC.allowCoreThreadTimeOut(true); }

    private StructureService() {}

    public static State state() { return state; }
    public static String message() { return message; }
    public static String kind() { Source s = source; return s == null ? "" : s.kind; }

    /** One-line status for /ai status and the status tab. */
    public static String statusLine() {
        if (!AiConfig.get().structureToolsEnabled) return "已停用（structureToolsEnabled=false）";
        return switch (state) {
            case READY -> "可用（" + ("local".equals(kind()) ? "本地模擬，用你的種子碼" : "直接用這個世界的生成規則") + (source != null && !source.note.isBlank() ? "，" + source.note : "") + "）";
            case OFF -> "未啟動";
            default -> message;
        };
    }

    public static synchronized void useServer(MinecraftServer server) {
        set(new Source("server", ShadowWorld.fromServer(server), server::getTickCount, ""), State.READY, "");
        prewarm();
    }

    public static synchronized void useLocal(ShadowWorld world, LongSupplier ticks, String note) {
        set(new Source("local", world, ticks, note), State.READY, "");
        prewarm();
    }

    /** No usable source; {@code msg} is what the model must tell the player (it must not guess). */
    public static synchronized void unavailable(State st, String msg) {
        set(null, st, msg == null ? "" : msg);
    }

    public static synchronized void clear() {
        set(null, State.OFF, "");
    }

    private static void set(Source s, State st, String msg) {
        Source old = source;
        source = s;
        state = st;
        message = msg;
        if (old != null && old != s && "local".equals(old.kind) && (s == null || s.world != old.world)) {
            // let an in-flight search finish with its own references; close after the queue drains
            try { EXEC.execute(old.world::close); } catch (RejectedExecutionException e) { old.world.close(); }
        }
        MineChatLm.LOGGER.info("[mine-chat-lm] structure search state={} kind={} {}", st, s == null ? "-" : s.kind, msg);
    }

    private static void prewarm() {
        Source s = source;
        if (s == null) return;
        try {
            EXEC.execute(() -> { try { if (source == s) s.catalog(); } catch (Throwable t) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] structure catalog failed: {}", t.toString()); } });
        } catch (RejectedExecutionException ignored) {}
    }

    /** Called from KbTools on a gateway thread. Blocks until the search finishes or the budget is gone. */
    public static JsonObject call(String tool, JsonObject args, String askHeader) {
        AiConfig cfg = AiConfig.get();
        if (!cfg.structureToolsEnabled) return err("這個" + where() + "已停用結構搜尋（structureToolsEnabled=false）。請照實告訴玩家，不要猜座標。");
        Source s = source;
        if (s == null || state != State.READY) {
            String why = message == null || message.isBlank() ? "結構搜尋目前無法使用" : message;
            JsonObject o = err(why + "（請照實告訴玩家；不要用記憶或估計給座標。）");
            o.addProperty("state", state.name());
            return o;
        }
        ActiveAsk.Info ask = ActiveAsk.current();
        JsonObject identity = new JsonObject();
        String header = askHeader == null ? "" : askHeader.trim();
        identity.addProperty("ask_header", header.isEmpty() ? "missing" : ask != null && header.equals(ask.id()) ? "match" : "mismatch");
        identity.addProperty("active_ask", ask != null);
        long budgetMs = Math.max(1000, Math.min(20000, cfg.structureSearchBudgetMs));
        Future<JsonObject> f;
        try {
            f = EXEC.submit(() -> {
                long tick0 = safeTicks(s), t0 = System.nanoTime();
                JsonObject out = switch (tool) {
                    case "world_spawn" -> FeatureTools.spawn(s.world, budgetMs);
                    case "locate_feature" -> FeatureTools.locate(args, s.world, ask, identity, budgetMs);
                    case "locate_carver" -> CarverTools.locate(args, s.world, ask, identity, budgetMs);
                    case "locate_biome", "world_info", "slime_chunks" -> BiomeTools.dispatch(tool, args, s.world, ask, identity, budgetMs);
                    default -> StructureTools.dispatch(tool, args, s.catalog(), s.world, ask, identity, budgetMs);
                };
                long ms = (System.nanoTime() - t0) / 1_000_000;
                long dt = safeTicks(s) - tick0;
                MineChatLm.LOGGER.info("[mine-chat-lm] structure tool {} ({}) {} ms; ticks during search={} (~{} TPS); header={} ok={}",
                        tool, s.kind, ms, dt, ms > 0 ? String.format(java.util.Locale.ROOT, "%.1f", dt * 1000.0 / ms) : "-",
                        identity.get("ask_header").getAsString(), out.has("ok") && out.get("ok").getAsBoolean());
                return out;
            });
        } catch (RejectedExecutionException e) {
            return err("結構搜尋忙碌中（同時太多查詢），請稍後再試。");
        }
        try {
            return f.get(budgetMs + 6000, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            return err("結構搜尋逾時，沒有結果；沒找到不代表不存在，可縮小 max_radius 再試。");
        } catch (InterruptedException e) {
            f.cancel(true);
            Thread.currentThread().interrupt();
            return err("結構搜尋被中斷。");
        } catch (ExecutionException e) {
            Throwable c = e.getCause() == null ? e : e.getCause();
            MineChatLm.LOGGER.warn("[mine-chat-lm] structure tool {} failed", tool, c);
            return err("結構搜尋失敗：" + c.getClass().getSimpleName());
        }
    }

    private static long safeTicks(Source s) {
        try { return s.ticks == null ? 0 : s.ticks.getAsLong(); } catch (Throwable t) { return 0; }
    }

    private static String where() { return "local".equals(kind()) ? "裝置" : "伺服器"; }

    static JsonObject err(String m) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", m);
        return o;
    }
}
