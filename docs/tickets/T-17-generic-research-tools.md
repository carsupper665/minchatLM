# T-17 通用查資料工具 + 通用 skill（取代「附魔專用工具」）

- 優先級：P1　級別：正常　依賴：T-16（原版資料）

## 背景
實機問「鑽石菜刀能上哪些附魔」，AI 沒有能讀 jar 資料檔的工具，只好用終端機 grep、寫 Python，推理還前後矛盾。
使用者的方向：不要每種問題做一支專用工具，要給**通用的基礎工具**（能翻程式碼、翻資料），再用 **skill** 教 AI 怎麼查，輕量好用。

## 做什麼
1. **四個通用工具**（`KbTools` 分派，`scripts/lunchtime-kb-mcp` 同步）
   - `list_mods`：已載入的模組清單，包含 mod id、顯示名、版本、jar 檔名，可用關鍵字過濾。用 NeoForge `ModList`。
   - `list_files(pattern)`：在所有 jar（原版＋模組）裡找資源檔，glob 寫法如 `data/*/enchantment/*.json`、`data/*/tags/item/**`，標出每個檔來自哪個 mod，有上限。
   - `read_file(path)`：讀資源檔內容（JSON、lang、txt），太長就分段（offset）。同一路徑被多個 jar 提供時，列出全部來源，並標出哪個生效。
   - `resolve_tag(tag, registry)`：把 tag 完整展開成 id 清單，處理 `#` 巢狀、多 jar 合併、`replace`。
   - 讀 jar 的方式沿用 T-16 的 `KbReadSource`（原版 extra jar＋mods），不要另寫一套。純邏輯（glob 比對、tag 合併展開、分段）抽成純 Java 並加測試。
2. **玩家指定物品的程式碼索引**：玩家訊息裡出現 `[item:modid:id]` 時（T-18 會用遊戲內熱鍵插入），prompt 附上一小段索引：模組名、版本、jar，以及物品／方塊／方塊實體類別名。沿用 `ModCode` 既有的查找邏輯，不要另寫。
3. **通用 skill `lunchtime-research`**（一份 SKILL.md，約 40 行，隨 jar 打包）
   - 教 AI 查機制：1.21 的資料放在哪（`data/<ns>/enchantment`、`loot_table`、`recipe`、`tags`、`worldgen`…），什麼時候看資料檔、什麼時候看程式碼，用上面的工具，不要開終端機。
   - 附一個範例流程：附魔 → `read_file` 附魔 JSON → `resolve_tag` 展開 `supported_items`／`primary_items` → 比對 `#minecraft:in_enchanting_table`、`#minecraft:treasure`、`exclusive_set`。
   - `McpSupport.writeProjectConfig` 把 skill 寫到工作資料夾裡各 CLI 讀得到的位置：Claude Code `.claude/skills/<name>/SKILL.md`、Codex `.agents/skills/<name>/SKILL.md`。grok 要用官方文件確認，查不到就照實寫，不要猜。另外確認 mod 啟動 CLI 的參數不會擋掉專案 skill。
4. system prompt 最多加一句：查機制先看 lunchtime-research skill，用通用工具。

## 驗收
- 純 Java：用 testenv 的原版 extra jar 測。`list_files("data/minecraft/enchantment/*.json")` 有 42 筆；`resolve_tag("minecraft:enchantable/sharp_weapon", "item")` 包含 `minecraft:diamond_sword` 和斧頭；`read_file` 分段正確。jar 不存在時自動略過；另外寫小範例測試放進 `--pure`。
- `McpScriptSyncTest` 通過，兩邊工具清單一致。
