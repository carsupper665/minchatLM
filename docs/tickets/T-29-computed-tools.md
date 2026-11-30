# T-29 由程式計算的查詢工具（掉落機率、附魔判定、依類型列配方）

- 優先級：P1　級別：正常　依賴：無　建議 worker：GPT `gpt-6.2-sol`，思考 medium
- 原則（使用者定案）：要「算」或「判斷規則」的事交給程式，不交給 LLM。skill 只寫查詢流程和工具用法，不教 AI 怎麼算。
- 版本號：票內不改，主控合併驗收時統一升。

## 背景
`SKILL.md` 目前有三段要 AI 自己讀 JSON、自己推規則：
1. 「掉落機率」（29-34 行）：教 AI 判斷機率條件、`alternatives` 分支、抽取次數與加權。
2. 「附魔」（21-27 行）：要 AI 展開標籤、看互斥、再讀物品類別有沒有覆寫 `supportsEnchantment`。
3. 「列出某類配方」（36-39 行）：用 `list_files` 逐字比對 `"type": "..."`，排版不同就漏。

前兩件遊戲本身有現成的判斷程式，直接呼叫，不重寫規則；第三件用現有索引。

## 做什麼

### 1. `loot_chances(table, tool?, enchantments?, samples?)`
- `table`：戰利品表 id（例如 `minecraft:blocks/diamond_ore`）。`tool`：物品 id，選填。`enchantments`：例如 `{"minecraft:fortune": 3}`，選填，套在 `tool` 上；有 `enchantments` 沒 `tool` 時回錯誤。`samples`：預設 10000，上限 50000。
- 做法：用原版 `LootTable.getRandomItems(LootParams, RandomSource)` 重複抽取，傳自己建的 `RandomSource`（不要用沒帶亂數的版本，那會讀伺服器的亂數，背景執行緒呼叫會崩潰）。統計每種物品的「出現機率」（至少掉一個的抽取比例）、平均數量、最少／最多數量。NeoForge 抽取時會套用全域戰利品修改器，模組加的掉落一併算進去。
- 參數依表的參數集（`LootTable.getParamSet()`）補：
  - 位置：世界出生點。
  - 方塊表：表對應的方塊狀態；工具參數用 `tool`，沒給就用空手（`ItemStack.EMPTY`）。
  - 實體表：該實體類型建一個不加進世界的實例；擊殺者用 NeoForge 的 `FakePlayerFactory.getMinecraft(overworld)`，`tool`（含附魔）放進它主手，填 `LAST_DAMAGE_PLAYER`、`ATTACKING_ENTITY` 與 `damageSources().playerAttack(fakePlayer)`。這樣奪寶與「玩家擊殺才掉」的條件才會生效。
  - 其他必填參數補不出來時，回錯誤並寫出缺哪個參數，不要猜。
- 執行緒：建實體、取 FakePlayer 用 `server.submit(...).join()` 在主執行緒做；抽樣在背景執行緒。時間上限 2 秒，到了就停，用已抽的次數回傳並註明。
- 回傳：每種物品的 id、出現機率、平均數量、最少／最多數量，以及實際抽取次數、用到的工具與附魔。註明「統計估計值」。
- 沒有執行中的伺服器時（本地模式），照 `resolve_tag` 的寫法回錯誤。

### 2. `enchant_check(item, enchantment?)`
- 做法：建這個物品的 `ItemStack`，對登錄表裡每個附魔的 `Holder`（或指定的那一個）呼叫遊戲的判斷：
  - 能不能附上（鐵砧／附魔書）：`stack.supportsEnchantment(holder)`（NeoForge `IItemStackExtension`，會走物品類別的覆寫）。不要用 `Enchantment.canEnchant`，它只看資料檔，不會走覆寫。
  - 附魔台會不會出現：`stack.getEnchantmentValue() > 0 && stack.isPrimaryItemFor(holder) && holder.is(EnchantmentTags.IN_ENCHANTING_TABLE)`。
  - 互斥：對其他每個附魔呼叫 `!Enchantment.areCompatible(holder, other)`（雙向），不自己展開 `exclusive_set`。
  - 最高等級：`holder.value().getMaxLevel()`。
- 回傳：每個附魔一筆 `{id, supported, enchanting_table, max_level, exclusive_with}`；不帶 `enchantment` 時只列 `supported` 為真的。
- 沒有伺服器時同上回錯誤。

### 3. `list_recipes(type?, offset?)`
- 資料來源：現有索引 `KnowledgeBase.index().recipes()`（伺服器模式與本地模式都有；本地模式已合併伺服器同步的配方）。
- 帶 `type`（例如 `create:pressing`）：篩出這個類型，每筆用現成的 `formatRecipe` 排成一行文字，串成多行字串交給 `KbFileTools.page` 分頁（有 `next_offset`）。
- 不帶 `type`：列出所有配方類型 id 與各自的配方數。
- 本地模式也能用，不加進 `LIVE_ONLY_TOOLS`。

### 4. skill、提示語、MCP 腳本
- `SKILL.md`：
  - 「掉落機率」改成流程：用 `list_files`／`find_references` 找到戰利品表 → 用 `loot_chances` 取數字（玩家有說工具或附魔就帶上）→ 照回傳回答，不要自己推算；工具回錯誤就說明原因。
  - 「附魔」改成：用 `enchant_check` 判斷；工具回錯誤時才照現有步驟讀資料檔與類別，並說明是人工判讀。
  - 「列出某類配方」改成用 `list_recipes`。
- `SessionPrompt.java` 的工具名稱清單加上三個新工具。
- `scripts/mine-chat-lm-kb-mcp`：`TOOLS` 加三個工具定義；`loot_chances`、`enchant_check` 加進 `LIVE_ONLY_TOOLS`（約 160-161 行）。更新 `McpScriptSyncTest`。

## 不做什麼
- 不自己實作戰利品條件、函式或附魔規則的判斷；一律呼叫遊戲的程式。
- 不在伺服器端把 `RecipeManager` 的配方併進索引（只存在資料包裡的配方，`get_item` 與 `list_recipes` 都還看不到，另外處理）。
- 不加工具等級不足的提示。
- 不改 `get_item`、世界生成工具。

## 驗收
- `compile.sh` 編得過；`McpScriptSyncTest` 通過；完整測試全過。
- 用 testenv 的專用伺服器透過 MCP 腳本實測，回報實際數字：
  - `loot_chances minecraft:blocks/diamond_ore`，鐵鎬：鑽石 100%、平均 1；加時運 III：平均約 2.2。
  - `loot_chances minecraft:blocks/gravel`（不帶工具）：燧石約 10%。
  - `loot_chances minecraft:entities/wither_skeleton`，帶鑽石劍＋奪寶 III：頭顱機率高於不帶奪寶。
  - `enchant_check farmersdelight:iron_knife minecraft:sweeping_edge`：`supported` 為假。
  - `enchant_check minecraft:diamond_sword minecraft:sharpness`：`supported` 與 `enchanting_table` 皆為真，`exclusive_with` 含 `minecraft:smite`。
  - `enchant_check minecraft:shears`：`enchanting_table` 全為假。
  - `list_recipes create:pressing` 的筆數 ≥ 用 `list_files` 逐字比對得到的筆數。
- 純 Java 測試：統計彙整（出現機率、平均、最少最多）用固定的抽取結果測。

## 邊界
- 可改：`KbTools.java`（dispatch 與 `list_recipes`）、新增 `LootChances.java`、`EnchantCheck.java`、`SKILL.md`、`SessionPrompt.java`（只限工具名稱）、`scripts/mine-chat-lm-kb-mcp`、相關測試、`scripts/run-tests.sh`。
- 改動 +300 行以內（不含測試）。超過先停下來說明。
- 禁止順手重構、禁止改清單外的行為。不要 commit。
