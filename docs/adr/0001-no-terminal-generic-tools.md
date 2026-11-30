# 0001 AI 不能用終端機，只用 mine_chat_lm_kb 的通用工具＋工具審核

- 日期：2026-11-30
- 狀態：已採用（工具審核在 T-21 實作）

## 背景
實機上 AI 遇到知識庫沒有的問題，會開終端機 grep、寫 Python 翻 jar，Windows PowerShell 還會亂碼；推理前後矛盾，附魔名稱憑記憶講。玩家的伺服器電腦讓 AI 任意執行指令也有風險。

## 決定
- AI 不能用 shell、不能寫檔或改檔、不能讀工作資料夾外的檔。
- 查資料一律用 `mine_chat_lm_kb` 的**通用工具**（`list_files`、`read_file`、`resolve_tag`、`lookup_lang`、`find_references`、`find_mod_class`、`read_class_source`、地圖查詢等），不為每種問題做專用工具；查法寫在通用 skill `mine-chat-lm-research`。
- 一個 Java 類別的**工具審核規則**，所有 CLI 路徑共用：准 MCP 工具、網路搜尋／讀網頁、玩家上傳的截圖（只限上傳資料夾）；其餘擋下，回「請改用 mine_chat_lm_kb 的通用工具」。擋下時寫 log、狀態分頁顯示次數與最近一筆，不在遊戲裡跳核准。
- 接法：grok／claude 的 ACP 由 `AcpClient` 的核准回呼呼叫規則；claude 單次模式用 `--settings` 掛 `PreToolUse` hook（同一份規則產生）；codex 走 app-server 的核准請求（見 0002）。

## 後果
- 通用工具要夠用，否則 AI 會卡住；所以工具審核排在通用工具之後才做。
- 新的查詢需求優先擴充通用工具或 skill，不加專用工具。
