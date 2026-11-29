package lunchtime.ai;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Jar / FAQ / datapack extraction for {@link KnowledgeIndex}. Package-private:
 * the index keeps storage, collision tables, and retrieval.
 */
final class KbExtractor {
    private static final Pattern PONDER_PART = Pattern.compile("(.+\\.ponder\\..+)\\.(header|text_([0-9]{1,9}))");
    private static final Pattern MODONOMICON_PAGE =
            Pattern.compile("(data/[^/]+/modonomicon/books/[^/]+)/pages/(.+)/[^/]+\\.json");

    private KbExtractor() {}

    static String ponderSceneSource(String source) {
        int hash = source.indexOf('#');
        if (hash < 0) return source;
        var part = PONDER_PART.matcher(source.substring(hash + 1));
        return part.matches() ? source.substring(0, hash + 1) + part.group(1) : source;
    }

    static void indexJar(KnowledgeIndex idx, Path jar) {
        try {
            indexSource(idx, jar, null);
        } catch (Exception ignored) {}
    }

    static String indexVanilla(KnowledgeIndex idx, Path path) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        indexSource(idx, path, digest);
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void indexSource(KnowledgeIndex idx, Path path, MessageDigest vanillaDigest) throws IOException {
        Map<String, JsonObject> languages = new LinkedHashMap<>();
        Map<String, JsonObject> books = new TreeMap<>();
        KbReadSource.scan(path, vanillaDigest != null, (name, entry) -> {
            try (InputStream in = entry.open()) {
                if (vanillaDigest == null) {
                    indexEntry(idx, name, in, languages, books);
                } else {
                    byte[] content = in.readAllBytes();
                    vanillaDigest.update(name.getBytes(StandardCharsets.UTF_8));
                    vanillaDigest.update((byte) 0);
                    vanillaDigest.update(ByteBuffer.allocate(Integer.BYTES).putInt(content.length).array());
                    vanillaDigest.update(content);
                    indexEntry(idx, name, new ByteArrayInputStream(content), languages, books);
                }
            } catch (IOException | RuntimeException e) {
                if (vanillaDigest != null) throw e;
            }
        });
        indexBooks(idx, books, languages);
    }

    private static void indexEntry(KnowledgeIndex idx, String name, InputStream in,
                                   Map<String, JsonObject> languages, Map<String, JsonObject> books) {
        String lower = name.toLowerCase(Locale.ROOT);
        try {
            if (isLang(lower)) indexLang(idx, name, in, languages);
            else if (isRecipe(lower)) indexRecipe(idx, name, in);
            else if (isAdvancement(lower)) indexAdvancement(idx, name, in);
            else if (isPatchouliOrBook(lower)) {
                JsonElement book = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                if (book.isJsonObject()) books.put(name, book.getAsJsonObject());
            } else idx.facts.indexEntry(name, in);
        } catch (Exception ignored) {}
    }

    static void indexFaqDir(KnowledgeIndex idx, Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.md")) {
            for (Path p : stream) {
                String text = Files.readString(p, StandardCharsets.UTF_8);
                KnowledgeIndex.Chunk c = new KnowledgeIndex.Chunk();
                c.source = "faq/" + p.getFileName();
                c.kind = "faq";
                String title = p.getFileName().toString();
                for (String line : text.split("\n")) {
                    if (line.startsWith("# ")) { title = line.substring(2).trim(); break; }
                }
                c.title = title;
                c.body = text;
                idx.addChunk(c);
            }
        } catch (Exception ignored) {}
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
        String[] parts = lower.split("/", 3);
        if (parts.length < 3) return false;
        String path = "/" + parts[2];
        return path.contains("/patchouli_books/") || path.contains("/modonomicon/") || path.contains("/guidebook/");
    }

    private static void indexLang(KnowledgeIndex idx, String path, InputStream in, Map<String, JsonObject> languages) {
        JsonElement root;
        try { root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)); }
        catch (Exception e) { return; }
        if (!root.isJsonObject()) return;
        boolean vanillaEnglish = KbReadSource.VANILLA_EN_US.equals(path);
        boolean zh = path.toLowerCase(Locale.ROOT).contains("zh_");
        boolean tw = path.toLowerCase(Locale.ROOT).contains("zh_tw");
        JsonObject obj = root.getAsJsonObject();
        languages.put(path.toLowerCase(Locale.ROOT), obj);
        var scenes = new LinkedHashMap<String, TreeMap<Integer, String>>();
        for (var e : obj.entrySet()) {
            if (!e.getValue().isJsonPrimitive()) continue;
            String key = e.getKey();
            String value = e.getValue().getAsString();
            if (value.isBlank()) continue;
            String id = KnowledgeIndex.langKeyToId(key);
            // Vanilla suffixes such as banner.base.black describe variants or UI text.
            if (id != null && (!vanillaEnglish || key.split("\\.", 4).length == 3)) {
                KnowledgeIndex.ItemInfo info = idx.items().computeIfAbsent(id, KnowledgeIndex.ItemInfo::new);
                if (zh) {
                    if (info.zh.isBlank() || tw) info.zh = stripSection(value);
                } else if (info.en.isBlank() || vanillaEnglish && key.startsWith("item.minecraft.")) {
                    info.en = stripSection(value);
                }
                idx.facts.markBlockLang(key);
            }
            idx.facts.noteLang(key, stripSection(value), zh, tw);
            var part = PONDER_PART.matcher(key);
            if (part.matches()) {
                int order = part.group(3) == null ? -1 : Integer.parseInt(part.group(3));
                scenes.computeIfAbsent(part.group(1), unused -> new TreeMap<>()).put(order, stripSection(value));
                continue;
            }
            if (isNarrativeKey(key) && value.length() >= 8) {
                KnowledgeIndex.Chunk c = new KnowledgeIndex.Chunk();
                c.source = path + "#" + key;
                c.title = key;
                c.body = stripSection(value);
                c.kind = kindOfLangKey(key);
                idx.addChunk(c);
            }
        }
        for (var scene : scenes.entrySet()) {
            KnowledgeIndex.Chunk c = new KnowledgeIndex.Chunk();
            c.source = path + "#" + scene.getKey();
            c.scene = scene.getKey();
            c.title = scene.getValue().getOrDefault(-1, scene.getKey());
            c.body = String.join("\n", scene.getValue().values());
            c.kind = "ponder";
            idx.addChunk(c);
        }
    }

    private static boolean isNarrativeKey(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        // Tight: only tutorial / tooltip / tip / advancement text. Generic
        // ".description" / ".comment" keys dump UI chrome and inflate prompts.
        return k.contains(".ponder.") || k.contains("tooltip.") || k.contains(".tooltip")
                || k.contains("advancements.") && (k.endsWith(".desc") || k.endsWith(".description") || k.endsWith(".title"))
                || k.contains("tip.")
                || k.endsWith(".invalid_placement")
                || k.contains("jei.") && k.contains(".info.");
    }

    private static String kindOfLangKey(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        if (k.contains(".ponder.")) return "ponder";
        if (k.contains("tooltip.") || k.contains(".tooltip")) return "tooltip";
        if (k.contains("advancements.")) return "advancement";
        if (k.contains("tip.")) return "tip";
        return "text";
    }

    private static void indexRecipe(KnowledgeIndex idx, String path, InputStream in) {
        JsonElement root;
        try { root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)); }
        catch (Exception e) { return; }
        if (!root.isJsonObject()) return;
        JsonObject obj = root.getAsJsonObject();
        KnowledgeIndex.RecipeInfo recipe = new KnowledgeIndex.RecipeInfo();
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
        idx.recipes().add(recipe);
    }

    private static void parseResult(JsonElement el, KnowledgeIndex.RecipeInfo recipe) {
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

    private static void indexAdvancement(KnowledgeIndex idx, String path, InputStream in) {
        JsonElement root;
        try { root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)); }
        catch (Exception e) { return; }
        if (!root.isJsonObject() || !root.getAsJsonObject().has("display")) return;
        JsonObject display = root.getAsJsonObject().getAsJsonObject("display");
        String title = componentText(display.get("title"));
        String desc = componentText(display.get("description"));
        if (title.isBlank() && desc.isBlank()) return;
        KnowledgeIndex.Chunk c = new KnowledgeIndex.Chunk();
        c.source = path;
        c.kind = "advancement";
        c.title = title.isBlank() ? path : title;
        c.body = (title.isBlank() ? "" : title + "：") + desc;
        idx.addChunk(c);
    }

    private static void indexBooks(KnowledgeIndex idx, Map<String, JsonObject> books,
                                   Map<String, JsonObject> languages) {
        Map<String, List<JsonObject>> pageFiles = new LinkedHashMap<>();
        var entries = books.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            var page = MODONOMICON_PAGE.matcher(entry.getKey());
            if (!page.matches()) continue;
            String owner = page.group(1) + "/entries/" + page.group(2) + ".json";
            pageFiles.computeIfAbsent(owner, unused -> new ArrayList<>()).add(entry.getValue());
            entries.remove();
        }
        for (var book : books.entrySet()) {
            String path = book.getKey();
            indexBookEntry(idx, path, book.getValue(), pageFiles.getOrDefault(path, List.of()), languages);
        }
    }

    private static void indexBookEntry(KnowledgeIndex idx, String path, JsonObject entry, List<JsonObject> pageFiles,
                                       Map<String, JsonObject> languages) {
        String langPath = "assets/" + path.split("/", 3)[1] + "/lang/";
        var locales = new LinkedHashSet<String>();
        for (String locale : List.of("zh_tw", "zh_cn", "en_us")) {
            if (path.contains("/" + locale + "/")) locales.add(locale);
        }
        locales.addAll(List.of("zh_tw", "zh_cn", "en_us"));
        List<JsonObject> translations = new ArrayList<>();
        for (String locale : locales) {
            JsonObject lang = languages.get(langPath + locale + ".json");
            if (lang != null) translations.add(lang);
        }
        String title = bookText(entry.get("name"), translations);
        if (title.isBlank()) title = bookText(entry.get("title"), translations);
        StringBuilder body = new StringBuilder();
        appendBookText(body, entry, translations);
        for (JsonObject page : bookPages(entry, pageFiles)) {
            JsonElement condition = page.get("load_condition");
            if (condition != null && condition.isJsonObject()
                    && "modonomicon:false".equals(text(condition.getAsJsonObject(), "type"))) {
                continue;
            }
            appendBookText(body, page, translations);
        }
        KnowledgeIndex.Chunk c = new KnowledgeIndex.Chunk();
        c.source = path;
        c.kind = "book";
        c.title = title.isBlank() ? path : title;
        c.body = body.toString();
        idx.addChunk(c);
    }

    private static List<JsonObject> bookPages(JsonObject entry, List<JsonObject> pageFiles) {
        List<JsonObject> pages = new ArrayList<>();
        JsonElement inline = entry.get("pages");
        if (inline != null && inline.isJsonArray()) {
            for (JsonElement page : inline.getAsJsonArray()) {
                pages.add(page.isJsonObject() ? page.getAsJsonObject() : new JsonObject());
            }
        }
        List<JsonObject> appended = new ArrayList<>();
        for (JsonObject page : pageFiles) {
            String id = text(page, "id");
            String anchor = text(page, "anchor");
            int target = -1;
            if (!id.isBlank() || !anchor.isBlank()) {
                String field = id.isBlank() ? "anchor" : "id";
                String value = text(page, field);
                for (int i = 0; i < pages.size(); i++) {
                    if (value.equals(text(pages.get(i), field))) {
                        target = i;
                        break;
                    }
                }
                if (id.isBlank() && target < 0) continue;
            } else if (page.has("index")) {
                target = bookNumber(page, "index", -1);
                if (target < 0 || target >= pages.size()) continue;
            }
            if (target >= 0) pages.set(target, page);
            else appended.add(page);
        }
        appended.sort(Comparator.comparingInt(page -> bookNumber(page, "sort_number", Integer.MAX_VALUE)));
        pages.addAll(appended);
        return pages;
    }

    private static int bookNumber(JsonObject page, String key, int fallback) {
        try { return Integer.parseInt(text(page, key)); }
        catch (NumberFormatException e) { return fallback; }
    }

    private static void appendBookText(StringBuilder body, JsonObject page, List<JsonObject> translations) {
        for (String key : List.of("name", "title", "title1", "title2", "subtitle", "multiblock_name", "description", "text")) {
            String value = bookText(page.get(key), translations);
            if (value.isBlank()) continue;
            if (!body.isEmpty()) body.append('\n');
            body.append(value);
        }
    }

    private static String bookText(JsonElement value, List<JsonObject> translations) {
        if (value == null) return "";
        if (value.isJsonArray()) {
            StringBuilder body = new StringBuilder();
            for (JsonElement part : value.getAsJsonArray()) body.append(bookText(part, translations));
            return body.toString();
        }
        if (value.isJsonObject()) {
            JsonObject component = value.getAsJsonObject();
            String translate = text(component, "translate");
            String content = translate.isBlank() ? text(component, "text") : bookText(component.get("translate"), translations);
            return content + bookText(component.get("extra"), translations);
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return "";
        String key = value.getAsString();
        for (JsonObject language : translations) {
            String translated = text(language, key);
            if (!translated.isBlank()) return translated;
        }
        return key;
    }

    private static String componentText(JsonElement el) {
        if (el == null) return "";
        if (el.isJsonPrimitive()) return el.getAsString();
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            String t = text(o, "translate");
            if (!t.isBlank()) return t;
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
}
