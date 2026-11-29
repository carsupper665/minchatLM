# T-11 讓 AI 從程式碼理解方塊／物品機制（反編譯工具）

- 優先級：P1　級別：重型　依賴：T-10a（取代 `inspect_block`）
- 問題：jar 的靜態資料只說「叫什麼、怎麼合成」，用法和行為（丟進去會怎樣、右鍵做什麼、tick 做什麼）寫在程式碼裡。
- 使用者已接受：程式碼片段會送到 CLI 背後的模型服務。

## 做什麼
1. 打包反編譯器 **Vineflower**（Apache-2.0）進 jar，`compile.sh` 處理相依與授權檔。
2. 新工具（走 `KbTools.dispatch` ＋ MCP 宣告，照 `locate_structure` 做法）：
   - `find_mod_class {id | modid, query}`：給物品／方塊 id 時，直接回它的方塊、方塊實體、物品、介面（Menu）類別；給 modid＋關鍵字時在該 mod jar 內找類別名。
   - `read_class_source {class, method?}`：反編譯該類別（可只取某方法），截斷到 token 上限，並附「被參照的同 mod 類別」清單讓 AI 往下追。
3. 反編譯放背景執行緒、有逾時；結果快取到磁碟（以 jar 檔雜湊＋類別名為鍵）。
4. `inspect_block` 併入 `find_mod_class` 的回傳（類別鏈、容器／item handler、Menu），不保留兩個工具做同一件事。

## 設計限制
- 只讀已載入的 mod jar，不碰世界。
- 只能讀 mod 自己的類別（含 Minecraft／NeoForge 類別時只給簽章，不反編譯）。
- 回傳大小有上限，超過就截斷並標示。

## 測試
- 純 Java：類別名搜尋、截斷、參照類別擷取、快取鍵。
- 實機：問「垃圾桶（kaleidoscope_cookery）丟進去會怎樣」，回答引用程式碼並標出來源。
