# fix-02e 已取得名額的玩家可各自執行提問

- 級別：正常　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。

前置票：fix-02c、fix-02d（都已合併）。

## 改動範圍

切換 AskService 的派工，使每個獲准 session 能獨立前進；同玩家的提問保持順序。以 session 名額作為玩家並行上限，移除跨玩家的等待數和提示。

## fix-02c 審查留下的注意事項（2026-12-05）
- fix-02c 的 `PlayerPipeline` 目前只記 cancel token，命令順序其實靠全域單一 worker。這張要讓每個 pipeline 有自己的序列佇列。
- `CliProvider.bind(resolved, player)` 用玩家 UUID 當 conversationId，`close()` 會 `CliResident.end(uuid)`。各 pipeline 自己跑之後，`/new` 後舊 pipeline 還在跑的那輪和新 pipeline 會共用同一個常駐 slot，舊 handle close 可能殺掉新的那輪。要嘛常駐 slot 以 handle 區分，要嘛等舊輪結束才開新的；有測試。
- `isCompacting()` 和 `beginAsk()` 分兩次呼叫，現在靠 `AskService` 類別鎖才原子。拿掉或縮小類別鎖時，合成一個操作。
- 外部直接 `synchronized(pipeline)`，而 `finishAsk` 在鎖內等 `ConversationStore` 寫檔。拿掉類別鎖時一併評估，可把鎖封進 `PlayerPipeline`。

## 驗收

- [ ] 以假 CLI 卡住 A，B 在釋放 A 前完成提問；A 的第二則仍按序完成。兩人同時使用定位工具時各自拿到正確位置。
- [ ] 關服再啟動後，舊 worker 的完成通知不能寫入新對話或釋放新名額。常駐 CLI 回收後，仍在線且持有名額的玩家可續問。
- [ ] 檢查 provider 是否在整輪呼叫期間持有跨玩家鎖，僅調整確實阻擋 B 的部分。
- [ ] （fix-01 審查發現的舊問題）shutdown 插在受理提問與送進 worker 之間時，不會用舊 epoch 在新執行器上跑、等待計數不會永久多 1、該玩家仍受 busy 保護。
- [ ] （fix-01 審查發現的舊問題）受理後擷取上下文（`capture()`）丟例外時，不扣配額、不留冷卻，並釋放 busy。

## 邊界

- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`AskService.java`、fix-02c 的玩家 pipeline、fix-02b 的 provider 與 `CliResident.java`（只限拿掉確實擋住別的玩家的鎖，以及上面常駐 slot 的區分）、新測試、`scripts/run-tests.sh`（只加測試）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +150 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
