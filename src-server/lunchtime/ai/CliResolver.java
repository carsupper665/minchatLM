package lunchtime.ai;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class CliResolver {
    private CliResolver() {}

    /**
     * Official Grok CLI 1.0.92: {@code --prompt-file} is already single-turn (do not also pass {@code --single}).
     * New session: omit resume. Existing session: {@code --resume <uuid>}.
     * JSON includes {@code sessionId} and {@code usage}.
     */
    public static final String DEFAULT_ASK =
            "{cli} --prompt-file {prompt_file} --output-format json --permission-mode dontAsk --no-plan --disable-web-search {resume_flag}";

    /** Headless slash command: a prompt that is exactly {@code /compact} compresses that session. */
    public static final String DEFAULT_COMPACT =
            "{cli} --prompt-file {prompt_file} --output-format json --permission-mode dontAsk --no-plan --disable-web-search {resume_flag}";

    public static final class Resolved {
        /** Path as seen by the JVM. May not exist on a Windows host when {@link #viaWsl} is true. */
        public final Path path;
        public final boolean viaWsl;
        /** First argv for the CLI itself (Linux path or Windows path). */
        public final String invoke;

        Resolved(Path path, boolean viaWsl, String invoke) {
            this.path = path;
            this.viaWsl = viaWsl;
            this.invoke = invoke;
        }

        public boolean usable() {
            if (invoke == null || invoke.isBlank()) return false;
            if (viaWsl) return true;
            return path != null && Files.isRegularFile(path);
        }

        @Override
        public String toString() {
            if (!usable()) return "(missing)";
            return viaWsl ? ("wsl:" + invoke) : path.toString();
        }
    }

    public static Path resolve(AiConfig config) {
        Resolved r = resolveEx(config);
        return r == null || !r.usable() || r.viaWsl ? (r == null ? null : r.path) : r.path;
    }

    /* 2.6.3: resolveEx may spawn bash/wsl ("which"), so game main threads use cached(). */
    private static final class Cache {
        final String key; final Resolved value; final long at;
        Cache(String key, Resolved value, long at) { this.key = key; this.value = value; this.at = at; }
    }
    private static volatile Cache CACHE;
    private static final java.util.concurrent.atomic.AtomicBoolean RESOLVING = new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.ExecutorService RESOLVER = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lunchtime-ai-cli-resolve");
        t.setDaemon(true);
        return t;
    });

    static String cacheKey(AiConfig c) {
        return c == null ? "" : (c.backend + "|" + c.cliPath + "|" + c.useWsl + "|" + c.wslDistro);
    }

    /** True while a background resolve for the current config has not finished yet. */
    public static boolean pending(AiConfig config) {
        Cache c = CACHE;
        return config != null && (c == null || !c.key.equals(cacheKey(config)));
    }

    /**
     * Never spawns a process on the calling thread. Returns the last result for this config
     * (refreshing in the background when stale or missing); null while the first lookup runs.
     */
    public static Resolved cached(AiConfig config) {
        if (config == null) return null;
        String key = cacheKey(config);
        Cache c = CACHE;
        long now = System.currentTimeMillis();
        if (c != null && c.key.equals(key)) {
            boolean stale = (c.value == null || !c.value.usable()) ? now - c.at > 30_000 : now - c.at > 300_000;
            if (stale) warmAsync(config);
            return c.value;
        }
        warmAsync(config);
        return null;
    }

    public static void warmAsync(AiConfig config) {
        if (config == null || !RESOLVING.compareAndSet(false, true)) return;
        RESOLVER.execute(() -> {
            try {
                Resolved r = resolveEx(config);
                // 2.6.3: warm the resident-CLI probe too, so the first ask does not wait for it.
                if (r != null && r.usable()) CliResident.probeAsync(r, kindOf(config, r));
            }
            catch (Exception e) { LunchtimeAi.LOGGER.debug("[lunchtime-ai] cli resolve failed: {}", e.toString()); }
            finally { RESOLVING.set(false); }
        });
    }

    public static Resolved resolveEx(AiConfig config) {
        Resolved r = resolveUncached(config);
        if (config != null) CACHE = new Cache(cacheKey(config), r, System.currentTimeMillis());
        return r;
    }

    private static Resolved resolveUncached(AiConfig config) {
        if (config == null) {
            return null;
        }
        String raw = config.cliPath == null ? "" : WslSupport.stripCr(config.cliPath).trim();
        boolean forceWsl = raw.toLowerCase(Locale.ROOT).startsWith("wsl:");
        if (forceWsl) {
            String linux = raw.substring(4).trim();
            if (linux.isBlank()) {
                linux = firstName(config);
            }
            if (linux.startsWith("/")) {
                return new Resolved(Path.of(linux), true, linux);
            }
            Path found = WslSupport.whichInWsl(config, linux);
            if (found != null) {
                return new Resolved(found, true, found.toString());
            }
            return new Resolved(Path.of(linux), true, linux);
        }

        if (!raw.isBlank()) {
            Path explicit = Path.of(raw);
            try {
                if (Files.isRegularFile(explicit)) {
                    return new Resolved(explicit.toAbsolutePath().normalize(), false,
                            explicit.toAbsolutePath().normalize().toString());
                }
            } catch (Exception ignored) {
            }
        }

        boolean wantWsl = WslSupport.shouldUseWsl(config)
                || "on".equalsIgnoreCase(config.useWsl);
        if (WslSupport.isWindows() && wantWsl) {
            for (String name : namesFor(config)) {
                Path found = WslSupport.whichInWsl(config, name);
                if (found != null) {
                    return new Resolved(found, true, found.toString());
                }
            }
        }

        for (String name : namesFor(config)) {
            Path found = findOnPath(name);
            if (found != null) {
                return new Resolved(found, false, found.toString());
            }
            Path login = WslSupport.whichLoginShell(name);
            if (login != null) {
                return new Resolved(login, false, login.toString());
            }
        }

        // auto on Windows: last try WSL even if useWsl is auto and cliPath was empty
        if (WslSupport.isWindows() && WslSupport.findWslExe() != null
                && !"off".equalsIgnoreCase(config.useWsl)) {
            for (String name : namesFor(config)) {
                Path found = WslSupport.whichInWsl(config, name);
                if (found != null) {
                    return new Resolved(found, true, found.toString());
                }
            }
        }
        return null;
    }

    static List<String> namesFor(AiConfig config) {
        String backend = config.backend == null ? "auto" : config.backend.toLowerCase(Locale.ROOT);
        List<String> names = new ArrayList<>();
        switch (backend) {
            case "codex" -> names.add("codex");
            case "claude" -> names.add("claude");
            case "grok" -> names.add("grok");
            case "cursor" -> {
                names.add("agent");
                names.add("cursor-agent");
            }
            case "gemini" -> names.add("gemini");
            default -> {
                // auto / custom / mock: prefer grok, then the new backends
                names.add("grok");
                names.add("codex");
                names.add("claude");
            }
        }
        return names;
    }

    static String firstName(AiConfig config) {
        List<String> n = namesFor(config);
        return n.isEmpty() ? "grok" : n.get(0);
    }

    public static String kindOf(AiConfig config, Resolved resolved) {
        String backend = config.backend == null ? "auto" : config.backend.toLowerCase(Locale.ROOT);
        if ("codex".equals(backend) || "claude".equals(backend) || "grok".equals(backend)) {
            return backend;
        }
        String hint = "";
        if (resolved != null && resolved.invoke != null) {
            hint = resolved.invoke.toLowerCase(Locale.ROOT);
        }
        if (hint.contains("codex")) return "codex";
        if (hint.contains("claude")) return "claude";
        if (hint.contains("grok")) return "grok";
        if ("auto".equals(backend) || "mock".equals(backend) || "custom".equals(backend)) {
            return hint.contains("codex") ? "codex" : hint.contains("claude") ? "claude" : "grok";
        }
        return "grok";
    }

    public static String labelOf(String kind) {
        return switch (kind == null ? "" : kind.toLowerCase(Locale.ROOT)) {
            case "codex" -> "OpenAI Codex CLI";
            case "claude" -> "Claude Code CLI";
            case "grok" -> "Grok CLI";
            default -> kind == null || kind.isBlank() ? "（未選定）" : kind;
        };
    }

    public static Path findOnPath(String name) {
        List<Path> candidates = new ArrayList<>();
        String pathEnv = System.getenv("PATH");
        String sep = isWindows() ? ";" : ":";
        if (pathEnv != null) {
            for (String dir : pathEnv.split(sep)) {
                if (dir.isBlank()) continue;
                candidates.add(Path.of(dir, name));
                if (isWindows()) {
                    candidates.add(Path.of(dir, name + ".exe"));
                    candidates.add(Path.of(dir, name + ".cmd"));
                    candidates.add(Path.of(dir, name + ".bat"));
                }
            }
        }
        String home = System.getProperty("user.home", "");
        if (!home.isBlank()) {
            Path h = Path.of(home);
            candidates.add(h.resolve(".local/bin").resolve(name));
            candidates.add(h.resolve(".grok/bin").resolve(name));
            candidates.add(h.resolve(".npm-global/bin").resolve(name));
            candidates.add(h.resolve(".nvm/current/bin").resolve(name));
        }
        candidates.add(Path.of("/usr/local/bin", name));
        candidates.add(Path.of("/usr/bin", name));
        for (Path candidate : candidates) {
            try {
                if (Files.isRegularFile(candidate) && (Files.isExecutable(candidate) || isWindows())) {
                    return candidate.toAbsolutePath().normalize();
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    public static boolean isWindows() {
        return WslSupport.isWindows();
    }
}
