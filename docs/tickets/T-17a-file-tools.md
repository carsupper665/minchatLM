# T-17a 讀檔工具：list_mods、list_files、read_file

- 優先級：P1　級別：正常　依賴：T-16（原版／NeoForge 來源與 `KbResources`）　worker：codex `gpt-6.2-sol` medium

## 做什麼（三個工具都走 `KbTools.dispatch`，`scripts/mine-chat-lm-kb-mcp` 同步定義）
1. `list_mods(query?)`：模組清單，mod id、顯示名、版本、jar 檔名；`query` 過濾 id／名稱（NeoForge `ModList`）。
2. `list_files(glob, contains?)`：在原版 extra jar、NeoForge jar、所有模組 jar 裡找資源檔。
   - glob 例：`data/*/enchantment/*.json`、`data/*/recipe/**.json`（`*` 不跨 `/`，`**` 跨）。
   - `contains`：只留內容含這個字串的檔（只看文字檔：`.json`、`.mcmeta`、`.txt`、`.lang`），用來做「列出全部 `create:pressing` 配方」這種查詢。
   - 每筆：路徑、mod id、jar 檔名。筆數上限 200，超過標 `truncated` 並附總數。
3. `read_file(path, offset?)`：讀一個資源檔（文字檔），有上限（沿用 `RESULT_TOKEN_CAP` 等級），超過回前段並附 `next_offset`。
   - 同一路徑被多個 jar 提供時列出全部來源。`data/` 底下的檔，server 有在跑就用執行期 `ResourceManager` 的資源堆疊標出哪個生效（API 要用 javap 查證）；server 沒在跑或 `assets/` 底下的檔，只列來源不標生效。
- 來源清單：沿用 T-16 找原版／NeoForge 的方法（`KnowledgeBase` 把找到的路徑開放出來給工具用，不重找）＋ `mods/` 資料夾的 jar。讀檔沿用 `KbResources`，需要時只加「列舉」與「讀單一檔」，不另寫一套。
- 純邏輯（glob 比對、分段）抽成純 Java。

## 版本號
r46 → r47：`compile.sh`、`scripts/compile.box.sh`、`src-server/META-INF/neoforge.mods.toml`、`MineChatLm.VERSION`、`README.md`。

## 驗收
- 純 Java（testenv 的原版 extra jar）：`list_files("data/minecraft/enchantment/*.json")` 有 42 筆；`contains` 篩選有效；`read_file` 分段正確、`next_offset` 接得起來。jar 不存在時自動略過；另寫小範例測試（glob、分段）放進 `--pure`。
- Create jar（`~/lunchtime/fixtures/mods/create-1.21.1-6.0.10.jar`，不存在略過）：`list_files("data/create/recipe/**.json", "create:pressing")` 有結果。
- `McpScriptSyncTest` 通過；完整測試通過；`compile.sh` 產出 r47 jar。
- 實機（使用者測）：問「Create 的衝壓機能做哪些東西」，AI 用 `list_files` 列出。

## 邊界
- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`KbTools.java`（只限新工具與分派）、`scripts/mine-chat-lm-kb-mcp`（只限新工具）、`KbResources.java`（只限列舉／讀單一檔）、`KnowledgeBase.java`（只限開放原版／NeoForge 路徑）、新的純 Java 類別、`tests/minechatlm/` 新測試與 `McpScriptSyncTest`、`scripts/run-tests.sh`（只加測試）、版本號五處。
- 改動量 +250 行以內（不含測試）。不要 commit，我代為 commit。
