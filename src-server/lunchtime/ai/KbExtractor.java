package lunchtime.ai;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Jar / FAQ / datapack extraction for {@link KnowledgeIndex}. Package-private:
 * the index keeps storage, collision tables, and retrieval.
 */
final class KbExtractor {
    private KbExtractor() {}

    static void indexJar(KnowledgeIndex idx, Path jar) {
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(jar.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                java.util.zip.ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                try (InputStream in = zip.getInputStream(entry)) {
                    if (isLang(lower)) indexLang(idx, name, in);
                    else if (isRecipe(lower)) indexRecipe(idx, name, in);
                    else if (isAdvancement(lower)) indexAdvancement(idx, name, in);
                    else if (isPatchouliOrBook(lower)) indexBookPage(idx, name, in);
                    else idx.facts.indexEntry(name, in);
                } catch (Exception ignored) {}
            }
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
        return lower.contains("/patchouli_books/") || lower.contains("/modonomicon/") || lower.contains("/guidebook/");
    }

    private static void indexLang(KnowledgeIndex idx, String path, InputStream in) {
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
            if (isNarrativeKey(key) && value.length() >= 8) {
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

    private static void indexBookPage(KnowledgeIndex idx, String path, InputStream in) {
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
