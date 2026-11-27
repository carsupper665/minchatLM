package lunchtime.ai;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lunchtime.ai.net.AiChannels;
import lunchtime.ai.net.AiS2C;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Async model-list + effort-option fetch for the settings UI.
 * Mechanisms are the ones verified from each CLI's --help / subcommands
 * (not guessed flags). Fetch runs on a worker so the game thread does not freeze.
 */
public final class ModelCatalog {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    /** Official {@code grok --help} / bundled docs: {@code --reasoning-effort} string ids. */
    public static final List<String> GROK_EFFORTS = List.of("minimal", "low", "medium", "high", "xhigh");
    /**
     * Official {@code claude --help}: {@code --effort <level> (low, medium, high, xhigh, max)}.
     * Also confirmed by the CLI warning for an invalid value.
     */
    public static final List<String> CLAUDE_EFFORTS = List.of("low", "medium", "high", "xhigh", "max");
    /**
     * Fallback aliases if {@code claude --help} cannot be parsed. The live list is
     * taken from --help (see {@link #parseClaudeHelpAliases}).
     */
    public static final List<String> CLAUDE_HELP_ALIASES = List.of("fable", "opus", "sonnet");
    /** Known official --model aliases; included only when --help actually names them. */
    public static final List<String> CLAUDE_ALIAS_CANDIDATES =
            List.of("fable", "opus", "sonnet", "haiku", "best", "opusplan");

    private ModelCatalog() {}

    public static void fetchAsync(ServerPlayer player, String queryJson) {
        if (!ConfigService.canEdit(player)) {
            AiChannels.send(player, AiS2C.models(GSON.toJson(statusJson("需要管理者權限（OP 或單人世界開檔玩家）才能讀取模型清單。",
                    "", List.of(), List.of(), false))));
            return;
        }
        UUID id = player.getUUID();
        MinecraftServer server = player.server;
        final String q = queryJson == null ? "" : queryJson;
        ConfigService.worker().execute(() -> {
            JsonObject out = fetchNow(q);
            server.execute(() -> {
                ServerPlayer online = server.getPlayerList().getPlayer(id);
                if (online == null) return;
                AiChannels.send(online, AiS2C.models(GSON.toJson(out)));
            });
        });
    }

    static JsonObject fetchNow(String queryJson) {
        AiConfig live = AiConfig.get();
        AiConfig cfg = overlay(live, queryJson);
        CliResolver.Resolved cli = CliResolver.resolveEx(cfg);
        String kind = CliResolver.kindOf(cfg, cli);
        if ("local".equalsIgnoreCase(cfg.backend)) {
            return statusJson("本機後端沒有遠端模型清單。", kind, List.of(), List.of(), false);
        }
        if (cli == null || !cli.usable()) {
            return statusJson("找不到 CLI，無法讀取模型清單。請確認 CLI 路徑後再按重新整理。",
                    kind, List.of(), defaultEfforts(kind), false);
        }
        try {
            return switch (kind) {
                case "grok" -> fetchGrok(cli, cfg);
                case "codex" -> fetchCodex(cli, cfg);
                case "claude" -> fetchClaude(cli, cfg);
                default -> statusJson("此後端（" + kind + "）沒有已驗證的模型清單機制，請手動輸入模型 id。",
                        kind, List.of(), List.of(), false);
            };
        } catch (Exception e) {
            return statusJson("讀取模型清單失敗：" + e.getMessage(), kind, List.of(), defaultEfforts(kind), false);
        }
    }

    /**
     * Official: {@code grok models} — "List available models and exit".
     * Verified live (unauthenticated still prints Default model + Available models).
     * Effort: {@code --reasoning-effort} / {@code --effort}, documented ids
     * minimal, low, medium, high, xhigh.
     */
    private static JsonObject fetchGrok(CliResolver.Resolved cli, AiConfig cfg) throws Exception {
        CmdOut out = run(cli, cfg, List.of("models"), 20);
        List<Model> models = parseGrokModels(out.stdout);
        boolean ok = !models.isEmpty();
        String status;
        if (ok) {
            status = "已從 `grok models` 取得 " + models.size() + " 個模型。"
                    + (out.stdout.toLowerCase(Locale.ROOT).contains("not authenticated")
                    || out.stdout.toLowerCase(Locale.ROOT).contains("not logged in")
                    ? "（CLI 尚未登入，清單仍可用）" : "");
        } else {
            status = "無法解析 `grok models` 輸出。"
                    + (out.stderr.isBlank() ? "" : " " + first(out.stderr, 200));
        }
        JsonObject o = statusJson(status, "grok", models, GROK_EFFORTS, ok);
        o.addProperty("effortFlag", "--reasoning-effort / --effort");
        return o;
    }

    /**
     * Official: {@code codex debug models} ("Render the raw model catalog as JSON"),
     * with {@code --bundled} as a no-network fallback. Effort is per-model
     * {@code supported_reasoning_levels[].effort}, applied via
     * {@code -c model_reasoning_effort="<id>"} (verified {@code codex exec --help} / catalog).
     */
    private static JsonObject fetchCodex(CliResolver.Resolved cli, AiConfig cfg) throws Exception {
        CmdOut out = run(cli, cfg, List.of("debug", "models"), 30);
        boolean bundled = false;
        if (!looksJsonCatalog(out.stdout)) {
            CmdOut fallback = run(cli, cfg, List.of("debug", "models", "--bundled"), 20);
            if (looksJsonCatalog(fallback.stdout)) {
                out = fallback;
                bundled = true;
            }
        }
        List<Model> models = parseCodexModels(out.stdout);
        Set<String> efforts = new LinkedHashSet<>();
        for (Model m : models) efforts.addAll(m.efforts);
        boolean ok = !models.isEmpty();
        String status;
        if (ok) {
            status = "已從 `codex debug models`" + (bundled ? " --bundled" : "") + " 取得 "
                    + models.size() + " 個模型。思考力依所選模型的 supported_reasoning_levels。";
        } else {
            status = "無法取得 Codex 模型目錄（需要 `codex debug models`）。"
                    + (out.stderr.isBlank() ? "" : " " + first(out.stderr, 200))
                    + " 請手動輸入模型 id，思考力請填 model_reasoning_effort 的值。";
        }
        JsonObject o = statusJson(status, "codex", models, new ArrayList<>(efforts), ok);
        o.addProperty("effortFlag", "-c model_reasoning_effort=");
        o.addProperty("bundled", bundled);
        return o;
    }

    /**
     * Claude Code has no {@code models} subcommand (verified {@code claude --help} Commands list).
     * {@code --model} accepts an alias or a full name; help examples: fable, opus, sonnet.
     * {@code --effort} values are documented and confirmed by the CLI itself.
     */
    private static JsonObject fetchClaude(CliResolver.Resolved cli, AiConfig cfg) {
        List<String> aliases = new ArrayList<>(CLAUDE_HELP_ALIASES);
        try {
            CmdOut help = run(cli, cfg, List.of("--help"), 12);
            List<String> parsed = parseClaudeHelpAliases(help.stdout + "\n" + help.stderr);
            if (!parsed.isEmpty()) aliases = parsed;
        } catch (Exception ignored) {
        }
        List<Model> hints = new ArrayList<>();
        for (String a : aliases) {
            Model m = new Model();
            m.id = a;
            m.label = a + "（--help 別名）";
            m.hint = true;
            m.efforts = new ArrayList<>(CLAUDE_EFFORTS);
            hints.add(m);
        }
        String named = String.join("、", aliases);
        JsonObject o = statusJson(
                "Claude CLI 沒有 models 子命令，也無法在未登入時向 API 取得清單。請手動輸入模型 id，或使用官方 --help 別名："
                        + named + "。思考力：--effort（low / medium / high / xhigh / max）。",
                "claude", hints, CLAUDE_EFFORTS, false);
        o.addProperty("effortFlag", "--effort");
        o.addProperty("manualRequired", true);
        return o;
    }

    /**
     * Pull official {@code --model} aliases out of {@code claude --help}.
     * Only names that actually appear in the help text are returned.
     */
    static List<String> parseClaudeHelpAliases(String help) {
        List<String> out = new ArrayList<>();
        if (help == null || help.isBlank()) return out;
        String lower = help.toLowerCase(Locale.ROOT);
        String scope = lower;
        int idx = lower.indexOf("--model");
        if (idx >= 0) {
            int end = lower.indexOf("\n\n", idx);
            if (end < 0) end = Math.min(lower.length(), idx + 800);
            scope = lower.substring(idx, end);
        }
        for (String a : CLAUDE_ALIAS_CANDIDATES) {
            if (containsWord(scope, a)) out.add(a);
        }
        if (out.isEmpty() && idx >= 0) {
            // --model was present but the short window missed the list; scan all of help.
            for (String a : CLAUDE_ALIAS_CANDIDATES) {
                if (containsWord(lower, a)) out.add(a);
            }
        }
        return out;
    }

    private static boolean containsWord(String hay, String word) {
        if (hay == null || word == null || word.isEmpty()) return false;
        int from = 0;
        while (from <= hay.length() - word.length()) {
            int i = hay.indexOf(word, from);
            if (i < 0) return false;
            boolean left = i == 0 || !isAliasChar(hay.charAt(i - 1));
            int end = i + word.length();
            boolean right = end == hay.length() || !isAliasChar(hay.charAt(end));
            if (left && right) return true;
            from = i + 1;
        }
        return false;
    }

    private static boolean isAliasChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-';
    }

    static List<Model> parseGrokModels(String stdout) {
        List<Model> out = new ArrayList<>();
        if (stdout == null) return out;
        boolean in = false;
        for (String raw : stdout.split("\n")) {
            String line = raw.strip();
            if (line.toLowerCase(Locale.ROOT).startsWith("available models")) {
                in = true;
                continue;
            }
            if (!in) continue;
            if (line.isEmpty()) break;
            boolean def = line.startsWith("*");
            String body = line.replaceFirst("^[*-]\\s*", "").trim();
            if (body.isEmpty()) continue;
            int paren = body.indexOf('(');
            String id = (paren > 0 ? body.substring(0, paren) : body).trim();
            if (id.isEmpty()) continue;
            Model m = new Model();
            m.id = id;
            m.label = def ? id + "（預設）" : id;
            m.isDefault = def;
            m.efforts = new ArrayList<>(GROK_EFFORTS);
            out.add(m);
        }
        return out;
    }

    static List<Model> parseCodexModels(String stdout) {
        List<Model> out = new ArrayList<>();
        if (stdout == null) return out;
        int start = stdout.indexOf('{');
        if (start < 0) return out;
        try {
            JsonObject root = JsonParser.parseString(stdout.substring(start)).getAsJsonObject();
            if (!root.has("models") || !root.get("models").isJsonArray()) return out;
            for (JsonElement el : root.getAsJsonArray("models")) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                String id = prim(o, "slug", prim(o, "id", ""));
                if (id.isBlank()) continue;
                Model m = new Model();
                m.id = id;
                String name = prim(o, "display_name", id);
                m.label = name.equals(id) ? id : (name + "（" + id + "）");
                m.isDefault = false;
                if (o.has("supported_reasoning_levels") && o.get("supported_reasoning_levels").isJsonArray()) {
                    for (JsonElement lv : o.getAsJsonArray("supported_reasoning_levels")) {
                        if (lv.isJsonObject()) {
                            String e = prim(lv.getAsJsonObject(), "effort", "");
                            if (!e.isBlank()) m.efforts.add(e);
                        } else if (lv.isJsonPrimitive()) {
                            m.efforts.add(lv.getAsString());
                        }
                    }
                }
                String def = prim(o, "default_reasoning_level", "");
                if (!def.isBlank()) m.defaultEffort = def;
                out.add(m);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static boolean looksJsonCatalog(String s) {
        return s != null && s.contains("\"models\"") && s.indexOf('{') >= 0;
    }

    private static AiConfig overlay(AiConfig live, String queryJson) {
        AiConfig c = new AiConfig();
        // Copy resolver-relevant fields from the live config, then apply the unsaved form.
        c.backend = live.backend;
        c.cliPath = live.cliPath;
        c.useWsl = live.useWsl;
        c.wslDistro = live.wslDistro;
        c.extraPath = live.extraPath;
        if (queryJson != null && !queryJson.isBlank()) {
            try {
                JsonObject o = JsonParser.parseString(queryJson).getAsJsonObject();
                if (has(o, "backend")) c.backend = o.get("backend").getAsString();
                if (has(o, "cliPath")) c.cliPath = o.get("cliPath").getAsString();
                if (has(o, "useWsl")) c.useWsl = o.get("useWsl").getAsString();
                if (has(o, "wslDistro")) c.wslDistro = o.get("wslDistro").getAsString();
                if (has(o, "extraPath")) c.extraPath = o.get("extraPath").getAsString();
            } catch (Exception ignored) {
            }
        }
        c.sanitize();
        return c;
    }

    private static List<String> defaultEfforts(String kind) {
        return switch (kind == null ? "" : kind) {
            case "grok" -> new ArrayList<>(GROK_EFFORTS);
            case "claude" -> new ArrayList<>(CLAUDE_EFFORTS);
            default -> List.of();
        };
    }

    private static JsonObject statusJson(String status, String kind, List<Model> models, List<String> efforts, boolean fetched) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", fetched);
        o.addProperty("fetched", fetched);
        o.addProperty("kind", kind == null ? "" : kind);
        o.addProperty("status", status == null ? "" : status);
        JsonArray arr = new JsonArray();
        if (models != null) {
            for (Model m : models) arr.add(m.toJson());
        }
        o.add("models", arr);
        JsonArray ef = new JsonArray();
        if (efforts != null) {
            for (String e : efforts) if (e != null && !e.isBlank()) ef.add(e);
        }
        o.add("efforts", ef);
        return o;
    }

    private static CmdOut run(CliResolver.Resolved cli, AiConfig cfg, List<String> extra, int waitSec) throws Exception {
        List<String> argv = new ArrayList<>();
        argv.add(cli.invoke);
        argv.addAll(extra);
        List<String> command = argv;
        if (cli.viaWsl) {
            List<String> linux = new ArrayList<>();
            for (String a : argv) linux.add(WslSupport.maybeToWslArg(a));
            command = WslSupport.wrapForWsl(cfg, linux, cfg.workDir());
        }
        ProcessBuilder builder = new ProcessBuilder(command);
        if (!cli.viaWsl) builder.directory(cfg.workDir().toFile());
        WslSupport.enrichPath(builder, cli.path, cfg);
        builder.redirectErrorStream(false);
        Process p = builder.start();
        ByteArrayOutputStream so = new ByteArrayOutputStream();
        ByteArrayOutputStream se = new ByteArrayOutputStream();
        Thread tOut = pump(p.getInputStream(), so);
        Thread tErr = pump(p.getErrorStream(), se);
        tOut.start();
        tErr.start();
        boolean finished = p.waitFor(Math.max(5, waitSec), TimeUnit.SECONDS);
        if (!finished) {
            p.destroyForcibly();
        }
        tOut.join(1000);
        tErr.join(1000);
        return new CmdOut(so.toString(StandardCharsets.UTF_8), se.toString(StandardCharsets.UTF_8),
                finished ? p.exitValue() : -1);
    }

    private static Thread pump(InputStream in, ByteArrayOutputStream into) {
        return new Thread(() -> {
            try {
                in.transferTo(into);
            } catch (Exception ignored) {
            }
        }, "lunchtime-ai-models-io");
    }

    private static boolean has(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull();
    }

    private static String prim(JsonObject o, String k, String fb) {
        if (o == null || !o.has(k) || !o.get(k).isJsonPrimitive()) return fb;
        try { return o.get(k).getAsString(); } catch (Exception e) { return fb; }
    }

    private static String first(String s, int n) {
        String t = s.replace('\n', ' ').trim();
        return t.length() <= n ? t : t.substring(0, n) + "…";
    }

    static final class Model {
        String id = "";
        String label = "";
        boolean isDefault;
        boolean hint;
        String defaultEffort = "";
        List<String> efforts = new ArrayList<>();

        JsonObject toJson() {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("label", label == null || label.isBlank() ? id : label);
            o.addProperty("default", isDefault);
            o.addProperty("hint", hint);
            if (defaultEffort != null && !defaultEffort.isBlank()) o.addProperty("defaultEffort", defaultEffort);
            JsonArray a = new JsonArray();
            for (String e : efforts) a.add(e);
            o.add("efforts", a);
            return o;
        }
    }

    private record CmdOut(String stdout, String stderr, int exit) {}
}
