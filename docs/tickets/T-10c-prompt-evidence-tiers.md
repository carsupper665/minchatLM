# T-10c `SessionPrompt` 證據分級

- 優先級：P1　依賴：T-10a、T-10b

## 做什麼
改 `src-server/lunchtime/ai/SessionPrompt.java` 的 `systemPrompt()`（約 57–81 行）與 `continuePrefix()`：

- **配方與座標：嚴格鎖死以本機工具為準**（`get_recipe`／`get_usage`／`locate_structure`），網路資料不得取代，防魔改包出錯。
- **物品／方塊機制與用法**依序：
  1. 本機文件（`get_item`／`search_docs`／`get_doc`）
  2. `inspect_block`（遊戲內實測機制）
  3. 仍不足才用搜尋工具查 MC百科（mcmod.cn）／GitHub／Modrinth 官方說明
- 回覆標註來源，區分「遊戲內實測機制」與「外部百科資料」；外部與本機矛盾時以本機為準並說明。

## 驗收
實機問「垃圾桶（kaleidoscope_cookery）怎麼用、能不能接漏斗」，回答引用 `inspect_block` 並標出來源。
