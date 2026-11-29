package lunchtime.ai;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Small document fixtures for --pure, with deliberately shuffled JSON fields. */
public final class KnowledgeDocsTest {
    public static void main(String[] args) throws Exception {
        Path mods = Files.createTempDirectory("lt-docs-mods-");
        Path faq = Files.createTempDirectory("lt-docs-faq-");
        Path jar = mods.resolve("tutorials.jar");
        String longPage = "Fasten the frame. ".repeat(55).strip();
        String lang = "assets/example/lang/en_us.json";
        String patchouli = "assets/example/patchouli_books/manual/en_us/entries/spindle.json";
        String modonomicon = "data/modonomicon/modonomicon/books/manual/entries/pulley.json";
        String pages = "data/modonomicon/modonomicon/books/manual/pages/pulley/";
        try {
            try (var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
                add(zip, lang, """
                        {
                          "example.ponder.spindle.text_10": "Remove the shaft.",
                          "example.ponder.spindle.text_2": "Go.",
                          "example.ponder.spindle_other.text_1": "Another scene.",
                          "example.ponder.spindle.text_9": "Stop the spindle.",
                          "example.ponder.spindle.header": "Spindle",
                          "example.ponder.spindle.text_1": "Fit the shaft."
                        }
                        """);
                add(zip, "assets/example/lang/zh_tw.json", """
                        {
                          "example.ponder.spindle.header": "主軸",
                          "example.ponder.spindle.text_1": "放入轉軸"
                        }
                        """);
                add(zip, patchouli, """
                        {
                          "pages": [
                            {"type":"patchouli:text", "text":"%s", "title":"Frame"},
                            {"type":"patchouli:text", "text":"Finish the spindle.", "title":"Finish"}
                          ],
                          "name":"Spindle Handbook",
                          "category":"example:engineering"
                        }
                        """.formatted(longPage));
                add(zip, modonomicon, """
                        {
                          "pages": [
                            {"type":"modonomicon:text", "text":{"translate":"book.example.pulley.rope"}, "title":"Hang"},
                            {"type":"modonomicon:text", "text":"Old text.", "id":"frame"},
                            {"type":"modonomicon:text", "text":{"text":"Attach ", "extra":[{"text":"the platform."}]}, "title":"Lift"}
                          ],
                          "name":"book.example.pulley.name"
                        }
                        """);
                add(zip, pages + "a.json", """
                        {"type":"modonomicon:text", "text":"Return to the ground.", "sort_number":10}
                        """);
                add(zip, pages + "b.json", """
                        {"type":"modonomicon:text", "text":"Raise the platform.", "sort_number":2}
                        """);
                add(zip, pages + "c.json", """
                        {"type":"modonomicon:text", "text":"Fasten the frame.", "id":"frame"}
                        """);
                add(zip, "assets/modonomicon/lang/zh_cn.json", """
                        {
                          "book.example.pulley.name":"Pulley Manual",
                          "book.example.pulley.rope":"Add a rope."
                        }
                        """);
            }
            var index = KnowledgeIndex.load(mods, faq);
            check(index, "Spindle", lang + "#example.ponder.spindle",
                    "Spindle\nFit the shaft.\nGo.\nStop the spindle.\nRemove the shaft.");
            check(index, "主軸", "assets/example/lang/zh_tw.json#example.ponder.spindle", "主軸\n放入轉軸");
            check(index, "Spindle Handbook", patchouli,
                    "Spindle Handbook\nFrame\n" + longPage + "\nFinish\nFinish the spindle.");
            check(index, "Pulley Manual", modonomicon,
                    "Pulley Manual\nHang\nAdd a rope.\nFasten the frame.\nLift\nAttach the platform.\n"
                            + "Raise the platform.\nReturn to the ground.");
            String scene = lang + "#example.ponder.spindle";
            if (index.doc(scene) != index.doc(scene + ".text_10")) {
                throw new AssertionError("Previous Ponder source IDs must resolve to the assembled scene");
            }
            if (!index.searchDocs("zzzz", List.of(), 6).isEmpty()) {
                throw new AssertionError("Unrelated queries must have no document hits");
            }
            if (!index.searchDocs("spindle", List.of(), 6).stream()
                    .filter(hit -> hit.key.endsWith("#example.ponder.spindle"))
                    .map(hit -> hit.key).toList().equals(List.of(lang + "#example.ponder.spindle"))) {
                throw new AssertionError("Search must return one localized copy per scene");
            }
            System.out.println("KnowledgeDocsTest ok");
        } finally {
            Files.deleteIfExists(jar);
            Files.delete(faq);
            Files.delete(mods);
        }
    }

    private static void check(KnowledgeIndex index, String query, String source, String expectedBody) {
        var matches = index.searchDocs(query, List.of(), 1);
        if (matches.isEmpty() || !source.equals(matches.getFirst().key)) {
            throw new AssertionError("Missing first result for " + query + ": " + source);
        }
        KnowledgeIndex.Chunk chunk = index.doc(matches.getFirst().key);
        if (!expectedBody.equals(chunk.body)) {
            throw new AssertionError("Incomplete or out-of-order document " + source + ": " + chunk.body);
        }
    }

    private static void add(ZipOutputStream zip, String path, String json) throws Exception {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(json.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
