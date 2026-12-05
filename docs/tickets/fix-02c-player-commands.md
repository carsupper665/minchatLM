# fix-02c 每位玩家的聊天命令由同一條 pipeline 處理

- 級別：正常　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。

前置票：fix-02a、fix-02b（都已合併）。fix-02a 的名額在 `SessionManager.java`，`AskService.closeSession` 是登出和 `/ai close` 共用的關閉路徑；pipeline 的 close 要接在這裡。fix-02d 也已合併：ask id 由 `AskService` 明確傳給 `CliProvider.ask`，pipeline 要照樣往下傳。

## 改動範圍

將已核准 session 的 ask、new、undo、compact 接到該玩家的 pipeline。它持有對話 handle、當輪狀態及命令順序；Session Manager 只負責身分與名額。先沿用單 worker，讓行為變更能單獨驗證。

## 驗收

- [ ] F7 與指令入口對同一 UUID 使用同一段歷史；new 沿用名額，undo 維持現有復原期限，compact 與提問的互斥保留 fix-01 的冷卻語意。
- [ ] 固定慢回覆，切換對話後才送達的舊回呼無法寫入新歷史或續接 ID。提問例外後仍可繼續操作該 session。
- [ ] 遷移一份狀態就移除原先對應的 busy 記錄；沿用 ConversationStore、SessionStore 的檔案格式。
- [ ] （fix-02b 審查留下）`CliProvider` 已關閉的 handle 呼叫 `ask`／`compact` 時，現在由 `ensureOpen()` 丟 `IllegalStateException`。pipeline 在 new 時 close handle 後，剛好晚到的 ask 不能讓例外冒到 `AskService`：改成回傳失敗結果（`CliProvider.java` 這部分可改），玩家看到正常的錯誤訊息。
- [ ] （2026-12-05 審核紀錄）壓縮時的系統提示只在真的要走「摘要後開新 session」時才建立；原生 `/compact` 成功時不讀 Minecraft 版本。驗法：沒初始化遊戲版本的獨立 JVM，經公開入口對支援原生壓縮的 mock CLI 做 compact，要成功。

## 邊界

- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：新的玩家 pipeline 類別、`AskService.java`、`CliProvider.java`、`CliBackend.java`（只限上面兩條 provider 相關驗收）、fix-02a 的 Session Manager（只限接線）、新測試、`scripts/run-tests.sh`（只加測試）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +200 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
