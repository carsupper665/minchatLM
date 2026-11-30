# T-21 工具審核（擋終端機，只准通用工具）

- 優先級：P1　級別：正常　依賴：T-22（codex 核准點）、T-17a～c（通用工具）、T-25　worker：codex `gpt-6.2-sol` medium
- 決定：見 `docs/adr/0001-no-terminal-generic-tools.md`（使用者定案 Q9、Q18～Q20）。

## 做什麼
1. **規則類別 `ToolPolicy`**（一個 Java 類別，所有路徑共用）：輸入工具種類與細節（工具名、指令、路徑、網址），回准／擋與理由。
   - 准：`mine_chat_lm_kb`（含 `_acp`）的 MCP 工具；網路搜尋、讀網頁；讀玩家上傳的截圖（只限上傳資料夾，路徑 normalize 後必須在裡面）。
   - 擋：shell／指令執行、寫檔、改檔、其他讀檔、其他 MCP 伺服器。
   - 擋下時回給 AI：「請改用 mine_chat_lm_kb 的通用工具」。
2. **接到三條路徑**：
   - ACP（grok、claude acp）：`AcpClient.pickAllow` 從「一律允許」改成呼叫 `ToolPolicy`，擋下時選拒絕選項。
   - claude 單次模式：啟動參數加 `--settings`，掛 `PreToolUse` hook 腳本（由 `ToolPolicy` 產生規則，寫到工作資料夾；參考使用者另一個專案 agent-and-pet-and-wall 的 danger hook 寫法，hook 的輸入輸出格式用 `claude --help` 與官方文件確認）。
   - codex：`CliResident.approve()` 改成呼叫 `ToolPolicy`。
3. **記錄**：擋下時寫 log（玩家、CLI、工具、理由）；狀態分頁顯示「被擋次數」與最近一筆。不在遊戲裡跳核准。
4. 版本號下一號（五處）。

## 測試（外部服務，照全域規定）
- `ToolPolicy` 純 Java 測試：各種工具名／指令／路徑（含 `..` 穿越、上傳資料夾外的截圖）。
- ACP 與 codex 的核准請求、claude hook 的輸入：用錄下來的真實請求（codex 用 `tests/fixtures/codex-app-server/turn-success.jsonl` 裡的 `requestApproval`；grok／claude 的 ACP `session/request_permission` 與 claude hook 輸入要實際錄，錄不到就在報告列出，不手寫）。
- contract test：`MINE_CHAT_LM_CONTRACT=1` 才跑，實際叫 CLI 執行一個 shell 指令，確認被擋。

## 驗收
- 完整測試通過。
- 實機（使用者測）：三家 CLI 各問一個會想開終端機的問題，AI 被擋後改用通用工具；狀態分頁看得到被擋次數。

## 邊界
- 可改：新的 `ToolPolicy.java`、`AcpClient.java`（只限 pickAllow）、`CliBackend.java`（只限 claude 單次模式加 `--settings`）、`CliResident.java`（只限 approve）、`McpSupport.java`（只限寫 hook 腳本／設定）、狀態分頁顯示（`AiS2C`／`AdvisorScreen` 只限顯示被擋次數與最近一筆）、測試與 fixture、`scripts/run-tests.sh`、版本號五處。
- 改動量 +300 行以內（不含測試與 fixture）。不要 commit。
