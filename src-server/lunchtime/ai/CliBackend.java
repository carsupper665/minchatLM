package lunchtime.ai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public final class CliBackend {
    private static final ThreadLocal<Integer> TIMEOUT_OVERRIDE = new ThreadLocal<>();
    public static final class Result {
        public final boolean missing;
        public final boolean timedOut;
        public final int exitCode;
        public final String stdout;
        public final String stderr;
        public final String text;
        public final String sessionId;
        public final int usageTotal;
        public final boolean json;
        public final String backendKind;
        /** True when compact used summarize + new session instead of a native /compact. */
        public final boolean usedCompactFallback;

        Result(boolean missing, boolean timedOut, int exitCode, String stdout, String stderr,
               String text, String sessionId, int usageTotal, boolean json) {
            this(missing, timedOut, exitCode, stdout, stderr, text, sessionId, usageTotal, json, "", false);
        }

        Result(boolean missing, boolean timedOut, int exitCode, String stdout, String stderr,
               String text, String sessionId, int usageTotal, boolean json,
               String backendKind, boolean usedCompactFallback) {
            this.missing = missing;
            this.timedOut = timedOut;
            this.exitCode = exitCode;
            this.stdout = stdout == null ? "" : stdout;
            this.stderr = stderr == null ? "" : stderr;
            this.text = text == null ? "" : text;
            this.sessionId = sessionId;
            this.usageTotal = usageTotal;
            this.json = json;
            this.backendKind = backendKind == null ? "" : backendKind;
            this.usedCompactFallback = usedCompactFallback;
        }

        /** Cumulative session tokens from the CLI, if reported. 0 means unknown. */
        public int usageSession = 0;

        public Result withSessionUsage(int n) {
            this.usageSession = Math.max(0, n);
            return this;
        }

        public boolean ok() {
            return !missing && !timedOut && exitCode == 0 && !text.isBlank();
        }

        public String problem() {
            String combined = (stderr + "\n" + stdout + "\n" + text).trim();
            String lower = combined.toLowerCase(Locale.ROOT);
            if (missing) return "找不到或無法啟動 CLI。";
            if (timedOut) return "CLI 逾時（" + AiConfig.get().timeoutSeconds + " 秒）。";
            if (looksLoggedOut(lower)) {
                return loginHint(backendKind);
            }
            String human = sanitizeError(combined);
            if (exitCode != 0) {
                return "CLI 結束碼 " + exitCode + (human.isBlank() ? "" : "：" + human);
            }
            return human.isBlank() ? "CLI 沒有產出文字。" : human;
        }
    }

    private CliBackend() {}


    /**
     * Turn a CLI stdout/stderr dump into a short, player-safe sentence.
     * Never returns raw JSON (the previous fallback showed tool / error payloads).
     */
    public static String sanitizeError(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.isEmpty()) return "";
        // Prefer a JSON "message" / "error" field when the CLI printed a structured error.
        String json = t;
        int brace = json.indexOf('{');
        if (brace >= 0) json = json.substring(brace);
        if (json.startsWith("{") || json.startsWith("[")) {
            try {
                com.google.gson.JsonElement el = com.google.gson.JsonParser.parseString(json);
                String msg = jsonMessage(el);
                if (msg != null && !msg.isBlank()) return first(msg, 240);
            } catch (Exception ignored) {}
            return "CLI 回傳了無法顯示的結構化錯誤（細節只寫在伺服器日誌）。";
        }
        // Drop obvious JSON-looking tails so a banner + payload does not leak.
        int dumped = t.indexOf("{\"type\"");
        if (dumped < 0) dumped = t.indexOf("\n{");
        if (dumped > 0) t = t.substring(0, dumped).trim();
        return first(t, 240);
    }

    private static String jsonMessage(com.google.gson.JsonElement el) {
        if (el == null || el.isJsonNull()) return null;
        if (el.isJsonPrimitive()) return el.getAsString();
        if (el.isJsonArray() && !el.getAsJsonArray().isEmpty()) return jsonMessage(el.getAsJsonArray().get(0));
        if (!el.isJsonObject()) return null;
        com.google.gson.JsonObject o = el.getAsJsonObject();
        for (String k : new String[] {"message", "error", "detail", "reason"}) {
            if (o.has(k) && o.get(k).isJsonPrimitive()) return o.get(k).getAsString();
            if (o.has(k)) {
                String inner = jsonMessage(o.get(k));
                if (inner != null) return inner;
            }
        }
        return null;
    }

    public static boolean looksLoggedOut(String lower) {
        if (lower == null) return false;
        return lower.contains("not signed in")
                || lower.contains("not logged in")
                || lower.contains("not authenticated")
                || lower.contains("unauthenticated")
                || lower.contains("missing bearer")
                || lower.contains("please run /login")
                || lower.contains("please run: /login")
                || (lower.contains("401") && (lower.contains("auth") || lower.contains("bearer") || lower.contains("unauthorized")))
                || lower.contains("unauthorized");
    }

    public static String loginHint(String kind) {
        String k = kind == null ? "" : kind.toLowerCase(Locale.ROOT);
        if ("codex".equals(k)) {
            return "已找到 Codex CLI，但尚未登入。請在【開服那台電腦】的終端機執行：codex login（用 ChatGPT 訂閱登入，瀏覽器或裝置碼）。"
                    + "也可用 API Key（printenv OPENAI_API_KEY | codex login --with-api-key），但本包是以訂閱登入為主。";
        }
        if ("claude".equals(k)) {
            return "已找到 Claude Code CLI，但尚未登入。請在【開服那台電腦】的終端機執行：claude auth login（Claude 訂閱）。"
                    + "不要加 --bare（會跳過訂閱／鑰匙圈登入）。可用 claude auth status 確認 loggedIn。";
        }
        return "已找到 Grok CLI，但尚未登入訂閱帳號。請在【開服那台電腦】的終端機執行：grok login（有瀏覽器）或 grok login --device-code。"
                + "登入後會使用 SuperGrok／X Subscription 週配額，不必另外買 API Key。";
    }

    public static boolean isResumeMiss(Result r) {
        if (r == null) return false;
        String combined = ((r.stderr == null ? "" : r.stderr) + "\n"
                + (r.stdout == null ? "" : r.stdout) + "\n"
                + (r.text == null ? "" : r.text) + "\n"
                + (r.problem() == null ? "" : r.problem())).toLowerCase(Locale.ROOT);
        return combined.contains("session not found")
                || combined.contains("unknown session")
                || combined.contains("no such session")
                || combined.contains("invalid session")
                || combined.contains("cannot resume")
                || combined.contains("resume failed")
                || combined.contains("session does not exist")
                || combined.contains("thread not found")
                || combined.contains("unable to resume");
    }

    public static Result ask(Path cli, String prompt, String resumeSessionId) {

        return ask(wrap(cli), prompt, resumeSessionId, List.of());
    }

    public static Result askWithImages(Path cli, String prompt, String resumeSessionId, List<Pictures.Saved> images) {
        return ask(wrap(cli), prompt, resumeSessionId, images);
    }

    public static Result compact(Path cli, String resumeSessionId) {
        return compact(wrap(cli), resumeSessionId);
    }

    public static Result ask(CliResolver.Resolved cli, String prompt, String resumeSessionId,
                             List<Pictures.Saved> images) {
        return ask(cli, prompt, resumeSessionId, images, null);
    }

    public static Result ask(CliResolver.Resolved cli, String prompt, String resumeSessionId,
                             List<Pictures.Saved> images, StreamEvents.Progress progress) {
        return ask(cli, prompt, resumeSessionId, images, progress, null);
    }

    public static Result ask(CliResolver.Resolved cli, String prompt, String resumeSessionId,
                             List<Pictures.Saved> images, StreamEvents.Progress progress, java.util.UUID player) {
        if (cli == null || !cli.usable()) {
            return missing();
        }
        String kind = CliResolver.kindOf(AiConfig.get(), cli);
        if (player != null && CliResident.supported(cli, kind)) {
            return CliResident.ask(player, cli, kind, prompt, images, progress, resumeSessionId);
        }
        return invoke(cli, kind, prompt, resumeSessionId, images, false, progress);
    }

    /**
     * Compact the current CLI session. Grok and Claude have a documented headless path
     * (prompt {@code /compact} with {@code --resume}). Codex CLI 0.172.0 {@code exec}
     * has no documented compact flag — {@code /compact} is a TUI slash command — so we
     * fall back to summarize-then-new-session. If a native compact fails, the same
     * fallback is used for the other backends too.
     */
    public static Result compact(CliResolver.Resolved cli, String resumeSessionId) {
        return compact(cli, resumeSessionId, "");
    }

    public static Result compact(CliResolver.Resolved cli, String resumeSessionId, String extraSeed) {
        return compact(cli, resumeSessionId, extraSeed, null);
    }

    public static Result compact(CliResolver.Resolved cli, String resumeSessionId, String extraSeed, java.util.UUID player) {
        if (cli == null || !cli.usable()) {
            return missing();
        }
        String kind = CliResolver.kindOf(AiConfig.get(), cli);
        if (player != null && CliResident.supported(cli, kind)) {
            Result live = CliResident.compact(player, cli, kind, resumeSessionId);
            if (live.ok() || live.exitCode == 0) return live;
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] resident compact failed: {}", live.problem());
            // fall through to spawn / 2.5.8 fallback
        }
        if (resumeSessionId == null || resumeSessionId.isBlank()) {
            return new Result(false, false, 1, "", "沒有 session 可 compact。", "", null, 0, false);
        }
        if (!"codex".equals(kind)) {
            Result slash = invoke(cli, kind, "/compact", resumeSessionId, List.of(), true, null);
            if (slash.ok() || slash.exitCode == 0) {
                String sid = slash.sessionId != null && !slash.sessionId.isBlank()
                        ? slash.sessionId : resumeSessionId;
                return new Result(slash.missing, slash.timedOut, slash.exitCode, slash.stdout, slash.stderr,
                        slash.text.isBlank() ? "（已 compact）" : slash.text,
                        sid, slash.usageTotal, slash.json, kind, false)
                        .withSessionUsage(slash.usageSession > 0 ? slash.usageSession : slash.usageTotal);
            }
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] native /compact failed for {}: {}", kind, slash.problem());
        }
        return compactFallback(cli, kind, resumeSessionId, extraSeed);
    }

    static Result compactFallback(CliResolver.Resolved cli, String kind, String resumeSessionId) {
        return compactFallback(cli, kind, resumeSessionId, "");
    }

    static Result compactFallback(CliResolver.Resolved cli, String kind, String resumeSessionId, String extraSeed) {
        String sumPrompt = "請用繁體中文寫一份精簡的會話摘要，涵蓋先前對話的關鍵結論、玩家偏好與未完成事項。"
                + "只要摘要正文，不要開場白、不要再回答舊問題。";
        Result sum = invoke(cli, kind, sumPrompt, resumeSessionId, List.of(), false, null);
        if (!sum.ok()) {
            return new Result(sum.missing, sum.timedOut, sum.exitCode == 0 ? 1 : sum.exitCode,
                    sum.stdout, sum.stderr,
                    "無法產生摘要以開新 session：" + sum.problem(),
                    resumeSessionId, 0, sum.json, kind, true);
        }
        String seed = SessionPrompt.systemPrompt()
                + "以下是先前對話的摘要，請延續這個上下文，不要再從頭自我介紹。\n\n"
                + "【先前對話摘要】\n" + sum.text.trim();
        if (extraSeed != null && !extraSeed.isBlank()) {
            seed += "\n【仍相關的知識庫片段】\n" + extraSeed.trim();
        }
        Result fresh = invoke(cli, kind, seed, null, List.of(), false, null);
        if (!fresh.ok()) {
            return new Result(fresh.missing, fresh.timedOut, fresh.exitCode == 0 ? 1 : fresh.exitCode,
                    fresh.stdout, fresh.stderr,
                    "摘要成功，但開新 session 失敗：" + fresh.problem(),
                    resumeSessionId, fresh.usageTotal, fresh.json, kind, true)
                    .withSessionUsage(fresh.usageSession);
        }
        String note = "此後端沒有可用的 headless /compact，已將舊 session 摘要後開新對話。";
        return new Result(false, false, 0, fresh.stdout, fresh.stderr, note,
                fresh.sessionId, fresh.usageTotal, fresh.json, kind, true)
                .withSessionUsage(fresh.usageSession);
    }

    private static Result invoke(CliResolver.Resolved cli, String kind, String prompt,
                                 String resumeSessionId, List<Pictures.Saved> images, boolean compact,
                                 StreamEvents.Progress progress) {
        AiConfig cfg = AiConfig.get();
        Path work = cfg.workDir();
        Path tmp = null;
        Path stdinFile = null;
        try {
            Files.createDirectories(work);
            try { McpSupport.writeProjectConfig(work); } catch (Exception ignored) {}
            List<String> argv;
            boolean useStdin = false;
            if (!compact && cfg.command != null && !cfg.command.isBlank() && "custom".equals(cfg.backend)) {
                tmp = Files.createTempFile(work, "ask-", ".txt").toAbsolutePath();
                WslSupport.writeUtf8Lf(tmp, prompt);
                argv = expand(cfg.command, Path.of(cli.invoke), tmp, resumeSessionId);
            } else if (compact && cfg.compactCommand != null && !cfg.compactCommand.isBlank()
                    && "custom".equals(cfg.backend)) {
                tmp = Files.createTempFile(work, "compact-", ".txt").toAbsolutePath();
                WslSupport.writeUtf8Lf(tmp, prompt);
                argv = expand(cfg.compactCommand, Path.of(cli.invoke), tmp, resumeSessionId);
            } else if ("codex".equals(kind)) {
                argv = buildCodex(cli, prompt, resumeSessionId, images);
                useStdin = true;
                stdinFile = Files.createTempFile(work, "codex-prompt-", ".txt").toAbsolutePath();
                WslSupport.writeUtf8Lf(stdinFile, prompt);
            } else if ("claude".equals(kind)) {
                argv = buildClaude(cli, prompt, resumeSessionId, images, work);
            } else {
                // grok: never put --prompt-json (or any prompt text/JSON) on the
                // argv. Windows CommandLineToArgvW splits on the quotes inside
                // JSON and can surface a stray positional such as "22".
                // Official 1.0.94+: --prompt-file + repeatable --image <path>.
                tmp = Files.createTempFile(work, compact ? "compact-" : "ask-", ".txt").toAbsolutePath();
                WslSupport.writeUtf8Lf(tmp, prompt);
                List<Pictures.Saved> attach = (images != null && !images.isEmpty() && !compact) ? images : List.of();
                boolean supportsImage = !attach.isEmpty() && grokSupportsImage(cli);
                argv = buildGrokAsk(cli, tmp, resumeSessionId, attach, supportsImage);
            }
            LunchtimeAi.LOGGER.info("[lunchtime-ai] CLI {} kind={} resume={} images={} viaWsl={}",
                    compact ? "compact" : "ask", kind,
                    resumeSessionId != null && !resumeSessionId.isBlank(),
                    images == null ? 0 : images.size(),
                    cli.viaWsl);
            return exec(cli, argv, work, useStdin ? stdinFile : null, resumeSessionId, kind,
                    compact ? null : progress);
        } catch (Exception e) {
            return new Result(true, false, -1, "", "無法啟動：" + e.getMessage(), "", null, 0, false, kind, false);
        } finally {
            if (tmp != null) {
                try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
            }
            if (stdinFile != null) {
                try { Files.deleteIfExists(stdinFile); } catch (IOException ignored) {}
            }
        }
    }

    /**
     * Official {@code grok --help}: {@code --prompt-file <FILE>} (also {@code --prompt-json}).
     * The user prompt is never a positional or {@code -p/--single} value — clap treats a
     * leading dash (e.g. {@code -6 怎麼合成}) as a flag: {@code unexpected argument '-6'}.
     */
    static List<String> buildGrokFile(CliResolver.Resolved cli, Path promptFile, String resume) {
        List<String> c = new ArrayList<>();
        c.add(cli.invoke);
        c.add("--prompt-file");
        c.add(promptFile.toAbsolutePath().normalize().toString());
        c.add("--output-format");
        c.add("streaming-json");
        c.add("--permission-mode");
        c.add("dontAsk");
        c.add("--no-plan");
        c.add("--disable-web-search");
        c.add("--allow");
        c.add("MCPTool(lunchtime_kb__*)");
        addResume(c, resume);
        addModel(c, "-m");
        addEffort(c, "grok");
        return c;
    }

    /**
     * Official image syntax (Grok Build 1.0.94 changelog / {@code grok --help} once
     * {@code --image} is listed): {@code --prompt-file <PATH>} plus repeatable
     * {@code --image <FILE>}. Older 1.0.92 has no {@code --image}; we still use
     * {@code --prompt-file} (paths listed in the prompt, {@code --add-dir} on the
     * folder) and never put JSON on the command line.
     */
    static List<String> buildGrokAsk(CliResolver.Resolved cli, Path promptFile, String resume,
                                     List<Pictures.Saved> images, boolean supportsImage) {
        List<String> c = buildGrokFile(cli, promptFile, resume);
        if (images == null || images.isEmpty()) return c;
        // Insert image flags after --prompt-file <path>, before output-format is also fine;
        // clap accepts options in any order. Append before we return.
        if (supportsImage) {
            for (Pictures.Saved img : images) {
                if (img == null || img.path == null) continue;
                c.add("--image");
                c.add(img.path.toAbsolutePath().normalize().toString());
            }
        }
        // 2.6.3: no --add-dir. Grok 1.0.92 refuses it in an untrusted folder ("additionalDirectories
        // is not supported: a session works only in its cwd") and mutexes it with --resume. The
        // uploads live under the work dir (cwd), so read_file reaches them without it.
        return c;
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, Boolean> GROK_IMAGE_FLAG =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** True when {@code grok --help} lists a {@code --image} option. Cached per invoke path. */
    static boolean grokHelpListsImageFlag(String help) {
        if (help == null || help.isBlank()) return false;
        for (String line : help.split("\\R")) {
            String t = line.strip();
            if (t.startsWith("--image ") || t.equals("--image") || t.startsWith("--image<")
                    || t.matches("--image\b.*")) {
                // Avoid matching "--imagesPerDay" style or prose; require the flag token.
                if (t.startsWith("--image") && (t.length() == 7 || !Character.isLetterOrDigit(t.charAt(7)))) {
                    return true;
                }
            }
        }
        return help.contains("--image <") || help.contains("--image <FILE>") || help.contains("--image <PATH>");
    }

    static boolean grokSupportsImage(CliResolver.Resolved cli) {
        if (cli == null || cli.invoke == null || cli.invoke.isBlank()) return false;
        Boolean cached = GROK_IMAGE_FLAG.get(cli.invoke);
        if (cached != null) return cached;
        boolean ok = false;
        try {
            ProcessBuilder pb = new ProcessBuilder(cli.invoke, "--help");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String help = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
            ok = grokHelpListsImageFlag(help);
        } catch (Exception ignored) {
            ok = false;
        }
        GROK_IMAGE_FLAG.put(cli.invoke, ok);
        return ok;
    }

    /** @deprecated Do not use on the live path: inline JSON on argv breaks Windows quoting. */
    static List<String> buildGrokJson(CliResolver.Resolved cli, String json, String resume) {
        List<String> c = new ArrayList<>();
        c.add(cli.invoke);
        c.add("--prompt-json");
        c.add(json);
        c.add("--output-format");
        c.add("streaming-json");
        c.add("--permission-mode");
        c.add("dontAsk");
        c.add("--no-plan");
        c.add("--disable-web-search");
        addResume(c, resume);
        addModel(c, "-m");
        addEffort(c, "grok");
        return c;
    }

    /**
     * Codex CLI 0.172.0 (verified {@code codex exec --help} / {@code codex exec resume --help}
     * and official non-interactive docs):
     * <ul>
     *   <li>Non-interactive: {@code codex exec} (alias {@code e})</li>
     *   <li>JSONL: {@code --json}</li>
     *   <li>Prompt on stdin: last arg {@code -}</li>
     *   <li>Resume: {@code codex exec --json resume <SESSION_ID> -} — flags go between {@code exec} and {@code resume}</li>
     *   <li>Images: {@code -i/--image FILE} (repeatable), also on resume</li>
     *   <li>Must {@code --skip-git-repo-check} in a Minecraft work directory</li>
     * </ul>
     */
    static List<String> buildCodex(CliResolver.Resolved cli, String prompt, String resume,
                                   List<Pictures.Saved> images) {
        List<String> c = new ArrayList<>();
        c.add(cli.invoke);
        c.add("exec");
        c.add("--json");
        c.add("--skip-git-repo-check");
        addModel(c, "-m");
        addEffort(c, "codex");
        if (resume != null && !resume.isBlank()) {
            c.add("resume");
            c.add(resume);
        }
        if (images != null) {
            for (Pictures.Saved img : images) {
                if (img == null || img.path == null) continue;
                c.add("-i");
                c.add(img.path.toAbsolutePath().normalize().toString());
            }
        }
        c.add("-");
        return c;
    }

    /**
     * Claude Code 2.1.332 (verified {@code claude --help} and official headless / sessions docs):
     * <ul>
     *   <li>Non-interactive: {@code -p}/{@code --print}</li>
     *   <li>JSON object: {@code --output-format json}</li>
     *   <li>Resume: {@code --resume SESSION_ID} (or {@code -r})</li>
     *   <li>Permission: {@code --permission-mode dontAsk} (documented choices include dontAsk)</li>
     *   <li>Do not pass {@code --bare} (skips subscription / keychain login)</li>
     *   <li>Images: no {@code -i}; put file paths in the prompt and allow the Read tool</li>
     *   <li>Compact: send {@code /compact} as the prompt with {@code --resume}</li>
     * </ul>
     */
    static List<String> buildClaude(CliResolver.Resolved cli, String prompt, String resume,
                                    List<Pictures.Saved> images, Path work) {
        List<String> c = new ArrayList<>();
        c.add(cli.invoke);
        c.add("-p");
        c.add("--output-format");
        c.add("stream-json");
        c.add("--include-partial-messages");
        c.add("--permission-mode");
        c.add("dontAsk");
        c.add("--permission-prompts");
        c.add("none");
        if (images != null && !images.isEmpty()) {
            c.add("--allowedTools");
            c.add("Read");
            // Do not pass --add-dir together with --resume (Grok forbids it; we keep the
            // same rule so a resumed turn never dies on a mutex the first turn did not hit).
            if (resume == null || resume.isBlank()) {
                Path dir = images.get(0).path.getParent();
                if (dir == null) dir = work;
                c.add("--add-dir");
                c.add(dir.toAbsolutePath().normalize().toString());
            }
        }
        addResume(c, resume);
        addModel(c, "--model");
        addEffort(c, "claude");
        String p = prompt;
        if (images != null && !images.isEmpty()) {
            StringBuilder sb = new StringBuilder(prompt);
            sb.append("\n\n【附圖】請用 Read 工具讀取以下圖片檔並一併參考：\n");
            for (Pictures.Saved img : images) {
                if (img == null || img.path == null) continue;
                sb.append("- ").append(img.path.toAbsolutePath().normalize()).append("\n");
            }
            p = sb.toString();
        }
        // A prompt starting with '-' must not be a bare positional (`Usage: claude
        // [options] [command] [prompt]`). End-of-options `--` is the clap/POSIX tip.
        c.add("--");
        c.add(p);
        return c;
    }

    private static void addResume(List<String> c, String resume) {
        if (resume != null && !resume.isBlank()) {
            c.add("--resume");
            c.add(resume);
        }
    }

    /** Model + effort flags for {@code grok agent} (same config as the spawn path). */
    static void addModelEffort(List<String> c, String kind) {
        addModel(c, "-m");
        addEffort(c, kind);
    }

    private static void addModel(List<String> c, String flag) {
        String model = AiConfig.get().model;
        if (model != null && !model.isBlank()) {
            c.add(flag);
            c.add(model.trim());
        }
    }

    /**
     * Verified effort flags:
     * grok {@code --reasoning-effort}; claude {@code --effort};
     * codex {@code -c model_reasoning_effort="…"}.
     */
    private static void addEffort(List<String> c, String kind) {
        String e = AiConfig.get().reasoningEffort;
        if (e == null || e.isBlank()) return;
        e = e.trim();
        if ("claude".equals(kind)) {
            c.add("--effort");
            c.add(e);
        } else if ("codex".equals(kind)) {
            c.add("-c");
            c.add("model_reasoning_effort=\"" + e.replace("\"", "") + "\"");
        } else {
            c.add("--reasoning-effort");
            c.add(e);
        }
    }

    private static Result exec(CliResolver.Resolved cli, List<String> argv, Path work,
                               Path stdinFile, String resumeSessionId, String kind,
                               StreamEvents.Progress progress) {
        Process process = null;
        try {
            Files.createDirectories(work);
            List<String> command = argv;
            if (cli.viaWsl) {
                // Convert host paths in argv to /mnt/<drive>/... before wrapping.
                List<String> linux = new ArrayList<>();
                for (String a : argv) linux.add(WslSupport.maybeToWslArg(a));
                command = WslSupport.wrapForWsl(AiConfig.get(), linux, work);
            }
            ProcessBuilder builder = new ProcessBuilder(command);
            if (!cli.viaWsl) {
                builder.directory(work.toFile());
            }
            WslSupport.enrichPath(builder, cli.path, AiConfig.get());
            if ("grok".equals(kind)) {
                // 2.6.3: grok skips repo-local MCP servers (our KB tools) in a folder the user never
                // trusted. Lift the gate for this process only; nothing is written to ~/.grok.
                builder.environment().put("GROK_FOLDER_TRUST", "0");
                if (cli.viaWsl) {
                    String wslenv = builder.environment().getOrDefault("WSLENV", "");
                    if (!wslenv.contains("GROK_FOLDER_TRUST")) builder.environment().put("WSLENV", (wslenv.isBlank() ? "" : wslenv + ":") + "GROK_FOLDER_TRUST/u");
                }
            }
            // 2.6.1: lets lunchtime-kb-mcp tag tool calls with the in-flight ask (if the CLI passes env down).
            String askId = ActiveAsk.currentId();
            if (!askId.isEmpty()) {
                builder.environment().put("LUNCHTIME_ASK_ID", askId);
                if (cli.viaWsl) {
                    String wslenv = builder.environment().getOrDefault("WSLENV", "");
                    if (!wslenv.contains("LUNCHTIME_ASK_ID")) builder.environment().put("WSLENV", (wslenv.isBlank() ? "" : wslenv + ":") + "LUNCHTIME_ASK_ID/u");
                }
            }
            builder.redirectInput(ProcessBuilder.Redirect.PIPE);
            process = builder.start();
            if (progress != null) progress.stage("正在啟動 " + CliResolver.labelOf(kind) + "…");
            StringBuilder outBuf = new StringBuilder();
            StringBuilder errBuf = new StringBuilder();
            StreamEvents.Acc acc = new StreamEvents.Acc();
            // 2.6.3: readers first, then feed stdin on its own thread. Writing a large prompt
            // before anyone drains stdout/stderr could deadlock once both pipes fill up.
            Thread tOut = slurp(process.getInputStream(), outBuf, line -> {
                StreamEvents.applyLine(kind, line, acc, progress);
            });
            Thread tErr = slurp(process.getErrorStream(), errBuf, null);
            tOut.start();
            tErr.start();
            final Process proc = process;
            final Path stdinSrc = stdinFile;
            Thread tIn = new Thread(() -> {
                try (OutputStream in = proc.getOutputStream()) {
                    if (stdinSrc != null && Files.isRegularFile(stdinSrc)) Files.copy(stdinSrc, in);
                } catch (IOException ignored) {
                }
            }, "lunchtime-ai-stdin");
            tIn.setDaemon(true);
            tIn.start();
            int waitSec = TIMEOUT_OVERRIDE.get() != null ? TIMEOUT_OVERRIDE.get()
                    : Math.max(15, AiConfig.get().timeoutSeconds);
            boolean finished = process.waitFor(waitSec, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                tOut.join(1000);
                tErr.join(1000);
                return new Result(false, true, -1, outBuf.toString(), errBuf.toString(), "",
                        resumeSessionId, 0, false, kind, false);
            }
            tOut.join(2000);
            tErr.join(2000);
            return parseFor(kind, process.exitValue(), outBuf.toString(), errBuf.toString(),
                    resumeSessionId);
        } catch (IOException e) {
            return new Result(true, false, -1, "", "無法啟動：" + e.getMessage(), "", null, 0, false, kind, false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) process.destroyForcibly();
            return new Result(false, false, -1, "", "中斷", "", null, 0, false, kind, false);
        }
    }

    static Result parseFor(String kind, int exit, String stdout, String stderr, String fallbackSession) {
        String k = kind == null ? "" : kind.toLowerCase(Locale.ROOT);
        Result streamed = parseFromStream(k, exit, stdout, stderr, fallbackSession);
        if (streamed != null && !streamed.text.isBlank()) {
            return streamed;
        }
        Result r;
        if ("codex".equals(k)) {
            r = parseCodexJsonl(exit, stdout, stderr, fallbackSession);
        } else if ("claude".equals(k)) {
            r = parseClaude(exit, stdout, stderr, fallbackSession);
        } else {
            r = parseGrok(exit, stdout, stderr, fallbackSession);
        }
        if (streamed != null && r.text.isBlank() && !streamed.text.isBlank()) r = streamed;
        return new Result(r.missing, r.timedOut, r.exitCode, r.stdout, r.stderr, r.text,
                r.sessionId, r.usageTotal, r.json, k, r.usedCompactFallback)
                .withSessionUsage(r.usageSession);
    }

    /** Backward-compatible entry used by tests: auto-detect format. */
    static Result parse(int exit, String stdout, String stderr, String fallbackSession) {
        String trimmed = stdout == null ? "" : stdout.strip();
        if (trimmed.contains("\"thread.started\"") || trimmed.contains("\"type\":\"turn.completed\"")
                || trimmed.contains("\"type\": \"thread.started\"")) {
            return parseFor("codex", exit, stdout, stderr, fallbackSession);
        }
        if (trimmed.contains("\"session_id\"") && (trimmed.contains("\"type\":\"result\"")
                || trimmed.contains("\"type\": \"result\""))) {
            return parseFor("claude", exit, stdout, stderr, fallbackSession);
        }
        return parseFor("grok", exit, stdout, stderr, fallbackSession);
    }

    static Result parseFromStream(String kind, int exit, String stdout, String stderr, String fallbackSession) {
        StreamEvents.Acc acc = new StreamEvents.Acc();
        if (stdout != null) {
            for (String line : stdout.split("\n")) {
                StreamEvents.applyLine(kind, line, acc, null);
            }
        }
        String session = acc.session != null && !acc.session.isBlank() ? acc.session : fallbackSession;
        String text = acc.answer.toString();
        int code = exit;
        if (acc.failed && code == 0) code = 1;
        if (acc.failed) {
            String err = acc.error == null || acc.error.isBlank() ? "" : acc.error;
            return new Result(false, false, code, stdout, (stderr == null ? "" : stderr) + (err.isBlank() ? "" : "\n" + err),
                    err.isBlank() ? text : err, session, acc.usage, acc.sawJson, kind, false)
                    .withSessionUsage(acc.sessionUsage);
        }
        if (!text.isBlank() || acc.sawJson) {
            return new Result(false, false, code, stdout, stderr, text, session, acc.usage, acc.sawJson, kind, false)
                    .withSessionUsage(acc.sessionUsage);
        }
        return null;
    }

    static Result parseGrok(int exit, String stdout, String stderr, String fallbackSession) {
        String trimmed = stdout == null ? "" : stdout.strip();
        String session = fallbackSession;
        int usage = 0;
        int sessionUsage = 0;
        String text = trimmed;
        boolean json = false;
        int objStart = trimmed.indexOf('{');
        int objEnd = trimmed.lastIndexOf('}');
        if (objStart >= 0 && objEnd > objStart) {
            try {
                JsonObject obj = JsonParser.parseString(trimmed.substring(objStart, objEnd + 1)).getAsJsonObject();
                json = true;
                if (obj.has("type") && obj.get("type").isJsonPrimitive()
                        && "error".equalsIgnoreCase(obj.get("type").getAsString())) {
                    String msg = prim(obj, "message", trimmed);
                    int code = exit == 0 ? 1 : exit;
                    return new Result(false, false, code, stdout, stderr + "\n" + msg, "", fallbackSession, 0, true, "grok", false);
                }
                if (obj.has("sessionId") && obj.get("sessionId").isJsonPrimitive()) {
                    session = obj.get("sessionId").getAsString();
                }
                usage = Tokens.parseUsageTotal(obj);
                sessionUsage = Tokens.parseSessionTokens(obj);
                if (obj.has("text") && obj.get("text").isJsonPrimitive()) {
                    text = obj.get("text").getAsString();
                }
            } catch (Exception ignored) {
                json = false;
            }
        }
        return new Result(false, false, exit, stdout, stderr, text, session, usage, json, "grok", false)
                .withSessionUsage(sessionUsage);
    }

    /**
     * Codex exec --json is JSONL. Verified shape from official docs plus an unsigned
     * box run of 0.172.0 (thread.started then turn.failed / error).
     */
    static Result parseCodexJsonl(int exit, String stdout, String stderr, String fallbackSession) {
        String session = fallbackSession;
        String text = "";
        int usage = 0;
        int sessionUsage = 0;
        boolean json = false;
        String error = "";
        boolean failed = false;
        String src = stdout == null ? "" : stdout;
        for (String line : src.split("\n")) {
            String t = line.strip();
            if (t.isEmpty() || t.charAt(0) != '{') continue;
            try {
                JsonObject obj = JsonParser.parseString(t).getAsJsonObject();
                json = true;
                String type = prim(obj, "type", "");
                if ("thread.started".equals(type) && obj.has("thread_id") && obj.get("thread_id").isJsonPrimitive()) {
                    session = obj.get("thread_id").getAsString();
                }
                if ("item.completed".equals(type) && obj.has("item") && obj.get("item").isJsonObject()) {
                    JsonObject item = obj.getAsJsonObject("item");
                    String itype = prim(item, "type", "");
                    if ("agent_message".equals(itype) || "message".equals(itype) || itype.isEmpty()) {
                        String body = prim(item, "text", "");
                        if (!body.isBlank()) text = body;
                    }
                }
                if ("turn.completed".equals(type)) {
                    usage = Tokens.parseUsageTotal(obj);
                    int s = Tokens.parseSessionTokens(obj);
                    if (s > 0) sessionUsage = s;
                }
                if ("error".equals(type)) {
                    error = prim(obj, "message", t);
                    failed = true;
                }
                if ("turn.failed".equals(type)) {
                    failed = true;
                    if (obj.has("error") && obj.get("error").isJsonObject()) {
                        String m = prim(obj.getAsJsonObject("error"), "message", "");
                        if (!m.isBlank()) error = m;
                    }
                    if (error.isBlank()) error = prim(obj, "message", t);
                }
            } catch (Exception ignored) {
            }
        }
        int code = exit;
        if (failed && code == 0) code = 1;
        if (failed) {
            return new Result(false, false, code, stdout, stderr + (error.isBlank() ? "" : "\n" + error),
                    error, session, usage, json, "codex", false).withSessionUsage(sessionUsage);
        }
        return new Result(false, false, code, stdout, stderr, text, session, usage, json, "codex", false)
                .withSessionUsage(sessionUsage);
    }

    /**
     * Claude -p --output-format json: a single object. Verified against official
     * headless docs and an unsigned 2.1.332 run ({@code type:result}, {@code session_id},
     * {@code result}, {@code usage}, {@code is_error}).
     */
    static Result parseClaude(int exit, String stdout, String stderr, String fallbackSession) {
        String trimmed = stdout == null ? "" : stdout.strip();
        String session = fallbackSession;
        int usage = 0;
        int sessionUsage = 0;
        String text = trimmed;
        boolean json = false;
        boolean isError = false;
        int objStart = trimmed.indexOf('{');
        int objEnd = trimmed.lastIndexOf('}');
        if (objStart >= 0 && objEnd > objStart) {
            try {
                JsonObject obj = JsonParser.parseString(trimmed.substring(objStart, objEnd + 1)).getAsJsonObject();
                json = true;
                if (obj.has("session_id") && obj.get("session_id").isJsonPrimitive()) {
                    session = obj.get("session_id").getAsString();
                } else if (obj.has("sessionId") && obj.get("sessionId").isJsonPrimitive()) {
                    session = obj.get("sessionId").getAsString();
                }
                usage = Tokens.parseUsageTotal(obj);
                sessionUsage = Tokens.parseSessionTokens(obj);
                if (obj.has("result") && obj.get("result").isJsonPrimitive()) {
                    text = obj.get("result").getAsString();
                } else if (obj.has("text") && obj.get("text").isJsonPrimitive()) {
                    text = obj.get("text").getAsString();
                }
                if (obj.has("is_error") && obj.get("is_error").isJsonPrimitive()
                        && obj.get("is_error").getAsBoolean()) {
                    isError = true;
                }
            } catch (Exception ignored) {
                json = false;
            }
        }
        int code = exit;
        if (isError && code == 0) code = 1;
        return new Result(false, false, code, stdout, stderr, text, session, usage, json, "claude", false)
                .withSessionUsage(sessionUsage);
    }

    static List<String> expand(String template, Path cli, Path promptFile, String resumeSessionId) {
        String resumeFlag = "";
        if (resumeSessionId != null && !resumeSessionId.isBlank()) {
            resumeFlag = "--resume " + resumeSessionId;
        }
        String model = AiConfig.get().model == null ? "" : AiConfig.get().model.trim();
        String filled = template
                .replace("{cli}", cli.toAbsolutePath().normalize().toString())
                .replace("{prompt_file}", promptFile.toAbsolutePath().normalize().toString())
                .replace("{model}", model)
                .replace("{session_id}", resumeSessionId == null ? "" : resumeSessionId)
                .replace("{resume_flag}", resumeFlag)
                .replace("{timeout}", String.valueOf(AiConfig.get().timeoutSeconds));
        return tokenize(filled);
    }

    static List<String> tokenize(String command) {
        List<String> tokens = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                else cur.append(c);
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (Character.isWhitespace(c)) {
                if (cur.length() > 0) {
                    tokens.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) tokens.add(cur.toString());
        tokens.removeIf(String::isBlank);
        return tokens;
    }

    private static CliResolver.Resolved wrap(Path cli) {
        if (cli == null) return null;
        return new CliResolver.Resolved(cli, false, cli.toAbsolutePath().normalize().toString());
    }

    private static Result missing() {
        return new Result(true, false, -1, "", "missing", "", null, 0, false);
    }

    private static String prim(JsonObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return fallback;
        try {
            return obj.get(key).getAsString();
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String first(String s, int max) {
        if (s == null) return "";
        String one = s.replace('\n', ' ').trim();
        return one.length() <= max ? one : one.substring(0, max) + "…";
    }

    private static Thread slurp(InputStream in, StringBuilder buf, java.util.function.Consumer<String> onLine) {
        Thread t = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    buf.append(line).append('\n');
                    if (onLine != null) {
                        try { onLine.accept(line); } catch (Exception ignored) {}
                    }
                }
            } catch (IOException ignored) {}
        }, "lunchtime-ai-slurp");
        t.setDaemon(true);
        return t;
    }

    public static final class Probe {
        public final boolean ok;
        public final String version;
        public final String login;
        public final String detail;
        public Probe(boolean ok, String version, String login, String detail) {
            this.ok = ok;
            this.version = version == null ? "" : version;
            this.login = login == null ? "" : login;
            this.detail = detail == null ? "" : detail;
        }
    }

    /**
     * Non-interactive version + login-status check. Never starts a browser login
     * or sends a model prompt. Timeouts are short so the 設定 tab stays responsive.
     */
    public static Probe probe(CliResolver.Resolved cli) {
        if (cli == null || !cli.usable()) {
            return new Probe(false, "", "", "找不到 CLI。請檢查「CLI 路徑」或改為 WSL 前綴（例如 wsl:grok）。");
        }
        String kind = CliResolver.kindOf(AiConfig.get(), cli);
        TIMEOUT_OVERRIDE.set(15);
        try {
            Result ver = exec(cli, java.util.List.of(cli.invoke, "--version"), AiConfig.get().workDir(), null, null, kind, null);
            String version = firstLine(ver.stdout.isBlank() ? ver.stderr : ver.stdout);
            if (version.isBlank()) version = firstLine(ver.text);
            boolean ran = !ver.missing && !ver.timedOut;
            String login = "";
            String detail;
            if (!ran) {
                detail = ver.timedOut ? "讀取版本逾時。" : (ver.missing ? "無法啟動 CLI。" : ver.problem());
                return new Probe(false, version, login, detail);
            }
            Result st = null;
            if ("claude".equals(kind)) {
                st = exec(cli, java.util.List.of(cli.invoke, "auth", "status"), AiConfig.get().workDir(), null, null, kind, null);
            } else if ("codex".equals(kind)) {
                st = exec(cli, java.util.List.of(cli.invoke, "login", "status"), AiConfig.get().workDir(), null, null, kind, null);
            } else if ("grok".equals(kind)) {
                // 1.0.92 has no documented non-interactive "auth status"; report version only.
                login = "未直接查詢（Grok 沒有已核對的非互動 status 指令）";
            }
            if (st != null) {
                String blob = (st.stdout + "\n" + st.stderr + "\n" + st.text).strip();
                String lower = blob.toLowerCase(java.util.Locale.ROOT);
                if (looksLoggedOut(lower)) {
                    login = "尚未登入";
                    return new Probe(false, version, login, loginHint(kind) + "\n\nCLI 輸出：" + first(blob, 400));
                }
                if (lower.contains("loggedin") && (lower.contains("true") || lower.contains("logged in"))) {
                    login = "已登入";
                } else if (st.exitCode == 0) {
                    login = first(blob, 200);
                    if (login.isBlank()) login = "status 結束碼 0";
                } else {
                    login = "status 結束碼 " + st.exitCode + "：" + first(blob, 200);
                }
            }
            detail = "已找到 " + CliResolver.labelOf(kind) + "。"
                    + (version.isBlank() ? "" : " 版本：" + version)
                    + (login.isBlank() ? "" : " 登入：" + login);
            boolean ok = !looksLoggedOut((version + " " + login + " " + detail).toLowerCase(java.util.Locale.ROOT));
            if ("grok".equals(kind)) ok = ran; // version probe only
            return new Probe(ok, version, login, detail);
        } finally {
            TIMEOUT_OVERRIDE.remove();
        }
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        return s.strip().lines().findFirst().orElse("").trim();
    }
}
