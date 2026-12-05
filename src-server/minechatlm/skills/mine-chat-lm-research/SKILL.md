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

先用 `enchant_check` 查物品支援哪些附魔、附魔台會不會出現，以及附魔互斥。要查特定附魔時傳 `enchantment` id。
只在工具回錯誤時按以下步驟查詢，並說明結果是人工判讀。

1. 用 `read_file` 讀 `data/<ns>/enchantment/<id>.json`。
2. 用 `resolve_tag`（`registry: item`）展開 `supported_items`、`primary_items` 引用的標籤。
3. 看 `exclusive_set`，再查附魔是否在 `#minecraft:in_enchanting_table` 或 `#minecraft:treasure`（`registry: enchantment`）。
4. 一定要用 `find_mod_class` 找物品類別，再用 `read_class_source` 查它或父類別是否覆寫 `supportsEnchantment`、`isPrimaryItemFor`。例如農夫樂事的 `KnifeItem` 會排除橫掃之刃。
5. 回答時區分物品支援、附魔台能否出現、是否和其他附魔互斥。關鍵方法未確認時，說明哪一項無法確認。

## 掉落機率

1. 用 `list_files` 或 `find_references` 找對應的戰利品表，確認完整 id。
2. 用 `loot_chances` 查掉落機率與數量。玩家有指定工具或附魔時，傳入 `tool` id 和 `enchantments` 等級。
3. 依回傳的統計估計值回答。工具回錯誤時說明原因，不要自行推算。

## 怎麼拿到某物品

1. 用 `search_items` 或 `lookup_lang` 確認完整物品 id。
2. 用 `get_item` 看 `recipes` 和 `obtain` 總覽。依 `kind`（如 `block`、`entity`、`chest`、`gameplay`（含釣魚）、`archaeology`、`glm`、`trade`、`worldgen`、`recipe`）和條件判讀，`random: true` 代表有隨機性。
3. 有 `obtain_hint` 就照「掉落機率」用 `table` 查。有 `obtain_more` 就用 `list_files(glob="data/**", contains="<物品 id>")` 找總覽省略的資料檔，再用 `read_file` 確認條件。結果 `truncated` 時，`contains` 改成連引號的 `"\"<物品 id>\""`，或縮小 glob（如 `data/*/loot_table/**`）。
4. 總覽和資料檔都找不到取得途徑時，用 `find_references(query="<物品 id>")` 查 id 字串，再用 `find_mod_class` 和 `read_class_source` 查機器產出、事件掉落或交易。
5. 回答時分清確定能拿到、有機率拿到，以及資料標為推測或依程式碼推測的途徑。

## 某方塊在哪生成

1. 用 `get_item` 的 `obtain` 找 `worldgen` 途徑。`source` 是 placed feature id，條件會摘要高度和生態域。
2. 摘要列出生態域 id 就直接用。只寫「N 個生態域」時，照下一步找 biome_modifier 檔的 `biomes` 欄位；是標籤就用 `resolve_tag(registry="worldgen/biome", tag="<標籤 id>")` 展開。「主世界 N 個」代表全在主世界。
3. 沒有 `worldgen` 途徑或摘要不夠時，用 `list_files(glob="data/*/worldgen/**", contains="<方塊 id>")` 找 configured feature，再用同一 glob 搜 configured feature id 找 placed feature。
   用 `list_files(glob="data/*/neoforge/biome_modifier/**", contains="<placed feature id>")` 查模組加的生態域；原版礦物是生態域檔直接引用，改用 `data/*/worldgen/biome/**`。用 `read_file` 讀生態域和高度規則。
4. 仍找不到時，用 `find_references(query="<方塊 id>")` 追查程式碼生成。
5. 要找座標時，用 `locate_feature(feature="<placed feature id>")` 或 `locate_biome(biome="<生態域 id>")`，說明回傳的是可能位置。

## 列出某類配方

用 `list_recipes` 傳入配方類型 id（例如 `create:pressing`），有 `next_offset` 就用 `offset` 續讀。省略 `type` 可查所有類型及各自的配方數。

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
