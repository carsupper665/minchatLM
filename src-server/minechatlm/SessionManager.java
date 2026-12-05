package minechatlm;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** In-memory player seats, independent of persisted history and resident CLI lifetime. */
final class SessionManager {
    private final Map<UUID, Seat> seats = new HashMap<>();

    static final class Seat {
        private final UUID player;
        private int pending;
        private boolean admitted;

        private Seat(UUID player) { this.player = player; }
    }

    /** Each reservation must be finished once, including rejected or failed setup. */
    synchronized Seat reserve(UUID player, int limit) {
        Seat seat = seats.get(player);
        if (seat == null) {
            if (limit > 0 && seats.size() >= limit) return null;
            seat = new Seat(player);
            seats.put(player, seat);
        }
        seat.pending++;
        return seat;
    }

    synchronized void finish(Seat seat, boolean admitted) {
        if (!isCurrent(seat)) return;
        if (admitted) seat.admitted = true;
        if (--seat.pending == 0 && !seat.admitted) seats.remove(seat.player);
    }

    synchronized boolean isCurrent(Seat seat) {
        return seats.get(seat.player) == seat;
    }

    synchronized void close(UUID player) {
        seats.remove(player);
    }

    synchronized void shutdown() {
        seats.clear();
    }
}
