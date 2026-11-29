# T-13 Ponder／手冊整段回傳、get_doc 分段、證據順序

- 優先級：P1　級別：正常　依賴：無　worker：codex `gpt-6.2-sol` medium
- 「教學快取」這次不做，等實機測過再決定要不要。

## 問題
用 Create 6.0.10 實測（上一輪）：
- 搜「機械壓床」找到壓路機，搜「齒輪箱」找到齒輪外殼，英文也只找到零散片段。
- `get_doc` 一次只回 Ponder 場景的其中一行。
- 手冊（Patchouli／Modonomicon）是把原始 JSON 去掉符號後截 800 字，頁序和翻譯都沒處理。

## 上一版的問題（這次要避免）
1. **為了通過驗收寫死「機械壓床 → 機械衝壓機」**，換一個物品就沒用。同義詞一律放進既有的同義詞機制（`addStaticSynonyms` 或同等位置），不要在檢索程式裡寫死。
2. **`get_doc` 整段回傳不設上限**：手冊長條目可能好幾千 token。

## 做什麼
1. **Ponder**：同一個場景的 `header`、`text_1…text_N` 組成一份文件，照數字排序（`text_10` 排在 `text_9` 後面）。搜尋以場景為單位，同一場景只出現一次。
2. **手冊**：Patchouli／Modonomicon 依頁序組裝，文字用語系檔翻譯（優先 zh_tw → zh_cn → en_us），不放原始 JSON。
3. **`get_doc` 分段**：有上限（沿用 `RESULT_TOKEN_CAP` 等級），超過就回傳前段，並附 `next_offset`，用 `offset` 參數讀下一段。`scripts/mine-chat-lm-kb-mcp` 同步參數。
4. **網路讀全文**：確認三家 CLI 讀網頁全文的官方方式（claude `WebFetch` 已開；codex、grok 用 `--help` 或官方文件確認）。只有確認需要額外旗標才改 `CliWebSearch.java`；查不到就照實回報，不要猜。有改 `CliWebSearch.java` 的話，測試用錄下來的真實 CLI 輸出（不要手寫假資料），另加一個預設關閉、用環境變數 `MINE_CHAT_LM_CONTRACT=1` 打開的 contract test，實際呼叫 CLI 確認格式沒變。
5. **證據順序**（只改 `SessionPrompt.evidencePolicy()`，保留「回答寫法」，總長不超過現在的 1.3 倍）：
   - 配方與座標：只用本機工具（不變）。
   - 取得途徑：先看 `get_item` 的 obtain，不足才查網路。
   - 機制與用法：1. 整合包教學（Ponder、手冊、tooltip）→ 2. 程式碼（`find_mod_class`／`read_class_source`，不用終端機）→ 3. 網路教學，優先 MC百科（mcmod.cn）、官方 wiki、GitHub README／Modrinth，核對模組與 MC 版本。
   - 來源標註：整合包教學／模組程式碼／外部網站（附網址）。

## 版本號
r45 → r46：`compile.sh`、`scripts/compile.box.sh`、`src-server/META-INF/neoforge.mods.toml`、`MineChatLm.VERSION`、`README.md`。

## 驗收
- 純 Java：用 `~/lunchtime/fixtures/mods/create-1.21.1-6.0.10.jar` 實測，`search_docs` 搜「mechanical press」「機械壓床」「gearbox」「齒輪箱」「shaft」，第一筆是對應的 Ponder 場景，`get_doc` 回傳完整而且順序正確；jar 不存在時自動略過。另寫小範例測試（Ponder 排序、手冊頁序、分段）放進 `--pure`。
- `McpScriptSyncTest` 通過。
- 實機（你測）：問壓床、齒輪箱怎麼用，回答引用 Ponder。

## 邊界
- 路徑在 `src-server/minechatlm/`。
- 可改：`KbExtractor.java`、`KnowledgeIndex.java`（只限文件檢索與組裝、同義詞）、`KbTools.java`（只限 `search_docs`／`get_doc`）、`scripts/mine-chat-lm-kb-mcp`（只限 `get_doc` 參數）、`SessionPrompt.java`（只限 `evidencePolicy`）、`CliWebSearch.java`（只限確認需要時）、`tests/minechatlm/` 新測試、`scripts/run-tests.sh`、版本號五處（只改版本字串）。
- 改動量 +300 行以內（不含測試）。不要 commit，我代為 commit。
