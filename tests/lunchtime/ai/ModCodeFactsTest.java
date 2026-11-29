package lunchtime.ai;

import java.util.List;
import java.util.Set;

public final class ModCodeFactsTest {
    static class Slot {}
    static class Bin {
        List<Slot> slots;
        Bin self;
        String unrelated = "Lexample/Other;";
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
            check(ModCodeFacts.references(in.readAllBytes(), bin, Set.of(bin, slot, "example.Other")).equals(Set.of(slot)));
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
        classExcerpt();
        System.out.println("ModCodeFactsTest ok");
    }

    private static void classExcerpt() {
        String preamble = "package demo;\n\n" + "import demo.VeryLongDependencyName;\n".repeat(40);
        String small = "public class Bin {\n   int count;\n   int get() { return count; }\n}";
        var full = ModCodeFacts.classExcerpt(preamble + small, 30);
        check(full.code().equals(small) && !full.truncated());

        String large = """
                @Doc("enum example")
                public class Bin
                      extends Base {
                   private final int count = 7;
                   private final int[] values = {1, 2};
                   private final Runnable task = () -> { run(); };

                   public Bin() {}

                   @Doc("class Bin")
                   public String get(
                         int slots) throws IOException {
                      // } ; ( these delimiters are inside a comment
                      String fakeBrace = "}";
                """ + "      run();\n".repeat(100) + """
                      return fakeBrace;
                   }

                   protected int size() { return count; }
                   static class Nested { int ignored; }
                }
                """;
        var outline = ModCodeFacts.classExcerpt(preamble + large, 120);
        String code = outline.code();
        check(outline.truncated() && Tokens.estimate(code) <= 120);
        check(code.contains("指定 method 可讀完整方法") && code.contains("public class Bin\n      extends Base {"));
        check(code.contains("private final int count;") && code.contains("private final int[] values;")
                && code.contains("private final Runnable task;"));
        check(code.contains("public Bin();") && code.contains("public String get(")
                && code.contains("int slots) throws IOException;") && code.contains("protected int size();"));
        check(!code.contains("import ") && !code.contains("package ") && !code.contains("fakeBrace")
                && !code.contains("return ") && !code.contains("run();") && !code.contains("ignored"));
        for (int budget = 1; budget <= 105; budget++) {
            var bounded = ModCodeFacts.classExcerpt(preamble + large, budget);
            check(bounded.truncated() && Tokens.estimate(bounded.code()) <= budget);
        }
        String manyFields = "class Bin {\n" + "   private int field;\n".repeat(100)
                + "   public int read() { return 0; }\n}";
        var crowded = ModCodeFacts.classExcerpt(manyFields, 54);
        check(crowded.code().contains("private int field;") && crowded.code().contains("public int read();"));
    }

    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
}
