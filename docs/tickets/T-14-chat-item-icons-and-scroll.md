# T-14 聊天物品小圖示、開合成面板不跳、回到底部按鈕

- 優先級：P1　級別：正常（前端 UI）　依賴：無　worker：codex `gpt-6.2-sol` medium（自主期間 Claude 額度不足，改用 codex）
- 上一版 review 結果：沒有問題，這次照原設計重做。

## 問題（玩家回報）
1. 本地模式的回覆裡，物品會顯示成可點的小圖示，點下去會開合成面板；連 server 時沒有小圖示。
   - 原因：用戶端 `MarkdownView` 只認 `[item:modid:id]`。prompt 只說「可用」這個語法，範例卻要 AI 寫裸 id（`kaleidoscope_cookery:rice`）。換了 CLI 或模型，就可能只寫裸 id。
2. 點圖示打開合成面板後，聊天往上跳：面板打開時聊天欄變窄、重新換行，內容變高，但 `scroll` 沒調整。關掉時也一樣。
3. 往上捲之後，沒有按鈕可以回到最新訊息。

## 做什麼
1. **裸 id 也顯示圖示**：一般文字裡的 `modid:path`，用戶端 registry 查得到（不是 air）就在前面插入同樣可點的圖示，id 文字保留。行內 code、code block、網址、時間（10:30）不處理。候選 id 的判斷抽成純函式並加測試。
2. **prompt**：`SessionPrompt.systemPrompt()` 改成「提到物品時用 [item:modid:id]，用戶端會顯示可點的圖示」，範例改成 `稻米（森羅物語：廚房）[item:kaleidoscope_cookery:rice]`。只改這兩處。
3. **重新排版時保住位置**：寬度或字級改變時，原本貼底就繼續貼底；否則記住畫面頂端的泡泡和泡泡內的比例，排完捲回原位。
4. **↓ 按鈕**：聊天分頁沒貼底時，在聊天欄右下角、輸入框上方顯示圓形 ↓ 按鈕，hover 有回饋，點了捲到底。

## 版本號
r42 → r43：`compile.sh`、`scripts/compile.box.sh`、`src-server/META-INF/neoforge.mods.toml`、`MineChatLm.VERSION`、`README.md`。

## 驗收
- `compile.sh` 產出 `mine-chat-lm-1.0.0-beta2.6r43.jar`，完整測試通過，純函式測試放進 `--pure`。
- 實機（你測）：server 模式回覆有圖示；點中間某則的圖示，畫面不跳；往上捲出現 ↓，點了回到底部。

## 邊界
- 路徑：用戶端在 `src-client/minechatlm/client/`，`SessionPrompt.java` 在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`MarkdownView.java`、`AdvisorScreen.java`、`SessionPrompt.java`（只限兩處文字）、新的純函式類別與測試、`scripts/run-tests.sh`（只加測試）、版本號五處（只改版本字串）。
- 不動 recipe 面板內部、網路、server 邏輯。改動量 +150 行以內（不含測試）。不要 commit，我代為 commit。
