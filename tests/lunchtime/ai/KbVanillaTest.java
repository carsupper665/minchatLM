package lunchtime.ai;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

public final class KbVanillaTest {
    public static void main(String[] args) throws Exception {
        directorySource();

        Path fixture = Path.of(System.getProperty("user.home"), "lunchtime", "testenv", "client", "libraries",
                "net", "minecraft", "client", "1.21.1-20240808.144430", "client-1.21.1-20240808.144430-extra.jar");
        if (!Files.isRegularFile(fixture)) {
            System.out.println("KbVanillaTest skip real jar: " + fixture + " is missing");
            return;
        }
        require(locate(fixture).equals(fixture), "classloader locates file-backed jar");
        checkVanilla(fixture, "jar");
        try (var fs = FileSystems.newFileSystem(fixture)) {
            checkVanilla(fs.getPath("/"), "NIO");
        }
        System.out.println("KbVanillaTest ok");
    }

    private static void directorySource() throws Exception {
        Path root = Files.createTempDirectory("kb-vanilla-test-");
        try {
            Path lang = root.resolve("assets/minecraft/lang/en_us.json");
            Files.createDirectories(lang.getParent());
            Files.writeString(lang, """
                    {"item.minecraft.bread":"Bread","itemGroup.minecraft":"Building Blocks"}
                    """);
            Path stone = root.resolve("data/minecraft/loot_table/blocks/stone.json");
            Files.createDirectories(stone.getParent());
            Files.writeString(stone, "{}");
            try {
                locate(root);
                throw new AssertionError("partial source accepted");
            } catch (IOException expected) {
                // A source with only the probe file could be a mod overlay.
            }
            Path bread = root.resolve("data/minecraft/recipe/bread.json");
            Files.createDirectories(bread.getParent());
            Files.writeString(bread, """
                    {"type":"minecraft:crafting_shaped","key":{"#":{"item":"minecraft:wheat"}},
                     "result":{"id":"minecraft:bread"}}
                    """);
            require(locate(root).equals(root), "classloader locates directory root");
            KnowledgeIndex idx = new KnowledgeIndex();
            String before = KbExtractor.indexVanilla(idx, root);
            require(before.equals(KbExtractor.indexVanilla(new KnowledgeIndex(), root)), "stable fingerprint");
            Files.writeString(lang, Files.readString(lang).replace("Bread", "Toast"));
            require(!before.equals(KbExtractor.indexVanilla(new KnowledgeIndex(), root)), "content changes fingerprint");
            KnowledgeIndex.load(idx, null, null, building -> {
                require(building.recipes().size() == 1, "vanilla recipes available to pre-finish hook");
                return "hook ran";
            });
            require(idx.augmentNote.equals("hook ran"), idx.augmentNote);
            require(idx.item("minecraft:bread").modDisplay().equals("Minecraft"), "Minecraft display name");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
        System.out.println("ok   classloader directory, fallback probe, fingerprint and load hook");
    }

    private static Path locate(Path path) throws Exception {
        try (var loader = new URLClassLoader(new URL[] {path.toUri().toURL()}, null)) {
            return KbReadSource.findVanilla(loader);
        }
    }

    private static void checkVanilla(Path path, String source) throws Exception {
        KnowledgeIndex idx = new KnowledgeIndex();
        KbExtractor.indexVanilla(idx, path);
        KnowledgeIndex.load(idx, null, null, null);

        long count = idx.items().keySet().stream().filter(id -> id.startsWith("minecraft:")).count();
        require(count >= 1300 && count < 1800, "unexpected minecraft:* count: " + count);
        require(idx.modDisplay("minecraft").equals("Minecraft"), "Minecraft namespace display name");

        var diamond = item(idx, "minecraft:diamond", "Diamond");
        List<KbObtain.Route> ores = diamond.obtainRoutes.stream()
                .filter(route -> route.kind().equals("block") && (route.source().equals("minecraft:blocks/diamond_ore")
                        || route.source().equals("minecraft:blocks/deepslate_diamond_ore")))
                .toList();
        require(ores.size() == 2, "expected both diamond ore drops: " + ores);
        for (var route : ores) {
            require(hasCondition(route, "minecraft:silk_touch") && hasCondition(route, "前面的分支皆未通過")
                    && hasCondition(route, "minecraft:fortune"), "diamond ore conditions: " + route);
        }
        var ore = item(idx, "minecraft:diamond_ore", "Diamond Ore");
        List<String> features = ore.obtainRoutes.stream().filter(route -> route.kind().equals("worldgen")
                        && hasCondition(route, "minecraft:plains") && hasCondition(route, "高度 "))
                .map(KbObtain.Route::source).toList();
        require(features.contains("minecraft:ore_diamond"), "diamond ore worldgen: " + features);

        var flesh = item(idx, "minecraft:rotten_flesh", "Rotten Flesh");
        var zombie = flesh.obtainRoutes.stream()
                .filter(route -> route.kind().equals("entity") && route.source().equals("minecraft:entities/zombie"))
                .findFirst().orElseThrow();
        var bread = item(idx, "minecraft:bread", "Bread");
        var recipe = idx.recipesFor(bread.id).stream()
                .filter(r -> r.source.equals("data/minecraft/recipe/bread.json"))
                .findFirst().orElseThrow();
        require(recipe.type.equals("minecraft:crafting_shaped") && recipe.ingredients.equals(List.of("minecraft:wheat")),
                "bread recipe: " + idx.formatRecipe(recipe));
        var tags = idx.facts.tagsOf.get(diamond.id);
        require(tags != null && tags.contains("minecraft:beacon_payment_items"), "vanilla diamond tag: " + tags);
        require(idx.item("minecraft:bundle_fullness") == null, "lang suffixes are excluded from the item index");
        item(idx, "minecraft:wheat", "Wheat");
        require(idx.recipesFor("minecraft:bundle").isEmpty(), "experimental recipes stay out of the vanilla index");

        System.out.printf("%s: %,d minecraft:* entries%n", source, count);
        System.out.println("  diamond: " + ores);
        System.out.println("  diamond_ore worldgen: " + features);
        System.out.println("  rotten_flesh: " + zombie);
        System.out.println("  bread: " + idx.formatRecipe(recipe));
    }

    private static KnowledgeIndex.ItemInfo item(KnowledgeIndex idx, String id, String english) {
        var info = idx.item(id);
        require(info != null && english.equals(info.en) && info.modDisplay().equals("Minecraft"),
                "expected " + id + " with its vanilla English name and Minecraft mod name");
        return info;
    }

    private static boolean hasCondition(KbObtain.Route route, String fragment) {
        return route.conditions().stream().anyMatch(condition -> condition.contains(fragment));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
