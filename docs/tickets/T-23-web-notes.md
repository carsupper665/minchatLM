# T-23 網路筆記：save_web_note

- 優先級：P1　級別：正常　依賴：T-17a（讀筆記用 `list_files`／`read_file`）　worker：agy `gemini-4-argon-medium`（在獨立 worktree 平行做）
- 決定（使用者定案）：不做教學快取，改做網路筆記。AI 查網路後，把重點記成筆記，之後先查筆記。

## 做什麼
1. **MCP 工具 `save_web_note(modid, topic, url, mod_version?, points)`**（走 `KbTools.dispatch`，`scripts/mine-chat-lm-kb-mcp` 同步，屬於需要遊戲在跑的工具）：
   - 寫到 `config/mine-chat-lm/notes/web/<modid>/<topic>.md`（`AiConfig.root()` 底下）。內容：標題、網址、日期（`YYYY-MM-DD`）、模組版本（沒給就從 `ModList` 查已載入的版本）、重點（`points`，條列）。**不存整頁**：`points` 總長上限 2000 字，超過回錯誤。
   - 同一個 `<modid>/<topic>` 再存一次就覆寫（更新日期）。
   - `modid`、`topic` 只允許 `[a-z0-9_.-]`（topic 另外允許中文字），不能有 `/`、`..`；檔案路徑必須落在 `notes/web/` 底下（防路徑穿越）。
   - **原子寫入**：筆記先寫同資料夾的暫存檔再 `ATOMIC_MOVE` 覆蓋。
   - **索引 `notes/web/INDEX.md`**：一行一筆 `- <modid>/<topic> | <日期> | <模組版本> | <網址>`，依 modid、topic 排序。每次存筆記後重建：用 `synchronized`（同一 JVM 內序列化），掃 `notes/web/*/*.md` 的檔頭重建整份，暫存檔＋`ATOMIC_MOVE`。這樣筆記與索引就算中途失敗也能從筆記重建，不會半份。
   - 模組更新不刪舊筆記；AI 從索引的模組版本自己判斷要不要重查。
2. **讀筆記**：`list_files`／`read_file` 的來源加上 `config/mine-chat-lm/notes/`，路徑以 `notes/web/...` 呈現（例如 `read_file("notes/web/INDEX.md")`），mod 欄標 `notes`。沿用 `KbResources` 讀資料夾，不另寫。
3. `SessionPrompt.evidencePolicy()` 加一句：查網路前先 `read_file("notes/web/INDEX.md")` 看有沒有筆記；查了網路就用 `save_web_note` 記重點。

## 版本號
**這張不改版本號**（平行做，合併時由主控統一升）。

## 驗收
- 純 Java（暫存資料夾）：寫筆記、覆寫、索引內容與排序、非法 modid／topic／穿越路徑被擋、`points` 超長被擋、暫存檔不殘留；放進 `--pure`。
- `McpScriptSyncTest`、完整測試通過。
- 實機（使用者測）：問一個要查網路的模組問題，AI 存了筆記；再問一次，AI 先讀筆記。

## 邊界
- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：新的筆記類別、`KbTools.java`（只限新工具與 `list_files`／`read_file` 來源加 notes）、`scripts/mine-chat-lm-kb-mcp`（只限新工具）、`SessionPrompt.java`（只限一句）、`tests/minechatlm/` 新測試與 `McpScriptSyncTest`、`scripts/run-tests.sh`（只加測試）。
- 改動量 +200 行以內（不含測試）。不要 commit。
