# T-12 取得途徑補齊（機率、條件、全域戰利品修改器、世界生成、交易）

- 優先級：P1　級別：重型　依賴：無

## 現況
`KbFacts.indexLoot` 只記「來源 id＋類型」，沒有機率和條件，每物品最多 8 筆。完全沒收：global loot modifiers、世界生成、村民交易。

## 做什麼
1. **掉落細節**：從 loot table 擷取機率（`random_chance`、`set_count`、`table_bonus`／fortune）、條件（silk touch、工具 tag、`killed_by_player`、作物 age／block state）。
2. **全域戰利品修改器**：索引 `data/*/loot_modifiers/*.json`（含 `neoforge:global_loot_modifiers` 清單），記錄加了什麼物品、套用到哪個 loot table、條件。
3. **世界生成**：索引 `biome_modifier`、`placed_feature`、`configured_feature`，推出「哪些方塊／植物在哪些生態域（tag）生成、高度範圍」。
4. **交易**：遊戲執行中讀實際生效的村民與流浪商人交易表（含其他 mod 加的），在 server 啟動後建立一次。
5. `get_item` 的 `obtain` 統一整理成「取得途徑」清單：每筆有途徑類型、來源、機率、條件。

## 設計限制
- 解析放在 `KbFacts`（或拆出 `KbObtain`，以檔案職責為準），不要在 `KbTools` 裡再做一份。
- 交易這類執行期資料和靜態 jar 資料分開，但輸出格式一致。
- 回傳受 `RESULT_TOKEN_CAP` 限制，依可靠度排序（必掉／高機率優先）。

## 測試
- 純 Java：用小型 JSON 範例測機率／條件擷取、GLM 解析、biome modifier 推論。
