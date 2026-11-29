package lunchtime.ai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipFile;

/** Exercises the live search_docs/get_doc handlers without starting Minecraft. */
public final class CreatePonderTest {
    public static void main(String[] args) throws Exception {
        Path fixture = Path.of(System.getProperty("user.home"), "lunchtime", "fixtures", "mods",
                "create-1.21.1-6.0.10.jar");
        if (!Files.isRegularFile(fixture)) {
            System.out.println("CreatePonderTest skip: " + fixture + " is missing");
            return;
        }

        Path mods = Files.createTempDirectory("lt-create-mods-");
        Path faq = Files.createTempDirectory("lt-create-faq-");
        Path jar = mods.resolve(fixture.getFileName());
        List<String> failures = new ArrayList<>();
        try {
            Files.copy(fixture, jar);
            KnowledgeBase.setIndexForTests(KnowledgeIndex.load(mods, faq));
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                checkSearch(zip, failures, "mechanical press", "mechanical_press", "en_us");
                checkSearch(zip, failures, "機械壓床", "mechanical_press", "zh_tw");
                checkSearch(zip, failures, "gearbox", "gearbox", "en_us");
                checkSearch(zip, failures, "齒輪箱", "gearbox", "zh_tw");
                checkSearch(zip, failures, "shaft", "shaft", "en_us");
                checkDoc(zip, failures, "assets/create/lang/en_us.json#create.ponder.elevator_pulley");
            }
        } finally {
            KnowledgeBase.setIndexForTests(null);
            Files.deleteIfExists(jar);
            Files.delete(faq);
            Files.delete(mods);
        }
        if (!failures.isEmpty()) throw new AssertionError(String.join("\n", failures));
        System.out.println("CreatePonderTest ok");
    }

    private static void checkSearch(ZipFile zip, List<String> failures, String query, String scene, String locale)
            throws Exception {
        JsonObject args = new JsonObject();
        args.addProperty("query", query);
        var docs = KbTools.dispatch("search_docs", args).getAsJsonArray("docs");
        List<String> sources = new ArrayList<>();
        for (var doc : docs) sources.add(doc.getAsJsonObject().get("source").getAsString());
        System.out.println(query + " -> " + sources);

        String expected = "assets/create/lang/" + locale + ".json#create.ponder." + scene;
        if (sources.isEmpty() || !expected.equals(sources.getFirst())) {
            failures.add(query + ": expected first hit " + expected);
        }
        checkDoc(zip, failures, expected);
    }

    private static void checkDoc(ZipFile zip, List<String> failures, String source) throws Exception {
        String[] parts = source.split("#", 2);
        JsonObject lang;
        try (var reader = new InputStreamReader(zip.getInputStream(zip.getEntry(parts[0])), StandardCharsets.UTF_8)) {
            lang = JsonParser.parseReader(reader).getAsJsonObject();
        }
        String header = lang.get(parts[1] + ".header").getAsString();
        List<String> expected = new ArrayList<>();
        expected.add(header);
        lang.keySet().stream()
                .filter(key -> key.startsWith(parts[1] + ".text_"))
                .sorted(java.util.Comparator.comparingInt(key -> Integer.parseInt(key.substring(key.lastIndexOf('_') + 1))))
                .forEach(key -> expected.add(lang.get(key).getAsString()));
        JsonObject args = new JsonObject();
        args.addProperty("source", source);
        JsonObject doc = KbTools.dispatch("get_doc", args).getAsJsonObject("doc");
        int lines = doc == null ? 0 : (int) doc.get("text").getAsString().lines().count();
        System.out.println(source + " -> " + lines + "/" + expected.size() + " ordered lines");
        if (doc == null || !header.equals(doc.get("title").getAsString())
                || !String.join("\n", expected).equals(doc.get("text").getAsString())) {
            failures.add("Incomplete or out-of-order scene: " + source);
        }
    }
}
