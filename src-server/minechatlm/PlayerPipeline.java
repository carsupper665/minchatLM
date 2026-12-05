package minechatlm;

import java.util.LinkedHashSet;
import java.util.UUID;

/** One player's current conversation. AskService submits commands in order to its worker. */
final class PlayerPipeline {
    private final UUID player;
    private final LinkedHashSet<Runnable> pendingAsks = new LinkedHashSet<>();
    private boolean compacting;
    private volatile boolean closed;
    private CliResolver.Resolved cli;
    private CliProvider conversation;

    PlayerPipeline(UUID player) { this.player = player; }

    boolean isClosed() { return closed; }

    synchronized boolean isCompacting() { return compacting; }
    synchronized void beginAsk(Runnable cancel) { pendingAsks.add(cancel); }
    synchronized void endAsk(Runnable cancel) { pendingAsks.remove(cancel); }

    synchronized void finishAsk(Runnable cancel, Runnable reply) {
        if (pendingAsks.remove(cancel)) reply.run();
    }

    synchronized String beginCompact() {
        if (compacting) return "正在 compact，請等它結束。";
        if (!pendingAsks.isEmpty()) return "目前還有提問在處理，請等它結束再 compact。";
        compacting = true;
        return "";
    }

    synchronized void endCompact() { compacting = false; }

    synchronized CliProvider conversation(CliResolver.Resolved resolved) {
        if (closed) return null;
        if (conversation == null || cli.viaWsl != resolved.viaWsl || !cli.invoke.equals(resolved.invoke)) {
            if (conversation != null) conversation.close();
            cli = resolved;
            conversation = CliProvider.bind(resolved, player);
        }
        return conversation;
    }

    synchronized void whileOpen(Runnable action) {
        if (!closed) action.run();
    }

    synchronized void close(boolean notify) {
        closed = true;
        if (conversation != null) conversation.close();
        if (notify) pendingAsks.forEach(Runnable::run);
        pendingAsks.clear();
    }
}
