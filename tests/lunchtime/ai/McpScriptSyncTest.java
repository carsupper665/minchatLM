package lunchtime.ai;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * T-03 / REV-04：lunchtime-kb-mcp 腳本單一來源一致性檢查（純 JDK）。
 *
 * <p>過渡期兩份檔案並存時，兩者必須位元組完全相同；整併成單一來源後（刪除其一），
 * 至少要有一份存在，且包含全部 9 個 MCP 工具定義。
 * 專案根目錄：環境變數 LUNCHTIME_ROOT，否則取 LUNCHTIME_SCRIPTS 的上一層，否則為目前工作目錄。
 */
public final class McpScriptSyncTest {
    private static int fails = 0;
    static final List<String> TOOLS = List.of("search_items", "get_item", "get_recipe", "get_usage",
            "search_docs", "get_doc", "locate_structure", "list_structures", "inspect_block");

    public static void main(String[] args) throws Exception {
        Path root = root();
        Path a = root.resolve("scripts/lunchtime-kb-mcp");
        Path b = root.resolve("src-server/lunchtime/ai/kb/lunchtime-kb-mcp");
        boolean ha = Files.isRegularFile(a), hb = Files.isRegularFile(b);
        System.out.println("root=" + root + " scripts=" + ha + " src-server=" + hb);
        ok("至少存在一份 lunchtime-kb-mcp", ha || hb);
        if (ha && hb) {
            ok("兩份 lunchtime-kb-mcp 位元組完全相同（過渡期）", Arrays.equals(Files.readAllBytes(a), Files.readAllBytes(b)));
        }
        Path src = ha ? a : b;
        if (ha || hb) {
            String text = Files.readString(src, StandardCharsets.UTF_8);
            for (String t : TOOLS) ok("包含工具定義 " + t, text.contains("\"name\": \"" + t + "\""));
        }
        if (fails > 0) {
            System.err.println("McpScriptSyncTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("McpScriptSyncTest ok");
    }

    static Path root() {
        String r = System.getenv("LUNCHTIME_ROOT");
        if (r != null && !r.isBlank()) return Path.of(r);
        String s = System.getenv("LUNCHTIME_SCRIPTS");
        if (s != null && !s.isBlank() && Path.of(s).getParent() != null) return Path.of(s).getParent();
        return Path.of("").toAbsolutePath();
    }

    private static void ok(String name, boolean cond) {
        System.out.println((cond ? "ok   " : "FAIL ") + name);
        if (!cond) fails++;
    }
}
