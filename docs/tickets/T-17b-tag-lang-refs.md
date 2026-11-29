# T-17b resolve_tag、lookup_lang、find_references

- 優先級：P1　級別：正常　依賴：T-17a　worker：codex `gpt-6.2-sol` medium

## 做什麼（走 `KbTools.dispatch`，`scripts/mine-chat-lm-kb-mcp` 同步定義）
1. `resolve_tag(registry, tag)`：用**執行期 registry 的合併結果**（所有 jar、資料包、`replace` 都已套用）把 tag 展開成 id 清單，例如 `resolve_tag("item", "minecraft:enchantable/sharp_weapon")`。registry 名稱接受 `item`、`block`、`entity_type`、`enchantment` 等短名或完整 id。server 沒在跑就回錯誤說明。上限 300 筆。API 名稱要用 javap 查證。
2. `lookup_lang(query)`：`query` 是語系 key（例如 `item.minecraft.diamond`）就回各語言的值；是一般文字就反查含這段文字的 key（最多 20 筆）。語言順序 zh_tw → zh_cn → en_us，三種都列出、標明哪個是最後採用的。資料用知識庫已索引的語系表，不重讀 jar。
3. `find_references(query)`：在所有模組 jar 的 class 檔裡找引用某字串常數或某類別的類別（用 ASM 讀常數池／參考，沿用 `ModCode`／`ModCodeFacts` 既有的 ASM 邏輯），回類別名與所屬 mod。用途：找「哪個類別加了快刀手效果」「誰把番茄種子加進流浪商人交易」。上限 50 筆、整體時間上限 5 秒，超過標 `truncated`。不掃原版與 NeoForge 的 class（這次不做反編譯原版）。

## 版本號
r47 → r48（五處，同前幾張）。

## 驗收
- 純 Java：`lookup_lang` 的 key 查詢與反查、語言退回順序；`find_references` 用 repo 裡任一編譯好的 class 當輸入找得到字串常數；放進 `--pure`。
- `resolve_tag` 的執行期部分無法在純 Java 測：把「registry 名稱解析」「結果格式／上限」抽成純函式測。
- `McpScriptSyncTest`、完整測試通過；`compile.sh` 產出 r48 jar。
- 實機（使用者測）：問鑽石劍能上哪些附魔，AI 用 `resolve_tag` 展開；問 FD 番茄種子怎麼拿，AI 用 `find_references` 找到流浪商人交易。

## 邊界
- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`KbTools.java`（只限新工具與分派）、`scripts/mine-chat-lm-kb-mcp`（只限新工具）、`ModCode.java`／`ModCodeFacts.java`（只限把既有 ASM 查找抽成可重用的小方法）、`KnowledgeIndex.java`（只限開放語系表查詢）、新的純 Java 類別、`tests/minechatlm/` 新測試與 `McpScriptSyncTest`、`scripts/run-tests.sh`（只加測試）、版本號五處。
- 改動量 +250 行以內（不含測試）。不要 commit，我代為 commit。
