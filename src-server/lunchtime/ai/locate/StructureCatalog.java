package lunchtime.ai.locate;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import lunchtime.ai.KnowledgeBase;
import lunchtime.ai.KnowledgeIndex;
import lunchtime.ai.text.ZhConv;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.neoforged.fml.ModList;

/**
 * Name resolution + registry facts for structures (vanilla + mods), built from a {@link ShadowWorld}
 * (live server registry or the client's rebuilt one). Vanilla 1.21.1 ships no structure.* lang keys, so
 * names come from assets/lunchtime_ai/data/structure-names.json (zh_src says which are official lang
 * strings and which are hand-written); mod structures fall back to "模組名：Path".
 */
public final class StructureCatalog {
    public record Entry(Holder<Structure> holder, ResourceLocation id, String modId, String modName,
                        String zhName, List<String> aliases, String zhSource, List<String> tags,
                        List<String> dimensions) {
        public boolean vanilla() { return "minecraft".equals(id.getNamespace()); }
    }

    public record Resolution(String kind, String groupTag, List<Entry> entries) {}

    private static final Gson GSON = new Gson();
    private static volatile JsonObject names;

    static JsonObject names() {
        JsonObject n = names;
        if (n != null) return n;
        synchronized (StructureCatalog.class) {
            if (names == null) {
                JsonObject loaded = new JsonObject();
                try (InputStream in = StructureCatalog.class.getResourceAsStream("/assets/lunchtime_ai/data/structure-names.json")) {
                    if (in != null) loaded = GSON.fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), JsonObject.class);
                } catch (Exception ignored) {}
                if (!loaded.has("structures")) loaded.add("structures", new JsonArray());
                if (!loaded.has("groups")) loaded.add("groups", new JsonArray());
                names = loaded;
            }
            return names;
        }
    }

    private final Map<ResourceLocation, Entry> entries = new LinkedHashMap<>();
    private final Map<String, JsonObject> groups = new LinkedHashMap<>();

    public static StructureCatalog build(ShadowWorld w) {
        StructureCatalog c = new StructureCatalog();
        Registry<Structure> reg = w.registries.registryOrThrow(Registries.STRUCTURE);
        Map<String, JsonObject> byId = new HashMap<>();
        for (JsonElement e : names().getAsJsonArray("structures")) byId.put(e.getAsJsonObject().get("id").getAsString(), e.getAsJsonObject());
        for (JsonElement e : names().getAsJsonArray("groups")) c.groups.put(e.getAsJsonObject().get("tag").getAsString(), e.getAsJsonObject());
        List<ShadowWorld.Dim> dims = new ArrayList<>();
        for (String id : w.dimensionIds()) {
            ShadowWorld.Dim d = w.dim(id);
            if (d != null) dims.add(d);
        }
        for (Holder.Reference<Structure> h : reg.holders().toList()) {
            ResourceLocation id = h.key().location();
            JsonObject n = byId.get(id.toString());
            String modName = modName(id.getNamespace());
            String zh = n != null ? n.get("zh").getAsString() : modName + "：" + prettify(id.getPath());
            List<String> al = new ArrayList<>();
            if (n != null) for (JsonElement a : n.getAsJsonArray("aliases")) al.add(a.getAsString());
            String src = n != null ? n.get("zh_src").getAsString() : "fallback(modname+path)";
            List<String> tags = new ArrayList<>();
            h.tags().map(TagKey::location).forEach(t -> tags.add(t.toString()));
            Collections.sort(tags);
            List<String> dimIds = new ArrayList<>();
            for (ShadowWorld.Dim d : dims) {
                List<StructurePlacement> pl = d.state().getPlacementsForStructure(h);
                if (!pl.isEmpty()) dimIds.add(d.id());
            }
            c.entries.put(id, new Entry(h, id, id.getNamespace(), modName, zh, al, src, tags, dimIds));
        }
        return c;
    }

    public Collection<Entry> all() { return entries.values(); }
    public Entry get(ResourceLocation id) { return entries.get(id); }
    public int size() { return entries.size(); }

    static String modName(String ns) {
        if ("minecraft".equals(ns)) return "Minecraft";
        try {
            KnowledgeIndex idx = KnowledgeBase.index();
            if (idx != null) {
                String d = idx.modDisplay(ns);
                if (d != null && !d.isBlank() && !d.equals(ns)) return d;
            }
        } catch (Exception ignored) {}
        try {
            return ModList.get().getModContainerById(ns).map(c -> c.getModInfo().getDisplayName()).orElse(ns);
        } catch (Exception e) {
            return ns;
        }
    }

    static String prettify(String path) {
        String[] parts = path.replace('/', ' ').split("[_ ]+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) { if (p.isEmpty()) continue; if (sb.length() > 0) sb.append(' '); sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1)); }
        return sb.toString();
    }

    /** lower-case, drop separators and 的, simplified->traditional + variant fold (ZhConv), 蹟==跡. */
    static String norm(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (char ch : s.toLowerCase(Locale.ROOT).toCharArray()) {
            if (ch == ' ' || ch == '_' || ch == '-' || ch == '\'' || ch == '#' || ch == '的' || ch == '・' || ch == '·' || ch == '　') continue;
            sb.append(ch);
        }
        return ZhConv.fold(sb.toString()).replace("蹟", "跡");
    }

    /** Words players wrap around a structure name ("最近的村莊在哪？"). Stripped only if nothing matched as-is. */
    private static final String[] FILLERS = {"最近的", "最近", "附近的", "附近", "離我", "在哪裡", "在哪里", "在哪兒", "在哪", "哪裡有", "哪里有", "哪有",
            "位置", "座標", "坐标", "找", "請問", "幫我", "一個", "一座", "？", "?", "。", "！", "!"};

    public Resolution resolve(String query) {
        Resolution r = resolveExact(query);
        if (!r.kind().equals("none") || query == null) return r;
        String q = query;
        for (String f : FILLERS) q = q.replace(f, "");
        q = q.trim();
        if (q.isEmpty() || q.equals(query.trim())) return r;
        return resolveExact(q);
    }

    private Resolution resolveExact(String query) {
        String raw = query == null ? "" : query.trim();
        if (raw.isEmpty()) return new Resolution("none", null, List.of());
        String q = norm(raw);
        if (raw.startsWith("#")) {
            String t = raw.substring(1);
            ResourceLocation tag = ResourceLocation.tryParse(t.contains(":") ? t : "minecraft:" + t);
            if (tag != null) {
                List<Entry> m = membersOfTag(tag.toString());
                if (!m.isEmpty()) return new Resolution("group", tag.toString(), m);
            }
        }
        ResourceLocation rl = raw.contains(":") ? ResourceLocation.tryParse(raw.toLowerCase(Locale.ROOT)) : null;
        if (rl != null && entries.containsKey(rl)) return new Resolution("single", null, List.of(entries.get(rl)));
        for (Map.Entry<String, JsonObject> g : groups.entrySet()) {
            if (matches(g.getValue().get("zh").getAsString(), g.getValue().getAsJsonArray("aliases"), g.getKey(), q)) {
                List<Entry> m = membersOfTag(g.getKey());
                if (!m.isEmpty()) return new Resolution("group", g.getKey(), m);
            }
        }
        List<Entry> exact = new ArrayList<>();
        for (Entry e : entries.values()) {
            if (norm(e.id.getPath()).equals(q) || norm(e.zhName).equals(q) || e.aliases.stream().anyMatch(a -> norm(a).equals(q))
                    || norm(e.modName + e.id.getPath()).equals(q)) exact.add(e);
        }
        if (!exact.isEmpty()) {
            sortVanillaFirst(exact);
            return new Resolution(exact.size() == 1 ? "single" : "ambiguous", null, exact);
        }
        List<Entry> fuzzy = new ArrayList<>();
        for (Entry e : entries.values()) {
            List<String> parts = new ArrayList<>();
            parts.add(norm(e.id.getPath())); parts.add(norm(e.zhName)); parts.add(norm(e.modName));
            for (String a : e.aliases) parts.add(norm(a));
            boolean hit = false;
            for (String part : parts) if (!part.isEmpty() && (part.contains(q) || (q.length() >= 2 && part.length() >= 2 && q.contains(part)))) { hit = true; break; }
            if (hit) fuzzy.add(e);
        }
        sortVanillaFirst(fuzzy);
        if (!fuzzy.isEmpty()) return new Resolution(fuzzy.size() == 1 ? "single" : "ambiguous", null, fuzzy);
        return new Resolution("none", null, List.of());
    }

    private static boolean matches(String zh, JsonArray aliases, String tagId, String q) {
        if (norm(zh).equals(q)) return true;
        for (JsonElement a : aliases) if (norm(a.getAsString()).equals(q)) return true;
        return norm(tagId.substring(tagId.indexOf(':') + 1)).equals(q);
    }

    private static void sortVanillaFirst(List<Entry> l) {
        l.sort(Comparator.comparing((Entry e) -> !e.vanilla()).thenComparing(e -> e.id.toString()));
    }

    public List<Entry> membersOfTag(String tag) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries.values()) if (e.tags.contains(tag)) out.add(e);
        sortVanillaFirst(out);
        return out;
    }
}
