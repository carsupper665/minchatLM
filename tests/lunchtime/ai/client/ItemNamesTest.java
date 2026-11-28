package lunchtime.ai.client;

import lunchtime.ai.text.ZhConv;

import java.util.List;

/** Standalone tests for how-to stripping, zh mapping, and name scoring. */
public final class ItemNamesTest {
    static int fails;

    public static void main(String[] args) {
        testStrip();
        testFold();
        testScorePlate();
        testScoreEnglish();
        testScoreFd();
        if (fails > 0) {
            System.err.println("FAILED " + fails);
            System.exit(1);
        }
        System.out.println("ItemNamesTest ok");
    }

    static void testStrip() {
        eq("zh trailing", "糍粑盤", ItemNames.stripHowTo("糍粑盤怎麼做"));
        eq("zh trailing synth", "糍粑盤", ItemNames.stripHowTo("糍粑盤怎麼合成"));
        eq("zh trailing get", "糍粑盤", ItemNames.stripHowTo("糍粑盤怎麼拿"));
        eq("zh leading", "糍粑盤", ItemNames.stripHowTo("怎麼做糍粑盤"));
        eq("zh how to recipe", "包子", ItemNames.stripHowTo("請問包子的配方"));
        eq("en leading", "plate of sticky rice cakes", ItemNames.stripHowTo("how to make plate of sticky rice cakes"));
        eq("en how do i", "cutting board", ItemNames.stripHowTo("How do I craft a cutting board?"));
        eq("en recipe for", "cooking pot", ItemNames.stripHowTo("recipe for cooking pot"));
        eq("punct", "漢堡", ItemNames.stripHowTo("漢堡怎麼做？"));
        ok("is how to zh", ItemNames.isHowTo("糍粑盤怎麼做"));
        ok("is how to en", ItemNames.isHowTo("how to make cake"));
        ok("not how to", !ItemNames.isHowTo("今天天氣如何"));
    }

    static void testFold() {
        eq("s2t plate", "一盤餈粑", ZhConv.fold("一盘糍粑"));
        eq("variant 糍", ZhConv.fold("糍粑"), ZhConv.fold("餈粑"));
        eq("tw pack name folded", ZhConv.fold("一盤餈粑"), ZhConv.fold("一盘糍粑"));
        eq("en plural", "plate of sticky rice cake", ItemNames.fold("Plate of Sticky Rice Cakes"));
    }

    static void testScorePlate() {
        List<String> plate = List.of(
                "Plate of Sticky Rice Cakes",
                "一盘糍粑",
                "一盤餈粑",
                "kaleidoscope_cookery:sticky_rice_cake_plate",
                "sticky_rice_cake_plate");
        List<String> cake = List.of("Sticky Rice Cake", "糍粑", "餈粑", "sticky_rice_cake");
        List<String> beer = List.of("Beer", "陳釀", "brewinandchewin:beer");
        int p = ItemNames.score("糍粑盤", plate);
        int c = ItemNames.score("糍粑盤", cake);
        int b = ItemNames.score("糍粑盤", beer);
        ok("plate beats cake for 糍粑盤: plate=" + p + " cake=" + c, p > c && p >= ItemNames.STRONG);
        ok("beer does not match 糍粑盤: beer=" + b, b < 40);
        int en = ItemNames.score("plate of sticky rice cakes", plate);
        ok("english exact-ish: " + en, en >= ItemNames.STRONG);
        ok("english does not pick beer", ItemNames.score("plate of sticky rice cakes", beer) < 40);
    }

    static void testScoreEnglish() {
        int s = ItemNames.score("how to make plate of sticky rice cakes".replace("unused",""),
                List.of()); // empty
        // strip first
        String q = ItemNames.stripHowTo("how to make plate of sticky rice cakes");
        int sc = ItemNames.score(q, List.of("Plate of Sticky Rice Cakes"));
        ok("stripped en score " + sc, sc >= ItemNames.STRONG);
    }

    static void testScoreFd() {
        ok("漢堡", ItemNames.score(ItemNames.stripHowTo("漢堡怎麼做"), List.of("漢堡", "Hamburger")) >= ItemNames.STRONG);
        ok("砧板", ItemNames.score(ItemNames.stripHowTo("砧板怎麼合成"), List.of("砧板", "Cutting Board")) >= ItemNames.STRONG);
        ok("烹飪鍋", ItemNames.score(ItemNames.stripHowTo("烹飪鍋怎麼做"), List.of("烹飪鍋", "Cooking Pot")) >= ItemNames.STRONG);
        ok("蛋炒飯", ItemNames.score(ItemNames.stripHowTo("蛋炒飯的做法"), List.of("蛋炒飯", "Egg Fried Rice")) >= ItemNames.STRONG);
    }

    static void eq(String name, Object exp, Object got) {
        if (exp == null ? got != null : !exp.equals(got)) {
            System.err.println("FAIL " + name + " expected=" + exp + " got=" + got);
            fails++;
        } else System.out.println("ok " + name);
    }

    static void ok(String name, boolean v) {
        if (!v) { System.err.println("FAIL " + name); fails++; }
        else System.out.println("ok " + name);
    }
}
