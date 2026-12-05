# fix-04 原子替換 sessions.json，保留最後一次完整存檔

- 級別：正常　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。

修復順序 4/4，對應架構審查第 3 項。可獨立驗證。

## 現象

[SessionStore.save](../../src-server/minechatlm/SessionStore.java) 直接覆寫包含所有玩家的 sessions.json。兩份快照已有序號保護，但寫入途中若程序終止，正式檔可能只剩部分 JSON；下次 load 解析失敗時玩家狀態無法恢復。

## 改動範圍

- 在 SessionStore.save 的 DISK_LOCK 內寫同目錄暫存檔，完整關閉後用原子移動替換正式檔，成功後才更新 writtenSeq。沿用現有序號檢查、JSON 格式與載入入口。
- 寫入、替換失敗或檔案系統不支援原子替換時，保留上一份正式檔、回報錯誤並清理本次暫存檔。本票處理存檔中斷，不含歷史壞檔修復。

## 驗收

- [ ] 從既有多玩家 sessions.json 載入，修改後儲存、重載，各玩家紀錄完整。
- [ ] 在暫存寫入及替換前注入失敗，舊正式檔逐位元組不變且可重新載入；後續儲存可成功。
- [ ] 兩份不同序號的快照交錯儲存，正式檔載入最新成功版本；正常與失敗路徑均不累積本次暫存檔。

## 邊界

- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`SessionStore.java`（只限 `save`）、新測試、`scripts/run-tests.sh`（只加測試）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +60 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
