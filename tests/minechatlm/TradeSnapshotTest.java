package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class TradeSnapshotTest {
    public static void main(String[] args) throws Exception {
        mergesAfterScanAndIsolatesExceptions();
        publishesPartialSnapshotAtDeadline();
        System.out.println("TradeSnapshotTest ok");
    }

    private static void mergesAfterScanAndIsolatesExceptions() throws Exception {
        CountDownLatch sampled = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TradeSnapshot.start(5000, snapshot -> {
            snapshot.sample("minecraft:farmer", 1, () -> {
                throw new IllegalStateException("broken trade");
            });
            snapshot.sample("minecraft:farmer", 2, TradeSnapshotTest::emeraldOffer);
            sampled.countDown();
            await(release);
        });
        try {
            await(sampled);
            JsonArray obtain = JsonParser.parseString("""
                    [{"kind":"recipe","source":"minecraft:emerald"}]
                    """).getAsJsonArray();
            TradeSnapshot.appendTo(obtain, "minecraft:emerald", 8);
            check(obtain.size() == 1, "no trade during scan");
            release.countDown();
            awaitTrade(obtain, 8);
            check(obtain.equals(JsonParser.parseString("""
                    [{"kind":"recipe","source":"minecraft:emerald"},
                     {"kind":"trade","source":"minecraft:farmer","level":2,
                      "price":"20 minecraft:wheat","sample":true}]
                    """)), "trade merged into existing routes");
            var full = JsonParser.parseString("""
                    [{"kind":"recipe","source":"minecraft:emerald"},{"kind":"chest","source":"minecraft:chests/village"}]
                    """).getAsJsonArray();
            TradeSnapshot.appendTo(full, "minecraft:emerald", 2);
            check(full.equals(obtain), "trade gets one slot when existing routes fill the limit");
        } finally {
            release.countDown();
            TradeSnapshot.stop();
        }
        JsonArray afterStop = new JsonArray();
        TradeSnapshot.appendTo(afterStop, "minecraft:emerald", 8);
        check(afterStop.isEmpty(), "snapshot cleared at shutdown");
    }

    private static void publishesPartialSnapshotAtDeadline() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        TradeSnapshot.start(1000, snapshot -> {
            snapshot.sample("wandering_trader", 1, TradeSnapshotTest::emeraldOffer);
            try {
                if (snapshot.sample("wandering_trader", 2, () -> {
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        interrupted.countDown();
                        await(release);
                    }
                    return emeraldOffer();
                })) {
                    snapshot.sample("wandering_trader", 3, TradeSnapshotTest::emeraldOffer);
                }
            } finally {
                finished.countDown();
            }
        });
        try {
            await(interrupted);
            JsonArray partial = new JsonArray();
            awaitTrade(partial, 8);
            check(partial.size() == 1, "completed samples published while offer is blocked");
            release.countDown();
            await(finished);
            JsonArray afterRelease = new JsonArray();
            TradeSnapshot.appendTo(afterRelease, "minecraft:emerald", 8);
            check(afterRelease.equals(partial), "late offer and subsequent offers excluded");
        } finally {
            release.countDown();
            TradeSnapshot.stop();
        }
    }

    private static TradeSnapshot.Offer emeraldOffer() {
        return new TradeSnapshot.Offer("minecraft:emerald", "20 minecraft:wheat");
    }

    private static void awaitTrade(JsonArray obtain, int limit) throws InterruptedException {
        int initialSize = obtain.size();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (obtain.size() == initialSize && System.nanoTime() < deadline) {
            TradeSnapshot.appendTo(obtain, "minecraft:emerald", limit);
            if (obtain.size() == initialSize) Thread.sleep(10);
        }
        check(obtain.size() > initialSize, "trade snapshot published");
    }

    private static void await(CountDownLatch latch) {
        try {
            check(latch.await(5, TimeUnit.SECONDS), "latch timed out");
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
