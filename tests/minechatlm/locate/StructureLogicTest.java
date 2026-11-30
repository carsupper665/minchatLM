package minechatlm.locate;

import com.google.gson.JsonObject;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;

/**
 * T-08 / REV-14：StructureTools 與 StructureCatalog 純計算邏輯的行為保護測試。
 * 涵蓋：8 方位換算與「就在這裡」、維度名稱正規化、主世界↔地獄座標比例換算、結構名稱正規化與美化。
 *
 * <p>執行條件：StructureTools / StructureCatalog 類別有 net.minecraft.* import，需於具備 testenv 的環境編譯執行。
 */
public final class StructureLogicTest {
    private static int fails = 0;

    public static void main(String[] args) throws Exception {
        testListStructures();
        testCherryGroveTemperature();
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

    private static void testCherryGroveTemperature() throws Exception {
        SharedConstants.tryDetectVersion();
        var stdout = System.out;
        var stderr = System.err;
        try {
            Bootstrap.bootStrap();
        } finally {
            System.setOut(stdout);
            System.setErr(stderr);
        }
        try (var world = ShadowWorld.create(20261130L, List.of())) {
            var args = new JsonObject();
            args.addProperty("x", 0);
            args.addProperty("y", "64");
            args.addProperty("z", 0);
            var out = BiomeTools.dispatch("world_info", args, world, null, new JsonObject(), 0);
            eq("world_info biome", "minecraft:cherry_grove", out.get("biome_id").getAsString());
            eq("world_info cherry grove temperature", 0.5f,
                    out.getAsJsonObject("climate").get("temperature").getAsFloat());
        }
    }

    @SuppressWarnings("unchecked")
    private static void testListStructures() throws ReflectiveOperationException {
        var catalog = new StructureCatalog();
        var id = ResourceLocation.parse("minecraft:swamp_hut");
        var dims = List.of("minecraft:overworld");
        var field = StructureCatalog.class.getDeclaredField("entries");
        field.setAccessible(true);
        var entries = (Map<ResourceLocation, StructureCatalog.Entry>) field.get(catalog);
        entries.put(id, new StructureCatalog.Entry(null, id, "minecraft", "Minecraft", "女巫小屋",
                List.of(), "test", List.of(), dims));

        var args = new JsonObject();
        var out = StructureTools.dispatch("locate_structure", args, catalog, null, null, null, 0);
        var row = out.getAsJsonArray("structures").get(0).getAsJsonObject();
        eq("list structure id", id.toString(), row.get("id").getAsString());
        eq("list structure name", "女巫小屋", row.get("name").getAsString());
        eq("list structure mod", "Minecraft", row.get("mod").getAsString());
        eq("list structure dimension", dims.getFirst(), row.getAsJsonArray("dimensions").get(0).getAsString());
        args.addProperty("list", true);
        args.addProperty("query", "test:unlisted_structure");
        eq("explicit list mode filters by query", 0,
                StructureTools.dispatch("locate_structure", args, catalog, null, null, null, 0).get("count").getAsInt());
    }

    private static void eq(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "ok   " : "FAIL ") + name + (ok ? "" : " expected=" + expected + " actual=" + actual));
        if (!ok) fails++;
    }
}
