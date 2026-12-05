package minechatlm;

import com.google.gson.Gson;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import minechatlm.net.AiS2C;

public final class AskSessionAdmissionTest {
    public static void main(String[] args) throws Exception {
        check(new Gson().fromJson("{}", AiConfig.class).maxSessions == 0, "old config defaults to unlimited");
        AiConfig.loadAt(Files.createTempDirectory("mine-chat-lm-session-admission"));
        SessionStore.load();
        ConversationStore.resetCache();
        KnowledgeBase.setIndexForTests(new KnowledgeIndex());
        AiConfig cfg = AiConfig.get();
        cfg.backend = "local";
        cfg.dailyCap = 0;
        cfg.cooldownSeconds = 0;
        try {
            testIdleSeatsAndClose(cfg);
            AskService.shutdown();
            testRejectionsReleaseSeat(cfg);
        } finally {
            AskService.shutdown();
            ConversationStore.flushDisk();
        }
        System.out.println("AskSessionAdmissionTest ok");
    }

    private static void testIdleSeatsAndClose(AiConfig cfg) throws Exception {
        cfg.maxSessions = 2;
        Peer a = new Peer(), b = new Peer(), c = new Peer();
        answer(a, false);
        answer(b, true);
        check(AskService.queueSize() == 0, "A and B are idle");
        c.allowed = false;
        check(rejection(c, false).equals("測試白名單拒絕"), "permissions are checked before capacity");
        c.allowed = true;
        check(rejection(c, false).contains("名額已滿"), "F7 receives a full response synchronously");
        check(rejection(c, true).contains("名額已滿") && c.chatError.contains("名額已滿"),
                "chat receives the same full response synchronously");
        check(SessionStore.get(c.uuid()) == null && c.captures == 0 && AskService.queueSize() == 0,
                "full requests never reach accounting, capture or the worker");

        answer(a, true);
        AskService.reset(a);
        answer(a, false);
        String history = ConversationStore.historyJson(a.uuid());
        AskService.closeSession(a.uuid());
        AskService.closeSession(a.uuid());
        check(history.equals(ConversationStore.historyJson(a.uuid())), "close preserves history");
        answer(c, false);
        Peer rejoined = new Peer(a.uuid());
        check(rejection(rejoined, false).contains("名額已滿"), "rejoined A needs a new seat");
        AskService.closeSession(c.uuid());
        answer(rejoined, false);
        check(ConversationStore.historyJson(a.uuid()).contains("容量測試"), "rejoin uses the same history");

        AskService.shutdown();
        AskService.start();
        answer(new Peer(), false);
        answer(new Peer(), true);
    }

    private static void testRejectionsReleaseSeat(AiConfig cfg) throws Exception {
        cfg.maxSessions = 1;
        Peer a = new Peer(), b = new Peer();
        cfg.serverAiEnabled = false;
        check(rejection(a, true).contains("serverAiEnabled=false"), "disabled server also rejects chat asks");
        cfg.serverAiEnabled = true;
        cfg.dailyCap = 1;
        SessionStore.get(a.uuid(), a.name()).asksToday = 1;
        check(rejection(a, false).contains("提問次數已用完"), "quota rejection reaches the usual error");

        b.failCapture = true;
        try {
            ask(b, false);
            throw new AssertionError("capture should throw");
        } catch (IllegalStateException expected) {
            check(expected.getMessage().equals("capture failed"), "expected setup exception");
        }
        answer(new Peer(), false);
        check(rejection(new Peer(), false).contains("名額已滿"), "the single seat is taken");
        Peer local = new Peer();
        local.local = true;
        answer(local, false);
    }

    private static void ask(Peer peer, boolean chat) {
        AskService.ask(peer, "容量測試", List.of(), 1, chat, "");
    }

    private static String rejection(Peer peer, boolean chat) {
        ask(peer, chat);
        AiS2C reply = peer.responses.poll();
        check(reply != null && reply.kind == AiS2C.ERROR && reply.requestId == 1, "immediate error to caller");
        return reply.text;
    }

    private static void answer(Peer peer, boolean chat) throws InterruptedException {
        ask(peer, chat);
        AiS2C reply = peer.responses.poll(5, TimeUnit.SECONDS);
        check(reply != null && reply.kind == AiS2C.REPLY, "accepted ask returns a reply");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (AskService.queueSize() > 0 && System.nanoTime() < deadline) Thread.sleep(5);
        check(AskService.queueSize() == 0, "worker returns to idle");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class Peer implements AiPeer {
        private final UUID id;
        private final BlockingQueue<AiS2C> responses = new LinkedBlockingQueue<>();
        private boolean allowed = true;
        private boolean failCapture;
        private boolean local;
        private int captures;
        private String chatError = "";

        Peer() { this(UUID.randomUUID()); }
        Peer(UUID id) { this.id = id; }

        @Override public UUID uuid() { return id; }
        @Override public String name() { return id.toString(); }
        @Override public boolean allowed() { return allowed; }
        @Override public String denyMessage() { return "測試白名單拒絕"; }
        @Override public boolean canEdit() { return false; }
        @Override public boolean local() { return local; }
        @Override public boolean integrated() { return false; }
        @Override public void runMain(Runnable task) { task.run(); }
        @Override public void chatError(String text) { chatError = text; }

        @Override public void send(AiS2C payload) {
            if (payload.kind == AiS2C.ERROR || payload.kind == AiS2C.REPLY) responses.add(payload);
        }

        @Override public GameContext capture() {
            captures++;
            if (failCapture) throw new IllegalStateException("capture failed");
            return null;
        }
    }
}
