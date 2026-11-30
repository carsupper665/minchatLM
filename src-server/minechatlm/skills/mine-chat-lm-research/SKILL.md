---
name: mine-chat-lm-research
description: 查這個伺服器的遊戲機制、附魔、掉落、配方類型、模組程式碼與地圖位置時，使用本機通用工具取得證據。
---

# 伺服器資料查詢

查本機資料一律用 `mine_chat_lm_kb` 的通用工具（ACP 可能顯示為 `mine_chat_lm_kb_acp`）。不要用終端機，也不要寫程式翻 jar。
先確認完整 id。用 `list_mods` 核對模組名稱、版本和 jar，用 `lookup_lang` 查名稱，依序採用 zh_tw、zh_cn、en_us。

## Minecraft 1.21 資料位置

- `data/<ns>/recipe`、`data/<ns>/loot_table`、`data/<ns>/tags`、`data/<ns>/enchantment`
- `data/<ns>/worldgen`、`data/<ns>/advancement`；語系在 `assets/<ns>/lang`。
- NeoForge jar 提供 `c:` 共用標籤（`data/c/tags`）。用 `resolve_tag` 查目前已合併的標籤。

配方、掉落、標籤和附魔定義先看資料檔。用 `list_files` 找路徑，再用 `read_file` 讀內容，有 `next_offset` 就續讀。
物品行為、機器用法或事件加上的效果要查程式碼。用 `find_mod_class` 查完整物品／方塊 id 對應的類別，依名稱找類別用 `list_files("**/*Trash*.class")`（省略 `contains`），再用 `read_class_source` 讀相關方法。
要找哪個模組加了某個效果或交易，用 `find_references` 查精確 id 字串或完整類別名，再查命中的註冊或事件處理程式碼。

## 附魔

1. 用 `read_file` 讀 `data/<ns>/enchantment/<id>.json`。
2. 用 `resolve_tag`（`registry: item`）展開 `supported_items`、`primary_items` 引用的標籤。
3. 看 `exclusive_set`，再查附魔是否在 `#minecraft:in_enchanting_table` 或 `#minecraft:treasure`（`registry: enchantment`）。
4. 一定要用 `find_mod_class` 找物品類別，再用 `read_class_source` 查它或父類別是否覆寫 `supportsEnchantment`、`isPrimaryItemFor`。例如農夫樂事的 `KnifeItem` 會排除橫掃之刃。
5. 回答時區分物品支援、附魔台能否出現、是否和其他附魔互斥。關鍵方法未確認時，說明哪一項無法確認。

## 掉落機率

1. 用 `list_files("data/*/loot_table/**", "<物品 id>")` 找可能的表，再用 `read_file` 確認掉落分支和條件。找方塊自身的掉落時，也查對應的方塊戰利品表。
2. `random_chance`、`random_chance_with_enchanted_bonus`、`table_bonus` 是機率條件。依玩家的附魔等級選正確值，也要計入抽取次數和加權項目。
3. `alternatives` 只採用第一個符合的分支。`match_tool`（例如絲綢之觸）是分支條件。依玩家的工具選分支，再計算其中的機率。
4. `explosion_decay` 只在爆炸時影響掉落數量。計算玩家挖掘時的掉落機率，略過這個函式。

## 列出某類配方

用 `list_files("data/*/recipe/**", "\"type\": \"create:pressing\"")`。文字篩選是逐字比對，再用配方類型 id 搜尋可涵蓋不同空白排版。
逐份用 `read_file` 核對 `type`、輸入及產出，回報這類配方實際包含哪些項目。

## 地圖查詢

本地模式要先請玩家輸入 `/ai seed <種子>`，F7 視窗或原版聊天欄都可。工具無法計算時，回報原因並停止推測座標。

- 結構用 `locate_structure`。名稱或維度不確定時用 `locate_structure`（省略 `query` 或帶 `list: true`）。結果是結構起點區塊的角落，Y 未知。
- 生態域用 `locate_biome`。查某個座標的生態域、地表高度或氣候值用 `world_info`。
- 用 `slime_chunks` 判斷或搜尋主世界史萊姆區塊，用 `world_spawn` 查主世界出生點，本地模式回傳估計位置。
- 地牢、紫水晶晶洞、化石和礦脈等地物用 `locate_feature`。結果是可能的放置位置，實際世界可能沒有該地物。
- 洞穴或峽谷用 `locate_carver`。回傳預測的起點與初始方向。Y 只在工具有回傳時提供。
- 找某結構附近的某生態域，先用 `locate_structure` 找數個候選，再以各候選為起點在同一維度用 `locate_biome`。
- 找相近的兩座女巫小屋，用 `locate_structure` 的 `count` 找多個候選，必要時換起點再查。合併重複座標後比較同維度的小屋間水平距離。

地圖查詢以世界生成工具回傳為準。要找其他背景資料時，搭配 `list_mods`、`list_files`、`read_file`、`resolve_tag`、`lookup_lang`、`find_references`、`find_mod_class`、`read_class_source`。

## 網路筆記

查網路前先用 `read_file("notes/web/INDEX.md")` 找現有的網路筆記。需要搜尋時，讀網頁正文並核對 Minecraft 和模組版本。
查過網路後，用 `save_web_note` 記錄主題、重點、來源網址與模組版本。本機資料優先，配方與地圖座標以本機通用工具為準。
