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
        testMock("codex", scripts.resolve("mock-codex"), saved, true);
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
        Path codex = root.resolve("codex");
        Path claude = root.resolve("claude");
        if (Files.isRegularFile(codex)) {
            AiConfig cfg = AiConfig.get();
            cfg.backend = "codex";
            cfg.cliPath = codex.toAbsolutePath().toString();
            cfg.timeoutSeconds = 25;
            cfg.sanitize();
            CliResolver.Resolved r = CliResolver.resolveEx(cfg);
            CliBackend.Result res = CliBackend.ask(r, "hi", null, List.of());
            dump("REAL unsigned codex 0.172.0", res);
            ok("real unsigned codex not ok", !res.ok());
            ok("real unsigned looks logged out or 401",
                    CliBackend.looksLoggedOut((res.problem() + res.stdout + res.stderr).toLowerCase())
                            || res.problem().toLowerCase().contains("401")
                            || res.problem().contains("codex login"));
        }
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
