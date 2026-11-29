# T-18 遊戲內直送：滑鼠指著物品按 F7

- 優先級：P1　級別：正常（前端）　依賴：無（伺服器端的程式碼索引在 T-17）　worker：codex `gpt-6.2-sol` medium（自主期間 Claude 額度不足，改用 codex）

## 做什麼
在任何 GUI 裡（背包、箱子、機器介面，以及 JEI／REI／EMI 的物品清單、配方畫面、書籤），**滑鼠游標**（不是準心）指著物品時按 F7（沿用現有開啟鍵）：
- 打開諮詢畫面，在輸入框游標處插入 `[item:modid:id] `，讓玩家接著打問題。
- 沒指著物品時，F7 照舊開關諮詢畫面；已經在諮詢畫面裡時行為不變。
- 文字輸入框有焦點時（鐵砧改名、JEI 搜尋框）不觸發。

## 怎麼取得游標下的物品
- 原版：`AbstractContainerScreen` 的 hovered slot（有物品才算）。
- 配方檢視模組：在 `RecipeAdapter` 加 `default ItemStack hoveredStack(double mx, double my)`，由 `EmiAdapter`／`JeiAdapter`／`ReiAdapter` 用各自的官方 API 實作。API 名稱要到 jar 裡用 `javap` 查證（JEI／REI 在 `~/lunchtime/tools/xei-jars`，EMI 在 `~/lunchtime/testenv/client/mods`），不憑印象寫。沒裝的模組不能讓類別載入失敗，沿用現有 adapter 的隔離方式。
- 優先順序：配方檢視模組的覆蓋層 → 原版 slot。
- NEI 是 1.7.10 時代的模組，1.21 沒有，不做。

## 版本號
r41 → r42：`compile.sh`、`scripts/compile.box.sh`、`src-server/META-INF/neoforge.mods.toml`、`MineChatLm.VERSION`、`README.md`。

## 驗收
- `compile.sh` 產出 `mine-chat-lm-1.0.0-beta2.6r42.jar`，完整測試通過。
- 實機（你測）：在背包、JEI／EMI 清單指著物品按 F7，輸入框出現 `[item:...]`；空白處按 F7 照舊開關；JEI 搜尋框打字時按 F7 不觸發。

## 邊界
- 路徑都在 `src-client/minechatlm/client/`。
- 可改：`ClientEvents.java`（F7 處理）、`AdvisorScreen.java`（只限插入文字的入口）、`recipe/RecipeAdapter.java` 與三個 adapter（只加 `hoveredStack`）、取得目前 adapter 的類別（必要的一兩行）、版本號五處（只改版本字串）。
- 不改網路協定、不改 server。改動量 +120 行以內。不要 commit，我代為 commit。
