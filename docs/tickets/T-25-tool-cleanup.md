# T-25 舊工具整理

- 優先級：P2　級別：正常　依賴：T-17a～c（通用工具與 skill 已在）　worker：codex `gpt-6.2-sol` medium
- 決定（使用者定案 Q4e）：通用工具做好後，把重疊的舊工具併掉、拿掉寫死的提示。

## 做什麼
1. **`get_recipe`、`get_usage` 併進 `get_item`**：`get_item` 回傳裡已有或加上「產出這個物品的配方」與「用到這個物品的配方」兩欄（各有筆數上限，沿用現有上限值）；刪掉 `get_recipe`、`get_usage` 兩個工具（`KbTools.dispatch`、MCP 腳本、prompt／skill 裡的提及一起改）。
2. **`find_mod_class` 的「依名稱模式搜尋」併進 `list_files`**：`find_mod_class` 只保留「物品／方塊 id → 類別」；用名稱模式找類別改成 `list_files("**/*Trash*.class")` 這類寫法（`list_files` 要能列 `.class` 檔，`contains` 不適用於 class）。skill 與 prompt 的說明同步。
3. **`list_structures` 併進 `locate_structure`**：`locate_structure` 不帶目標（或帶 `list: true`）時回結構清單（id、中文名、模組、維度），刪掉 `list_structures`。
4. **拿掉寫死的 `plantHints`**（`KbFacts`、`KnowledgeIndex.ItemInfo.plantHints`、`KbTools.obtainArr` 的 hint 輸出）。
5. **`get_item` 的 obtain 不再看問句關鍵字**：`KbTools` 現在用正規表示式（種／獲得／掉落…）決定要不要附取得途徑，「鑽石怎麼拿」就漏掉掉落。改成一律附（有上限）。
6. 版本號 r53 之後的下一號（五處）。

## 驗收
- `McpScriptSyncTest` 更新工具清單後通過；完整測試通過。
- 純 Java：`get_item` 回傳含兩種配方欄位；`list_files` 列得到 `.class`；`locate_structure` 不帶目標回清單。
- 實機（使用者測）：問「鑽石怎麼拿」有掉落；問某物品的合成與用途一次拿到。

## 邊界
- 可改：`KbTools.java`、`KbFacts.java`（只限 plantHints）、`KnowledgeIndex.java`（只限 plantHints 欄位）、`KbFileTools.java`（只限 `.class` 列舉）、`locate/StructureTools.java`／`StructureService.java`（只限併 list_structures）、`scripts/mine-chat-lm-kb-mcp`、`SessionPrompt.java`（只限工具名稱）、skill 資源檔（只限工具名稱）、相關測試、`scripts/run-tests.sh`、版本號五處。
- 改動量淨增 +150 行以內（刪除不算）。不要 commit。
