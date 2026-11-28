package lunchtime.ai.text;

/**
 * T-06 / REV-14：ZhConv 繁簡轉換與異體字折疊的行為保護測試（純 JDK，無外部依賴）。
 * 執行：tests/run-pure-tests.sh（或 scripts/run-tests.sh）。
 */
public final class ZhConvTest {
    private static int fails = 0;

    public static void main(String[] args) {
        // null / 空字串安全
        eq("s2t null", "", ZhConv.s2t(null));
        eq("t2s null", "", ZhConv.t2s(null));
        eq("fold null", "", ZhConv.fold(null));
        eq("s2t empty", "", ZhConv.s2t(""));

        // 基本繁簡互轉
        eq("s2t 东", "東", ZhConv.s2t("东"));
        eq("t2s 東", "东", ZhConv.t2s("東"));
        eq("s2t 电脑", "電腦", ZhConv.s2t("电脑"));
        eq("s2t 鸡蛋", "雞蛋", ZhConv.s2t("鸡蛋"));
        eq("t2s 雞蛋", "鸡蛋", ZhConv.t2s("雞蛋"));

        // ASCII 與已是繁體的文字不變
        eq("ascii unchanged", "minecraft:rice_1", ZhConv.s2t("minecraft:rice_1"));
        eq("trad unchanged", "稻米", ZhConv.s2t("稻米"));

        // 台灣/大陸異體字折疊：糍/餈、裡/裏
        eq("fold 糍粑 == 餈粑", ZhConv.fold("餈粑"), ZhConv.fold("糍粑"));
        eq("fold 糍 -> 餈", "餈", ZhConv.fold("糍"));
        eq("fold 裏 -> 裡", "裡", ZhConv.fold("裏"));
        eq("fold 裡 -> 裡", "裡", ZhConv.fold("裡"));
        // fold 先做 s2t：簡體輸入也會折疊到繁體
        eq("fold 简体 鸡", ZhConv.fold("雞"), ZhConv.fold("鸡"));

        // non-BMP 字元（Extension B）安全保留，不會被拆成半個 surrogate
        String nonBmp = new String(Character.toChars(0x2000B)) + "米";
        eq("s2t non-BMP", nonBmp, ZhConv.s2t(nonBmp));
        eq("t2s non-BMP", nonBmp, ZhConv.t2s(nonBmp));
        eq("fold non-BMP", nonBmp, ZhConv.fold(nonBmp));

        if (fails > 0) {
            System.err.println("ZhConvTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("ZhConvTest ok");
    }

    private static void eq(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "ok   " : "FAIL ") + name + (ok ? "" : " expected=" + expected + " actual=" + actual));
        if (!ok) fails++;
    }
}
