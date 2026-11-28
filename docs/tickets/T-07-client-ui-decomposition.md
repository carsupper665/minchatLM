# T-07：切分 `AdvisorScreen`、簡化 `SettingsView` 平行 `switch` 與統一設定預設值

- **對應審查發現**：REV-07、REV-08、REV-12
- **優先級**：**P1/P2**（消除 God Class、修正設定預設值不一致與減少配方 Adapter 樣板）
- **分類**：God Class 切分與 UI 簡化
- **影響檔案**：
  - [AdvisorScreen.java](../../src-client/lunchtime/ai/client/AdvisorScreen.java#L688-L780)（及第 1445–1690、1830–1849 行）
  - [SettingsView.java](../../src-client/lunchtime/ai/client/SettingsView.java#L35-L53)（及第 320–414、1026–1077 行）
  - [RecipePanel.java](../../src-client/lunchtime/ai/client/recipe/RecipePanel.java#L139-L146)（及第 403–410、786–788、856–864 行）
  - [UnifiedRecipeBook.java](../../src-client/lunchtime/ai/client/recipe/UnifiedRecipeBook.java#L1-L103)
  - [EmiAdapter.java](../../src-client/lunchtime/ai/client/recipe/EmiAdapter.java#L62-L103)、[JeiAdapter.java](../../src-client/lunchtime/ai/client/recipe/JeiAdapter.java#L40-L88)、[ReiAdapter.java](../../src-client/lunchtime/ai/client/recipe/ReiAdapter.java#L40-L80)、[ViewerChrome.java](../../src-client/lunchtime/ai/client/recipe/ViewerChrome.java#L24)

---

## 問題摘要與現況證據

1. **`AdvisorScreen`（2,002 行，圖譜 105 條邊）職責過載（REV-07）**：
   - 單一類別混雜聊天泡泡排版、文字選取、Status 分頁 JSON 解析與繪製、剪貼簿非同步貼上狀態機、縮圖材質快取等近 10 種職責。
2. **`SettingsView` 預設值與 `AiConfig` 不一致 + 五處平行 `switch`（REV-08）**：
   - `AiConfig.java` 預設 `cooldownSeconds = 10`、`timeoutSeconds = 120`、`maxImageDimension = 1280`，但 `SettingsView.java`（第 42、47、52 行與第 401、406、411 行）硬編碼 `"8"`、`"180"`、`"1600"`。
   - 17 個輸入欄位各自宣告成獨立 `String` 成員，導致 `load()`、`toSaveJson()`、`field(id)`、`setField(id, v)` 與 `isNumeric(id)` 存在 5 處平行重複映射。
3. **配方檢視器區塊殘留死碼與重複初始化樣板（REV-12）**：
   - `RecipePanel` 存在未呼叫的 `localX` / `localY` / `cardHeight`、第 139–146 行重複的 `saved <= 0` 賦值與重複的 `tabIcon`；`ViewerChrome.WS_ROW = 26` 未使用；三個 Adapter 的 `lookup` 開頭與收尾樣板一致。

---

## 設計原則（簡單務實／不過度設計）

- **絕不發明 Widget Tree / MVC 框架 / CSS Layout Engine**，維持本專案既有的 Immediate-mode 自繪風格。
- **絕不強行抽象 `AbstractViewerAdapter<TRecipe, ...>` 泛型繼承樹**；三個配方模組 API 差異大，維持各自獨立的 `final class`，只在 `UnifiedRecipeBook` 放極簡的建立／收尾輔助方法。

---

## 建議修改方向

1. **切分 `AdvisorScreen`**（仿照 `SettingsView` / `RecipePanel` 套件私有類別模式）：
   - 拆出 `StatusView.java`：搬移 `renderStatus`、`line`、`bar`、`compactTime`，提供 `int render(GuiGraphics g, int bodyX, int bodyY, int bodyW, int bodyH, int scroll)`。
   - 拆出 `ClipboardController.java`：封裝 `CLIP` 執行緒、`PASTING` / `PASTE_GEN`、非同步貼圖／貼文字與 F2 截圖讀取，以簡單 callback 回報畫面。
2. **簡化 `SettingsView`**：
   - 將 17 個文字／數值設定欄位改存入 `Map<String, String> values = new LinkedHashMap<>()` + `Set<String> NUMERIC_FIELDS` + 預設值 Map，消除 `field()` 與 `setField()` 近 80 行平行 `switch`。
   - 將預設值與 `AiConfig` 對齊（`cooldownSeconds = 10`、`timeoutSeconds = 120`）。
3. **整理配方檢視器**：
   - 刪除 `RecipePanel` 未呼叫的 `localX` / `localY` / `cardHeight`、簡化第 139–146 行重複賦值、刪除 `ViewerChrome.WS_ROW`。
   - 在 `UnifiedRecipeBook` 新增 `create(viewerId, version, focus, usages)` 與 `finishLookup()`，讓 `EmiAdapter`、`JeiAdapter`、`ReiAdapter` 共用開頭與收尾樣板。

---

## 驗收標準（Acceptance Criteria）

- [ ] `AdvisorScreen` 拆出 `StatusView` 與 `ClipboardController` 後行數降至 ~1,300 行以內，思考區塊收合／展開預覽行為不變。
- [ ] `SettingsView` 預設值與 `AiConfig` 完全一致（`cooldownSeconds = 10`、`timeoutSeconds = 120`），且已消除 17 分支平行 `switch`。
- [ ] `RecipePanel`、`ViewerChrome` 無未使用方法／常數，三個 Adapter 共用 `UnifiedRecipeBook` 初始化與收尾輔助方法。
- [ ] `AiConfigAndWslTest`、`AdvisorScreenThinkTest`、`UnifiedRecipeBookTest` 全數通過。

---

## 對應測試說明

- **行為保護測試 1**：[AiConfigAndWslTest.java](../../tests/lunchtime/ai/AiConfigAndWslTest.java)
  - 鎖定 `AiConfig` 預設值與 `sanitize()` 上下限裁切、舊版 `1500000` 自動升級、非法 `backend` / `useWsl` 正規化。
- **行為保護測試 2**：[AdvisorScreenThinkTest.java](../../tests/lunchtime/ai/client/AdvisorScreenThinkTest.java)
  - 以反射驗證 `AdvisorScreen.lastThinkLine` 與 `thinkBody` 行為（多行取最後非空白行、streaming 無 thinking 時回退 `stage`）。
  - **本機驗證狀態**：因 `AdvisorScreen` 繼承 Minecraft `Screen` 且本機缺少 `testenv`，**尚未實際編譯執行**；已核對反射方法名與 `ClientState.Msg` 簽名。
- **行為保護測試 3**：[UnifiedRecipeBookTest.java](../../tests/lunchtime/ai/client/recipe/UnifiedRecipeBookTest.java)
  - 鎖定 `UnifiedStack.isEmpty()` / `label()`、`UnifiedSlot.current(int)` 輪播（含負數 `floorMod` 與 `cycle = false`）以及 `recipesIn()` / `category()`。
  - **本機驗證狀態**：因 `UnifiedStack` 預設值引用 `ItemStack.EMPTY` 且本機缺少 `testenv`，**尚未實際編譯執行**；已核對全部類別與欄位簽名。
