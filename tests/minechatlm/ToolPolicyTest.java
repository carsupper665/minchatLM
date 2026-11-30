package minechatlm;

import java.nio.file.Files;
import java.nio.file.Path;

public final class ToolPolicyTest {
    public static void main(String[] args) throws Exception {
        Path work = Files.createTempDirectory("tool-policy-test");
        Path upload = Files.createDirectories(work.resolve("uploads/player"));
        Path screenshot = Files.createFile(upload.resolve("shot.png"));
        Path outside = Files.createFile(work.resolve("outside.png"));
        Path text = Files.createFile(upload.resolve("note.txt"));
        Path sibling = Files.createDirectories(work.resolve("uploads-other"));
        Path siblingImage = Files.createFile(sibling.resolve("shot.jpg"));

        check(work, true, "mcp__mine_chat_lm_kb__read_file", "", "");
        check(work, true, "mcp__mine_chat_lm_kb_acp__lookup_lang", "", "");
        check(work, false, "mcp__mine_chat_lm_kb_extra__read_file", "", "");
        check(work, false, "mcp__mine_chat_lm_kb__extra__read_file", "", "");
        check(work, false, "mcp__filesystem__read_file", "", "");
        check(work, true, "WebSearch", "", "");
        check(work, true, "WebFetch", "", "");
        check(work, false, "Bash", "printf hello", "");
        check(work, false, "commandExecution", "ls", "");
        check(work, false, "fileChange", "", "");
        check(work, false, "Edit", "", screenshot.toString());
        check(work, false, "Write", "", screenshot.toString());
        check(work, true, "Read", "", screenshot.toString());
        check(work, true, "Read", "", "./uploads/player/../player/shot.png");
        check(work, false, "Read", "", "uploads/player/../../outside.png");
        check(work, false, "Read", "", outside.toString());
        check(work, false, "Read", "", siblingImage.toString());
        check(work, false, "Read", "", text.toString());
        check(work, false, "Read", "", "");
        check(work, false, "read_file", "", screenshot.toString());
        System.out.println("ToolPolicyTest ok");
    }

    private static void check(Path work, boolean allowed, String tool, String command, String path) {
        var decision = ToolPolicy.review(work, tool, command, path);
        if (decision.allowed() != allowed || decision.reason().isBlank()) {
            throw new AssertionError(tool + " " + path + ": " + decision);
        }
    }
}
