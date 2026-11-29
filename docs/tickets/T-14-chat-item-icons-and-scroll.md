# T-14 聊天物品小圖示、開合成面板捲動跳位、回到底部按鈕

- 優先級：P1　級別：正常（前端 UI）　依賴：無

## 現況（玩家回報）
1. 本地模式的回覆裡，物品會顯示成可點的小圖示，點下去會打開合成面板；同一個包連 server 跑時，回覆裡沒有小圖示。
   - 原因推測：用戶端 `MarkdownView` 只認 `[item:modid:id]`。system prompt 只說「可用」這個語法，卻要求提到物品時寫「稻米（森羅物語：廚房，kaleidoscope_cookery:rice）」這種裸 id。換了 CLI 或模型，就可能只寫裸 id，用戶端就不畫圖示。server 端沒有改寫回覆文字的程式。
2. 點小圖示打開合成面板後，聊天內容會往上跳。原因是 `layoutChrome()` 在面板打開時會縮小聊天欄寬度（`maxChatWin` 扣掉 `reservedPanel`），文字重新換行後內容變高，`scroll` 數值卻沒變；面板關掉時也一樣。
3. 往上捲之後，沒有按鈕可以直接回到最新訊息。

## 做什麼
1. **裸 id 也顯示圖示**（`MarkdownView` 行內解析）：一般文字裡的 `modid:path`，如果在用戶端 `BuiltInRegistries.ITEM` 裡存在（不是 air），就在 id 文字前面加上同樣可點的物品圖示，id 文字保留。行內 code 和 code block 裡的不要處理。`[item:...]` 的行為不變。
2. **prompt 一致**：`SessionPrompt.systemPrompt()` 把「可用 [item:modid:id] 語法」改成「提到物品時用 [item:modid:id]，用戶端會顯示可點的圖示」，範例改成 `稻米（森羅物語：廚房）[item:kaleidoscope_cookery:rice]`。只改這兩處文字。
3. **重排時保住閱讀位置**：聊天欄寬度改變（開關合成面板、拖分隔線、調字級）而重新排版時，如果原本貼在底部就繼續貼底；否則記下畫面頂端是哪個泡泡、在泡泡內的比例位置，排版後捲回同一個位置。
4. **回到底部按鈕**：聊天分頁沒有貼在底部時（`scroll < maxScroll - 24`），在聊天欄右下角、輸入框上方顯示一個小圓按鈕（↓）。點下去捲到底，並重新設定 `stickToBottom`。樣式沿用現有 `UiDraw`／`UiTheme`，hover 要有回饋。

## 邊界
- 可改：`MarkdownView.java`、`AdvisorScreen.java`、`SessionPrompt.java`（只限上面兩處文字），必要時 `UiDraw.java`。
- 不要動 recipe 面板內部、網路、server 邏輯。
- 改動量約 +150 行以內。

## 驗證
- 純邏輯（裸 id 擷取並排除 code）能抽成純函式就加測試，放進 `scripts/run-tests.sh --pure`。
- 實機：server 模式的回覆有圖示；點中間某則訊息的圖示，畫面不跳；往上捲出現 ↓，點了回到底部。
