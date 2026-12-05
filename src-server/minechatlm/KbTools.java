package minechatlm;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;

/**
 * Structured knowledge tools. The model (via MCP) or a local fallback calls these
 * instead of receiving a pre-dumped KB text blob in the prompt.
 */
public final class KbTools {
    public static final int DEFAULT_LIMIT = 8;
    public static final int DOC_LIMIT = 6;
    public static final int RESULT_TOKEN_CAP = 1200;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private KbTools() {}

    public static JsonObject dispatch(String name, JsonObject args) {
        return dispatch(name, args, "");
    }

    /** @param askHeader X-Mine-Chat-LM-Ask from mine-chat-lm-kb-mcp (the CLI's MINE_CHAT_LM_ASK_ID), may be blank. */
    public static JsonObject dispatch(String name, JsonObject args, String askHeader) {
        if (args == null) args = new JsonObject();
        String raw = name == null ? "" : name.trim();
        int sep = raw.lastIndexOf("__");
        String n = sep >= 0 ? raw.substring(sep + 2) : raw;
        return switch (n) {
            case "search_items" -> searchItems(str(args, "query"), ids(args, "extra_ids"), num(args, "limit", DEFAULT_LIMIT));
            case "find_mod_class" -> {
                String id = str(args, "id");
                yield id.isBlank() ? err("missing item or block id") : ModCode.find(id, "", "");
            }
            case "read_class_source" -> ModCode.read(str(args, "class"), str(args, "method"));
            case "list_mods" -> listMods(str(args, "query"));
            case "list_files" -> resourceFiles(str(args, "glob"), str(args, "contains"), 0, false);
            case "read_file" -> resourceFiles(str(args, "path"), "", num(args, "offset", 0), true);
            case "save_web_note" -> saveWebNote(args);
            case "resolve_tag" -> resolveTag(str(args, "registry"), str(args, "tag"));
            case "loot_chances", "enchant_check" -> {
                var server = ServerEvents.server();
                if (server == null) yield err(n + " requires a running Minecraft server");
                var registry = server.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT);
                try {
                    JsonObject out = ok();
                    if (n.equals("loot_chances")) {
                        LootChances.estimate(out, server, registry, str(args, "table"), str(args, "tool"),
                                args.get("enchantments"), Math.clamp(num(args, "samples", 10_000), 1, 50_000));
                    } else {
                        out.add("enchantments", EnchantCheck.check(registry, str(args, "item"), str(args, "enchantment")));
                    }
                    yield out;
                } catch (IllegalArgumentException e) {
                    yield err(e.getMessage());
                }
            }
            case "list_recipes" -> listRecipes(str(args, "type"), num(args, "offset", 0));
            case "lookup_lang" -> lookupLang(str(args, "query"));
            case "find_references" -> findReferences(str(args, "query"));
            case "get_item" -> getItem(str(args, "id"));
            case "search_docs" -> searchDocs(str(args, "query"), ids(args, "extra_ids"), num(args, "limit", DOC_LIMIT));
            case "get_doc" -> getDoc(str(args, "source"), num(args, "offset", 0));
            case "locate_structure", "locate_biome", "world_info", "slime_chunks", "world_spawn", "locate_feature", "locate_carver" -> minechatlm.locate.StructureService.call(n, args, askHeader);
            default -> err("unknown tool: " + name);
        };
    }

    public static java.util.Map<String, java.util.Map<String, String>> languages() {
        var idx = KnowledgeBase.index();
        return idx == null ? java.util.Map.of() : idx.languages();
    }

    private static JsonObject listRecipes(String type, int offset) {
        var index = KnowledgeBase.index();
        JsonObject out = ok();
        if (type.isBlank()) {
            var types = new java.util.TreeMap<String, Integer>();
            for (var recipe : index.recipes()) types.merge(recipe.type, 1, Integer::sum);
            var counts = new JsonObject();
            types.forEach(counts::addProperty);
            out.add("types", counts);
        } else {
            var recipes = index.recipes().stream().filter(recipe -> recipe.type.equals(type))
                    .map(index::formatRecipe).toList();
            var page = KbFileTools.page(String.join("\n", recipes), offset, RESULT_TOKEN_CAP);
            out.addProperty("type", type);
            out.addProperty("count", recipes.size());
            out.addProperty("text", page.text());
            if (page.next() >= 0) out.addProperty("next_offset", page.next());
        }
        return out;
    }

    private static JsonObject resolveTag(String registry, String tag) {
        var server = ServerEvents.server();
        if (server == null) return err("resolve_tag requires a running Minecraft server");
        String registryId = KbLookup.registryId(registry);
        if (registryId == null) return err("invalid registry id: " + registry);
        String normalizedTag = KbLookup.registryId(tag);
        var tagId = ResourceLocation.tryParse(normalizedTag == null ? KbLookup.stripTagMarker(tag) : normalizedTag);
        if (tagId == null || tagId.getPath().isEmpty()) return err("invalid tag id: " + tag);
        var registryKey = ResourceKey.createRegistryKey(ResourceLocation.parse(registryId));
        var live = server.registryAccess().registry(registryKey);
        if (live.isEmpty()) return err("unknown registry: " + registryId);
        var values = live.get().getTag(TagKey.create(registryKey, tagId));
        if (values.isEmpty()) return err("unknown tag: " + tagId + " in " + registryId);
        return KbLookup.tagResult(registryId, tagId.toString(), () -> values.get().stream()
                .map(holder -> holder.unwrapKey().orElseThrow().location().toString()).iterator());
    }

    private static JsonObject lookupLang(String query) {
        if (query.isBlank()) return err("query is required");
        return KbLookup.language(KnowledgeBase.index().languages(), query.strip());
    }

    private static JsonObject findReferences(String query) {
        if (query.isBlank()) return err("query is required");
        return KbLookup.references(() -> {
            var jars = new LinkedHashMap<Path, String>();
            for (var mod : ModList.get().getMods()) {
                String id = mod.getModId();
                if (id.equals("minecraft") || id.equals("neoforge")) continue;
                Path path = mod.getOwningFile().getFile().getFilePath().toAbsolutePath().normalize();
                jars.merge(path, id, (a, b) -> a + "," + b);
            }
            return jars;
        }, query);
    }

    private static JsonObject listMods(String query) {
        String match = query.toLowerCase(Locale.ROOT);
        JsonArray mods = new JsonArray();
        for (var mod : ModList.get().getMods()) {
            String id = mod.getModId();
            String displayName = mod.getDisplayName();
            if (!id.toLowerCase(Locale.ROOT).contains(match)
                    && !displayName.toLowerCase(Locale.ROOT).contains(match)) continue;
            JsonObject row = new JsonObject();
            row.addProperty("modid", id);
            row.addProperty("name", displayName);
            row.addProperty("version", ModVersion.of(mod));
            row.addProperty("jar", mod.getOwningFile().getFile().getFileName());
            mods.add(row);
        }
        JsonObject out = ok();
        out.add("mods", mods);
        return out;
    }

    private static List<KbFileTools.Source> fileSources() throws IOException {
        var builtins = KnowledgeBase.builtinSources();
        var sources = new LinkedHashMap<Path, String>();
        Path minecraft = builtins.minecraft(), neoForge = builtins.neoForge();
        if (minecraft != null) sources.put(minecraft, minecraft.equals(neoForge) ? null : "minecraft");
        if (neoForge != null && !neoForge.equals(minecraft)) sources.put(neoForge, "neoforge");
        var ids = new LinkedHashMap<Path, String>();
        for (var mod : ModList.get().getMods()) {
            Path jar = mod.getOwningFile().getFile().getFilePath();
            ids.merge(jar.toAbsolutePath().normalize(), mod.getModId(), (a, b) -> a + "," + b);
        }
        Path mods = FMLPaths.MODSDIR.get();
        if (Files.isDirectory(mods)) {
            try (var jars = Files.list(mods)) {
                jars.filter(jar -> jar.toString().endsWith(".jar") && Files.isRegularFile(jar)).sorted()
                        .map(jar -> jar.toAbsolutePath().normalize()).forEach(jar -> sources.putIfAbsent(jar, ids.get(jar)));
            }
        }
        var list = new java.util.ArrayList<KbFileTools.Source>();
        sources.forEach((path, modid) -> list.add(new KbFileTools.Source(path, modid)));
        Path notes = AiConfig.root() == null ? null : AiConfig.root().resolve("notes");
        if (notes != null && Files.isDirectory(notes)) list.add(new KbFileTools.Source(notes, "notes", "notes/"));
        return list;
    }

    private static JsonObject resourceFiles(String path, String contains, int offset, boolean read) {
        if (path.isBlank()) return err(read ? "path is required" : "glob is required");
        try {
            var sources = fileSources();
            if (!read) return KbFileTools.listFiles(sources, path, contains);
            var server = ServerEvents.server();
            String[] parts = path.split("/", 3);
            var id = parts.length == 3 && parts[0].equals("data") ? ResourceLocation.tryBuild(parts[1], parts[2]) : null;
            if (server == null || id == null) return KbFileTools.readFile(sources, path, offset, RESULT_TOKEN_CAP, null);
            var stack = server.getResourceManager().getResourceStack(id);
            var effective = stack.isEmpty() ? null : stack.getLast();
            var out = KbFileTools.readFile(sources, path, offset, RESULT_TOKEN_CAP,
                    effective == null ? null : effective::open);
            JsonArray packs = new JsonArray();
            for (var resource : stack) packs.add(resource.sourcePackId());
            out.add("resource_stack", packs);
            if (effective != null && out.get("ok").getAsBoolean()) out.addProperty("effective_pack", effective.sourcePackId());
            return out;
        } catch (IOException | UncheckedIOException e) {
            return err(e.toString());
        }
    }

    private static JsonObject saveWebNote(JsonObject args) {
        String modid = str(args, "modid").strip(), ver = str(args, "mod_version").strip();
        if (ver.isEmpty() && !modid.isEmpty()) {
            var list = ModList.get();
            if (list != null) for (var mod : list.getMods()) {
                if (mod.getModId().equalsIgnoreCase(modid)) { ver = ModVersion.of(mod); break; }
            }
        }
        return WebNotes.save(AiConfig.root(), modid, str(args, "topic"), str(args, "url"), ver, ids(args, "points"));
    }

    public static JsonObject searchItems(String query, List<String> extraIds, int limit) {
        KnowledgeIndex idx = KnowledgeBase.index();
        JsonObject out = ok();
        JsonArray items = new JsonArray();
        if (idx == null) { out.add("items", items); return out; }
        if (limit < 1) limit = DEFAULT_LIMIT;
        int capLimit = Math.max(limit, 12);
        KnowledgeIndex.RetrieveResult r = idx.retrieve(query, extraIds, Math.max(limit * 3, 12), 2000);
        Set<String> seen = new LinkedHashSet<>();
        // Prefer explicit extra ids first if they exist.
        if (extraIds != null) {
            for (String id : extraIds) {
                KnowledgeIndex.ItemInfo info = idx.item(id);
                if (info == null || !seen.add(info.id)) continue;
                items.add(itemObj(idx, info, 100, true));
            }
        }
        String asked = query == null ? "" : query.toLowerCase(java.util.Locale.ROOT);
        if (!asked.isBlank()) {
            java.util.List<KnowledgeIndex.ItemInfo> hits = new java.util.ArrayList<>();
            for (KnowledgeIndex.ItemInfo info : idx.items().values()) {
                if (itemLexScore(idx, info, asked) > 0) hits.add(info);
            }
            hits.sort((a, b) -> Integer.compare(itemLexScore(idx, b, asked), itemLexScore(idx, a, asked)));
            for (KnowledgeIndex.ItemInfo info : hits) {
                if (items.size() >= capLimit) break;
                if (seen.add(info.id)) items.add(itemObj(idx, info, itemLexScore(idx, info, asked), true));
            }
        }
        if (r != null) {
            for (KnowledgeIndex.Hit h : r.selected) {
                if (items.size() >= capLimit) break;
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
                    items.add(itemObj(idx, info, h.score, true));
                }
            }
        }
        // Always keep the full cross-mod collision set for any exact name we already returned.
        java.util.List<JsonObject> extra = new java.util.ArrayList<>();
        Set<String> have = new LinkedHashSet<>(seen);
        for (var el : items) {
            if (!el.isJsonObject()) continue;
            String id = el.getAsJsonObject().has("id") ? el.getAsJsonObject().get("id").getAsString() : "";
            KnowledgeIndex.ItemInfo info = idx.item(id);
            if (info == null) continue;
            for (KnowledgeIndex.ItemInfo c : idx.collisionsFor(info)) {
                if (have.add(c.id)) extra.add(itemObj(idx, c, itemLexScore(idx, c, asked), true));
            }
        }
        for (JsonObject o : extra) items.add(o);
        out.add("items", items);
        out.addProperty("query", query == null ? "" : query);
        cap(out);
        // cap() may drop the trailing collision cards; put them back.
        reappendCollisions(out, idx, asked);
        flagAmbiguous(out);
        return out;
    }

    public static JsonObject getItem(String id) {
        KnowledgeIndex idx = KnowledgeBase.index();
        if (idx == null || id == null || id.isBlank()) return err("missing item id");
        KnowledgeIndex.ItemInfo info = idx.item(id);
        if (info == null) {
            JsonObject error = err("unknown item: " + id);
            return Tokens.estimate(GSON.toJson(error)) <= RESULT_TOKEN_CAP ? error : err("unknown item: " + trim(id, 160));
        }
        JsonObject out = ok();
        out.add("item", itemObj(idx, info, 0, true));
        out.add("collisions", collisionArr(idx, info));
        out.add("recipes", recipeArr(idx, idx.recipesFor(id), 3));
        out.add("usages", recipeArr(idx, idx.usagesFor(id), 3));
        // obtain is an overview, not a complete list: the research skill digs further when needed.
        JsonArray all = obtainArr(idx, info);
        int routeBudget = 450;
        JsonArray routes = KbObtain.select(all, routeBudget);
        if (Tokens.estimate(GSON.toJson(routes)) > routeBudget) {
            JsonArray representatives = KbObtain.select(all, 0);
            routes = new JsonArray();
            for (var entry : representatives) {
                var row = entry.getAsJsonObject();
                JsonObject compact = new JsonObject();
                for (String key : List.of("kind", "random", "sample"))
                    if (row.has(key)) compact.add(key, row.get(key));
                if (row.has("conditions")) {
                    for (var condition : row.getAsJsonArray("conditions")) {
                        if (!condition.getAsString().equals("推測")) continue;
                        JsonArray notes = new JsonArray();
                        notes.add(condition);
                        compact.add("conditions", notes);
                        break;
                    }
                }
                routes.add(compact);
            }
            for (String key : List.of("source", "table")) {
                for (int i = 0; i < routes.size(); i++) {
                    var row = representatives.get(i).getAsJsonObject();
                    if (!row.has(key)) continue;
                    var compact = routes.get(i).getAsJsonObject();
                    compact.add(key, row.get(key));
                    if (Tokens.estimate(GSON.toJson(routes)) > routeBudget) compact.remove(key);
                }
            }
            out.addProperty("truncated", true);
        }
        out.add("obtain", routes);
        if (routes.asList().stream().anyMatch(route -> route.getAsJsonObject().has("table")))
            out.addProperty("obtain_hint", "精確機率請用 loot_chances(table=...)（僅伺服器模式，每次填一個表 ID）");
        long hidden = all.asList().stream().distinct().count() - routes.size();
        if (hidden > 0)
            out.addProperty("obtain_more", "還有 " + hidden + " 筆取得途徑沒列出；要找全部，用 list_files(glob, contains=\"" + info.id + "\") 搜尋資料檔");
        if (Tokens.estimate(GSON.toJson(out)) <= RESULT_TOKEN_CAP) return out;

        out.addProperty("truncated", true);
        // The structured recipe fields carry the same information as the formatted summary.
        for (String key : List.of("usages", "recipes")) {
            JsonArray rows = out.getAsJsonArray(key);
            for (int i = rows.size() - 1; i >= 0; i--) {
                rows.get(i).getAsJsonObject().remove("formatted");
                if (Tokens.estimate(GSON.toJson(out)) <= RESULT_TOKEN_CAP) return out;
            }
        }
        for (String key : List.of("usages", "recipes", "collisions")) {
            JsonArray rows = out.getAsJsonArray(key);
            while (!rows.isEmpty()) {
                rows.remove(rows.size() - 1);
                if (Tokens.estimate(GSON.toJson(out)) <= RESULT_TOKEN_CAP) return out;
            }
        }
        JsonObject compactItem = new JsonObject();
        compactItem.addProperty("id", info.id);
        out.add("item", compactItem);
        if (Tokens.estimate(GSON.toJson(out)) > RESULT_TOKEN_CAP) {
            compactItem.addProperty("id", trim(info.id, 160));
            if (hidden > 0) out.addProperty("obtain_more", "還有 " + hidden + " 筆取得途徑沒列出");
        }
        return out;
    }

    public static JsonObject searchDocs(String query, List<String> extraIds, int limit) {
        KnowledgeIndex idx = KnowledgeBase.index();
        JsonObject out = ok();
        JsonArray docs = new JsonArray();
        if (idx != null) {
            if (limit < 1) limit = DOC_LIMIT;
            for (KnowledgeIndex.Hit h : idx.searchDocs(query, extraIds, limit)) {
                JsonObject o = new JsonObject();
                o.addProperty("source", h.key);
                o.addProperty("kind", h.kind);
                o.addProperty("score", h.score);
                o.addProperty("text", trim(h.text, 400));
                docs.add(o);
            }
        }
        out.add("docs", docs);
        out.addProperty("query", query == null ? "" : query);
        cap(out);
        return out;
    }

    public static JsonObject getDoc(String source) {
        return getDoc(source, 0);
    }

    public static JsonObject getDoc(String source, int offset) {
        KnowledgeIndex idx = KnowledgeBase.index();
        if (idx == null || source == null || source.isBlank()) return err("missing source");
        KnowledgeIndex.Chunk c = idx.doc(source);
        if (c == null) return err("unknown source: " + source);
        return KnowledgeIndex.docPage(c, offset, RESULT_TOKEN_CAP);
    }

    /**
     * Local tool path for eval and CLI-less fallback: rewrite-aware search plus
     * recipes for the top items. Returns compact JSON (not a prose dump).
     */
    public static JsonObject gather(String query, List<String> extraIds) {
        JsonObject out = ok();
        JsonObject items = searchItems(query, extraIds, 5);
        out.add("search_items", items);
        KnowledgeIndex idx = KnowledgeBase.index();
        JsonArray recipes = new JsonArray();
        JsonArray details = new JsonArray();
        if (idx != null && items.has("items") && items.get("items").isJsonArray()) {
            for (var el : items.getAsJsonArray("items")) {
                if (!el.isJsonObject()) continue;
                String id = str(el.getAsJsonObject(), "id");
                if (id.isBlank()) continue;
                if (recipes.size() < 3) {
                    JsonObject rec = ok();
                    rec.addProperty("id", id);
                    rec.addProperty("name", idx.displayName(id));
                    rec.add("recipes", recipeArr(idx, idx.recipesFor(id), 4));
                    cap(rec);
                    recipes.add(rec);
                }
                if (details.size() < 3 && id.contains(":")) details.add(getItem(id));
                if (recipes.size() >= 3 && details.size() >= 3) break;
            }
        }
        out.add("recipes", recipes);
        out.add("item_details", details);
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
            MineChatLm.LOGGER.info("[mine-chat-lm] wrote KB snapshot {} ({} items, {} recipes, {} docs)",
                    dir, idx.itemCount(), idx.recipeCount(), idx.chunkCount());
        } catch (Exception e) {
            MineChatLm.LOGGER.warn("[mine-chat-lm] KB snapshot failed: {}", e.toString());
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
        return itemLexScore(KnowledgeBase.index(), info, asked);
    }

    private static int itemLexScore(KnowledgeIndex idx, KnowledgeIndex.ItemInfo info, String asked) {
        int s = 0;
        if (info == null || asked == null || asked.isBlank()) return 0;
        String id = info.id == null ? "" : info.id.toLowerCase(java.util.Locale.ROOT);
        String path = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        String zh = info.zh == null ? "" : info.zh.toLowerCase(java.util.Locale.ROOT);
        String en = info.en == null ? "" : info.en.toLowerCase(java.util.Locale.ROOT);
        if (!id.isBlank() && asked.contains(id)) s += 120;
        if (!path.isBlank() && asked.contains(path) && path.length() >= 3) s += 60;
        if (!zh.isBlank() && (asked.contains(zh) || zh.contains(asked))) s += 70;
        if (!en.isBlank() && asked.contains(en.toLowerCase(java.util.Locale.ROOT))) s += 50;
        if (!zh.isBlank() && zh.equals(asked)) s += 40;
        String mid = info.modId == null ? "" : info.modId.toLowerCase(java.util.Locale.ROOT);
        String mzh = info.modNameZh == null ? "" : info.modNameZh.toLowerCase(java.util.Locale.ROOT);
        String malt = info.modNameZhAlt == null ? "" : info.modNameZhAlt.toLowerCase(java.util.Locale.ROOT);
        String men = info.modNameEn == null ? "" : info.modNameEn.toLowerCase(java.util.Locale.ROOT);
        if (!mid.isBlank() && asked.contains(mid)) s += 90;
        // Full or partial mod title in zh_tw, zh_cn, or English (森羅物語 / 森罗物语 / Farmer's Delight)
        for (String title : new String[] { mzh, malt, men }) {
            if (title.isBlank()) continue;
            int bonus = title.equals(men) ? 80 : 90;
            int cut = title.indexOf('：');
            if (cut < 2) cut = title.indexOf(':');
            String shortTitle = cut >= 2 ? title.substring(0, cut) : title;
            if (asked.contains(title) || (shortTitle.length() >= 2 && asked.contains(shortTitle))) s += bonus;
            else if (title.length() >= 4 && asked.contains(title.substring(0, 4))) s += 50;
            else if (shortTitle.length() >= 4 && asked.contains(shortTitle.substring(0, 4))) s += 50;
        }
        return s;
    }

    private static JsonObject itemObj(KnowledgeIndex.ItemInfo info, int score) {
        return itemObj(KnowledgeBase.index(), info, score, true);
    }

    private static JsonObject itemObj(KnowledgeIndex idx, KnowledgeIndex.ItemInfo info, int score, boolean withMeta) {
        JsonObject o = new JsonObject();
        o.addProperty("id", info.id);
        o.addProperty("zh", info.zh);
        o.addProperty("en", info.en);
        o.addProperty("name", info.display());
        o.addProperty("namespace", info.modId);
        o.addProperty("mod", info.modDisplay());
        o.addProperty("mod_en", info.modNameEn == null || info.modNameEn.isBlank() ? info.modId : info.modNameEn);
        if (score > 0) o.addProperty("score", score);
        o.addProperty("source", "item:" + info.id);
        if (withMeta) {
            o.addProperty("places_block", info.placesBlock);
            JsonArray types = new JsonArray();
            for (String ty : info.types) types.add(ty);
            o.add("types", types);
            JsonArray tags = new JsonArray();
            int n = 0;
            for (String tg : info.tags) {
                if (n++ >= 8) break;
                tags.add(tg);
            }
            o.add("tags", tags);
            boolean amb = idx != null && idx.isAmbiguous(info);
            o.addProperty("ambiguous", amb);
            if (amb) {
                JsonArray cols = new JsonArray();
                for (KnowledgeIndex.ItemInfo c : idx.collisionsFor(info)) {
                    JsonObject co = new JsonObject();
                    co.addProperty("id", c.id);
                    co.addProperty("zh", c.zh);
                    co.addProperty("en", c.en);
                    co.addProperty("mod", c.modDisplay());
                    cols.add(co);
                }
                o.add("same_name_in_other_mods", cols);
            }
        }
        return o;
    }

    private static JsonArray collisionArr(KnowledgeIndex idx, KnowledgeIndex.ItemInfo info) {
        JsonArray a = new JsonArray();
        if (idx == null || info == null) return a;
        for (KnowledgeIndex.ItemInfo c : idx.collisionsFor(info)) {
            JsonObject o = new JsonObject();
            o.addProperty("id", c.id);
            o.addProperty("zh", c.zh);
            o.addProperty("en", c.en);
            o.addProperty("mod", c.modDisplay());
            o.addProperty("namespace", c.modId);
            JsonArray types = new JsonArray();
            for (String ty : c.types) types.add(ty);
            o.add("types", types);
            a.add(o);
        }
        return a;
    }

    private static JsonArray obtainArr(KnowledgeIndex idx, KnowledgeIndex.ItemInfo info) {
        JsonArray a = new JsonArray();
        for (var r : info.loot) {
            JsonObject o = new JsonObject();
            o.addProperty("kind", r.kind);
            o.addProperty("source", r.source);
            o.addProperty("random", r.random);
            if (!r.table.isEmpty()) o.addProperty("table", r.table);
            if (!r.conditions.isEmpty()) o.add("conditions", GSON.toJsonTree(r.conditions));
            a.add(o);
        }
        for (KnowledgeIndex.RecipeInfo rec : idx.recipesFor(info.id)) {
            JsonObject o = new JsonObject();
            o.addProperty("kind", "recipe");
            o.addProperty("type", rec.type);
            o.addProperty("text", idx.formatRecipe(rec));
            o.addProperty("source", rec.source);
            a.add(o);
        }
        TradeSnapshot.appendTo(a, info.id, a.size() + 8);
        return a;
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

    private static void reappendCollisions(JsonObject out, KnowledgeIndex idx, String asked) {
        if (out == null || idx == null || !out.has("items") || !out.get("items").isJsonArray()) return;
        JsonArray items = out.getAsJsonArray("items");
        Set<String> have = new LinkedHashSet<>();
        for (var el : items) {
            if (el.isJsonObject() && el.getAsJsonObject().has("id")) {
                have.add(el.getAsJsonObject().get("id").getAsString());
            }
        }
        java.util.List<JsonObject> extra = new java.util.ArrayList<>();
        for (String id : new java.util.ArrayList<>(have)) {
            KnowledgeIndex.ItemInfo info = idx.item(id);
            if (info == null) continue;
            for (KnowledgeIndex.ItemInfo c : idx.collisionsFor(info)) {
                if (have.add(c.id)) extra.add(itemObj(idx, c, itemLexScore(idx, c, asked), true));
            }
        }
        for (JsonObject o : extra) items.add(o);
    }

    private static void flagAmbiguous(JsonObject out) {
        if (out == null || !out.has("items") || !out.get("items").isJsonArray()) return;
        boolean ambiguous = false;
        for (var el : out.getAsJsonArray("items")) {
            if (el.isJsonObject() && el.getAsJsonObject().has("ambiguous")
                    && el.getAsJsonObject().get("ambiguous").getAsBoolean()) { ambiguous = true; break; }
        }
        out.addProperty("ambiguous", ambiguous);
        if (ambiguous) {
            out.addProperty("note", "同一個顯示名稱出現在不同模組。請用模組名與完整 id 區分；若玩家已指出模組／手持／圖片 tooltip／上一題焦點，請只用那一項。");
        } else {
            out.remove("note");
        }
    }

    private static void cap(JsonObject o) { cap(o, RESULT_TOKEN_CAP); }

    private static void cap(JsonObject o, int tokenCap) {
        String s = GSON.toJson(o);
        if (Tokens.estimate(s) <= tokenCap) return;
        o.addProperty("truncated", true);
        // Drop the heaviest array we can find.
        for (String key : new String[] {"docs", "usages", "recipes", "item_details", "items", "search_docs", "obtain", "collisions"}) {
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
