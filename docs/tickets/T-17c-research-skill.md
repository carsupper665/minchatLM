# T-17c 通用 skill mine-chat-lm-research＋物品程式碼索引＋prompt 一句

- 優先級：P1　級別：正常　依賴：T-17a、T-17b、T-24a～c（地圖查詢一節要寫到這些工具）　worker：codex `gpt-6.2-sol` medium

## 做什麼
1. **通用 skill `mine-chat-lm-research`**（一份 `SKILL.md`，約 60 行，隨 jar 打包）。內容：
   - 1.21 資料放哪：`data/<ns>/recipe`、`loot_table`、`tags`、`enchantment`、`worldgen`、`advancement`；語系在 `assets/<ns>/lang`；`c:` 共用標籤在 NeoForge jar。
   - 什麼時候看資料檔（配方、掉落、標籤、附魔定義）、什麼時候看程式碼（物品行為、機器用法、事件加的效果）；一律用 mine_chat_lm_kb 的工具，**不用終端機、不寫程式翻 jar**。
   - 範例流程：
     - 附魔：`read_file` 附魔 JSON → `resolve_tag` 展開 `supported_items`／`primary_items` → 看 `exclusive_set`、`#minecraft:in_enchanting_table`、`#minecraft:treasure`。**一定要再查物品類別有沒有覆寫 `supportsEnchantment`／`isPrimaryItemFor`**（`find_mod_class`＋`read_class_source`），例如 FD 的 `KnifeItem` 在程式碼裡排除橫掃之刃，只看資料會答錯。
     - 掉落機率：`list_files("data/*/loot_table/**", "<物品 id>")` → `read_file`。算法要寫對：`random_chance`／`random_chance_with_enchanted_bonus`／`table_bonus` 才是機率；`alternatives` 只取第一個符合的分支；`match_tool`（例如絲綢之觸）是分支條件不是機率；`explosion_decay` 只在爆炸時生效、玩家挖掘不算。
     - 某類配方全部列出：`list_files("data/*/recipe/**", "\"type\": \"create:pressing\"")`。
     - 找某效果／交易是誰加的：`find_references`。
     - 名稱：`lookup_lang`，zh_tw 沒有就退回 zh_cn、再退回 en_us。
   - **地圖查詢**一節（對齊 Seed Map，見 `docs/gap-seed-map.md`）：結構用 `locate_structure`、生態域用 `locate_biome`、座標資訊用 `world_info`、史萊姆區塊用 `slime_chunks`、出生點 `world_spawn`、地牢／晶洞／化石等地物用 `locate_feature`、洞穴峽谷用 `locate_carver`；本地模式要先 `/ai seed <種子>`（F7 視窗或原版聊天欄都可）；精度說明（結構回起點區塊角落、地物可能不存在、Y 不一定有）；多條件查詢（例如「某結構附近有某生態域」「兩個女巫小屋靠很近」）用多次查詢組合。
2. **寫 skill 到各 CLI 讀得到的地方**：`McpSupport.writeProjectConfig` 寫到工作資料夾的 Claude Code `.claude/skills/mine-chat-lm-research/SKILL.md`、Codex `.agents/skills/mine-chat-lm-research/SKILL.md`；grok 的專案 skill 位置用 `grok --help` 或官方文件確認，查不到就照實回報、不要猜。也要確認 mod 啟動 CLI 的參數不會擋掉專案 skill（有擋就回報，不要自己改啟動參數）。
3. **物品程式碼索引**：玩家這則訊息裡有 `[item:modid:id]` 時，prompt 附上一小段：模組名、版本、jar，以及物品／方塊／方塊實體類別名。最多 3 個物品，每個一兩行。沿用 `ModCode` 既有的查找邏輯。
4. **system prompt 加一句**：查機制、附魔、掉落、配方類型先照 mine-chat-lm-research skill 的流程，用通用工具。

## 版本號
版本號接在 T-24c 之後（r51 → r52，五處）。

## 驗收
- 純 Java：skill 檔寫出到兩個位置、內容與 jar 內建一致；物品程式碼索引的格式與 3 個上限；放進 `--pure`。
- 完整測試通過；`compile.sh` 產出 r52 jar，jar 裡有 SKILL.md。
- 實機（使用者測）：再問一次鑽石菜刀附魔，AI 照 skill 查（含類別覆寫），不開終端機。

## 邊界
- 可改：skill 資源檔（新）、`McpSupport.java`（只限寫 skill 檔）、`SessionPrompt.java`（只限第 3、4 項）、`ModCode.java`（只限把既有查找抽成可重用的小方法）、`compile.sh`（只限打包 skill；現有流程已會打包就不改）、`tests/minechatlm/` 新測試、`scripts/run-tests.sh`（只加測試）、版本號五處。
- 不動 `src-client`。改動量 +150 行以內（不含測試與 SKILL.md）。不要 commit，我代為 commit。
