package minechatlm;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * T-04 / T-06（REV-06、REV-10）：KnowledgeIndex 純邏輯行為保護測試（僅依賴 JDK + Gson）。
 * 目的：在刪除 `&& false`、chunkDf、retrieveLegacy，以及拆出 KbExtractor 前後，鎖定以下行為不變：
 * recipeIdOf、normName、dropStop、tokenize（無標點情境）、collisionsFor、mergeSyncedRecipes。
 */
public final class KnowledgeIndexTest {
    private static int fails = 0;

    public static void main(String[] args) {
        testRecipeIdOf();
        eq("langKeyToId item name", "minecraft:diamond", KnowledgeIndex.langKeyToId("item.minecraft.diamond"));
        eq("langKeyToId description", null, KnowledgeIndex.langKeyToId("item.minecraft.diamond.desc"));
        testNormName();
        testDropStop();
        testTokenize();
        testCollisionsFor();
        testMergeSyncedRecipes();
        if (fails > 0) {
            System.err.println("KnowledgeIndexTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("KnowledgeIndexTest ok");
    }

    static void testRecipeIdOf() {
        eq("recipeIdOf recipe/", "farmersdelight:cooking/tomato_sauce",
                KnowledgeIndex.recipeIdOf("data/farmersdelight/recipe/cooking/tomato_sauce.json"));
        eq("recipeIdOf recipes/ (舊版目錄)", "minecraft:bread",
                KnowledgeIndex.recipeIdOf("data/minecraft/recipes/bread.json"));
        eq("recipeIdOf jar 前綴 + 反斜線", "a:b/c",
                KnowledgeIndex.recipeIdOf("mods\\x.jar!\\data\\a\\recipe\\b\\c.json"));
        eq("recipeIdOf 非配方路徑", "", KnowledgeIndex.recipeIdOf("data/a/advancement/x.json"));
        eq("recipeIdOf 非 data 路徑", "", KnowledgeIndex.recipeIdOf("faq/rice.md"));
        eq("recipeIdOf null", "", KnowledgeIndex.recipeIdOf(null));
    }

    static void testNormName() {
        eq("normName lower + 去空白", "farmer'sdelight", KnowledgeIndex.normName(" Farmer's Delight "));
        eq("normName null", "", KnowledgeIndex.normName(null));
        eq("normName 中文", "稻米", KnowledgeIndex.normName("稻 米"));
    }

    static void testDropStop() {
        Set<String> in = new LinkedHashSet<>(List.of("how", "to", "make", "rice", "x", "稻米"));
        Set<String> out = KnowledgeIndex.dropStop(in);
        ok("dropStop 移除停用詞 how", !out.contains("how"));
        ok("dropStop 移除單字元 x", !out.contains("x"));
        ok("dropStop 保留 rice", out.contains("rice"));
        ok("dropStop 保留 稻米", out.contains("稻米"));
        // 全部被移除時回傳原集合（避免空查詢）
        Set<String> onlyStop = new LinkedHashSet<>(List.of("how", "the"));
        eq("dropStop 全為停用詞時回傳原集合", onlyStop, KnowledgeIndex.dropStop(onlyStop));
    }

    static void testTokenize() {
        List<String> t = KnowledgeIndex.tokenize("Farmer's Delight 烹飪鍋怎麼用");
        ok("tokenize latin farmer", t.contains("farmer"));
        ok("tokenize latin delight", t.contains("delight"));
        ok("tokenize 單字元 s 被丟棄", !t.contains("s"));
        ok("tokenize CJK 整串", t.contains("烹飪鍋怎麼用"));
        ok("tokenize CJK 3-gram 烹飪鍋", t.contains("烹飪鍋"));
        ok("tokenize CJK 2-gram 烹飪", t.contains("烹飪"));
        ok("tokenize CJK 2-gram 麼用", t.contains("麼用"));
        List<String> ids = KnowledgeIndex.tokenize("farmersdelight:cooking_pot 怎麼做");
        ok("tokenize 保留 namespaced id", ids.contains("farmersdelight:cooking_pot"));
        ok("tokenize null", KnowledgeIndex.tokenize(null).isEmpty());
        ok("tokenize blank", KnowledgeIndex.tokenize("   ").isEmpty());
        // 2 字 CJK：整串與 2-gram 相同，不產生 3-gram
        List<String> two = KnowledgeIndex.tokenize("稻米");
        eq("tokenize 稻米", List.of("稻米", "稻米"), two);
    }

    static void testCollisionsFor() {
        KnowledgeIndex idx = new KnowledgeIndex();
        KnowledgeIndex.ItemInfo a1 = item(idx, "mod_a:rice_1", "稻米");
        KnowledgeIndex.ItemInfo a2 = item(idx, "mod_a:rice_2", "稻米");
        KnowledgeIndex.ItemInfo b = item(idx, "mod_b:rice", "稻米");
        KnowledgeIndex.ItemInfo c = item(idx, "mod_c:tomato", "番茄");
        b.en = "Rice";
        KnowledgeIndex.ItemInfo d = item(idx, "mod_d:rice_en_only", "");
        d.en = "rice";
        idx.rebuildCollisions();

        List<KnowledgeIndex.ItemInfo> ca1 = idx.collisionsFor(a1);
        ok("collisionsFor 只回傳跨模組 mod_b:rice", ca1.size() == 1 && ca1.get(0) == b);
        ok("collisionsFor 不含同模組 mod_a:rice_2", !ca1.contains(a2));
        ok("collisionsFor 不含自己", !ca1.contains(a1));
        List<KnowledgeIndex.ItemInfo> cb = idx.collisionsFor(b);
        ok("collisionsFor(b) 含 zh 同名 a1、a2 與 en 同名 d", cb.contains(a1) && cb.contains(a2) && cb.contains(d) && cb.size() == 3);
        ok("collisionsFor 無同名", idx.collisionsFor(c).isEmpty());
        ok("collisionsFor null", idx.collisionsFor(null).isEmpty());
        ok("isAmbiguous(a1)", idx.isAmbiguous(a1));
        ok("!isAmbiguous(c)", !idx.isAmbiguous(c));
        ok("allCollisionGroups 至少 1 組", idx.allCollisionGroups().size() >= 1);
    }

    static void testMergeSyncedRecipes() {
        KnowledgeIndex idx = new KnowledgeIndex();
        KnowledgeIndex.RecipeInfo keep = recipe("farmersdelight:cooking", "farmersdelight:tomato_sauce",
                "data/farmersdelight/recipe/cooking/tomato_sauce.json", "#c:crops/tomato");
        KnowledgeIndex.RecipeInfo gone = recipe("mod_x:press", "mod_x:juice",
                "data/mod_x/recipe/juice.json", "minecraft:apple");
        KnowledgeIndex.RecipeInfo faq = recipe("note", "mod_y:thing", "faq/thing.md", "minecraft:stick");
        idx.recipes().add(keep);
        idx.recipes().add(gone);
        idx.recipes().add(faq);

        Map<String, KnowledgeIndex.RecipeInfo> synced = new LinkedHashMap<>();
        // 兩邊都有：保留 jar 版（含 #tag），伺服器版內容應被忽略
        synced.put("farmersdelight:cooking/tomato_sauce", recipe("farmersdelight:cooking",
                "farmersdelight:tomato_sauce", "", "farmersdelight:tomato"));
        // 伺服器獨有、模組類型：新增於尾端
        synced.put("mod_z:mix", recipe("mod_z:mixing", "mod_z:dough", "", "minecraft:wheat"));
        // 伺服器獨有、原版類型：新增並排在最前面
        synced.put("minecraft:baked_potato", recipe("minecraft:smelting", "minecraft:baked_potato", "", "minecraft:potato"));
        // 缺結果或材料的同步配方：略過
        synced.put("mod_z:broken", recipe("mod_z:mixing", "", "", "minecraft:wheat"));

        KnowledgeIndex.MergeStats st = idx.mergeSyncedRecipes(synced);
        eq("merge synced", 4, st.synced);
        eq("merge kept", 1, st.kept);
        eq("merge added", 2, st.added);
        eq("merge dropped", 1, st.dropped);
        List<KnowledgeIndex.RecipeInfo> r = idx.recipes();
        eq("merge 總數 = 原版1 + 保留1 + faq1 + 模組新增1", 4, r.size());
        eq("merge 原版配方排第一", "minecraft:baked_potato", r.get(0).result);
        ok("merge 保留 jar 版（同一物件，含 #tag）", r.contains(keep) && keep.ingredients.contains("#c:crops/tomato"));
        ok("merge 移除伺服器沒有的 mod_x:juice", !r.contains(gone));
        ok("merge 非 datapack 來源保留", r.contains(faq));
        eq("merge 模組新增排尾端", "mod_z:dough", r.get(r.size() - 1).result);
        eq("merge usagesFor 重建索引", 1, idx.usagesFor("minecraft:potato").size());
        ok("merge 空 map 不動", idx.mergeSyncedRecipes(Map.of()).synced == 0 && idx.recipes().size() == 4);
    }

    private static KnowledgeIndex.ItemInfo item(KnowledgeIndex idx, String id, String zh) {
        KnowledgeIndex.ItemInfo info = new KnowledgeIndex.ItemInfo(id);
        info.zh = zh;
        idx.items().put(id, info);
        return info;
    }

    private static KnowledgeIndex.RecipeInfo recipe(String type, String result, String source, String ingredient) {
        KnowledgeIndex.RecipeInfo r = new KnowledgeIndex.RecipeInfo();
        r.type = type;
        r.result = result;
        r.source = source;
        r.ingredients.add(ingredient);
        return r;
    }

    private static void ok(String name, boolean cond) {
        System.out.println((cond ? "ok   " : "FAIL ") + name);
        if (!cond) fails++;
    }

    private static void eq(String name, Object expected, Object actual) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        System.out.println((ok ? "ok   " : "FAIL ") + name + (ok ? "" : " expected=" + expected + " actual=" + actual));
        if (!ok) fails++;
    }
}
