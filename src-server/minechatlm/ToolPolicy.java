package minechatlm;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import static minechatlm.util.JsonUtil.shorten;

/** Rules shared by the resident permission callbacks and the generated Claude hook. */
public final class ToolPolicy {
    static final String GUIDANCE = "請改用 mine_chat_lm_kb 的通用工具";
    private static final String ALLOWED = "WebSearch|WebFetch|mcp__mine_chat_lm_kb(?:_acp)?__(?!.*__).+";
    private static final String READ = "Read";
    private static final String UPLOADS = "uploads";
    private static final String IMAGE = ".+\\.(?:png|jpg|jpeg|gif|webp)";
    private static final String RESTRICTED = "工具不在允許範圍內";
    private static final String SCREENSHOT_ONLY = "只能讀取上傳資料夾內的截圖";
    private static final Pattern ALLOWED_TOOL = Pattern.compile(ALLOWED);
    private static final Pattern IMAGE_FILE = Pattern.compile(IMAGE);
    private static final Logger LOG = LoggerFactory.getLogger(ToolPolicy.class);
    private static Blocked blocked = new Blocked(0, "");

    private ToolPolicy() {}

    record Decision(boolean allowed, String reason) {}
    public record Blocked(long count, String latest) {}

    static Decision review(Path work, String name, String command, String path) {
        if (!command.isBlank()) return new Decision(false, RESTRICTED);
        if (ALLOWED_TOOL.matcher(name).matches()) return new Decision(true, "允許的通用工具或網路工具");
        if (READ.equals(name)) {
            return uploadedScreenshot(work, path) ? new Decision(true, "玩家上傳的截圖")
                    : new Decision(false, SCREENSHOT_ONLY);
        }
        return new Decision(false, RESTRICTED);
    }

    private static boolean uploadedScreenshot(Path work, String path) {
        if (path.isBlank()) return false;
        try {
            Path root = work.toAbsolutePath().normalize();
            Path uploads = root.resolve(UPLOADS);
            Path file = root.resolve(path).normalize();
            return file.startsWith(uploads) && !file.equals(uploads)
                    && IMAGE_FILE.matcher(file.getFileName().toString().toLowerCase(Locale.ROOT)).matches()
                    && Files.isRegularFile(file) && file.toRealPath().startsWith(uploads.toRealPath());
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    static synchronized void record(UUID player, String cli, String tool, String reason) {
        String label = shorten(tool.replace('\r', ' '), 100);
        LOG.info("工具審核 player={} cli={} tool={} reason={}",
                player == null ? "unknown" : player.toString(), cli, label, reason);
        blocked = new Blocked(blocked.count() + 1, cli + " / " + label + "（" + reason + "）");
    }

    public static synchronized Blocked blocked() { return blocked; }

    static String claudeHook() {
        String rules = new Gson().toJson(new String[] {
                ALLOWED, READ, UPLOADS, IMAGE, RESTRICTED, SCREENSHOT_ONLY, GUIDANCE
        });
        return "allowed, read, uploads_dir, image, restricted, screenshot_only, guidance = " + rules + "\n" + """
                import json
                import os
                from pathlib import Path
                import re
                import sys

                def uploaded_screenshot(path):
                    if not isinstance(path, str) or not path.strip():
                        return False
                    try:
                        root = Path(__file__).absolute().parent.parent
                        uploads = root / uploads_dir
                        file = Path(os.path.normpath(root / path))
                        return (uploads in file.parents
                                and re.fullmatch(image, file.name.lower()) is not None
                                and file.is_file() and uploads.resolve() in file.resolve().parents)
                    except (OSError, ValueError, RuntimeError):
                        return False

                call = json.load(sys.stdin)
                name = call["tool_name"]
                args = call["tool_input"]
                reason = restricted
                if not str(args.get("command") or "").strip():
                    if re.fullmatch(allowed, name) or (name == read and uploaded_screenshot(args.get("file_path"))):
                        reason = None
                    elif name == read:
                        reason = screenshot_only
                if reason is not None:
                    try:
                        with Path(__file__).with_name("blocked.jsonl").open("a", encoding="utf-8") as log:
                            log.write(json.dumps([name, reason]) + "\\n")
                    except OSError:
                        sys.stderr.write(guidance)
                        sys.exit(2)
                print(json.dumps({"hookSpecificOutput": {
                    "hookEventName": "PreToolUse",
                    "permissionDecision": "allow" if reason is None else "deny",
                    "permissionDecisionReason": guidance if reason is not None else ""
                }}))
                """;
    }
}
