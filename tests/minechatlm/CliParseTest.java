package minechatlm;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class CliParseTest {
    private static int fails = 0;

    public static void main(String[] args) throws Exception {
        testGrok();
        testClaudeSuccess();
        testClaudeUnsignedReal();
        testUsage();
        testWslPaths();
        testMaybeToWslArg();
        testLoginHints();
        testClaudeArgv();
        testDashSafeArgv();
        if (fails > 0) {
            System.err.println("FAILED " + fails);
            System.exit(1);
        }
        System.out.println("CliParseTest ok");
    }

    static void testGrok() {
        String stdout = "{\"sessionId\":\"abc-1\",\"text\":\"你好\",\"usage\":{\"total_tokens\":99}}";
        CliBackend.Result r = CliBackend.parse(0, stdout, "", null);
        eq("grok text", "你好", r.text);
        eq("grok sid", "abc-1", r.sessionId);
        eq("grok usage", 99, r.usageTotal);
        eq("grok kind detect", "grok", r.backendKind);
        ok("grok ok", r.ok());
    }

    static void testClaudeSuccess() {
        String stdout = "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"session_id\":\"sid-c\","
                + "\"result\":\"claude hi\",\"usage\":{\"input_tokens\":110,\"cache_creation_input_tokens\":0,"
                + "\"cache_read_input_tokens\":20,\"output_tokens\":45},\"total_cost_usd\":0}";
        CliBackend.Result r = CliBackend.parse(0, stdout, "", null);
        eq("claude text", "claude hi", r.text);
        eq("claude sid", "sid-c", r.sessionId);
        eq("claude usage 110+20+45", 175, r.usageTotal);
        eq("claude kind", "claude", r.backendKind);
        ok("claude ok", r.ok());
    }

    static void testClaudeUnsignedReal() throws Exception {
        Path f = Path.of("/tmp/cli-help/claude-p-unsigned.json");
        if (!Files.isRegularFile(f)) { System.out.println("SKIP unsigned claude fixture missing: " + f); return; }
        String stdout = Files.readString(f, StandardCharsets.UTF_8);
        CliBackend.Result r = CliBackend.parse(1, stdout, "", null);
        ok("unsigned claude session", r.sessionId != null && !r.sessionId.isBlank());
        eq("unsigned claude text", "Not logged in · Please run /login", r.text);
        ok("unsigned claude failed", !r.ok());
        ok("unsigned claude login", CliBackend.looksLoggedOut(r.text.toLowerCase()));
        ok("unsigned claude hint", r.problem().contains("claude auth login"));
        ok("unsigned claude no bare", r.problem().contains("--bare"));
    }

    static void testUsage() {
        eq("estimate cjk", 2, Tokens.estimate("你好"));
    }

    static void testWslPaths() {
        eq("c drive", "/mnt/c/Users/a/codex", WslSupport.windowsToWsl("C:\\Users\\a\\codex"));
        eq("d drive slash", "/mnt/d/mods/x", WslSupport.windowsToWsl("D:/mods/x"));
        ok("wsl proc", WslSupport.looksLikeWsl("Linux version 5.15.167.4-microsoft-standard-WSL2"));
        ok("not wsl", !WslSupport.looksLikeWsl("Linux version 6.8.0-generic"));
        eq("strip cr", "foo\nbar", WslSupport.stripCr("foo\r\nbar\r"));
        eq("quote", "'a'\"'\"'b'", WslSupport.shellQuote("a'b"));
    }

    static void testMaybeToWslArg() {
        eq("drive backslash", "/mnt/c/Users/a/codex", WslSupport.maybeToWslArg("C:\\Users\\a\\codex"));
        eq("drive slash", "/mnt/d/mods/x", WslSupport.maybeToWslArg("D:/mods/x"));
        String unc = "\\\\server\\share\\cli";
        eq("unc", WslSupport.windowsToWsl(unc), WslSupport.maybeToWslArg(unc));
        eq("plain flag", "--prompt-file", WslSupport.maybeToWslArg("--prompt-file"));
        String json = "{\"cli\":\"C:\\Users\\a\\codex\",\"ok\":true}";
        eq("json untouched", json, WslSupport.maybeToWslArg(json));
        String prompt = "Open C:\\Users\\a\\pack and read config.json: {\"a\":1}";
        eq("prompt untouched", prompt, WslSupport.maybeToWslArg(prompt));
        eq("letter-colon words", "A: hello", WslSupport.maybeToWslArg("A: hello"));
        eq("empty", "", WslSupport.maybeToWslArg(null));
    }

    static void testLoginHints() {
        ok("grok hint", CliBackend.loginHint("grok").contains("grok login"));
        ok("codex hint", CliBackend.loginHint("codex").contains("codex login"));
        ok("claude hint", CliBackend.loginHint("claude").contains("claude auth login"));
        var auth = new AcpClient.RpcException(-32000, "Authentication required");
        String codexMsg = CliResident.friendly(auth, "codex");
        ok("resident codex login hint", codexMsg.contains("codex login") && !codexMsg.contains("grok"));
        ok("resident grok login hint", CliResident.friendly(auth, "grok").contains("grok login"));
        ok("resident claude 401 hint", CliResident.friendly(new AcpClient.RpcException(-32000, "401 Unauthorized"), "claude").contains("claude auth login"));
    }

    static void testClaudeArgv() {
        CliResolver.Resolved r = new CliResolver.Resolved(Path.of("/usr/bin/claude"), false, "/usr/bin/claude");
        java.util.List<String> cmd = CliBackend.buildClaude(r, "問題", "SID-C", java.util.List.of(), Path.of("/tmp"));
        ok("has -p", cmd.contains("-p"));
        ok("has json", cmd.contains("stream-json") || cmd.contains("json"));
        ok("dontAsk", cmd.contains("dontAsk"));
        ok("no bare", !cmd.contains("--bare"));
        int i = cmd.indexOf("--resume");
        ok("resume", i >= 0 && "SID-C".equals(cmd.get(i + 1)));
        ok("prompt last", cmd.get(cmd.size() - 1).contains("問題"));
    }


    /** Prompts / history lines starting with -, -6, or --x must never be bare argv tokens. */
    static void testDashSafeArgv() throws Exception {
        CliResolver.Resolved grok = new CliResolver.Resolved(Path.of("/usr/bin/grok"), false, "/usr/bin/grok");
        CliResolver.Resolved claude = new CliResolver.Resolved(Path.of("/usr/bin/claude"), false, "/usr/bin/claude");
        String[] prompts = {
            "-6 怎麼合成",
            "-",
            "--x",
            "先前：\n- 不要用傳送\n請繼續",
            "-6\n- history line"
        };
        for (String prompt : prompts) {
            Path tmp = Files.createTempFile("lt-ask-", ".txt");
            try {
                Files.writeString(tmp, prompt, StandardCharsets.UTF_8);
                var fileCmd = CliBackend.buildGrokFile(grok, tmp, null);
                assertDashSafe("grok-file " + prompt, fileCmd, prompt, false);
                ok("grok-file has --prompt-file", fileCmd.contains("--prompt-file"));
                ok("grok-file path not prompt", !fileCmd.contains(prompt));

                var claudeCmd = CliBackend.buildClaude(claude, prompt, null, java.util.List.of(), Path.of("/tmp"));
                assertDashSafe("claude " + prompt, claudeCmd, prompt, true);
                int dd = claudeCmd.indexOf("--");
                ok("claude has --", dd >= 0);
                ok("claude prompt after --", dd >= 0 && dd + 1 < claudeCmd.size() && prompt.equals(claudeCmd.get(dd + 1)));

            } finally {
                Files.deleteIfExists(tmp);
            }
        }
        // custom templates must not interpolate the raw prompt as an argv token
        Path pf = Files.createTempFile("lt-custom-", ".txt");
        try {
            Files.writeString(pf, "-6 怎麼合成", StandardCharsets.UTF_8);
            var custom = CliBackend.expand("{cli} --file {prompt_file}", Path.of("/usr/bin/tool"), pf, null);
            assertDashSafe("custom template", custom, "-6 怎麼合成", false);
            ok("custom has file path", custom.stream().anyMatch(t -> t.contains(pf.getFileName().toString())));
        } finally {
            Files.deleteIfExists(pf);
        }
    }

    static String jsonStr(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    static void assertDashSafe(String name, java.util.List<String> cmd, String prompt, boolean allowAfterDashDash) {
        java.util.Set<String> allowed = new java.util.HashSet<>(java.util.List.of(
                "-", "--", "-p", "-m", "-c", "-i", "-r"));
        for (int i = 0; i < cmd.size(); i++) {
            String t = cmd.get(i);
            if (t == null) continue;
            boolean afterDd = allowAfterDashDash && i > 0 && "--".equals(cmd.get(i - 1));
            boolean allowedTok = allowed.contains(t) || t.startsWith("--");
            if (prompt.equals(t) && !allowedTok) {
                ok(name + " prompt token only after --", afterDd);
                continue;
            }
            if (t.startsWith("-") && !allowedTok && !afterDd) {
                System.err.println("FAIL " + name + " unexpected dash token: " + t + " in " + cmd);
                fails++;
            }
        }
    }

    static void eq(String name, Object exp, Object got) {
        if (exp == null ? got != null : !exp.equals(got)) {
            System.err.println("FAIL " + name + " expected=" + exp + " got=" + got);
            fails++;
        } else {
            System.out.println("ok " + name);
        }
    }

    static void eq(String name, int exp, int got) {
        if (exp != got) {
            System.err.println("FAIL " + name + " expected=" + exp + " got=" + got);
            fails++;
        } else {
            System.out.println("ok " + name);
        }
    }

    static void ok(String name, boolean v) {
        if (!v) {
            System.err.println("FAIL " + name);
            fails++;
        } else {
            System.out.println("ok " + name);
        }
    }
}
