package minechatlm;

import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class SessionManagerTest {
    public static void main(String[] args) throws Exception {
        idlePlayersHoldSeats();
        simultaneousRequests();
        failedAndStaleReservations();
        zeroIsUnlimited();
        System.out.println("SessionManagerTest ok");
    }

    private static void idlePlayersHoldSeats() {
        var manager = new SessionManager();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        var first = manager.reserve(a, 2);
        manager.finish(first, true);
        manager.finish(manager.reserve(b, 2), true);
        check(manager.reserve(c, 2) == null, "idle A and B still hold both seats");
        var followup = manager.reserve(a, 2);
        check(followup == first, "A can reuse their seat at capacity");
        manager.finish(followup, false);
        check(manager.reserve(c, 2) == null, "rejected follow-up keeps A's seat");

        manager.close(a);
        manager.close(a);
        manager.finish(manager.reserve(c, 2), true);
        check(manager.reserve(a, 2) == null, "returning A needs a free seat");

        manager.shutdown();
        check(!manager.isCurrent(first), "shutdown invalidates old seats");
        check(manager.reserve(a, 2) != null && manager.reserve(b, 2) != null,
                "both seats are available after shutdown");
    }

    private static void simultaneousRequests() throws Exception {
        var manager = new SessionManager();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        var same = race(() -> manager.reserve(a, 2), () -> manager.reserve(a, 2));
        check(same[0] != null && same[0] == same[1], "simultaneous A requests share a seat");
        manager.finish(same[0], false);
        var finalSeat = race(() -> manager.reserve(b, 2), () -> manager.reserve(c, 2));
        check((finalSeat[0] == null) != (finalSeat[1] == null), "exactly one gets the last seat");
        manager.finish(same[1], true);
        check(manager.reserve(finalSeat[0] == null ? b : c, 2) == null,
                "failed A request does not release the successful request's seat");
    }

    private static SessionManager.Seat[] race(Callable<SessionManager.Seat> a,
                                               Callable<SessionManager.Seat> b) throws Exception {
        try (var executor = Executors.newFixedThreadPool(2)) {
            var ready = new CountDownLatch(2);
            var go = new CountDownLatch(1);
            var first = executor.submit(() -> reserveTogether(a, ready, go));
            var second = executor.submit(() -> reserveTogether(b, ready, go));
            check(ready.await(5, TimeUnit.SECONDS), "both contenders are ready");
            go.countDown();
            return new SessionManager.Seat[] {first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)};
        }
    }

    private static SessionManager.Seat reserveTogether(Callable<SessionManager.Seat> attempt,
                                                       CountDownLatch ready, CountDownLatch go) throws Exception {
        ready.countDown();
        check(go.await(5, TimeUnit.SECONDS), "contenders released");
        return attempt.call();
    }

    private static void failedAndStaleReservations() {
        var manager = new SessionManager();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var failed = manager.reserve(a, 1);
        manager.finish(failed, false);
        check(manager.reserve(b, 1) != null, "failed setup returns the only seat");
        manager.close(b);

        var pending = manager.reserve(a, 1);
        manager.close(a);
        var rejoined = manager.reserve(a, 1);
        check(!manager.isCurrent(pending) && manager.isCurrent(rejoined), "rejoin gets a new seat");
        manager.finish(pending, false);
        check(manager.reserve(b, 1) == null, "old failure cannot release a rejoined player's seat");

        manager.shutdown();
        var restarted = manager.reserve(a, 1);
        manager.finish(rejoined, false);
        check(manager.isCurrent(restarted), "old failure cannot release a seat after restart");
    }

    private static void zeroIsUnlimited() {
        var manager = new SessionManager();
        for (int i = 0; i < 12; i++) {
            var seat = manager.reserve(UUID.randomUUID(), 0);
            check(seat != null, "zero allows additional players");
            manager.finish(seat, true);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
