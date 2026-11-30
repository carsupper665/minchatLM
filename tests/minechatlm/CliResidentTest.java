package minechatlm;

import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** Headless ACP test against scripts/mock-grok. Does not need Minecraft running. */
public final class CliResidentTest {
    private static int fails = 0;

    public static void main(String[] args) throws Exception {
        Path mock = Path.of(args.length > 0 ? args[0]
                : "scripts/mock-grok").toAbsolutePath().normalize();
        if (!Files.isRegularFile(mock)) {
            System.err.println("missing mock-grok at " + mock);
            System.exit(2);
        }
        Path tmp = Files.createTempDirectory("lt-resident-");
        AiConfig.loadAt(tmp.resolve("config").resolve("mine-chat-lm"));
        AiConfig.get().timeoutSeconds = 20;
        verifyRecordedClaudePermission();
        CliResolver.Resolved cli = new CliResolver.Resolved(mock, false, mock.toString());
        ok("mock is treated as resident-capable", CliResident.supported(cli, "grok"));

        UUID player = UUID.fromString("11111111-2222-3333-4444-555555555555");
        StreamEvents.Progress progress = new StreamEvents.Progress() {
            public void stage(String s) {}
            public void think(String d) {}
            public void answer(String d) {}
            public void tool(String l) {}
        };
        try {
            CliBackend.Result first = CliResident.ask(player, cli, "grok",
                    "第一問：遠端圖在哪裡？", List.of(), progress);
            ok("first ask ok: " + first.problem(), first.ok());
            ok("first mentions 第一問 or 第 1 問", first.text.contains("第 1 問") || first.text.contains("第一問"));
            ok("session id set", first.sessionId != null && !first.sessionId.isBlank());
            ok("process live after first", CliResident.isLive(player));

            Path img = tmp.resolve("paste.png");
            Files.write(img, new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
            Pictures.Saved saved = new Pictures.Saved(img, "image/png", 1, 1, 8);
            // AskService passes the saved session id on follow-ups (2.6.3 resume semantics).
            CliBackend.Result second = CliResident.ask(player, cli, "grok",
                    "第二問：那張圖怎麼說？", List.of(saved), progress, first.sessionId);
            ok("second ask ok: " + second.problem(), second.ok());
            ok("same session", first.sessionId.equals(second.sessionId));
            ok("second turn remembered first", second.text.contains("第 2 問") || second.text.contains("先前"));
            ok("image reached ACP", second.text.contains("ACP 附圖") || second.text.contains("1 張"));

            CliBackend.Result compact = CliResident.compact(player, cli, "grok");
            ok("compact ok: " + compact.problem(), compact.ok() || compact.exitCode == 0);
            ok("compact mentions compacted or compact",
                    compact.text.toLowerCase().contains("compact") || compact.text.contains("壓縮"));

            // Restart / reaper / dead process: a new process reloads the saved session.
            long e0 = System.nanoTime();
            CliResident.end(player);
            long endMs = (System.nanoTime() - e0) / 1_000_000;
            ok("end() returns immediately (" + endMs + " ms)", endMs < 100);
            CliBackend.Result reloaded = CliResident.ask(player, cli, "grok",
                    "第三問：還記得嗎？", List.of(), progress, first.sessionId);
            ok("reload ok: " + reloaded.problem(), reloaded.ok());
            ok("reload keeps session id", first.sessionId.equals(reloaded.sessionId));
            ok("reload did not replay old answers into the new one", !reloaded.text.contains("第 1 問】") || reloaded.text.indexOf("【模擬 Grok") == reloaded.text.lastIndexOf("【模擬 Grok"));

            CliResident.end(player);
            CliBackend.Result miss = CliResident.ask(player, cli, "grok",
                    "續問", List.of(), progress, "00000000-dead-beef-0000-000000000000");
            ok("unknown session -> resume miss", !miss.ok() && CliBackend.isResumeMiss(miss));
            CliBackend.Result retry = CliResident.ask(player, cli, "grok",
                    "續問（重送完整 prompt）", List.of(), progress, null);
            ok("retry after resume miss ok: " + retry.problem(), retry.ok());

            StringBuilder note = new StringBuilder("問題\n【玩家這次附上的圖片】共 1 張，請直接查看檔案後再回答。\n- /w/uploads/a.jpg (image/jpeg, 1x1)\n尾巴");
            CliResident.rewriteImageNote(note, 1);
            ok("image note rewritten (no read_file path)", !note.toString().contains("/w/uploads") && note.toString().contains("不要再用 read_file") && note.toString().endsWith("尾巴"));

            CliResident.end(player);
            ok("ended process is not live", !CliResident.isLive(player));
            CliBackend.Result fresh = CliResident.ask(player, cli, "grok",
                    "新對話第一問", List.of(), progress);
            ok("new process after /new-style end", fresh.ok());
            ok("new session id", fresh.sessionId != null && !fresh.sessionId.equals(first.sessionId));
        } finally {
            CliResident.shutdown();
        }

        // Mutex on the spawn path (mock-grok should exit 2).
        Process p = new ProcessBuilder(mock.toString(), "--resume", "abc", "--add-dir", "/tmp",
                "--prompt-file", "/dev/null").redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        p.waitFor();
        ok("mutex exit 2", p.exitValue() == 2);
        ok("mutex message", out.contains("--resume") && out.contains("--add-dir"));

        if (fails > 0) {
            System.err.println("FAILED " + fails);
            System.exit(1);
        }
        System.out.println("CliResidentTest ok");
    }

    private static void verifyRecordedClaudePermission() throws Exception {
        Path fixture = Path.of(System.getProperty("minechatlm.root", "."),
                "tests/fixtures/claude-acp/permission-deny.jsonl");
        var request = JsonParser.parseString(Files.readString(fixture)).getAsJsonObject().getAsJsonObject("value");
        ok("recorded Claude ACP permission request", "session/request_permission".equals(request.get("method").getAsString()));
        long blocked = ToolPolicy.blocked().count();
        ok("recorded Claude ACP Bash request selects the reject option",
                "reject".equals(AcpClient.pickAllow(request.getAsJsonObject("params"))));
        ok("recorded Claude ACP Bash request was counted", ToolPolicy.blocked().count() == blocked + 1);
    }

    static void ok(String label, boolean cond) {
        if (!cond) {
            fails++;
            System.err.println("FAIL " + label);
        } else {
            System.out.println("ok  " + label);
        }
    }
}
