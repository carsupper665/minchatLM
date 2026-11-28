# T-06：修正 CJK 全形標點黏詞 Bug、拆出 `KbExtractor` 並抽離共用的 JSON／截斷小工具

- **對應審查發現**：REV-10、REV-11
- **優先級**：**P1**（實際檢索品質 Bug + God Class 瘦身 + 消除 10+ 檔重複工具）
- **分類**：模組切分、斷詞正確性與工具重用
- **影響檔案**：
  - [Tokens.java](../../src-server/lunchtime/ai/Tokens.java#L31-L37)
  - [KnowledgeIndex.java](../../src-server/lunchtime/ai/KnowledgeIndex.java#L327-L363)（及第 704–945、993–1006 行）
  - [ZhConv.java](../../src-shared/lunchtime/ai/text/ZhConv.java)
  - [ItemNames.java](../../src-client/lunchtime/ai/client/ItemNames.java#L195-L198)
  - [ModelCatalog.java](../../src-server/lunchtime/ai/ModelCatalog.java#L399-L402)（`first` 缺 null check）
  - 其餘重複實作 JSON 取值／截斷的檔案：`CliBackend`、`StreamEvents`、`ConfigService`、`KbTools`、`KbFacts`、`StructureTools`、`AskService`、`KnowledgeBase`、`AdvisorScreen`、`SettingsView`

---

## 問題摘要與現況證據

1. **CJK 斷詞把全形標點黏進詞彙（REV-11 Bug）**：
   - `Tokens.isCjk(int cp)`（[Tokens.java](../../src-server/lunchtime/ai/Tokens.java#L31-L37)）包含了 `Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION`。
   - `KnowledgeIndex.tokenize`（第 729 行）直接呼叫 `Tokens.isCjk(cp)`，導致 `"稻米、番茄，高麗菜。"` 不會在 `、`、`。`、`「`、`」` 處斷開，實際產出 `[稻米、番茄, 稻米、, 米、番, 、番茄, ..., 高麗菜。, 麗菜。, 菜。]`（已由 `TokenizePunctuationReproTest` 實測重現！）。
2. **`KnowledgeIndex`（1,007 行）職責混雜（REV-10）**：
   - 同時混雜資料模型、Jar/FAQ/JSON 抽取邏輯與 BM25 檢索器。
3. **JSON 安全取值與單行字串截斷在 10+ 檔重複實作（REV-11）**：
   - 各檔各自複製 `prim` / `str` / `num` / `bool` 與 `shorten` / `first` / `trim`，且 `ModelCatalog.first(String s, int n)` 未檢查 `s == null`，有 NPE 風險。

---

## 設計原則（簡單務實／不過度設計）

- **不搬動 `src-shared` / `src-server` / `src-client` 目錄結構**，只需於註解與文件釐清「`src-server` 為雙端共用腦袋核心，嚴禁逆向 import `lunchtime.ai.client.*`」。
- `KbExtractor` 採套件私有（package-private）設計，與既有 `KbFacts` 並列，不引入多餘的抽取介面或外掛系統。
- 共用小工具控制在 60 行以內（例如 `src-shared` 下的純靜態工具），不做成肥大的 Utils 雜物間。

---

## 建議修改方向

1. **統一不含標點的 CJK 表意文字判定**：
   - 在 `src-shared` 的 `ZhConv` 新增 `public static boolean isCjkIdeograph(int cp)`（涵蓋 CJK 統一表意文字、Ext-A、相容表意文字，**不含** `CJK_SYMBOLS_AND_PUNCTUATION`）。
   - `KnowledgeIndex.tokenize` 與 `ItemNames.isCjk` 改用 `ZhConv.isCjkIdeograph(cp)`；`Tokens.estimate` 可決定保留全形標點計數或同步只計表意文字。
2. **將抽取邏輯拆出至 `KbExtractor.java`**：
   - 將 `KnowledgeIndex` 的 `indexJar`、`indexFaqDir`、`indexLang`、`indexRecipe`、`parseResult`、`collectIngredients`、`indexAdvancement`、`indexBookPage` 移至套件私有 `KbExtractor`，讓 `KnowledgeIndex` 瘦身至 ~650 行，專注於索引儲存、衝突表與檢索。
3. **抽離精簡共用工具**：
   - 在 `src-shared` 建立極簡工具（例如 `lunchtime.ai.util.JsonUtil`），提供 null-safe 的 `str`、`intOf`、`bool` 與 `shorten`（修復 `ModelCatalog.first` 的 NPE），逐步替換 10+ 檔中的重複私有方法。

---

## 驗收標準（Acceptance Criteria）

- [ ] `KnowledgeIndex.tokenize("稻米、番茄，高麗菜。")` 產出的所有 token 均不含 `、`、`，`、`。`，且正確包含 `"稻米"`、`"番茄"`、`"高麗菜"`。
- [ ] `KnowledgeIndex.tokenize("「烹飪鍋」（農夫樂事）")` 正確切出 `"烹飪鍋"` 與 `"農夫樂事"`，不含全形括號與引號。
- [ ] `KbExtractor` 成功拆出且 `KnowledgeIndex` 行數明顯下降，現有 `KnowledgeIndex` 公開與套件方法行為不變。
- [ ] `ModelCatalog.first`（或取代後的共用 `shorten`）傳入 `null` 時安全回傳空字串，不拋 `NullPointerException`。
- [ ] `TokenizePunctuationReproTest` 轉為通過並加入 `scripts/run-tests.sh`；`KnowledgeIndexTest`、`ZhConvTest`、`TokensTest` 全數通過。

---

## 對應測試說明

- **問題重現測試**：[TokenizePunctuationReproTest.java](../../tests/lunchtime/ai/TokenizePunctuationReproTest.java)
  - **本機驗證狀態**：已使用 Windows JDK 25 + Gson 2.10.1 **實際編譯並執行，成功重現 REV-11 Bug（`FAILED 10`，`exit=1`）**，明確印出 `稻米、番茄`、`米、`、`「烹飪鍋」` 等跨標點 token。
- **行為保護測試**：
  - [KnowledgeIndexTest.java](../../tests/lunchtime/ai/KnowledgeIndexTest.java)（已在本機實測通過）
  - [ZhConvTest.java](../../tests/lunchtime/ai/text/ZhConvTest.java)（已在本機實測通過）
  - [TokensTest.java](../../tests/lunchtime/ai/TokensTest.java)（已在本機實測通過）
