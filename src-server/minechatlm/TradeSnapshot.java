package minechatlm;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class TradeSnapshot {
    record Offer(String item, String price) {}
    private record Route(String kind, String source, int level, String price, boolean sample) {}
    private static final Logger LOGGER = LoggerFactory.getLogger("mine-chat-lm");
    private static final Gson GSON = new Gson();
    private static volatile TradeSnapshot current;
    private final Map<String, List<Route>> routes = new HashMap<>();
    private final CompletableFuture<Boolean> completion = new CompletableFuture<>();

    static void start(long timeoutMillis, Consumer<TradeSnapshot> scan) {
        var snapshot = new TradeSnapshot();
        long started = System.nanoTime();
        Thread worker = Thread.ofPlatform().daemon().name("mine-chat-lm-trades").unstarted(() -> {
            try { scan.accept(snapshot); } finally { snapshot.completion.complete(false); }
        });
        current = snapshot;
        snapshot.completion.completeOnTimeout(true, timeoutMillis, TimeUnit.MILLISECONDS).whenComplete((timedOut, cancelled) -> {
            if (cancelled != null || timedOut) worker.interrupt();
            if (cancelled != null) return;
            var event = timedOut ? LOGGER.atWarn() : LOGGER.atInfo();
            event.log("Trade sampling {} after {} ms",
                    timedOut ? "timed out" : "completed", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        });
        worker.start();
    }
    static void stop() {
        var snapshot = current;
        current = null;
        if (snapshot != null) snapshot.completion.cancel(false);
    }
    boolean sample(String source, int level, Supplier<Offer> listing) {
        if (completion.isDone()) return false;
        try { collect(source, level, listing.get()); } catch (Exception ignored) {}
        return !completion.isDone();
    }
    private synchronized void collect(String source, int level, Offer offer) {
        if (offer == null || completion.isDone()) return;
        routes.computeIfAbsent(offer.item(), id -> new ArrayList<>()).add(new Route("trade", source, level, offer.price(), true));
    }
    private synchronized List<Route> routesFor(String item) {
        return completion.isDone() && !completion.isCancelled() ? routes.getOrDefault(item, List.of()) : List.of();
    }
    static void appendTo(JsonArray obtain, String item, int limit) {
        var snapshot = current;
        if (snapshot == null || limit <= 0) return;
        var matches = snapshot.routesFor(item);
        if (obtain.size() == limit && !matches.isEmpty()) obtain.remove(limit - 1);
        matches.stream().limit(limit - obtain.size()).map(GSON::toJsonTree).forEach(obtain::add);
    }
}
