package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extra pack facts layered on {@link KnowledgeIndex}: mod display names,
 * item/block tags, loot sources, block-placement flags, and plant/obtain hints
 * derivable from lang and datapacks (no invented farming rules).
 */
final class KbFacts {
    static final class LootRef {
        final String kind; // block, chest, entity, gameplay, other
        final String source;
        final String note;
        LootRef(String kind, String source, String note) {
            this.kind = kind == null ? "other" : kind;
            this.source = source == null ? "" : source;
            this.note = note == null ? "" : note;
        }
    }

    private static final Pattern TOML_MOD = Pattern.compile(
            "modId\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern TOML_NAME = Pattern.compile(
            "displayName\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern ID_IN_TEXT = Pattern.compile(
            "\\b([a-z0-9_.-]+:[a-z0-9_./-]+)\\b", Pattern.CASE_INSENSITIVE);

    /** modId -> zh_tw display (item group / tab). Preferred for output. */
    final Map<String, String> modZhTw = new LinkedHashMap<>();
    /** modId -> zh_cn display; kept so Simplified queries still match. */
    final Map<String, String> modZhCn = new LinkedHashMap<>();
    /** modId -> zh display actually attached to items (tw preferred). */
    final Map<String, String> modZh = new LinkedHashMap<>();
    /** modId -> en display (mods.toml or English item group). */
    final Map<String, String> modEn = new LinkedHashMap<>();
    /** tag id (c:seeds/rice) -> raw values (ids and #tags). */
    private final Map<String, LinkedHashSet<String>> tagRaw = new HashMap<>();
    /** resolved item/block id -> tags. */
    final Map<String, LinkedHashSet<String>> tagsOf = new HashMap<>();
    /** item id -> loot refs */
    final Map<String, List<LootRef>> lootOf = new HashMap<>();
    /** ids that have a block (lang block.* or blockstate). */
    final Set<String> blocks = new HashSet<>();
    /** lang key -> text for later plant-hint attachment. */
    private final List<String[]> hintLang = new ArrayList<>(); // [key, value]

    void indexEntry(String path, InputStream in) {
        if (path == null) return;
        String lower = path.toLowerCase(Locale.ROOT);
        try {
            if (isModMeta(lower)) indexModMeta(in);
            else if (isItemOrBlockTag(lower)) indexTag(path, in);
            else if (isLoot(lower)) indexLoot(path, in);
            else if (isBlockstate(lower)) {
                String id = blockstateId(path);
                if (id != null) blocks.add(id);
            }
        } catch (Exception ignored) {}
    }

    void noteLang(String key, String value, boolean zh, boolean tw) {
        if (key == null || value == null || value.isBlank()) return;
        if (key.startsWith("itemGroup.") || key.startsWith("item_group.")) {
            String mod = groupKeyMod(key);
            if (mod == null) return;
            boolean prefer = preferGroupKey(key, mod);
            if (zh) {
                if (tw) putGroup(modZhTw, mod, value, prefer);
                else putGroup(modZhCn, mod, value, prefer);
            } else {
                putGroup(modEn, mod, value, prefer);
            }
            return;
        }
        String k = key.toLowerCase(Locale.ROOT);
        boolean hintish = k.endsWith(".invalid_placement")
                || k.contains("jei.") && k.contains(".info.")
                || (k.contains("advancements.") && (k.endsWith(".description") || k.endsWith(".desc")))
                || k.contains("tooltip.");
        if (hintish && looksPlantOrObtain(value)) {
            hintLang.add(new String[] { key, value });
        }
    }

    void markBlockLang(String langKey) {
        if (langKey != null && langKey.startsWith("block.")) {
            String id = KnowledgeIndex.langKeyToIdPublic(langKey);
            if (id != null) blocks.add(id);
        }
    }

    void finish(KnowledgeIndex idx) {
        modEn.put("minecraft", "Minecraft");
        resolveTags();
        applyToItems(idx);
    }

    String modDisplay(String modId) {
        if (modId == null || modId.isBlank()) return "";
        String zh = modZh.getOrDefault(modId, "");
        if (!zh.isBlank()) return zh;
        String en = modEn.getOrDefault(modId, "");
        return en.isBlank() ? modId : en;
    }

    String modEn(String modId) {
        if (modId == null) return "";
        String en = modEn.getOrDefault(modId, "");
        return en.isBlank() ? modId : en;
    }

    static String namespace(String id) {
        if (id == null) return "";
        int c = id.indexOf(':');
        return c <= 0 ? "" : id.substring(0, c);
    }

    static boolean isModMeta(String lower) {
        return lower.endsWith("/neoforge.mods.toml") || lower.endsWith("/mods.toml")
                || lower.endsWith("/fabric.mod.json");
    }

    static boolean isItemOrBlockTag(String lower) {
        return lower.contains("/tags/item/") || lower.contains("/tags/items/")
                || lower.contains("/tags/block/") || lower.contains("/tags/blocks/");
    }

    static boolean isLoot(String lower) {
        return (lower.contains("/loot_table/") || lower.contains("/loot_tables/")) && lower.endsWith(".json");
    }

    static boolean isBlockstate(String lower) {
        return lower.contains("/blockstates/") && lower.endsWith(".json");
    }

    private void indexModMeta(InputStream in) throws Exception {
        String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        if (text.trim().startsWith("{")) {
            try {
                JsonObject o = JsonParser.parseString(text).getAsJsonObject();
                String mid = textOf(o, "id");
                if (mid.isBlank()) mid = textOf(o, "modid");
                String name = textOf(o, "name");
                if (!mid.isBlank() && !name.isBlank() && !modEn.containsKey(mid)) modEn.put(mid, name);
            } catch (Exception ignored) {}
            return;
        }
        String[] blocksToml = text.split("\\[\\[mods\\]\\]");
        for (int i = 1; i < blocksToml.length; i++) {
            String b = blocksToml[i];
            Matcher mid = TOML_MOD.matcher(b);
            Matcher name = TOML_NAME.matcher(b);
            if (mid.find()) {
                String id = mid.group(1);
                String dn = name.find() ? name.group(1) : "";
                if (!dn.isBlank() && !modEn.containsKey(id)) modEn.put(id, dn);
            }
        }
        // Some files have a single [[mods]] already consumed; also try the whole text if empty.
        if (blocksToml.length <= 1) {
            Matcher mid = TOML_MOD.matcher(text);
            Matcher name = TOML_NAME.matcher(text);
            if (mid.find()) {
                String id = mid.group(1);
                String dn = name.find() ? name.group(1) : "";
                if (!dn.isBlank() && !modEn.containsKey(id)) modEn.put(id, dn);
            }
        }
    }

    private void indexTag(String path, InputStream in) {
        JsonElement root;
        try { root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)); }
        catch (Exception e) { return; }
        if (root == null || !root.isJsonObject()) return;
        String tag = tagIdFromPath(path);
        if (tag == null) return;
        JsonArray values = root.getAsJsonObject().has("values") && root.getAsJsonObject().get("values").isJsonArray()
                ? root.getAsJsonObject().getAsJsonArray("values") : null;
        if (values == null) return;
        LinkedHashSet<String> set = tagRaw.computeIfAbsent(tag, k -> new LinkedHashSet<>());
        for (JsonElement el : values) {
            String v = tagValue(el);
            if (!v.isBlank()) set.add(v);
        }
    }

    private void indexLoot(String path, InputStream in) {
        JsonElement root;
        try { root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)); }
        catch (Exception e) { return; }
        if (root == null || !root.isJsonObject()) return;
        JsonObject obj = root.getAsJsonObject();
        String type = textOf(obj, "type");
        String kind = lootKind(type, path);
        String source = lootSourceId(path);
        boolean aged = lootText(obj).contains("\"age\"");
        Set<String> items = new LinkedHashSet<>();
        collectLootItems(root, items);
        String note = aged ? "含成熟（age）條件" : "";
        for (String id : items) {
            if (!id.contains(":")) continue;
            List<LootRef> list = lootOf.computeIfAbsent(id, k -> new ArrayList<>());
            if (list.size() >= 12) continue;
            boolean dup = false;
            for (LootRef r : list) if (r.source.equals(source) && r.kind.equals(kind)) { dup = true; break; }
            if (!dup) list.add(new LootRef(kind, source, note));
        }
    }

    private void resolveTags() {
        // Expand #tag references a few times, then invert to tagsOf.
        Map<String, LinkedHashSet<String>> resolved = new HashMap<>();
        for (var e : tagRaw.entrySet()) resolved.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
        for (int pass = 0; pass < 6; pass++) {
            boolean changed = false;
            for (var e : resolved.entrySet()) {
                LinkedHashSet<String> next = new LinkedHashSet<>();
                for (String v : e.getValue()) {
                    if (v.startsWith("#")) {
                        String ref = v.substring(1);
                        LinkedHashSet<String> inner = resolved.get(ref);
                        if (inner != null) { next.addAll(inner); changed = true; }
                        else next.add(v);
                    } else next.add(v);
                }
                if (!next.equals(e.getValue())) {
                    e.setValue(next);
                    changed = true;
                }
            }
            if (!changed) break;
        }
        for (var e : resolved.entrySet()) {
            String tag = e.getKey();
            for (String id : e.getValue()) {
                if (id.startsWith("#") || !id.contains(":")) continue;
                tagsOf.computeIfAbsent(id, k -> new LinkedHashSet<>()).add(tag);
            }
        }
    }

    private void applyToItems(KnowledgeIndex idx) {
        for (KnowledgeIndex.ItemInfo info : idx.items().values()) {
            info.modId = namespace(info.id);
            boolean minecraft = "minecraft".equals(info.modId);
            String tw = minecraft ? "" : modZhTw.getOrDefault(info.modId, "");
            String cn = minecraft ? "" : modZhCn.getOrDefault(info.modId, "");
            info.modNameZh = !tw.isBlank() ? tw : cn;
            info.modNameZhAlt = !tw.isBlank() && !cn.isBlank() && !tw.equals(cn) ? cn : "";
            info.modNameEn = modEn.getOrDefault(info.modId, "");
            if (!info.modNameZh.isBlank()) modZh.put(info.modId, info.modNameZh);
            if (blocks.contains(info.id)) info.placesBlock = true;
            LinkedHashSet<String> tags = tagsOf.get(info.id);
            if (tags != null) {
                for (String t : tags) {
                    if (isUsefulTag(t) && !info.tags.contains(t)) info.tags.add(t);
                }
                // keep c: first, cap
                info.tags.sort((a, b) -> {
                    int pa = a.startsWith("c:") ? 0 : 1;
                    int pb = b.startsWith("c:") ? 0 : 1;
                    if (pa != pb) return Integer.compare(pa, pb);
                    return a.compareTo(b);
                });
                if (info.tags.size() > 10) info.tags.subList(10, info.tags.size()).clear();
            }
            inferTypes(info);
            List<LootRef> loot = lootOf.get(info.id);
            if (loot != null) {
                for (LootRef r : loot) {
                    if (info.loot.size() >= 8) break;
                    info.loot.add(r);
                }
            }
        }
        attachHints(idx);
        idx.rebuildCollisions();
    }

    private void inferTypes(KnowledgeIndex.ItemInfo info) {
        LinkedHashSet<String> types = new LinkedHashSet<>();
        String path = info.id.contains(":") ? info.id.substring(info.id.indexOf(':') + 1) : info.id;
        String en = info.en == null ? "" : info.en.toLowerCase(Locale.ROOT);
        String zh = info.zh == null ? "" : info.zh;
        boolean seedTag = hasTagPrefix(info, "c:seeds");
        boolean cropTag = hasTagPrefix(info, "c:crops") || hasTag(info, "minecraft:crops");
        boolean foodTag = hasTagPrefix(info, "c:foods");
        if (seedTag || path.endsWith("_seed") || path.endsWith("_seeds") || path.equals("rice") && seedTag
                || en.contains("seed")) types.add("seed");
        // farmersdelight:rice is both a seed (c:seeds) and the crop item ("Rice Crops")
        if (cropTag || path.endsWith("_crop") || path.endsWith("_crops") || en.contains("crop")
                || zh.endsWith("植株")) types.add("crop");
        if (foodTag || en.contains("food")) types.add("food");
        if (info.placesBlock) types.add("block");
        if (path.contains("knife") || zh.contains("刀")) types.add("tool");
        if (types.isEmpty()) types.add("item");
        info.types.clear();
        info.types.addAll(types);
    }

    private void attachHints(KnowledgeIndex idx) {
        for (String[] kv : hintLang) {
            String key = kv[0];
            String value = kv[1];
            Set<String> targets = new LinkedHashSet<>();
            Matcher m = ID_IN_TEXT.matcher(key + " " + value);
            while (m.find()) {
                String id = m.group(1).toLowerCase(Locale.ROOT);
                if (idx.item(id) != null) targets.add(id);
            }
            String fromKey = idFromHintKey(key);
            if (fromKey != null && idx.item(fromKey) != null) targets.add(fromKey);
            if (targets.isEmpty()) {
                String mod = namespaceFromLangKey(key);
                if (mod != null) {
                    String vl = value.toLowerCase(Locale.ROOT);
                    for (KnowledgeIndex.ItemInfo info : idx.items().values()) {
                        if (!mod.equals(info.modId)) continue;
                        String path = info.id.contains(":") ? info.id.substring(info.id.indexOf(':') + 1) : info.id;
                        boolean nameHit = (!info.zh.isBlank() && value.contains(info.zh))
                                || (!info.en.isBlank() && vl.contains(info.en.toLowerCase(Locale.ROOT)));
                        boolean cropWord = (value.contains("稻") || vl.contains("rice")) && path.contains("rice")
                                || (value.contains("番茄") || vl.contains("tomato")) && path.contains("tomato")
                                || (value.contains("生菜") || vl.contains("lettuce")) && path.contains("lettuce")
                                || (value.contains("高麗菜") || value.contains("包菜") || vl.contains("cabbage")) && path.contains("cabbage");
                        if (nameHit || cropWord) {
                            if (info.types.contains("seed") || info.types.contains("crop")
                                    || nameHit || path.equals("rice") || path.equals("tomato")
                                    || path.endsWith("_seed") || path.endsWith("_seeds")) {
                                targets.add(info.id);
                            }
                        }
                    }
                    if (targets.size() > 6) targets.clear(); // too vague
                }
            }
            String hint = value.trim();
            if (hint.length() > 160) hint = hint.substring(0, 160) + "…";
            for (String id : targets) {
                KnowledgeIndex.ItemInfo info = idx.item(id);
                if (info == null) continue;
                if (info.plantHints.size() >= 4) continue;
                if (!info.plantHints.contains(hint)) info.plantHints.add(hint);
            }
        }
    }

    private static boolean hasTagPrefix(KnowledgeIndex.ItemInfo info, String prefix) {
        for (String t : info.tags) if (t.equals(prefix) || t.startsWith(prefix + "/")) return true;
        return false;
    }

    private static boolean hasTag(KnowledgeIndex.ItemInfo info, String tag) {
        return info.tags.contains(tag);
    }

    private static boolean isUsefulTag(String t) {
        if (t == null || t.isBlank()) return false;
        if (t.startsWith("c:")) return true;
        if (t.equals("minecraft:crops") || t.equals("minecraft:villager_plantable_seeds")
                || t.equals("minecraft:bee_growables")) return true;
        if (t.endsWith(":wild_crops") || t.endsWith(":seeds") || t.contains(":crops")) return true;
        return false;
    }

    private static boolean looksPlantOrObtain(String value) {
        if (value == null) return false;
        String v = value.toLowerCase(Locale.ROOT);
        return v.contains("種") || v.contains("插秧") || v.contains("水田") || v.contains("水洼")
                || v.contains("水窪") || v.contains("farmland") || v.contains("plant")
                || v.contains("shallow water") || v.contains("padd") || v.contains("土壤")
                || v.contains("存活") || v.contains("must be planted") || v.contains("found")
                || v.contains("可以在") || v.contains("濕地") || v.contains("沼泽") || v.contains("沼澤")
                || v.contains("獲得") || v.contains("掉落") || v.contains("開墾");
    }

    private static boolean preferGroupKey(String key, String mod) {
        if (key == null || mod == null) return false;
        String k = key.toLowerCase(Locale.ROOT);
        return key.equals("itemGroup." + mod)
                || key.equals("item_group." + mod)
                || key.equals("item_group." + mod + ".name")
                || k.contains(".main.")
                || k.contains("_main.")
                || k.contains(".main_")
                || k.endsWith(".main")
                || k.endsWith("_main");
    }

    private static void putGroup(Map<String, String> into, String mod, String value, boolean prefer) {
        if (into == null || mod == null || value == null || value.isBlank()) return;
        if (prefer || !into.containsKey(mod) || into.get(mod).isBlank()) into.put(mod, value);
    }

    static String groupKeyMod(String key) {
        // itemGroup.farmersdelight  /  item_group.kaleidoscope_cookery.cookery_main.name
        if (key.startsWith("itemGroup.")) {
            String rest = key.substring("itemGroup.".length());
            int dot = rest.indexOf('.');
            return dot < 0 ? rest : rest.substring(0, dot);
        }
        if (key.startsWith("item_group.")) {
            String rest = key.substring("item_group.".length());
            int dot = rest.indexOf('.');
            return dot < 0 ? rest : rest.substring(0, dot);
        }
        return null;
    }

    static String idFromHintKey(String key) {
        // block.farmersdelight.rice.invalid_placement
        // jei.farmersdelight.info.wild_rice
        // item.kaleidoscope_cookery.rice
        if (key.startsWith("block.") || key.startsWith("item.")) {
            String id = KnowledgeIndex.langKeyToIdPublic(key.contains(".invalid_")
                    ? key.substring(0, key.lastIndexOf('.')) : key);
            return id;
        }
        String k = key.toLowerCase(Locale.ROOT);
        int info = k.indexOf(".info.");
        if (info > 0) {
            // jei.farmersdelight.info.wild_rice  — mod is not in standard item. form
            String after = key.substring(info + 6);
            // try to find a id with known mods later; extract last two hops if "mod.info.id"
            // key = jei.farmersdelight.info.wild_rice → farmersdelight:wild_rice
            String[] parts = key.split("\\.");
            if (parts.length >= 4) {
                return parts[1] + ":" + parts[parts.length - 1];
            }
        }
        return null;
    }

    static String namespaceFromLangKey(String key) {
        String[] parts = key.split("\\.");
        if (parts.length >= 2) {
            // advancements.kaleidoscope_cookery.iron_hoe.description
            // tooltip.kaleidoscope_cookery.stove
            // jei.farmersdelight.info.wild_rice
            // block.farmersdelight.rice.invalid_placement
            if (parts[0].equals("advancements") || parts[0].equals("tooltip")
                    || parts[0].equals("jei") || parts[0].equals("item")
                    || parts[0].equals("block") || parts[0].equals("item_group")) {
                return parts[1];
            }
        }
        return null;
    }

    static String tagIdFromPath(String path) {
        // data/c/tags/item/seeds/rice.json -> c:seeds/rice
        String p = path.replace('\\', '/');
        int tags = p.toLowerCase(Locale.ROOT).indexOf("/tags/");
        if (tags < 0) return null;
        String dataPrefix = "data/";
        int data = p.toLowerCase(Locale.ROOT).indexOf(dataPrefix);
        if (data < 0) return null;
        String afterData = p.substring(data + dataPrefix.length());
        int slash = afterData.indexOf('/');
        if (slash <= 0) return null;
        String ns = afterData.substring(0, slash);
        String rest = afterData.substring(slash + 1); // tags/item/seeds/rice.json
        String lower = rest.toLowerCase(Locale.ROOT);
        String kindPrefix = null;
        if (lower.startsWith("tags/item/")) kindPrefix = "tags/item/";
        else if (lower.startsWith("tags/items/")) kindPrefix = "tags/items/";
        else if (lower.startsWith("tags/block/")) kindPrefix = "tags/block/";
        else if (lower.startsWith("tags/blocks/")) kindPrefix = "tags/blocks/";
        if (kindPrefix == null) return null;
        String body = rest.substring(kindPrefix.length());
        if (body.toLowerCase(Locale.ROOT).endsWith(".json")) body = body.substring(0, body.length() - 5);
        body = body.replace('\\', '/');
        if (body.isBlank()) return null;
        return ns + ":" + body;
    }

    static String tagValue(JsonElement el) {
        if (el == null) return "";
        if (el.isJsonPrimitive()) return el.getAsString();
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            if (o.has("id") && o.get("id").isJsonPrimitive()) return o.get("id").getAsString();
        }
        return "";
    }

    static String lootKind(String type, String path) {
        String t = type == null ? "" : type.toLowerCase(Locale.ROOT);
        String p = path.toLowerCase(Locale.ROOT);
        if (t.contains("chest") || p.contains("/chests/") || p.contains("/chest/")) return "chest";
        if (t.contains("entity") || p.contains("/entities/") || p.contains("/entity/")) return "entity";
        if (t.contains("block") || p.contains("/blocks/")) return "block";
        if (t.contains("archaeology") || p.contains("/archaeology/")) return "archaeology";
        if (t.contains("gift") || p.contains("/gameplay/") || p.contains("/gift")) return "gameplay";
        return "other";
    }

    static String lootSourceId(String path) {
        String p = path.replace('\\', '/');
        int i = p.toLowerCase(Locale.ROOT).indexOf("/loot_table/");
        int skip = "/loot_table/".length();
        if (i < 0) {
            i = p.toLowerCase(Locale.ROOT).indexOf("/loot_tables/");
            skip = "/loot_tables/".length();
        }
        if (i < 0) return path;
        // data/ns/loot_table/blocks/foo.json -> ns:blocks/foo
        int data = p.toLowerCase(Locale.ROOT).indexOf("data/");
        String ns = "";
        if (data >= 0) {
            String after = p.substring(data + 5);
            int sl = after.indexOf('/');
            if (sl > 0) ns = after.substring(0, sl);
        }
        String rest = p.substring(i + skip);
        if (rest.toLowerCase(Locale.ROOT).endsWith(".json")) rest = rest.substring(0, rest.length() - 5);
        return ns.isBlank() ? rest : ns + ":" + rest;
    }

    static String blockstateId(String path) {
        String p = path.replace('\\', '/');
        int i = p.toLowerCase(Locale.ROOT).indexOf("/blockstates/");
        if (i < 0) return null;
        // assets/mod/blockstates/foo.json
        int assets = p.toLowerCase(Locale.ROOT).indexOf("assets/");
        if (assets < 0) return null;
        String after = p.substring(assets + "assets/".length());
        int sl = after.indexOf('/');
        if (sl <= 0) return null;
        String ns = after.substring(0, sl);
        String rest = p.substring(i + "/blockstates/".length());
        if (rest.toLowerCase(Locale.ROOT).endsWith(".json")) rest = rest.substring(0, rest.length() - 5);
        rest = rest.replace('/', '_');
        return ns + ":" + rest;
    }

    private static void collectLootItems(JsonElement el, Set<String> out) {
        if (el == null) return;
        if (el.isJsonArray()) {
            for (JsonElement c : el.getAsJsonArray()) collectLootItems(c, out);
            return;
        }
        if (!el.isJsonObject()) return;
        JsonObject o = el.getAsJsonObject();
        String type = textOf(o, "type");
        if (type.toLowerCase(Locale.ROOT).endsWith(":item") || type.equals("item")) {
            String name = textOf(o, "name");
            if (name.isBlank()) name = textOf(o, "id");
            if (!name.isBlank()) out.add(name);
        }
        for (var e : o.entrySet()) {
            String k = e.getKey();
            if ("name".equals(k) || "id".equals(k) || "type".equals(k)) continue;
            collectLootItems(e.getValue(), out);
        }
    }

    private static String lootText(JsonObject o) {
        try { return o.toString(); } catch (Exception e) { return ""; }
    }

    private static String textOf(JsonObject o, String key) {
        if (o == null || !o.has(key) || !o.get(key).isJsonPrimitive()) return "";
        try { return o.get(key).getAsString(); } catch (Exception e) { return ""; }
    }
}
