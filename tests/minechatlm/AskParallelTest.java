package minechatlm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import minechatlm.locate.ShadowWorld;
import minechatlm.locate.StructureService;
import minechatlm.net.AiS2C;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;

public final class AskParallelTest {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        var stdout = System.out;
        var stderr = System.err;
        Bootstrap.bootStrap();
        System.setOut(stdout);
        System.setErr(stderr);
        Path tmp = Files.createTempDirectory("ask-parallel-");
        try {
            AiConfig.loadAt(tmp);
            SessionStore.load();
            ConversationStore.resetCache();
            KnowledgeBase.setIndexForTests(new KnowledgeIndex());
            StructureService.useLocal(ShadowWorld.create(20261130L, List.of()), () -> 0, "");
            AiConfig cfg = AiConfig.get();
            cfg.backend = "claude";
            cfg.cliPath = fakeCli(tmp).toString();
            cfg.maxSessions = 2;
            cfg.cooldownSeconds = 0;
            cfg.dailyCap = 0;
            parallelTurns(cfg.workDir());
            restartDuringAdmission(cfg);
            captureFailure(cfg);
        } finally {
            AskService.shutdown();
            ConversationStore.flushDisk();
            StructureService.clear();
            try (var paths = Files.walk(tmp)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("AskParallelTest ok");
    }

    private static void parallelTurns(Path work) throws Exception {
        Peer a = new Peer(-7, "minecraft:overworld");
        Peer b = new Peer(41, "minecraft:the_nether");
        Peer c = new Peer(19, "minecraft:overworld");
        ask(a, "AFirst", 1);
        JsonObject first = turn(work, "AFirst");
        ask(a, "ASecond", 2);
        ask(b, "BFirst", 3);
        JsonObject other = turn(work, "BFirst");
        position(first, a);
        position(other, b);
        check(!first.get("key").equals(other.get("key")), "parallel turns have separate MCP keys");
        check(!Files.exists(work.resolve("ASecond.json")), "A's second turn cannot start ahead of its first");
        release(work, "BFirst");
        b.expect(AiS2C.REPLY, 3, "BFirst");
        check(a.responses.isEmpty(), "B completed before A was released");
        check(!a.status.contains("\"queue\"") && !AskService.statusOf(a).contains("佇列中"), "status omits global queue");
        release(work, "AFirst");
        a.expect(AiS2C.REPLY, 1, "AFirst");
        JsonObject second = turn(work, "ASecond");
        check(first.get("pid").equals(second.get("pid")), "A's second turn reused its resident");
        release(work, "ASecond");
        a.expect(AiS2C.REPLY, 2, "ASecond");
        await(() -> AskService.queueSize() == 0, "turns drained");

        CliResident.reapOnce(System.currentTimeMillis() + CliResident.IDLE_MS + 1);
        check(CliResident.liveCount() == 0, "idle CLI processes were reaped");
        ask(c, "Denied", 4);
        c.expect(AiS2C.ERROR, 4, "名額已滿");
        release(work, "BAfterReap");
        ask(b, "BAfterReap", 5);
        b.expect(AiS2C.REPLY, 5, "BAfterReap");
        JsonObject resumed = turn(work, "BAfterReap");
        check(!other.get("pid").equals(resumed.get("pid")) && resumed.get("loaded").getAsBoolean(),
                "B resumed its CLI session in a new process");

        ask(a, "BeforeClear", 6);
        JsonObject retired = turn(work, "BeforeClear");
        AskService.clearConversation(a);
        a.expect(AiS2C.ERROR, 6, "這段對話已結束");
        ask(a, "AfterClear", 7);
        JsonObject replacement = turn(work, "AfterClear");
        check(!retired.get("key").equals(replacement.get("key")), "replacement pipeline has its own key");
        position(replacement, a);
        release(work, "AfterClear");
        a.expect(AiS2C.REPLY, 7, "AfterClear");
        check(ConversationStore.get(a.uuid()).size() == 2, "retired pipeline did not append to cleared history");
        AskService.shutdown();
    }

    private static void restartDuringAdmission(AiConfig cfg) throws Exception {
        cfg.maxSessions = 1;
        Peer a = new Peer(12, "minecraft:overworld");
        Peer stale = new Peer(18, "minecraft:overworld");
        var oldWorker = new AtomicReference<Thread>();
        var releaseOldWorker = new CountDownLatch(1);
        AskService.RawImage raw = new AskService.RawImage(new byte[0], "image/png", cfg.workDir().resolve("discarded"));
        AskService.RawImage.joinObserver = ignored -> {
            oldWorker.set(Thread.currentThread());
            awaitUninterruptibly(releaseOldWorker);
            throw new IllegalStateException("old worker released after restart");
        };
        try {
            AskService.ask(a, "OldWorker", List.of(), List.of(raw), 10, false, "");
            await(() -> oldWorker.get() != null, "old worker is blocked");
            var captured = new CountDownLatch(1);
            var releaseCapture = new CountDownLatch(1);
            a.capture = () -> {
                captured.countDown();
                awaitUninterruptibly(releaseCapture);
                return null;
            };
            var failure = new AtomicReference<Throwable>();
            Thread oldAdmission = Thread.ofPlatform().unstarted(() -> {
                try { ask(a, "OldAdmission", 11); }
                catch (Throwable t) { failure.set(t); }
            });
            oldAdmission.setDaemon(true);
            oldAdmission.start();
            try {
                check(captured.await(10, TimeUnit.SECONDS), "second ask is inside capture");
                AskService.shutdown();
                ConversationStore.flushDisk();
                ConversationStore.resetCache();
                ConversationStore.clear(a.uuid());
                SessionStore.load();
                AskService.start();
                a.capture = a::location;
                ask(a, "NewEpoch", 12);
                turn(cfg.workDir(), "NewEpoch");
            } finally {
                releaseCapture.countDown();
                releaseOldWorker.countDown();
            }
            oldAdmission.join(10_000);
            oldWorker.get().join(10_000);
            check(!oldAdmission.isAlive() && !oldWorker.get().isAlive() && failure.get() == null, "both old tasks exited");
            check(AskService.queueSize() == 1, "only the new turn is pending");
            check(AskService.compactConversation(a).contains("還有提問在處理"), "old completion kept the new busy hold");
            ask(stale, "NoSeat", 13);
            stale.expect(AiS2C.ERROR, 13, "名額已滿");
            check(a.responses.isEmpty(), "old tasks did not send final replies");
            release(cfg.workDir(), "NewEpoch");
            a.expect(AiS2C.REPLY, 12, "NewEpoch");
            await(() -> AskService.queueSize() == 0, "new turn drained");
            var history = ConversationStore.get(a.uuid());
            check(history.size() == 2 && history.getFirst().text.equals("NewEpoch"), "only the new turn wrote to new history");
            check(!Files.exists(cfg.workDir().resolve("OldAdmission.json")), "old admission did not reach CLI");
        } finally {
            releaseOldWorker.countDown();
            AskService.RawImage.joinObserver = null;
        }
        AskService.shutdown();
    }

    private static void captureFailure(AiConfig cfg) throws Exception {
        cfg.cooldownSeconds = 60;
        Peer a = new Peer(6, "minecraft:overworld");
        PlayerSession session = SessionStore.get(a.uuid(), a.name());
        session.grokSessionId = "saved-session";
        a.capture = () -> { throw new IllegalStateException("capture failure"); };
        AskService.RawImage raw = new AskService.RawImage(new byte[0], "image/png", cfg.workDir().resolve("unused"));
        try {
            AskService.ask(a, "BadCapture", List.of(), List.of(raw), 20, false, "");
            throw new AssertionError("capture should throw");
        } catch (IllegalStateException expected) {
            check(expected.getMessage().equals("capture failure"), "capture propagated its error");
        }
        check(session.asksToday == 0 && session.imagesToday == 0 && session.lastAskEpochMs == 0,
                "capture failure left counters and cooldown unchanged");
        check(AskService.queueSize() == 0 && ConversationStore.get(a.uuid()).isEmpty(), "failed capture cleared its busy hold");
        check(AskService.compactConversation(a).equals("正在 compact…"), "failed capture did not block compact");
        Peer b = new Peer(8, "minecraft:overworld");
        release(cfg.workDir(), "CaptureRecovered");
        ask(b, "CaptureRecovered", 21);
        b.expect(AiS2C.REPLY, 21, "CaptureRecovered");
    }

    private static Path fakeCli(Path tmp) throws Exception {
        Path cli = Files.writeString(tmp.resolve("claude"), """
                #!/usr/bin/env python3
                import json, os, sys, time, uuid
                from pathlib import Path

                if "--help" in sys.argv:
                    print("acp")
                    sys.exit()

                loaded = False
                for line in sys.stdin:
                    message = json.loads(line)
                    if "id" not in message:
                        continue
                    method = message["method"]
                    params = message["params"]
                    result = {}
                    if method in ("session/new", "session/load"):
                        key = next(e["value"] for e in params["mcpServers"][0]["env"]
                                   if e["name"] == "MINE_CHAT_LM_ASK_ID")
                        loaded = method == "session/load"
                        result = {"sessionId": params["sessionId"] if loaded else str(uuid.uuid4())}
                    elif method == "session/prompt":
                        prompt = params["prompt"][0]["text"]
                        name = prompt.split("【玩家這次的問題】\\n", 1)[1].splitlines()[0]
                        transfer = Path(name + ".tmp")
                        transfer.write_text(json.dumps(dict(key=key, pid=os.getpid(), loaded=loaded)))
                        transfer.rename(name + ".json")
                        deadline = time.monotonic() + 18
                        while not Path(name + ".done").exists():
                            if time.monotonic() >= deadline:
                                raise TimeoutError(name)
                            time.sleep(0.02)
                        result = {"text": name, "stopReason": "end_turn"}
                    print(json.dumps(dict(jsonrpc="2.0", id=message["id"], result=result)), flush=True)
                """);
        check(cli.toFile().setExecutable(true), "fake CLI is executable");
        return cli;
    }

    private static void ask(Peer peer, String question, int id) {
        AskService.ask(peer, question, List.of(), id, false, "");
    }

    private static JsonObject turn(Path work, String name) throws Exception {
        Path path = work.resolve(name + ".json");
        await(() -> Files.isRegularFile(path), "CLI entered " + name);
        return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
    }

    private static void release(Path work, String name) throws Exception {
        Files.writeString(work.resolve(name + ".done"), "");
    }

    private static void position(JsonObject turn, Peer peer) {
        var args = new JsonObject();
        args.addProperty("y", "underground");
        JsonObject pos = KbTools.dispatch("world_info", args, turn.get("key").getAsString());
        check(pos.get("ok").getAsBoolean() && pos.get("dimension").getAsString().equals(peer.dimension)
                && pos.get("x").getAsInt() == peer.x && pos.get("y").getAsInt() == 39
                && pos.get("z").getAsInt() == -2 * peer.x, "tool resolved this player's position: " + pos);
    }

    private static void await(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        check(condition.getAsBoolean(), message);
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    check(latch.await(18, TimeUnit.SECONDS), "timed out waiting for test release");
                    return;
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class Peer implements AiPeer {
        private final UUID id = UUID.randomUUID();
        private final int x;
        private final String dimension;
        private final LinkedBlockingQueue<AiS2C> responses = new LinkedBlockingQueue<>();
        private volatile Supplier<GameContext> capture = this::location;
        private volatile String status = "";

        Peer(int x, String dimension) { this.x = x; this.dimension = dimension; }
        @Override public UUID uuid() { return id; }
        @Override public String name() { return id.toString(); }
        @Override public boolean allowed() { return true; }
        @Override public String denyMessage() { return ""; }
        @Override public boolean canEdit() { return false; }
        @Override public boolean local() { return false; }
        @Override public boolean integrated() { return false; }
        @Override public void runMain(Runnable task) { task.run(); }
        @Override public GameContext capture() { return capture.get(); }

        GameContext location() {
            GameContext ctx = new GameContext();
            ctx.dimension = dimension;
            ctx.pos = new BlockPos(x, 39, -2 * x);
            return ctx;
        }

        @Override public void send(AiS2C payload) {
            if (payload.kind == AiS2C.STATUS) status = payload.text;
            if (payload.kind == AiS2C.ERROR || payload.kind == AiS2C.REPLY) responses.add(payload);
        }

        void expect(int kind, int id, String text) throws InterruptedException {
            AiS2C payload = responses.poll(8, TimeUnit.SECONDS);
            check(payload != null && payload.kind == kind && payload.requestId == id && payload.text.contains(text),
                    "expected request " + id + " with " + text + ", got " + (payload == null ? "nothing" : payload.text));
        }
    }
}
