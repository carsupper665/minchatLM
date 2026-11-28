package lunchtime.ai;

import java.util.UUID;
import lunchtime.ai.net.AiS2C;

/**
 * Who the AI brain is talking to. {@link ServerPeer} wraps an online ServerPlayer
 * (dedicated / integrated server); the client-side local brain (2.6.0 本地模式)
 * supplies its own peer that delivers payloads straight into the client UI.
 */
public interface AiPeer {
    UUID uuid();

    String name();

    /** Deliver one payload to this peer's UI. Safe to call from any thread. */
    void send(AiS2C payload);

    boolean allowed();

    String denyMessage();

    boolean canEdit();

    /** true for the client-side local brain. */
    boolean local();

    /** Whether the brain runs inside a singleplayer/LAN host (integrated server). */
    boolean integrated();

    /** Run on the game main thread that owns this peer. */
    void runMain(Runnable task);

    /** Must be called on the main thread. */
    GameContext capture();

    default void chatInfo(String text) {}

    default void chatAnswer(String text) {}

    default void chatError(String text) {}
}
