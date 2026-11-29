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
        System.out.println("ModCodeFactsTest ok");
    }

    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
}
