package minechatlm;

import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class KbObtainToolTest {
    public static void main(String[] args) {
        String testenv = System.getenv("MINE_CHAT_LM_TESTENV");
        Path root = testenv == null || testenv.isBlank()
                ? Path.of(System.getProperty("minechatlm.root", "."), "..", "testenv") : Path.of(testenv);
        Path jar = root.resolve("client/libraries/net/minecraft/client/1.21.1-20240808.144430/"
                + "client-1.21.1-20240808.144430-extra.jar");
        if (!Files.isRegularFile(jar)) {
            System.out.println("Skipping installed Minecraft fixture: " + jar);
            return;
        }
        var idx = KnowledgeBase.index();
        idx.indexJar(jar);
        idx.finish();

        JsonObject diamond = KbTools.getItem("minecraft:diamond");
        check(diamond.getAsJsonArray("recipes").size() == 3 && diamond.getAsJsonArray("usages").size() == 3,
                "diamond keeps the main branch's three recipes and three usages");
        JsonObject wool = KbTools.getItem("minecraft:white_wool");
        check(idx.recipesFor("minecraft:white_wool").size() >= 2 && idx.usagesFor("minecraft:white_wool").size() > 3,
                "white wool has multiple recipes and many usages");
        check(findTable(wool, "minecraft:blocks/white_wool") != null, "white wool keeps its block route");

        Set<String> firstTables = new HashSet<>();
        for (int i = 0; i < 2; i++) {
            var row = diamond.getAsJsonArray("obtain").get(i).getAsJsonObject();
            firstTables.add(row.get("table").getAsString());
            check(row.get("kind").getAsString().equals("block") && !row.get("random").getAsBoolean(), "diamond ore is nonrandom");
            check(conditions(row).containsAll(List.of("不可用絲綢之觸", "時運加成")), "diamond ore conditions");
        }
        check(firstTables.equals(Set.of("minecraft:blocks/diamond_ore", "minecraft:blocks/deepslate_diamond_ore")),
                "the first two routes are diamond ores");
        check(diamond.get("obtain_hint").getAsString().contains("loot_chances(table=...)"), "probability hint");
        check(diamond.getAsJsonArray("obtain").asList().stream()
                .anyMatch(el -> el.getAsJsonObject().get("kind").getAsString().equals("recipe")), "recipe route preserved");
        check(Tokens.estimate(diamond.get("obtain").toString()) <= 450, "separate obtain token budget");
        check(diamond.getAsJsonArray("obtain").asList().stream()
                .filter(el -> el.getAsJsonObject().get("kind").getAsString().equals("chest")).count() <= 4,
                "chests do not fill the obtain list");

        JsonObject rottenFlesh = KbTools.getItem("minecraft:rotten_flesh");
        JsonObject zombie = findTable(rottenFlesh, "minecraft:entities/zombie");
        check(zombie != null && "entity".equals(zombie.get("kind").getAsString()) && zombie.get("random").getAsBoolean()
                        && conditions(zombie).contains("掠奪加成"),
                "zombie rotten flesh drops at 0–2 and has looting: " + rottenFlesh.get("obtain"));

        for (var example : List.of(List.of("minecraft:flint", "minecraft:blocks/gravel"),
                List.of("minecraft:oak_sapling", "minecraft:blocks/oak_leaves"))) {
            JsonObject row = findTable(KbTools.getItem(example.get(0)), example.get(1));
            check(row != null && row.get("random").getAsBoolean() && conditions(row).contains("機率隨時運提升"),
                    "fortune-dependent vanilla drop from " + example.get(1));
        }
        var gravel = KbTools.getItem("minecraft:gravel").getAsJsonArray("obtain");
        check(gravel.asList().stream().map(el -> el.getAsJsonObject()).anyMatch(row -> row.has("random")
                        && row.get("random").getAsBoolean() && conditions(row).contains("時運機率判定未通過")),
                "gravel's fallback depends on the failed fortune roll");
        JsonObject seeds = KbTools.getItem("minecraft:wheat_seeds");
        check(seeds.getAsJsonArray("obtain").asList().stream().map(el -> el.getAsJsonObject())
                .anyMatch(row -> row.has("table") && row.get("table").getAsString().equals("minecraft:blocks/wheat")
                        && conditions(row).contains("作物未成熟")), "immature wheat gives seeds");

        int emptyWithLoot = 0;
        for (var info : idx.items().values()) {
            JsonObject item = KbTools.getItem(info.id);
            if (item.has("obtain") && !info.loot.isEmpty() && item.getAsJsonArray("obtain").isEmpty()) emptyWithLoot++;
        }
        check(emptyWithLoot == 0, emptyWithLoot + " items with drops have an empty obtain list");
        check(diamond.has("obtain_more") && diamond.get("obtain_more").getAsString().contains("contains=\"minecraft:diamond\""),
                "an overview that hides routes says how to search for the rest");
        System.out.println("KbObtainToolTest ok");
    }

    private static JsonObject findTable(JsonObject item, String table) {
        return item.getAsJsonArray("obtain").asList().stream().map(el -> el.getAsJsonObject())
                .filter(row -> row.has("table") && table.equals(row.get("table").getAsString())).findFirst().orElse(null);
    }

    private static List<String> conditions(JsonObject row) {
        return row.has("conditions")
                ? row.getAsJsonArray("conditions").asList().stream().map(el -> el.getAsString()).toList() : List.of();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
