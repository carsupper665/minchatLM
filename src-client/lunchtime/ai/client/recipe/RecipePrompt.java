package lunchtime.ai.client.recipe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import lunchtime.ai.client.LunchtimeAiClient;

/**
 * Format the resolved item's live recipes (EMI / JEI / REI, all types) as
 * compact prompt context so the model sees real ingredients.
 */
public final class RecipePrompt {
    private static final int MAX_RECIPES = 24;
    private static final int MAX_CHARS = 6000;

    private RecipePrompt() {}

    public static String describe(ItemStack stack) {
        return describe(stack, null);
    }

    public static String describe(ItemStack stack, UnifiedRecipeBook existingBook) {
        if (stack == null || stack.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        String id = idOf(stack);
        String name = "";
        try { name = stack.getHoverName().getString(); } catch (Throwable ignored) {}
        sb.append("物品：").append(name.isBlank() ? id : name);
        if (!id.isBlank()) sb.append("（").append(id).append("）");
        sb.append('\n');
        UnifiedRecipeBook book = existingBook;
        if (book == null) {
            try {
                RecipeAdapter a = RecipeAdapters.current();
                if (a != null && a.isReady()) book = a.lookup(stack, false);
            } catch (Throwable t) {
                LunchtimeAiClient.LOGGER.warn("[lunchtime-ai-client] recipe prompt lookup failed: {}", t.toString());
            }
        }
        if (book == null || book.recipes.isEmpty()) {
            sb.append("（客戶端配方簿目前沒有這件物品的配方。）\n");
            return sb.toString();
        }
        Map<String, String> catTitle = new LinkedHashMap<>();
        for (UnifiedRecipeBook.UnifiedCategory c : book.categories) {
            if (c != null && c.id != null) {
                catTitle.put(c.id, (c.title == null || c.title.isBlank()) ? c.id : c.title);
            }
        }
        int n = 0;
        for (UnifiedRecipeBook.UnifiedRecipe r : book.recipes) {
            if (r == null) continue;
            if (n >= MAX_RECIPES || sb.length() > MAX_CHARS) {
                sb.append("…（其余配方已省略）\n");
                break;
            }
            String cat = catTitle.getOrDefault(r.categoryId, r.categoryId == null ? "配方" : r.categoryId);
            List<String> inputs = new ArrayList<>();
            List<String> outputs = new ArrayList<>();
            for (UnifiedRecipeBook.UnifiedSlot slot : r.slots) {
                if (slot == null) continue;
                String label = formatSlot(slot);
                if (label.isBlank()) continue;
                if ("output".equals(slot.role)) outputs.add(label);
                else if ("catalyst".equals(slot.role) || "render".equals(slot.role)) {
                    // mention catalyst lightly
                    if (!"render".equals(slot.role)) inputs.add(label + "（催化）");
                } else {
                    inputs.add(label);
                }
            }
            if (inputs.isEmpty() && outputs.isEmpty()) continue;
            sb.append("- ").append(cat);
            if (r.shapeless) sb.append("（無序）");
            sb.append("：");
            if (!inputs.isEmpty()) sb.append(String.join("、", inputs));
            else sb.append("（無輸入）");
            sb.append(" → ");
            if (!outputs.isEmpty()) sb.append(String.join("、", outputs));
            else sb.append(name.isBlank() ? "結果" : name);
            if (r.metadata != null) {
                if (r.metadata.timeTicks != null && r.metadata.timeTicks > 0) {
                    sb.append("（").append(r.metadata.timeTicks).append(" tick）");
                }
                if (r.metadata.extraText != null && !r.metadata.extraText.isBlank()) {
                    sb.append(' ').append(r.metadata.extraText.trim());
                }
            }
            sb.append('\n');
            n++;
        }
        if (n == 0) {
            // Categories existed but every slot was empty — still say so, after
            // convert() has already tried EMI getInputs/getOutputs.
            sb.append("（有配方分類，但無法讀出材料清單。）\n");
        }
        return sb.toString();
    }

    private static String formatSlot(UnifiedRecipeBook.UnifiedSlot slot) {
        // Collapse alternatives: "A 或 B ×n". Prefer a tag id when present.
        List<String> alts = new ArrayList<>();
        long amount = 0;
        if (slot.tag != null && !slot.tag.isBlank()) {
            alts.add("#" + slot.tag);
        }
        for (UnifiedRecipeBook.UnifiedStack st : slot.alternatives) {
            if (st == null || st.isEmpty()) continue;
            String lab = st.label();
            if (lab == null || lab.isBlank()) continue;
            long am = st.amount > 0 ? st.amount : 1;
            if (amount == 0) amount = am;
            if (!alts.contains(lab)) alts.add(lab);
            if (alts.size() >= 4) break;
        }
        if (alts.isEmpty()) return "";
        String body = String.join(" 或 ", alts);
        if (alts.size() < slot.alternatives.size()) body += " 等";
        if (amount > 1) body = body + " ×" + amount;
        if (slot.chance != null && slot.chance < 1f) {
            body += "（" + Math.round(slot.chance * 100) + "%）";
        }
        return body;
    }

    private static String idOf(ItemStack stack) {
        try {
            ResourceLocation loc = BuiltInRegistries.ITEM.getKey(stack.getItem());
            return loc == null ? "" : loc.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}
