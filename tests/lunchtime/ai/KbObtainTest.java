package lunchtime.ai;

import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class KbObtainTest {
    public static void main(String[] args) throws Exception {
        lootConditionsAndChance();
        lootKindsFromPaths();
        weightedLootAndRanking();
        modifierListAndTarget();
        biomePlacement();
        jarToItemInfo();
        diverseKeepsEveryKind();
        System.out.println("KbObtainTest ok (7 scenarios)");
    }

    private static void lootConditionsAndChance() throws Exception {
        KbObtain index = new KbObtain();
        index(index, "data/demo/loot_table/blocks/crop.json", """
                {"type":"minecraft:block","pools":[
                  {"rolls":1,"conditions":[{"condition":"minecraft:block_state_property",
                    "block":"demo:crop","properties":{"age":"7"}}],
                    "entries":[{"type":"minecraft:item","name":"demo:seed","conditions":[
                        {"condition":"minecraft:random_chance","chance":0.5},
                        {"condition":"minecraft:match_tool","predicate":{"items":"#demo:knives",
                          "predicates":{"minecraft:enchantments":[{"enchantments":"minecraft:silk_touch"}]}}}
                      ],"functions":[{"function":"minecraft:set_count",
                        "count":{"type":"minecraft:uniform","min":0,"max":2}}]}]},
                  {"rolls":1,"entries":[{"type":"minecraft:item","name":"demo:extra","conditions":[
                    {"condition":"minecraft:table_bonus","enchantment":"minecraft:fortune","chances":[0.1,0.2,0.3]}]}]},
                  {"rolls":1,"entries":[{"type":"minecraft:item","name":"demo:zero","functions":[
                    {"function":"minecraft:set_count","count":0}]}]},
                  {"rolls":1,"entries":[{"type":"minecraft:alternatives","children":[
                    {"type":"minecraft:item","name":"demo:silk","conditions":[{"condition":"minecraft:match_tool"}]},
                    {"type":"minecraft:item","name":"demo:fallback"}]}]}
                ]}
                """);
        Map<String, List<KbObtain.Route>> routes = index.routes();
        KbObtain.Route seed = one(routes, "demo:seed", "block", "demo:blocks/crop");
        chance(seed, 1.0 / 3);
        has(seed, "\"age\":\"7\"", "#demo:knives", "minecraft:silk_touch", "數量");
        KbObtain.Route extra = one(routes, "demo:extra", "block", "demo:blocks/crop");
        require(extra.chance() == null, "Fortune chance varies by level");
        has(extra, "minecraft:fortune", "[0.1,0.2,0.3]");
        require(!routes.containsKey("demo:zero"), "zero count cannot drop");
        KbObtain.Route fallback = one(routes, "demo:fallback", "block", "demo:blocks/crop");
        has(fallback, "前面的分支皆未通過", "minecraft:match_tool");
        require(fallback.chance() == null, "fallback depends on previous predicate");
        System.out.println("ok   loot chance, function scope, conditions and alternatives");
    }

    private static void lootKindsFromPaths() throws Exception {
        KbObtain index = new KbObtain();
        var kinds = Map.of("entities", "entity", "blocks", "block", "chests", "chest",
                "archaeology", "archaeology", "gameplay", "gameplay", "gifts", "gameplay", "custom", "other");
        for (String folder : kinds.keySet()) {
            index(index, "data/demo/loot_table/" + folder + "/test.json", """
                    {"pools":[{"rolls":1,"entries":[{"type":"item","name":"demo:%s"}]}]}
                    """.formatted(folder));
        }
        var routes = index.routes();
        kinds.forEach((folder, kind) -> one(routes, "demo:" + folder, kind, "demo:" + folder + "/test"));
        System.out.println("ok   loot kinds from table paths without type");
    }

    private static void weightedLootAndRanking() throws Exception {
        KbObtain index = new KbObtain();
        index(index, "data/demo/loot_table/chests/weighted.json", """
                {"pools":[{"rolls":2,"entries":[{"type":"item","name":"demo:prize","weight":1},
                    {"type":"empty","weight":3}]}]}
                """);
        for (int i = 0; i < 13; i++) index(index, "data/demo/loot_table/chests/rare_" + i + ".json", """
                {"pools":[{"rolls":1,"conditions":[{"condition":"random_chance","chance":0.01}],
                  "entries":[{"type":"item","name":"demo:prize"}]}]}
                """);
        index(index, "data/demo/loot_table/entities/guaranteed.json", """
                {"pools":[{"rolls":1,"conditions":[{"condition":"minecraft:killed_by_player"}],
                  "entries":[{"type":"item","name":"demo:prize"}]}]}
                """);
        index(index, "data/demo/loot_table/chests/variable.json", """
                {"pools":[{"rolls":1,"bonus_rolls":{"type":"uniform","min":0,"max":2},
                  "entries":[{"type":"item","name":"demo:prize"}]}]}
                """);
        List<KbObtain.Route> routes = index.routes().get("demo:prize");
        chance(routes.getFirst(), 1);
        has(routes.getFirst(), "killed_by_player");
        chance(routes.get(1), 1 - Math.pow(0.75, 2));
        require(routes.getLast().chance() == null, "luck-dependent rolls go after known probabilities");
        System.out.println("ok   weighted rolls and reliability sorting before limit");
    }

    private static void modifierListAndTarget() throws Exception {
        KbObtain index = new KbObtain();
        index(index, "data/neoforge/loot_modifiers/global_loot_modifiers.json", """
                {"replace":false,"entries":["demo:disabled"]}
                """);
        index(index, "data/demo/loot_modifiers/disabled.json", """
                {"type":"demo:add_item","item":"demo:disabled"}
                """);
        index(index, "data/demo/loot_modifiers/unlisted.json", """
                {"type":"demo:add_item","item":"demo:unlisted"}
                """);
        index(index, "data/neoforge/loot_modifiers/global_loot_modifiers.json", """
                {"replace":true,"entries":["demo:active","demo:custom"]}
                """);
        index(index, "data/demo/loot_modifiers/active.json", """
                {"type":"neoforge:add_table","table":"demo:extra","conditions":[
                  {"condition":"neoforge:loot_table_id","loot_table_id":"minecraft:entities/chicken"},
                  {"condition":"minecraft:random_chance","chance":0.2}]}
                """);
        index(index, "data/demo/loot_modifiers/custom.json", """
                {"type":"demo:add_item","result":{"id":"demo:literal","count":2},
                 "conditions":[{"condition":"minecraft:killed_by_player"}]}
                """);
        index(index, "data/demo/loot_table/extra.json", """
                {"pools":[{"rolls":1,"conditions":[{"condition":"minecraft:random_chance","chance":0.5}],
                  "entries":[{"type":"minecraft:item","name":"demo:bonus"}]}]}
                """);
        Map<String, List<KbObtain.Route>> routes = index.routes();
        require(!routes.containsKey("demo:disabled") && !routes.containsKey("demo:unlisted"),
                "only enabled modifier ids are indexed");
        KbObtain.Route bonus = routes.get("demo:bonus").stream()
                .filter(route -> route.kind().equals("loot_modifier")).findFirst().orElseThrow();
        require(bonus.source().equals("minecraft:entities/chicken"), "GLM uses target table as source");
        chance(bonus, 0.1);
        has(bonus, "demo:active");
        has(routes.get("demo:literal").getFirst(), "killed_by_player", "demo:add_item");
        System.out.println("ok   GLM list replacement, target, add_table and literal output");
    }

    private static void biomePlacement() throws Exception {
        KbObtain index = new KbObtain();
        index(index, "data/demo/neoforge/biome_modifier/ore.json", """
                {"type":"neoforge:add_features","biomes":"#demo:is_wet","features":"#demo:ores"}
                """);
        index(index, "data/demo/tags/worldgen/placed_feature/ores.json", """
                {"values":["demo:ore","#demo:ores"]}
                """);
        index(index, "data/demo/worldgen/placed_feature/ore.json", """
                {"feature":"demo:ore","placement":[{"type":"minecraft:height_range","height":{
                  "type":"minecraft:uniform","min_inclusive":{"absolute":-30},"max_inclusive":{"above_bottom":50}}}]}
                """);
        index(index, "data/demo/worldgen/configured_feature/ore.json", """
                {"type":"minecraft:ore","config":{"targets":[{"state":{"Name":"demo:ore"},
                  "target":{"predicate_type":"minecraft:block_match","block":{"Name":"minecraft:stone"}}}]}}
                """);
        index(index, "data/demo/neoforge/biome_modifier/plant.json", """
                {"type":"neoforge:add_features","biomes":["minecraft:swamp"],"features":["demo:patch"]}
                """);
        index(index, "data/demo/worldgen/placed_feature/patch.json", """
                {"feature":{"type":"minecraft:random_patch","config":{"feature":{"placement":[],
                  "feature":{"type":"minecraft:simple_block","config":{"to_place":{"type":"minecraft:weighted_state_provider",
                    "entries":[{"data":{"Name":"demo:wild_crop"},"weight":2}]}}}}}},
                 "placement":[{"type":"minecraft:heightmap","heightmap":"WORLD_SURFACE_WG"}]}
                """);
        Map<String, List<KbObtain.Route>> routes = index.routes();
        has(one(routes, "demo:ore", "worldgen", "demo:ore"), "#demo:is_wet", "\"absolute\":-30", "\"above_bottom\":50");
        has(one(routes, "demo:wild_crop", "worldgen", "demo:patch"), "minecraft:swamp", "WORLD_SURFACE_WG");
        require(!routes.containsKey("minecraft:stone"), "ore replacement target is not an output");
        System.out.println("ok   biome/placed/configured links, placement height, inline crop and tag cycle");
    }

    private static void jarToItemInfo() throws Exception {
        Path mods = Files.createTempDirectory("kb-obtain-test");
        Path jar = mods.resolve("test.jar");
        try {
            try (var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
                write(zip, "assets/demo/lang/en_us.json", "{\"item.demo.drop\":\"Drop\"}");
                write(zip, "data/demo/loot_tables/entities/test.json", """
                        {"type":"minecraft:entity","pools":[{"rolls":1,"entries":[{"type":"item","name":"demo:drop"}]}]}
                        """);
                write(zip, "data/demo/loot_table/entities/broken.json", "{ broken");
            }
            KnowledgeIndex index = KnowledgeIndex.load(mods, null);
            KnowledgeIndex.ItemInfo item = index.item("demo:drop");
            require(item != null && item.obtainRoutes.size() == 1, "jar data reaches ItemInfo");
            chance(item.obtainRoutes.getFirst(), 1);
            index.finish();
            require(item.obtainRoutes.size() == 1, "repeated finish does not duplicate routes");
        } finally {
            Files.deleteIfExists(jar);
            Files.delete(mods);
        }
        System.out.println("ok   jar scan through KbExtractor to ItemInfo");
    }

    private static void write(ZipOutputStream zip, String path, String json) throws Exception {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(json.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static void index(KbObtain index, String path, String json) throws Exception {
        try (InputStream in = new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8))) {
            index.indexEntry(path, in);
        }
    }

    private static KbObtain.Route one(Map<String, List<KbObtain.Route>> routes, String item, String kind, String source) {
        List<KbObtain.Route> matches = routes.getOrDefault(item, List.of());
        require(matches.size() == 1, "expected one route for " + item + ", got " + matches);
        KbObtain.Route route = matches.getFirst();
        require(route.kind().equals(kind) && route.source().equals(source), "unexpected route " + route);
        return route;
    }

    private static void chance(KbObtain.Route route, double expected) {
        require(route.chance() != null && Math.abs(route.chance() - expected) < 1e-9,
                "expected chance " + expected + " but got " + route);
    }

    private static void has(KbObtain.Route route, String... snippets) {
        for (String snippet : snippets) {
            require(route.conditions().stream().anyMatch(condition -> condition.contains(snippet)),
                    "missing " + snippet + " in " + route);
        }
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void diverseKeepsEveryKind() {
        List<String> items = List.of("chest:a", "chest:b", "chest:c", "block:ore", "chest:d", "recipe:r");
        List<String> got = KbObtain.diverse(items, x -> x.substring(0, x.indexOf(':')), 4);
        if (!got.equals(List.of("chest:a", "chest:b", "block:ore", "recipe:r")))
            throw new AssertionError("diverse: " + got);
        if (!KbObtain.diverse(items, x -> x, 10).equals(items)) throw new AssertionError("diverse all");
        if (!KbObtain.diverse(items, x -> x, 0).isEmpty()) throw new AssertionError("diverse zero");
    }
}
