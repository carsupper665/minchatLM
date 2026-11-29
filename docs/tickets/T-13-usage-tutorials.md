# T-13 用法教學：Ponder／手冊優先、網路教學全文、教學快取、證據順序

- 優先級：P1　級別：重型　依賴：T-11、T-12（最後整合 prompt）

## 做什麼
1. **Ponder／手冊驗證與加強**：拿 Create 實測（例：機械壓床、動力軸、齒輪箱怎麼用），確認 `search_docs` 能找到對應 Ponder 場景並把同一場景的多段文字照順序完整回傳；找不到或斷段就修檢索與組裝。手冊（Patchouli／Modonomicon）同樣處理。
2. **網路教學全文**：三家 CLI 都能抓網頁全文（claude `WebFetch` 已開；grok、codex 用官方方式確認）。prompt 指定優先 MC百科（mcmod.cn）、官方 wiki、GitHub README／Modrinth 說明，並核對 mod 與 MC 版本。
3. **教學快取（延後：先實測 1、2、4，確認需要再做）**：AI 整理好的用法與來源網址存在本機（以物品 id＋mod 版本為鍵），下次直接取用；新工具 `get_cached_guide` / `save_guide`，或由伺服器在回答後存檔——擇簡單者。
4. **證據順序（改 `SessionPrompt.evidencePolicy()`）**：
   - 配方與座標：只用本機工具（不變）。
   - 取得途徑：`get_item` 的 obtain（T-12），不足才查網路。
   - 機制與用法：1. 整合包教學（Ponder／手冊／tooltip）→ 2. 程式碼（T-11，單一方塊機制的最可靠依據）→ 3. 網路教學（系統型玩法如 Create 自動化）→ 4. 快取。
   - 回覆標註來源：整合包教學／程式碼／外部網站（附網址）。

## 驗收
- Create：問壓床、齒輪箱怎麼用，回答引用 Ponder 內容。
- 森羅物語垃圾桶：回答引用程式碼。
- 冷門系統問題：回答引用外部網頁並附網址。
