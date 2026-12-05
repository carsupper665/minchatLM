# T-12b 世界生成的取得途徑

- 優先級：P2　級別：正常　依賴：T-12a（共用取得途徑格式）　建議 worker：codex `gpt-6.2-sol`（medium）
- 版本號：票內不改，主控合併驗收時統一升。

## 做什麼
- 索引模組的 `neoforge/biome_modifier`（`neoforge:add_features`、`neoforge:remove_features`），以及原版 `worldgen/biome` 的 features，再追 `placed_feature` → `configured_feature`（含 placed feature tag），推出「哪些方塊在哪裡生成」。
  - `remove_features` 拿掉的 placed feature，對應的生態域就不算（例：模組把原版鑽石礦拿掉）。
- `configured_feature` 只認這幾種，其他類型不列、在測試裡寫明略過：
  - `minecraft:ore`、`minecraft:scattered_ore`：`targets[].state.Name`；
  - `minecraft:simple_block`：`to_place` 的 `simple_state_provider`；
  - `minecraft:random_patch`、`minecraft:random_selector`：往內追一層到上面兩種。
- 每筆取得途徑：類型 `worldgen`、來源（placed feature id）、條件。沿用 T-12a 格式（`random` 一律為是）。
- **條件寫成簡短中文**：
  - 高度範圍寫成「Y -64～16」，太複雜就寫「高度規則：<type>」；
  - 生態域超過 5 個就寫「主世界 N 個生態域」或列 tag，不要列出全部名稱（上一版一筆就塞了 50 個生態域）。

## 設計限制
- **這是總覽，不求完整**（2026-12-05 定案）：模組生成寫法很多，只認上面列的原版常見類型；認不得的不列，交給研究 skill 的流程用通用工具查。
- 放在 T-12a 的同一個純 Java 類別 `KbObtain`（或拆出同層小類別），沿用同一個取得途徑格式（`KbObtain.Drop`、`select` 的每類額度），不另做輸出。`KbTools` 不用改。
- T-12a 已合併：`finish()` 後會清掉暫存 JSON，worldgen 的暫存資料也要一樣清。

## 驗收
- 純 Java 小範例：biome modifier → placed → configured → 方塊；`remove_features` 會拿掉；不認得的 feature 類型略過不報錯。
- 原版 jar：`minecraft:diamond_ore` 有 worldgen 途徑，條件有高度範圍、生態域摘要。
- 完整測試＋`--pure` 通過。

## 邊界
- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`KbObtain.java`（或同層新類別）、`KbFacts.java`（只限餵資料）、新測試、`scripts/run-tests.sh`（只加測試）。
- 改動量 +180 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
