# T-18 遊戲內直送：滑鼠指著物品按 F7，就把該物品送進諮詢

- 優先級：P1　級別：正常（前端）　依賴：無（伺服器端的程式碼索引在 T-17）

## 做什麼
在任何 GUI 裡（背包、箱子、機器介面，以及 JEI／REI／EMI 的物品清單、配方畫面、書籤），**滑鼠游標**（不是準心）指著物品時按 F7（沿用現有開啟鍵）：
- 打開諮詢畫面，並在輸入框游標處插入 `[item:modid:id] `，讓玩家接著打問題。
- 沒指著物品時，F7 照舊是開／關諮詢畫面。
- 已經在諮詢畫面裡時，F7 行為不變。

## 怎麼取得游標下的物品
- 原版：`AbstractContainerScreen` 的 hovered slot（有物品才算）。
- 配方檢視模組：在 `RecipeAdapter` 加 `default ItemStack hoveredStack(double mx, double my)`，由 `EmiAdapter`／`JeiAdapter`／`ReiAdapter` 各自用官方 API 實作，例如 EMI `EmiApi.getHoveredStack`、JEI 的 ingredient list／bookmark／recipes GUI 的 `getIngredientUnderMouse`、REI 的 `ScreenRegistry.getFocusedStack`。沒裝的模組不能讓類別載入失敗，沿用現有 adapter 的隔離方式。
- 優先順序：配方檢視模組的覆蓋層 → 原版 slot。
- NEI 是 1.7.10 時代的模組，1.21 沒有，不用做。

## 邊界
- 只改用戶端：`ClientEvents.java`（F7 處理）、`AdvisorScreen.java`（插入文字的入口）、`recipe/RecipeAdapter.java` 與三個 adapter（只加 hoveredStack）。
- 不改網路協定、不改伺服器。改動量約 +120 行以內。

## 驗證
- `compile.sh` 通過，完整測試通過。
- 實機：在背包、JEI／EMI 清單指著物品按 F7，輸入框出現 `[item:...]`；空白處按 F7 照舊開關。
