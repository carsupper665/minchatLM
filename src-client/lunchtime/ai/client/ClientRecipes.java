package lunchtime.ai.client;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import lunchtime.ai.KnowledgeIndex;
import net.minecraft.client.Minecraft;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;

/**
 * Snapshot of the recipes the connected server synced to this client
 * (1.21.1 still sends the full recipe list via ClientboundUpdateRecipesPacket on join and /reload).
 * Taken on the client main thread from RecipesUpdatedEvent; used by the local brain.
 */
public final class ClientRecipes {
    private static volatile Map<String, KnowledgeIndex.RecipeInfo> LAST;
    private static volatile long lastAtMs;
    private static Field valuesField;
    private static boolean reflectTried;

    private ClientRecipes() {}

    public static Map<String, KnowledgeIndex.RecipeInfo> last() { return LAST; }
    public static long lastAtMs() { return lastAtMs; }
    public static void clear() { LAST = null; lastAtMs = 0; }

    /** Main thread only. */
    public static int capture(RecipeManager rm) {
        Minecraft mc = Minecraft.getInstance();
        HolderLookup.Provider regs = mc.getConnection() != null ? mc.getConnection().registryAccess()
                : (mc.level != null ? mc.level.registryAccess() : null);
        Map<String, KnowledgeIndex.RecipeInfo> out = new LinkedHashMap<>();
        if (rm == null || regs == null) return 0;
        for (RecipeHolder<?> h : rm.getRecipes()) {
            try {
                Recipe<?> r = h.value();
                ItemStack res = r.getResultItem(regs);
                if (res == null || res.isEmpty()) continue;
                KnowledgeIndex.RecipeInfo info = new KnowledgeIndex.RecipeInfo();
                ResourceLocation type = BuiltInRegistries.RECIPE_TYPE.getKey(r.getType());
                info.type = type == null ? "" : type.toString();
                info.result = String.valueOf(BuiltInRegistries.ITEM.getKey(res.getItem()));
                info.count = res.getCount();
                info.source = "synced:" + h.id();
                for (Ingredient ing : r.getIngredients()) {
                    String s = ingredientId(ing);
                    if (!s.isEmpty()) info.ingredients.add(s);
                }
                if (info.ingredients.isEmpty()) continue;
                out.put(h.id().toString(), info);
            } catch (Throwable ignored) {
                // A broken modded recipe must not stop the snapshot.
            }
        }
        LAST = out;
        lastAtMs = System.currentTimeMillis();
        LunchtimeAiClient.LOGGER.info("[lunchtime-ai-client] synced recipe snapshot: {} recipes", out.size());
        return out.size();
    }

    /** "#tag" when the ingredient is a single item tag (best effort), else the first matching item id. */
    private static String ingredientId(Ingredient ing) {
        if (ing == null || ing.isEmpty()) return "";
        try {
            if (!reflectTried) {
                reflectTried = true;
                for (Field f : Ingredient.class.getDeclaredFields()) {
                    if (f.getType().isArray() && f.getType().getComponentType().getSimpleName().equals("Value")) {
                        f.setAccessible(true);
                        valuesField = f;
                        break;
                    }
                }
            }
            if (valuesField != null) {
                Object arr = valuesField.get(ing);
                if (arr instanceof Object[] vals && vals.length == 1 && vals[0] != null) {
                    try {
                        Method m = vals[0].getClass().getMethod("tag");
                        m.setAccessible(true);
                        Object tag = m.invoke(vals[0]);
                        if (tag instanceof net.minecraft.tags.TagKey<?> tk) return "#" + tk.location();
                    } catch (NoSuchMethodException ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        ItemStack[] items = ing.getItems();
        if (items == null || items.length == 0 || items[0].isEmpty()) return "";
        return String.valueOf(BuiltInRegistries.ITEM.getKey(items[0].getItem()));
    }
}
