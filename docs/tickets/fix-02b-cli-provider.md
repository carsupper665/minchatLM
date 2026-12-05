# fix-02b 從遊戲與獨立測試呼叫同一個 CLI provider

- 級別：正常　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。

前置票：無。

## 改動範圍

從現有 CliBackend 的實際呼叫處抽出一個 provider 入口，沿用 CliResident、Codex app-server、ACP 與一次性後端。呼叫端傳對話 handle、提示、附件及進度接收器。玩家驗權、遊戲座標與名額留在上層。

## 驗收

- [ ] 正常遊戲入口經同一個 provider 完成提問與續問；既有 CLI 參數、工具審核與串流測試通過。
- [ ] 獨立測試入口可直接用 mock CLI 執行開啟、提問、續問、壓縮、關閉；替換成已安裝及登入的真 CLI 可跑同一段流程，無須啟動 Minecraft 或載入世界。
- [ ] 沿用現有 CLI 協定與 mock 腳本。測試涵蓋 CLI 退出或逾時後關閉 handle；真 CLI 測試由執行者明確啟用。

## 邊界

- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：新的 provider 類別、`CliBackend.java`、`CliResident.java`、`CodexAppServer.java`、`AcpClient.java`（只限抽出入口，不改協定）、`AskService.java`（只限改呼叫處）、新測試、`scripts/run-tests.sh`（只加測試）。`scripts/mock-*` 不改。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +250 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
