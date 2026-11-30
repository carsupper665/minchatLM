package minechatlm;

import com.google.gson.JsonObject;
import java.util.List;

public final class KbToolsTest {
    public static void main(String[] args) {
        String id = "minecraft:diamond";
        var idx = KnowledgeBase.index();
        var item = new KnowledgeIndex.ItemInfo(id);
        item.zh = "鑽石";
        item.loot.add(new KbFacts.LootRef("block", "minecraft:diamond_ore", ""));
        idx.items().put(id, item);
        addRecipe(idx, "minecraft:crafting_shapeless", id, "minecraft:diamond_block");
        addRecipe(idx, "minecraft:crafting_shaped", "minecraft:diamond_block", id);
        idx.finish();

        var itemArgs = new JsonObject();
        itemArgs.addProperty("id", id);
        var out = KbTools.dispatch("get_item", itemArgs);
        check(id.equals(out.getAsJsonArray("recipes").get(0).getAsJsonObject().get("result").getAsString()), "output recipe");
        check("minecraft:diamond_block".equals(out.getAsJsonArray("usages").get(0).getAsJsonObject()
                .get("result").getAsString()), "ingredient recipe");
        var details = KbTools.gather("鑽石怎麼拿", List.of()).getAsJsonArray("item_details");
        var obtain = details.get(0).getAsJsonObject().getAsJsonArray("obtain");
        check("minecraft:diamond_ore".equals(obtain.get(0).getAsJsonObject().get("source").getAsString()), "loot without a keyword");
        System.out.println("KbToolsTest ok");
    }

    private static void addRecipe(KnowledgeIndex idx, String type, String result, String ingredient) {
        var recipe = new KnowledgeIndex.RecipeInfo();
        recipe.type = type;
        recipe.result = result;
        recipe.ingredients.add(ingredient);
        idx.recipes().add(recipe);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
