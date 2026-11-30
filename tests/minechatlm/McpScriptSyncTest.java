package minechatlm;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * T-03 / REV-04：mine-chat-lm-kb-mcp 腳本單一來源一致性檢查（純 JDK）。
 *
 * <p>過渡期兩份檔案並存時，兩者必須位元組完全相同；整併成單一來源後（刪除其一），
 * 至少要有一份存在，且工具定義須與 KbTools.dispatch 完全一致。
 */
public final class McpScriptSyncTest {
    private static int fails = 0;
    static final List<String> TOOLS = List.of("search_items", "get_item",
            "search_docs", "get_doc", "locate_structure", "locate_biome", "world_info", "slime_chunks", "world_spawn", "locate_feature", "locate_carver",
            "find_mod_class", "read_class_source",
            "list_mods", "list_files", "read_file", "resolve_tag", "loot_chances", "enchant_check", "list_recipes",
            "lookup_lang", "find_references", "save_web_note");
    private static final Pattern MCP_LIST = Pattern.compile("(?ms)^TOOLS\\s*=\\s*\\[(.*?)^\\]");
    private static final Pattern MCP_NAME = Pattern.compile("[\"']name[\"']\\s*:\\s*[\"']([^\"']+)[\"']");
    private static final Pattern DISPATCH_SWITCH = Pattern.compile(
            "(?s)\\bdispatch\\([^)]*\\)\\s*\\{[^}]*?return\\s+switch\\s*\\(n\\)\\s*\\{(.*?)\\bdefault\\s*->");
    private static final Pattern DISPATCH_CASE = Pattern.compile("\\bcase\\s+((?:\"[^\"]+\"\\s*,\\s*)*\"[^\"]+\")\\s*->");
    private static final Pattern STRING = Pattern.compile("\"([^\"]+)\"");

    public static void main(String[] args) throws Exception {
        Path root = root();
        Path a = root.resolve("scripts/mine-chat-lm-kb-mcp");
        Path b = root.resolve("src-server/minechatlm/kb/mine-chat-lm-kb-mcp");
        boolean ha = Files.isRegularFile(a), hb = Files.isRegularFile(b);
        System.out.println("root=" + root + " scripts=" + ha + " src-server=" + hb);
        ok("至少存在一份 mine-chat-lm-kb-mcp", ha || hb);
        if (ha && hb) {
            ok("兩份 mine-chat-lm-kb-mcp 位元組完全相同（過渡期）", Arrays.equals(Files.readAllBytes(a), Files.readAllBytes(b)));
        }
        Path src = ha ? a : b;
        if (ha || hb) {
            String text = Files.readString(src, StandardCharsets.UTF_8);
            var list = MCP_LIST.matcher(text);
            Set<String> mcpTools = list.find() ? names(MCP_NAME, list.group(1)) : Set.of();
            ok("MCP 工具集合無多餘或遺漏 (" + mcpTools + ")", mcpTools.equals(Set.copyOf(TOOLS)));

            Path kbTools = root.resolve("src-server/minechatlm/KbTools.java");
            ok("存在 KbTools.java", Files.isRegularFile(kbTools));
            if (Files.isRegularFile(kbTools)) {
                String java = Files.readString(kbTools, StandardCharsets.UTF_8);
                Set<String> javaTools = dispatchTools(java);
                ok("KbTools.dispatch 與 MCP 工具清單完全一致 (" + javaTools + ")", javaTools.equals(mcpTools));
            }
        }
        if (fails > 0) {
            System.err.println("McpScriptSyncTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("McpScriptSyncTest ok");
    }

    private static Set<String> dispatchTools(String java) {
        var dispatch = DISPATCH_SWITCH.matcher(java);
        Set<String> tools = new LinkedHashSet<>();
        if (dispatch.find()) {
            var cases = DISPATCH_CASE.matcher(dispatch.group(1));
            while (cases.find()) tools.addAll(names(STRING, cases.group(1)));
        }
        return tools;
    }

    private static Set<String> names(Pattern pattern, String text) {
        Set<String> names = new LinkedHashSet<>();
        var matcher = pattern.matcher(text);
        while (matcher.find()) names.add(matcher.group(1));
        return names;
    }

    static Path root() {
        String r = System.getenv("MINE_CHAT_LM_ROOT");
        if (r != null && !r.isBlank()) return Path.of(r);
        String p = System.getProperty("minechatlm.root");
        if (p != null && !p.isBlank()) return Path.of(p);
        String s = System.getenv("MINE_CHAT_LM_SCRIPTS");
        if (s != null && !s.isBlank() && Path.of(s).getParent() != null) return Path.of(s).getParent();
        return Path.of("").toAbsolutePath();
    }

    private static void ok(String name, boolean cond) {
        System.out.println((cond ? "ok   " : "FAIL ") + name);
        if (!cond) fails++;
    }
}
