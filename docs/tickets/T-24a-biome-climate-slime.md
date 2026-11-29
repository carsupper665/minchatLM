# T-24a 生態域、座標資訊、史萊姆區塊＋F7 視窗認 /ai seed

- 優先級：P1　級別：正常　依賴：無　worker：codex `gpt-6.2-sol` medium
- 背景：見 `docs/gap-seed-map.md`。玩家問「暖海在哪」，AI 只能找結構，Seed Map 查得到。

## 做什麼
1. **`locate_biome(biome, y?, radius?)`**：找最近的某生態域，等同原版 `/locate biome`（用原版同一套方法，API 名稱用 javap 查證）。
   - `biome` 接受 id（`minecraft:warm_ocean`）或中文／英文名稱（用知識庫既有的語系表 `KnowledgeIndex.languages()` 對 `biome.<ns>.<path>` 反查，不另寫對照表）；也接受 tag（`#minecraft:is_ocean`）。
   - `y`：`surface`（預設，取地表高度）、`underground`、`bottom`（Y -51）或數字。
   - 回：座標、距離、方位、生態域 id 與名稱、用的 Y、世界來源（伺服器或種子重建）。
2. **`world_info(x, z, y?)`**：查單一座標的生態域、地表高度、氣候值（溫度、濕度、大陸性、侵蝕、奇異度、深度，用 `RandomState` 的取樣器）。
3. **`slime_chunks(x?, z?, count?)`**：列出離某座標最近的史萊姆區塊（主世界才有），或判斷某區塊是不是。用原版公式＋世界種子；伺服器模式用伺服器自己的種子，**回傳結果不包含種子本身**。
4. 三個工具都放進 `StructureService` 同一套（同一個 `ShadowWorld` 來源、同一個執行緒池與時間上限），真實世界和種子重建的世界走同一條路，不另寫一套。沒有世界來源時回跟 `locate_structure` 一樣的說明（例如需要 `/ai seed`）。
5. **F7 視窗認 `/ai seed`**：`AdvisorScreen` 的斜線指令認 `/ai seed <種子>`、`/ai seed`（顯示）、`/ai seed clear`，交給現有的 `LocalStructures` 方法處理，不另寫一份；「未知指令」說明加上 `/ai seed`。`LocalStructures.needSeedMessage()` 改成「在這個視窗或原版聊天欄輸入 /ai seed <種子>」。
6. `scripts/mine-chat-lm-kb-mcp` 同步三個工具（屬於需要遊戲在跑的工具）。

## 版本號
r48 → r49：`compile.sh`、`scripts/compile.box.sh`、`src-server/META-INF/neoforge.mods.toml`、`MineChatLm.VERSION`、`README.md`。

## 驗收
- 純 Java：生態域名稱解析（id、中文、英文、tag）、`y` 參數解析、史萊姆區塊公式（用幾個已知種子與區塊的結果，對照原版公式算出的值，寫在測試裡並註明來源）、F7 指令解析；放進 `--pure`。
- `McpScriptSyncTest`、完整測試通過；`compile.sh` 產出 r49 jar。
- 實機（使用者測）：問「暖海在哪」「我腳下是什麼生態域、溫度多少」「最近的史萊姆區塊」；結果跟 Seed Map 同種子對照。F7 視窗輸入 `/ai seed <種子>` 有效。

## 邊界
- 路徑：`src-server/minechatlm/locate/`、`src-client/minechatlm/client/`。
- 可改：`locate/StructureService.java`（只限分派新工具）、`locate/ShadowWorld.java`（只限生態域搜尋、取樣、高度）、新的工具類別、`KbTools.java`（只限把新工具名接到 `StructureService`）、`scripts/mine-chat-lm-kb-mcp`（只限新工具）、`AdvisorScreen.java`（只限斜線指令）、`LocalStructures.java`（只限提示文字與開放給 F7 用的方法）、`tests/minechatlm/` 新測試與 `McpScriptSyncTest`、`scripts/run-tests.sh`（只加測試）、版本號五處。
- 改動量 +250 行以內（不含測試）。不要 commit，我代為 commit。
