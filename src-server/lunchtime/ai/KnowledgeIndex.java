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
 * Pack knowledge index and retrieval. Built from lang names, recipes, ponder/tooltip
 * /advancement text and curated FAQ. Retrieval is top-k with name/id/BM25-ish scoring,
 * dedupe, and a hard token cap so prompts stay small.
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
    private final Map<String, Set<String>> synonyms = new LinkedHashMap<>();
    private final Map<String, List<RecipeInfo>> recipesByResult = new HashMap<>();
    private final Map<String, List<RecipeInfo>> recipesByIngredient = new HashMap<>();
    final KbFacts facts = new KbFacts();
    private final Map<String, List<ItemInfo>> collisionsZh = new HashMap<>();
    private final Map<String, List<ItemInfo>> collisionsEn = new HashMap<>();
    private int[] chunkDf;
    private boolean statsReady = false;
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
        // only keep cross-mod
        out.removeIf(o -> o.modId.equals(info.modId) && !o.id.equals(info.id) && false);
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

    public void setStatus(String s) { this.status = s; }

    public static KnowledgeIndex load(Path modsDir, Path faqDir) {
        return load(modsDir, faqDir, null);
    }

    /** Note returned by the pre-finish hook of {@link #load(Path, Path, java.util.function.Function)}. */
    public String augmentNote = "";

    /** @param beforeFinish runs after jar/FAQ scan and before maps/facts are finalised. */
    public static KnowledgeIndex load(Path modsDir, Path faqDir,
                                      java.util.function.Function<KnowledgeIndex, String> beforeFinish) {
        KnowledgeIndex idx = new KnowledgeIndex();
        idx.addStaticSynonyms();
        if (modsDir != null && Files.isDirectory(modsDir)) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(modsDir, "*.jar")) {
                for (Path jar : stream) idx.indexJar(jar);
            } catch (Exception ignored) {}
        }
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
        for (ItemInfo info : items.values()) {
            if (!info.zh.isBlank()) addSyn(info.zh, info.id, info.en);
            if (!info.en.isBlank()) addSyn(info.en, info.id, info.zh);
            addSyn(info.id, info.zh, info.en);
        }
        rebuildRecipeMaps();
        chunkDf = new int[chunks.size()];
        Map<String, Integer> df = new HashMap<>();
        for (int i = 0; i < chunks.size(); i++) {
            Chunk c = chunks.get(i);
            Set<String> terms = new HashSet<>(tokenize(c.title + "\n" + c.body));
            for (String t : terms) df.merge(t, 1, Integer::sum);
        }
        // per-term df is stored via a map we keep
        this.termDf = df;
        this.statsReady = true;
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

    public void indexJar(Path jar) {
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(jar.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                java.util.zip.ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                try (InputStream in = zip.getInputStream(entry)) {
                    if (isLang(lower)) indexLang(name, in);
                    else if (isRecipe(lower)) indexRecipe(name, in);
                    else if (isAdvancement(lower)) indexAdvancement(name, in);
                    else if (isPatchouliOrBook(lower)) indexBookPage(name, in);
                    else facts.indexEntry(name, in);
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    public void indexFaqDir(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.md")) {
            for (Path p : stream) {
                String text = Files.readString(p, StandardCharsets.UTF_8);
                Chunk c = new Chunk();
                c.source = "faq/" + p.getFileName();
                c.kind = "faq";
                String title = p.getFileName().toString();
                for (String line : text.split("\n")) {
                    if (line.startsWith("# ")) { title = line.substring(2).trim(); break; }
                }
                c.title = title;
                c.body = text;
                addChunk(c);
            }
        } catch (Exception ignored) {}
    }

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
        Set<String> rawTerms = expandTerms(tokenize(question));
        Set<String> terms = dropStop(rawTerms);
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
        int N = Math.max(1, chunks.size());
        for (Chunk c : chunks) {
            int score = scoreChunk(c, terms, asked, N);
            if (score <= 0) continue;
            String kind = c.kind == null ? "text" : c.kind;
            String text = "來源：" + c.source + "\n" + c.title + "\n" + trim(c.body, CHUNK_CHAR_CAP);
            hits.add(new Hit(score, kind, c.source, text));
        }

        hits.sort((a, b) -> {
            int cmp = Integer.compare(b.score, a.score);
            if (cmp != 0) return cmp;
            // Prefer faq, then recipe, then item, then ponder/tooltip.
            return Integer.compare(kindRank(a.kind), kindRank(b.kind));
        });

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

    /**
     * The 2.5.6 scoring: substring + CJK bigrams, 900-char chunks, no token cap.
     * Kept so we can report hit rate and section size before/after.
     */
    public RetrieveResult retrieveLegacy(String question, List<String> extraIds, int topK) {
        if (topK < 1) topK = DEFAULT_TOP_K;
        RetrieveResult out = new RetrieveResult();
        Set<String> terms = expandTerms(tokenize(question));
        if (extraIds != null) {
            for (String id : extraIds) {
                terms.add(id == null ? "" : id.toLowerCase(Locale.ROOT));
                ItemInfo info = items.get(id);
                if (info != null) {
                    if (!info.zh.isBlank()) terms.add(info.zh.toLowerCase(Locale.ROOT));
                    if (!info.en.isBlank()) terms.add(info.en.toLowerCase(Locale.ROOT));
                }
            }
        }
        List<Hit> hits = new ArrayList<>();
        for (Chunk c : chunks) {
            int score = scoreTextLegacy(c.title + "\n" + c.body, terms);
            if (score > 0) {
                hits.add(new Hit(score, "chunk", c.source,
                        "來源：" + c.source + "\n" + c.title + "\n" + trim(c.body, 900)));
            }
        }
        Set<String> interest = new LinkedHashSet<>();
        String asked = String.join("", terms);
        for (ItemInfo info : items.values()) {
            int score = 0;
            if (!info.zh.isBlank() && asked.contains(info.zh.toLowerCase(Locale.ROOT))) score += 30;
            for (String term : terms) {
                if (term.length() >= 2 && !info.zh.isBlank() && info.zh.contains(term)) score += 8;
                if (term.length() >= 3 && (info.en.toLowerCase(Locale.ROOT).contains(term)
                        || info.id.toLowerCase(Locale.ROOT).contains(term))) score += 4;
            }
            if (score > 0) interest.add(info.id);
        }
        if (extraIds != null) interest.addAll(extraIds);
        int rec = 0;
        for (RecipeInfo r : recipes) {
            if (!interest.contains(r.result) && r.ingredients.stream().noneMatch(interest::contains)) continue;
            hits.add(new Hit(20, "recipe", r.result, "來源：" + r.source + "\n配方：" + formatRecipe(r)));
            if (++rec >= 12) break;
        }
        hits.sort((a, b) -> Integer.compare(b.score, a.score));
        StringBuilder sb = new StringBuilder();
        int n = 0;
        Set<String> seen = new LinkedHashSet<>();
        for (Hit h : hits) {
            if (!seen.add(h.text)) continue;
            sb.append("---\n").append(h.text).append("\n");
            out.selected.add(h);
            if (++n >= topK) break;
        }
        if (n == 0) sb.append("（沒有對到知識庫片段）\n");
        out.text = sb.toString();
        out.hits = n;
        out.bytes = out.text.getBytes(StandardCharsets.UTF_8).length;
        out.tokens = Tokens.estimate(out.text);
        return out;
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

    private int scoreChunk(Chunk c, Set<String> terms, String asked, int N) {
        String title = c.title == null ? "" : c.title;
        String body = c.body == null ? "" : c.body;
        String lower = (title + "\n" + body).toLowerCase(Locale.ROOT);
        int score = 0;
        // BM25-ish: tf * idf, title boosted.
        for (String term : terms) {
            if (term.length() < 2) continue;
            int tfTitle = countOcc(title.toLowerCase(Locale.ROOT), term);
            int tfBody = countOcc(body.toLowerCase(Locale.ROOT), term);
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
        if ("book".equals(c.kind)) score -= 8; // raw book json is noisy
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

    private static int scoreTextLegacy(String text, Set<String> terms) {
        String lower = text.toLowerCase(Locale.ROOT);
        int score = 0;
        for (String term : terms) {
            if (term.length() < 2) continue;
            if (lower.contains(term)) score += Math.min(12, term.length());
        }
        return score;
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

    private Set<String> expandTerms(List<String> terms) {
        Set<String> out = new LinkedHashSet<>();
        for (String t : terms) {
            out.add(t.toLowerCase(Locale.ROOT));
            Set<String> syn = synonyms.get(t.toLowerCase(Locale.ROOT));
            if (syn != null) out.addAll(syn);
        }
        return out;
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

    private void indexLang(String path, InputStream in) {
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
                ItemInfo info = items.computeIfAbsent(id, ItemInfo::new);
                if (zh) {
                    if (info.zh.isBlank() || tw) info.zh = stripSection(value);
                } else if (info.en.isBlank()) {
                    info.en = stripSection(value);
                }
                facts.markBlockLang(key);
            }
            facts.noteLang(key, stripSection(value), zh, tw);
            if (isNarrativeKey(key) && value.length() >= 8) {
                Chunk c = new Chunk();
                c.source = path + "#" + key;
                c.title = key;
                c.body = stripSection(value);
                c.kind = kindOfLangKey(key);
                addChunk(c);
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

    private void indexRecipe(String path, InputStream in) {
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
        recipes.add(recipe);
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

    private void indexAdvancement(String path, InputStream in) {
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
        c.kind = "advancement";
        c.title = title.isBlank() ? path : title;
        c.body = (title.isBlank() ? "" : title + "：") + desc;
        addChunk(c);
    }

    private void indexBookPage(String path, InputStream in) {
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
        Chunk c = new Chunk();
        c.source = path;
        c.kind = "book";
        c.title = path;
        c.body = stripped.length() > 800 ? stripped.substring(0, 800) : stripped;
        addChunk(c);
    }

    private void addChunk(Chunk c) {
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

    private static String trim(String s, int max) {
        if (s == null) return "";
        String t = s.strip();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }
}
