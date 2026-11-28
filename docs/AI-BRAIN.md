# AI 腦袋（b-2.5.8）：資料庫檢索＋token／對話管理

寫於 2026-11-28，Asia/Taipei。範圍只改「腦袋」：檢索、工具、session、壓縮與提示詞策略。F7 UI、設定頁、清空／復原、字型與貼上行為維持不變。

2.5.7 的核心問題不是「少塞一點文字」就能修好。每一問開新行程、只附上截斷的最近 3 輪，模型會忘掉自己的思考；同時又把一堆知識庫片段塞進 prompt，token 很快燒光，而且跟「那個／它」這種追問合不來。這份文件先查現成做法，再定 2.5.8 的架構。

## 1. 查到什麼

### 檢索（RAG／遊戲百科）

現成生產 RAG 幾乎都不是「把搜到的文章整段丟進 prompt」而已，而是一條管線：

1. **查詢改寫**：把「那碗從哪來」「它呢」改成可檢索的獨立問題，必要時拆成子問題。[Production RAG Architecture (2026)](https://nextolive.com/engineering/production-rag-architecture/)、[Anyscale retrieval strategies](https://docs.anyscale.com/rag/quality-improvement/retrieval-strategies)
2. **混合檢索**：BM25（精確物品名、ID、模組 id）＋向量（同義／改寫）。兩者用 RRF 合併。[Kensink Advanced RAG](https://www.kensink.com/llm/rag/architectures/advanced/)、[Board Game Librarian RAG pipeline](https://boardgamelibrarian.ai/wiki/rag-pipeline)
3. **重排**：先取約 50 筆，再用 cross-encoder 留 5–10 筆。延遲高，小語料或緊 latency 時可省略。
4. **引用**：生成時要求標來源，不要把 chunk 當不可追溯的散文。

對**遊戲／結構化 metadata** 語料，[game-retrieval-bench](https://github.com/kimeyu/game-retrieval-bench) 的結論很關鍵：在關鍵字豐富的遊戲資料上，**BM25 整體勝過 dense embeddings**（exact-term 尤其如此）；hybrid＋rerank 最好，但 BM25 已有約 91% 的最佳 nDCG，延遲低四個數量級。Dense 單獨甚至不在 Pareto 前沿。物品 id、中英文名、配方結果正是這種語料。

### 結構化查詢，而不是文本傾倒

Minecraft 模組助手裡，做得比較好的專案都把配方當**即時查表**，而不是事前灌進一篇大文字：

- **[ModPedia](https://www.curseforge.com/minecraft/mc-mods/modpedia)**（1.21.1 NeoForge 等）：本地 `knowledge.db`＋SQLite FTS5 搜手冊／Wiki／tooltip／任務；**不把整份 JEI 配方抄進資料庫**，AI 用工具在需要時查工作台／熔爐等。搜尋-only 模式在沒有模型時仍可用。
- **[Pack-Brain](https://github.com/zynox-xonyz/minecraft-ai-pack-brain)**：從已安裝模組抽 SQLite；回答是「用程式收集證據，再請模型只根據那些事實寫短答」，並有 tool-calling 與 grounded pipeline。
- **[MCAI](https://github.com/julianneil/mcai)**：即時配方 grounding，而不是把配方全文塞進每次 prompt。
- **[NotchNet](https://github.com/aaravchour/NotchNet)**：典型 wiki RAG，適合散文說明，對「這個包裡的實際配方」不夠精確。

### CLI 的 session、快取、壓縮、MCP

我們已經在用的三個 CLI，原生就支援「續同一個腦袋」，也都能掛 MCP 工具：

| CLI | 續 session | 壓縮 | 工具 / MCP | 快取含義 |
| --- | --- | --- | --- | --- |
| [Grok](https://docs.x.ai/build/features/sessions) | `grok --resume <id>`（headless 從 JSON 讀 `sessionId`） | `/compact`；視窗將滿會自動 compact（約 85%） | 專案 `.grok/config.toml` 或 `.mcp.json`；工具名 `server__tool`；headless 可用 `--allow` | 同一 session 內歷史與工具結果由 CLI 自己帶，不必我們重貼 |
| [Claude Code](https://code.claude.com/docs/en/cli-reference) | `claude --resume` / `-r` | `/compact` 會換成摘要並讓 conversation cache 失效 | `--mcp-config` 或專案 `.mcp.json`；[prompt caching](https://code.claude.com/docs/en/prompt-caching) 靠「穩定的前綴」：系統提示＋工具定義放前面，新內容只追加在後面 |
| [Codex](https://learn.chatgpt.com/docs/non-interactive-mode) | `codex exec resume <SESSION_ID>` | `/compact` 是 TUI 指令，`exec` 沒有對等旗標 | `codex mcp add`；專案 MCP 需信任該目錄 | 續 session 會重用工作目錄與工具設定 |

共同教訓：

- **不要每問開新行程再人工貼歷史。** 續同一個 CLI session，模型才留得住先前的思考。
- **不要每回合改系統提示或重貼一大段 KB。** 那會打斷 prompt cache，也把 token 花在重複內容上。
- **知識當工具，而不是當永遠出現在前綴裡的文章。** 模型只在需要時拉取。
- 壓縮：優先用 CLI 原生 `/compact`（Grok／Claude）；Codex 則「請模型寫短 memo → 開新 session，把 memo 當種子」。失敗就用本地摘要當種子。

### 向量模型在模組裡可不可行

[LangChain4j in-process ONNX](https://docs.langchain4j.dev/apidocs/dev/langchain4j/model/embedding/onnx/allminilml6v2/AllMiniLmL6V2EmbeddingModel.html) 可以把量化 all-MiniLM-L6-v2（約 22 MB，384 維）跑在 JVM 裡，記憶體大概再加數十 MB。技術上做得到，但：

- 遊戲語料以物品 id／譯名／配方為主，BM25 已經很強；
- 模組要跟遊戲共用記憶體與 TPS，再加 ONNX runtime 與模型權重不划算；
- 中英對照與同義詞用詞表就能覆蓋「糍粑盤／糍粑碗」這類問題。

**2.5.8 不做 in-process embeddings。** 若之後有明顯的「只講概念、沒有物品名」缺口，再以可選依賴加上。

## 2. 選定的架構

```
玩家提問（F7 / /ai）
    │
    ├─ QueryRewriter（本地、不另開模型）
    │     用 session 焦點物品把「那個／它／這碗／剛剛」補成可搜的問題
    │
    ├─ 同一個玩家 → 同一個 CLI session（--resume）
    │     系統提示＋工具定義只在新 session／壓縮後寫一次
    │     這一輪只送：問題、（若尚未送過的）圖片、改寫提示
    │     不重貼知識庫全文、不重貼舊歷史、不重送舊圖片
    │
    ├─ 知識庫以工具出現，不預先傾倒
    │     MCP：search_items / get_item / get_recipe / get_usage / search_docs / get_doc
    │     真實 CLI：工作目錄寫入 .grok/config.toml 與 .mcp.json
    │     後備：CLI 不會叫工具時，由模組用改寫後的問題本地執行同一組工具，只附這一輪的工具結果
    │
    └─ 預算與壓縮
          優先用 CLI 回報的 session_tokens，否則累加估算
          超過門檻（預設視窗 128K 的 60%，或設定裡的絕對 token）→ compact
          /清空 仍只清這個玩家的對話與 CLI session
```

### 知識層（重寫，不再用「retrieve 一段文字塞進 prompt」）

保留「從模組 jar／語言檔／配方／Ponder／FAQ 抽取」這件事，但索引改成結構化庫 `KbStore`：

- `item`：id、中英文名、tooltip 摘要
- `recipe`：type、result、ingredients、source（圖，不是散文）
- `doc`：ponder／FAQ／書籍／成就，短 chunk（約 400–600 字元），帶穩定 `source` id

工具（名稱固定，給 MCP 與本地後備共用）：

| 工具 | 作用 |
| --- | --- |
| `search_items` | 用改寫後的查詢做詞彙／BM25＋同義詞檢索，回少數候選（id＋顯示名＋分數） |
| `get_item` | 指定 id 的名稱、tooltip、相關 doc 指標 |
| `get_recipe` | 以該物品為**產物**的配方（結構化材料清單） |
| `get_usage` | 以該物品為**材料**的用法 |
| `search_docs` | 搜 Ponder／FAQ／書籍／成就 |
| `get_doc` | 依 source id 取單篇（含引用） |

本地檢索：中英 token、CJK 二字、同義詞、物品 id 精確命中加分。結果用簡單特徵重排（完全吻合名稱／id、配方產物、文件來源種類），不做 cross-encoder。每則工具回傳都帶 `source`，並有 token 上限（單次工具約數百～千 token，避免一次叫回整本配方書）。

模組在 localhost（僅 127.0.0.1、隨機 port、一次性 token）開一個極小的工具 HTTP 介面；`scripts/lunchtime-kb-mcp` 是 stdio MCP 代理。索引也會寫一份快照到 `config/lunchtime-ai/kb/`，MCP 在遊戲 HTTP 不可用時改讀快照（給單元測試與 mock）。

### Session 與提示詞

- **續用** per-player 的 grok／claude／codex session，讓 CLI 保存先前回合與推理。
- 系統提示（只在新 session 或壓縮種子裡完整出現）要求：優先相信工具回傳的【遊戲內實際配方】與文件；用到要標「來源」；不知道就說不知道；用 session 上下文理解「那個／它」；需要時再呼叫工具，不要臆造這個包沒有的模組。
- 續問時只送本輪問題與（可選的一行）改寫提示，例如「這一問可能指：farmersdelight:… 糍粑碗」。不把舊 3 輪對話再貼一次。
- 圖片第一次用 `--image`／`--add-dir`（沿用 2.5.7 的 argv 修正，不用會在 Windows 炸掉的 `--prompt-json`）；之後只在文字裡引用，不重送檔案。
- **Resume 失敗**（session not found 等）：用最近幾輪做成短 memo，開新 session 當種子，再重試本輪問題。
- **壓縮**：達門檻先走 CLI `/compact`（同一 session id 可保留）；若走後備（摘要＋新 session），種子＝memo＋「仍相關的焦點物品 id，請用工具自取」，**不**把整庫再倒進去。壓縮後清空「已送過的圖片／已預取的工具結果」標記，因為新 session 沒見過那些檔案；焦點物品保留。`/清空` 全部重置（含焦點、已送圖片、resume id）。
- 設定已有「上下文視窗（token）」「壓縮門檻（%）」；新增可選的絕對門檻 `compactMaxTokens`（0＝用百分比）。預設 60% × 128000 ≈ 76,800 tokens，落在 60–80K 這段。

### Token 預算（每輪新內容，目標）

| 區塊 | 新 session／壓縮後 | 續 session 的後續回合 |
| --- | --- | --- |
| 系統提示＋工具說明 | ~800–1,200 | 0（已在 session／cache 前綴） |
| 玩家狀態 | 短 | 短（可省略若無變化，2.5.8 仍附一行以免座標過期） |
| 本輪問題＋改寫提示 | 問題本身 | 問題本身 |
| 預先傾倒的 KB | **0**（改由工具拉） | **0** |
| 本地後備時的工具結果 | 僅本輪新結果，cap ~1,800 | 僅尚未回過的新結果 |
| 圖片 | 只送還沒送過的 | 引用，不重送 |

這樣「每輪新送的上下文」很小；真正的記憶在 CLI session。累計 session tokens 用來觸發壓縮，不再靠「每問砍歷史」省錢。

## 3. 評估計畫

1. **單輪檢索**：把 2.5.7 的 21 題擴成約 40 題，含配方、物品別名、Create 機器、Ponder／用途、以及「這個包沒有的東西」（應答不知道）。對同一索引比較：2.5.7 `retrieveLegacy`／2.5.7 新 retrieve 文字傾倒，對上 2.5.8 工具結果是否命中正確 item／recipe／doc id。
2. **多輪與代詞**：成組追問，例如「糍粑盤怎麼做」→「那碗從哪來」→「剛剛第一個問題問什麼」。改寫後的查詢應帶出上一輪焦點；mock／真實 CLI 的回覆應能指回第一問。
3. **Token**：每輪記錄送出位元組、本輪估算、累計 session tokens、resume id、呼叫過的工具／回傳的 id、是否重送 KB／圖片。用低門檻跑一次壓縮，確認觸發、種子、新累計。
4. **遊戲內**（SP、cheats off、rejoin、不造假資料）：上述腳本；mock CLI 必須真正按 session id 記歷史，並實際呼叫工具。若盒子上有已登入的真實 CLI 再跑一遍；目前盒子上的 grok 1.0.92 **未登入**，故真實 CLI 列為未驗證。

## 4. 明確不做（本版）

- 不在模組進程內掛 embedding / ONNX。
- 不改 UI 視覺（除設定裡多一個絕對壓縮門檻欄位）。
- 不做 Phase B（JEI／REI 視窗裝飾）。
- 不把 MCP 暴露到區網以外（只綁 127.0.0.1）。

## 5. 來源

- https://nextolive.com/engineering/production-rag-architecture/
- https://docs.anyscale.com/rag/quality-improvement/retrieval-strategies
- https://www.kensink.com/llm/rag/architectures/advanced/
- https://boardgamelibrarian.ai/wiki/rag-pipeline
- https://github.com/kimeyu/game-retrieval-bench
- https://www.curseforge.com/minecraft/mc-mods/modpedia
- https://github.com/zynox-xonyz/minecraft-ai-pack-brain
- https://github.com/julianneil/mcai
- https://github.com/aaravchour/NotchNet
- https://docs.x.ai/build/features/sessions
- https://docs.x.ai/build/features/mcp-servers
- https://code.claude.com/docs/en/cli-reference
- https://code.claude.com/docs/en/prompt-caching
- https://code.claude.com/docs/en/mcp-quickstart
- https://learn.chatgpt.com/docs/non-interactive-mode
- https://learn.chatgpt.com/docs/developer-commands

## 2.5.9 同名異模組與獲得途徑

玩家回饋：模型分不清不同模組裡同名的物品（例如稻米：`kaleidoscope_cookery:rice` 對 `farmersdelight:rice`）。

- `search_items` / `get_item` 一律帶 namespace id、模組顯示名（item group 的 zh_tw，否則 mods.toml）、類型提示（seed/crop/food/block）、以及 `c:` 等有用標籤。
- 同一顯示名稱跨模組時標記 `ambiguous`，並回傳全部候選，不因 limit 丟掉另一個模組。
- 查詢裡若出現模組名、完整 id、或 session／手持脈絡，提高該命名空間的分數。
- `get_item` / `get_usage` 的 `obtain` 含：可從資料包推得的種植／說明（進度、invalid_placement、JEI info）、方塊／箱子／生物戰利品、以及產出該物的配方。不編造資料包沒寫的種植條件。
- 系統提示要求：能確定就只答那一個，否則並列或反問；可用 `c:seeds/rice` 這類標籤說明共通標籤，但不要把不同 id 當成同一物品。
- 模組中文名優先取 zh_tw（item_group / itemGroup，含 `cookery_main` 這類 `_main` 鍵），zh_cn 只當查詢別名，避免「森羅物語」對不上「森罗物语」。
- `search_items` 在 token cap 截斷後會把被丟掉的同名衝突候選再加回去。

## 2.6.0 本地模式（伺服器沒提供 AI 就在玩家電腦上跑）

需求：「做個本地模式，server 沒有提供就預設啟動本地」。

偵測（客戶端 `AiMode`，每次登入時跑一次）：

1. NeoForge 1.21.1 的 `optional()` payload：對方沒有這個頻道時，協商會略過（`NetworkComponentNegotiator` 只對非 optional 的缺漏回報失敗），不會斷線。`NetworkRegistry.hasChannel(conn, PLAY, lunchtime_ai:c2s)` 回 false。沒有頻道就直接進本地模式。
2. 有頻道時送 REFRESH，最多等 5 秒等 STATUS。如果 STATUS 帶 `serverAi=false`（伺服器 `config.json` 的 `serverAiEnabled=false`，或這位玩家不在 AI 白名單裡），或伺服器回 ERROR，就切本地模式。其他 STATUS 一律走伺服器模式，2.6.0 以前沒有這個欄位的舊伺服器也一樣。5 秒內沒回應也切本地模式。
3. 單人世界與區網主機一律用內建伺服器。那本來就在同一台電腦上，關閉作弊時開檔玩家照樣算管理者。這種情況下選「強制本地」，效果等同內建伺服器模式，因為兩個大腦不能同時佔用同一組靜態狀態。
4. 狀態有五種：`OFF`／`PROBING`（偵測中）／`SERVER`／`LOCAL`／`UNAVAILABLE`。聊天視窗標題列有徽章（伺服器／本地／偵測中…／無 AI），「狀態」分頁顯示模式、原因與知識庫來源。「設定 → AI 模式（僅此裝置）」有三個選項：自動（預設）、強制本地、強制伺服器，存在 `config/lunchtime-ai/client-display.json` 的 `aiMode`。

本地大腦（`LocalBrain`）：

- 和伺服器跑同一套程式碼。`AiPeer` 抽象出「回覆給誰」：`ServerPeer` 包住線上的 ServerPlayer，本地的 peer 把 S2C 直接送進客戶端 UI。`AiDispatch` 處理 REFRESH、CONFIG_*、MODELS、CLEAR、UNDO、IMAGE_CHUNK、ASK，兩邊共用。所以 CLI（grok/claude/codex）、KB gateway、`lunchtime-kb-mcp`、BM25、session resume、壓縮、同名異模組、清空／復原都一樣。
- 資料放在 `<gameDir>/config/lunchtime-ai/local/`。第一次會從上一層（單人世界設定）複製 `config.json` 和自訂 FAQ。後端與 CLI 路徑都在設定分頁改，存到本地 config。白名單在本地模式下不適用。
- 知識庫：掃描客戶端 `mods/` 的 jar，包含 lang、配方、標籤、戰利品、ponder、FAQ。快照與模組指紋寫在 `local/kb/`。記憶體索引每次進服重建，約 1 秒多。
- 配方：1.21.1 進服時與 `/reload` 後，伺服器仍會用 `ClientboundUpdateRecipesPacket` 同步完整配方表。`RecipesUpdatedEvent` 會抓下快照（`ClientRecipes`），再用 `KnowledgeIndex.mergeSyncedRecipes` 合併：
  - 兩邊都有的配方：沿用 jar 版本，因為它保留 `#tag` 食材。
  - 伺服器沒有的配方：移除，例如條件關掉的、資料包或 KubeJS 刪掉的。
  - 伺服器獨有的配方：加入，例如原版 minecraft jar 的配方、執行期才產生的配方。vanilla 類型排在前面。

  `/reload` 後會重建索引。
- 誠實降級：
  - 伺服器端資料包改動的戰利品表、進度、標籤，本地看不到。本地只讀 jar 裡的 JSON。
  - 同步來的配方，食材如果不是單一標籤，只記第一個符合的物品。
  - 原版物品沒有 zh_tw 名稱索引：minecraft jar 不在 `mods/`，伺服器模式也是這樣。

伺服器端新增 `serverAiEnabled`（預設 true）：設成 false 時，伺服器對 2.6.0 以上的客戶端回 `serverAi=false`，玩家會自動改用本地。

## 2.6.1 結構定位（村莊、女巫塔、地獄要塞等）

新增兩個 MCP 工具：`locate_structure`（找最近的 1–5 個結構）和 `list_structures`（列出這個世界會生成的結構）。

- **怎麼算**：用遊戲自己的世界生成邏輯，在背景執行緒重做 `/locate` 的步驟：放置候選區塊 → 結構集權重挑選 → `findValidGenerationPoint`。座標是結構起點區塊的角落（和 `/locate` 一樣），距離是水平距離，四捨五入方式也和 `/locate` 相同。`/locate` 只回傳第一個找到的格環，不一定是真正最近的；這個工具會依距離排序，所以有時比 `/locate` 更近。實測時把這個工具的座標拿去 `/locate`，都能定位到同一點。
- **三種情況**：
  1. 單人世界，或伺服器有裝本模組：直接用伺服器的 registry 和種子算，玩家不需要提供任何東西。
  2. 伺服器沒裝本模組（本地模式）：需要種子。玩家在聊天輸入 `/ai seed <種子>`。程式先比對 `BiomeManager.obfuscateSeed` 雜湊，不符就拒收；再抽樣最多 400 個已載入區塊的生態域，相符率低於 95% 就停用並說明原因。種子依伺服器位址分開存在 `config/lunchtime-ai/local/structure-seeds.json`，用 `/ai seed clear` 清除。沒有種子時，工具會明確回答「無法推算」，不會用猜的。
  3. 本地模式只支援預設（NORMAL）世界類型：主世界、地獄、終界。
- **名稱**：原版結構沒有官方語言鍵。中文名一部分取自地圖和進度的譯名，另外 13 個是手寫的（見 `structure-names.json`）。模組結構顯示為「模組名：Path」。支援別名（女巫塔→沼澤小屋、地域堡壘→地獄要塞），也支援群組（村莊＝各種村莊）。名稱有歧義時回 `needs_clarification`，讓模型先問玩家。
- **玩家身分**：所有提問都在同一個 worker 上依序執行，所以 `ActiveAsk` 一定是目前這一問。CLI 另外會收到 `LUNCHTIME_ASK_ID` 環境變數，MCP 腳本把它放進 `X-Lunchtime-Ask` 標頭，閘道據此記錄 match / missing / mismatch。Grok CLI 1.0.92 會把父行程的環境變數傳給 MCP 子行程（用 `grok mcp doctor` 實測過）。
- **效能**：使用獨立的單一執行緒 executor（佇列 2，滿了直接回「忙碌中」），每次搜尋預設 8 秒預算（`structureSearchBudgetMs`，可設 1000–20000）。KB 閘道執行緒加到 4 條，結構搜尋不會卡住 search_items。實測每次查詢 2–1000 ms，搜尋期間 TPS 約 16–24。
- **修正**：`lunchtime-kb-mcp` 以前只要 work 目錄已經有一份，就永遠不會被 jar 裡的新版取代，模組升級後新工具對 CLI 不可見。現在 jar 內建版本有差異時會自動覆蓋（設定了 `LUNCHTIME_SCRIPTS` 開發覆寫時除外）。
- 設定：`structureToolsEnabled`（預設 true）、`structureSearchBudgetMs`（預設 8000）。
