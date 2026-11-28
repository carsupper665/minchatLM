package lunchtime.ai;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** Writes project-scoped MCP config so grok / claude / codex can call lunchtime_kb tools. */
public final class McpSupport {
    public static final String SERVER_NAME = "lunchtime_kb";

    private McpSupport() {}

    public static Path scriptInWork(Path work) {
        return work.resolve("lunchtime-kb-mcp");
    }

    public static Path resolveScript(Path work) {
        List<Path> cands = new ArrayList<>();
        String env = System.getenv("LUNCHTIME_SCRIPTS");
        if (env != null && !env.isBlank()) cands.add(Path.of(env).resolve("lunchtime-kb-mcp"));
        if (work != null) cands.add(work.resolve("lunchtime-kb-mcp"));
        String cli = AiConfig.get().cliPath;
        if (cli != null && !cli.isBlank()) {
            try { cands.add(Path.of(cli).toAbsolutePath().getParent().resolve("lunchtime-kb-mcp")); }
            catch (Exception ignored) {}
        }
        for (Path p : cands) {
            if (p != null && Files.isRegularFile(p)) return p.toAbsolutePath().normalize();
        }
        return work == null ? null : work.resolve("lunchtime-kb-mcp");
    }

    public static Path extractScript(Path work) {
        if (work == null) return null;
        try {
            Files.createDirectories(work);
            Path dest = work.resolve("lunchtime-kb-mcp");
            Path src = resolveScript(work);
            if (src != null && Files.isRegularFile(src) && !src.equals(dest)) {
                Files.copy(src, dest, StandardCopyOption.REPLACE_EXISTING);
            } else if (!Files.isRegularFile(dest)) {
                try (InputStream in = McpSupport.class.getResourceAsStream("/lunchtime/ai/kb/lunchtime-kb-mcp")) {
                    if (in != null) Files.copy(in, dest, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            if (Files.isRegularFile(dest)) {
                dest.toFile().setExecutable(true);
                return dest.toAbsolutePath().normalize();
            }
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] MCP script extract failed: {}", e.toString());
        }
        return resolveScript(work);
    }

    public static void writeProjectConfig(Path work) {
        if (work == null) return;
        try {
            Files.createDirectories(work);
            Path script = extractScript(work);
            if (script == null || !Files.isRegularFile(script)) {
                LunchtimeAi.LOGGER.warn("[lunchtime-ai] MCP script missing, skip config");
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
                    + "LUNCHTIME_KB_ENDPOINT = \"" + endpoint + "\"\n"
                    + "LUNCHTIME_KB_TOKEN = \"" + token + "\"\n"
                    + "LUNCHTIME_KB_DIR = \"" + snapS + "\"\n";
            Files.writeString(grokDir.resolve("config.toml"), toml, StandardCharsets.UTF_8);

            String json = "{\n"
                    + "  \"mcpServers\": {\n"
                    + "    \"" + SERVER_NAME + "\": {\n"
                    + "      \"command\": \"" + pyS + "\",\n"
                    + "      \"args\": [\"" + scriptS + "\"],\n"
                    + "      \"env\": {\n"
                    + "        \"LUNCHTIME_KB_ENDPOINT\": \"" + endpoint + "\",\n"
                    + "        \"LUNCHTIME_KB_TOKEN\": \"" + token + "\",\n"
                    + "        \"LUNCHTIME_KB_DIR\": \"" + snapS + "\"\n"
                    + "      }\n"
                    + "    }\n"
                    + "  }\n"
                    + "}\n";
            Files.writeString(work.resolve(".mcp.json"), json, StandardCharsets.UTF_8);
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] MCP config write failed: {}", e.toString());
        }
    }

    private static String python() {
        for (String c : new String[] {"python3", "python"}) {
            try {
                Process p = new ProcessBuilder(c, "-c", "import sys; sys.exit(0)").start();
                if (p.waitFor() == 0) return c;
            } catch (Exception ignored) {}
        }
        return "python3";
    }
}
