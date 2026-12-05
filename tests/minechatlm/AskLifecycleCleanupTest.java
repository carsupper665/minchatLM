package minechatlm;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import minechatlm.net.AiS2C;

public final class AskLifecycleCleanupTest {
    public static void main(String[] args) throws Exception {
        AiConfig.loadAt(Files.createTempDirectory("mine-chat-lm-ask-cleanup"));
        try {
            SessionStore.load();
            ConversationStore.resetCache();
            Whitelist.loadOrCreate();
            KnowledgeBase.setIndexForTests(new KnowledgeIndex());
            AiConfig config = AiConfig.get();
            config.backend = "local";
            config.dailyCap = 0;
            config.cooldownSeconds = 0;
            config.maxSessions = 1;

            testShutdownClearsUnfinishedUploads();
            testWhitelistRemovalReleasesSeat();
        } finally {
            AskService.shutdown();
            ConversationStore.flushDisk();
        }
        System.out.println("AskLifecycleCleanupTest ok");
    }

    private static void testShutdownClearsUnfinishedUploads() {
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        for (UUID player : List.of(first, second)) {
            check(!ImageInbox.put(player, 1, 0, 0, 2, "image/png", new byte[] {1}),
                    "the first chunk leaves an unfinished upload");
        }

        AskService.shutdown();

        for (UUID player : List.of(first, second)) {
            check(!ImageInbox.put(player, 1, 0, 1, 2, "image/png", new byte[] {2}),
                    "shutdown discarded the first chunk even though ASK never arrived");
            ImageInbox.clear(player, 1);
        }
    }

    private static void testWhitelistRemovalReleasesSeat() throws InterruptedException {
        Peer first = new Peer("FirstPlayer", false), second = new Peer("SecondPlayer", false);
        Peer admin = new Peer("Admin", true);
        Whitelist.add(first.uuid(), first.name());
        Whitelist.add(second.uuid(), second.name());
        assertReply(first);
        String history = ConversationStore.historyJson(first.uuid());
        check(history.contains("名額測試"), "the first player has conversation history");

        ask(second);
        AiS2C full = second.responses.poll();
        check(full != null && full.kind == AiS2C.ERROR && full.text.contains("名額已滿"),
                "the first player holds the only seat");

        check("ok".equals(ConfigService.apply(admin, "{\"whitelistRemove\":\"firstplayer\"}")),
                "the settings request succeeds");
        check(!Whitelist.contains(first.uuid()), "the settings request removes the first player");
        assertReply(second);
        check(history.equals(ConversationStore.historyJson(first.uuid())),
                "removal preserves the first player's conversation history");
    }

    private static void ask(Peer player) {
        AskService.ask(player, "名額測試", List.of(), 1, false, "");
    }

    private static void assertReply(Peer player) throws InterruptedException {
        ask(player);
        AiS2C reply = player.responses.poll(5, TimeUnit.SECONDS);
        check(reply != null && reply.kind == AiS2C.REPLY, "an admitted player receives a reply");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record Peer(UUID uuid, String name, boolean canEdit, BlockingQueue<AiS2C> responses) implements AiPeer {
        Peer(String name, boolean canEdit) {
            this(UUID.randomUUID(), name, canEdit, new LinkedBlockingQueue<>());
        }

        @Override public boolean allowed() { return canEdit || Whitelist.contains(uuid); }
        @Override public String denyMessage() { return Whitelist.denyMessage(); }
        @Override public boolean local() { return false; }
        @Override public boolean integrated() { return false; }
        @Override public void runMain(Runnable task) { task.run(); }
        @Override public GameContext capture() { return null; }
        @Override public void send(AiS2C payload) {
            if (payload.kind == AiS2C.ERROR || payload.kind == AiS2C.REPLY) responses.add(payload);
        }
    }
}
