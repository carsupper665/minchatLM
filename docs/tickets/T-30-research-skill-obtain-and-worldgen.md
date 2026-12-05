# T-30 研究 skill：「怎麼拿到某物品」「某方塊在哪生成」

- 優先級：P2　級別：輕量　依賴：T-12a、T-12b（已合併）　建議 worker：codex `gpt-6.2-sol`（medium）
- 版本號：票內不改，主控合併驗收時統一升。

## 為什麼
`get_item` 的 `obtain` 和 worldgen 途徑是**總覽，不求完整**（2026-12-05 定案）。模組很多很雜，總覽一定有漏。
所以要教 AI：總覽沒寫的時候，怎麼用通用工具一步步查下去。重點是工作流，不是再加資料。

## 工具缺口查證（主控已查，2026-12-05）
1. `list_files` 搜得到原版和 NeoForge 嗎？**搜得到。** `KbTools.fileSources()` 依序放 minecraft、neoforge、所有模組 jar，再加 `notes/`。
2. 「只在有伺服器時才有」的工具（`list_files`、`read_file`、`resolve_tag` 等）單人模式能用嗎？**能。** 玩家在遊戲裡問問題時遊戲一定在跑，單人模式也有內建伺服器，`ServerEvents.server()` 不是 null。只有遊戲沒回應時才會回「遊戲沒在執行」。
3. `resolve_tag` 查得到 worldgen 的生態域標籤嗎？**查得到。** 它用 `server.registryAccess()`，包含 worldgen 動態註冊表（例：`registry: worldgen/biome`、`tag: minecraft:is_overworld`）。
4. **唯一可能的缺口**：`list_files` 不搜世界資料夾的 `datapacks/` 和 KubeJS 腳本。`read_file` 讀 `data/...` 時會走伺服器目前的資源堆疊（看得到 datapack 覆寫），但**找不到**只存在 datapack 的新檔。這張票先不補，驗收時有實際問題因此答不出來，寫在回報裡，由主控決定要不要開新票。

## 做什麼
在 `src-server/minechatlm/skills/mine-chat-lm-research/SKILL.md` 加兩段，風格跟現有段落一樣（短、編號步驟、工具名用反引號）：

### 「怎麼拿到某物品」
1. `search_items`／`lookup_lang` 確認完整 id。
2. `get_item` 看 `recipes` 和 `obtain` 總覽。`obtain` 每筆有類型（block、entity、chest、glm、trade、worldgen、recipe…）和條件，`random` 為是代表看運氣。
3. 有 `obtain_hint` 就照它用 `loot_chances(table=...)` 查機率；有 `obtain_more` 代表總覽沒列完，照它用 `list_files(glob, contains="<id>")` 找其他資料檔，再 `read_file`。
4. 總覽和資料檔都沒有：多半是程式碼給的（機器產出、事件掉落、交易）。用 `find_references` 查 id 字串，再 `find_mod_class`／`read_class_source` 看。
5. 回答分清「確定能拿到」「有機率」「推測（資料標了推測或是看程式碼判讀）」。

### 「某方塊在哪生成」
1. `get_item` 的 `obtain` 看有沒有 `worldgen` 途徑：來源是 placed feature id，條件有高度和生態域摘要。
2. 生態域寫成「N 個生態域」或標籤時，用 `resolve_tag`（`registry: worldgen/biome`）展開。
3. 沒有 worldgen 途徑（類型不認得或模組自己寫生成）：用 `list_files("data/*/worldgen/**", contains="<方塊 id>")` 找 configured／placed feature，再用 `list_files("data/*/neoforge/biome_modifier/**", contains="<placed feature id>")` 找哪些生態域加了它，`read_file` 讀高度規則。
4. 還是找不到：可能是程式碼生成，用 `find_references` 查方塊 id。
5. 要實際座標：用 `locate_feature` 傳 placed feature id，或 `locate_biome` 找對的生態域。說明結果是「可能位置」。

## 設計限制
- 只改 skill 文字。工具缺口第 4 點不在這張票補。
- 每段 6 行左右，整個 SKILL.md 加完不超過約 80 行。不要重寫現有段落；必要時只改一句接上新段落。
- skill 會同步到各 CLI 目錄（`ResearchSkillTest` 檢查），不要另外複製。

## 驗收（拿實際問題跑一遍）
worker 沙盒開不了遊戲，所以用「紙上演練」：照 skill 步驟，每一步寫出要呼叫的工具和參數，再用 `unzip -l`／`unzip -p` 直接讀 `../testenv` 裡的 jar（原版 `client-1.21.1-...-extra.jar`、NeoForge、`mods/` 下的模組）模擬 `list_files`／`read_file` 會拿到什麼；`get_item` 的 obtain 可寫個小 pure Java 用 `KnowledgeIndex` 讀 jar 印出來（參考 `KbObtainToolTest`，不要留在 repo）。進遊戲實跑由主控之後做。回答下面幾題，把每題「用了哪些工具、拿到什麼、結論」寫進回報：
1. 鑽石怎麼拿？（應看到礦石、箱子、`obtain_more`）
2. 腐肉從哪來、殭屍掉多少？（應走到 `loot_chances`）
3. 鑽石礦在哪個高度生成？（worldgen 途徑）
4. 測試環境裡任一模組的礦石在哪生成？（挑一個 `get_item` 沒列 worldgen 的，走第 3 步）
5. 任一個 `obtain` 是空的模組物品怎麼拿？（走程式碼那條）

哪一題照 skill 走不通，寫明卡在哪一步、缺什麼工具或參數。**不要自己加工具**。
- 完整測試＋`--pure` 通過（至少 `ResearchSkillTest`）。

## 邊界
- 可改：`SKILL.md`。清單外的（包含工具程式碼、MCP 腳本）先寫在回報裡，不要動手。
- 不要 commit，我代為 commit。
