package minechatlm.client;

import minechatlm.text.ZhConv;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
    private record Snapshot(String langKey, int generation, ItemNames.Index<Item> index) {}
    private static volatile Snapshot SNAPSHOT;
    private static final AtomicInteger GEN_SEQ = new AtomicInteger();
    private static final AtomicBoolean BUILDING = new AtomicBoolean();
    private static volatile int invalidation;

    private ItemQuery() {}

    public static boolean isHowTo(String question) {
        return ItemNames.isHowTo(question) || candidateId(question) != null;
    }

    /** Exact aliases with a default target, available before the name index is ready. */
    static String candidateId(String question) {
        return switch (ItemNames.fold(stripHowTo(question))) {
            case "鐵", "鐵錠", "iron", "iron ingot" -> "minecraft:iron_ingot";
            default -> null;
        };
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
        ItemStack candidate = fromId(candidateId(question));
        if (!candidate.isEmpty()) return candidate;
        Snapshot snap = currentSnapshot();
        if (snap != null) {
            Item item = snap.index.resolve(question, extra, ItemQuery::fromIdOrNull);
            return item == null ? ItemStack.EMPTY : new ItemStack(item);
        }
        warmAsync();
        ItemStack tagged = fromId(ItemNames.firstItemTag(question));
        return tagged.isEmpty() ? fromId(ItemNames.firstItemTag(extra)) : tagged;
    }

    private static Snapshot currentSnapshot() {
        Snapshot snap = SNAPSHOT;
        return snap != null && snap.langKey.equals(selectedLanguage()) ? snap : null;
    }

    private static String selectedLanguage() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getLanguageManager() != null) {
                String sel = mc.getLanguageManager().getSelected();
                return sel == null ? "" : sel;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    public static int indexGeneration() {
        Snapshot snap = currentSnapshot();
        if (snap != null) return snap.generation;
        warmAsync();
        return 0;
    }

    public static void warmAsync() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        String lang = selectedLanguage();
        Snapshot snap = SNAPSHOT;
        if (snap != null && snap.langKey.equals(lang)) return;
        int epoch = invalidation;
        ResourceManager resources = mc.getResourceManager();
        if (resources == null) return;
        if (!BUILDING.compareAndSet(false, true)) return;
        Thread worker = new Thread(() -> {
            try {
                Map<String, Set<String>> langNames = loadLangAliases(resources);
                var entries = new ArrayList<ItemNames.Index.Entry<Item>>();
                for (Item item : BuiltInRegistries.ITEM) {
                    ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
                    if (id == null) continue;
                    Set<String> names = new LinkedHashSet<>();
                    names.add(id.toString());
                    names.add(id.getPath());
                    try {
                        String desc = item.getDescriptionId();
                        if (desc != null && !desc.isBlank()) {
                            names.add(I18n.get(desc));
                            Set<String> extras = langNames.get(desc);
                            if (extras != null) names.addAll(extras);
                        }
                    } catch (Throwable ignored) {}
                    entries.add(new ItemNames.Index.Entry<>(item, id.toString(), names));
                }
                var index = new ItemNames.Index<>(entries);
                // Publish between client callbacks so send and tick see a stable generation.
                mc.execute(() -> finishBuild(lang, epoch, index));
            } catch (Throwable t) {
                MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] item index failed: {}", t.toString());
                mc.execute(() -> finishBuild(lang, epoch, null));
            }
        }, "mine-chat-lm-item-index");
        worker.setDaemon(true);
        worker.start();
    }

    private static synchronized void finishBuild(String lang, int epoch, ItemNames.Index<Item> index) {
        BUILDING.set(false);
        if (epoch != invalidation || !lang.equals(selectedLanguage())) {
            warmAsync();
        } else if (index != null) {
            SNAPSHOT = new Snapshot(lang, GEN_SEQ.incrementAndGet(), index);
        }
    }

    /** en_us / zh_tw / zh_cn (plus s2t) from every loaded pack and mod jar. */
    private static Map<String, Set<String>> loadLangAliases(ResourceManager rm) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        try {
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
            MineChatLmClient.LOGGER.warn("[mine-chat-lm-client] lang alias scan failed: {}", t.toString());
        }
        return out;
    }

    private static void addLang(Map<String, Set<String>> out, String key, String val) {
        out.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(val);
    }

    public static ItemStack fromTagId(String id) {
        return fromId(id);
    }

    private static ItemStack fromId(String id) {
        Item item = fromIdOrNull(id);
        return item == null ? ItemStack.EMPTY : new ItemStack(item);
    }

    private static Item fromIdOrNull(String id) {
        if (id == null || id.isBlank()) return null;
        try {
            Item item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(id));
            return item == null || new ItemStack(item).isEmpty() ? null : item;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Force a rebuild after a language / pack change. */
    public static synchronized void invalidate() {
        invalidation++;
        SNAPSHOT = null;
    }
}
