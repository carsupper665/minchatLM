package minechatlm;

import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One player's current conversation. Commands run in order on its own worker. */
final class PlayerPipeline {
    final Object admission = new Object();
    private final UUID player;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("mine-chat-lm-worker").factory());
    private volatile int pendingCount;
    private final LinkedHashSet<Runnable> pendingAsks = new LinkedHashSet<>();
    private boolean compacting;
    private volatile boolean closed;
    private CliResolver.Resolved cli;
    private CliProvider conversation;

    PlayerPipeline(UUID player) { this.player = player; }

    boolean isClosed() { return closed; }

    int pendingCount() { return pendingCount; }

    void execute(Runnable task) { worker.execute(task); }

    synchronized boolean beginAsk(Runnable cancel) {
        if (closed || compacting) return false;
        pendingAsks.add(cancel);
        pendingCount = pendingAsks.size();
        return true;
    }

    synchronized void endAsk(Runnable cancel) {
        pendingAsks.remove(cancel);
        pendingCount = pendingAsks.size();
    }

    synchronized void finishAsk(Runnable cancel, Runnable reply) {
        if (pendingAsks.remove(cancel)) {
            try { reply.run(); }
            finally { pendingCount = pendingAsks.size(); }
        }
    }

    synchronized String beginCompact() {
        if (compacting) return "正在 compact，請等它結束。";
        if (!pendingAsks.isEmpty()) return "目前還有提問在處理，請等它結束再 compact。";
        compacting = true;
        return "";
    }

    synchronized void endCompact() { compacting = false; }

    synchronized boolean hasLiveConversation() {
        return conversation != null && conversation.isLive();
    }

    synchronized CliProvider conversation(CliResolver.Resolved resolved) {
        if (closed) return null;
        if (conversation == null || cli.viaWsl != resolved.viaWsl || !cli.invoke.equals(resolved.invoke)) {
            if (conversation != null) conversation.close();
            cli = resolved;
            conversation = CliProvider.open(resolved, player);
        }
        return conversation;
    }

    synchronized void whileOpen(Runnable action) {
        if (!closed) action.run();
    }

    synchronized void close(boolean notify) {
        closed = true;
        worker.shutdownNow();
        if (conversation != null) conversation.close();
        if (notify) pendingAsks.forEach(Runnable::run);
        pendingAsks.clear();
        pendingCount = 0;
    }
}
