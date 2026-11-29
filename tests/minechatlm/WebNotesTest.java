package minechatlm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

/** T-23: Pure Java tests for WebNotes (save, overwrite, index sort, validation, length cap, no leftover .tmp, list/read). */
public final class WebNotesTest {
    private static int fails = 0;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("web-notes-test");
        try {
            // 1. Save a note (including Chinese topic)
            JsonObject r1 = WebNotes.save(root, "farmersdelight", "cooking_pot-廚鍋",
                    "https://www.mcmod.cn/item/123.html", "1.3.4", List.of("需要熱源放在下方", "有 6 個輸入格與 1 個容器格"));
            ok("save note 1 ok", r1.get("ok").getAsBoolean());
            eq("save note 1 path", "notes/web/farmersdelight/cooking_pot-廚鍋.md", r1.get("path").getAsString());
            Path note1 = root.resolve("notes/web/farmersdelight/cooking_pot-廚鍋.md");
            ok("note 1 file exists", Files.isRegularFile(note1));
            String body1 = Files.readString(note1, StandardCharsets.UTF_8);
            ok("note 1 has title", body1.contains("# farmersdelight/cooking_pot-廚鍋"));
            ok("note 1 has url", body1.contains("- 網址：https://www.mcmod.cn/item/123.html"));
            ok("note 1 has date", body1.matches("(?s).*- 日期：\\d{4}-\\d{2}-\\d{2}.*"));
            ok("note 1 has version", body1.contains("- 模組版本：1.3.4"));
            ok("note 1 has points", body1.contains("- 需要熱源放在下方") && body1.contains("- 有 6 個輸入格與 1 個容器格"));

            // 2. Save additional notes to verify index sorting by (modid, topic)
            ok("save create mechanical_press", WebNotes.save(root, "create", "mechanical_press",
                    "https://wiki.createmod.net/press", "6.0.10", List.of("可搭配置物台或輸送帶衝壓")).get("ok").getAsBoolean());
            ok("save create basin", WebNotes.save(root, "create", "basin",
                    "https://wiki.createmod.net/basin", "6.0.10", List.of("工作盆可承接衝壓與攪拌配方")).get("ok").getAsBoolean());

            Path idxFile = root.resolve("notes/web/INDEX.md");
            ok("INDEX.md exists", Files.isRegularFile(idxFile));
            List<String> idxLines = Files.readAllLines(idxFile, StandardCharsets.UTF_8).stream()
                    .filter(l -> l.startsWith("- ")).toList();
            eq("INDEX.md entry count", 3, idxLines.size());
            ok("INDEX.md sorted entry 0 (create/basin)", idxLines.get(0).startsWith("- create/basin | ")
                    && idxLines.get(0).endsWith(" | 6.0.10 | https://wiki.createmod.net/basin"));
            ok("INDEX.md sorted entry 1 (create/mechanical_press)", idxLines.get(1).startsWith("- create/mechanical_press | ")
                    && idxLines.get(1).endsWith(" | 6.0.10 | https://wiki.createmod.net/press"));
            ok("INDEX.md sorted entry 2 (farmersdelight/cooking_pot-廚鍋)", idxLines.get(2).startsWith("- farmersdelight/cooking_pot-廚鍋 | ")
                    && idxLines.get(2).endsWith(" | 1.3.4 | https://www.mcmod.cn/item/123.html"));

            // 3. Overwrite same <modid>/<topic> (even after pre-setting an old date on disk)
            Files.writeString(note1, body1.replaceFirst("- 日期：\\d{4}-\\d{2}-\\d{2}", "- 日期：2020-01-01"), StandardCharsets.UTF_8);
            JsonObject rOverwrite = WebNotes.save(root, "farmersdelight", "cooking_pot-廚鍋",
                    "https://www.mcmod.cn/item/999.html", "1.3.5", List.of("覆寫後的新重點"));
            ok("overwrite ok", rOverwrite.get("ok").getAsBoolean());
            String bodyOver = Files.readString(note1, StandardCharsets.UTF_8);
            ok("overwrite replaces content", bodyOver.contains("覆寫後的新重點") && !bodyOver.contains("需要熱源放在下方"));
            ok("overwrite updates date from 2020-01-01", !bodyOver.contains("2020-01-01")
                    && bodyOver.contains("- 日期：" + rOverwrite.get("date").getAsString()));
            String idxOver = Files.readString(idxFile, StandardCharsets.UTF_8);
            ok("overwrite updates INDEX.md", idxOver.contains("1.3.5 | https://www.mcmod.cn/item/999.html")
                    && !idxOver.contains("1.3.4"));

            // 4. Reject invalid modid / topic / path traversal
            for (String badMod : List.of("", ".", "..", "../etc", "a/b", "a\\b", "Create", "模組", "mod space")) {
                JsonObject bad = WebNotes.save(root, badMod, "valid_topic", "https://example.com", "1.0", List.of("pt"));
                ok("reject invalid modid: '" + badMod + "'", !bad.get("ok").getAsBoolean());
            }
            for (String badTopic : List.of("", ".", "..", "../passwd", "a/b", "a\\b", "TopicUpper", "bad topic", "a..b")) {
                JsonObject bad = WebNotes.save(root, "create", badTopic, "https://example.com", "1.0", List.of("pt"));
                ok("reject invalid topic: '" + badTopic + "'", !bad.get("ok").getAsBoolean());
            }

            // 5. Points max 2000 chars cap
            String exact2000 = "甲".repeat(2000);
            ok("allow 2000 chars points", WebNotes.save(root, "create", "cap_ok",
                    "https://example.com", "1.0", List.of(exact2000)).get("ok").getAsBoolean());
            JsonObject tooLong = WebNotes.save(root, "create", "cap_exceed",
                    "https://example.com", "1.0", List.of("甲".repeat(1200), "乙".repeat(801)));
            ok("reject >2000 chars points", !tooLong.get("ok").getAsBoolean());
            ok("rejected note not created", !Files.exists(root.resolve("notes/web/create/cap_exceed.md")));

            // 6. Verify no temporary files remain anywhere under notes/
            try (var walk = Files.walk(root)) {
                List<Path> tmps = walk.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList();
                eq("no .tmp files left behind", 0, tmps.size());
            }

            // 7. Read & list notes through KbFileTools with the notes folder as a prefixed source
            List<KbFileTools.Source> notes = List.of(new KbFileTools.Source(root.resolve("notes"), "notes", "notes/"));
            JsonObject listed = KbFileTools.listFiles(notes, "notes/web/**", "");
            JsonArray files = listed.getAsJsonArray("files");
            eq("list_files notes/web/** count (4 notes + INDEX.md)", 5, files.size());
            JsonObject sampleRow = files.get(0).getAsJsonObject();
            eq("list_files modid field is notes", "notes", sampleRow.get("modid").getAsString());

            JsonObject filtered = KbFileTools.listFiles(notes, "notes/web/**", "覆寫後的新重點");
            eq("list_files contains filter on notes", 1, filtered.getAsJsonArray("files").size());

            JsonObject readIdx = KbFileTools.readFile(notes, "notes/web/INDEX.md", 0, 1200, null);
            ok("read_file notes/web/INDEX.md ok", readIdx != null && readIdx.get("ok").getAsBoolean());
            ok("read_file INDEX.md contains entries", readIdx.get("text").getAsString().contains("create/basin"));
            JsonObject srcObj = readIdx.getAsJsonArray("sources").get(0).getAsJsonObject();
            eq("read_file source modid is notes", "notes", srcObj.get("modid").getAsString());
        } finally {
            try (var walk = Files.walk(root)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
        if (fails > 0) {
            System.err.println("WebNotesTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("WebNotesTest ok");
    }

    private static void ok(String name, boolean cond) {
        System.out.println((cond ? "ok   " : "FAIL ") + name);
        if (!cond) fails++;
    }

    private static void eq(String name, Object expected, Object actual) {
        boolean match = expected == null ? actual == null : expected.equals(actual);
        System.out.println((match ? "ok   " : "FAIL ") + name + (match ? "" : " expected=" + expected + " actual=" + actual));
        if (!match) fails++;
    }
}
