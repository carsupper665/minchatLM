package lunchtime.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.neoforged.fml.loading.FMLPaths;

/**
 * Pack knowledge base: lang names, recipes, ponder/tooltip/advancement text, curated FAQ.
 * Re-extracts when the mods folder fingerprint changes; never overwrites existing FAQ files.
 */
public final class KnowledgeBase {
    public static final class ItemInfo {
        public final String id;
        public String zh = "";
        public String en = "";
        ItemInfo(String id) { this.id = id; }
        public String display() {
            if (!zh.isBlank()) return zh + " (" + id + ")";
            if (!en.isBlank()) return en + " (" + id + ")";
            return id;
        }
    }

    public static final class RecipeInfo {
        public String type = "";
        public String result = "";
        public int count = 1;
        public final List<String> ingredients = new ArrayList<>();
        public String source = "";
    }

    public static final class Chunk {
        public String source = "";
        public String title = "";
        public String body = "";
    }

    private static final Map<String, ItemInfo> ITEMS = new LinkedHashMap<>();
    private static final List<RecipeInfo> RECIPES = new ArrayList<>();
    private static final List<Chunk> CHUNKS = new ArrayList<>();
    private static final Map<String, Set<String>> SYNONYMS = new LinkedHashMap<>();
    private static final AtomicBoolean READY = new AtomicBoolean(false);
    private static volatile String status = "尚未建立";

    private KnowledgeBase() {}

    public static boolean isReady() { return READY.get(); }
    public static String status() { return status; }

    public static void ensureExtracted() {
        long t0 = System.currentTimeMillis();
        try {
            seedFaq();
            Path mods = FMLPaths.GAMEDIR.get().resolve("mods");
            String fingerprint = fingerprint(mods);
            Path marker = AiConfig.root().resolve("kb").resolve("fingerprint.txt");
            boolean same = Files.isRegularFile(marker) && fingerprint.equals(Files.readString(marker, StandardCharsets.UTF_8).trim());
            ITEMS.clear();
            RECIPES.clear();
            CHUNKS.clear();
            SYNONYMS.clear();
            addStaticSynonyms();
            if (Files.isDirectory(mods)) {
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(mods, "*.jar")) {
                    for (Path jar : stream) {
                        indexJar(jar);
                    }
                }
            }
            indexFaqDir(AiConfig.root().resolve("faq"));
            buildItemChunks();
            writeFingerprint(marker, fingerprint);
            status = "完成：物品 " + ITEMS.size() + "、配方 " + RECIPES.size() + "、知識片段 " + CHUNKS.size()
                    + (same ? "（模組指紋相同，仍已重建記憶體索引）" : "（已依目前模組重新抽取）")
                    + "  " + (System.currentTimeMillis() - t0) + " ms";
            LunchtimeAi.LOGGER.info("[lunchtime-ai] KB {}", status);
        } catch (Exception e) {
            status = "抽取失敗：" + e;
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] KB extract failed", e);
        } finally {
            READY.set(true);
        }
    }

    private static void seedFaq() {
        Path dest = AiConfig.root().resolve("faq");
        try {
            Files.createDirectories(dest);
            try (var in = KnowledgeBase.class.getResourceAsStream("/assets/lunchtime_ai/faq")) {
                // copy known bundled files if missing
            }
            String[] names = {
                    "00-overview.md", "tea-teapot.md", "flutter.md",
                    "bocchud-light.md", "wok-spatula.md", "wyvern-stone.md"
            };
            for (String name : names) {
                Path out = dest.resolve(name);
                if (Files.exists(out)) {
                    continue; // never overwrite curated FAQ
                }
                try (InputStream in = KnowledgeBase.class.getResourceAsStream("/assets/lunchtime_ai/faq/" + name)) {
                    if (in == null) continue;
                    Files.write(out, in.readAllBytes());
                }
            }
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] FAQ seed failed: {}", e.toString());
        }
    }

    private static String fingerprint(Path mods) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        if (!Files.isDirectory(mods)) {
            return "none";
        }
        List<Path> jars = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(mods, "*.jar")) {
            for (Path p : stream) jars.add(p);
        }
        jars.sort(Path::compareTo);
        for (Path p : jars) {
            md.update(p.getFileName().toString().getBytes(StandardCharsets.UTF_8));
            md.update(Long.toString(Files.size(p)).getBytes(StandardCharsets.UTF_8));
            md.update(Long.toString(Files.getLastModifiedTime(p).toMillis()).getBytes(StandardCharsets.UTF_8));
        }
        byte[] d = md.digest();
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void writeFingerprint(Path marker, String fp) {
        try {
            Files.createDirectories(marker.getParent());
            Files.writeString(marker, fp + "\n", StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
    }

    private static void indexJar(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                try (InputStream in = zip.getInputStream(entry)) {
                    if (isLang(lower)) {
                        indexLang(name, in);
                    } else if (isRecipe(lower)) {
                        indexRecipe(name, in);
                    } else if (isAdvancement(lower)) {
                        indexAdvancement(name, in);
                    } else if (isPatchouliOrBook(lower)) {
                        indexBookPage(name, in);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            LunchtimeAi.LOGGER.debug("[lunchtime-ai] skip {}: {}", jar.getFileName(), e.toString());
        }
    }

    private static boolean isLang(String lower) {
        return lower.endsWith("/lang/zh_tw.json") || lower.endsWith("/lang/zh_cn.json") || lower.endsWith("/lang/en_us.json");
    }

    private static boolean isRecipe(String lower) {
        if (!lower.endsWith(".json") || lower.contains("/advancement/")) return false;
        return lower.contains("/recipe/") || lower.contains("/recipes/");
    }

    private static boolean isAdvancement(String lower) {
        return lower.endsWith(".json") && lower.contains("/advancement/") && !lower.contains("/recipes/");
    }

    private static boolean isPatchouliOrBook(String lower) {
        if (!lower.endsWith(".json")) return false;
        return lower.contains("/patchouli_books/") || lower.contains("/modonomicon/") || lower.contains("/guidebook/");
    }

    private static void indexLang(String path, InputStream in) {
        JsonElement root;
        try { root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)); }
        catch (Exception e) { return; }
        if (!root.isJsonObject()) return;
        boolean zh = path.toLowerCase(Locale.ROOT).contains("zh_");
        boolean tw = path.toLowerCase(Locale.ROOT).contains("zh_tw");
        JsonObject obj = root.getAsJsonObject();
        for (var e : obj.entrySet()) {
            if (!e.getValue().isJsonPrimitive()) continue;
            String key = e.getKey();
            String value = e.getValue().getAsString();
            if (value.isBlank()) continue;
            String id = langKeyToId(key);
            if (id != null) {
                ItemInfo info = ITEMS.computeIfAbsent(id, ItemInfo::new);
                if (zh) {
                    if (info.zh.isBlank() || tw) info.zh = stripSection(value);
                } else if (info.en.isBlank()) {
                    info.en = stripSection(value);
                }
            }
            if (isNarrativeKey(key) && value.length() >= 8) {
                Chunk c = new Chunk();
                c.source = path + "#" + key;
                c.title = key;
                c.body = stripSection(value);
                addChunk(c);
            }
        }
    }

    private static boolean isNarrativeKey(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        return k.contains(".ponder.") || k.contains("tooltip.") || k.contains(".tooltip")
                || k.contains(".description") || k.contains(".desc") || k.contains(".comment")
                || k.contains("advancements.") && (k.endsWith(".desc") || k.endsWith(".description") || k.endsWith(".title"))
                || k.contains("tip.");
    }

    private static String langKeyToId(String key) {
        String prefix = null;
        if (key.startsWith("item.")) prefix = "item.";
        else if (key.startsWith("block.")) prefix = "block.";
        else if (key.startsWith("fluid.")) prefix = "fluid.";
        else if (key.startsWith("entity.")) prefix = "entity.";
        if (prefix == null) return null;
        String rest = key.substring(prefix.length());
        int dot = rest.indexOf('.');
        if (dot <= 0 || dot == rest.length() - 1) return null;
        return rest.substring(0, dot) + ":" + rest.substring(dot + 1).replace('.', '_');
    }

    private static void indexRecipe(String path, InputStream in) {
        JsonElement root;
        try { root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)); }
        catch (Exception e) { return; }
        if (!root.isJsonObject()) return;
        JsonObject obj = root.getAsJsonObject();
        RecipeInfo recipe = new RecipeInfo();
        recipe.type = text(obj, "type");
        recipe.source = path;
        JsonElement resultEl = obj.has("result") ? obj.get("result") : obj.get("results");
        if (resultEl == null) resultEl = obj.get("output");
        parseResult(resultEl, recipe);
        collectIngredients(obj.get("ingredients"), recipe.ingredients);
        collectIngredients(obj.get("ingredient"), recipe.ingredients);
        if (obj.has("key") && obj.get("key").isJsonObject()) {
            for (var e : obj.getAsJsonObject("key").entrySet()) collectIngredients(e.getValue(), recipe.ingredients);
        }
        if (recipe.result.isBlank() || recipe.ingredients.isEmpty()) return;
        synchronized (RECIPES) { RECIPES.add(recipe); }
    }

    private static void parseResult(JsonElement el, RecipeInfo recipe) {
        if (el == null) return;
        if (el.isJsonArray() && !el.getAsJsonArray().isEmpty()) { parseResult(el.getAsJsonArray().get(0), recipe); return; }
        if (el.isJsonPrimitive()) { recipe.result = el.getAsString(); return; }
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            String id = text(o, "id");
            if (id.isBlank()) id = text(o, "item");
            if (id.isBlank() && o.has("item") && o.get("item").isJsonObject()) id = text(o.getAsJsonObject("item"), "id");
            recipe.result = id;
            if (o.has("count") && o.get("count").isJsonPrimitive()) {
                try { recipe.count = o.get("count").getAsInt(); } catch (Exception ignored) {}
            }
        }
    }

    private static void collectIngredients(JsonElement el, List<String> out) {
        if (el == null) return;
        if (el.isJsonArray()) { for (JsonElement c : el.getAsJsonArray()) collectIngredients(c, out); return; }
        if (el.isJsonPrimitive()) {
            String s = el.getAsString();
            if (s.contains(":")) out.add(s);
            return;
        }
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            String id = text(o, "item");
            if (id.isBlank()) id = text(o, "id");
            if (id.isBlank() && o.has("tag")) id = "#" + text(o, "tag");
            if (id.isBlank() && o.has("fluid_tag")) id = "#" + text(o, "fluid_tag");
            if (id.isBlank() && o.has("type") && "fluid_tag".equals(text(o, "type")) && o.has("fluid_tag")) {
                id = "#" + text(o, "fluid_tag");
            }
            if (!id.isBlank()) out.add(id);
            if (o.has("ingredient")) collectIngredients(o.get("ingredient"), out);
            if (o.has("ingredients")) collectIngredients(o.get("ingredients"), out);
            if (o.has("base")) collectIngredients(o.get("base"), out);
            if (o.has("addition")) collectIngredients(o.get("addition"), out);
        }
    }

    private static void indexAdvancement(String path, InputStream in) {
        JsonElement root;
        try { root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)); }
        catch (Exception e) { return; }
        if (!root.isJsonObject() || !root.getAsJsonObject().has("display")) return;
        JsonObject display = root.getAsJsonObject().getAsJsonObject("display");
        String title = componentText(display.get("title"));
        String desc = componentText(display.get("description"));
        if (title.isBlank() && desc.isBlank()) return;
        Chunk c = new Chunk();
        c.source = path;
        c.title = title.isBlank() ? path : title;
        c.body = (title.isBlank() ? "" : title + "：") + desc;
        addChunk(c);
    }

    private static void indexBookPage(String path, InputStream in) {
        String raw;
        try { raw = new String(in.readAllBytes(), StandardCharsets.UTF_8); }
        catch (Exception e) { return; }
        if (raw.length() < 20) return;
        String stripped = raw.replaceAll("\\s+", " ");
        if (stripped.length() < 40) return;
        Chunk c = new Chunk();
        c.source = path;
        c.title = path;
        c.body = stripped.length() > 1200 ? stripped.substring(0, 1200) : stripped;
        addChunk(c);
    }

    private static void indexFaqDir(Path dir) {
        if (!Files.isDirectory(dir)) return;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.md")) {
            for (Path p : stream) {
                String text = Files.readString(p, StandardCharsets.UTF_8);
                Chunk c = new Chunk();
                c.source = "faq/" + p.getFileName();
                String title = p.getFileName().toString();
                for (String line : text.split("\n")) {
                    if (line.startsWith("# ")) { title = line.substring(2).trim(); break; }
                }
                c.title = title;
                c.body = text;
                addChunk(c);
            }
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] FAQ read failed: {}", e.toString());
        }
    }

    private static void buildItemChunks() {
        // synonym graph from names
        for (ItemInfo info : ITEMS.values()) {
            if (!info.zh.isBlank()) addSyn(info.zh, info.id, info.en);
            if (!info.en.isBlank()) addSyn(info.en, info.id, info.zh);
            addSyn(info.id, info.zh, info.en);
        }
    }

    private static void addStaticSynonyms() {
        addSyn("花飄飄", "Flutter", "flutter", "alexsmobs");
        addSyn("茶壺", "teapot", "茶葉", "tea leaves");
        addSyn("炒鍋", "wok", "鍋鏟", "spatula", "kitchen shovel");
        addSyn("飛龍石", "Wyvern Stone", "dragon_stone", "不穩固石", "Unstable Stone", "carnotite", "volatile dust");
        addSyn("光照", "光照等級", "light level", "MiniHUD", "BoccHUD", "overlayLightLevel");
        addSyn("安山合金", "Andesite Alloy", "andesite_alloy");
    }

    private static void addSyn(String... words) {
        List<String> list = new ArrayList<>();
        for (String w : words) {
            if (w != null && !w.isBlank()) list.add(w.toLowerCase(Locale.ROOT));
        }
        for (String w : list) {
            SYNONYMS.computeIfAbsent(w, k -> new LinkedHashSet<>()).addAll(list);
        }
    }

    private static synchronized void addChunk(Chunk c) {
        if (c.body == null || c.body.isBlank()) return;
        CHUNKS.add(c);
    }

    private static String componentText(JsonElement el) {
        if (el == null) return "";
        if (el.isJsonPrimitive()) return el.getAsString();
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            String t = text(o, "translate");
            if (!t.isBlank()) {
                // try resolve from items / later chunks? keep key plus english fallback
                return t;
            }
            return text(o, "text");
        }
        if (el.isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonElement c : el.getAsJsonArray()) sb.append(componentText(c));
            return sb.toString();
        }
        return "";
    }

    private static String text(JsonObject o, String key) {
        if (o == null || !o.has(key) || !o.get(key).isJsonPrimitive()) return "";
        return o.get(key).getAsString();
    }

    private static String stripSection(String s) {
        return s.replace("§e", "").replaceAll("§.", "");
    }

    public static String displayName(String id) {
        if (id == null) return "";
        boolean tag = id.startsWith("#");
        ItemInfo info = ITEMS.get(tag ? id.substring(1) : id);
        if (info != null) return (tag ? "標籤 " : "") + info.display();
        return id;
    }

    public static String formatRecipe(RecipeInfo recipe) {
        String result = displayName(recipe.result);
        if (recipe.count > 1) result += " x" + recipe.count;
        LinkedHashSet<String> ings = new LinkedHashSet<>();
        for (String ing : recipe.ingredients) ings.add(displayName(ing));
        return result + " ← [" + recipe.type + "] " + String.join("、", ings) + "  (" + recipe.source + ")";
    }

    public static List<RecipeInfo> recipesFor(String itemId) {
        List<RecipeInfo> out = new ArrayList<>();
        if (itemId == null) return out;
        synchronized (RECIPES) {
            for (RecipeInfo r : RECIPES) if (itemId.equals(r.result)) out.add(r);
        }
        return out;
    }

    public static ItemInfo item(String id) { return ITEMS.get(id); }

    public static String retrieve(String question, List<String> extraIds, int topK) {
        Set<String> terms = expandTerms(tokenize(question));
        if (extraIds != null) {
            for (String id : extraIds) {
                terms.add(id == null ? "" : id.toLowerCase(Locale.ROOT));
                ItemInfo info = ITEMS.get(id);
                if (info != null) {
                    if (!info.zh.isBlank()) terms.add(info.zh.toLowerCase(Locale.ROOT));
                    if (!info.en.isBlank()) terms.add(info.en.toLowerCase(Locale.ROOT));
                }
            }
        }
        record Hit(int score, String text) {}
        List<Hit> hits = new ArrayList<>();
        synchronized (CHUNKS) {
            for (Chunk c : CHUNKS) {
                int score = scoreText(c.title + "\n" + c.body, terms);
                if (score > 0) {
                    hits.add(new Hit(score, "來源：" + c.source + "\n" + c.title + "\n" + trim(c.body, 900)));
                }
            }
        }
        Set<String> interest = new LinkedHashSet<>();
        for (ItemInfo info : ITEMS.values()) {
            int score = 0;
            String asked = String.join("", terms);
            if (!info.zh.isBlank() && asked.contains(info.zh.toLowerCase(Locale.ROOT))) score += 30;
            for (String term : terms) {
                if (term.length() >= 2 && !info.zh.isBlank() && info.zh.contains(term)) score += 8;
                if (term.length() >= 3 && (info.en.toLowerCase(Locale.ROOT).contains(term) || info.id.toLowerCase(Locale.ROOT).contains(term))) score += 4;
            }
            if (score > 0) interest.add(info.id);
        }
        if (extraIds != null) interest.addAll(extraIds);
        synchronized (RECIPES) {
            int rec = 0;
            for (RecipeInfo r : RECIPES) {
                if (!interest.contains(r.result) && r.ingredients.stream().noneMatch(interest::contains)) continue;
                hits.add(new Hit(20, "來源：" + r.source + "\n配方：" + formatRecipe(r)));
                if (++rec >= 12) break;
            }
        }
        hits.sort((a, b) -> Integer.compare(b.score, a.score));
        StringBuilder sb = new StringBuilder();
        int n = 0;
        Set<String> seen = new LinkedHashSet<>();
        for (Hit h : hits) {
            if (!seen.add(h.text)) continue;
            sb.append("---\n").append(h.text).append("\n");
            if (++n >= topK) break;
        }
        if (n == 0) sb.append("（沒有對到知識庫片段）\n");
        return sb.toString();
    }

    public static String localAnswer(String question, GameContext ctx) {
        String retrieved = retrieve(question, ctx == null ? List.of() : ctx.interestIds, Math.max(6, AiConfig.get().topK));
        StringBuilder sb = new StringBuilder();
        sb.append("【本地知識庫】CLI 不可用時，只根據伺服器上的模組語言檔、配方、Ponder／提示／成就與策展 FAQ 回答。\n\n");
        // Prefer FAQ / exact recipes at the top of retrieved
        sb.append(retrieved);
        sb.append("\n索引：").append(status);
        return sb.toString().trim();
    }

    static List<String> tokenize(String question) {
        List<String> terms = new ArrayList<>();
        if (question == null || question.isBlank()) return terms;
        StringBuilder latin = new StringBuilder();
        List<Integer> cjk = new ArrayList<>();
        Runnable flushCjk = () -> {
            if (cjk.isEmpty()) return;
            StringBuilder all = new StringBuilder();
            for (int cp : cjk) all.appendCodePoint(cp);
            if (all.length() >= 2) terms.add(all.toString().toLowerCase(Locale.ROOT));
            for (int i = 0; i + 1 < cjk.size(); i++) {
                terms.add(new String(new int[]{cjk.get(i), cjk.get(i + 1)}, 0, 2).toLowerCase(Locale.ROOT));
            }
            cjk.clear();
        };
        for (int i = 0; i < question.length(); ) {
            int cp = question.codePointAt(i);
            i += Character.charCount(cp);
            if (Tokens.isCjk(cp)) {
                if (latin.length() >= 2) terms.add(latin.toString().toLowerCase(Locale.ROOT));
                latin.setLength(0);
                cjk.add(cp);
            } else if (Character.isLetterOrDigit(cp) || cp == '_' || cp == ':' || cp == '-' || cp == '/') {
                flushCjk.run();
                latin.appendCodePoint(cp);
            } else {
                if (latin.length() >= 2) terms.add(latin.toString().toLowerCase(Locale.ROOT));
                latin.setLength(0);
                flushCjk.run();
            }
        }
        if (latin.length() >= 2) terms.add(latin.toString().toLowerCase(Locale.ROOT));
        flushCjk.run();
        return terms;
    }

    private static Set<String> expandTerms(List<String> terms) {
        Set<String> out = new LinkedHashSet<>();
        for (String t : terms) {
            out.add(t.toLowerCase(Locale.ROOT));
            Set<String> syn = SYNONYMS.get(t.toLowerCase(Locale.ROOT));
            if (syn != null) out.addAll(syn);
        }
        return out;
    }

    private static int scoreText(String text, Set<String> terms) {
        String lower = text.toLowerCase(Locale.ROOT);
        int score = 0;
        for (String term : terms) {
            if (term.length() < 2) continue;
            if (lower.contains(term)) score += Math.min(12, term.length());
        }
        return score;
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        String t = s.strip();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }
}
