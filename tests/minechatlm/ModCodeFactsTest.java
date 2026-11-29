package minechatlm;

import com.google.gson.JsonPrimitive;

import java.util.List;
import java.util.Set;

public final class ModCodeFactsTest {
    static class Slot {}
    static class Bin {
        List<Slot> slots;
        Bin self;
        String unrelated = "Lexample/Other;";
        boolean add(Slot slot, int count) { return slots.add(slot); }
    }

    public static void main(String[] args) throws Exception {
        var names = List.of("demo.TrashMenu", "demo.TrashBlock", "demo.Pot");
        check(ModCodeFacts.search(names, " TRASH ").equals(List.of("demo.TrashBlock", "demo.TrashMenu")));
        check(ModCodeFacts.search(names, "absent").isEmpty());
        String text = "中文abc😀def".repeat(5);
        for (int cap = 1; cap <= Tokens.estimate(text); cap++) {
            String cut = ModCodeFacts.truncate(text, cap);
            check(Tokens.estimate(cut) <= cap);
            check(text.equals(cut) || (cut.endsWith("…") && cut.codePoints().noneMatch(c -> c >= 0xd800 && c <= 0xdfff)));
        }
        String bin = Bin.class.getName(), slot = Slot.class.getName();
        try (var in = Bin.class.getResourceAsStream("ModCodeFactsTest$Bin.class")) {
            byte[] data = in.readAllBytes();
            check(ModCodeFacts.references(data, bin, Set.of(bin, slot, "example.Other")).equals(Set.of(slot)));
            String outline = ModCodeFacts.outline(data, 40);
            check(outline.startsWith("class " + bin));
            check(outline.contains("java.util.List slots"));
            check(outline.contains("boolean add(" + slot + ", int)"));
            for (int cap = 1; cap <= 100; cap++) {
                check(Tokens.estimate(new JsonPrimitive(ModCodeFacts.outline(data, cap)).toString()) <= cap);
            }
        }
        byte[] digest = ModCodeFacts.sha256().digest(new byte[]{1});
        String key = ModCodeFacts.cacheKey(digest, bin);
        check(key.matches("[0-9a-f]{64}") && key.equals(ModCodeFacts.cacheKey(digest, bin)));
        check(!key.equals(ModCodeFacts.cacheKey(digest, slot)));
        digest[0]++;
        check(!key.equals(ModCodeFacts.cacheKey(digest, bin)));
        String src = "class Bin {\n   void add() {\n      if (true) {\n      }\n   }\n"
                + "   void add(int n) {\n   }\n   void tick() {\n      add();\n   }\n}";
        String methods = ModCodeFacts.method(src, "add");
        check(methods.contains("add(int n)") && methods.contains("if (true)") && !methods.contains("tick") && !methods.contains("add();"));
        check(ModCodeFacts.method(src, "absent").isEmpty());
        String withImports = "package demo;\r\n\r\nimport java.util.List;\r\n"
                + "import static java.util.List.of;\r\n\r\n" + src;
        check(ModCodeFacts.stripImports(withImports).equals(src));
        String withTextBlock = "class Demo {\n   String s = \"\"\"\nimport sample.Text;\n\"\"\";\n}";
        check(ModCodeFacts.stripImports(withTextBlock).equals(withTextBlock));
        System.out.println("ModCodeFactsTest ok");
    }

    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
}
