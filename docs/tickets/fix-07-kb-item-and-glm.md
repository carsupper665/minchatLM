# fix-07 get_item 不超量、追得到被 GLM 塞進的箱子

- 級別：輕量　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。
- 來源：review-2026-12-05 的 P2；玩家回報（2026-12-06）。

## 做什麼
1. **`get_item` 回覆超過 token 上限**：`KbTools.getItem` 先 `cap` 再加 `obtain`、`obtain_hint`、`obtain_more`，整份可能超過 `RESULT_TOKEN_CAP`（1200）。改成整份序列化後都不超過上限；每類取得途徑仍至少留一筆精簡資訊（例如只留 kind／source／table，條件可截短）。
2. **Farmer's Delight 塞進箱子的戰利品追不到是哪個箱子**：`KbObtain.drainDrops` 只認 `type = neoforge:add_table` 的 GLM，其他型別走「推測」，只找 `item`／`output`／`result` 欄位。Farmer's Delight 這類 mod 用自己的 GLM 型別，欄位叫 `lootTable`（或類似名稱）指向另一個掉落表，條件 `neoforge:loot_table_id` 才是真正的箱子。
   - 先到 `../testenv` 下找 Farmer's Delight jar，用 unzip 看實際的 `data/*/loot_modifiers/*.json` 欄位名，回報寫出來。
   - 只要 modifier 有一個欄位值是已知掉落表 id（`table`／`lootTable`／`loot_table` 這類），就照 add_table 的方式展開，`table` 記成條件裡的目標箱子。不認得的才走推測。

## 驗收
- 有測試：一個物品有很多長條件掉落＋多類途徑，`Tokens.estimate(完整 JSON)` ≤ 1200，且每類途徑都還在。
- 有測試：用照 Farmer's Delight 實際格式寫的 GLM fixture，`get_item` 的 obtain 列出目標箱子（如 `minecraft:chests/village/...`），不是只有 inject 表。
- 完整測試＋`--pure` 通過。

## 邊界
- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`KbTools.java`（只限 `getItem` 與 `cap`）、`KbObtain.java`、新測試或既有 KbObtain／KbTools 測試、`scripts/run-tests.sh`（只加測試）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +80 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
