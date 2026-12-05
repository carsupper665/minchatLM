# fix-06 半途上傳的圖片與移出白名單的名額

- 級別：輕量　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。
- 來源：fix-03、fix-02a 審查查到的舊問題（2026-12-05），不是那兩張造成的。
- 依賴：fix-02a、fix-03（已合併）。和 fix-02e 同時派（2026-12-05 決定），只碰 `AskService.shutdown()`，合併時由主控處理衝突。

## 做什麼
1. **傳到一半的圖片留在記憶體**：`ImageInbox` 的靜態 `MAP` 只在下一個封包進來時由 `AiDispatch.evictOld()` 清。用戶端送了分段卻沒送 `ASK`（例：上傳到一半離開世界），資料會一直留著，每位玩家最多約 8 槽 × 256 段 × 28 KB ≈ 57 MB。
   - 加 `ImageInbox.clearAll()`，在 `AskService.shutdown()` 呼叫。伺服器關閉和離開單人世界若有一條沒經過 `shutdown()`，在那條也補呼叫，回報裡寫明。
2. **移出白名單不放名額**：持有名額（fix-02a `SessionManager`）的玩家被移出白名單（`/aiwl remove` 或對應指令）時，呼叫 `AskService.closeSession(uuid)`，名額立刻放出，不用等他下線。對話紀錄保留（跟登出一樣）。

## 驗收
- 某個請求送了分段、沒送 `ASK`，呼叫 `AskService.shutdown()` 後 inbox 是空的；有測試。
- 持有名額的玩家被移出白名單後，別的玩家馬上能拿到該名額，被移出玩家的紀錄還在；有測試。
- 完整測試＋`--pure` 通過。

## 邊界
- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`ImageInbox.java`（只加 `clearAll`）、`AskService.java`（只限 `shutdown` 的呼叫）、白名單指令入口檔（只加 `closeSession` 呼叫）、新測試、`scripts/run-tests.sh`（只加測試）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +30 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
