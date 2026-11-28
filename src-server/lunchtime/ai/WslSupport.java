package lunchtime.ai;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * WSL / Windows path and process helpers.
 *
 * Verified conceptually (box is Linux, not WSL or Windows):
 *  - A dedicated server running <em>inside</em> WSL is a normal Linux process;
 *    the usual issues are login-shell PATH, CRLF in edited files, and Windows
 *    paths leaking into config.
 *  - A dedicated server running on Windows can optionally call a CLI that was
 *    installed inside WSL via {@code wsl.exe [-d Distro] -e ...} or
 *    {@code wsl.exe -e bash -lc '...'}.
 */
public final class WslSupport {
    private WslSupport() {}

    public static boolean isWindows() {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase(Locale.ROOT).contains("win");
    }

    /**
     * True when this JVM is itself running under WSL (Ubuntu on Windows, etc.).
     * Reads {@code /proc/version} and {@code /proc/sys/kernel/osrelease}.
     */
    public static boolean isWsl() {
        if (isWindows()) {
            return false;
        }
        return looksLikeWsl(readFirst("/proc/version"))
                || looksLikeWsl(readFirst("/proc/sys/kernel/osrelease"));
    }

    static boolean looksLikeWsl(String s) {
        if (s == null || s.isBlank()) {
            return false;
        }
        String u = s.toLowerCase(Locale.ROOT);
        return u.contains("microsoft") || u.contains("wsl");
    }

    public static boolean shouldUseWsl(AiConfig cfg) {
        if (!isWindows()) {
            return false;
        }
        String mode = cfg.useWsl == null ? "auto" : cfg.useWsl.trim().toLowerCase(Locale.ROOT);
        if ("off".equals(mode) || "false".equals(mode) || "0".equals(mode) || "never".equals(mode)) {
            return false;
        }
        if ("on".equals(mode) || "true".equals(mode) || "1".equals(mode) || "always".equals(mode)) {
            return findWslExe() != null;
        }
        // auto: if cliPath is wsl:... or a native Windows CLI was not found later
        String path = cfg.cliPath == null ? "" : cfg.cliPath.trim();
        return path.toLowerCase(Locale.ROOT).startsWith("wsl:") || path.toLowerCase(Locale.ROOT).startsWith("wsl.exe");
    }

    public static Path findWslExe() {
        if (!isWindows()) {
            return null;
        }
        String sys = System.getenv("SystemRoot");
        if (sys != null) {
            Path p = Path.of(sys, "System32", "wsl.exe");
            if (Files.isRegularFile(p)) {
                return p;
            }
            p = Path.of(sys, "Sysnative", "wsl.exe");
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return whichOnPath("wsl.exe");
    }

    static Path whichOnPath(String name) {
        if (name == null || name.isBlank()) return null;
        List<Path> dirs = new ArrayList<>();
        String path = System.getenv("PATH");
        String sep = isWindows() ? ";" : ":";
        if (path != null) {
            for (String dir : path.split(sep)) {
                if (!dir.isBlank()) dirs.add(Path.of(dir));
            }
        }
        String home = System.getProperty("user.home", "");
        if (!home.isBlank()) {
            Path h = Path.of(home);
            dirs.add(h.resolve(".local/bin"));
            dirs.add(h.resolve(".grok/bin"));
            dirs.add(h.resolve(".npm-global/bin"));
            dirs.add(h.resolve(".nvm/current/bin"));
        }
        dirs.add(Path.of("/usr/local/bin"));
        dirs.add(Path.of("/usr/bin"));
        String pathext = isWindows() ? System.getenv().getOrDefault("PATHEXT", ".EXE;.CMD;.BAT") : "";
        List<String> extras = new ArrayList<>();
        extras.add("");
        if (isWindows()) {
            for (String e : pathext.split(";")) if (!e.isBlank()) extras.add(e);
            if (!extras.contains(".exe") && !extras.contains(".EXE")) extras.add(".exe");
            if (!extras.contains(".cmd") && !extras.contains(".CMD")) extras.add(".cmd");
            if (!extras.contains(".bat") && !extras.contains(".BAT")) extras.add(".bat");
        }
        for (Path dir : dirs) {
            for (String ext : extras) {
                Path p = dir.resolve(name + ext);
                try {
                    if (Files.isRegularFile(p) && (Files.isExecutable(p) || isWindows())) {
                        return p.toAbsolutePath().normalize();
                    }
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    /**
     * Resolve a command name via a login shell so WSL/Ubuntu user PATH
     * (nvm, npm -g prefix, ~/.local/bin) is visible even when the server
     * was started from a non-login systemd/tmux/Forge wrapper.
     */
    public static Path whichLoginShell(String name) {
        if (name == null || name.isBlank() || name.contains("/") || name.contains("\\")) {
            return null;
        }
        String shell = isWindows() ? null : "bash";
        if (shell == null) {
            return null;
        }
        try {
            CliExec.Out out = CliExec.run(List.of(shell, "-lc", "command -v " + shellQuote(name)), null, 8_000, true);
            String text = out.stdout.trim();
            if (!out.timedOut && out.exitCode == 0 && !text.isBlank() && !text.contains("\n")) {
                Path path = Path.of(text);
                if (Files.isRegularFile(path)) return path.toAbsolutePath().normalize();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Resolve {@code command -v name} inside the default (or configured) WSL distro. */
    public static Path whichInWsl(AiConfig cfg, String name) {
        Path wsl = findWslExe();
        if (wsl == null || name == null || name.isBlank()) {
            return null;
        }
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(wsl.toString());
            if (cfg.wslDistro != null && !cfg.wslDistro.isBlank()) {
                cmd.add("-d");
                cmd.add(cfg.wslDistro.trim());
            }
            cmd.add("-e");
            cmd.add("bash");
            cmd.add("-lc");
            cmd.add("command -v " + shellQuote(name));
            CliExec.Out out = CliExec.run(cmd, null, 12_000, true);
            if (!out.timedOut && out.exitCode == 0 && !out.stdout.isBlank()) {
                String first = out.stdout.lines().findFirst().orElse("").trim();
                if (!first.isBlank() && first.startsWith("/")) return Path.of(first);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * Convert a host path to a path the CLI process will see.
     * On Windows+WSL: {@code C:\foo} → {@code /mnt/c/foo}. Otherwise returns the
     * absolute normalized path with forward slashes when targeting WSL.
     */
    public static String toCliPath(Path path, boolean forWsl) {
        if (path == null) {
            return "";
        }
        Path abs = path.toAbsolutePath().normalize();
        String raw = abs.toString();
        if (!forWsl) {
            return raw;
        }
        return windowsToWsl(raw);
    }

    public static String windowsToWsl(String raw) {
        if (raw == null || raw.isBlank()) {
            return raw;
        }
        String s = raw.replace('/', '\\');
        if (s.length() >= 2 && s.charAt(1) == ':' && Character.isLetter(s.charAt(0))) {
            char drive = Character.toLowerCase(s.charAt(0));
            String rest = s.length() > 2 ? s.substring(2) : "";
            rest = rest.replace('\\', '/');
            if (!rest.startsWith("/")) {
                rest = "/" + rest;
            }
            return "/mnt/" + drive + rest;
        }
        return raw.replace('\\', '/');
    }

    /** Strip CR so a Windows-edited config or script is usable under WSL/Linux. */
    public static String stripCr(String s) {
        if (s == null) {
            return null;
        }
        return s.replace("\r", "");
    }

    public static void writeUtf8Lf(Path file, String text) throws IOException {
        Files.writeString(file, stripCr(text) == null ? "" : stripCr(text), StandardCharsets.UTF_8);
    }

    /**
     * Wrap a command so it can be launched from a Windows-hosted JVM against a
     * CLI that lives in WSL. The first token is the Linux binary path or name.
     */
    public static List<String> wrapForWsl(AiConfig cfg, List<String> linuxCommand, Path work) {
        Path wsl = findWslExe();
        if (wsl == null) {
            return linuxCommand;
        }
        List<String> out = new ArrayList<>();
        out.add(wsl.toString());
        if (cfg.wslDistro != null && !cfg.wslDistro.isBlank()) {
            out.add("-d");
            out.add(cfg.wslDistro.trim());
        }
        String linuxWork = toCliPath(work, true);
        StringBuilder script = new StringBuilder();
        script.append("cd ").append(shellQuote(linuxWork)).append(" && exec");
        for (String a : linuxCommand) {
            script.append(' ').append(shellQuote(maybeToWslArg(a)));
        }
        out.add("-e");
        out.add("bash");
        out.add("-lc");
        out.add(script.toString());
        return out;
    }

    private static final java.util.regex.Pattern WINDOWS_PATH =
            java.util.regex.Pattern.compile("^[A-Za-z]:[\\\\/].*");

    /**
     * Convert only arguments that are actual Windows paths (drive letter plus
     * a slash, or a UNC \\server\share path). Prompt text and JSON must be
     * left untouched even if they mention C:\ or contain both : and \.
     */
    static String maybeToWslArg(String arg) {
        if (arg == null) {
            return "";
        }
        if (WINDOWS_PATH.matcher(arg).matches()) {
            return windowsToWsl(arg);
        }
        if (arg.startsWith("\\\\") && arg.length() > 2 && arg.charAt(2) != ' ') {
            return windowsToWsl(arg);
        }
        return arg;
    }

    public static String shellQuote(String s) {
        if (s == null) {
            return "''";
        }
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    public static void enrichPath(ProcessBuilder builder, Path cli, AiConfig cfg) {
        String sep = isWindows() ? ";" : ":";
        String path = builder.environment().getOrDefault("PATH", System.getenv("PATH"));
        if (path == null) path = "";
        List<String> prepend = new ArrayList<>();
        if (cli != null && cli.getParent() != null) {
            prepend.add(cli.getParent().toString());
        }
        if (cfg != null && cfg.extraPath != null && !cfg.extraPath.isBlank()) {
            for (String p : cfg.extraPath.split(sep + "|,")) {
                if (!p.isBlank()) prepend.add(p.trim());
            }
        }
        String home = System.getProperty("user.home");
        if (home != null && !isWindows()) {
            prepend.add(home + "/.local/bin");
            prepend.add(home + "/.npm-global/bin");
            prepend.add(home + "/bin");
        }
        if (!prepend.isEmpty()) {
            builder.environment().put("PATH", String.join(sep, prepend) + (path.isBlank() ? "" : sep + path));
        }
    }

    private static String readFirst(String file) {
        try {
            Path p = Path.of(file);
            if (!Files.isRegularFile(p)) {
                return "";
            }
            return Files.readString(p, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }
}
