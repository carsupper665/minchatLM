package minechatlm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.SharedConstants;

/** Integration against mock CLIs (and optionally unsigned real CLIs). */
public final class CliInvokeTest {
    private static int fails = 0;

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Path game = Files.createTempDirectory("ai22-itest");
        AiConfig.load(game);
        Path img = game.resolve("pic.png");
        Files.write(img, png1x1());
        Pictures.Saved saved = new Pictures.Saved(img, "image/png", 1, 1, (int) Files.size(img));

        Path scripts = scriptDir();
        if (!Files.isDirectory(scripts)) {
            throw new IllegalStateException("mock CLI scripts not found: " + scripts
                    + " (set MINE_CHAT_LM_SCRIPTS or run from the repo root)");
        }
        testCodex(scripts.resolve("mock-codex"), saved);
        testMock("claude", scripts.resolve("mock-claude"), saved, false);
        testMock("grok", scripts.resolve("mock-grok"), saved, false);

        maybeUnsignedReal();

        if (fails > 0) {
            System.err.println("FAILED " + fails);
            System.exit(1);
        }
        System.out.println("CliInvokeTest ok");
    }

    static void testMock(String kind, Path cli, Pictures.Saved img, boolean expectFallback) {
        AiConfig cfg = AiConfig.get();
        cfg.backend = kind;
        cfg.cliPath = cli.toAbsolutePath().toString();
        cfg.model = "";
        cfg.timeoutSeconds = 20;
        cfg.sanitize();
        CliResolver.Resolved r = CliResolver.resolveEx(cfg);
        ok(kind + " resolved", r != null && r.usable());
        eq(kind + " kind", kind, CliResolver.kindOf(cfg, r));

        CliBackend.Result first = CliBackend.ask(r, "你好，這是第一次提問。", null, List.of());
        dump(kind + " first", first);
        ok(kind + " first ok", first.ok());
        ok(kind + " first session", first.sessionId != null && !first.sessionId.isBlank());
        ok(kind + " first usage", first.usageTotal > 0);
        ok(kind + " first text", first.text.contains("mock-" + kind) || first.text.contains("後端") || first.text.contains("模擬 Grok") || first.text.contains("session"));

        CliBackend.Result resume = CliBackend.ask(r, "續問第二次。", first.sessionId, List.of());
        dump(kind + " resume", resume);
        ok(kind + " resume ok", resume.ok());
        eq(kind + " resume same sid", first.sessionId, resume.sessionId);

        CliBackend.Result withImg = CliBackend.ask(r, "請看圖。", first.sessionId, List.of(img));
        dump(kind + " image", withImg);
        ok(kind + " image ok", withImg.ok());

        CliBackend.Result compact = CliBackend.compact(r, first.sessionId);
        dump(kind + " compact", compact);
        ok(kind + " compact ok", compact.ok() || compact.exitCode == 0);
        if (expectFallback) {
            ok(kind + " used fallback", compact.usedCompactFallback);
            ok(kind + " new sid after fallback", compact.sessionId != null
                    && !compact.sessionId.isBlank()
                    && !compact.sessionId.equals(first.sessionId));
        } else {
            ok(kind + " native compact", !compact.usedCompactFallback);
            eq(kind + " compact same sid", first.sessionId, compact.sessionId);
        }
    }

    static void testCodex(Path cli, Pictures.Saved image) throws Exception {
        AiConfig cfg = AiConfig.get();
        cfg.backend = "codex";
        cfg.cliPath = cli.toAbsolutePath().toString();
        cfg.model = "";
        cfg.timeoutSeconds = 20;
        cfg.sanitize();
        CliResolver.Resolved resolved = CliResolver.resolveEx(cfg);
        var player = java.util.UUID.randomUUID();
        try {
            long blocked = ToolPolicy.blocked().count();
            CodexAppServerTest.replaySuccess(CliResident::approve);
            ok("codex recorded approval was counted", ToolPolicy.blocked().count() == blocked + 1);
            ok("codex recorded command was blocked",
                    ToolPolicy.blocked().latest().startsWith("codex / commandExecution（"));
            var status = minechatlm.net.AiS2C.status("{\"tokensUsed\":0}");
            var fields = com.google.gson.JsonParser.parseString(status.text).getAsJsonObject();
            ok("status carries the denial count", fields.get("toolBlockedCount").getAsLong() == blocked + 1);
            ok("status carries the latest denial", fields.get("toolBlockedLatest").getAsString().equals(ToolPolicy.blocked().latest()));
            ok("codex uses app-server", CliResident.argv("codex", resolved).get(1).equals("app-server"));
            ok("codex launch enables search", CliResident.argv("codex", resolved).contains("web_search=\"live\""));
            String thread = CodexAppServerTest.recordedThread("turn-failure");
            codexFailure(CliBackend.ask(resolved, "你好，這是第一次提問。", null, List.of(), null, player));
            codexFailure(CliBackend.ask(resolved, "續問第二次。", thread, List.of(), null, player));
            codexFailure(CliBackend.ask(resolved, "請看圖。", thread, List.of(image), null, player));
            CliBackend.Result compact = CliBackend.compact(resolved, thread, "", player);
            ok("codex waits for recorded compact failure", compact.exitCode != 0 && !compact.usedCompactFallback
                    && !compact.problem().contains("CLI 行程已結束"));
            CliResident.reapOnce(System.currentTimeMillis());
            ok("codex stays live between turns", CliResident.isLive(player));
            CliResident.reapOnce(System.currentTimeMillis() + CliResident.IDLE_MS + 1);
            ok("codex idle slot reaped", !CliResident.isLive(player));
            codexFailure(CliBackend.ask(resolved, "你好，這是第一次提問。", null, List.of(), null, player));
            CliResident.end(player);
            ok("codex session end closes slot", !CliResident.isLive(player));
        } finally {
            CliResident.end(player);
        }
    }

    private static void codexFailure(CliBackend.Result result) {
        ok("codex returns recorded turn failure", !result.ok() && result.problem().contains("workspace routing discovery failed"));
    }

    /** Mock CLIs shipped in this repo's scripts/ directory. */
    static Path scriptDir() {
        String env = System.getenv("MINE_CHAT_LM_SCRIPTS");
        if (env != null && !env.isBlank()) {
            Path p = Path.of(env);
            if (Files.isDirectory(p)) return p.toAbsolutePath();
        }
        for (Path cand : new Path[] {
                Path.of("scripts"),
                Path.of(".").toAbsolutePath().normalize(),
                Path.of("/workspace/mine-chat-lm/jars/mine-chat-lm-2.4/scripts")
        }) {
            if (Files.isRegularFile(cand.resolve("mock-grok"))) return cand.toAbsolutePath();
        }
        return Path.of("scripts").toAbsolutePath();
    }

    static void maybeUnsignedReal() {
        String bin = System.getenv("MINE_CHAT_LM_CLI_BIN");
        Path root = (bin != null && !bin.isBlank())
                ? Path.of(bin)
                : Path.of("/workspace/mine-chat-lm/tools/npm-cli/bin");
        Path claude = root.resolve("claude");
        if (Files.isRegularFile(claude)) {
            AiConfig cfg = AiConfig.get();
            cfg.backend = "claude";
            cfg.cliPath = claude.toAbsolutePath().toString();
            cfg.timeoutSeconds = 25;
            cfg.sanitize();
            CliResolver.Resolved r = CliResolver.resolveEx(cfg);
            CliBackend.Result res = CliBackend.ask(r, "hi", null, List.of());
            dump("REAL unsigned claude 2.1.332", res);
            ok("real unsigned claude not ok", !res.ok());
            ok("real unsigned claude login", res.problem().contains("claude auth login")
                    || CliBackend.looksLoggedOut((res.text + res.problem()).toLowerCase()));
        }
    }

    static byte[] png1x1() {
        // 1x1 red PNG
        return java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");
    }

    static void dump(String name, CliBackend.Result r) {
        System.out.println("== " + name + " ok=" + r.ok() + " exit=" + r.exitCode
                + " sid=" + r.sessionId + " usage=" + r.usageTotal
                + " fallback=" + r.usedCompactFallback
                + " text=" + (r.text == null ? "" : r.text.replace("\n", " ")).substring(0, Math.min(180, r.text == null ? 0 : r.text.length()))
                + " problem=" + (r.ok() ? "" : r.problem()).replace("\n", " ").substring(0, Math.min(180, r.ok() ? 0 : r.problem().length())));
    }

    static void eq(String name, Object exp, Object got) {
        if (exp == null ? got != null : !exp.equals(got)) {
            System.err.println("FAIL " + name + " expected=" + exp + " got=" + got);
            fails++;
        } else System.out.println("ok " + name);
    }

    static void ok(String name, boolean v) {
        if (!v) { System.err.println("FAIL " + name); fails++; }
        else System.out.println("ok " + name);
    }
}
