package minechatlm;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class AiConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static AiConfig INSTANCE = new AiConfig();
    private static Path root;

    /**
     * Built-in backends: {@code grok} (xAI Grok CLI), {@code codex} (OpenAI Codex CLI,
     * ChatGPT subscription login), {@code claude} (Claude Code CLI, Claude subscription
     * login). Also {@code auto} (prefer grok, then codex, then claude), {@code local},
     * {@code custom} (use command / compactCommand templates), {@code mock}.
     */
    public String backend = "auto";
    /**
     * Absolute path or bare command name. Prefix {@code wsl:} to force calling a CLI
     * installed inside WSL from a Windows-hosted server (e.g. {@code wsl:codex} or
     * {@code wsl:/usr/bin/claude}).
     */
    public String cliPath = "";
    /**
     * When the dedicated server is hosted on Windows, how to reach a WSL-installed CLI:
     * {@code auto} (only if cliPath starts with {@code wsl:}), {@code on}, {@code off}.
     * Ignored when the JVM itself is already running inside WSL.
     */
    public String useWsl = "auto";
    /** Optional WSL distro name for {@code wsl.exe -d}. Empty uses the default distro. */
    public String wslDistro = "";
    /** Extra PATH entries (colon or semicolon separated) prepended when launching the CLI. */
    public String extraPath = "";
    /**
     * Ask-command template. Placeholders: {cli} {prompt_file} {model} {session_id} {resume_flag}.
     * Leave empty for the built-in Grok 1.0.92 headless command.
     * {resume_flag} becomes {@code --resume <id>} when the player already has a session, otherwise empty.
     */
    public String command = "";
    /**
     * Compact-command template. Default sends the {@code /compact} slash command into the same
     * Grok CLI session ({@code grok --resume <id> --prompt-file ...} with file contents {@code /compact}).
     */
    public String compactCommand = "";
    public String model = "";
    /** Reasoning / thinking effort id for the selected CLI (empty = CLI default). */
    public String reasoningEffort = "";
    /** Model context window we compare our running token count against. */
    public int modelContextWindow = 128000;
    /** When our tracked usage reaches this percent of {@link #modelContextWindow}, run CLI {@code /compact}. */
    public int compactThresholdPercent = 60;
    /** After a successful compact, if the CLI does not report a new total, set usage to this percent of the window. */
    public int compactRemainderPercent = 20;
    /**
     * Absolute compact threshold in tokens. 0 means use {@link #compactThresholdPercent}
     * of {@link #modelContextWindow} (default 60% of 128000 ≈ 76800).
     */
    public int compactMaxTokens = 0;
    public int timeoutSeconds = 120;
    public String workingDirectory = "";
    /** Optional modpack name shown in the AI system prompt. */
    public String packName = "";
    public boolean fallbackToLocal = true;
    public int cooldownSeconds = 10;
    public int dailyCap = 40;
    /** Maximum player sessions on the server. 0 = unlimited. */
    public int maxSessions = 0;
    public String dailyCapZone = "Asia/Taipei";
    public int topK = 8;
    public boolean whitelistEnabled = true;
    /**
     * Dedicated/LAN server only: false = this server does not provide AI. Clients with
     * 2.6.0+ then switch to their own local brain (auto mode) instead of asking the server.
     */
    public boolean serverAiEnabled = true;
    /** 2.6.1: locate_structure (worldgen simulation; never exposes the seed). */
    public boolean structureToolsEnabled = true;
    /** Wall-clock budget per structure search (ms), checked per candidate. Must stay below the MCP HTTP timeout (25 s). */
    public int structureSearchBudgetMs = 8000;
    /**
     * Per-image limit (bytes). 2.6.3: images are kept as the original until they exceed this; it is
     * clamped to the transport cap {@link minechatlm.net.ImageFit#MAX_BYTES} (256 × 28 000 = 7 168 000;
     * grok ACP measured to accept &gt; 22 MB). The pre-2.6.3 default 1 500 000 is migrated to the cap.
     */
    public int maxImageBytes = minechatlm.net.ImageFit.MAX_BYTES;
    /** Unused since 2.6.3 (no scaling unless over maxImageBytes); kept so old configs still load. */
    public int maxImageDimension = 1280;
    /** Images a player may attach per calendar day (dailyCapZone). 0 = unlimited. */
    public int imagesPerDay = 20;
    /** Images allowed on a single question. */
    public int maxImagesPerAsk = 3;
    /** If prompt-json (with base64) would exceed this, fall back to resource_link + file path. Windows argv is small. */
    public int maxPromptJsonChars = 20000;

    public static AiConfig get() {
        return INSTANCE;
    }

    public static Path root() {
        return root;
    }

    public static void load(Path gameDir) {
        loadAt(ConfigDir.resolve(gameDir));
    }

    /** Load (or create) config.json under an explicit root; used by the client-side local brain. */
    public static synchronized void loadAt(Path rootDir) {
        root = rootDir.toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
            Files.createDirectories(root.resolve("faq"));
            Files.createDirectories(root.resolve("kb"));
            Files.createDirectories(root.resolve("work"));
            Path path = root.resolve("config.json");
            if (Files.isRegularFile(path)) {
                try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                    AiConfig loaded = GSON.fromJson(reader, AiConfig.class);
                    if (loaded != null) {
                        INSTANCE = loaded;
                    }
                }
            } else {
                INSTANCE = new AiConfig();
                save();
            }
        } catch (Exception e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] config load failed: {}", e.toString());
            INSTANCE = new AiConfig();
        }
        INSTANCE.sanitize();
    }

    /**
     * Re-read {@code config/mine-chat-lm/config.json} into the live instance.
     * Used by the settings 「重新載入」 button so a file written behind the
     * running server is picked up without a restart.
     */
    public static void reloadFromDisk() {
        if (root == null) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] config reload skipped: root not set");
            return;
        }
        Path path = root.resolve("config.json");
        try {
            if (!Files.isRegularFile(path)) {
                MineChatLm.LOGGER.warn("[mine-chat-lm] config reload: {} missing, keeping in-memory values", path);
                INSTANCE.sanitize();
                return;
            }
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                AiConfig loaded = GSON.fromJson(reader, AiConfig.class);
                if (loaded != null) {
                    INSTANCE = loaded;
                    MineChatLm.LOGGER.info("[mine-chat-lm] reloaded {}", path);
                }
            }
        } catch (Exception e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] config reload failed: {}", e.toString());
        }
        INSTANCE.sanitize();
    }

    public void sanitize() {
        if (timeoutSeconds < 15) timeoutSeconds = 15;
        if (timeoutSeconds > 300) timeoutSeconds = 300;
        if (modelContextWindow < 1000) modelContextWindow = 1000;
        if (compactThresholdPercent < 1) compactThresholdPercent = 1;
        if (compactThresholdPercent > 99) compactThresholdPercent = 99;
        if (compactRemainderPercent < 1) compactRemainderPercent = 1;
        if (compactRemainderPercent > 90) compactRemainderPercent = 90;
        if (compactMaxTokens < 0) compactMaxTokens = 0;
        if (compactMaxTokens > 0 && compactMaxTokens < 200) compactMaxTokens = 200;
        if (cooldownSeconds < 0) cooldownSeconds = 0;
        if (dailyCap < 0) dailyCap = 0;
        if (topK < 1) topK = 1;
        if (topK > 20) topK = 20;
        if (dailyCapZone == null || dailyCapZone.isBlank()) dailyCapZone = "Asia/Taipei";
        if (maxImageBytes < 20000) maxImageBytes = 20000;
        if (maxImageBytes == 1500000) maxImageBytes = minechatlm.net.ImageFit.MAX_BYTES; // old default
        if (maxImageBytes > minechatlm.net.ImageFit.MAX_BYTES) maxImageBytes = minechatlm.net.ImageFit.MAX_BYTES;
        if (maxImageDimension < 256) maxImageDimension = 256;
        if (maxImageDimension > 2048) maxImageDimension = 2048;
        if (imagesPerDay < 0) imagesPerDay = 0;
        if (maxImagesPerAsk < 1) maxImagesPerAsk = 1;
        if (maxImagesPerAsk > 8) maxImagesPerAsk = 8;
        if (maxPromptJsonChars < 2000) maxPromptJsonChars = 2000;
        if (maxPromptJsonChars > 100000) maxPromptJsonChars = 100000;
        backend = norm(backend, "auto");
        cliPath = norm(cliPath, "");
        useWsl = norm(useWsl, "auto");
        wslDistro = norm(wslDistro, "");
        extraPath = norm(extraPath, "");
        command = command == null ? "" : WslSupport.stripCr(command);
        compactCommand = compactCommand == null ? "" : WslSupport.stripCr(compactCommand);
        model = norm(model, "");
        reasoningEffort = norm(reasoningEffort, "");
        workingDirectory = workingDirectory == null ? "" : WslSupport.stripCr(workingDirectory).trim();
        dailyCapZone = dailyCapZone == null ? "Asia/Taipei" : WslSupport.stripCr(dailyCapZone).trim();
        if (dailyCapZone.isBlank()) dailyCapZone = "Asia/Taipei";
        String b = backend.toLowerCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("grok", "codex", "claude", "auto", "local", "custom", "mock").contains(b)) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] unknown backend '{}', falling back to auto", backend);
            backend = "auto";
        } else {
            backend = b;
        }
        String w = useWsl.toLowerCase(java.util.Locale.ROOT);
        if (java.util.Set.of("on", "true", "1", "always").contains(w)) useWsl = "on";
        else if (java.util.Set.of("off", "false", "0", "never").contains(w)) useWsl = "off";
        else useWsl = "auto";
    }

    private static String norm(String s, String def) {
        if (s == null) return def;
        String t = WslSupport.stripCr(s).trim();
        return t.isBlank() ? def : t;
    }

    public static void save() {
        if (root == null) return;
        try {
            Files.createDirectories(root);
            try (Writer writer = Files.newBufferedWriter(root.resolve("config.json"), StandardCharsets.UTF_8)) {
                GSON.toJson(INSTANCE, writer);
            }
        } catch (Exception e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] config save failed: {}", e.toString());
        }
    }

    public Path workDir() {
        Path p;
        if (workingDirectory != null && !workingDirectory.isBlank()) {
            p = Path.of(workingDirectory);
        } else {
            p = root.resolve("work");
        }
        return p.toAbsolutePath().normalize();
    }

    public int compactThresholdTokens() {
        if (compactMaxTokens > 0) return compactMaxTokens;
        return (int) (modelContextWindow * (compactThresholdPercent / 100.0));
    }

    public int compactRemainderTokens() {
        return (int) (modelContextWindow * (compactRemainderPercent / 100.0));
    }
}
