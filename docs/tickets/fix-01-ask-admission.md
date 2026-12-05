# fix-01 壓縮期間拒收提問時保留原冷卻

- 級別：正常　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。

修復順序 1/4，對應架構審查第 1 項。

## 現象

[AskService.ask](../../src-server/minechatlm/AskService.java) 先更新 lastAskEpochMs、asksToday、imagesToday，再呼叫 beginAsk。若玩家正在壓縮，拒收分支退回兩個計數，但留下本次時間戳記。玩家因一則未受理的問題進入冷卻。

## 改動範圍

- 修改 AskService 的提問受理順序。玩家取得提問資格後才提交配額及冷卻；冷卻、每日上限或圖片上限拒收時都要釋放已取得的 busy hold。保留已受理提問與壓縮互斥的語意。
- 在 [AskQuotaReproTest](../../tests/minechatlm/AskQuotaReproTest.java) 用既有 FakePeer、可控制何時完成的壓縮操作及非零冷卻重現。這張票可獨立修，不必先換 executor。

## 驗收

- [ ] 壓縮期間拒收有圖提問，原時間戳、提問數、圖片數均維持原值。
- [ ] 結束壓縮後，原本符合額度與冷卻的玩家可立即重試；受理一次只記帳一次。
- [ ] 其他配額拒收路徑結束後仍可壓縮；既有 shutdown 清理測試通過。

## 邊界

- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`AskService.java`（只限提問受理與配額提交順序）、`tests/minechatlm/AskQuotaReproTest.java`、`scripts/run-tests.sh`（只加測試）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +60 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
