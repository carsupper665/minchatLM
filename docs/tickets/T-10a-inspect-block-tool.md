# T-10a 新工具 `inspect_block`（遊戲內實測機制）

- 優先級：P1　依賴：無
- 問題：玩家問「垃圾桶（森羅物語：廚房）怎麼用」，AI 只能答「資料庫沒寫」。知識庫只有 jar 的靜態資料（語言檔、配方、tag、進度），機制寫在程式碼裡，永遠查不到。

## 做什麼
在執行中的遊戲直接檢查方塊／物品實體。只讀 registry 與類別資訊，不改世界、不在 render thread 做重事，任何例外回 `ok=false`。

回傳（沿用 `KbTools` JSON 格式）：
- `block_class` 與往上到 vanilla 的父類別鏈；`item_class`
- `has_block_entity`、`block_entity_type`、BE 類別鏈
- BE 是否實作 `Container`／`WorldlyContainer`、格數 → 能不能存物品、漏斗能不能接
- 是否 `MenuProvider`（右鍵開介面）
- `code_hints`：方塊類別與 BE 類別自己宣告的方法／欄位名，截斷

## 放哪
- 實作：新類別 `lunchtime.ai.BlockInspector`（只做檢查）
- 接線：`KbTools.dispatch` 加 `case "inspect_block"`；MCP 工具宣告照 `locate_structure` 的做法找齊
  （`scripts/lunchtime-kb-mcp` 與 `src-server/lunchtime/ai/kb/lunchtime-kb-mcp` 兩份同步）
- 伺服器與本地模式都可用

## 設計限制
- 不要再複製一份工具清單：若宣告散落多處，優先收斂成一處
- 判斷 Container、產生 code_hints 抽成純函式（只吃 `Class<?>`），方便無 testenv 測試

## 測試
- 純函式測試加進 `scripts/run-tests.sh`（含 `--pure`）
- `McpScriptSyncTest` 通過
