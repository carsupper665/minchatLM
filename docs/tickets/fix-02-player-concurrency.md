# fix-02 玩家 session 與 CLI 重構索引

整系列依 [fix-01 提問受理](fix-01-ask-admission.md) → fix-02a 至 fix-02e → [fix-03 圖片處理](fix-03-image-worker.md) → [fix-04 會話存檔](fix-04-atomic-session-save.md) 交付，對應原審查 1 → 2 → 4 → 3。此頁是索引，五張子票各有自己的改動與驗收。

| 票號 | 完成後可驗證的行為 | 技術前置 |
|---|---|---|
| [fix-02a](fix-02a-session-admission.md) | 依白名單與 UUID 核發 session 名額 | fix-01 |
| [fix-02b](fix-02b-cli-provider.md) | 從遊戲與獨立測試呼叫同一個 CLI provider | 無 |
| [fix-02c](fix-02c-player-commands.md) | 每位玩家的聊天命令由同一條 pipeline 處理 | fix-02a、fix-02b |
| [fix-02d](fix-02d-tool-context.md) | 讓定位工具取回本輪提問的玩家上下文 | 無 |
| [fix-02e](fix-02e-player-execution.md) | 已取得名額的玩家可各自執行提問 | fix-02c、fix-02d |

## 邊界與待定事項

遊戲 JVM 內由 Session Manager 核發玩家名額，玩家 pipeline 決定對話命令的順序，provider 封裝現有 CLI 子進程與協定。每張票只處理表中的一項行為，從遊戲的正常入口或獨立 CLI 測試驗收。

已定案（2026-12-05）：名額上限設定 `maxSessions` 預設 0＝不限；玩家下線馬上釋放名額。CLI 子進程的閒置回收與玩家名額是兩個生命週期。

fix-02b 與 fix-02d 都會改 `CliBackend`、`CliResident` 等 CLI 檔，不同時派；先 fix-02b，合併後再派 fix-02d。
