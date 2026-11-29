# T-17 附魔查詢：skill + 工具

- 優先級：P1　級別：正常　依賴：T-16（原版附魔資料）

## 背景
實機問「鑽石菜刀能上哪些附魔」，AI 因為沒有工具，只好用終端機 grep、寫 Python 翻 jar，花了很久，推理前後矛盾，附魔的中文名稱也是憑記憶講的。
使用者的方向：**用 skill + 工具，輕量好用**。工具給事實，skill 教 AI 什麼時候用、怎麼解讀，system prompt 不再加長。

## 做什麼
1. **工具 `get_enchantments`**（`KbTools` 加一個工具，`scripts/lunchtime-kb-mcp` 同步）
   - 輸入 `item`（完整 id），可選 `enchantment`（只查一個）。
   - 從所有來源（原版＋模組）的 `data/*/enchantment/*.json` 和 tag 算出這個物品能上的附魔。每筆列出：
     - id、顯示名（語系檔有就給）、最高等級；
     - 附魔台能不能出：在 `#minecraft:in_enchanting_table` 裡，而且物品符合 `primary_items`；沒寫 `primary_items` 就看 `supported_items`；
     - 不能從附魔台出的，標示取得方式：寶藏（`#minecraft:treasure`）、詛咒、只能用鐵砧；
     - 互斥：`exclusive_set`，要展開 tag。
   - tag 要遞迴展開，包含 `#` 巢狀和 `replace`。解析放在純 Java 類別（例如 `KbEnchant`），`KbTools` 只負責組裝輸出。
2. **skill `lunchtime-enchanting`**（一份 SKILL.md，打包在 jar 裡）
   - 內容精簡：什麼時候用（問能上哪些附魔、某個附魔怎麼拿、為什麼附魔台沒出）、怎麼解讀工具欄位、1.21 的附魔機制重點（附魔台、鐵砧、寶藏、互斥），回答照現有「回答寫法」。
   - `McpSupport.writeProjectConfig` 在工作資料夾寫進各 CLI 讀得到的位置：Claude Code `.claude/skills/<name>/SKILL.md`、Codex `.agents/skills/<name>/SKILL.md`；grok 用官方文件確認，查不到就照實寫，不要猜。
   - 確認 mod 啟動 CLI 的參數不會擋掉專案 skill（例如 claude 的 `--setting-sources`、`--disable-slash-commands`）。
3. system prompt 最多加一句：問附魔用 `get_enchantments`。

## 驗收
- 純 Java：用 testenv 的原版 extra jar 測，鑽石劍可以在附魔台出鋒利，不能出經驗修補（寶藏）；鋒利、不死剋星、節肢剋星互斥；巢狀 tag 有展開。jar 不存在時自動略過；另外寫一個小範例 JSON 測試放進 `--pure`。
- `McpScriptSyncTest` 通過，工具清單兩邊一致。
