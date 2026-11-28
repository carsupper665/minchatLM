package lunchtime.ai;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Structured knowledge tools. The model (via MCP) or a local fallback calls these
 * instead of receiving a pre-dumped KB text blob in the prompt.
 */
public final class KbTools {
    public static final int DEFAULT_LIMIT = 8;
    public static final int RECIPE_LIMIT = 6;
    public static final int DOC_LIMIT = 6;
    public static final int RESULT_TOKEN_CAP = 1200;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private KbTools() {}

    public static JsonObject dispatch(String name, JsonObject args) {
        if (args == null) args = new JsonObject();
        String raw = name == null ? "" : name.trim();
        int sep = raw.lastIndexOf("__");
        String n = sep >= 0 ? raw.substring(sep + 2) : raw;
        return switch (n) {
            case "search_items" -> searchItems(str(args, "query"), ids(args, "extra_ids"), num(args, "limit", DEFAULT_LIMIT));
            case "get_item" -> getItem(str(args, "id"));
            case "get_recipe" -> getRecipe(str(args, "id"), num(args, "limit", RECIPE_LIMIT));
            case "get_usage" -> getUsage(str(args, "id"), num(args, "limit", RECIPE_LIMIT));
            case "search_docs" -> searchDocs(str(args, "query"), ids(args, "extra_ids"), num(args, "limit", DOC_LIMIT));
            case "get_doc" -> getDoc(str(args, "source"));
            default -> err("unknown tool: " + name);
        };
    }

    public static JsonObject searchItems(String query, List<String> extraIds, int limit) {
        KnowledgeIndex idx = KnowledgeBase.index();
        JsonObject out = ok();
        JsonArray items = new JsonArray();
        if (idx == null) { out.add("items", items); return out; }
        if (limit < 1) limit = DEFAULT_LIMIT;
        KnowledgeIndex.RetrieveResult r = idx.retrieve(query, extraIds, Math.max(limit * 3, 12), 2000);
        Set<String> seen = new LinkedHashSet<>();
        // Prefer explicit extra ids first if they exist.
        if (extraIds != null) {
            for (String id : extraIds) {
                KnowledgeIndex.ItemInfo info = idx.item(id);
                if (info == null || !seen.add(info.id)) continue;
                items.add(itemObj(info, 100));
                if (items.size() >= limit) break;
            }
        }
        // Direct lexical scan so a high-scoring ponder chunk cannot crowd items out.
        String asked = query == null ? "" : query.toLowerCase(java.util.Locale.ROOT);
        if (!asked.isBlank()) {
            java.util.List<KnowledgeIndex.ItemInfo> hits = new java.util.ArrayList<>();
            for (KnowledgeIndex.ItemInfo info : idx.items().values()) {
                int s = 0;
                if (!info.id.isBlank() && asked.contains(info.id.toLowerCase(java.util.Locale.ROOT))) s += 80;
                String path = info.id.contains(":") ? info.id.substring(info.id.indexOf(':') + 1) : info.id;
                if (!path.isBlank() && asked.contains(path.toLowerCase(java.util.Locale.ROOT))) s += 60;
                if (!info.zh.isBlank() && (asked.contains(info.zh.toLowerCase(java.util.Locale.ROOT))
                        || info.zh.toLowerCase(java.util.Locale.ROOT).contains(asked))) s += 70;
                if (!info.en.isBlank() && asked.contains(info.en.toLowerCase(java.util.Locale.ROOT))) s += 50;
                if (s > 0) {
                    // stash score in a temporary Hit-like way by sorting after
                    hits.add(info);
                }
            }
            // Prefer shorter / exact display names by scoring again when adding.
            hits.sort((a, b) -> Integer.compare(itemLexScore(b, asked), itemLexScore(a, asked)));
            for (KnowledgeIndex.ItemInfo info : hits) {
                if (items.size() >= limit) break;
                if (seen.add(info.id)) items.add(itemObj(info, itemLexScore(info, asked)));
            }
        }
        if (r != null) {
            for (KnowledgeIndex.Hit h : r.selected) {
                if (items.size() >= limit) break;
                if (!"item".equals(h.kind) && !"recipe".equals(h.kind)) continue;
                String id = h.key;
                KnowledgeIndex.ItemInfo info = idx.item(id);
                if (info == null) {
                    if (!seen.add("hit:" + h.id())) continue;
                    JsonObject o = new JsonObject();
                    o.addProperty("id", id);
                    o.addProperty("kind", h.kind);
                    o.addProperty("name", h.text == null ? id : trim(h.text, 80));
                    o.addProperty("score", h.score);
                    items.add(o);
                } else if (seen.add(info.id)) {
                    items.add(itemObj(info, h.score));
                }
            }
        }
        out.add("items", items);
        out.addProperty("query", query == null ? "" : query);
        cap(out);
        return out;
    }

    public static JsonObject getItem(String id) {
        KnowledgeIndex idx = KnowledgeBase.index();
        if (idx == null || id == null || id.isBlank()) return err("missing item id");
        KnowledgeIndex.ItemInfo info = idx.item(id);
        if (info == null) return err("unknown item: " + id);
        JsonObject out = ok();
        out.add("item", itemObj(info, 0));
        out.add("recipes", recipeArr(idx, idx.recipesFor(id), 3));
        out.add("usages", recipeArr(idx, idx.usagesFor(id), 3));
        cap(out);
        return out;
    }

    public static JsonObject getRecipe(String id, int limit) {
        KnowledgeIndex idx = KnowledgeBase.index();
        if (idx == null || id == null || id.isBlank()) return err("missing item id");
        if (limit < 1) limit = RECIPE_LIMIT;
        JsonObject out = ok();
        out.addProperty("id", id);
        out.addProperty("name", idx.displayName(id));
        out.add("recipes", recipeArr(idx, idx.recipesFor(id), limit));
        cap(out);
        return out;
    }

    public static JsonObject getUsage(String id, int limit) {
        KnowledgeIndex idx = KnowledgeBase.index();
        if (idx == null || id == null || id.isBlank()) return err("missing item id");
        if (limit < 1) limit = RECIPE_LIMIT;
        JsonObject out = ok();
        out.addProperty("id", id);
        out.addProperty("name", idx.displayName(id));
        out.add("usages", recipeArr(idx, idx.usagesFor(id), limit));
        cap(out);
        return out;
    }

    public static JsonObject searchDocs(String query, List<String> extraIds, int limit) {
        KnowledgeIndex idx = KnowledgeBase.index();
        JsonObject out = ok();
        JsonArray docs = new JsonArray();
        if (idx != null) {
            if (limit < 1) limit = DOC_LIMIT;
            KnowledgeIndex.RetrieveResult r = idx.retrieve(query, extraIds, Math.max(limit * 2, 8), 2000);
            for (KnowledgeIndex.Hit h : r.selected) {
                if ("item".equals(h.kind) || "recipe".equals(h.kind)) continue;
                JsonObject o = new JsonObject();
                o.addProperty("source", h.key);
                o.addProperty("kind", h.kind);
                o.addProperty("score", h.score);
                o.addProperty("text", trim(h.text, 400));
                docs.add(o);
                if (docs.size() >= limit) break;
            }
        }
        out.add("docs", docs);
        out.addProperty("query", query == null ? "" : query);
        cap(out);
        return out;
    }

    public static JsonObject getDoc(String source) {
        KnowledgeIndex idx = KnowledgeBase.index();
        if (idx == null || source == null || source.isBlank()) return err("missing source");
        KnowledgeIndex.Chunk c = idx.doc(source);
        if (c == null) return err("unknown source: " + source);
        JsonObject out = ok();
        JsonObject o = new JsonObject();
        o.addProperty("source", c.source);
        o.addProperty("kind", c.kind);
        o.addProperty("title", c.title);
        o.addProperty("text", trim(c.body, 800));
        out.add("doc", o);
        cap(out);
        return out;
    }

    /**
     * Local tool path for eval and CLI-less fallback: rewrite-aware search plus
     * recipes for the top items. Returns compact JSON (not a prose dump).
     */
    public static JsonObject gather(String query, List<String> extraIds) {
        JsonObject out = ok();
        JsonObject items = searchItems(query, extraIds, 5);
        out.add("search_items", items);
        JsonArray recipes = new JsonArray();
        if (items.has("items") && items.get("items").isJsonArray()) {
            int n = 0;
            for (var el : items.getAsJsonArray("items")) {
                if (!el.isJsonObject()) continue;
                String id = el.getAsJsonObject().has("id") ? el.getAsJsonObject().get("id").getAsString() : "";
                if (id.isBlank()) continue;
                JsonObject rec = getRecipe(id, 4);
                recipes.add(rec);
                if (++n >= 3) break;
            }
        }
        out.add("recipes", recipes);
        JsonObject docs = searchDocs(query, extraIds, 4);
        out.add("search_docs", docs);
        cap(out, RESULT_TOKEN_CAP * 2);
        return out;
    }

    public static String gatherText(String query, List<String> extraIds) {
        return GSON.toJson(gather(query, extraIds));
    }

    public static List<String> focusIdsFrom(JsonObject gathered) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        if (gathered == null) return new ArrayList<>();
        collectIds(gathered, ids);
        return new ArrayList<>(ids);
    }

    public static void writeSnapshot(Path dir) {
        if (dir == null) return;
        KnowledgeIndex idx = KnowledgeBase.index();
        if (idx == null) return;
        try {
            Files.createDirectories(dir);
            JsonObject root = new JsonObject();
            root.addProperty("items", idx.itemCount());
            root.addProperty("recipes", idx.recipeCount());
            root.addProperty("docs", idx.chunkCount());
            root.addProperty("status", idx.status());
            JsonArray items = new JsonArray();
            for (KnowledgeIndex.ItemInfo info : idx.items().values()) items.add(itemObj(info, 0));
            Files.writeString(dir.resolve("items.json"), GSON.toJson(items), StandardCharsets.UTF_8);
            JsonArray recs = new JsonArray();
            for (KnowledgeIndex.RecipeInfo r : idx.recipes()) recs.add(recipeObj(idx, r));
            Files.writeString(dir.resolve("recipes.json"), GSON.toJson(recs), StandardCharsets.UTF_8);
            JsonArray docs = new JsonArray();
            for (KnowledgeIndex.Chunk c : idx.docs()) {
                JsonObject o = new JsonObject();
                o.addProperty("source", c.source);
                o.addProperty("kind", c.kind);
                o.addProperty("title", c.title);
                o.addProperty("text", trim(c.body, 1200));
                docs.add(o);
            }
            Files.writeString(dir.resolve("docs.json"), GSON.toJson(docs), StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("meta.json"), GSON.toJson(root), StandardCharsets.UTF_8);
            LunchtimeAi.LOGGER.info("[lunchtime-ai] wrote KB snapshot {} ({} items, {} recipes, {} docs)",
                    dir, idx.itemCount(), idx.recipeCount(), idx.chunkCount());
        } catch (Exception e) {
            LunchtimeAi.LOGGER.warn("[lunchtime-ai] KB snapshot failed: {}", e.toString());
        }
    }

    private static void collectIds(JsonObject o, Set<String> ids) {
        if (o.has("items") && o.get("items").isJsonArray()) {
            for (var el : o.getAsJsonArray("items")) {
                if (el.isJsonObject() && el.getAsJsonObject().has("id")) {
                    String id = el.getAsJsonObject().get("id").getAsString();
                    if (id != null && id.contains(":")) ids.add(id);
                }
            }
        }
        if (o.has("id") && o.get("id").isJsonPrimitive()) {
            String id = o.get("id").getAsString();
            if (id != null && id.contains(":")) ids.add(id);
        }
        if (o.has("search_items") && o.get("search_items").isJsonObject()) {
            collectIds(o.getAsJsonObject("search_items"), ids);
        }
        if (o.has("recipes") && o.get("recipes").isJsonArray()) {
            for (var el : o.getAsJsonArray("recipes")) if (el.isJsonObject()) collectIds(el.getAsJsonObject(), ids);
        }
    }

    private static int itemLexScore(KnowledgeIndex.ItemInfo info, String asked) {
        int s = 0;
        if (info == null || asked == null || asked.isBlank()) return 0;
        String id = info.id == null ? "" : info.id.toLowerCase(java.util.Locale.ROOT);
        String path = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        String zh = info.zh == null ? "" : info.zh.toLowerCase(java.util.Locale.ROOT);
        String en = info.en == null ? "" : info.en.toLowerCase(java.util.Locale.ROOT);
        if (!id.isBlank() && asked.contains(id)) s += 80;
        if (!path.isBlank() && asked.contains(path)) s += 60;
        if (!zh.isBlank() && (asked.contains(zh) || zh.contains(asked))) s += 70;
        if (!en.isBlank() && asked.contains(en)) s += 50;
        if (!zh.isBlank() && zh.equals(asked)) s += 40;
        return s;
    }

    private static JsonObject itemObj(KnowledgeIndex.ItemInfo info, int score) {
        JsonObject o = new JsonObject();
        o.addProperty("id", info.id);
        o.addProperty("zh", info.zh);
        o.addProperty("en", info.en);
        o.addProperty("name", info.display());
        if (score > 0) o.addProperty("score", score);
        o.addProperty("source", "item:" + info.id);
        return o;
    }

    private static JsonArray recipeArr(KnowledgeIndex idx, List<KnowledgeIndex.RecipeInfo> list, int limit) {
        JsonArray a = new JsonArray();
        if (list == null) return a;
        int n = 0;
        for (KnowledgeIndex.RecipeInfo r : list) {
            a.add(recipeObj(idx, r));
            if (++n >= limit) break;
        }
        return a;
    }

    private static JsonObject recipeObj(KnowledgeIndex idx, KnowledgeIndex.RecipeInfo r) {
        JsonObject o = new JsonObject();
        o.addProperty("type", r.type);
        o.addProperty("result", r.result);
        o.addProperty("result_name", idx.displayName(r.result));
        o.addProperty("count", r.count);
        o.addProperty("source", r.source);
        o.addProperty("formatted", idx.formatRecipe(r));
        JsonArray ings = new JsonArray();
        for (String ing : r.ingredients) {
            JsonObject i = new JsonObject();
            i.addProperty("id", ing);
            i.addProperty("name", idx.displayName(ing));
            ings.add(i);
        }
        o.add("ingredients", ings);
        return o;
    }

    private static JsonObject ok() {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        return o;
    }

    private static JsonObject err(String msg) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", msg);
        return o;
    }

    private static void cap(JsonObject o) { cap(o, RESULT_TOKEN_CAP); }

    private static void cap(JsonObject o, int tokenCap) {
        String s = GSON.toJson(o);
        if (Tokens.estimate(s) <= tokenCap) return;
        o.addProperty("truncated", true);
        // Drop the heaviest array we can find.
        for (String key : new String[] {"docs", "usages", "recipes", "items", "search_docs"}) {
            if (o.has(key) && o.get(key).isJsonArray() && o.getAsJsonArray(key).size() > 2) {
                JsonArray a = o.getAsJsonArray(key);
                JsonArray cut = new JsonArray();
                int keep = Math.max(1, a.size() / 2);
                for (int i = 0; i < keep; i++) cut.add(a.get(i));
                o.add(key, cut);
                s = GSON.toJson(o);
                if (Tokens.estimate(s) <= tokenCap) return;
            }
        }
    }

    private static String str(JsonObject o, String k) {
        if (o == null || !o.has(k) || !o.get(k).isJsonPrimitive()) return "";
        try { return o.get(k).getAsString(); } catch (Exception e) { return ""; }
    }

    private static int num(JsonObject o, String k, int def) {
        if (o == null || !o.has(k) || !o.get(k).isJsonPrimitive()) return def;
        try { return o.get(k).getAsInt(); } catch (Exception e) { return def; }
    }

    private static List<String> ids(JsonObject o, String k) {
        List<String> out = new ArrayList<>();
        if (o == null || !o.has(k)) return out;
        if (o.get(k).isJsonArray()) {
            for (var el : o.getAsJsonArray(k)) {
                if (el.isJsonPrimitive()) out.add(el.getAsString());
            }
        } else if (o.get(k).isJsonPrimitive()) {
            String s = o.get(k).getAsString();
            if (!s.isBlank()) out.add(s);
        }
        return out;
    }

    private static String trim(String s, int maxChars) {
        if (s == null) return "";
        String t = s.replace('\r', ' ').trim();
        return t.length() <= maxChars ? t : t.substring(0, maxChars) + "…";
    }
}
