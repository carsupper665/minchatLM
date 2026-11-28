package lunchtime.ai;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class GrokArgvTest {
    private static int fails = 0;

    public static void main(String[] args) throws Exception {
        testHelpFlag();
        testImageArgv();
        testResumeAddDirMutex();
        testSanitizeError();
        testStreamThinking();
        if (fails > 0) {
            System.err.println("FAILED " + fails);
            System.exit(1);
        }
        System.out.println("GrokArgvTest ok");
    }

    static void testHelpFlag() {
        String help194 = "Options:\n      --prompt-file <PATH>\n      --image <FILE>\n          Attach an image file\n";
        ok("1.0.94 help lists --image", CliBackend.grokHelpListsImageFlag(help194));
        String help192 = "Options:\n      --prompt-file <PATH>\n      --prompt-json <JSON>\n";
        ok("1.0.92 help has no --image", !CliBackend.grokHelpListsImageFlag(help192));
        ok("prose does not count", !CliBackend.grokHelpListsImageFlag("Images pasted with /feedback"));
    }

    static void testImageArgv() throws Exception {
        CliResolver.Resolved grok = new CliResolver.Resolved(Path.of("/usr/bin/grok"), false, "/usr/bin/grok");
        Path img = Files.createTempFile("lt-img-", ".png");
        Path prompt = Files.createTempFile("lt-ask-", ".txt");
        try {
            Files.writeString(prompt, "請看圖 font 22", StandardCharsets.UTF_8);
            Pictures.Saved saved = new Pictures.Saved(img, "image/png", 22, 64, 128);
            String pretty = "{ \"prompt\": \"請看圖 font 22\", \"width\": 22 }";
            List<String> oldCmd = CliBackend.buildGrokJson(grok, pretty, null);
            ok("legacy json flag present", oldCmd.contains("--prompt-json"));
            List<String> leaked = naiveWindowsSplit(oldCmd);
            boolean leaked22 = leaked.stream().anyMatch(s -> "22".equals(s) || (s != null && s.matches("22\\W.*")));
            ok("legacy naive windows join leaked 22", leaked22);
            String json = PromptJson.build("請看圖 font 22", List.of(saved), 200);
            ok("PromptJson is JSON", json.startsWith("[") || json.startsWith("{"));

            List<String> cmd = CliBackend.buildGrokAsk(grok, prompt, null, List.of(saved), true);
            ok("uses --prompt-file", cmd.contains("--prompt-file"));
            ok("no --prompt-json", !cmd.contains("--prompt-json"));
            ok("has --image", cmd.contains("--image"));
            int ii = cmd.indexOf("--image");
            ok("image path follows --image", ii >= 0 && ii + 1 < cmd.size()
                    && cmd.get(ii + 1).contains(img.getFileName().toString()));
            ok("no bare 22", !cmd.contains("22"));
            ok("no raw json on argv", cmd.stream().noneMatch(s -> s.startsWith("[{") || s.startsWith("[")));
            ok("fixed naive windows split has no 22", !naiveWindowsSplit(cmd).contains("22"));

            List<String> legacy = CliBackend.buildGrokAsk(grok, prompt, null, List.of(saved), false);
            ok("1.0.92 fallback has no --add-dir (2.6.3: refused in untrusted folders)", !legacy.contains("--add-dir"));
            ok("1.0.92 fallback no --image", !legacy.contains("--image"));
            ok("1.0.92 still --prompt-file", legacy.contains("--prompt-file"));

            List<String> codex = CliBackend.buildCodex(
                    new CliResolver.Resolved(Path.of("/usr/bin/codex"), false, "/usr/bin/codex"),
                    "請看圖", null, List.of(saved));
            ok("codex -i", codex.contains("-i"));
            ok("codex image path", codex.contains(img.toAbsolutePath().normalize().toString()));
            ok("codex no 22", !codex.contains("22"));

            List<String> claude = CliBackend.buildClaude(
                    new CliResolver.Resolved(Path.of("/usr/bin/claude"), false, "/usr/bin/claude"),
                    "請看圖", null, List.of(saved), Path.of("/tmp"));
            ok("claude add-dir", claude.contains("--add-dir"));
            ok("claude no image flag", !claude.contains("-i") && !claude.contains("--image"));
            ok("claude no 22", !claude.contains("22"));
        } finally {
            Files.deleteIfExists(img);
            Files.deleteIfExists(prompt);
        }
    }


    static void testResumeAddDirMutex() throws Exception {
        CliResolver.Resolved grok = new CliResolver.Resolved(Path.of("/usr/bin/grok"), false, "/usr/bin/grok");
        Path img = Files.createTempFile("lt-img-", ".png");
        Path prompt = Files.createTempFile("lt-ask-", ".txt");
        try {
            Pictures.Saved saved = new Pictures.Saved(img, "image/png", 22, 64, 128);
            List<String> resumed = CliBackend.buildGrokAsk(grok, prompt, "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee", List.of(saved), false);
            ok("resume + image (no --image flag) must not add --add-dir", !resumed.contains("--add-dir"));
            ok("resume still present", resumed.contains("--resume"));
            List<String> first = CliBackend.buildGrokAsk(grok, prompt, null, List.of(saved), false);
            ok("first turn has no --add-dir either (2.6.3)", !first.contains("--add-dir"));
            List<String> claude = CliBackend.buildClaude(
                    new CliResolver.Resolved(Path.of("/usr/bin/claude"), false, "/usr/bin/claude"),
                    "請看圖", "sid-1", List.of(saved), Path.of("/tmp"));
            ok("claude resume no --add-dir", !claude.contains("--add-dir"));
            ok("claude resume flag", claude.contains("--resume"));
        } finally {
            Files.deleteIfExists(img);
            Files.deleteIfExists(prompt);
        }
    }

    static void testSanitizeError() {
        String raw = "{\"type\":\"error\",\"message\":\"'--resume' cannot be used with '--add-dir'\"}";
        String s = CliBackend.sanitizeError(raw);
        ok("extracts message", s.contains("--resume") && s.contains("--add-dir"));
        ok("no raw json wrapper", !s.trim().startsWith("{"));
        String dumped = CliBackend.sanitizeError("boom\n{\"ok\":true,\"tools\":[{}]}");
        ok("strips json tail", !dumped.contains("{"));
    }

    static void testStreamThinking() {
        StreamEvents.Acc acc = new StreamEvents.Acc();
        List<String> answers = new ArrayList<>();
        List<String> thoughts = new ArrayList<>();
        StreamEvents.Progress p = new StreamEvents.Progress() {
            public void stage(String s) {}
            public void think(String d) { thoughts.add(d); }
            public void answer(String d) { answers.add(d); }
            public void tool(String l) {}
        };
        StreamEvents.applyLine("grok", "{\"type\":\"thought\",\"data\":\"無法確認 Farmer's Delight\"}", acc, p);
        StreamEvents.applyLine("grok", "{\"type\":\"thinking_delta\",\"thinking\":\"還在想\"}", acc, p);
        StreamEvents.applyLine("grok", "{\"type\":\"agent_thought_chunk\",\"content\":{\"text\":\"補充思考\"}}", acc, p);
        StreamEvents.applyLine("grok", "{\"type\":\"text\",\"data\":\"這是答案。\"}", acc, p);
        ok("thoughts captured", acc.thinking.toString().contains("無法確認 Farmer's Delight")
                && acc.thinking.toString().contains("還在想")
                && acc.thinking.toString().contains("補充思考"));
        ok("answer not mixed with thinking", "這是答案。".equals(acc.answer.toString()));
        ok("progress channels stay separate",
                thoughts.stream().anyMatch(s -> s.contains("無法確認"))
                        && answers.equals(List.of("這是答案。")));
    }

    /**
     * What happens if each argv is wrapped in double quotes without escaping
     * inner quotes (a cmd / WSL string join). JSON then splits on spaces
     * outside those broken quotes, and "font 22" yields a bare 22.
     */
    static List<String> naiveWindowsSplit(List<String> argv) {
        StringBuilder sb = new StringBuilder();
        for (String a : argv) {
            if (sb.length() > 0) sb.append(' ');
            if (a.isEmpty() || a.indexOf(' ') >= 0 || a.indexOf('"') >= 0) {
                sb.append('"').append(a).append('"');
            } else {
                sb.append(a);
            }
        }
        String cmd = sb.toString();
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < cmd.length(); i++) {
            char c = cmd.charAt(i);
            if (c == '"') {
                inQuote = !inQuote;
                continue;
            }
            if (!inQuote && c == ' ') {
                if (cur.length() > 0) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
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
