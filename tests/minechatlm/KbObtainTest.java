package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class KbObtainTest {
    public static void main(String[] args) {
        oreConditionsFollowTheSuccessfulBranch();
        classifyRandomDropsAndDescribeConditions();
        describeWhyEarlierAlternativesFailed();
        indexEnabledGlobalModifiers();
        resolveGlobalModifierTableFields();
        preserveDifferentKindsInSortedOutput();
        System.out.println("KbObtainTest ok");
    }

    private static void oreConditionsFollowTheSuccessfulBranch() {
        var idx = new KnowledgeIndex();
        idx.facts.indexEntry("data/minecraft/loot_table/blocks/ore.json", new ByteArrayInputStream("""
                {"functions":[{"function":"explosion_decay"}],"pools":[{"entries":[
                  {"type":"alternatives","children":[
                    {"type":"item","name":"ore","conditions":[{"condition":"match_tool",
                      "predicate":{"predicates":{"minecraft:enchantments":[{"enchantments":"minecraft:silk_touch"}]}}}]},
                    {"type":"item","name":"gem","functions":[{"function":"apply_bonus","enchantment":"minecraft:fortune"}]}
                  ]}]}]}
                """.getBytes(UTF_8)));
        var gem = new KnowledgeIndex.ItemInfo("minecraft:gem");
        idx.items().put(gem.id, gem);
        idx.finish();
        idx.finish();
        check(gem.loot.size() == 1 && !gem.loot.getFirst().random, "ore drop is nonrandom and reindexing is idempotent");
        var drop = gem.loot.getFirst();
        check(drop.kind.equals("block") && drop.table.equals("minecraft:blocks/ore"), "block and table id");
        check(drop.conditions.containsAll(List.of("不可用絲綢之觸", "時運加成", "爆炸衰減")),
                "conditions follow the selected branch and its ancestors");
    }

    private static void classifyRandomDropsAndDescribeConditions() {
        var obtain = new KbObtain();
        add(obtain, "data/test/loot_tables/entities/example", """
                {"pools":[
                  {"conditions":[{"condition":"killed_by_player"}],"entries":[{"type":"item","name":"test:zero",
                    "functions":[{"function":"set_count","count":{"type":"uniform","min":0,"max":2}},
                                 {"function":"enchanted_count_increase","enchantment":"looting"}]}]},
                  {"entries":[{"type":"item","name":"test:chance","conditions":[{"condition":"random_chance"}]}]},
                  {"entries":[{"type":"item","name":"test:enchanted","conditions":[
                    {"condition":"random_chance_with_enchanted_bonus"}]}]},
                  {"entries":[{"type":"item","weight":2,"name":"test:weighted"},{"type":"empty","weight":3}]},
                  {"entries":[{"type":"item","name":"test:fixed","conditions":[
                    {"condition":"block_state_property","properties":{"age":"7"}},
                    {"condition":"match_tool","predicate":{"items":"#c:tools/axes"}},
                    {"condition":"table_bonus","enchantment":"fortune","chances":[1,1]},
                    {"condition":"test:custom","detail":"do not print me"}],
                    "functions":[{"function":"set_count","count":{"type":"uniform","min":1,"max":2}}]}]},
                  {"entries":[{"type":"item","name":"test:fortune","conditions":[
                    {"condition":"table_bonus","enchantment":"fortune","chances":[1,0.1,1]}]}]},
                  {"entries":[{"type":"item","name":"test:binomial",
                    "functions":[{"function":"set_count","count":{"type":"binomial","n":3,"p":0.5}}]}]}
                ]}
                """);
        var drops = obtain.drainDrops();
        for (String item : List.of("zero", "chance", "enchanted", "weighted", "binomial", "fortune")) {
            var drop = drops.get("test:" + item).getFirst();
            check(drop.random && drop.kind.equals("entity"), "random and entity for " + item);
        }
        check(drops.get("test:zero").getFirst().conditions.equals(List.of("需玩家擊殺", "掠奪加成")),
                "player kill and looting");
        var fixed = drops.get("test:fixed").getFirst();
        check(!fixed.random && fixed.conditions.equals(List.of("作物成熟（age=7）", "需工具 #c:tools/axes", "機率隨時運提升", "test:custom")),
                "conditions with no chance and a positive minimum");
    }

    private static void describeWhyEarlierAlternativesFailed() {
        var obtain = new KbObtain();
        add(obtain, "data/test/loot_table/blocks/alternatives", """
                {"pools":[{"entries":[{"type":"alternatives","children":[
                  {"type":"item","name":"test:cut","conditions":[
                    {"condition":"match_tool","predicate":{"items":"minecraft:shears"}}]},
                  {"type":"item","name":"test:crop","conditions":[
                    {"condition":"block_state_property","properties":{"age":"7"}}]},
                  {"type":"item","name":"test:seeds","conditions":[
                    {"condition":"killed_by_player"},{"condition":"survives_explosion"}]},
                  {"type":"item","name":"test:fallback"}
                ]}]}]}
                """);
        var drop = obtain.drainDrops().get("test:fallback").getFirst();
        check(!drop.random && drop.conditions.equals(List.of("不用剪刀", "作物未成熟", "前面分支未通過")),
                "single prior conditions are negated and multiple conditions use the generic fallback");

        var unreachable = new KbObtain();
        add(unreachable, "data/test/loot_table/blocks/unconditional_first", """
                {"pools":[{"entries":[{"type":"alternatives","children":[
                  {"type":"item","name":"test:always"},
                  {"type":"item","name":"test:never"}
                ]}]}]}
                """);
        var drops = unreachable.drainDrops();
        check(drops.containsKey("test:always") && !drops.containsKey("test:never"),
                "branches after an unconditional alternative are not listed");

        var nested = new KbObtain();
        add(nested, "data/test/loot_table/blocks/nested_alternatives", """
                {"pools":[{"entries":[{"type":"alternatives","children":[
                  {"type":"alternatives","children":[
                    {"type":"item","name":"test:silk","conditions":[{"condition":"match_tool",
                      "predicate":{"predicates":{"minecraft:enchantments":[{"enchantments":"minecraft:silk_touch"}]}}}]},
                    {"type":"item","name":"test:cut","conditions":[
                      {"condition":"match_tool","predicate":{"items":"minecraft:shears"}}]}
                  ]},
                  {"type":"item","name":"test:backup"}
                ]}]}]}
                """);
        check(nested.drainDrops().containsKey("test:backup"),
                "a nested alternatives with only conditional children can fail, so the next branch is listed");
    }

    private static void indexEnabledGlobalModifiers() {
        var obtain = new KbObtain();
        add(obtain, "data/neoforge/loot_modifiers/global_loot_modifiers", """
                {"entries":["test:disabled"]}
                """);
        add(obtain, "data/neoforge/loot_modifiers/global_loot_modifiers", """
                {"replace":true,"entries":["test:inject","test:inject"]}
                """);
        add(obtain, "data/neoforge/loot_modifiers/global_loot_modifiers", """
                {"entries":["test:custom"]}
                """);
        add(obtain, "data/test/loot_modifiers/disabled", """
                {"type":"test:custom","item":"test:discard"}
                """);
        add(obtain, "data/test/loot_modifiers/custom", """
                {"type":"test:custom","output":{"id":"test:guess","count":2}}
                """);
        add(obtain, "data/test/loot_modifiers/inject", """
                {"type":"neoforge:add_table","table":"test:bonus","conditions":[
                    {"condition":"minecraft:any_of","terms":[
                        {"condition":"neoforge:loot_table_id","loot_table_id":"entities/zombie"},
                        {"condition":"minecraft:any_of","terms":[
                            {"condition":"neoforge:loot_table_id","loot_table_id":"minecraft:entities/husk"},
                            {"condition":"neoforge:loot_table_id","loot_table_id":"minecraft:entities/zombie"}]}]},
                    {"condition":"minecraft:killed_by_player"}]}
                """);
        add(obtain, "data/test/loot_table/bonus", """
                {"pools":[{"entries":[{"type":"loot_table","value":"test:reward"}]}]}
                """);
        add(obtain, "data/test/loot_table/reward", """
                {"pools":[{"entries":[{"type":"item","name":"test:gem","conditions":[{"condition":"random_chance"}]}]}]}
                """);
        var drops = obtain.drainDrops();
        check(!drops.containsKey("test:discard"), "replace removes the old modifier");
        var injected = drops.get("test:gem").stream().filter(d -> d.kind.equals("glm")).toList();
        check(injected.size() == 2 && injected.stream().map(d -> d.table).toList()
                        .equals(List.of("minecraft:entities/zombie", "minecraft:entities/husk")),
                "one route per target table, each a single loot table id");
        var drop = injected.getFirst();
        check(drop.source.equals("test:inject") && drop.random
                && drop.conditions.containsAll(List.of("需玩家擊殺", "隨機觸發")), "add_table target and inherited conditions");
        check(drop.conditions.stream().anyMatch(note -> note.contains("套用於 minecraft:entities/zombie")
                && note.contains("或") && note.contains("套用於 minecraft:entities/husk")), "nested alternatives describe the actual targets");
        check(drops.get("test:guess").getFirst().conditions.contains("推測"), "custom output is marked as inferred");
    }

    private static void resolveGlobalModifierTableFields() {
        var obtain = new KbObtain();
        add(obtain, "data/neoforge/loot_modifiers/global_loot_modifiers", """
                {"entries":["test:camel_case","test:snake_case"]}
                """);
        add(obtain, "data/test/loot_modifiers/camel_case", """
                {"type":"test:custom","lootTable":"test:bonus","table":"test:missing","item":"test:fallback",
                 "conditions":[{"condition":"neoforge:loot_table_id","loot_table_id":"minecraft:chests/simple_dungeon"}]}
                """);
        add(obtain, "data/test/loot_modifiers/snake_case", """
                {"type":"test:custom","loot_table":"test:bonus","lootTable":"test:bonus",
                 "conditions":[{"condition":"neoforge:loot_table_id","loot_table_id":"minecraft:chests/end_city_treasure"}]}
                """);
        add(obtain, "data/test/loot_table/bonus", """
                {"pools":[{"entries":[{"type":"item","name":"test:reward"}]}]}
                """);
        var drops = obtain.drainDrops();
        var targets = drops.get("test:reward").stream().filter(d -> d.kind.equals("glm")).map(d -> d.table).toList();
        check(targets.equals(List.of("minecraft:chests/simple_dungeon", "minecraft:chests/end_city_treasure")),
                "known table references with either spelling yield one route per target");
        check(!drops.containsKey("test:fallback"), "resolved table references bypass the guessed item fallback");

        // sophisticatedbackpacks:inject_loot: one field is the added table, the other the receiving chest.
        obtain = new KbObtain();
        add(obtain, "data/neoforge/loot_modifiers/global_loot_modifiers", """
                {"entries":["sb:mansion"]}
                """);
        add(obtain, "data/sb/loot_modifiers/mansion", """
                {"type":"sb:inject_loot","loot_table":"sb:inject/mansion",
                 "loot_table_to_inject_into":"minecraft:chests/woodland_mansion"}
                """);
        add(obtain, "data/sb/loot_table/inject/mansion", """
                {"pools":[{"entries":[{"type":"item","name":"sb:backpack"}]}]}
                """);
        add(obtain, "data/minecraft/loot_table/chests/woodland_mansion", """
                {"pools":[{"entries":[{"type":"item","name":"minecraft:totem_of_undying"}]}]}
                """);
        drops = obtain.drainDrops();
        check(drops.get("sb:backpack").stream().anyMatch(d -> d.kind.equals("glm")
                && d.table.equals("minecraft:chests/woodland_mansion")), "a target-table field names the receiving chest");
        check(drops.get("minecraft:totem_of_undying").stream().noneMatch(d -> d.kind.equals("glm")),
                "the receiving chest is not treated as added loot");
    }

    private static void preserveDifferentKindsInSortedOutput() {
        JsonArray routes = new JsonArray();
        for (int i = 0; i < 24; i++) {
            JsonObject row = new JsonObject();
            row.addProperty("kind", "block");
            row.addProperty("source", "test:block_" + i);
            row.addProperty("random", false);
            routes.add(row);
        }
        for (String kind : List.of("entity", "chest", "archaeology", "gameplay", "other", "glm", "recipe", "trade")) {
            JsonObject row = new JsonObject();
            row.addProperty("kind", kind);
            if (!kind.equals("recipe") && !kind.equals("trade")) row.addProperty("random", true);
            routes.add(row);
        }
        var result = KbObtain.select(routes, 110);
        Set<String> kinds = new HashSet<>();
        result.forEach(row -> kinds.add(row.getAsJsonObject().get("kind").getAsString()));
        check(kinds.size() == 9, "all types retained even when there are more than eight");
        check(!result.get(0).getAsJsonObject().get("random").getAsBoolean(), "nonrandom drop is first");
        check(Tokens.estimate(result.toString()) <= 110, "route budget");
        check(KbObtain.select(routes, 0).size() == 9, "one route per kind even when the budget is exhausted");
        check(KbObtain.select(routes, 1000).size() == 12, "at most four routes per kind when space remains");

        JsonArray ranked = JsonParser.parseString("""
                [{"kind":"entity","random":true,"conditions":["需玩家擊殺"]},
                 {"kind":"entity","random":true,"conditions":["時運加成","掠奪加成","爆炸衰減","需在爆炸後存留"]}]
                """).getAsJsonArray();
        check(KbObtain.select(ranked, 0).get(0).equals(ranked.get(1)), "bonuses and explosion notes do not affect rank");
    }

    private static void add(KbObtain obtain, String path, String json) {
        obtain.index(path + ".json", JsonParser.parseString(json).getAsJsonObject());
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
