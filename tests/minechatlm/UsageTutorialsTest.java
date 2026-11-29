package minechatlm;

import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipFile;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class UsageTutorialsTest {
    public static void main(String[] args) throws Exception {
        ponderOrder();
        books();
        pagination();
        createFixture();
        System.out.println("UsageTutorialsTest ok");
    }

    private static void ponderOrder() {
        var idx = index(Map.of(
                "assets/demo/lang/en_us.json", """
                        {
                          "demo.ponder.widget.text_10": "The tenth step",
                          "demo.ponder.widget.text_9": "The ninth step",
                          "demo.ponder.widget.header": "Widget tutorial",
                          "demo.ponder.widget.text_1": "Go"
                        }
                        """), Map.of(
                "assets/demo/lang/zh_tw.json", """
                        {"demo.ponder.widget.header": "操作指南", "demo.ponder.widget.text_1": "開始"}
                        """));
        var scenes = idx.docs().stream().filter(c -> c.kind.equals("ponder")).toList();
        eq(1, scenes.size());
        eq("操作指南\n開始\nThe ninth step\nThe tenth step", scenes.getFirst().body);
        eq(scenes.getFirst().source, idx.searchDocs("widget", List.of(), 1).getFirst().key);
    }

    private static void books() {
        var idx = index(Map.of(
                "assets/demo/patchouli_books/guide/en_us/entries/intro.json", """
                        {"name": "Unlocalized entry", "pages": ["This entry has a Chinese counterpart."]}
                        """,
                "assets/demo/patchouli_books/guide/zh_tw/entries/intro.json", """
                        {"name": "guide.name", "pages": [
                          {"type": "patchouli:text", "text": "guide.one"},
                          {"type": "patchouli:text", "title": "第二頁", "text": "guide.two"},
                          "最後一頁"
                        ]}
                        """,
                "data/demo/modonomicon/books/guide/entries/recipes/intro.json", """
                        {"name": "guide.name", "pages": [
                          {"id": "intro", "type": "modonomicon:text", "text": "Replaced page"},
                          {"type": "modonomicon:text", "text": {"text": "最後", "extra": [{"translate": "guide.two"}]}}
                        ]}
                        """), Map.of(
                "data/demo/modonomicon/books/guide/pages/recipes/intro/replace.json", """
                        {"id": "intro", "type": "modonomicon:text", "text": {"translate": "guide.one"}}
                        """,
                "data/demo/modonomicon/books/guide/pages/recipes/intro/a.json", """
                        {"type": "modonomicon:text", "sort_number": 10, "text": "第十"}
                        """,
                "data/demo/modonomicon/books/guide/pages/recipes/intro/z.json", """
                        {"type": "modonomicon:entity", "sort_number": 9, "name": "guide.name", "text": "第九 <t>guide.name</t>"}
                        """,
                "assets/demo/lang/en_us.json", """
                        {"guide.name": "Handbook", "guide.one": "English opener", "guide.two": "English ending"}
                        """,
                "assets/demo/lang/zh_cn.json", """
                        {"guide.one": "简体开头"}
                        """,
                "assets/demo/lang/zh_tw.json", """
                        {"guide.name": "手冊"}
                        """));
        eq(2, idx.docs().size());
        var patchouli = idx.doc("assets/demo/patchouli_books/guide/zh_tw/entries/intro.json");
        eq("手冊", patchouli.title);
        eq("简体开头\n第二頁\nEnglish ending\n最後一頁", patchouli.body);
        var modonomicon = idx.doc("data/demo/modonomicon/books/guide/entries/recipes/intro.json");
        eq("手冊", modonomicon.title);
        eq("简体开头\n最後English ending\n手冊\n第九 手冊\n第十", modonomicon.body);
    }

    private static void pagination() {
        var doc = new KnowledgeIndex.Chunk();
        doc.source = "faq/test.md";
        doc.title = "操作指南";
        doc.body = "第一段\n\t\uD83D\uDD27 \"Usage\"\n".repeat(500);
        int offset = 0;
        int pages = 0;
        StringBuilder combined = new StringBuilder();
        while (true) {
            var response = KnowledgeIndex.docPage(doc, offset, 1200);
            if (Tokens.estimate(response.toString()) > 1200) throw new AssertionError("Page exceeds token budget");
            eq(doc.source, response.getAsJsonObject("doc").get("source").getAsString());
            String text = response.getAsJsonObject("doc").get("text").getAsString();
            combined.append(text);
            pages++;
            if (!response.has("next_offset")) break;
            int next = response.get("next_offset").getAsInt();
            if (next <= offset) throw new AssertionError("Page did not advance");
            eq(offset + text.codePointCount(0, text.length()), next);
            offset = next;
        }
        if (pages <= 1) throw new AssertionError("Expected more than one page");
        eq(doc.body, combined.toString());

        doc.source = "s";
        doc.title = "";
        doc.body = "文".repeat(1180);
        var fits = KnowledgeIndex.docPage(doc, 0, 1200);
        eq(false, fits.has("next_offset"));
        eq(doc.body, fits.getAsJsonObject("doc").get("text").getAsString());
    }

    private static void createFixture() throws Exception {
        Path jar = Path.of(System.getProperty("user.home"), "lunchtime/fixtures/mods/create-1.21.1-6.0.10.jar");
        if (!Files.isRegularFile(jar)) {
            System.out.println("SKIP Create fixture (missing " + jar + ")");
            return;
        }
        var idx = KnowledgeIndex.load(jar.getParent(), null);
        try (var zip = new ZipFile(jar.toFile())) {
            String langPath = "assets/create/lang/zh_tw.json";
            var lang = JsonParser.parseString(new String(zip.getInputStream(zip.getEntry(langPath)).readAllBytes(), UTF_8))
                    .getAsJsonObject();
            String[][] queries = {
                {"mechanical press", "mechanical_press"}, {"機械壓床", "mechanical_press"},
                {"gearbox", "gearbox"}, {"齒輪箱", "gearbox"}, {"shaft", "shaft"}
            };
            for (String[] query : queries) {
                String key = "create.ponder." + query[1];
                String source = langPath + "#" + key;
                var hits = idx.searchDocs(query[0], List.of(), 6);
                eq(source, hits.getFirst().key);
                eq(1L, hits.stream().filter(hit -> hit.key.equals(source)).count());
                var expected = new ArrayList<String>();
                expected.add(lang.get(key + ".header").getAsString());
                var steps = new TreeMap<Integer, String>();
                lang.entrySet().forEach(entry -> {
                    String prefix = key + ".text_";
                    if (entry.getKey().startsWith(prefix)) {
                        steps.put(Integer.parseInt(entry.getKey().substring(prefix.length())), entry.getValue().getAsString());
                    }
                });
                expected.addAll(steps.values());
                var page = KnowledgeIndex.docPage(idx.doc(source), 0, 1200);
                eq(String.join("\n", expected), page.getAsJsonObject("doc").get("text").getAsString());
                eq(false, page.has("next_offset"));
                System.out.println("ok   Create " + query[0] + " -> " + key);
            }
        }
    }

    @SafeVarargs
    private static KnowledgeIndex index(Map<String, String>... resources) {
        var idx = new KnowledgeIndex();
        for (var resource : resources) {
            KbExtractor.indexResources(idx, consumer -> resource.forEach((path, json) ->
                    consumer.accept(path, () -> new ByteArrayInputStream(json.getBytes(UTF_8)))));
        }
        idx.finish();
        return idx;
    }

    private static void eq(Object expected, Object actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
