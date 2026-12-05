package minechatlm;

import com.google.gson.Gson;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Writes project-scoped MCP config so grok / claude / codex can call mine_chat_lm_kb tools. */
public final class McpSupport {
    public static final String SERVER_NAME = "mine_chat_lm_kb";

    private McpSupport() {}

    public static Path scriptInWork(Path work) {
        return work.resolve("mine-chat-lm-kb-mcp");
    }

    public static Path resolveScript(Path work) {
        List<Path> cands = new ArrayList<>();
        String env = System.getenv("MINE_CHAT_LM_SCRIPTS");
        if (env != null && !env.isBlank()) cands.add(Path.of(env).resolve("mine-chat-lm-kb-mcp"));
        if (work != null) cands.add(work.resolve("mine-chat-lm-kb-mcp"));
        String cli = AiConfig.get().cliPath;
        if (cli != null && !cli.isBlank()) {
            try { cands.add(Path.of(cli).toAbsolutePath().getParent().resolve("mine-chat-lm-kb-mcp")); }
            catch (Exception ignored) {}
        }
        for (Path p : cands) {
            if (p != null && Files.isRegularFile(p)) return p.toAbsolutePath().normalize();
        }
        return work == null ? null : work.resolve("mine-chat-lm-kb-mcp");
    }

    /**
     * 2.6.1: the work-dir copy used to win over the jar's bundled script forever, so upgrading the mod
     * never updated mine-chat-lm-kb-mcp (new tools such as locate_structure stayed invisible to the CLI).
     * Order now: MINE_CHAT_LM_SCRIPTS override (dev) > bundled resource (refreshed when it differs) >
     * script next to the CLI (only if nothing else exists).
     */
    public static Path extractScript(Path work) {
        if (work == null) return null;
        try {
            Files.createDirectories(work);
            Path dest = work.resolve("mine-chat-lm-kb-mcp");
            Path override = null;
            String env = System.getenv("MINE_CHAT_LM_SCRIPTS");
            if (env != null && !env.isBlank()) {
                Path p = Path.of(env).resolve("mine-chat-lm-kb-mcp");
                if (Files.isRegularFile(p)) override = p.toAbsolutePath().normalize();
            }
            byte[] bundled = null;
            if (override == null) {
                try (InputStream in = McpSupport.class.getResourceAsStream("/minechatlm/kb/mine-chat-lm-kb-mcp")) {
                    if (in != null) bundled = in.readAllBytes();
                }
            }
            if (override != null) {
                if (!override.equals(dest.toAbsolutePath().normalize()))
                    Files.copy(override, dest, StandardCopyOption.REPLACE_EXISTING);
            } else if (bundled != null) {
                byte[] cur = Files.isRegularFile(dest) ? Files.readAllBytes(dest) : null;
                if (cur == null || !java.util.Arrays.equals(cur, bundled)) {
                    Path tmp = work.resolve("mine-chat-lm-kb-mcp.tmp");
                    Files.write(tmp, bundled);
                    Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
                    MineChatLm.LOGGER.info("[mine-chat-lm] MCP script refreshed from jar -> {}", dest);
                }
            } else if (!Files.isRegularFile(dest)) {
                Path src = resolveScript(work);
                if (src != null && Files.isRegularFile(src) && !src.equals(dest.toAbsolutePath().normalize()))
                    Files.copy(src, dest, StandardCopyOption.REPLACE_EXISTING);
            }
            if (Files.isRegularFile(dest)) {
                dest.toFile().setExecutable(true);
                return dest.toAbsolutePath().normalize();
            }
        } catch (Exception e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] MCP script extract failed: {}", e.toString());
        }
        return resolveScript(work);
    }

    public static void writeProjectConfig(Path work) {
        if (work == null) return;
        writeResearchSkill(work);
        try {
            Files.createDirectories(work);
            Path script = extractScript(work);
            if (script == null || !Files.isRegularFile(script)) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] MCP script missing, skip config");
                return;
            }
            String py = python();
            String endpoint = KbGateway.url();
            String token = KbGateway.token() == null ? "" : KbGateway.token();
            Path snap = AiConfig.root() == null ? work : AiConfig.root().resolve("kb").resolve("snapshot");
            String snapS = snap.toAbsolutePath().normalize().toString().replace("\\", "\\\\").replace("\"", "\\\"");
            String scriptS = script.toString().replace("\\", "\\\\").replace("\"", "\\\"");
            String pyS = py.replace("\\", "\\\\").replace("\"", "\\\"");

            Path grokDir = work.resolve(".grok");
            Files.createDirectories(grokDir);
            String toml = "[mcp_servers." + SERVER_NAME + "]\n"
                    + "command = \"" + pyS + "\"\n"
                    + "args = [\"" + scriptS + "\"]\n"
                    + "startup_timeout_sec = 20\n"
                    + "tool_timeout_sec = 30\n"
                    + "[mcp_servers." + SERVER_NAME + ".env]\n"
                    + "MINE_CHAT_LM_KB_ENDPOINT = \"" + endpoint + "\"\n"
                    + "MINE_CHAT_LM_KB_TOKEN = \"" + token + "\"\n"
                    + "MINE_CHAT_LM_KB_DIR = \"" + snapS + "\"\n";
            writeIfChanged(grokDir.resolve("config.toml"), toml);

            String json = "{\n"
                    + "  \"mcpServers\": {\n"
                    + "    \"" + SERVER_NAME + "\": {\n"
                    + "      \"command\": \"" + pyS + "\",\n"
                    + "      \"args\": [\"" + scriptS + "\"],\n"
                    + "      \"env\": {\n"
                    + "        \"MINE_CHAT_LM_KB_ENDPOINT\": \"" + endpoint + "\",\n"
                    + "        \"MINE_CHAT_LM_KB_TOKEN\": \"" + token + "\",\n"
                    + "        \"MINE_CHAT_LM_KB_DIR\": \"" + snapS + "\"\n"
                    + "      }\n"
                    + "    }\n"
                    + "  }\n"
                    + "}\n";
            writeIfChanged(work.resolve(".mcp.json"), json);
        } catch (Exception e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] MCP config write failed: {}", e.toString());
        }
    }

    /** Players' CLIs read these shared files while others start: never truncate them in place. */
    private static void writeIfChanged(Path target, String text) throws IOException {
        if (Files.isRegularFile(target) && Files.readString(target, StandardCharsets.UTF_8).equals(text)) return;
        Path tmp = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    static ClaudeHook writeClaudeHook(Path work, boolean viaWsl, UUID player) throws IOException {
        var hook = new ClaudeHook(Files.createTempDirectory(work, ".tool-review-"), player);
        try {
            Files.writeString(hook.script(), ToolPolicy.claudeHook(), StandardCharsets.UTF_8);
            String path = WslSupport.toCliPath(hook.script(), viaWsl).replace('\\', '/');
            String command = (viaWsl ? "python3" : python()) + " " + WslSupport.shellQuote(path);
            var handler = Map.of("type", "command", "command", command);
            var settings = Map.of("hooks", Map.of("PreToolUse", List.of(Map.of("hooks", List.of(handler)))));
            Files.writeString(hook.settings(), new Gson().toJson(settings), StandardCharsets.UTF_8);
            return hook;
        } catch (IOException e) {
            hook.close();
            throw e;
        }
    }

    record ClaudeHook(Path dir, UUID player) implements AutoCloseable {
        Path settings() { return dir.resolve("settings.json"); }
        private Path script() { return dir.resolve("pre-tool-use.py"); }

        @Override
        public void close() {
            Path blocked = dir.resolve("blocked.jsonl");
            try {
                if (Files.exists(blocked)) {
                    for (String line : Files.readAllLines(blocked, StandardCharsets.UTF_8)) {
                        var entry = JsonParser.parseString(line).getAsJsonArray();
                        ToolPolicy.record(player, "claude", entry.get(0).getAsString(), entry.get(1).getAsString());
                    }
                }
            } catch (IOException | RuntimeException e) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] Claude hook log read failed: {}", e.toString());
            } finally {
                for (Path path : List.of(blocked, script(), settings(), dir)) {
                    try { Files.deleteIfExists(path); }
                    catch (IOException e) {
                        MineChatLm.LOGGER.warn("[mine-chat-lm] Claude hook cleanup failed: {}", e.toString());
                    }
                }
            }
        }
    }

    private static void writeResearchSkill(Path work) {
        String skill = "skills/mine-chat-lm-research/SKILL.md";
        try (InputStream in = McpSupport.class.getResourceAsStream("/minechatlm/" + skill)) {
            if (in == null) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] bundled research skill missing");
                return;
            }
            byte[] content = in.readAllBytes();
            for (String cli : List.of(".claude", ".agents", ".grok")) {
                Path dest = work.resolve(cli).resolve(skill);
                Files.createDirectories(dest.getParent());
                Files.write(dest, content);
            }
        } catch (IOException e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] research skill write failed: {}", e.toString());
        }
    }

    /** Name used for the server passed in ACP session/new.mcpServers (must differ from the project file's). */
    public static final String ACP_SERVER_NAME = "mine_chat_lm_kb_acp";

    /**
     * 2.6.3: grok skips repo-local MCP config in folders the user never trusted, so the KB tools
     * were never loaded. ACP sessions get the server explicitly (stdio McpServer, ACP spec).
     */
    public static com.google.gson.JsonArray acpServers(Path work) { return acpServers(work, false); }

    /** @param viaWsl grok runs inside WSL: Linux python and /mnt/... paths (endpoint falls back to the snapshot). */
    public static com.google.gson.JsonArray acpServers(Path work, boolean viaWsl) {
        return acpServers(work, viaWsl, "");
    }

    static com.google.gson.JsonArray acpServers(Path work, boolean viaWsl, String mcpKey) {
        com.google.gson.JsonArray arr = new com.google.gson.JsonArray();
        try {
            Path script = extractScript(work);
            if (script == null || !Files.isRegularFile(script)) return arr;
            Path snap = AiConfig.root() == null ? work : AiConfig.root().resolve("kb").resolve("snapshot");
            if (!viaWsl && !pythonAvailable()) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] KB tools unavailable: no python3/python/py on PATH");
                return arr;
            }
            com.google.gson.JsonObject s = new com.google.gson.JsonObject();
            s.addProperty("name", ACP_SERVER_NAME);
            s.addProperty("command", viaWsl ? "python3" : python());
            com.google.gson.JsonArray args = new com.google.gson.JsonArray();
            args.add(WslSupport.toCliPath(script, viaWsl));
            s.add("args", args);
            com.google.gson.JsonArray env = new com.google.gson.JsonArray();
            String[][] kv = {
                    {"MINE_CHAT_LM_KB_ENDPOINT", KbGateway.url()},
                    {"MINE_CHAT_LM_KB_TOKEN", KbGateway.token() == null ? "" : KbGateway.token()},
                    {"MINE_CHAT_LM_KB_DIR", WslSupport.toCliPath(snap, viaWsl)},
                    {"MINE_CHAT_LM_ASK_ID", mcpKey.isEmpty() ? "" : "slot:" + mcpKey},
            };
            for (String[] e : kv) {
                com.google.gson.JsonObject o = new com.google.gson.JsonObject();
                o.addProperty("name", e[0]);
                o.addProperty("value", e[1] == null ? "" : e[1]);
                env.add(o);
            }
            s.add("env", env);
            arr.add(s);
        } catch (Exception e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] ACP MCP server spec failed: {}", e.toString());
        }
        return arr;
    }

    private static volatile String PYTHON;
    private static volatile Boolean PYTHON_OK;

    /** Status line suffix for the UI ("" when fine or not checked yet). Never blocks. */
    public static String toolStatus() {
        Boolean ok = PYTHON_OK;
        return Boolean.FALSE.equals(ok) ? "KB 工具不可用：開服電腦找不到 python3／python／py（請安裝 Python 3）" : "";
    }

    public static boolean pythonAvailable() {
        python();
        return Boolean.TRUE.equals(PYTHON_OK);
    }

    /** Warm the python check off the game threads (server start). */
    public static void warmAsync() {
        Thread t = new Thread(McpSupport::python, "mine-chat-lm-python-check");
        t.setDaemon(true);
        t.start();
    }

    /** Cached; each probe has a 5 s cap (this used to waitFor() without a timeout). */
    private static synchronized String python() {
        String cached = PYTHON;
        if (cached != null) return cached;
        String[] cands = WslSupport.isWindows() ? new String[] {"python", "py", "python3"} : new String[] {"python3", "python"};
        for (String c : cands) {
            try {
                Process p = new ProcessBuilder(c, "-c", "import sys; sys.exit(0 if sys.version_info[0] >= 3 else 1)")
                        .redirectErrorStream(true).start();
                if (p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0) {
                    PYTHON_OK = true;
                    MineChatLm.LOGGER.info("[mine-chat-lm] python check: '{}' OK -> KB MCP tools available to the CLI", c);
                    return PYTHON = c;
                }
                p.destroyForcibly();
            } catch (Exception ignored) {}
        }
        PYTHON_OK = false;
        MineChatLm.LOGGER.warn("[mine-chat-lm] no python3/python/py found: KB MCP tools will be unavailable to the CLI");
        return PYTHON = "python3";
    }
}
