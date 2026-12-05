# T-12a 掉落的條件與來源（含全域戰利品修改器）

- 優先級：P1　級別：正常　依賴：T-16（用原版資料驗收）、T-29（`loot_chances` 已存在）　建議 worker：codex `gpt-6.2-sol`（medium）
- 版本號：票內不改，主控合併驗收時統一升。
- 取代舊的 T-12 的「掉落」與「全域戰利品修改器」兩項。世界生成見 T-12b，交易已由 T-12c 完成。

## 現況
`KbFacts.indexLoot` 只記「來源 id＋類型」，條件只有「含成熟（age）條件」一種，每個物品最多 12 筆、`obtainArr` 輸出 8 筆。全域戰利品修改器（GLM）完全沒收。

## 原則（跟 T-29 一致）
**機率不在這裡算。** T-29 的 `loot_chances(table, tool?, enchantments?)` 用遊戲本身抽樣，已含 GLM。這張票不再用 JSON 自己算機率，避免兩套數字對不起來。
這張票只負責：列出「從哪裡來、要什麼條件、有沒有隨機」，並帶上 loot table id，讓 AI 需要精確機率時拿去呼叫 `loot_chances`。

## 上一版的問題（這次要避免）
1. **非隨機條件被當成隨機**：`alternatives` 的後面分支、`explosion_decay` 被當成「機率未知」，結果原版礦物掉落排在箱子後面，前 8 筆看不到。
2. **條件直接塞原始 JSON 字串**：又長又耗 token。
3. 路徑比對把 `entity` 加 s 變成 `entitys/`，生物掉落被分到 `other`。

## 做什麼
1. 解析 loot table，每筆取得途徑有：類型（block／entity／chest／archaeology／gameplay／other）、來源 id、`table`（loot table id）、`random`（是／否）、條件。
   - **`random` 為是**：有 `random_chance`（含 `random_chance_with_enchanted_bonus`）、同一池有多個帶權重的項目、或 `set_count` 最小值可能為 0。其他都算否。
   - **非隨機條件不算隨機**，只寫進條件：絲綢之觸、需要某工具、玩家擊殺、作物成熟（age）、方塊狀態、`alternatives` 的「前面分支沒通過」、`explosion_decay`、時運／掠奪加成（`apply_bonus`、`enchanted_count_increase`）。
   - **`table_bonus` 例外（2026-12-05 定案）**：它是依時運等級的機率表，`chances` 有小於 1 的值就算 `random=true`，條件寫「機率隨時運提升」（例：礫石掉燧石、樹葉掉樹苗）。
   - **條件寫成簡短中文**，例如「需絲綢之觸」「不可用絲綢之觸」「時運加成」「需玩家擊殺」「作物成熟（age=7）」。認不得的條件類型才放原始 type 名，不放整段 JSON。
2. GLM：讀 `data/neoforge/loot_modifiers/global_loot_modifiers.json` 清單（含 `replace`），處理 `neoforge:add_table`：加了什麼物品、套用到哪個 loot table、條件。套用到多個表時，每個表各列一筆，`table` 一次只放一個 id（才能直接拿去呼叫 `loot_chances`）。其他自訂類型如果有明寫輸出物品，就標「推測」。
3. `get_item` 的 `obtain` 改成統一的「取得途徑」清單：`random` 為否的排前面，再依條件少的優先；配方照樣列；交易沿用 `TradeSnapshot.appendTo`。每種類型至少保留一筆，每類最多 4 筆，避免被同一類洗版。其他欄位照 main 的 `RESULT_TOKEN_CAP + 400`，取得途徑另給 450。被截掉時加 `obtain_more`：還有幾筆、怎麼用 `list_files(contains=物品 id)` 找全部。
4. 掉落那幾筆的輸出附一句提示：要精確機率用 `loot_chances(table=...)`（伺服器模式才有）。

## 設計限制
- **這是總覽，不求完整**（2026-12-05 定案）：`get_item` 給 AI 第一眼的取得途徑和往下查的線索。完整查法靠研究 skill 加通用工具，不靠把 `get_item` 塞滿；認不得的寫法就不列。
- 解析放在新的純 Java 類別（例如 `KbObtain`），`KbFacts` 只負責把資料餵進去，`KbTools` 只負責組輸出，不要兩邊各寫一份。
- 不用 Minecraft 類別，全部讀 JSON。
- 不寫任何機率計算。

## 驗收
- 純 Java（小範例 JSON）：`random` 判定、非隨機條件不算隨機、中文條件、GLM 解析、`entities/` 分類、同類洗版時每類至少一筆。
- 原版 jar（T-16 之後）：
  - `minecraft:diamond` 前兩筆是鑽石礦、深板岩鑽石礦掉落（順序不限），`random` 為否，條件有「不可用絲綢之觸」「時運加成」；
  - `minecraft:rotten_flesh` 有殭屍掉落，類型 entity，`random` 為是（數量 0～2），條件有「掠奪加成」。
- 完整測試＋`--pure` 通過。

## 邊界
- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`KbFacts.java`（只限 loot 收集與餵資料）、新的 `KbObtain.java`、`KnowledgeIndex.java`（只限 `ItemInfo` 欄位）、`KbTools.java`（只限 obtain 輸出）、新測試、`scripts/run-tests.sh`（只加測試）。
- 不可改：`LootChances.java`、`TradeSnapshot.java`、`MinecraftTradeSnapshot.java`。
- 改動量 +250 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
