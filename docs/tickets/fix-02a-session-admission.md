# fix-02a 依白名單與 UUID 核發 session 名額

- 級別：正常　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。

前置票：fix-01。

## 改動範圍

把 F7 和遊戲聊天指令接到同一個 Session Manager。每次先依模式檢查權限，再沿用或原子地取得一個玩家名額。沿用現有提問執行方式，此票只改准入。

## 驗收

- [ ] 上限設為 2，A、B 即使閒置也持有名額；C 立刻收到滿額回覆，沒有排隊、啟動 CLI、扣額或冷卻。A 可續問或開新對話。
- [ ] 同一 UUID 同時申請只占一席；兩個 UUID 搶最後一席恰有一個成功。拒絕、建立失敗與重複關閉都不會漏還或多還名額。
- [ ] `AiConfig` 新增 `maxSessions`（現在沒有這個設定），預設 0 代表不限，舊伺服器行為不變。
- [ ] 玩家下線馬上釋放名額（掛在 `ServerEvents.onLogout`，跟現有的 `CliResident.end` 放一起）；重新上線要重新取得名額，對話歷史保留。用下線、明確關閉、關服與測試指定容量驗證生命週期。

## 邊界

- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：新的 Session Manager 類別、`AskService.java`（只限接入准入）、`ServerEvents.java`（只限登出釋放）、`AiConfig.java`（只加 `maxSessions` 欄位）、聊天指令入口檔、新測試、`scripts/run-tests.sh`（只加測試）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +150 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
