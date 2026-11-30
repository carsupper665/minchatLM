# T-27 用戶端介面修正（r56 實測 issue）

- 優先級：P1　級別：正常　依賴：無（和 T-26 改的檔案不重疊，可平行）　建議 worker：Claude 子代理 Sonnet 5.5
- 來源 issue：#8、#9（部分）
- 版本號：票內不改，主控合併驗收時統一升。

## 做什麼

### 1. 長回覆中點物品圖示，畫面跳動（#8）
- 現況：`AdvisorScreen.relayout`（約 395-475 行）錨在泡泡開頭，再按泡泡高度比例換算。合成面板打開讓寬度變窄、折行變多時，畫面會跳。記「第幾行」也一樣會跳，因為折行數變了。
- 改法：錨在文字的字元位置。重排前，記下畫面頂端第一個可見文字 `Span` 的 `charStart`（`MarkdownView.java:150-163` 已經算好）與它的像素偏移；重排後找涵蓋同一個 `charStart` 的 `Span`，捲到同樣的偏移。
- 點圖示開關合成面板造成的重排：就算原本黏在底部（`stickToBottom`，401 行），也用上面的錨點，不要拉到最底。
- 先在遊戲裡重現跳動，再修。

### 2. `/ai seed` 在 F7 視窗沒有回饋（#9）
- `LocalStructures.say`（119 行）只送原版聊天欄。F7 視窗開著時，訊息也顯示在視窗裡（沿用視窗現有的 toast 顯示方式，不新增顯示元件）。

### 3. F7 關掉再開，草稿不見（#9）
- 沒送出的輸入內容存在 static 欄位，送出後清空。不寫硬碟。
- 要在 `AdvisorScreen` 的建構子還原，不能在 `init()` 還原：`ClientEvents.java:141-143`「指著物品按 F7」是在建構後、`setScreen` 前插入 `[item:...]`，在 `init()` 還原會把它蓋掉。

### 4. 輸入框有焦點時 F7 關不掉視窗（#9）
- 原因：`AdvisorScreen.keyPressed` 在輸入框有焦點時把所有按鍵交給輸入框並回傳已處理（約 1480 行）。
- 改法：在 `tab == 2` 那段（約 1455 行）之前判斷 `ClientEvents.OPEN.matches(key, scancode)`，符合就呼叫 `onClose()`。用 `onClose()` 而不是 `setScreen(null)`，才會退回原本的背包等上層畫面。

### 5. 行內 code 裡的物品 id 沒有圖示（#9）
- 拿掉 `BareItemIds.java:10` 跳過反引號的規則，更新 `tests/minechatlm/client/BareItemIdsTest.java` 對應的案例。
- `MarkdownView.java` 的 `Tok.styledText`（約 494-499 行）補上複製 `code` 屬性，圖示後的 id 文字才會保留 code 樣式。

### 6. 舊的 F7 自訂按鍵沒遷移（#9）
- 在 `FMLClientSetupEvent`（`enqueueWork`）做，這時 `Options.load()` 已經跑完。不能放在 `RegisterKeyMappingsEvent`：那時 `options` 還沒讀，存檔會出錯，讀檔後也會被蓋掉。
- 只在 `OPEN.isDefault()` 時遷移（玩家已經設過新按鍵就不動）。讀 `options.txt` 的 `key_key.lunchtime_ai.open`，有就 `OPEN.setKey(...)`、`KeyMapping.resetMapping()`、`options.save()`。
- 事件時序先查證，跟上面描述不同就停下來回報。

## 驗收
- `compile.sh` 編得過；完整測試全過。
- 純 Java 測試：舊按鍵行的解析（有舊行、沒有舊行）；`BareItemIdsTest` 行內 code 案例。
- 實機：上面 1～6 各測一次。第 1 項另測多則短回覆，以及黏在底部時點圖示。

## 邊界
- 可改：`client/AdvisorScreen.java`、`client/MarkdownView.java`、`client/BareItemIds.java`、`client/LocalStructures.java`、`client/ClientEvents.java`、相關測試。
- 改動 +150 行以內（不含測試）。超過先停下來說明。
- 禁止順手重構、禁止改清單外的行為。不要 commit。
