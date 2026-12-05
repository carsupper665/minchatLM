package minechatlm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import minechatlm.net.AiS2C;

public final class AskResumeRecoveryTest {
    private static final String OLD_ID = "expired-session";
    private static final String NEW_ID = "fresh-session";
    private static final String OLD_ANSWER = "先前回答的代號是松果七。";

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("ask-resume-recovery-");
        try {
            AiConfig.loadAt(tmp.resolve("config"));
            net.minecraft.SharedConstants.tryDetectVersion();
            AiConfig cfg = AiConfig.get();
            cfg.backend = "grok";
            cfg.cooldownSeconds = 0;
            cfg.dailyCap = 0;
            cfg.serverAiEnabled = true;
            Path cli = Files.writeString(tmp.resolve("grok"), """
                    #!/usr/bin/env python3
                    import json, sys
                    from pathlib import Path

                    args = sys.argv[1:]
                    if "--help" in args:
                        sys.exit()
                    prompt = Path(args[args.index("--prompt-file") + 1]).read_text(encoding="utf-8")
                    resume = args[args.index("--resume") + 1] if "--resume" in args else ""
                    with open("recovery-log.jsonl", "a", encoding="utf-8") as log:
                        print(json.dumps({"prompt": prompt, "resume": resume}, ensure_ascii=False), file=log)
                    if prompt == "/compact":
                        if Path("compact-resume-miss").exists():
                            print("session not found", file=sys.stderr)
                            sys.exit(0)
                        sys.exit("native compact failed")
                    if resume == "expired-session":
                        sys.exit("session not found")
                    print(json.dumps({"text": "收到新問題", "sessionId": "fresh-session"}))
                    """);
            check(cli.toFile().setExecutable(true), "mock CLI executable");
            cfg.cliPath = cli.toString();
            KnowledgeBase.setIndexForTests(new KnowledgeIndex());
            recover(false, false);
            recover(true, false);
            Files.createFile(cfg.workDir().resolve("compact-resume-miss"));
            recover(true, true);
        } finally {
            AskService.shutdown();
            ConversationStore.flushDisk();
            try (var paths = Files.walk(tmp)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("AskResumeRecoveryTest ok");
    }

    private static void recover(boolean autoCompact, boolean compactResumeMiss) throws Exception {
        Peer peer = new Peer(UUID.randomUUID(), new LinkedBlockingQueue<>());
        PlayerSession session = SessionStore.get(peer.uuid(), peer.name());
        session.grokSessionId = OLD_ID;
        if (autoCompact) session.tokensUsed = AiConfig.get().compactThresholdTokens();
        ConversationStore.add(peer.uuid(), "user", "請記住代號松果七。", List.of(), "");
        ConversationStore.add(peer.uuid(), "assistant", OLD_ANSWER, List.of(), "");
        SessionStore.save();
        SessionStore.load();

        Path log = AiConfig.get().workDir().resolve("recovery-log.jsonl");
        Files.deleteIfExists(log);
        List<AiS2C> first = ask(peer, 1);
        check(NEW_ID.equals(SessionStore.get(peer.uuid()).grokSessionId), "saved resume id is replaced");
        ask(peer, 2);
        SessionStore.save();
        check(!Files.readString(SessionStore.path()).contains(OLD_ID), "old id is cleared from disk");
        var calls = Files.readAllLines(log).stream()
                .map(line -> com.google.gson.JsonParser.parseString(line).getAsJsonObject()).toList();
        check(calls.getFirst().get("resume").getAsString().equals(OLD_ID), "mock tried the old id");
        if (autoCompact) {
            check(calls.getFirst().get("prompt").getAsString().equals("/compact"), "native compact failed first");
            if (compactResumeMiss) {
                check(calls.size() == 3, "compact's stale id is never retried, even when it exits zero");
            } else {
                check(calls.get(1).get("prompt").getAsString().contains("會話摘要"), "CLI summary also failed");
            }
        }
        var fresh = calls.get(calls.size() - 2);
        check(fresh.get("resume").getAsString().isEmpty(), "first recovered ask starts fresh");
        check(fresh.get("prompt").getAsString().contains(OLD_ANSWER), "new session receives local summary");
        check(calls.getLast().get("resume").getAsString().equals(NEW_ID), "next ask resumes only the new id");
        check(ConversationStore.historyJson(peer.uuid()).contains(OLD_ANSWER), "old history is still available");
        check(first.stream().anyMatch(p -> p.kind == AiS2C.INFO && p.text.contains("已開新 session")
                        && p.text.contains("帶入摘要") && (!autoCompact || p.text.contains("compact 失敗"))),
                "player sees why the session changed (autoCompact=" + autoCompact + ")");
    }

    private static List<AiS2C> ask(Peer peer, int id) throws Exception {
        AskService.ask(peer, "第 " + id + " 則新問題", List.of(), id, false, "");
        List<AiS2C> packets = new ArrayList<>();
        while (true) {
            AiS2C packet = peer.packets().poll(5, TimeUnit.SECONDS);
            check(packet != null, "ask receives a response");
            packets.add(packet);
            if (packet.requestId == id && (packet.kind == AiS2C.REPLY || packet.kind == AiS2C.ERROR)) {
                check(packet.kind == AiS2C.REPLY && packet.text.equals("收到新問題"), "normal reply: " + packet.text);
                return packets;
            }
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record Peer(UUID uuid, LinkedBlockingQueue<AiS2C> packets) implements AiPeer {
        @Override public String name() { return "RecoveryPlayer"; }
        @Override public boolean allowed() { return true; }
        @Override public String denyMessage() { return ""; }
        @Override public boolean canEdit() { return false; }
        @Override public boolean local() { return false; }
        @Override public boolean integrated() { return false; }
        @Override public void runMain(Runnable task) { task.run(); }
        @Override public void send(AiS2C payload) { packets.add(payload); }
        @Override public GameContext capture() { return null; }
    }
}
