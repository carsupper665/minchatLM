package lunchtime.ai.client;

import java.util.ArrayList;
import java.util.List;

public final class BareItemIdsTest {
    static int fails;

    public static void main(String[] args) {
        eq("cjk paren", List.of("kaleidoscope_cookery:rice"), "稻米（森羅物語：廚房，kaleidoscope_cookery:rice）");
        eq("sentence dot", List.of("minecraft:stone"), "用 minecraft:stone.");
        eq("two", List.of("a:b", "c_d:e/f"), "a:b 和 c_d:e/f，");
        eq("time", List.of(), "時間 10:30 見");
        eq("url", List.of(), "see https://minecraft.wiki/w/Rice and http://x.y:80/z");
        eq("upper ns", List.of(), "Foo:bar");
        eq("digit ns", List.of(), "1abc:def");
        eq("empty path", List.of(), "abc: def abc:");
        eq("nested colon", List.of(), "a:b:c");
        eq("null", List.of(), null);
        if (fails > 0) {
            System.err.println("FAILED " + fails);
            System.exit(1);
        }
        System.out.println("BareItemIdsTest ok");
    }

    static void eq(String name, List<String> want, String text) {
        List<String> got = new ArrayList<>();
        for (int[] r : BareItemIds.find(text)) got.add(text.substring(r[0], r[1]));
        if (!want.equals(got)) {
            fails++;
            System.err.println("FAIL " + name + ": want " + want + " got " + got);
        }
    }
}
