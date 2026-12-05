package minechatlm;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import minechatlm.locate.ShadowWorld;
import minechatlm.locate.StructureService;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;

public final class AskLocationTest {
    private static final String OVERWORLD = "minecraft:overworld";
    private static final String NETHER = "minecraft:the_nether";
    private static final String TOOL = "world_info";

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("ask-location-");
        try {
            AiConfig.loadAt(tmp.resolve("config"));
            SharedConstants.tryDetectVersion();
            var stdout = System.out;
            var stderr = System.err;
            Bootstrap.bootStrap();
            System.setOut(stdout);
            System.setErr(stderr);
            StructureService.useLocal(ShadowWorld.create(20261130L, List.of()), () -> 0, "");
            try {
                cliTurns(tmp);
            } finally {
                StructureService.clear();
            }
        } finally {
            CliResident.shutdown();
            try (var paths = Files.walk(tmp)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("AskLocationTest ok");
    }

    private static void cliTurns(Path tmp) throws Exception {
        var oneShot = Files.writeString(tmp.resolve("grok"), """
                #!/usr/bin/env python3
                import json, os, runpy, sys, time
                from pathlib import Path
                from urllib import request

                kind = Path(sys.argv[0]).name
                if "--help" in sys.argv:
                    print({"grok-acp": "stdio", "claude": "acp"}.get(kind, ""))
                    sys.exit()

                # Intercept only the HTTP transport. Run the shipped proxy with the CLI's MCP env.
                proxy = runpy.run_path("mine-chat-lm-kb-mcp")
                assert all("ask_id" not in t["inputSchema"]["properties"] for t in proxy["TOOLS"])
                world_info = next(t for t in proxy["TOOLS"] if t["name"] == "world_info")
                assert not world_info["inputSchema"].get("required")

                class Response:
                    def __enter__(self): return self
                    def __exit__(self, *args): pass
                    def read(self): return self.body

                def capture(req, timeout):
                    response = Response()
                    response.body = json.dumps({
                        "header": req.get_header("X-mine-chat-lm-ask", ""),
                        "args": json.loads(req.data),
                        "pid": os.getpid(),
                    }).encode()
                    return response
                request.urlopen = capture

                def tool():
                    os.environ["MINE_CHAT_LM_KB_ENDPOINT"] = "http://test.invalid"
                    return proxy["call"]("world_info", {"y": "underground"})

                if kind == "grok":
                    prompt = Path(sys.argv[sys.argv.index("--prompt-file") + 1]).read_text(encoding="utf-8")
                    with open("one-shot.jsonl", "a", encoding="utf-8") as log:
                        print(json.dumps({"prompt": prompt, "header": os.environ.get("MINE_CHAT_LM_ASK_ID", "")}), file=log)
                    if prompt in ("failure", "/compact"):
                        sys.exit(1)
                    print(json.dumps({"text": json.dumps(tool()), "sessionId": "one-shot"}))
                    sys.exit()

                def send(**msg):
                    print(json.dumps(dict(jsonrpc="2.0", **msg)), flush=True)

                def turn(prompt):
                    if not prompt.startswith("turn-") or not prompt[5:].isalnum():
                        raise ValueError("unexpected text in prompt")
                    call = tool()
                    signal = Path(prompt + ".json")
                    temp = signal.with_suffix(".tmp")
                    temp.write_text(json.dumps(call))
                    temp.rename(signal)
                    deadline = time.monotonic() + 15
                    while not signal.with_suffix(".done").exists():
                        if time.monotonic() > deadline:
                            raise TimeoutError(prompt)
                        time.sleep(0.02)
                    return json.dumps(call)

                is_codex = kind == "codex"
                if is_codex:
                    for arg in sys.argv:
                        prefix = "mcp_servers.mine_chat_lm_kb.env.MINE_CHAT_LM_ASK_ID="
                        if arg.startswith(prefix):
                            os.environ["MINE_CHAT_LM_ASK_ID"] = json.loads(arg[len(prefix):])

                for line in sys.stdin:
                    message = json.loads(line)
                    if "id" not in message: continue
                    method = message["method"]
                    params = message["params"]
                    result = {}
                    if method in ("session/new", "session/load"):
                        for entry in params["mcpServers"][0]["env"]:
                            os.environ[entry["name"]] = entry["value"]
                        result = {"sessionId": "resident"}
                    elif method == "session/prompt":
                        prompt = params["prompt"][0]["text"]
                        result = {"text": turn(prompt), "stopReason": "cancelled" if prompt.endswith("failure") else "end_turn"}
                    elif method in ("thread/start", "thread/resume"):
                        result = {"thread": {"id": "resident"}}
                    elif method == "turn/start":
                        thread = params["threadId"]
                        prompt = params["input"][0]["text"]
                        send(method="turn/started", params={"threadId": thread, "turn": {"id": "1"}})
                        answer = turn(prompt)
                        send(method="item/agentMessage/delta", params={"threadId": thread, "turnId": "1", "delta": answer})
                        status = "failed" if prompt.endswith("failure") else "completed"
                        send(method="turn/completed", params={"threadId": thread, "turn": {"id": "1", "status": status}})
                    send(id=message["id"], result=result)
                """);
        check(oneShot.toFile().setExecutable(true), "executable one-shot CLI fixture");
        AiConfig.get().backend = "grok";
        oneShotTurns(oneShot);
        for (var kind : List.of("grok", "claude", "codex")) {
            var cli = Files.copy(oneShot, tmp.resolve(kind.equals("grok") ? "grok-acp" : kind));
            check(cli.toFile().setExecutable(true), "executable resident CLI fixture");
            AiConfig.get().backend = kind;
            residentTurns(cli, kind);
        }
    }

    private static void oneShotTurns(Path cli) throws Exception {
        UUID player = UUID.randomUUID();
        try (var conversation = bind(cli, player)) {
            var first = snapshot(player, OVERWORLD, 17, 65, -123);
            var other = snapshot(UUID.randomUUID(), NETHER, -23, 38, 42);
            ActiveAsk.begin(first);
            ActiveAsk.begin(other);
            try {
                position(query(sent(conversation.ask("one-shot", null, List.of(), null, first.id()))), OVERWORLD, 17, 65, -123);
                rejected(query(sent(conversation.ask("missing", null, List.of(), null))));
                rejected(query(sent(conversation.ask("mismatch", null, List.of(), null, other.id()))));
                check(!conversation.ask("failure", null, List.of(), null, first.id()).ok(), "one-shot failure");

                Path log = AiConfig.get().workDir().resolve("one-shot.jsonl");
                int previous = Files.readAllLines(log).size();
                var compact = conversation.compact("one-shot", "test system prompt", "test seed");
                check(compact.ok() && compact.usedCompactFallback, "compact used summary and new session: " + compact.problem());
                var lines = Files.readAllLines(log);
                check(lines.size() == previous + 3, "recorded compact, summary and seed");
                var entries = lines.subList(previous, lines.size()).stream()
                        .map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
                for (var entry : entries) {
                    var text = entry.get("prompt").getAsString();
                    check(entry.get("header").getAsString().isEmpty() && !text.contains("ask_id") && !text.contains(first.id()),
                            "compact command, summary and seed have no ask identity");
                }
                check(entries.get(1).get("prompt").getAsString().contains("會話摘要")
                        && entries.get(2).get("prompt").getAsString().contains("先前對話摘要"), "recorded compact summary and seed");
            } finally {
                ActiveAsk.end(first);
                ActiveAsk.end(other);
            }
            rejected(query(first.id()));
        }
    }

    private static void residentTurns(Path cli, String kind) throws Exception {
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        try (var conversation = bind(cli, player);
             var parallel = bind(cli, other);
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = snapshot(player, OVERWORLD, 17, 65, -123);
            var second = snapshot(player, NETHER, -23, 38, 42);
            var overlap = snapshot(other, OVERWORLD, 81, 70, -39);
            var work = AiConfig.get().workDir();
            var turn1 = new ResidentTurn(work, kind + "first");
            var turn2 = new ResidentTurn(work, kind + "second");
            var otherTurn = new ResidentTurn(work, kind + "overlap");
            var failTurn = new ResidentTurn(work, kind + "failure");
            var moved = new ResidentTurn(work, kind + "reload");
            // Keep the snapshots registered until the checks finish so idle-key rejection tests the slot cleanup.
            ActiveAsk.begin(first);
            ActiveAsk.begin(second);
            ActiveAsk.begin(overlap);
            try {
                var firstResult = workers.submit(() -> turn1.ask(conversation, first, null));
                var call1 = turn1.call();
                String key = header(call1);
                check(key.startsWith("slot:"), kind + " MCP environment has a slot key");
                position(query(call1), OVERWORLD, 17, 65, -123);
                turn1.release();
                String session = session(firstResult.get(5, TimeUnit.SECONDS));
                rejected(query(key));
                ActiveAsk.end(first);

                var secondResult = workers.submit(() -> turn2.ask(conversation, second, session));
                var call2 = turn2.call();
                var otherResult = workers.submit(() -> otherTurn.ask(parallel, overlap, null));
                var otherCall = otherTurn.call();
                check(key.equals(header(call2)) && call1.get("pid").equals(call2.get("pid")), kind + " reuses its CLI and key in turn two");
                check(!key.equals(header(otherCall)), kind + " players use distinct keys");
                position(query(call2), NETHER, -23, 38, 42);
                position(query(otherCall), OVERWORLD, 81, 70, -39);
                rejected(query(""));
                rejected(query(first.id()));
                rejected(query("slot:" + UUID.randomUUID()));
                rejected(query(UUID.randomUUID().toString()));
                turn2.release();
                session(secondResult.get(5, TimeUnit.SECONDS));
                rejected(query(key));
                position(query(otherCall), OVERWORLD, 81, 70, -39);
                otherTurn.release();
                session(otherResult.get(5, TimeUnit.SECONDS));

                var failure = workers.submit(() -> failTurn.ask(conversation, second, session));
                position(query(failTurn.call()), NETHER, -23, 38, 42);
                failTurn.release();
                check(!failure.get(5, TimeUnit.SECONDS).ok(), kind + " resident failure");
                rejected(query(key));

                // ACP load gets a new session key even when the same process handles the load.
                // Codex keeps its key on thread changes and gets a new one when the process is replaced.
                if (kind.equals("codex")) CliResident.end(player);
                var reload = workers.submit(() -> moved.ask(conversation, second, "reloaded"));
                var reloaded = moved.call();
                check(!key.equals(header(reloaded)), kind + " reload rotated the MCP key");
                rejected(query(key));
                position(query(reloaded), NETHER, -23, 38, 42);
                moved.release();
                session(reload.get(5, TimeUnit.SECONDS));
                rejected(query(header(reloaded)));
            } finally {
                ActiveAsk.end(first);
                ActiveAsk.end(second);
                ActiveAsk.end(overlap);
                for (var turn : List.of(turn1, turn2, otherTurn, failTurn, moved)) turn.release();
            }
            rejected(query(first.id()));
            rejected(query(second.id()));

            var explicit = new JsonObject();
            explicit.addProperty("x", 4);
            explicit.addProperty("z", 5);
            explicit.addProperty("y", "60");
            position(KbTools.dispatch(TOOL, explicit, ""), OVERWORLD, 4, 60, 5);
        }
    }

    private record ResidentTurn(Path work, String name) {
        CliBackend.Result ask(CliProvider cli, ActiveAsk.Info ask, String resume) {
            return cli.ask("turn-" + name, resume, List.of(), null, ask.id());
        }

        JsonObject call() throws Exception {
            Path signal = work.resolve("turn-" + name + ".json");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(signal) && System.nanoTime() < deadline) Thread.sleep(20);
            check(Files.isRegularFile(signal), "CLI made its proxy call: " + name);
            return JsonParser.parseString(Files.readString(signal)).getAsJsonObject();
        }

        void release() throws Exception {
            Files.writeString(work.resolve("turn-" + name + ".done"), "");
        }
    }

    private static CliProvider bind(Path cli, UUID player) {
        return CliProvider.bind(new CliResolver.Resolved(cli, false, cli.toString()), player);
    }

    private static ActiveAsk.Info snapshot(UUID player, String dim, int x, int y, int z) {
        var ctx = new GameContext();
        ctx.dimension = dim;
        ctx.pos = new BlockPos(x, y, z);
        return ActiveAsk.capture(player, "player", ctx);
    }

    private static String session(CliBackend.Result result) {
        check(result.ok(), result.problem());
        return result.sessionId;
    }

    private static JsonObject sent(CliBackend.Result result) {
        check(result.ok(), result.problem());
        return JsonParser.parseString(result.text).getAsJsonObject();
    }

    private static String header(JsonObject call) {
        return call.get("header").getAsString();
    }

    private static JsonObject query(JsonObject call) {
        return KbTools.dispatch(TOOL, call.getAsJsonObject("args"), header(call));
    }

    private static JsonObject query(String header) {
        var args = new JsonObject();
        args.addProperty("y", "underground");
        return KbTools.dispatch(TOOL, args, header);
    }

    private static void position(JsonObject out, String dim, int x, int y, int z) {
        check(out.get("ok").getAsBoolean() && dim.equals(out.get("dimension").getAsString())
                && x == out.get("x").getAsInt() && y == out.get("y").getAsInt() && z == out.get("z").getAsInt(),
                "expected " + dim + " at " + x + "," + y + "," + z + ", got " + out);
    }

    private static void rejected(JsonObject out) {
        check(!out.get("ok").getAsBoolean() && !out.has("x") && !out.has("z"), "no implicit position: " + out);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
