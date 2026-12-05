# fix-02d 讓定位工具取回本輪提問的玩家上下文

- 級別：正常　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。

前置票：無。fix-02b 已合併：遊戲端提問改走 `CliProvider`（`bind(cli, uuid, …)` 拿 handle，`ask`／`compact` 沒有地方帶「當輪請求識別值」，要在這裡加參數或 context 物件）。

## 改動範圍

在遊戲主執行緒擷取座標與維度。沿 CLI、MCP 代理、KbGateway 到定位工具傳遞可核對的身分。讓常駐 CLI 的 handle 能辨識當輪請求，逐一取代 ActiveAsk.current() 的讀取。

## 驗收

- [ ] 用兩份不同維度與座標的重疊請求驗證各自結果；過期或不匹配的識別值無法讀到另一輪位置。
- [ ] 一次性 CLI、同一常駐 CLI 的第二輪都能定位；缺少識別值時，只保留能明確歸屬的既有行為。請求失敗或完成後清掉當輪記錄。
- [ ] 若代理腳本改動，同步內嵌副本並執行 McpScriptSyncTest。此票維持現有 worker 數。

## 邊界

- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`ActiveAsk.java`、`AskService.java`（只限在主執行緒擷取位置）、`CliProvider.java`、`CliBackend.java`、`CliResident.java`、`CodexAppServer.java`、`AcpClient.java`（只限傳遞識別值）、`McpSupport.java`、`KbGateway.java`、`scripts/mine-chat-lm-kb-mcp` 與其內嵌副本、`locate/` 下讀 `ActiveAsk` 的檔、新測試、`scripts/run-tests.sh`（只加測試）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +200 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
