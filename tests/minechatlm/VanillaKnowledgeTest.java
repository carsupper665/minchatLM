package minechatlm;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class VanillaKnowledgeTest {
    private static final String STONE = "data/minecraft/loot_table/blocks/stone.json";
    private static final String NEOFORGE = "data/neoforge/data_maps/item/furnace_fuels.json";

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("kb-vanilla");
        try {
            Path root = Files.createDirectory(temp.resolve("builtin"));
            write(root, STONE, """
                    {"type":"minecraft:block","pools":[{"entries":[{"type":"minecraft:item","name":"minecraft:cobblestone"}]}]}
                    """);
            write(root, "assets/minecraft/lang/en_us.json",
                    """
                    {"block.minecraft.cobblestone":"Cobblestone"}
                    """);
            String recipe = "data/minecraft/recipe/cobblestone.json";
            write(root, recipe, """
                    {"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:gravel"}],
                     "result":{"id":"minecraft:cobblestone"}}
                    """);
            Path mods = Files.createDirectory(temp.resolve("mods"));
            try (var jar = new ZipOutputStream(Files.newOutputStream(mods.resolve("override.jar")))) {
                jar.putNextEntry(new ZipEntry(recipe));
                jar.write("""
                        {"type":"minecraft:crafting_shapeless","ingredients":[{"tag":"c:stones"}],
                         "result":{"id":"minecraft:cobblestone"}}
                        """.getBytes(UTF_8));
            }
            try (URLClassLoader loader = loader(root)) {
                Path source = KbResources.locate(loader, STONE);
                check(root.equals(source), "classloader locates an exploded resource root");
                check(KbResources.locate(loader, NEOFORGE) == null, "missing marker has no source");
                var synced = new KnowledgeIndex.RecipeInfo();
                synced.result = "minecraft:cobblestone";
                synced.ingredients.add("minecraft:stone");
                KnowledgeIndex idx = KnowledgeIndex.load(mods, null, List.of(source), null,
                        index -> index.mergeSyncedRecipes(Map.of("minecraft:cobblestone", synced)).toString());
                var cobblestone = idx.item("minecraft:cobblestone");
                check(cobblestone != null && "Cobblestone".equals(cobblestone.en), "English name from the root");
                check("Minecraft".equals(cobblestone.modDisplay()), "Minecraft display name");
                check(cobblestone.loot.stream().anyMatch(ref -> "minecraft:blocks/stone".equals(ref.source)),
                        "block drop from the root");
                var recipes = idx.recipesFor(cobblestone.id);
                check(recipes.size() == 1 && recipes.getFirst().ingredients.contains("#c:stones"),
                        "synced recipe merge keeps the mod override");
            }
        } finally {
            deleteTempTree(temp);
        }
        testInstalledJars();
    }

    private static void testInstalledJars() throws Exception {
        String testenv = System.getenv("MINE_CHAT_LM_TESTENV");
        Path libraries = (testenv == null || testenv.isBlank()
                ? Path.of(System.getProperty("user.home"), "lunchtime", "testenv")
                : Path.of(testenv)).resolve("client/libraries");
        Path minecraftJar = libraries.resolve("net/minecraft/client/1.21.1-20240808.144430/"
                + "client-1.21.1-20240808.144430-extra.jar");
        Path neoForgeJar = libraries.resolve("net/neoforged/neoforge/21.1.266/neoforge-21.1.266-universal.jar");
        if (!Files.isRegularFile(minecraftJar)) {
            System.out.println("Skipping installed Minecraft fixture: " + minecraftJar);
            return;
        }
        try (URLClassLoader loader = loader(minecraftJar, neoForgeJar)) {
            List<Path> sources = new ArrayList<>();
            Path minecraft = KbResources.locate(loader, STONE);
            check(minecraftJar.toAbsolutePath().equals(minecraft), "classloader locates the Minecraft jar");
            sources.add(minecraft);
            if (Files.isRegularFile(neoForgeJar)) {
                Path neoForge = KbResources.locate(loader, NEOFORGE);
                check(neoForgeJar.toAbsolutePath().equals(neoForge), "classloader locates the NeoForge jar");
                sources.addFirst(neoForge);
            } else {
                System.out.println("Skipping installed NeoForge fixture: " + neoForgeJar);
            }
            KnowledgeIndex idx = KnowledgeIndex.load(null, null, sources, null, null);
            long vanillaItems = idx.items().keySet().stream().filter(id -> id.startsWith("minecraft:")).count();
            check(vanillaItems >= 1300, "Minecraft entries: " + vanillaItems);
            var diamond = idx.item("minecraft:diamond");
            check(diamond != null && "Diamond".equals(diamond.en) && diamond.zh.isBlank(), "English fallback");
            check(diamond.loot.stream().anyMatch(ref -> "minecraft:blocks/diamond_ore".equals(ref.source)),
                    "diamond ore drops diamond");
            check(idx.item("minecraft:bread") != null && !idx.recipesFor("minecraft:bread").isEmpty(),
                    "bread has a recipe");
            if (sources.size() == 2) {
                check(idx.item("minecraft:iron_ingot").tags.contains("c:ingots"), "NeoForge c:ingots tag");
                check("NeoForge".equals(idx.modDisplay("neoforge")), "NeoForge display name");
            }
            System.out.println("VanillaKnowledgeTest indexed " + vanillaItems + " minecraft:* entries");
        }
    }

    private static URLClassLoader loader(Path... roots) throws Exception {
        URL[] urls = new URL[roots.length];
        for (int i = 0; i < urls.length; i++) urls[i] = roots[i].toUri().toURL();
        return new URLClassLoader(urls, null);
    }

    private static void write(Path root, String name, String content) throws Exception {
        Path file = root.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void deleteTempTree(Path temp) throws Exception {
        try (var paths = Files.walk(temp)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }
}
