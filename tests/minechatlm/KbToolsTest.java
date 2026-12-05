package minechatlm;

import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
        checkGetItemBudget(idx);
        checkFarmersDelightChest(idx);
        for (String tool : List.of("loot_chances", "enchant_check")) {
            var unavailable = KbTools.dispatch(tool, new JsonObject());
            check(unavailable.get("error").getAsString().equals(tool + " requires a running Minecraft server"),
                    "offline error for " + tool);
        }
        System.out.println("KbToolsTest ok");
    }

    private static void checkGetItemBudget(KnowledgeIndex idx) {
        String id = "test:many_routes";
        var item = new KnowledgeIndex.ItemInfo(id);
        idx.items().put(id, item);
        var lootKinds = List.of("block", "entity", "chest", "archaeology", "gameplay", "glm", "worldgen", "other");
        for (String kind : lootKinds) {
            for (int i = 0; i < 12; i++) {
                String source = "test:" + kind + "/" + i;
                item.loot.add(new KbObtain.Drop(kind, source, source, true, List.of("條件".repeat(350))));
            }
        }
        for (int i = 0; i < 3; i++) {
            addRecipe(idx, "minecraft:crafting_shapeless", id, "test:" + "long_ingredient_".repeat(120) + i);
            addRecipe(idx, "minecraft:crafting_shapeless", "test:" + "long_result_".repeat(120) + i, id);
        }
        idx.finish();

        var out = KbTools.getItem(id);
        int tokens = Tokens.estimate(out.toString());
        check(tokens <= 1200, "complete get_item response exceeds 1200 tokens: " + tokens);
        Set<String> kinds = new HashSet<>();
        for (var entry : out.getAsJsonArray("obtain")) {
            var row = entry.getAsJsonObject();
            kinds.add(row.get("kind").getAsString());
            check(row.has("source"), "each route keeps its source");
        }
        Set<String> expected = new HashSet<>(lootKinds);
        expected.add("recipe");
        check(kinds.equals(expected), "get_item must keep every route kind: " + kinds);
        check(out.has("obtain_more"), "get_item reports unlisted routes");
    }

    private static void checkFarmersDelightChest(KnowledgeIndex idx) {
        // Modifier keys and IDs from FarmersDelight-1.21.1-1.3.4.jar.
        var resources = Map.of(
                "assets/farmersdelight/lang/en_us.json", """
                        {"item.farmersdelight.onion":"Onion"}
                        """,
                "data/neoforge/loot_modifiers/global_loot_modifiers.json", """
                        {"replace":false,"entries":["farmersdelight:add_loot_village_plains_house"]}
                        """,
                "data/farmersdelight/loot_modifiers/add_loot_village_plains_house.json", """
                        {"type":"farmersdelight:add_loot_table",
                         "conditions":[{"condition":"neoforge:loot_table_id",
                                        "loot_table_id":"minecraft:chests/village/village_plains_house"}],
                         "table":"farmersdelight:chests/fd_village_plains_house"}
                        """,
                "data/farmersdelight/loot_table/chests/fd_village_plains_house.json", """
                        {"type":"minecraft:chest","pools":[{"rolls":1,"entries":[
                            {"type":"minecraft:item","name":"farmersdelight:onion"}]}]}
                        """);
        KbExtractor.indexResources(idx, consumer -> resources.forEach((path, json) ->
                consumer.accept(path, () -> new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)))));
        idx.finish();

        var out = KbTools.getItem("farmersdelight:onion");
        check(out.has("obtain") && out.getAsJsonArray("obtain").asList().stream()
                .map(entry -> entry.getAsJsonObject()).anyMatch(row -> "glm".equals(row.get("kind").getAsString())
                        && "farmersdelight:add_loot_village_plains_house".equals(row.get("source").getAsString())
                        && row.has("table") && "minecraft:chests/village/village_plains_house".equals(row.get("table").getAsString())),
                "onion must point to the village chest that receives the injection: " + out);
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
