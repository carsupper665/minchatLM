# fix-09 專用伺服器：白名單直接拒絕、加入後即時切換、舊 session 不汙染新對話

- 級別：正常　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。
- 來源：玩家回報（2026-12-06），都在專用伺服器上發生。

## 做什麼
1. **沒在白名單的人改用本機 AI，而不是被拒絕**：`AiMode.onProbeStatus` 看到 `serverAi=false` 一律 `goLocal`。改成分兩種：
   - 伺服器有裝 mod 且有開 AI，但這個玩家沒權限 → 不切本地，顯示伺服器的拒絕訊息（`denyMessage`），狀態列寫「沒有權限」。
   - 伺服器關掉 AI（`serverAiEnabled=false`）或沒裝 mod → 照舊切本地。
   - 伺服器 STATUS 要能分辨兩種（例如加欄位 `serverAiReasonCode`），舊伺服器沒有欄位時照舊。
2. **加入白名單後要重連才切回伺服器**：`/aiwl add`（以及 `on`、`reload`）讓某個在線玩家獲得權限時，伺服器主動推一則 STATUS 給他；用戶端收到「現在允許」就切到 SERVER，不用重連。反過來失去權限時也推，用戶端顯示拒絕。
3. **舊 session 載不回來、壓縮也失敗，新問題被塞進舊紀錄**：專用伺服器上，玩家留著舊的 CLI session（`SessionStore` 存的 resume id），重開服或常駐 CLI 重開後 resume 失敗（`CliBackend.isResumeMiss`），接著 compact 也失敗，結果新問題接在舊的 `ConversationStore` 歷史後面，但 CLI 那邊是新的空 session。先用測試重現（mock CLI：resume 回「session not found」、compact 失敗），再修成其中一種一致的行為並在回報寫原因：
   - resume 失敗 → 清掉失效的 resume id，把本地歷史摘要（或最近幾輪）當開頭送進新 session，畫面上提示「舊對話已無法接續，已開新 session 並帶入摘要」；或
   - 直接開新對話（像 `/new`），舊歷史保留可復原。
   - 不管哪種，壓縮失敗不能讓這一輪卡住或把錯誤吞掉。

## 驗收
- 有測試：沒權限的玩家收到的 STATUS 帶「無權限」代碼，`AiMode` 遇到它不進 LOCAL；伺服器關 AI 時仍進 LOCAL；舊格式 STATUS 行為不變。
- 有測試：玩家在線時被加進白名單，伺服器對他送出 STATUS（serverAi=true）；被移除時送出 serverAi=false。
- 有測試：resume 失敗＋compact 失敗的情況下，新問題拿到正常回覆，失效 resume id 被清掉，下一輪不再嘗試舊 id，玩家看得到發生了什麼。
- 完整測試＋`--pure` 通過。

## 邊界
- 路徑在 `src-server/minechatlm/`、`src-client/minechatlm/client/`，測試在 `tests/minechatlm/`。
- 可改：`AiMode.java`、狀態 JSON 產生處（`StatusJson` 等）、`Whitelist.java`（只加推送）、`AskService.java`、`CliProvider.java`、`CliBackend.java`（只限 resume 失敗處理）、`SessionStore.java`（只限清 resume id）、新測試、`scripts/run-tests.sh`（只加測試）。不要改 `CliResident.java`（別張票在改）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +150 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
