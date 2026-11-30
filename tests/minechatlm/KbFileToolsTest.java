package minechatlm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class KbFileToolsTest {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("kb-files");
        Path first = dir.resolve("first.jar");
        Path second = dir.resolve("second.jar");
        String path = "data/example/recipe/shapes.json";
        String body = "齒輪😀\"\\\n".repeat(30);
        try {
            try (var zip = new ZipOutputStream(Files.newOutputStream(first))) {
                entry(zip, path, body);
                entry(zip, "data/example/recipe/nested/shapes.json", body);
                entry(zip, "data/example/recipe/shapes.bin", body);
                entry(zip, "example/machine/TrashBlock.class", "class bytes");
                for (int i = 0; i < 201; i++) entry(zip, "assets/example/" + i + ".txt", "example");
            }
            try (var zip = new ZipOutputStream(Files.newOutputStream(second))) {
                entry(zip, path, "other copy");
            }
            var sources = List.of(source(first, "example"), source(second, "other"));
            check(files(sources, "data/*/recipe/*.json", "").size() == 2, "single star stays in its segment");
            check(files(sources, "data/*/recipe/**.json", "").size() == 3, "double star crosses segments");
            check(files(sources, "data/**", "齒輪").size() == 2, "contains skips binary and nonmatching content");
            var classes = files(sources, "**/*Trash*.class", "");
            check(classes.size() == 1 && classes.get(0).getAsJsonObject().get("path").getAsString()
                    .equals("example/machine/TrashBlock.class"), "class glob lists the matching jar path");
            check(files(sources, "**/*Trash*.class", "class bytes").isEmpty(), "contains skips class files");
            var capped = KbFileTools.listFiles(sources, "assets/**", "");
            check(capped.getAsJsonArray("files").size() == 200 && capped.get("total").getAsInt() == 201
                    && capped.get("truncated").getAsBoolean(), "listing cap and exact total");
            check(!KbFileTools.readFile(sources, "data/example/recipe/shapes.bin", 0, 30, null)
                    .get("ok").getAsBoolean(), "binary file cannot be read as text");
            check(KbFileTools.readFile(sources, path, 0, 1200, () -> new java.io.ByteArrayInputStream(
                    "live copy".getBytes(UTF_8))).get("text").getAsString().equals("live copy"), "live text is preferred");
            checkPages(sources, path, body, 30, 2);
        } finally {
            Files.deleteIfExists(first);
            Files.deleteIfExists(second);
            Files.delete(dir);
        }

        String testenv = System.getenv("MINE_CHAT_LM_TESTENV");
        Path lunchtime = Path.of(System.getProperty("user.home"), "lunchtime");
        Path minecraft = (testenv == null || testenv.isBlank() ? lunchtime.resolve("testenv") : Path.of(testenv))
                .resolve("client/libraries/net/minecraft/client/1.21.1-20240808.144430/"
                        + "client-1.21.1-20240808.144430-extra.jar");
        if (Files.isRegularFile(minecraft)) {
            var sources = List.of(source(minecraft, "minecraft"));
            String enchantments = "data/minecraft/enchantment/*.json";
            check(files(sources, enchantments, "").size() == 42, "42 vanilla enchantments");
            check(files(sources, enchantments, "minecraft:repair_with_xp").size() == 1, "vanilla contains filter");
            String mending = "data/minecraft/enchantment/mending.json";
            var full = KbFileTools.readFile(sources, mending, 0, 1200, null);
            check(full.get("text").getAsString().contains("minecraft:repair_with_xp"), "vanilla resource content");
            checkPages(sources, mending, full.get("text").getAsString(), 30, 1);
        } else {
            System.out.println("Skipping Minecraft file fixture: " + minecraft);
        }
        Path create = lunchtime.resolve("fixtures/mods/create-1.21.1-6.0.10.jar");
        if (Files.isRegularFile(create)) {
            check(!files(List.of(source(create, "create")), "data/create/recipe/**.json", "create:pressing").isEmpty(),
                    "Create pressing recipes");
        } else {
            System.out.println("Skipping Create file fixture: " + create);
        }
    }

    private static KbFileTools.Source source(Path path, String modid) {
        return new KbFileTools.Source(path, modid);
    }

    private static com.google.gson.JsonArray files(List<KbFileTools.Source> sources, String glob, String contains)
            throws Exception {
        return KbFileTools.listFiles(sources, glob, contains).getAsJsonArray("files");
    }

    private static void checkPages(List<KbFileTools.Source> sources, String path, String expected, int cap, int count)
            throws Exception {
        StringBuilder combined = new StringBuilder();
        int offset = 0;
        while (true) {
            var result = KbFileTools.readFile(sources, path, offset, cap, null);
            check(result.getAsJsonArray("sources").size() == count, "all sources are returned");
            check(!result.has("effective_pack"), "archive-only reads have no effective pack");
            String page = result.get("text").getAsString();
            check(Tokens.estimate(result.get("text").toString()) <= cap, "page respects token cap");
            combined.append(page);
            if (!result.has("next_offset")) break;
            int next = result.get("next_offset").getAsInt();
            if (next <= offset || next != offset + page.codePointCount(0, page.length())) {
                throw new AssertionError("invalid next_offset: " + next);
            }
            offset = next;
        }
        check(offset > 0 && expected.contentEquals(combined), "all pages join exactly");
    }

    private static void entry(ZipOutputStream zip, String path, String body) throws Exception {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(body.getBytes(UTF_8));
        zip.closeEntry();
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        System.out.println("ok   " + description);
    }
}
