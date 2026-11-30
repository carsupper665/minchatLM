# T-28 grok 工具審核沒生效（等真實資料）

- 優先級：P1　級別：輕量　依賴：錄到真 grok 的權限請求　建議 worker：之後再定
- 來源 issue：#3
- 版本號：票內不改，主控合併驗收時統一升。

## 背景
常駐 grok 建 session 時帶 `_meta.yoloMode=true`（`CliResident.java:430`），grok 全部自動放行，`ToolPolicy` 與 `approve()` 不會被呼叫。
標準 ACP 的 `toolCall` 可能只有 `title`／`kind` 沒有 `name`；`ToolPolicy.java:15` 的 `ALLOWED` 是 Claude 風格的名稱（`WebSearch`、`mcp__mine_chat_lm_kb__…`）。真 grok 的工具名稱與權限選項格式都可能不同，所以先錄資料再改。

## 做什麼
1. 先錄一筆真 grok 的權限請求（KB 工具一筆、網路搜尋一筆、終端機一筆），存成 `tests/fixtures/grok-acp/permission-*.jsonl`（使用者登入 grok 後，由主控錄）。
2. 拿掉 `yoloMode=true`。
3. 依錄到的欄位：
   - `CliResident.approve()` 取工具名稱的方式改成讀實際的欄位。
   - `ToolPolicy` 的 `ALLOWED` 調整成也能比對 grok 的工具名稱格式。
   - `AcpClient.pickAllow`（約 253-269 行）若 grok 的選項 `kind` 不是 `allow_once`／`reject_once`，照實際值調整。
4. 測試改用錄下來的請求重播，取代 mock 裡沒有名稱的請求。

## 驗收
- 重播測試：KB 工具與網路搜尋被放行、終端機被擋。
- 實機（使用者測）：grok 問一題會用到 KB 工具的問題，不會卡權限；要求開終端機時被擋並改用通用工具。

## 邊界
- 可改：`CliResident.java`、`ToolPolicy.java`（只限取名稱與 `ALLOWED` 的比對格式）、`AcpClient.java`（只限 `pickAllow`）、相關測試與 fixture。
- 改動 +60 行以內（不含測試）。不要 commit。
