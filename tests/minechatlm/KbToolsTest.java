package minechatlm;

import com.google.gson.JsonObject;
import java.util.List;

public final class KbToolsTest {
    public static void main(String[] args) {
        String id = "minecraft:diamond";
        var idx = KnowledgeBase.index();
        var item = new KnowledgeIndex.ItemInfo(id);
        item.zh = "鑽石";
        item.loot.add(new KbObtain.Drop("block", "minecraft:diamond_ore", "minecraft:blocks/diamond_ore", false, List.of()));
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
        checkRecipes(idx);
        for (String tool : List.of("loot_chances", "enchant_check")) {
            var unavailable = KbTools.dispatch(tool, new JsonObject());
            check(unavailable.get("error").getAsString().equals(tool + " requires a running Minecraft server"),
                    "offline error for " + tool);
        }
        System.out.println("KbToolsTest ok");
    }

    private static void checkRecipes(KnowledgeIndex idx) {
        String type = "create:pressing";
        for (int i = 0; i < 200; i++) addRecipe(idx, type, "test:plate_" + i, "test:bar");
        var types = KbTools.dispatch("list_recipes", new JsonObject()).getAsJsonObject("types");
        check(types.get(type).getAsInt() == 200 && types.get("minecraft:crafting_shaped").getAsInt() == 1,
                "recipe type counts");
        var args = new JsonObject();
        args.addProperty("type", type);
        var page = KbTools.dispatch("list_recipes", args);
        check(page.get("count").getAsInt() == 200 && page.has("next_offset"), "filtered count and pagination");
        var text = new StringBuilder(page.get("text").getAsString());
        while (page.has("next_offset")) {
            args.addProperty("offset", page.get("next_offset").getAsInt());
            page = KbTools.dispatch("list_recipes", args);
            text.append(page.get("text").getAsString());
        }
        var expected = idx.recipes().stream().filter(recipe -> recipe.type.equals(type))
                .map(idx::formatRecipe).toList();
        check(text.toString().equals(String.join("\n", expected)), "filtered recipe pages");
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
