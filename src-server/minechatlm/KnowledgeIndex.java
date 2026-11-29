package minechatlm;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pack knowledge index and BM25 retrieval. Jar, FAQ, and JSON extraction lives in
 * {@link KbExtractor}. Retrieval is top-k with name/id/BM25-ish scoring, dedupe, and a
 * hard token cap so prompts stay small.
 *
 * <p>{@code src-server} ({@code minechatlm}) is the AI core shared by the dedicated
 * server and the client local brain. It must not import {@code minechatlm.client}
 * or {@code net.minecraft.client}.
 */
public final class KnowledgeIndex {
    public static final int DEFAULT_TOKEN_CAP = 4500;
    public static final int DEFAULT_TOP_K = 8;
    public static final int CHUNK_CHAR_CAP = 420;
    public static final int RECIPE_CHAR_CAP = 240;

    public static final class ItemInfo {
        public final String id;
        public String zh = "";
        public String en = "";
        public String modId = "";
        public String modNameZh = "";
        public String modNameZhAlt = "";
        public String modNameEn = "";
        public boolean placesBlock;
        public final java.util.ArrayList<String> types = new java.util.ArrayList<>();
        public final java.util.ArrayList<String> tags = new java.util.ArrayList<>();
        public final java.util.ArrayList<String> plantHints = new java.util.ArrayList<>();
        public final java.util.ArrayList<KbFacts.LootRef> loot = new java.util.ArrayList<>();
        ItemInfo(String id) {
            this.id = id;
            int c = id.indexOf(':');
            this.modId = c > 0 ? id.substring(0, c) : "";
        }
        public String display() {
            if (!zh.isBlank()) return zh + " (" + id + ")";
            if (!en.isBlank()) return en + " (" + id + ")";
            return id;
        }
        public String modDisplay() {
            if (!modNameZh.isBlank()) return modNameZh;
            if (!modNameEn.isBlank()) return modNameEn;
            return modId;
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
        public String kind = "text"; // faq, ponder, tooltip, tip, advancement, book
        String ponderScene = "";
        String searchText = "";
    }

    public static final class Hit {
        public final int score;
        public final String kind;
        public final String key;
        public final String text;
        public Hit(int score, String kind, String key, String text) {
            this.score = score;
            this.kind = kind;
            this.key = key;
            this.text = text;
        }
        public String id() { return (kind == null ? "text" : kind) + ":" + (key == null ? "" : key); }
    }

    public static final class RetrieveResult {
        public String text = "";
        public int hits = 0;
        public int bytes = 0;
        public int tokens = 0;
        public final List<Hit> selected = new ArrayList<>();
        public final List<Hit> skipped = new ArrayList<>();
    }

    private final Map<String, ItemInfo> items = new LinkedHashMap<>();
    private final List<RecipeInfo> recipes = new ArrayList<>();
    private final List<Chunk> chunks = new ArrayList<>();
    private final Map<String, Map<String, String>> languages = new LinkedHashMap<>();
    final KbExtractor.Tutorials tutorials = new KbExtractor.Tutorials();
    private final Map<String, Set<String>> synonyms = new LinkedHashMap<>();
    private final Map<String, List<RecipeInfo>> recipesByResult = new HashMap<>();
    private final Map<String, List<RecipeInfo>> recipesByIngredient = new HashMap<>();
    final KbFacts facts = new KbFacts();
    private final Map<String, List<ItemInfo>> collisionsZh = new HashMap<>();
    private final Map<String, List<ItemInfo>> collisionsEn = new HashMap<>();
    private String status = "空索引";

    public int itemCount() { return items.size(); }
    public int recipeCount() { return recipes.size(); }
    public int chunkCount() { return chunks.size(); }
    public String status() { return status; }
    public ItemInfo item(String id) { return items.get(id); }
    public Map<String, ItemInfo> items() { return items; }
    public String modDisplay(String modId) { return facts.modDisplay(modId); }
    public List<ItemInfo> collisionsFor(ItemInfo info) {
        if (info == null) return List.of();
        LinkedHashSet<ItemInfo> out = new LinkedHashSet<>();
        if (!info.zh.isBlank()) {
            List<ItemInfo> g = collisionsZh.get(normName(info.zh));
            if (g != null) out.addAll(g);
        }
        if (!info.en.isBlank()) {
            List<ItemInfo> g = collisionsEn.get(normName(info.en));
            if (g != null) out.addAll(g);
        }
        out.remove(info);
        List<ItemInfo> cross = new ArrayList<>();
        for (ItemInfo o : out) if (!o.modId.equals(info.modId)) cross.add(o);
        return cross;
    }
    public boolean isAmbiguous(ItemInfo info) {
        return info != null && !collisionsFor(info).isEmpty();
    }
    static String normName(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replace(" ", "").trim();
    }
    public void rebuildCollisions() {
        collisionsZh.clear();
        collisionsEn.clear();
        for (ItemInfo info : items.values()) {
            if (!info.zh.isBlank()) {
                collisionsZh.computeIfAbsent(normName(info.zh), k -> new ArrayList<>()).add(info);
            }
            if (!info.en.isBlank()) {
                collisionsEn.computeIfAbsent(normName(info.en), k -> new ArrayList<>()).add(info);
            }
        }
    }
    /** Cross-mod same-display-name groups (zh or en). */
    public List<List<ItemInfo>> allCollisionGroups() {
        LinkedHashMap<String, List<ItemInfo>> groups = new LinkedHashMap<>();
        for (var e : collisionsZh.entrySet()) {
            Set<String> nss = new HashSet<>();
            for (ItemInfo i : e.getValue()) nss.add(i.modId);
            if (nss.size() >= 2) groups.put("zh:" + e.getKey(), e.getValue());
        }
        for (var e : collisionsEn.entrySet()) {
            Set<String> nss = new HashSet<>();
            for (ItemInfo i : e.getValue()) nss.add(i.modId);
            if (nss.size() >= 2) groups.putIfAbsent("en:" + e.getKey(), e.getValue());
        }
        return new ArrayList<>(groups.values());
    }
    static String langKeyToIdPublic(String key) { return langKeyToId(key); }

    static String langKeyToId(String key) {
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
    public List<RecipeInfo> recipes() { return recipes; }
    public List<Chunk> docs() { return chunks; }
    public List<RecipeInfo> usagesFor(String itemId) {
        if (itemId == null || itemId.isBlank()) return List.of();
        return recipesByIngredient.getOrDefault(itemId, List.of());
    }
    public Chunk doc(String source) {
        if (source == null || source.isBlank()) return null;
        for (Chunk c : chunks) if (source.equals(c.source)) return c;
        return null;
    }

    static JsonObject docPage(Chunk c, int offset, int tokenCap) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        JsonObject doc = new JsonObject();
        doc.addProperty("source", c.source);
        doc.addProperty("kind", c.kind);
        doc.addProperty("title", c.title);
        doc.addProperty("text", "");
        out.add("doc", doc);
        int budget = tokenCap - Tokens.estimate(out.toString());
        if (budget <= 8) {
            JsonObject error = new JsonObject();
            error.addProperty("ok", false);
            error.addProperty("error", "document metadata exceeds the page budget");
            return error;
        }
        KbFileTools.Page page = KbFileTools.page(c.body, offset, budget);
        // A partial page also carries next_offset, so leave room for that field.
        if (page.next() >= 0) page = KbFileTools.page(c.body, offset, budget - 8);
        doc.addProperty("text", page.text());
        if (page.next() >= 0) out.addProperty("next_offset", page.next());
        return out;
    }

    public void setStatus(String s) { this.status = s; }

    public static KnowledgeIndex load(Path modsDir, Path faqDir) {
        return load(modsDir, faqDir, null);
    }

    /** Note returned by the pre-finish hook of {@link #load(Path, Path, java.util.function.Function)}. */
    public String augmentNote = "";

    /** @param beforeFinish runs after jar/FAQ scan and before maps/facts are finalised. */
    public static KnowledgeIndex load(Path modsDir, Path faqDir,
                                      java.util.function.Function<KnowledgeIndex, String> beforeFinish) {
        return load(modsDir, faqDir, List.of(), null, beforeFinish);
    }

    static KnowledgeIndex load(Path modsDir, Path faqDir, List<Path> builtins, Path minecraftZhTw,
                               java.util.function.Function<KnowledgeIndex, String> beforeFinish) {
        KnowledgeIndex idx = new KnowledgeIndex();
        idx.addStaticSynonyms();
        if (minecraftZhTw != null) {
            idx.indexResources(consumer -> consumer.accept(KbExtractor.MINECRAFT_ZH_TW,
                    () -> Files.newInputStream(minecraftZhTw)));
        }
        if (modsDir != null && Files.isDirectory(modsDir)) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(modsDir, "*.jar")) {
                for (Path jar : stream) idx.indexJar(jar);
            } catch (Exception ignored) {}
        }
        // The synced recipe merge keeps the first recipe with each ID.
        for (Path source : builtins) idx.indexResources(KbResources.at(source));
        if (faqDir != null) idx.indexFaqDir(faqDir);
        if (beforeFinish != null) {
            try {
                String n = beforeFinish.apply(idx);
                idx.augmentNote = n == null ? "" : n;
            } catch (Exception e) {
                idx.augmentNote = "同步配方合併失敗：" + e;
            }
        }
        idx.finish();
        return idx;
    }

    public void finish() {
        KbExtractor.indexTutorials(this);
        for (ItemInfo info : items.values()) {
            if (!info.zh.isBlank()) addSyn(info.zh, info.id, info.en);
            if (!info.en.isBlank()) addSyn(info.en, info.id, info.zh);
            addSyn(info.id, info.zh, info.en);
        }
        rebuildRecipeMaps();
        Map<String, Integer> df = new HashMap<>();
        for (int i = 0; i < chunks.size(); i++) {
            Chunk c = chunks.get(i);
            Set<String> terms = new HashSet<>(tokenize(c.title + "\n" + c.ponderScene + "\n" + c.body + "\n" + c.searchText));
            for (String t : terms) df.merge(t, 1, Integer::sum);
        }
        // per-term df is stored via a map we keep
        this.termDf = df;
        facts.finish(this);
        status = "物品 " + items.size() + "、配方 " + recipes.size() + "、知識片段 " + chunks.size();
    }

    private Map<String, Integer> termDf = new HashMap<>();

    private void rebuildRecipeMaps() {
        recipesByResult.clear();
        recipesByIngredient.clear();
        for (RecipeInfo r : recipes) {
            if (r.result != null && !r.result.isBlank()) {
                recipesByResult.computeIfAbsent(r.result, k -> new ArrayList<>()).add(r);
            }
            for (String ing : r.ingredients) {
                if (ing == null || ing.isBlank()) continue;
                recipesByIngredient.computeIfAbsent(ing, k -> new ArrayList<>()).add(r);
            }
        }
    }

    /** "data/ns/recipe(s)/path.json" → "ns:path"; "" if the source is not a datapack recipe path. */
    public static String recipeIdOf(String source) {
        if (source == null) return "";
        String s = source.replace('\\', '/');
        int d = s.indexOf("data/");
        if (d < 0) return "";
        String rest = s.substring(d + 5);
        int slash = rest.indexOf('/');
        if (slash <= 0) return "";
        String ns = rest.substring(0, slash);
        String after = rest.substring(slash + 1);
        String path;
        if (after.startsWith("recipe/")) path = after.substring(7);
        else if (after.startsWith("recipes/")) path = after.substring(8);
        else return "";
        if (path.endsWith(".json")) path = path.substring(0, path.length() - 5);
        return ns + ":" + path;
    }

    /** Result of {@link #mergeSyncedRecipes}. */
    public static final class MergeStats {
        public int synced, kept, added, dropped;
        @Override public String toString() {
            return "伺服器同步配方 " + synced + "（沿用模組檔 " + kept + "、新增 " + added + "、移除伺服器沒有的 " + dropped + "）";
        }
    }

    /**
     * Client local mode: merge the recipe list the connected server synced to this client
     * (1.21.1 still sends every recipe on join / reload). Jar recipes keep their richer
     * ingredient data (tags); recipes the server does not have (disabled by conditions,
     * removed by datapacks/KubeJS) are dropped; server-only recipes are added.
     * Call before the index is published (not thread-safe).
     *
     * @param synced recipe id → info; ids look like "ns:path"
     */
    public MergeStats mergeSyncedRecipes(Map<String, RecipeInfo> synced) {
        MergeStats st = new MergeStats();
        if (synced == null || synced.isEmpty()) return st;
        st.synced = synced.size();
        Set<String> seen = new HashSet<>();
        List<RecipeInfo> next = new ArrayList<>(recipes.size() + synced.size());
        for (RecipeInfo r : recipes) {
            String id = recipeIdOf(r.source);
            if (id.isEmpty()) { next.add(r); continue; } // non-datapack sources stay
            if (synced.containsKey(id)) {
                if (seen.add(id)) { next.add(r); st.kept++; }
            } else {
                st.dropped++;
            }
        }
        // Server-only recipes. Vanilla-type ones (minecraft jar recipes such as smelting a potato,
        // never present in the mods folder) go first so get_recipe shows the basic way before mod variants.
        List<RecipeInfo> vanillaFirst = new ArrayList<>();
        for (Map.Entry<String, RecipeInfo> e : synced.entrySet()) {
            if (seen.contains(e.getKey())) continue;
            RecipeInfo r = e.getValue();
            if (r == null || r.result == null || r.result.isBlank() || r.ingredients.isEmpty()) continue;
            if (r.type != null && r.type.startsWith("minecraft:")) vanillaFirst.add(r);
            else next.add(r);
            st.added++;
        }
        next.addAll(0, vanillaFirst);
        recipes.clear();
        recipes.addAll(next);
        rebuildRecipeMaps();
        status = "物品 " + items.size() + "、配方 " + recipes.size() + "、知識片段 " + chunks.size();
        return st;
    }

    public void indexJar(Path jar) { indexResources(KbResources.jar(jar)); }

    Map<String, Map<String, String>> languages() { return languages; }

    private void indexResources(KbResources resources) {
        KbExtractor.indexResources(this, consumer -> resources.forEach((path, opener) -> {
            String lower = path.toLowerCase(Locale.ROOT);
            var locale = KbLookup.LANGUAGES.stream().filter(code -> lower.endsWith("/lang/" + code + ".json")).findFirst();
            consumer.accept(path, locale.isEmpty() ? opener : () -> {
                byte[] bytes;
                try (var in = opener.open()) { bytes = in.readAllBytes(); }
                if (JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)) instanceof JsonObject json) {
                    for (var entry : json.entrySet()) {
                        var value = entry.getValue();
                        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && !value.getAsString().isBlank()) {
                            languages.computeIfAbsent(entry.getKey(), key -> new LinkedHashMap<>())
                                    .putIfAbsent(locale.get(), value.getAsString());
                        }
                    }
                }
                return new ByteArrayInputStream(bytes);
            });
        }));
    }

    public void indexFaqDir(Path dir) { KbExtractor.indexFaqDir(this, dir); }

    public String displayName(String id) {
        if (id == null) return "";
        boolean tag = id.startsWith("#");
        ItemInfo info = items.get(tag ? id.substring(1) : id);
        if (info != null) return (tag ? "標籤 " : "") + info.display();
        return id;
    }

    public String formatRecipe(RecipeInfo recipe) {
        String result = displayName(recipe.result);
        if (recipe.count > 1) result += " x" + recipe.count;
        LinkedHashSet<String> ings = new LinkedHashSet<>();
        for (String ing : recipe.ingredients) ings.add(displayName(ing));
        return result + " ← [" + recipe.type + "] " + String.join("、", ings) + "  (" + recipe.source + ")";
    }

    public List<RecipeInfo> recipesFor(String itemId) {
        List<RecipeInfo> out = new ArrayList<>();
        if (itemId == null) return out;
        List<RecipeInfo> found = recipesByResult.get(itemId);
        if (found != null) out.addAll(found);
        return out;
    }

    /** Improved retrieval: name/id/BM25 scoring, dedupe, token cap. */
    public RetrieveResult retrieve(String question, List<String> extraIds, int topK, int tokenCap) {
        return retrieve(question, extraIds, topK, tokenCap, java.util.Set.of());
    }

    public RetrieveResult retrieve(String question, List<String> extraIds, int topK, int tokenCap,
                                   java.util.Collection<String> alreadySent) {
        if (topK < 1) topK = DEFAULT_TOP_K;
        if (tokenCap < 400) tokenCap = 400;
        RetrieveResult out = new RetrieveResult();
        Set<String> terms = queryTerms(question, extraIds);
        String asked = question == null ? "" : question.toLowerCase(Locale.ROOT);
        List<Hit> hits = new ArrayList<>();

        // Item name / id matches (strongest signal).
        List<ItemInfo> matchedItems = new ArrayList<>();
        for (ItemInfo info : items.values()) {
            int score = scoreItem(info, asked, terms);
            if (score <= 0) continue;
            matchedItems.add(info);
            String body = "物品：" + info.display();
            hits.add(new Hit(score, "item", info.id, body));
        }

        Set<String> interest = new LinkedHashSet<>();
        for (ItemInfo info : matchedItems) interest.add(info.id);
        if (extraIds != null) {
            for (String id : extraIds) if (id != null && !id.isBlank()) interest.add(id);
        }

        // Recipes for matched items (result or ingredient), capped per item.
        Set<String> recipeSeen = new HashSet<>();
        for (String id : interest) {
            List<RecipeInfo> asResult = recipesByResult.getOrDefault(id, List.of());
            List<RecipeInfo> asIng = recipesByIngredient.getOrDefault(id, List.of());
            int n = 0;
            for (RecipeInfo r : asResult) {
                String key = r.source + "|" + r.result + "|" + r.type;
                if (!recipeSeen.add(key)) continue;
                hits.add(new Hit(80, "recipe", r.result, "配方：" + trim(formatRecipe(r), RECIPE_CHAR_CAP)));
                if (++n >= 4) break;
            }
            int m = 0;
            for (RecipeInfo r : asIng) {
                String key = r.source + "|" + r.result + "|" + r.type;
                if (!recipeSeen.add(key)) continue;
                hits.add(new Hit(45, "recipe", r.result, "配方（材料之一）：" + trim(formatRecipe(r), RECIPE_CHAR_CAP)));
                if (++m >= 2) break;
            }
        }

        // Text chunks: FAQ / ponder / tooltip / advancement, BM25-ish + name boost.
        for (Chunk c : chunks) {
            Hit hit = docHit(c, terms);
            if (hit != null) hits.add(hit);
        }

        hits.sort(HIT_ORDER);

        StringBuilder sb = new StringBuilder();
        Set<String> seen = new LinkedHashSet<>();
        int n = 0;
        int tokens = 0;
        java.util.Set<String> already = alreadySent == null ? java.util.Set.of() : new java.util.HashSet<>(alreadySent);
        for (Hit h : hits) {
            if (h.score < minScore(h.kind)) continue;
            String key = h.id();
            if (already.contains(key)) {
                out.skipped.add(h);
                continue;
            }
            if (!seen.add(key) && !seen.add(h.text)) continue;
            int add = Tokens.estimate(h.text);
            if (n >= topK && tokens + add > tokenCap) break;
            if (tokens + add > tokenCap && n >= 2) break;
            if (tokens + add > tokenCap && n == 0) {
                // always include at least a trimmed first hit
                String cut = trim(h.text, 280);
                sb.append("---\n").append(cut).append("\n");
                out.selected.add(h);
                tokens += Tokens.estimate(cut);
                n++;
                break;
            }
            sb.append("---\n").append(h.text).append("\n");
            out.selected.add(h);
            tokens += add;
            n++;
            if (n >= topK && tokens >= Math.min(tokenCap, 1200)) break;
            if (tokens >= tokenCap) break;
        }
        if (n == 0 && out.skipped.isEmpty()) sb.append("（沒有對到知識庫片段）\n");
        out.text = sb.toString();
        out.hits = n;
        out.bytes = out.text.getBytes(StandardCharsets.UTF_8).length;
        out.tokens = Tokens.estimate(out.text);
        return out;
    }

    private static final Comparator<Hit> HIT_ORDER = Comparator.comparingInt((Hit h) -> h.score).reversed()
            .thenComparingInt(h -> kindRank(h.kind));

    private Set<String> queryTerms(String question, List<String> extraIds) {
        Set<String> terms = dropStop(expandTerms(tokenize(question)));
        if (extraIds != null) {
            for (String id : extraIds) {
                if (id == null || id.isBlank()) continue;
                terms.add(id.toLowerCase(Locale.ROOT));
                ItemInfo info = items.get(id);
                if (info != null) {
                    if (!info.zh.isBlank()) terms.add(info.zh.toLowerCase(Locale.ROOT));
                    if (!info.en.isBlank()) terms.add(info.en.toLowerCase(Locale.ROOT));
                }
            }
        }
        return terms;
    }

    List<Hit> searchDocs(String question, List<String> extraIds, int limit) {
        Set<String> terms = queryTerms(question, extraIds);
        String phrase = " " + String.join(" ", tokenize(question)) + " ";
        List<Hit> matches = new ArrayList<>();
        Set<String> exact = new HashSet<>();
        for (Chunk c : chunks) {
            if (!c.ponderScene.isEmpty()) {
                String scene = c.ponderScene.substring(c.ponderScene.indexOf(':') + 1);
                if (terms.contains(c.ponderScene) || terms.contains(scene)
                        || phrase.contains(" " + scene.replace('_', ' ') + " ")) {
                    exact.add(c.source);
                }
            }
            Hit hit = docHit(c, terms);
            if (hit != null) matches.add(hit);
        }
        return matches.stream()
                .sorted(Comparator.comparing((Hit h) -> !exact.contains(h.key)).thenComparing(HIT_ORDER))
                .limit(limit).toList();
    }

    private Hit docHit(Chunk c, Set<String> terms) {
        int score = scoreChunk(c, terms);
        String kind = c.kind == null ? "text" : c.kind;
        if (score < minScore(kind)) return null;
        String text = "來源：" + c.source + "\n" + c.title + "\n" + trim(c.body, CHUNK_CHAR_CAP);
        return new Hit(score, kind, c.source, text);
    }

    public String retrieveText(String question, List<String> extraIds, int topK, int tokenCap) {
        return retrieve(question, extraIds, topK, tokenCap).text;
    }

    /**
     * Same as {@link #retrieve}, but drops entries whose {@link Hit#id()} is already
     * in {@code alreadySent} so a resumed CLI session is not re-fed the same KB.
     */
    public RetrieveResult retrieveDelta(String question, List<String> extraIds, int topK, int tokenCap,
                                        java.util.Collection<String> alreadySent) {
        return retrieve(question, extraIds, topK, tokenCap, alreadySent);
    }

    private int scoreItem(ItemInfo info, String asked, Set<String> terms) {
        int score = 0;
        String zh = info.zh == null ? "" : info.zh.toLowerCase(Locale.ROOT);
        String en = info.en == null ? "" : info.en.toLowerCase(Locale.ROOT);
        String id = info.id == null ? "" : info.id.toLowerCase(Locale.ROOT);
        String path = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        if (!zh.isBlank() && asked.contains(zh)) score += 120 + Math.min(40, zh.length() * 4);
        if (!en.isBlank() && en.length() >= 4 && asked.contains(en)) score += 100;
        if (!id.isBlank() && asked.contains(id)) score += 110;
        if (path.length() >= 4 && asked.contains(path.replace('_', ' '))) score += 70;
        if (path.length() >= 4 && asked.contains(path)) score += 80;
        for (String term : terms) {
            if (term.length() < 2) continue;
            if (!zh.isBlank() && zh.equals(term)) score += 90;
            else if (!zh.isBlank() && zh.contains(term) && term.length() >= 2) {
                score += (term.length() >= 3 ? 28 : 10);
            }
            if (!en.isBlank() && en.equals(term)) score += 80;
            else if (!en.isBlank() && term.length() >= 3 && en.contains(term)) score += 16;
            if (id.equals(term) || path.equals(term)) score += 80;
            else if (term.length() >= 4 && (id.contains(term) || path.contains(term))) score += 14;
        }
        return score;
    }

    private int scoreChunk(Chunk c, Set<String> terms) {
        String title = ((c.title == null ? "" : c.title) + "\n" + c.ponderScene).toLowerCase(Locale.ROOT);
        String body = ((c.body == null ? "" : c.body) + "\n" + c.searchText).toLowerCase(Locale.ROOT);
        int N = Math.max(1, chunks.size());
        int score = 0;
        // BM25-ish: tf * idf, title boosted.
        for (String term : terms) {
            if (term.length() < 2) continue;
            int tfTitle = countOcc(title, term);
            int tfBody = countOcc(body, term);
            if (tfTitle == 0 && tfBody == 0) continue;
            int df = termDf.getOrDefault(term, 1);
            double idf = Math.log((N - df + 0.5) / (df + 0.5) + 1.0);
            // Down-weight terms that hit almost every chunk (lang dump / stop-like).
            if (df > N * 0.18) idf *= 0.15;
            double tf = tfTitle * 3.2 + Math.min(8, tfBody);
            score += (int) Math.round(tf * idf * 18);
        }
        if ("faq".equals(c.kind)) score += 25;
        if ("ponder".equals(c.kind)) score += 10;
        if ("book".equals(c.kind) && c.source.contains("/guidebook/")) score -= 8;
        // Require at least one real term hit; don't keep near-zero scores.
        if (score < 8) return 0;
        return score;
    }

    private static int countOcc(String hay, String needle) {
        if (hay == null || needle == null || needle.isEmpty()) return 0;
        int n = 0, from = 0;
        while (from < hay.length()) {
            int i = hay.indexOf(needle, from);
            if (i < 0) break;
            n++;
            from = i + Math.max(1, needle.length());
            if (n >= 12) break;
        }
        return n;
    }

    private static int kindRank(String kind) {
        return switch (kind == null ? "" : kind) {
            case "faq" -> 0;
            case "recipe" -> 1;
            case "item" -> 2;
            case "ponder" -> 3;
            case "tooltip", "tip" -> 4;
            case "advancement" -> 5;
            default -> 6;
        };
    }

    private static int minScore(String kind) {
        return switch (kind == null ? "" : kind) {
            case "item" -> 24;
            case "recipe" -> 20;
            case "faq" -> 8;
            default -> 12;
        };
    }

    private static final Set<String> STOP;
    static {
        STOP = new HashSet<>();
        for (String s : new String[] {
                "怎麼", "怎么", "什麼", "什么", "如何", "請問", "请", "請", "一下", "這個", "那个", "那個",
                "可以", "還是", "还是", "嗎", "呢", "啊", "的", "了", "嗎", "吧", "呀", "喔", "哦",
                "做", "做的", "告訴我", "告诉我", "幫我", "帮我", "我想", "我要", "有沒有", "有没有",
                "是不是", "為什麼", "为什么", "為啥", "为啥", "以及", "然後", "然后", "或者",
                "一下", "看看", "謝謝", "谢谢", "請問一下", "怎么办", "怎麼辦",
                "how", "what", "the", "and", "for", "please", "does", "this", "that", "with",
                "from", "have", "just", "want", "need", "help", "tell", "about"
        }) STOP.add(s.toLowerCase(Locale.ROOT));
    }

    static Set<String> dropStop(Set<String> terms) {
        Set<String> out = new LinkedHashSet<>();
        for (String t : terms) {
            if (t == null || t.length() < 2) continue;
            if (STOP.contains(t.toLowerCase(Locale.ROOT))) continue;
            out.add(t);
        }
        return out.isEmpty() ? terms : out;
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
            // Prefer 3-grams when the run is long; still keep 2-grams for short names.
            if (cjk.size() >= 3) {
                for (int i = 0; i + 2 < cjk.size(); i++) {
                    terms.add(new String(new int[]{cjk.get(i), cjk.get(i + 1), cjk.get(i + 2)}, 0, 3)
                            .toLowerCase(Locale.ROOT));
                }
            }
            for (int i = 0; i + 1 < cjk.size(); i++) {
                terms.add(new String(new int[]{cjk.get(i), cjk.get(i + 1)}, 0, 2).toLowerCase(Locale.ROOT));
            }
            cjk.clear();
        };
        for (int i = 0; i < question.length(); ) {
            int cp = question.codePointAt(i);
            i += Character.charCount(cp);
            if (minechatlm.text.ZhConv.isCjkIdeograph(cp)) {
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

    private Set<String> expandTerms(List<String> terms) {
        Set<String> out = new LinkedHashSet<>();
        for (String t : terms) {
            out.add(t.toLowerCase(Locale.ROOT));
            Set<String> syn = synonyms.get(t.toLowerCase(Locale.ROOT));
            if (syn != null) out.addAll(syn);
        }
        return out;
    }

    void addChunk(Chunk c) {
        if (c.body == null || c.body.isBlank()) return;
        chunks.add(c);
    }

    private void addStaticSynonyms() {
        addSyn("花飄飄", "Flutter", "flutter", "alexsmobs");
        addSyn("茶壺", "teapot", "茶葉", "tea leaves");
        addSyn("炒鍋", "wok", "鍋鏟", "spatula", "kitchen shovel");
        addSyn("飛龍石", "Wyvern Stone", "dragon_stone", "不穩固石", "Unstable Stone", "carnotite", "volatile dust");
        addSyn("光照", "光照等級", "light level", "MiniHUD", "BoccHUD", "overlayLightLevel");
        addSyn("安山合金", "Andesite Alloy", "andesite_alloy");
        addSyn("機械動力", "機械壓機", "mechanical press", "mechanical_press", "create");
        addSyn("機械壓床", "機械衝壓機", "动力冲压机", "mechanical press", "mechanical_press", "create:mechanical_press");
        addSyn("齒輪箱", "齿轮箱", "十字齒輪箱", "gearbox", "create:gearbox");
        addSyn("烹飪鍋", "cooking pot", "cooking_pot", "farmersdelight");
        addSyn("砧板", "cutting board", "cutting_board");
        addSyn("糍粑", "糍粑盤", "sticky rice cake", "sticky_rice");
        addSyn("小火爐", "烈焰人燃燒室", "烈焰人熔爐", "blaze burner", "blaze_burner");
        addSyn("燧石刀", "flint knife", "flint_knife");
        addSyn("爐灶", "農夫樂事的爐子", "farmersdelight:stove", "stove");
        addSyn("廚鍋", "cooking pot", "cooking_pot", "烹飪鍋");
        addSyn("刀具台", "cutting board", "cutting_board", "砧板");
        addSyn("風力發電機", "風車", "windmill", "windmill_bearing", "windmill bearing");
        addSyn("配方", "合成", "製作", "craft", "recipe", "怎麼合成", "怎么合成");
    }

    private void addSyn(String... words) {
        List<String> list = new ArrayList<>();
        for (String w : words) {
            if (w != null && !w.isBlank()) list.add(w.toLowerCase(Locale.ROOT));
        }
        for (String w : list) {
            synonyms.computeIfAbsent(w, k -> new LinkedHashSet<>()).addAll(list);
        }
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        String t = s.strip();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }
}
