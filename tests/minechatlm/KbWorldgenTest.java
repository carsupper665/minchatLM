package minechatlm;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class KbWorldgenTest {
    public static void main(String[] args) {
        indexAndRemoveFeatures();
        followOneSelectorLayer();
        summarizeManyBiomes();
        indexVanillaDiamondOre();
        System.out.println("KbWorldgenTest ok");
    }

    private static void indexAndRemoveFeatures() {
        var idx = new KnowledgeIndex();
        var gem = item(idx, "test:gem_ore");
        var plant = item(idx, "test:plant");
        var ignored = item(idx, "test:ignored");
        add(idx, "worldgen/biome/forest", """
                {"features":[["test:ore","test:unsupported"]]}
                """);
        add(idx, "worldgen/biome/plains", """
                {"features":[[],["test:ore"]]}
                """);
        add(idx, "tags/worldgen/biome/habitats", """
                {"values":["test:forest","test:plains"]}
                """);
        add(idx, "tags/worldgen/biome/patch_habitats", """
                {"replace":true,"values":["test:plains"]}
                """);
        add(idx, "tags/worldgen/biome/patch_habitats", """
                {"values":["test:forest"]}
                """);
        add(idx, "tags/worldgen/placed_feature/ores", """
                {"values":["#test:inner_ores"]}
                """);
        add(idx, "tags/worldgen/placed_feature/inner_ores", """
                {"values":[{"id":"test:ore","required":false}]}
                """);
        add(idx, "neoforge/biome_modifier/remove", """
                {"type":"neoforge:remove_features","biomes":"#test:habitats","features":"#test:ores","steps":"raw_generation"}
                """);
        add(idx, "neoforge/biome_modifier/add", """
                {"type":"neoforge:add_features","biomes":"#test:habitats","features":"#test:ores","step":"raw_generation"}
                """);
        add(idx, "neoforge/biome_modifier/patch", """
                {"type":"neoforge:add_features","biomes":"#test:patch_habitats","features":["test:patch"],"step":"vegetal_decoration"}
                """);
        add(idx, "worldgen/placed_feature/ore", """
                {"feature":"test:ore","placement":[{"type":"minecraft:height_range","height":{
                    "type":"minecraft:uniform","min_inclusive":{"absolute":-64},"max_inclusive":{"absolute":16}}}]}
                """);
        add(idx, "worldgen/configured_feature/ore", """
                {"type":"minecraft:scattered_ore","config":{"targets":[{"state":{"Name":"test:gem_ore"}}]}}
                """);
        add(idx, "worldgen/placed_feature/patch", """
                {"feature":{"type":"minecraft:random_patch","config":{"feature":"test:plant"}},"placement":[]}
                """);
        add(idx, "worldgen/placed_feature/plant", """
                {"feature":{"type":"minecraft:simple_block","config":{"to_place":{
                    "type":"minecraft:simple_state_provider","state":{"Name":"test:plant"}}}},"placement":[]}
                """);
        add(idx, "worldgen/placed_feature/unsupported", """
                {"feature":{"type":"minecraft:block_column","config":{"state":{"Name":"test:ignored"}}},"placement":[]}
                """);
        idx.finish();
        check(gem.loot.size() == 1, "one ore route");
        var route = gem.loot.getFirst();
        check(route.kind.equals("worldgen") && route.random && route.source.equals("test:ore") && route.table.isEmpty(),
                "shared route format with a placed feature ID");
        check(route.conditions.equals(List.of("Y -64～16", "生態域：test:plains")),
                "raw_generation removal applies to added and built-in occurrences, with the lakes step retained");
        check(plant.loot.size() == 1 && plant.loot.getFirst().source.equals("test:patch")
                        && plant.loot.getFirst().conditions.equals(List.of("生態域：test:plains")),
                "modifier-only route through a random patch respects the higher-priority replacement biome tag");
        check(ignored.loot.isEmpty(), "unsupported block_column is skipped");
        idx.finish();
        add(idx, "worldgen/biome/after_finish", """
                {"features":[["test:ore"]]}
                """);
        idx.finish();
        check(gem.loot.size() == 1 && plant.loot.size() == 1, "finishing drains temporary worldgen data");

        // Tags must be drained too: a later modifier naming the old tag finds no biomes.
        var late = item(idx, "test:late_ore");
        add(idx, "neoforge/biome_modifier/late", """
                {"type":"neoforge:add_features","biomes":"#test:habitats","features":"test:late","step":"underground_ores"}
                """);
        add(idx, "worldgen/placed_feature/late", """
                {"feature":{"type":"minecraft:ore","config":{"targets":[{"state":{"Name":"test:late_ore"}}]}},"placement":[]}
                """);
        idx.finish();
        check(late.loot.isEmpty(), "finishing drains worldgen tags");
    }

    private static void summarizeManyBiomes() {
        var idx = new KnowledgeIndex();
        var five = item(idx, "test:five_ore");
        var six = item(idx, "test:six_ore");
        add(idx, "neoforge/biome_modifier/five", """
                {"type":"neoforge:add_features","biomes":["test:b1","test:b2","test:b3","test:b4","test:b5"],
                 "features":"test:five","step":"underground_ores"}
                """);
        add(idx, "neoforge/biome_modifier/six", """
                {"type":"neoforge:add_features","biomes":["test:b1","test:b2","test:b3","test:b4","test:b5","test:b6"],
                 "features":"test:six","step":"underground_ores"}
                """);
        for (String name : List.of("five", "six"))
            add(idx, "worldgen/placed_feature/" + name, """
                    {"feature":{"type":"minecraft:ore","config":{"targets":[{"state":{"Name":"test:%s_ore"}}]}},"placement":[]}
                    """.formatted(name));
        idx.finish();
        var fiveNote = five.loot.getFirst().conditions.stream().filter(n -> n.contains("生態域")).findFirst().orElse("");
        check(List.of("test:b1", "test:b2", "test:b3", "test:b4", "test:b5").stream().allMatch(fiveNote::contains),
                "exactly five biomes are listed by name: " + fiveNote);
        var sixNote = six.loot.getFirst().conditions.stream().filter(n -> n.contains("生態域")).findFirst().orElse("");
        check(sixNote.contains("6 個生態域") && !sixNote.contains("test:b1"), "six biomes are summarized: " + sixNote);
    }

    private static void followOneSelectorLayer() {
        var idx = new KnowledgeIndex();
        var gem = item(idx, "test:gem");
        var fallback = item(idx, "test:fallback");
        var nested = item(idx, "test:nested");
        var unreachable = item(idx, "test:unreachable");
        add(idx, "worldgen/biome/plains", """
                {"features":[["test:selector","test:gem","test:guaranteed"]]}
                """);
        add(idx, "neoforge/biome_modifier/remove", """
                {"type":"neoforge:remove_features","biomes":["test:plains"],"features":"test:gem"}
                """);
        add(idx, "worldgen/placed_feature/selector", """
                {"feature":"test:selector","placement":[
                    {"type":"minecraft:height_range","height":{"type":"minecraft:weighted_list"}}]}
                """);
        add(idx, "worldgen/configured_feature/selector", """
                {"type":"minecraft:random_selector","config":{
                    "features":[{"feature":"test:unreachable","chance":0},{"feature":"test:gem","chance":0.4},
                                {"feature":"test:patch","chance":0.2}],
                    "default":{"feature":{"type":"minecraft:simple_block","config":{"to_place":{
                        "type":"minecraft:simple_state_provider","state":{"Name":"test:fallback"}}}},"placement":[]}}}
                """);
        add(idx, "worldgen/placed_feature/gem", """
                {"feature":{"type":"minecraft:ore","config":{"targets":[{"state":{"Name":"test:gem"}}]}},"placement":[]}
                """);
        add(idx, "worldgen/placed_feature/guaranteed", """
                {"feature":{"type":"minecraft:random_selector","config":{
                    "features":[{"feature":"test:patch","chance":1}],"default":"test:unreachable"}},"placement":[]}
                """);
        add(idx, "worldgen/placed_feature/unreachable", """
                {"feature":{"type":"minecraft:ore","config":{"targets":[{"state":{"Name":"test:unreachable"}}]}},"placement":[]}
                """);
        add(idx, "worldgen/placed_feature/patch", """
                {"feature":{"type":"minecraft:random_patch","config":{"feature":{"feature":{
                    "type":"minecraft:simple_block","config":{"to_place":{
                        "type":"minecraft:simple_state_provider","state":{"Name":"test:nested"}}}},"placement":[]}}},"placement":[]}
                """);
        idx.finish();
        check(gem.loot.size() == 1 && gem.loot.getFirst().source.equals("test:selector"),
                "omitted removal steps remove the direct route and preserve the selector's reference");
        check(gem.loot.getFirst().conditions.contains("高度規則：minecraft:weighted_list"),
                "complex heights use the provider name");
        check(fallback.loot.size() == 1 && fallback.loot.getFirst().source.equals("test:selector"),
                "selector follows the inline fallback");
        check(nested.loot.isEmpty(), "nested selector to patch is beyond the one-layer limit");
        check(unreachable.loot.isEmpty(), "zero-chance choice and fallback after a guaranteed choice are skipped");
    }

    private static void indexVanillaDiamondOre() {
        String testenv = System.getenv("MINE_CHAT_LM_TESTENV");
        Path root = Path.of(System.getProperty("minechatlm.root", "."));
        Path env = testenv == null || testenv.isBlank() ? root.resolve("../testenv") : Path.of(testenv);
        Path jar = env.resolve("client/libraries/net/minecraft/client/1.21.1-20240808.144430/"
                + "client-1.21.1-20240808.144430-extra.jar");
        if (!Files.isRegularFile(jar)) {
            System.out.println("Skipping installed Minecraft worldgen fixture: " + jar);
            return;
        }
        var idx = KnowledgeIndex.load(null, null, List.of(jar), null, null);
        var diamond = idx.item("minecraft:diamond_ore");
        check(diamond != null && diamond.loot.stream().anyMatch(route ->
                        route.kind.equals("worldgen") && route.source.equals("minecraft:ore_diamond") && route.random
                                && route.conditions.contains("Y -64～16")
                                && route.conditions.stream().anyMatch(note -> note.matches("主世界 [0-9]+ 個生態域"))),
                "vanilla diamond ore has a height range and compact biome summary");
        var coal = idx.item("minecraft:coal_ore");
        check(coal != null && coal.loot.stream().anyMatch(route ->
                        route.source.equals("minecraft:ore_coal_upper") && route.conditions.contains("Y 136～319")),
                "below_top anchors convert against the overworld top (Y 319)");
    }

    private static KnowledgeIndex.ItemInfo item(KnowledgeIndex idx, String id) {
        var info = new KnowledgeIndex.ItemInfo(id);
        idx.items().put(id, info);
        return info;
    }

    private static void add(KnowledgeIndex idx, String path, String json) {
        idx.facts.indexEntry("data/test/" + path + ".json", new ByteArrayInputStream(json.getBytes(UTF_8)));
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
