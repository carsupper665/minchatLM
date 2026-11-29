package minechatlm;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import minechatlm.util.JsonUtil;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Jar / FAQ / datapack extraction for {@link KnowledgeIndex}. Package-private:
 * the index keeps storage, collision tables, and retrieval.
 */
final class KbExtractor {
    static final String MINECRAFT_ZH_TW = "assets/minecraft/lang/zh_tw.json";
    private static final List<String> LANGUAGES = List.of("zh_tw", "zh_cn", "en_us");
    private static final Pattern PONDER_LINE = Pattern.compile("(.+)\\.ponder\\.(.+)\\.(header|text_([0-9]+))");
    private static final Pattern PATCHOULI_ENTRY =
            Pattern.compile("(.+/patchouli_books/[^/]+/)(zh_tw|zh_cn|en_us)(/entries/.+\\.json)");
    private static final Pattern MODONOMICON_BOOK =
            Pattern.compile("(.+/modonomicon/books/[^/]+/)(entries|pages)/(.+)\\.json");
    private static final Pattern BOOK_TRANSLATION = Pattern.compile("<t>([^<]+)</t>");

    private KbExtractor() {}

    static void indexJar(KnowledgeIndex idx, Path jar) {
        indexResources(idx, KbResources.jar(jar));
    }

    static void indexResources(KnowledgeIndex idx, KbResources resources) {
        try {
            resources.forEach((name, opener) -> {
                String lower = name.toLowerCase(Locale.ROOT);
                try (InputStream in = opener.open()) {
                    if (isLang(lower)) indexLang(idx, name, in);
                    else if (lower.endsWith(".json") && (lower.contains("/patchouli_books/")
                            || lower.contains("/modonomicon/books/"))) collectBook(idx.tutorials, name, in);
                    else if (isRecipe(lower)) indexRecipe(idx, name, in);
                    else if (isAdvancement(lower)) indexAdvancement(idx, name, in);
                    else if (lower.endsWith(".json") && lower.contains("/guidebook/")) indexGuidebook(idx, name, in);
                    else idx.facts.indexEntry(name, in);
                } catch (Exception ignored) {}
            });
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

    private static void indexLang(KnowledgeIndex idx, String path, InputStream in) {
        JsonElement root;
        try { root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)); }
        catch (Exception e) { return; }
        if (!root.isJsonObject()) return;
        boolean zh = path.toLowerCase(Locale.ROOT).contains("zh_");
        boolean tw = path.toLowerCase(Locale.ROOT).contains("zh_tw");
        JsonObject obj = root.getAsJsonObject();
        idx.tutorials.languages.add(new Language(path, obj));
        for (var e : obj.entrySet()) {
            if (!e.getValue().isJsonPrimitive()) continue;
            String key = e.getKey();
            String value = e.getValue().getAsString();
            if (value.isBlank()) continue;
            String id = KnowledgeIndex.langKeyToId(key);
            if (id != null) {
                KnowledgeIndex.ItemInfo info = idx.items().computeIfAbsent(id, KnowledgeIndex.ItemInfo::new);
                if (zh) {
                    if (info.zh.isBlank() || tw) info.zh = stripSection(value);
                } else if (info.en.isBlank()) {
                    info.en = stripSection(value);
                }
                idx.facts.markBlockLang(key);
            }
            idx.facts.noteLang(key, stripSection(value), zh, tw);
            if (isNarrativeKey(key) && !PONDER_LINE.matcher(key).matches() && value.length() >= 8) {
                KnowledgeIndex.Chunk c = new KnowledgeIndex.Chunk();
                c.source = path + "#" + key;
                c.title = key;
                c.body = stripSection(value);
                c.kind = kindOfLangKey(key);
                idx.addChunk(c);
            }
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

    private record BookEntry(String path, int priority, JsonObject data) {}

    private static void collectBook(Tutorials pending, String path, InputStream in) {
        var patchouli = PATCHOULI_ENTRY.matcher(path);
        var modonomicon = MODONOMICON_BOOK.matcher(path);
        boolean localized = patchouli.matches();
        if (!localized && !modonomicon.matches()) return;
        JsonElement root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        if (!root.isJsonObject()) return;
        if (!localized && modonomicon.group(2).equals("pages")) {
            String page = modonomicon.group(3);
            int slash = page.lastIndexOf('/');
            if (slash < 0) return;
            String entry = modonomicon.group(1) + "entries/" + page.substring(0, slash) + ".json";
            pending.pageFiles.computeIfAbsent(entry, key -> new TreeMap<>()).put(path, root.getAsJsonObject());
            return;
        }
        String id = localized ? patchouli.group(1) + patchouli.group(3).substring(1) : path;
        int priority = localized ? LANGUAGES.indexOf(patchouli.group(2)) : 0;
        pending.books.merge(id, new BookEntry(path, priority, root.getAsJsonObject()),
                (previous, candidate) -> candidate.priority() < previous.priority() ? candidate : previous);
    }

    private record Language(String path, JsonObject data) {}
    private record Scene(KnowledgeIndex.Chunk doc, TreeMap<BigInteger, String> lines, LinkedHashSet<String> searchText) {}

    static final class Tutorials {
        private final List<Language> languages = new ArrayList<>();
        private final Map<String, BookEntry> books = new LinkedHashMap<>();
        private final Map<String, Map<String, JsonObject>> pageFiles = new LinkedHashMap<>();
    }

    static void indexTutorials(KnowledgeIndex idx) {
        var pending = idx.tutorials;
        Map<String, String> translations = new LinkedHashMap<>();
        Map<String, Scene> scenes = new LinkedHashMap<>();
        for (String locale : LANGUAGES) {
            for (Language lang : pending.languages) {
                if (!lang.path().toLowerCase(Locale.ROOT).endsWith("/" + locale + ".json")) continue;
                for (var entry : lang.data().entrySet()) {
                    String key = entry.getKey();
                    var line = PONDER_LINE.matcher(key);
                    boolean ponder = line.matches();
                    if (!ponder && pending.books.isEmpty()) continue;
                    if (!entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString()) continue;
                    String value = stripSection(entry.getValue().getAsString());
                    if (value.isBlank()) continue;
                    if (!pending.books.isEmpty()) translations.putIfAbsent(key, value);
                    if (!ponder) continue;
                    BigInteger order = line.group(4) == null ? BigInteger.valueOf(-1) : new BigInteger(line.group(4));
                    String sceneKey = key.substring(0, line.start(3) - 1);
                    Scene scene = scenes.computeIfAbsent(sceneKey, id -> {
                        KnowledgeIndex.Chunk c = new KnowledgeIndex.Chunk();
                        c.source = lang.path() + "#" + id;
                        c.kind = "ponder";
                        c.ponderScene = line.group(1) + ":" + line.group(2);
                        return new Scene(c, new TreeMap<>(), new LinkedHashSet<>());
                    });
                    scene.lines().putIfAbsent(order, value);
                    scene.searchText().add(value);
                }
            }
        }
        for (Scene scene : scenes.values()) {
            KnowledgeIndex.Chunk c = scene.doc();
            c.title = scene.lines().getOrDefault(BigInteger.valueOf(-1), c.ponderScene);
            c.body = String.join("\n", scene.lines().values());
            scene.searchText().removeAll(scene.lines().values());
            c.searchText = String.join("\n", scene.searchText());
            idx.addChunk(c);
        }
        for (BookEntry book : pending.books.values()) indexBook(idx, book, translations,
                pending.pageFiles.getOrDefault(book.path(), Map.of()).values());
        pending.languages.clear();
        pending.books.clear();
        pending.pageFiles.clear();
    }

    private static List<JsonElement> bookPages(JsonObject entry, Iterable<JsonObject> pageFiles) {
        List<JsonElement> pages = new ArrayList<>();
        JsonElement inline = entry.get("pages");
        if (inline != null && inline.isJsonArray()) pages.addAll(inline.getAsJsonArray().asList());
        List<JsonObject> appended = new ArrayList<>();
        for (JsonObject page : pageFiles) {
            String field = text(page, "id").isBlank() ? "anchor" : "id";
            String target = text(page, field);
            int index = target.isBlank() ? JsonUtil.intOf(page, "index", -1) : -1;
            for (int i = 0; !target.isBlank() && i < pages.size(); i++) {
                if (pages.get(i).isJsonObject() && target.equals(text(pages.get(i).getAsJsonObject(), field))) {
                    index = i;
                    break;
                }
            }
            if (index >= 0 && index < pages.size()) pages.set(index, page);
            else if (field.equals("id") || (target.isBlank() && !page.has("index"))) appended.add(page);
        }
        appended.sort(Comparator.comparingInt(page -> JsonUtil.intOf(page, "sort_number", Integer.MAX_VALUE)));
        pages.addAll(appended);
        return pages;
    }

    private static void indexBook(KnowledgeIndex idx, BookEntry book, Map<String, String> translations,
                                  Iterable<JsonObject> pageFiles) {
        KnowledgeIndex.Chunk c = new KnowledgeIndex.Chunk();
        c.source = book.path();
        c.kind = "book";
        c.title = bookText(book.data().get("name"), translations);
        List<String> lines = new ArrayList<>();
        for (JsonElement page : bookPages(book.data(), pageFiles)) {
            if (page.isJsonObject()) {
                for (String field : List.of("title", "name", "text")) {
                    String value = bookText(page.getAsJsonObject().get(field), translations);
                    if (!value.isBlank()) lines.add(value);
                }
            } else {
                String value = bookText(page, translations);
                if (!value.isBlank()) lines.add(value);
            }
        }
        c.body = String.join("\n", lines);
        idx.addChunk(c);
    }

    private static String bookText(JsonElement value, Map<String, String> translations) {
        if (value == null || value.isJsonNull()) return "";
        if (value.isJsonArray()) {
            StringBuilder text = new StringBuilder();
            for (JsonElement part : value.getAsJsonArray()) text.append(bookText(part, translations));
            return text.toString();
        }
        if (value.isJsonObject()) {
            JsonObject component = value.getAsJsonObject();
            String key = text(component, "translate");
            return (key.isBlank() ? text(component, "text")
                    : translations.getOrDefault(key, text(component, "fallback")))
                    + bookText(component.get("extra"), translations);
        }
        String text = value.getAsString();
        String translated = translations.getOrDefault(text, stripSection(text));
        return BOOK_TRANSLATION.matcher(translated).replaceAll(ref ->
                Matcher.quoteReplacement(translations.getOrDefault(ref.group(1), ref.group(1))));
    }

    private static void indexGuidebook(KnowledgeIndex idx, String path, InputStream in) {
        String raw;
        try { raw = new String(in.readAllBytes(), StandardCharsets.UTF_8); }
        catch (Exception e) { return; }
        if (raw.length() < 40) return;
        // Keep a short plain-text extract, not the raw JSON dump (that burned tokens).
        String stripped = raw.replaceAll("\"[a-zA-Z0-9_./:-]+\"\\s*:", " ")
                .replaceAll("[{}\\[\\],]", " ")
                .replaceAll("\\s+", " ")
                .strip();
        if (stripped.length() < 40) return;
        KnowledgeIndex.Chunk c = new KnowledgeIndex.Chunk();
        c.source = path;
        c.kind = "book";
        c.title = path;
        c.body = stripped.length() > 800 ? stripped.substring(0, 800) : stripped;
        idx.addChunk(c);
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
