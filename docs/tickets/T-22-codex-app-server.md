# T-22 codex 改用 app-server（常駐，取代 exec）

- 優先級：P1　級別：正常（偏大）　依賴：無（T-21 工具審核依賴這張）　worker：agy `gemini-4-argon-medium`（獨立 worktree）
- 決定（使用者定案）：codex app-server **完全取代** `codex exec`，**常駐**，跟 grok／claude 的 ACP 常駐走同一套結構（`CliResident` 的每位玩家一個 slot、閒置回收、/new、清空、compact），之後工具審核只接一個地方。不做 read-only 過渡。app-server 在 codex 0.167.0 標示 experimental。

## 做什麼
1. **協定**：用 `codex app-server generate-json-schema`（或 `generate-ts`）產出協定定義，照它寫，不憑印象。需要的訊息：初始化、開／接續 thread、送出一輪（文字＋圖片）、串流事件（文字增量、完成、用量）、中斷、compact（協定有就用，沒有就回報）、以及伺服器發來的核准請求（指令執行、改檔）。
2. **用戶端**：新增 `CodexAppServer`（JSON-RPC over stdio，結構比照 `AcpClient`：讀寫執行緒、請求 id 對應、stderr 收集、關閉）。
3. **接進常駐**：`CliResident` 對 codex 改走 app-server（每位玩家一個 slot，跟 grok／claude 一樣的生命週期、鎖、閒置回收、/new、清空、compact）。`CliBackend` 裡 codex 的 exec 路徑（`buildCodex`、exec 的 JSONL 解析、exec 的 compact fallback）刪掉；不留 exec 退路。
4. **核准請求**：伺服器發來的核准請求先統一交給一個方法（例如 `CliResident.approve(kind, detail)`），**行為維持現在 codex exec 的預設**（worker 要查清楚現在 exec 沒帶沙盒參數時的實際行為並寫在報告），T-21 再把規則接進這個方法。
5. MCP 設定：codex 讀 MCP 的方式沿用現有（`-c mcp_servers...` 或專案設定），確認 app-server 也吃得到；網路搜尋選項（`CliWebSearch.addOptions`）也要接上。
6. 用戶端 UI 若有顯示「codex 不支援常駐」之類文字，一起改掉（只改文字）。

## 測試（外部服務，照全域規定）
- **不手寫假資料**：先實際跑 `codex app-server`，把真實的請求／回應／串流事件錄成 fixture（`tests/fixtures/codex-app-server/*.jsonl`，去掉 token、帳號等個資），測試用 fixture 回放。
- **contract test**：預設關閉，環境變數 `MINE_CHAT_LM_CONTRACT=1` 打開時實際啟動 `codex app-server` 跑一輪，確認訊息格式沒變。
- codex 額度目前用完（08:24 恢復）：初始化、開 thread 這類不耗額度的先錄；「送出一輪」的 fixture 如果因為額度錄不到，報告裡寫清楚哪幾個沒錄，**不要用手寫的代替**，主控之後補錄。

## 版本號
這張不改版本號（平行做，合併時主控統一升）。

## 驗收
- 純 Java：fixture 回放（初始化、開 thread、一輪的串流組裝、核准請求轉給 `approve`、錯誤／中斷）；放進 `--pure` 或完整測試。
- 完整測試通過；既有的 `mock-codex` 測試若依賴 exec，改成 app-server 的 mock（mock 要依 fixture 寫）。
- 實機（使用者測）：用 codex 後端連問三題，同一 thread 接續；/new 後開新 thread；閒置 15 分鐘後回收。

## 邊界
- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：新的 `CodexAppServer.java`、`CliResident.java`（只限接 codex）、`CliBackend.java`（只限刪 codex exec 路徑、改分派）、`CliWebSearch.java`（只限 codex 選項接到 app-server）、`scripts/mock-codex`、`tests/minechatlm/` 相關測試與 fixture、`scripts/run-tests.sh`（只加測試）。
- 改動量 +350 行以內（不含測試與 fixture；刪掉的 exec 程式不算）。超過先停下來說明。不要 commit。
