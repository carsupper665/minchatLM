package lunchtime.ai.client.recipe;

/**
 * T-07 / REV-12：UnifiedRecipeBook 資料模型（UnifiedSlot 輪播、UnifiedStack.isEmpty/label、
 * recipesIn、category）行為保護測試。
 *
 * <p>UnifiedStack.item 預設為 null（空），所以這些斷言不需要啟動 Minecraft registries。
 * 類別本身仍引用 ItemStack，編譯需要 testenv。
 */
public final class UnifiedRecipeBookTest {
    private static int fails = 0;

    public static void main(String[] args) {
        // UnifiedStack.isEmpty() 與 label()（不依賴真實 Minecraft ItemStack 實例）
        UnifiedRecipeBook.UnifiedStack empty = new UnifiedRecipeBook.UnifiedStack();
        empty.item = null;
        ok("全空 stack 為 empty", empty.isEmpty());
        eq("全空 stack label", "未知物品", empty.label());

        UnifiedRecipeBook.UnifiedStack byId = new UnifiedRecipeBook.UnifiedStack();
        byId.item = null;
        byId.id = "farmersdelight:tomato";
        ok("有 id 非 empty", !byId.isEmpty());
        eq("僅有 id 時 label 回傳 id", "farmersdelight:tomato", byId.label());

        UnifiedRecipeBook.UnifiedStack named = new UnifiedRecipeBook.UnifiedStack();
        named.item = null;
        named.id = "farmersdelight:tomato";
        named.displayName = "番茄";
        ok("有 displayName 非 empty", !named.isEmpty());
        eq("有 displayName 時優先回傳 displayName", "番茄", named.label());

        // UnifiedSlot.current(int tickIndex) 輪播
        UnifiedRecipeBook.UnifiedSlot slot = new UnifiedRecipeBook.UnifiedSlot();
        eq("空 slot current 為 null", null, slot.current(0));

        slot.alternatives.add(byId);
        eq("單一選項永遠回傳第 0 個", byId, slot.current(5));

        slot.alternatives.add(named);
        eq("輪播 tick=0", byId, slot.current(0));
        eq("輪播 tick=1", named, slot.current(1));
        eq("輪播 tick=2 折返", byId, slot.current(2));
        eq("輪播負數 tick=-1 使用 floorMod", named, slot.current(-1));

        slot.cycle = false;
        eq("關閉 cycle 時固定回傳第 0 個", byId, slot.current(1));

        // recipesIn / category 查詢
        UnifiedRecipeBook book = new UnifiedRecipeBook();
        UnifiedRecipeBook.UnifiedCategory cat = new UnifiedRecipeBook.UnifiedCategory();
        cat.id = "minecraft:crafting";
        book.categories.add(cat);

        UnifiedRecipeBook.UnifiedRecipe r1 = new UnifiedRecipeBook.UnifiedRecipe();
        r1.categoryId = "minecraft:crafting";
        UnifiedRecipeBook.UnifiedRecipe r2 = new UnifiedRecipeBook.UnifiedRecipe();
        r2.categoryId = "minecraft:smelting";
        book.recipes.add(r1);
        book.recipes.add(r2);

        eq("category 找到既有分類", cat, book.category("minecraft:crafting"));
        eq("category 找不到回 null", null, book.category("unknown"));
        eq("recipesIn 指定分類", 1, book.recipesIn("minecraft:crafting").size());
        eq("recipesIn null 回全部", 2, book.recipesIn(null).size());

        if (fails > 0) {
            System.err.println("UnifiedRecipeBookTest FAILED " + fails);
            System.exit(1);
        }
        System.out.println("UnifiedRecipeBookTest ok");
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
