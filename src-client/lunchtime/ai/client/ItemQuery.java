package lunchtime.ai.client;

import lunchtime.ai.text.ZhConv;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Resolve a crafting / how-to-make question to an {@link ItemStack} from the
 * client item registry. Matches the current language, en_us, zh_cn run through
 * an OpenCC-style mapping, and any loaded resource-pack lang files (including
 * our food zh_tw pack). Does not prefer an {@code [item:]} tag mined from the
 * model's answer when a strong name match already exists.
 */
public final class ItemQuery {
    private static String langKey = "";
    private static final List<Entry> INDEX = new ArrayList<>();

    private ItemQuery() {}

    public static boolean isHowTo(String question) {
        return ItemNames.isHowTo(question);
    }

    public static String stripHowTo(String question) {
        return ItemNames.stripHowTo(question);
    }

    public static ItemStack resolve(String question) {
        return resolve(question, null);
    }

    /**
     * @param question the player's question (tags in this string are trusted)
     * @param extra    optional model / KB text; tags here are a last resort
     */
    public static ItemStack resolve(String question, String extra) {
        if ((question == null || question.isBlank()) && (extra == null || extra.isBlank())) {
            return ItemStack.EMPTY;
        }
        ensureIndex();
        String q = question == null ? "" : question;

        Hit named = bestName(ItemNames.stripHowTo(q));
        if (named == null || named.score < 40) {
            // stripped query empty / useless — try the raw question
            Hit raw = bestName(ItemNames.normalize(q));
            if (raw != null && (named == null || raw.score > named.score)) named = raw;
        }

        ItemStack taggedInQuestion = fromId(ItemNames.firstItemTag(q));
        if (named != null && named.score >= ItemNames.STRONG) {
            return new ItemStack(named.entry.item);
        }
        if (taggedInQuestion != null && !taggedInQuestion.isEmpty()) {
            return taggedInQuestion;
        }
        if (named != null && named.score >= 40) {
            return new ItemStack(named.entry.item);
        }
        // Last resort: a tag in the answer / extra blob. Never if a strong name
        // match already existed (handled above).
        ItemStack taggedExtra = fromId(ItemNames.firstItemTag(extra));
        if (taggedExtra != null && !taggedExtra.isEmpty()) return taggedExtra;
        return ItemStack.EMPTY;
    }

    private static Hit bestName(String query) {
        if (query == null || query.isBlank()) return null;
        Entry best = null;
        int bestScore = 0;
        for (Entry e : INDEX) {
            int s = ItemNames.score(query, e.names);
            if (s > bestScore) {
                bestScore = s;
                best = e;
            }
        }
        return best == null ? null : new Hit(best, bestScore);
    }

    private static void ensureIndex() {
        String lang = "";
        try {
            lang = Minecraft.getInstance().getLanguageManager().getSelected();
        } catch (Throwable ignored) {}
        if (!INDEX.isEmpty() && lang.equals(langKey)) return;
        INDEX.clear();
        langKey = lang;
        Map<String, Set<String>> langNames = loadLangAliases();
        try {
            for (Item item : BuiltInRegistries.ITEM) {
                ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
                if (id == null) continue;
                Entry e = new Entry(item, id.toString(), id.getPath());
                e.add(id.toString());
                e.add(id.getPath());
                e.add(id.getPath().replace('_', ' '));
                try {
                    e.add(new ItemStack(item).getHoverName().getString());
                } catch (Throwable ignored) {}
                try {
                    String desc = item.getDescriptionId();
                    if (desc != null && !desc.isBlank()) {
                        e.add(I18n.get(desc));
                        Set<String> extras = langNames.get(desc);
                        if (extras != null) for (String n : extras) e.add(n);
                    }
                } catch (Throwable ignored) {}
                if (!e.names.isEmpty()) INDEX.add(e);
            }
        } catch (Throwable t) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] item index failed: {}", t.toString());
        }
        LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] item index {} entries (lang={})", INDEX.size(), langKey);
    }

    /** en_us / zh_tw / zh_cn (plus s2t) from every loaded pack and mod jar. */
    private static Map<String, Set<String>> loadLangAliases() {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) return out;
            ResourceManager rm = mc.getResourceManager();
            if (rm == null) return out;
            Map<ResourceLocation, Resource> found = rm.listResources("lang", loc -> {
                String p = loc.getPath();
                return p.equals("lang/en_us.json") || p.equals("lang/zh_tw.json")
                        || p.equals("lang/zh_cn.json") || p.equals("lang/zh_hk.json");
            });
            for (var entry : found.entrySet()) {
                ResourceLocation loc = entry.getKey();
                boolean s2t = loc.getPath().endsWith("zh_cn.json");
                try (var in = entry.getValue().open();
                     var reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                    JsonElement root = JsonParser.parseReader(reader);
                    if (root == null || !root.isJsonObject()) continue;
                    JsonObject o = root.getAsJsonObject();
                    for (var e : o.entrySet()) {
                        String key = e.getKey();
                        if (key == null || key.isBlank()) continue;
                        String val;
                        try { val = e.getValue().getAsString(); } catch (Exception ex) { continue; }
                        if (val == null || val.isBlank()) continue;
                        addLang(out, key, val);
                        if (s2t) addLang(out, key, ZhConv.s2t(val));
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] lang alias scan failed: {}", t.toString());
        }
        return out;
    }

    private static void addLang(Map<String, Set<String>> out, String key, String val) {
        out.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(val);
    }

    private static ItemStack fromId(String id) {
        if (id == null || id.isBlank()) return ItemStack.EMPTY;
        try {
            ResourceLocation loc = ResourceLocation.parse(id);
            Item item = BuiltInRegistries.ITEM.get(loc);
            if (item == null) return ItemStack.EMPTY;
            return new ItemStack(item);
        } catch (Throwable t) {
            return ItemStack.EMPTY;
        }
    }

    /** Force a rebuild after a language / pack change. */
    public static void invalidate() {
        INDEX.clear();
        langKey = "";
    }

    private static final class Hit {
        final Entry entry;
        final int score;
        Hit(Entry entry, int score) { this.entry = entry; this.score = score; }
    }

    private static final class Entry {
        final Item item;
        final Set<String> names = new LinkedHashSet<>();
        Entry(Item item, String id, String path) {
            this.item = item;
            add(id);
            add(path);
        }
        void add(String n) {
            if (n != null && !n.isBlank()) names.add(n);
        }
    }
}
