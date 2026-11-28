package lunchtime.ai.locate;

/**
 * T-08 / REV-14：StructureTools 與 StructureCatalog 純計算邏輯的行為保護測試。
 * 涵蓋：8 方位換算與「就在這裡」、維度名稱正規化、主世界↔地獄座標比例換算、結構名稱正規化與美化。
 *
 * <p>執行條件：StructureTools / StructureCatalog 類別有 net.minecraft.* import，需於具備 testenv 的環境編譯執行。
 */
public final class StructureLogicTest {
    private static int fails = 0;

    public static void main(String[] args) {
        // 8 方位 + 就在這裡（0 度 = 北 -Z，90 度 = 東 +X）
        eq("dir here (0,0)", "就在這裡", StructureTools.direction(0, 0));
        eq("dir here (0.5,-0.5)", "就在這裡", StructureTools.direction(0.5, -0.5));
        eq("dir 北", "北", StructureTools.direction(0, -100));
        eq("dir 東北", "東北", StructureTools.direction(100, -100));
        eq("dir 東", "東", StructureTools.direction(100, 0));
        eq("dir 東南", "東南", StructureTools.direction(100, 100));
        eq("dir 南", "南", StructureTools.direction(0, 100));
        eq("dir 西南", "西南", StructureTools.direction(-100, 100));
        eq("dir 西", "西", StructureTools.direction(-100, 0));
        eq("dir 西北", "西北", StructureTools.direction(-100, -100));

        // 維度正規化
        eq("normDim null", "minecraft:overworld", StructureTools.normDim(null));
        eq("normDim 主世界", "minecraft:overworld", StructureTools.normDim("主世界"));
        eq("normDim overworld", "minecraft:overworld", StructureTools.normDim("Overworld"));
        eq("normDim 地獄", "minecraft:the_nether", StructureTools.normDim("地獄"));
        eq("normDim 下界", "minecraft:the_nether", StructureTools.normDim("下界"));
        eq("normDim nether", "minecraft:the_nether", StructureTools.normDim("nether"));
        eq("normDim 終界", "minecraft:the_end", StructureTools.normDim("終界"));
        eq("normDim 末地", "minecraft:the_end", StructureTools.normDim("末地"));
        eq("normDim custom", "twilightforest:twilight_forest", StructureTools.normDim("twilightforest:twilight_forest"));

        // 主世界 ↔ 地獄 座標比例
        eq("scale overworld -> nether", 0.125, StructureTools.scale("minecraft:overworld", "minecraft:the_nether"));
        eq("scale nether -> overworld", 8.0, StructureTools.scale("minecraft:the_nether", "minecraft:overworld"));
        eq("scale overworld -> overworld", 1.0, StructureTools.scale("minecraft:overworld", "minecraft:overworld"));
        eq("scale overworld -> end", 1.0, StructureTools.scale("minecraft:overworld", "minecraft:the_end"));

        // StructureCatalog.norm（小寫、去分隔符與「的」、繁簡折疊、蹟==跡）
        eq("norm 遺跡 == 遺蹟", StructureCatalog.norm("海底遺跡"), StructureCatalog.norm("海底遺蹟"));
        eq("norm 簡體 遗迹", StructureCatalog.norm("海底遺跡"), StructureCatalog.norm("海底遗迹"));
        eq("norm 去空白與底線與的", "ancientcity", StructureCatalog.norm("Ancient_City-的 "));
        eq("norm null", "", StructureCatalog.norm(null));

        // StructureCatalog.prettify
        eq("prettify path", "Village Plains", StructureCatalog.prettify("village_plains"));
        eq("prettify slash", "Trial Chambers Main", StructureCatalog.prettify("trial_chambers/main"));

        if (fails > 0) {
            System.err.println("StructureLogicTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("StructureLogicTest ok");
    }

    private static void eq(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "ok   " : "FAIL ") + name + (ok ? "" : " expected=" + expected + " actual=" + actual));
        if (!ok) fails++;
    }
}
