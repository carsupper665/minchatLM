package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import static minechatlm.util.JsonUtil.str;

public final class CodexAppServerTest {
    private static final Path ROOT = Path.of(System.getProperty("minechatlm.root", ".")).toAbsolutePath();
    private static final Path FIXTURES = ROOT.resolve("tests/fixtures/codex-app-server");

    public static void main(String[] args) throws Exception {
        replay("session-lifecycle", "interrupted");
        replay("thread-resume", null);
        replay("turn-failure", "failed");
        replaySuccess((kind, detail) -> false);
        if ("1".equals(System.getenv("MINE_CHAT_LM_CONTRACT"))) contract();
        System.out.println("CodexAppServerTest ok");
    }

    private static List<JsonObject> capture(String fixture) throws Exception {
        try (var lines = Files.lines(FIXTURES.resolve(fixture + ".jsonl"))) {
            return lines.map(s -> JsonParser.parseString(s).getAsJsonObject()).toList();
        }
    }

    static String recordedThread(String fixture) throws Exception {
        for (var entry : capture(fixture)) {
            var result = entry.getAsJsonObject("msg").getAsJsonObject("result");
            if (result != null && result.has("thread")) return result.getAsJsonObject("thread").get("id").getAsString();
        }
        throw new AssertionError("No recorded thread in " + fixture);
    }

    private static void replay(String fixture, String terminalStatus) throws Exception {
        replay(fixture, terminalStatus, (kind, detail) -> false);
    }

    static void replaySuccess(BiPredicate<String, JsonObject> approve) throws Exception {
        replay("turn-success", null, approve);
    }

    private static void replay(String fixture, String terminalStatus, BiPredicate<String, JsonObject> approve) throws Exception {
        List<JsonObject> tape = capture(fixture);
        var notices = new LinkedBlockingQueue<JsonObject>();
        var activeTurn = new AtomicReference<CodexAppServer.Turn>();
        var approvals = new ArrayList<Approval>();
        var turns = new ArrayList<CodexAppServer.Turn>();
        var progress = new Progress();
        var builder = new ProcessBuilder(ROOT.resolve("scripts/mock-codex").toString(), "app-server");
        builder.environment().put("MINE_CHAT_LM_CODEX_FIXTURE", FIXTURES.resolve(fixture + ".jsonl").toString());
        try (var server = new CodexAppServer(builder.start(), notice -> {
            var turn = activeTurn.get();
            if (turn != null) turn.accept(notice);
            notices.add(notice);
        }, (kind, detail) -> {
            approvals.add(new Approval(kind, detail));
            return approve.test(kind, detail);
        }, System.err::println)) {
            for (var entry : tape) {
                if (!"send".equals(str(entry, "dir", ""))) continue;
                JsonObject request = entry.getAsJsonObject("msg");
                if (!request.has("method")) continue; // The app-server client sends approval replies.
                String method = str(request, "method", "");
                JsonObject params = request.getAsJsonObject("params");
                if (!request.has("id")) {
                    server.notify(method);
                    continue;
                }
                JsonObject reply = tape.stream()
                        .filter(event -> "recv".equals(str(event, "dir", "")))
                        .map(event -> event.getAsJsonObject("msg"))
                        .filter(message -> !message.has("method") && request.get("id").equals(message.get("id")))
                        .findFirst().orElseThrow();
                try {
                    if ("turn-success".equals(fixture)
                            && ("turn/start".equals(method) || "thread/compact/start".equals(method))) {
                        var turn = new CodexAppServer.Turn(str(params, "threadId", ""), progress);
                        activeTurn.set(turn);
                        turns.add(turn);
                    }
                    boolean matches = reply.has("error") ? rejected(server, method, params, reply)
                            : reply.get("result").equals(server.request(method, params, 5_000));
                    check(matches, fixture + " " + method);
                    var turn = activeTurn.get();
                    if (turn != null) {
                        check("completed".equals(str(turn.done.get(5, TimeUnit.SECONDS), "status", "")), method);
                        activeTurn.set(null);
                    }
                } catch (Exception e) {
                    throw new AssertionError(fixture + " " + method, e);
                }
            }
            if (terminalStatus != null) {
                JsonObject completed = nextNotice(notices, "turn/completed", 5);
                check(terminalStatus.equals(str(completed.getAsJsonObject("turn"), "status", "")), fixture);
            }
            if ("turn-success".equals(fixture)) verifySuccess(tape, turns, progress, approvals, notices);
            check(server.alive(), fixture + " process stays resident");
        }
    }

    private static void verifySuccess(List<JsonObject> tape, List<CodexAppServer.Turn> turns, Progress progress,
                                      List<Approval> approvals, LinkedBlockingQueue<JsonObject> notices) throws Exception {
        check(turns.size() == 4, "two turns, compact, and the approval turn");
        checkTurn(turns.get(0), "你好", 15575, 15575);
        checkTurn(turns.get(1), "你好", 19838, 35413);
        var compact = turns.get(2);
        checkTurn(compact, "", 21816, 35413);
        check(notices.stream().anyMatch(notice -> {
            if (!"item/completed".equals(str(notice, "method", ""))) return false;
            var params = notice.getAsJsonObject("params");
            return compact.id.equals(str(params, "turnId", ""))
                    && "contextCompaction".equals(str(params.getAsJsonObject("item"), "type", ""));
        }), "compact item completed");
        checkTurn(turns.get(3), "I’ll run the command with an approval request.declined", 19284, 38517);

        var request = tape.stream().map(entry -> entry.getAsJsonObject("msg"))
                .filter(msg -> "item/commandExecution/requestApproval".equals(str(msg, "method", "")))
                .findFirst().orElseThrow();
        var detail = request.getAsJsonObject("params");
        check(approvals.equals(List.of(new Approval(request.get("method").getAsString(), detail))), "approve called once");
        // The mock emits this only after it reads and verifies the recorded decline reply.
        var resolved = nextNotice(notices, "serverRequest/resolved", 5);
        check(request.get("id").equals(resolved.get("requestId")), "approval reply accepted by the mock");

        String command = detail.get("command").getAsString();
        check(progress.tools.equals(List.of("指令「" + command + "」（inProgress）", "指令「" + command + "」（declined）")),
                "command tool progress");
        check(progress.stages.equals(List.of("執行指令", "指令結束")), "command progress stages");
    }

    private static void checkTurn(CodexAppServer.Turn turn, String answer, int usage, int sessionUsage) {
        check(answer.equals(turn.answer.toString()), "assembled text for " + turn.id);
        check(turn.usage == usage && turn.sessionUsage == sessionUsage, "token usage for " + turn.id);
    }

    private record Approval(String kind, JsonObject detail) {}

    private static final class Progress implements StreamEvents.Progress {
        final List<String> stages = new ArrayList<>();
        final List<String> tools = new ArrayList<>();

        @Override public void stage(String stage) { stages.add(stage); }
        @Override public void tool(String line) { tools.add(line); }
        @Override public void think(String delta) {}
        @Override public void answer(String delta) {}
    }

    private static boolean rejected(CodexAppServer server, String method, JsonObject params, JsonObject reply) throws Exception {
        try {
            server.request(method, params, 5_000);
            return false;
        } catch (CodexAppServer.RpcException e) {
            return e.getMessage().equals(str(reply.getAsJsonObject("error"), "message", ""));
        }
    }

    private static JsonObject nextNotice(LinkedBlockingQueue<JsonObject> notices, String method, long seconds) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            JsonObject notice = notices.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (notice != null && method.equals(str(notice, "method", ""))) return notice.getAsJsonObject("params");
        }
        throw new AssertionError("Missing " + method);
    }

    private static void contract() throws Exception {
        var notices = new LinkedBlockingQueue<JsonObject>();
        var builder = new ProcessBuilder("codex", "app-server", "-c", "approval_policy=\"never\"")
                .directory(Files.createTempDirectory("codex-app-server-contract").toFile());
        try (var server = new CodexAppServer(builder.start(), notices::add, (kind, detail) -> false, System.err::println)) {
            JsonObject info = new JsonObject();
            info.addProperty("name", "mine-chat-lm-contract");
            info.addProperty("version", "1");
            JsonObject init = new JsonObject();
            init.add("clientInfo", info);
            check(server.request("initialize", init, 20_000).has("userAgent"), "initialize");
            server.notify("initialized");

            String thread = server.request("thread/start", new JsonObject(), 30_000)
                    .getAsJsonObject("thread").get("id").getAsString();
            JsonObject input = new JsonObject();
            input.addProperty("type", "text");
            input.addProperty("text", "Reply with the single word hello. Do not use tools.");
            input.add("text_elements", new JsonArray());
            JsonArray blocks = new JsonArray();
            blocks.add(input);
            JsonObject params = new JsonObject();
            params.addProperty("threadId", thread);
            params.add("input", blocks);
            String turnId = server.request("turn/start", params, 30_000)
                    .getAsJsonObject("turn").get("id").getAsString();
            StringBuilder text = new StringBuilder();
            boolean usage = false;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
            while (System.nanoTime() < deadline) {
                JsonObject notice = notices.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (notice == null) break;
                JsonObject detail = notice.getAsJsonObject("params");
                if (!thread.equals(str(detail, "threadId", ""))) continue;
                switch (str(notice, "method", "")) {
                    case "item/agentMessage/delta" -> {
                        if (turnId.equals(str(detail, "turnId", ""))) text.append(str(detail, "delta", ""));
                    }
                    case "thread/tokenUsage/updated" -> {
                        if (turnId.equals(str(detail, "turnId", ""))) {
                            var counts = detail.getAsJsonObject("tokenUsage");
                            usage = counts.getAsJsonObject("last").get("totalTokens").getAsInt() > 0
                                    && counts.getAsJsonObject("total").get("totalTokens").getAsInt() > 0;
                        }
                    }
                    case "turn/completed" -> {
                        JsonObject turn = detail.getAsJsonObject("turn");
                        if (!turnId.equals(str(turn, "id", ""))) continue;
                        check("completed".equals(str(turn, "status", "")), "Live turn: " + turn.get("error"));
                        check(text.toString().strip().equalsIgnoreCase("hello"), "Live text deltas");
                        check(usage, "Live token usage");
                        return;
                    }
                    default -> {}
                }
            }
            throw new AssertionError("Live turn did not complete within 120 seconds");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
