package minechatlm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import minechatlm.net.AiS2C;
import net.minecraft.SharedConstants;

public final class PlayerPipelineTest {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Path tmp = Files.createTempDirectory("mine-chat-lm-pipeline");
        try {
            AiConfig.loadAt(tmp.resolve("config"));
            SessionStore.load();
            ConversationStore.resetCache();
            KnowledgeBase.setIndexForTests(new KnowledgeIndex());
            Path mock = Path.of(System.getProperty("minechatlm.root", "."), "scripts/mock-claude").toAbsolutePath();
            Path cli = Files.writeString(tmp.resolve("slow-claude"), """
                    #!/bin/sh
                    case "$*" in
                      *"固定慢回覆"*)
                        touch slow-started
                        while [ ! -e slow-release ]; do sleep 0.02; done
                        printf '%%s\n' '{"type":"result","result":"舊回覆","session_id":"obsolete-session"}'
                        exit 0 ;;
                    esac
                    exec '%s' "$@"
                    """.formatted(mock.toString().replace("'", "'\"'\"'")));
            check(cli.toFile().setExecutable(true), "make mock wrapper executable");
            AiConfig cfg = AiConfig.get();
            cfg.backend = "claude";
            cfg.cliPath = cli.toString();
            cfg.cooldownSeconds = 0;
            cfg.maxSessions = 1;
            exercise(cfg);
        } finally {
            AskService.shutdown();
            ConversationStore.flushDisk();
            try (var paths = Files.walk(tmp)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("PlayerPipelineTest ok");
    }

    private static void exercise(AiConfig cfg) throws Exception {
        Peer f7 = new Peer(UUID.randomUUID()), command = new Peer(f7.uuid());
        ask(f7, "F7 第一問", 1, false);
        f7.expect(AiS2C.REPLY, 1);
        idle();
        PlayerSession session = SessionStore.get(f7.uuid());
        String old = session.grokSessionId;
        check(session.hasGrokSession(), "F7 created a CLI session");

        ask(command, "指令第二問", 2, true);
        command.expect(AiS2C.REPLY, 2);
        idle();
        check(old.equals(session.grokSessionId), "chat resumed the F7 session");
        check(ConversationStore.get(f7.uuid()).size() == 4, "both entrances write the same history");

        ask(f7, "固定慢回覆", 3, false);
        Path work = cfg.workDir();
        try {
            await(() -> Files.isRegularFile(work.resolve("slow-started")), "old CLI started");
            check(AskService.compactConversation(command).contains("還有提問在處理"), "compact waits for an ask");
            AskService.clearConversation(command);
            check(f7.expect(AiS2C.ERROR, 3).text.contains("這段對話已結束"), "old request got an ordinary error");
            check(!session.hasGrokSession(), "new reset the resume ID while the old reply was blocked");
            Peer newcomer = new Peer(UUID.randomUUID());
            ask(newcomer, "第二位玩家", 4, false);
            check(newcomer.expect(AiS2C.ERROR, 4).text.contains("名額已滿"), "new kept the existing seat");
            ask(command, "切換後第一問", 5, true);
        } finally {
            Files.writeString(work.resolve("slow-release"), "");
        }
        command.expect(AiS2C.REPLY, 5);
        idle();
        check(session.hasGrokSession() && !old.equals(session.grokSessionId)
                && !"obsolete-session".equals(session.grokSessionId), "new turn has its own resume ID");
        var history = ConversationStore.get(f7.uuid());
        check(history.size() == 2 && history.getFirst().text.equals("切換後第一問"), "late result did not write into new history");
        check(f7.responses.isEmpty(), "late success was not delivered to F7");

        check(AskService.undoClear(f7).contains("已復原"), "undo restores the snapshot");
        check(ConversationStore.get(f7.uuid()).getFirst().text.equals("F7 第一問"), "undo restored the shared history");
        check(AskService.undoClear(f7).contains("沒有可復原"), "undo consumes the snapshot");

        // Trigger an exception on the worker before starting the CLI.
        String beforeFailure = session.grokSessionId;
        AskService.RawImage raw = new AskService.RawImage(new byte[0], "image/png", work.resolve("broken"));
        AskService.RawImage.joinObserver = parts -> { throw new IllegalStateException("固定工作例外"); };
        try {
            AskService.ask(f7, "例外提問", List.of(), List.of(raw), 6, false, "");
            check(f7.expect(AiS2C.ERROR, 6).text.contains("固定工作例外"), "worker exception reached the caller");
        } finally {
            AskService.RawImage.joinObserver = null;
        }
        ask(command, "例外後繼續", 7, true);
        command.expect(AiS2C.REPLY, 7);
        idle();
        check(beforeFailure.equals(session.grokSessionId), "a worker exception did not discard the current session");

        // /ai close and undo while a slow reply is in flight: the caller still hears back, nothing late is written.
        Files.deleteIfExists(work.resolve("slow-release"));
        Files.deleteIfExists(work.resolve("slow-started"));
        ask(f7, "固定慢回覆", 8, false);
        try {
            await(() -> Files.isRegularFile(work.resolve("slow-started")), "slow CLI started before close");
            AskService.closeSession(f7.uuid());
            check(f7.expect(AiS2C.ERROR, 8).text.contains("這段對話已結束"), "close answers the in-flight ask");
        } finally {
            Files.writeString(work.resolve("slow-release"), "");
        }
        idle();
        int kept = ConversationStore.get(f7.uuid()).size();
        AskService.clearConversation(command);
        Files.deleteIfExists(work.resolve("slow-release"));
        Files.deleteIfExists(work.resolve("slow-started"));
        ask(f7, "固定慢回覆", 9, false);
        try {
            await(() -> Files.isRegularFile(work.resolve("slow-started")), "slow CLI started before undo");
            check(AskService.undoClear(f7).contains("已復原"), "undo during an ask restores the snapshot");
            check(f7.expect(AiS2C.ERROR, 9).text.contains("這段對話已結束"), "undo answers the in-flight ask");
        } finally {
            Files.writeString(work.resolve("slow-release"), "");
        }
        idle();
        check(ConversationStore.get(f7.uuid()).size() == kept && !"obsolete-session".equals(session.grokSessionId),
                "the cancelled reply wrote neither history nor resume ID");
    }

    private static void ask(Peer peer, String question, int id, boolean chat) {
        AskService.ask(peer, question, List.of(), id, chat, "");
    }

    private static void idle() throws InterruptedException {
        await(() -> AskService.queueSize() == 0, "worker returned to idle");
    }

    private static void await(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        check(condition.getAsBoolean(), message);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record Peer(UUID uuid, BlockingQueue<AiS2C> responses) implements AiPeer {
        Peer(UUID uuid) { this(uuid, new LinkedBlockingQueue<>()); }
        @Override public String name() { return "PipelineTester"; }
        @Override public boolean allowed() { return true; }
        @Override public String denyMessage() { return ""; }
        @Override public boolean canEdit() { return false; }
        @Override public boolean local() { return false; }
        @Override public boolean integrated() { return false; }
        @Override public void runMain(Runnable task) { task.run(); }
        @Override public GameContext capture() { return null; }

        @Override public void send(AiS2C payload) {
            if (payload.kind == AiS2C.ERROR || payload.kind == AiS2C.REPLY) responses.add(payload);
        }

        AiS2C expect(int kind, int requestId) throws InterruptedException {
            AiS2C result = responses.poll(10, TimeUnit.SECONDS);
            check(result != null && result.kind == kind && result.requestId == requestId,
                    "expected kind " + kind + " for request " + requestId + ", got " + result);
            return result;
        }
    }
}
