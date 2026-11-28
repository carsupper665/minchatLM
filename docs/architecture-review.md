# Lunchtime AI 架構與程式碼品質審查報告

> **審查日期**：2026-11-29
> **審查範圍**：`src-shared/`、`src-server/`、`src-client/`、`scripts/`、`tests/`、`compile.sh`（共 70 個產品 Java 檔、10 個測試檔、10 個腳本，合計約 21,900 行 Java 程式碼）
> **知識圖譜依據**：`graphify-out/GRAPH_REPORT.md`（2,268 個節點、6,673 條邊、87 個社群；God Nodes 包含 `AdvisorScreen`、`KnowledgeIndex`、`RecipePanel`、`SettingsView`、`EmiAdapter`、`CliBackend`、`UiFonts`、`AiPeer`、`KbFacts`、`AiConfig`）
> **設計原則**：職責單一、模組邊界清晰、消除死碼與重複實作、**不過度設計（優先採用最直白簡單的做法）**、提高純 Java 可測試性。

---

## 1. 整體架構總評

### 1.1 架構優點
1. **伺服器與客戶端本地大腦共用（`AiPeer` + `AiDispatch`）**：
   透過輕量的 `AiPeer` 介面（僅 13 個方法）將 `ServerPeer`（Dedicated / Integrated Server）與 `LocalBrain.Peer`（Client Local Mode）統一交由 `AiDispatch` 與 `AskService` 處理，讓 CLI 呼叫、知識庫檢索、Session 續接、壓縮與復原邏輯在兩端完全一致，沒有為本地模式複製第二套 AI 管線。
2. **工具驅動（Tool-Driven）的知識庫與本機閘道設計**：
   `KbGateway` 只綁定 `127.0.0.1` 隨機埠搭配一次性 Bearer Token，由輕量 Python stdio 代理 `lunchtime-kb-mcp` 轉發 MCP 工具呼叫，並在遊戲未啟動時自動退回 JSON 快照（`kb/snapshot/`），兼顧安全性、離線評估與跨 CLI（Grok / Claude / Codex）相容性。
3. **執行緒邊界與防卡頓意識明確**：
   2.6.3 針對主執行緒（Render thread / Server thread）做了大量非同步化（圖片縮圖與重編碼移至背景 worker、`CliResolver` 背景預熱、`AcpClient` 獨立讀寫執行緒與無鎖 `close()`、`ProgressBatcher` 100ms 批次合併 S2C 封包），有效避免阻塞遊戲 TPS 與 FPS。
4. **無外部測試框架束縛的直白測試風格**：
   `tests/` 下採用獨立 `public static void main` 測試執行器搭配 `scripts/mock-grok` / `mock-claude` / `mock-codex`，不依賴龐大的測試框架即可驗證協定解析、DIB 解碼與 CLI 參數組裝。

### 1.2 核心痛點
1. **大型 God Classes 職責過載，UI 與狀態／業務邏輯緊密耦合**：
   - `AdvisorScreen.java`（2,002 行，圖譜 105 條邊，Betweenness Centrality 高達 0.102）：同時承擔視窗與分頁排版、聊天泡泡繪製、文字選取、Status 分頁 JSON 解析與繪製、圖片晶片（Chip）生命週期與材質管理、剪貼簿非同步貼上狀態機、斜線指令提示框、分隔線拖曳與游標管理、配方自動開啟重試等近 10 種職責。
   - `SettingsView.java`（1,152 行，62 條邊）：將 18 個設定欄位的表單狀態、字串轉型、JSON 序列化／反序列化、下拉選單與按鈕命中測試（Hit-testing）全部塞在單一類別，且存在多組平行的 `switch (id)`。
   - `CliBackend.java`（1,021 行）與 `KnowledgeIndex.java`（1,007 行）：前者混雜三個後端的命令列組裝、程序管理、串流／非串流輸出解析與錯誤清理；後者同時包含底層資料模型、Jar 掃描、配方與進度 JSON 解析、舊版（2.5.6）與新版 BM25 檢索器。
2. **跨版本演進留下的死碼（Dead Code）與雙軌重複檔案**：
   - 2.5.6 → 2.5.7 → 2.5.8 → 2.6.3 快速迭代過程中，留下了多處已停用但未清理的類別與方法（如 `PromptJson`、`CliBackend.buildGrokJson`、`Pictures.shrinkJpeg` / `shrinkLoop`、`KnowledgeIndex.retrieveLegacy`、`KnowledgeIndex.chunkDf` 等）以及數處恆假／無效條件判斷。
   - `scripts/lunchtime-kb-mcp` 與 `src-server/lunchtime/ai/kb/lunchtime-kb-mcp`（各 385 行）位元組完全相同，屬於雙份維護的重複腳本；圖片 JPEG 壓縮、字串截斷、JSON 安全取值、CJK 字元判定等工具邏輯散落在 5～10 個類別中各自實作。
3. **三層目錄（`src-shared` / `src-server` / `src-client`）名義與實際相依不符，且靜態全域狀態缺乏實例邊界**：
   - `src-client` 直接 import `src-server` 的 15 個核心類別（含 `KnowledgeIndex.RecipeInfo`、`ShadowWorld`、`AiConfig`、`AskService` 等），使 `src-server` 實際上成為「共用 AI 核心 + Dedicated Server 事件」，而非純 Server 層。
   - `AiConfig`、`SessionStore`、`ConversationStore`、`KnowledgeBase`、`KbGateway`、`AskService`、`ActiveAsk` 全部依賴 `static` 全域單例。當客戶端在「遠端伺服器 `LocalBrain`」與「單人整合伺服器 `ServerEvents`」之間切換時，只能靠脆弱的 `ServerEvents.beforeServerStart = LocalBrain::stop` 回呼與手動 `resetCache()` 搶奪同一組靜態變數。
4. **核心類別耦合 `net.minecraft.*` 導致純 Java 單元測試難以覆蓋**：
   - 如 `AiConfig`、`Tokens`、`QueryRewriter`、`StreamEvents`、`WslSupport`、`CliResolver` 本質上是純 Java 邏輯，卻因與其他依賴 `LunchtimeAi.LOGGER`（載入 `@Mod` 與 NeoForge 類別）或 `ServerPlayer` 的類別放在同一編譯單元，在沒有 `testenv`（Minecraft / NeoForge jar）的環境下無法直接用標準 JDK 單獨編譯與測試。

---

## 2. 審查發現清單（依嚴重度 P0 → P1 → P2 排序）

### 總覽表

| 編號 | 嚴重度 | 分類 | 標題 | 主要影響檔案 |
| :--- | :---: | :--- | :--- | :--- |
| **REV-01** | **P0** | 狀態管理與正確性 | `AskService` 圖片每日配額（`imagesPerDay`）檢查存在邏輯漏洞，繞過了 `rawList` 上傳途徑 | `src-server/lunchtime/ai/AskService.java` |
| **REV-02** | **P0** | 並行與執行緒安全 | `AskService.QUEUE` 計數器被 `compactConversation` 當作互斥鎖（CAS 0→1），與 `ask()` 產生競態條件並破壞佇列計數 | `src-server/lunchtime/ai/AskService.java` |
| **REV-03** | **P0** | 設計乾淨度與資源管理 | 全域靜態狀態（`AiConfig` / `SessionStore` / `KbGateway`）在 Server 與 `LocalBrain` 間共用，且 `KbGateway` 每次重建索引都洩漏 4 條執行緒的 `ThreadPoolExecutor` | `src-server/lunchtime/ai/KbGateway.java`、`LocalBrain.java`、`ServerEvents.java` |
| **REV-04** | **P1** | 多餘代碼與重複檔案 | `scripts/lunchtime-kb-mcp` 與 `src-server/lunchtime/ai/kb/lunchtime-kb-mcp`（385 行 Python）完全重複，存在雙份維護不一致風險 | `scripts/lunchtime-kb-mcp`、`src-server/lunchtime/ai/kb/lunchtime-kb-mcp`、`compile.sh` |
| **REV-05** | **P1** | 多餘代碼與重用抽離 | `Pictures` 與 `ClientImages` 殘留未使用的舊版 JPEG 壓縮程式碼，與 `src-shared` 的 `ImageFit` 重複 | `src-server/lunchtime/ai/Pictures.java`、`src-client/lunchtime/ai/client/ClientImages.java`、`src-shared/lunchtime/ai/net/ImageFit.java` |
| **REV-06** | **P1** | 多餘代碼（死碼清理） | 跨版本遺留的死碼、廢棄類別（`PromptJson`）與恆假／無效邏輯分支 | `PromptJson.java`、`KnowledgeIndex.java`、`AskService.java`、`EmiAdapter.java` 等 10 檔 |
| **REV-07** | **P1** | 模組化與 God Class 切分 | `AdvisorScreen`（2,002 行，105 條邊）職責過載，混雜三個分頁、剪貼簿非同步狀態機與縮圖材質快取 | `src-client/lunchtime/ai/client/AdvisorScreen.java` |
| **REV-08** | **P1** | 模組化與簡化設計 | `SettingsView`（1,152 行）存在平行 `switch` 與重複狀態映射，`AiConfig` 與 `ConfigService` 欄位預設值三處不一致 | `src-client/lunchtime/ai/client/SettingsView.java`、`src-server/lunchtime/ai/ConfigService.java`、`AiConfig.java` |
| **REV-09** | **P1** | 模組化與重用抽離 | `CliBackend`（1,021 行）、`CliResident`、`ModelCatalog` 與 `WslSupport` 重複實作外部程序啟動、WSL 包裝與串流讀取 | `src-server/lunchtime/ai/CliBackend.java`、`CliResident.java`、`ModelCatalog.java`、`WslSupport.java` |
| **REV-10** | **P1** | 模組化與邊界明確 | `KnowledgeIndex`（1,007 行）職責混雜且 `src-client`（`ClientRecipes`）直接跨層依賴 `src-server` 內部類別 | `src-server/lunchtime/ai/KnowledgeIndex.java`、`src-client/lunchtime/ai/client/ClientRecipes.java` |
| **REV-11** | **P2** | 可重用性與合理抽離 | JSON 安全取值（`prim`/`str`/`num`/`bool`）、字串截斷（`shorten`/`first`/`trim`）與 CJK 判定在 10+ 個類別中重複實作 | `src-shared/`、`src-server/`、`src-client/` 多個檔案 |
| **REV-12** | **P2** | 模組化與重複消除 | 配方檢視器區塊（`RecipePanel` + `EmiAdapter` / `JeiAdapter` / `ReiAdapter`）座標轉換瑣碎與 Adapter 樣板重複 | `src-client/lunchtime/ai/client/recipe/*` |
| **REV-13** | **P2** | 不過度設計與腳本清理 | `compile.sh`、`scripts/compile.box.sh` 與 `scripts/run-tests.sh` 高度重複 Classpath 組裝，且測試執行清單漏跑 6 個既有測試 | `compile.sh`、`scripts/compile.box.sh`、`scripts/run-tests.sh` |
| **REV-14** | **P2** | 可測試性與測試缺口 | 核心純邏輯類別因綁定 `LunchtimeAi.LOGGER` 或缺少單元測試，導致無 `testenv` 時無法獨立編譯驗證 | `src-server/lunchtime/ai/*`、`tests/` |

---

### REV-01：〔P0〕`AskService` 圖片每日配額（`imagesPerDay`）檢查存在邏輯漏洞，繞過了 `rawList` 上傳途徑

- **嚴重度**：P0（功能正確性與配額防護失效）
- **分類**：1. 設計夠不夠乾淨（狀態管理與邊界條件） / 6. 可測試性與測試缺口
- **確切檔案路徑與行號範圍**：
  - [AskService.java](../src-server/lunchtime/ai/AskService.java#L105-L152)
  - [AiDispatch.java](../src-server/lunchtime/ai/AiDispatch.java#L104-L127)
- **問題說明**：
  在 2.6.3 將圖片壓縮移至背景執行緒後，`AiDispatch.handle`（第 126 行）呼叫的是：
  ```java
  AskService.ask(peer, p.text, List.of(), raws, p.requestId, false, recipeCtx);
  ```
  此時傳入的 `images`（即 `imgs`）永遠是空清單 `List.of()`，所有玩家上傳的圖片都放在 `raws`（即 `rawList`）。
  然而在 `AskService.ask` 第 122–150 行：
  ```java
  List<Pictures.Saved> imgs = images == null ? List.of() : new ArrayList<>(images);
  final int imageCount = imgs.size() + rawList.size();
  ...
  if (!imgs.isEmpty() && cfg.imagesPerDay > 0
          && session.imagesToday + imageCount > cfg.imagesPerDay) {
      fail(player, requestId, "今天的圖片次數已用完（" + session.imagesToday + " / " + cfg.imagesPerDay + "）。", vanillaChat);
      return;
  }
  session.lastAskEpochMs = now;
  session.asksToday++;
  session.imagesToday += imageCount;
  ```
  因為檢查條件寫成 `!imgs.isEmpty()` 而非 `imageCount > 0`，當玩家從 F7 介面透過 `IMAGE_CHUNK` + `ASK` 上傳圖片時，`imgs` 為空，`!imgs.isEmpty()` 永遠為 `false`！這導致 **`cfg.imagesPerDay` 每日圖片上限在實際遊戲路徑中完全失效**（玩家可無限上傳圖片而不被攔截，儘管 `session.imagesToday` 仍會累加）。
  此外，第 159 行：
  ```java
  for (RawImage r : rawList) imageNames.add(r.destNoExt.getFileName().toString() + ".jpg");
  ```
  在背景 worker 尚未執行 `ImageFit.fit()` 決定副檔名（2.6.3 起未超限的 PNG 會存成 `.png`）之前，主執行緒就硬編碼 `".jpg"` 寫入 `ConversationStore`，導致對話歷史紀錄中的檔名與實際磁碟上的 `.png` 檔案不符。
- **建議的簡單務實改法**：
  1. 將 `AskService.java` 第 143 行的 `!imgs.isEmpty()` 直接改為 `imageCount > 0`。
  2. 在 `RawImage` 建立或存入 `ConversationStore` 時，直接用 `ImageFit.ext(ImageFit.sniff(r.data))`（僅讀取前 12 bytes magic number，O(1) 不解碼）取得正確副檔名，取代硬編碼 `".jpg"`。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - 建立針對配額與每日上限判斷的單元測試（可抽離或直接測試 `PlayerSession` + 配額檢查方法，或測試 `AskService` 的配額邏輯）：
    - **輸入**：設定 `cfg.imagesPerDay = 2`，`session.imagesToday = 2`，傳入 `images = List.of()`、`raws = List.of(new RawImage(...))`（`imageCount = 1`）。
    - **預期行為**：應觸發每日圖片上限拒絕（回傳錯誤訊息 `"今天的圖片次數已用完（2 / 2）。"`），且 `session.imagesToday` 與 `session.asksToday` 不得遞增。
    - **輸入**：傳入 PNG 格式 bytes 的 `RawImage`。
    - **預期行為**：記錄至 `ConversationStore` 的圖片檔名副檔名應為 `.png` 而非 `.jpg`。

---

### REV-02：〔P0〕`AskService.QUEUE` 計數器被 `compactConversation` 當作互斥鎖（CAS 0→1），與 `ask()` 產生競態條件並破壞佇列計數

- **嚴重度**：P0（並行控制缺陷）
- **分類**：1. 設計夠不夠乾淨（狀態管理清楚、避免脆弱副作用）
- **確切檔案路徑與行號範圍**：
  - [AskService.java](../src-server/lunchtime/ai/AskService.java#L18-L22)
  - [AskService.java](../src-server/lunchtime/ai/AskService.java#L161-L208)
  - [AskService.java](../src-server/lunchtime/ai/AskService.java#L274-L316)
- **問題說明**：
  1. `QUEUE`（`AtomicInteger`）在 `ask()` 中被用作「目前佇列中的提問數」：第 161 行先讀 `int ahead = QUEUE.get();`，第 168 行再呼叫 `QUEUE.incrementAndGet();`，沒有任何阻擋機制。
  2. 但在 `compactConversation()`（第 282 行）卻寫成：
     ```java
     if (!QUEUE.compareAndSet(0, 1)) {
         String msg = "目前還有提問在處理，請等它結束再 compact。";
         ...
     }
     ```
     這造成兩個問題：
     - **無法阻止 `ask()` 在 `compact` 期間插隊**：當 `compactConversation` 將 `QUEUE` 從 0 設為 1 後，玩家若立刻送出 `ask()`，`ask()` 只會看到 `ahead = 1` 並直接 `QUEUE.incrementAndGet()` 送進單執行緒 `WORKER`。雖然 `WORKER` 是單執行緒會排隊，但 `ask()` 在主執行緒建構 `SessionPrompt` 或讀取狀態時會與背景狀態交錯。
     - **跨玩家全域阻擋與語意混淆**：在多人伺服器上，玩家 A 正在提問（`QUEUE > 0`），玩家 B 執行 `/compact` 自己的獨立 session，卻因為全域 `QUEUE` 不為 0 而被拒絕；反之，若 `QUEUE` 因任何未捕獲的 Error（非 `Exception`，例如 `OutOfMemoryError` 或 `NoClassDefFoundError`）在第 200 行 `catch (Exception e)` 漏接（註：目前 `finally` 有 `decrementAndGet()`，但若 `worker().execute()` 本身拋出 `RejectedExecutionException`，第 168 行已 `incrementAndGet()` 卻還沒進 `worker` 的 `try/finally`，`QUEUE` 就會永久卡在 `>= 1`！），之後所有 `/compact` 都會永遠失敗。
- **建議的簡單務實改法**：
  1. 在 `ask()` 中，將 `QUEUE.incrementAndGet()` 移入 `worker().execute(...)` 提交成功之後，或在 `execute` 失敗時於 `catch` 中減回，更簡單的做法是在 `worker` 任務內部或用包裝方法確保 `increment` 與 `finally { decrement }` 成對。
  2. 不要拿全域 `QUEUE` 當作單一玩家的 compact 鎖。若要防止同一玩家同時進行提問與 compact，只需在 `PlayerSession`（或以 `Set<UUID> BUSY_PLAYERS = ConcurrentHashMap.newKeySet()`）標記該玩家是否正在執行任務即可，既不會讓玩家 A 擋住玩家 B，也不會混用計數器與鎖的職責。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - 撰寫並行狀態管理測試：
    - **情境 1**：玩家 A 正在進行任務時，玩家 B 請求 compact 或檢查 busy 狀態，兩者基於不同 `UUID` 不應互相阻擋（或驗證 per-player busy lock 的獨立性）。
    - **情境 2**：模擬 `QUEUE` 計數器在任務提交與完成／異常時的增減對稱性，確保不會發生計數洩漏。

---

### REV-03：〔P0〕全域靜態狀態在 Server 與 `LocalBrain` 間共用，且 `KbGateway.start()` 每次呼叫皆洩漏 `ExecutorService`

- **嚴重度**：P0（資源洩漏與架構狀態污染）
- **分類**：1. 設計夠不夠乾淨（避免隱性全域狀態與脆弱副作用） / 3. 模組化與邊界明確
- **確切檔案路徑與行號範圍**：
  - [KbGateway.java](../src-server/lunchtime/ai/KbGateway.java#L28-L64)
  - [LocalBrain.java](../src-client/lunchtime/ai/client/LocalBrain.java#L44-L80)
  - [LocalBrain.java](../src-client/lunchtime/ai/client/LocalBrain.java#L107-L138)
  - [ServerEvents.java](../src-server/lunchtime/ai/ServerEvents.java#L28-L50)
- **問題說明**：
  1. **`KbGateway` 執行緒池洩漏（Thread Pool Leak）**：
     在 `KbGateway.start()`（第 37–41 行）：
     ```java
     s.setExecutor(Executors.newFixedThreadPool(4, r -> {
         Thread t = new Thread(r, "lunchtime-ai-kb-http");
         t.setDaemon(true);
         return t;
     }));
     ```
     而在 `KbGateway.stop()`（第 56–64 行）只呼叫了 `server.stop(0);`，**完全沒有關閉（`shutdown()`）傳給 `HttpServer` 的 `ExecutorService`**！因為 JDK 的 `com.sun.net.httpserver.HttpServer.stop()` 不會關閉外部傳入的 `Executor`，每次呼叫 `KbGateway.start()`（包含伺服器啟動、`LocalBrain.start()`、以及每次伺服器端 `/reload` 觸發 `LocalBrain.onRecipesUpdated()` → `rebuildKb` → `KnowledgeBase.ensureExtracted` → `KbGateway.start()`）都會新建 4 條 core threads 並永久駐留在 JVM 中。
  2. **背景執行緒競態覆寫全域靜態狀態**：
     `AiConfig`、`SessionStore`、`ConversationStore`、`KnowledgeBase`、`KbGateway` 都是全域 `static`。在 `LocalBrain.rebuildKb`（第 109–135 行），背景執行緒 `lunchtime-ai-local-kb` 會執行 `KnowledgeBase.ensureExtracted(...)`，進而讀寫 `AiConfig.root()` 並啟動 `KbGateway`。如果玩家在連入遠端伺服器（觸發 `LocalBrain.start()`）後迅速斷線並進入單人世界（觸發 `ServerEvents.onStarting`）：
     - 雖然 `LocalBrain.stop()` 把 `kbGeneration++` 且 `running = false`，但若 `lunchtime-ai-local-kb` 已經進入第 116 行的 `KnowledgeBase.ensureExtracted(...)`（耗時 1～2 秒），它會與 `ServerEvents.onStarting` 啟動的 `lunchtime-ai-kb` 執行緒**同時並發執行 `KnowledgeBase.ensureExtracted()`**！
     - `KnowledgeBase.ensureExtracted` **沒有 `synchronized`**！兩條執行緒會同時競爭 `READY`、`INDEX`、`KbTools.writeSnapshot` 與 `KbGateway.start()`，導致單人世界的知識庫被混入或覆寫。
- **建議的簡單務實改法（不過度設計）**：
  不需要將整個專案重構成複雜的 Dependency Injection 容器，只需做兩項簡單修正：
  1. 在 `KbGateway` 中將 `ExecutorService httpPool` 存為靜態欄位（或重用單一 daemon pool），在 `stop()` 時明確呼叫 `httpPool.shutdownNow()`。
  2. 在 `KnowledgeBase.ensureExtracted(Function<KnowledgeIndex, String> augment)` 方法加上 `synchronized`（或使用私有鎖 `EXTRACT_LOCK`），並在寫入 `INDEX` 與啟動 `KbGateway` 前檢查呼叫端傳入的取消條件（或世代碼），避免兩條背景建立索引執行緒並發互踩。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - **測試 1（`KbGateway` 生命週期與執行緒不洩漏測試）**：
    - 連續呼叫 `KbGateway.start()` 5 次，最後呼叫 `KbGateway.stop()`。
    - 檢查每次 `start()` 後 `KbGateway.isRunning()` 為 `true`、`/health` 回傳 200 OK；且檢查 `Thread.getAllStackTraces().keySet()` 中名稱為 `"lunchtime-ai-kb-http"` 的存活執行緒數量在多次重啟後不會累積超過 4 條，在 `stop()` 後應歸零。
  - **測試 2（`KbGateway` 認證與路由測試）**：
    - 測試未帶 Token 或錯誤 Token 存取 `/tool/search_items` 回傳 HTTP 401；使用非 POST/GET（如 PUT）回傳 HTTP 405；缺少工具名稱 `/tool/` 回傳 HTTP 400。

---

### REV-04：〔P1〕`scripts/lunchtime-kb-mcp` 與 `src-server/lunchtime/ai/kb/lunchtime-kb-mcp` 完全重複

- **嚴重度**：P1（維護成本與雙份來源風險）
- **分類**：2. 多餘的代碼（重複腳本或重複檔案）
- **確切檔案路徑與行號範圍**：
  - [scripts/lunchtime-kb-mcp](../scripts/lunchtime-kb-mcp#L1-L385)
  - [src-server/lunchtime/ai/kb/lunchtime-kb-mcp](../src-server/lunchtime/ai/kb/lunchtime-kb-mcp#L1-L385)
  - [McpSupport.java](../src-server/lunchtime/ai/McpSupport.java#L21-L84)
  - [compile.sh](../compile.sh#L124-L128)
- **問題說明**：
  經 `diff -u` 比對，`scripts/lunchtime-kb-mcp` 與 `src-server/lunchtime/ai/kb/lunchtime-kb-mcp` 的 385 行內容一字不差。
  - `compile.sh`（第 125–128 行）在打包 jar 時是從 `src-server/lunchtime/ai/kb/lunchtime-kb-mcp` 複製到 `$OUT/lunchtime/ai/kb/`，作為 `McpSupport.extractScript` 讀取的 classpath 資源 `/lunchtime/ai/kb/lunchtime-kb-mcp`。
  - 而 `McpSupport.extractScript`（第 49–52 行）與 `scripts/run-tests.sh`（第 6 行）則透過 `LUNCHTIME_SCRIPTS` 環境變數指向 `scripts/lunchtime-kb-mcp`。
  - 保留兩份實體檔案極易在未來新增 MCP 工具或修改協定時「只改了其中一份」，導致開發環境（走 `LUNCHTIME_SCRIPTS`）與正式打包 jar（走 `src-server/...`）行為不一致。
  - 另外，該腳本第 278 行 `first = sys.stdin.buffer.peek(1) if hasattr(sys.stdin.buffer, "peek") else b""` 的變數 `first` 宣告後完全未使用。
- **建議的簡單務實改法**：
  1. 以 `src-server/lunchtime/ai/kb/lunchtime-kb-mcp`（或 `scripts/lunchtime-kb-mcp` 二擇一）作為唯一真實來源（Single Source of Truth）。例如只保留 `scripts/lunchtime-kb-mcp`，並在 `compile.sh` 中改從 `$ROOT/scripts/lunchtime-kb-mcp` 複製進 `$OUT/lunchtime/ai/kb/lunchtime-kb-mcp`（刪除 `src-server/lunchtime/ai/kb/lunchtime-kb-mcp` 副本，或改為相對路徑 symlink）。
  2. 順手移除腳本第 278 行未使用的 `first` 變數。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - 在測試或檢核腳本中加入一致性檢查（若過渡期兩路徑並存，驗證兩檔案雜湊一致，或驗證 `McpSupport.extractScript(tempWorkDir)` 能成功抽出可執行的 `lunchtime-kb-mcp` 且包含 `locate_structure` 等 8 個工具定義）。

---

### REV-05：〔P1〕`Pictures` 與 `ClientImages` 殘留未使用的舊版 JPEG 壓縮程式碼，與 `src-shared` 的 `ImageFit` 重複

- **嚴重度**：P1（死碼與重複圖片處理邏輯）
- **分類**：2. 多餘的代碼 / 5. 可重用性與合理抽離（圖片處理）
- **確切檔案路徑與行號範圍**：
  - [Pictures.java](../src-server/lunchtime/ai/Pictures.java#L60-L107)
  - [ClientImages.java](../src-client/lunchtime/ai/client/ClientImages.java#L69-L91)
  - [ImageFit.java](../src-shared/lunchtime/ai/net/ImageFit.java#L131-L175)
- **問題說明**：
  在 2.6.3 引入 `src-shared/lunchtime/ai/net/ImageFit.java` 統一處理圖片大小檢查與超限 JPEG 縮放後：
  1. `Pictures.compressAndSave`（第 49–58 行）已完全委派給 `ImageFit.fit(raw, limit())`。但 `Pictures.java` 第 60–107 行的 `shrinkJpeg(...)`、`shrinkLoop(...)`、`scale(...)`、`jpeg(...)`（共 48 行，佔該檔近一半）在整個專案中**已經沒有任何呼叫者**！
  2. `ClientImages.java` 第 48–55 行的 `compress(...)` 也已完全委派給 `ImageFit.fitImage(src, limit())`。但 `ClientImages.java` 第 69–91 行的 `static byte[] jpeg(BufferedImage img, float q)`（共 23 行）在整個專案中**同樣沒有任何呼叫者**！
  3. 這兩段死碼與 `ImageFit.java` 第 131–175 行的 `shrink(...)`、`rgb(...)`、`jpeg(...)` 完全重複。
- **建議的簡單務實改法**：
  - 直接刪除 `Pictures.java` 第 60–107 行（以及頂部不再使用的 `java.awt.*`、`javax.imageio.*` imports）。
  - 直接刪除 `ClientImages.java` 第 69–91 行（以及頂部不再使用的 `Color`、`Graphics2D`、`RenderingHints`、`IIOImage`、`ImageWriteParam`、`ImageWriter`、`ImageOutputStream` imports）。
  - 所有圖片縮放與 JPEG 編碼邏輯統一由 `src-shared` 的 `ImageFit` 單一模組負責。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - 擴充 `tests/lunchtime/ai/ImageFitTest.java`（不需依賴外部參數檔案即可自動執行）：
    - 測試 `ImageFit.sniff` 與 `ImageFit.ext` 對 PNG、JPEG、GIF、WebP 與無效 bytes 的識別。
    - 測試動態產生的超限雜訊大圖（例如設定 `limit = 20_000` bytes，傳入一張 400×400 隨機像素的 PNG）經過 `ImageFit.fit(raw, 20_000)` 與 `ImageFit.fitImage(img, 20_000)` 後，確認 `r.compressed == true`、`r.data.length <= 20_000`、`r.mime.equals("image/jpeg")` 且 `r.note()` 包含 `"超過上限，已壓縮為"`。

---

### REV-06：〔P1〕跨版本遺留的死碼、廢棄類別與無效邏輯分支

- **嚴重度**：P1（程式碼整潔度與認知負擔）
- **分類**：2. 多餘的代碼（死碼、未使用的欄位/方法/類別、冗餘雜訊）
- **確切檔案路徑與行號範圍**：
  1. [PromptJson.java](../src-server/lunchtime/ai/PromptJson.java#L1-L74) 及 [CliBackend.java](../src-server/lunchtime/ai/CliBackend.java#L432-L448)
  2. [AiConfig.java](../src-server/lunchtime/ai/AiConfig.java#L87-L95)
  3. [AskService.java](../src-server/lunchtime/ai/AskService.java#L485-L486)
  4. [KnowledgeIndex.java](../src-server/lunchtime/ai/KnowledgeIndex.java#L112-L113)、[第 136 行](../src-server/lunchtime/ai/KnowledgeIndex.java#L136)、[第 227 行](../src-server/lunchtime/ai/KnowledgeIndex.java#L227)、[第 526-583 行](../src-server/lunchtime/ai/KnowledgeIndex.java#L526-L583)
  5. [KnowledgeBase.java](../src-server/lunchtime/ai/KnowledgeBase.java#L18-L20)、[第 75-93 行](../src-server/lunchtime/ai/KnowledgeBase.java#L75-L93)、[第 111-113 行](../src-server/lunchtime/ai/KnowledgeBase.java#L111-L113)
  6. [SessionPrompt.java](../src-server/lunchtime/ai/SessionPrompt.java#L291-L297)
  7. [CliResolver.java](../src-server/lunchtime/ai/CliResolver.java#L17-L23)、[第 50-53 行](../src-server/lunchtime/ai/CliResolver.java#L50-L53)
  8. [CliResident.java](../src-server/lunchtime/ai/CliResident.java#L73)
  9. [AiNetwork.java](../src-server/lunchtime/ai/net/AiNetwork.java#L61-L65)
  10. [AdvisorScreen.java](../src-client/lunchtime/ai/client/AdvisorScreen.java#L36)、[第 428-430 行](../src-client/lunchtime/ai/client/AdvisorScreen.java#L428-L430)、[第 783 行](../src-client/lunchtime/ai/client/AdvisorScreen.java#L783)、[第 1058-1061 行](../src-client/lunchtime/ai/client/AdvisorScreen.java#L1058-L1061)、[第 1095 行](../src-client/lunchtime/ai/client/AdvisorScreen.java#L1095)、[第 1388-1400 行](../src-client/lunchtime/ai/client/AdvisorScreen.java#L1388-L1400)
  11. [ClientState.java](../src-client/lunchtime/ai/client/ClientState.java#L16)、[第 170-171 行](../src-client/lunchtime/ai/client/ClientState.java#L170-L171)
  12. [EmiAdapter.java](../src-client/lunchtime/ai/client/recipe/EmiAdapter.java#L455-L495)、[第 524-526 行](../src-client/lunchtime/ai/client/recipe/EmiAdapter.java#L524-L526)、[第 559-598 行](../src-client/lunchtime/ai/client/recipe/EmiAdapter.java#L559-L598)
  13. [SettingsView.java](../src-client/lunchtime/ai/client/SettingsView.java#L765-L768)、[第 1148-1150 行](../src-client/lunchtime/ai/client/SettingsView.java#L1148-L1150)
  14. [KnowledgeEval.java](../tests/lunchtime/ai/KnowledgeEval.java#L67-L78)
- **問題說明（逐項實證）**：
  1. **`PromptJson.java` 與 `CliBackend.buildGrokJson`**：自從改用 `--prompt-file` 與 ACP `CliResident` 後，產品程式碼中完全沒有任何地方呼叫 `PromptJson.build` 或 `CliBackend.buildGrokJson`（僅 `GrokArgvTest` 與 `CliParseTest` 測試它們）。連帶 `AiConfig.maxPromptJsonChars`（`AiConfig.java` 第 94 行）也已完全無作用。
  2. **`AskService.java` 第 485 行**：`boolean prefetch = "mock".equalsIgnoreCase(kind) ? false : false;`——三元運算子兩邊都是 `false`，且變數 `prefetch` 宣告後完全未使用；`toolFacts` 永遠是空字串 `""`。
  3. **`KnowledgeIndex.java`**：
     - 第 136 行：`out.removeIf(o -> o.modId.equals(info.modId) && !o.id.equals(info.id) && false);`——尾端 `&& false` 使這行永遠不移除任何元素，緊接著第 138 行又手動建了一個 `cross` 清單過濾 `!o.modId.equals(info.modId)`。
     - 第 112 行與第 227 行：`private int[] chunkDf;`、`private boolean statsReady = false;` 在 `finish()` 中配置了 `chunkDf = new int[chunks.size()];` 與 `statsReady = true;`，但整個類別從未讀取 `chunkDf` 或 `statsReady`（實際使用的是 `termDf` Map）。
     - 第 526–583 行：`retrieveLegacy` 與 `scoreTextLegacy` 僅供舊版 `KnowledgeEval` 對照，不應混在核心產品類別中。
  4. **`KnowledgeBase.java`**：
     - 第 18–20 行：空的 `public static final class ItemInfo {}`，全專案零引用。
     - 第 75–93 行：`retrieve`、`retrieveMeasured`、`retrieveDelta`、` tokenize` 全專案零呼叫。
     - `SessionPrompt.stillRelevantKb`（`SessionPrompt.java` 第 291–297 行）全專案零呼叫。
  5. **`CliResolver.java`**：
     - 第 17–23 行：`DEFAULT_ASK` 與 `DEFAULT_COMPACT` 常數全專案零引用。
     - 第 50–53 行：`resolve(AiConfig)` 方法全專案零呼叫，且其三元運算式 `r == null || !r.usable() || r.viaWsl ? (r == null ? null : r.path) : r.path` 兩個分支都回傳 `r.path`！
  6. **`CliResident.java`**：第 73 行 `private static final ConcurrentHashMap<String, Boolean> SUPPORT = new ConcurrentHashMap<>();` 宣告後從未使用（實際使用的是 `PROBES`）。
  7. **`AiNetwork.java`**：第 61–65 行 `private static int estimate(ImageInbox.Assembly a)` 加上第 3–9、13、15–17 行共 10 個未使用的 imports（先前的邏輯已移至 `AiDispatch`）。
  8. **`AdvisorScreen.java`**：
     - 第 36 行 `forceSettings` 欄位寫入後從未讀取。
     - 第 428–430 行 `estimateContentWidth` 直接 `return fallback;`，且從未被呼叫。
     - 第 783 行 `CHIP_THUMB = 52` 從未使用。
     - 第 1058–1061 行 `hoveredChatItem` 從未被呼叫。
     - 第 1095 行 `tab != 3`（只有 tab 0, 1, 2，不存在 tab 3）。
     - 第 1255–1276 行的 `if (id == HIT_TAB_CHAT) ...` 與第 1136–1144 行在同一個 `mouseClicked` 方法開頭已攔截並 return 的邏輯完全重複（第 1255–1276 行永遠不會被執行到）。
     - 第 1388–1400 行 `isClearCommand` 與 `isUndoCommand` 自從引入 `SlashCommands` 後從未被呼叫。
  9. **`ClientState.java`**：第 16 行 `Msg.localSample` 與第 170–171 行 `ensureSampleIfEmpty()` 空方法全專案零呼叫。
  10. **`EmiAdapter.java`**：第 455–495 行 `fromSlotWidget`、`containsIng`、`containsStack` 與第 559–598 行 `textOf`、`boolField`、`intField`、`findField`（共約 85 行反射與 Widget 解析碼）自從 `convert()` 改用 `recipe.getInputs()` 後**完全沒有被呼叫**；第 524–526 行 `if (slot.tag.isEmpty() && ing instanceof ListEmiIngredient) { // keep tag empty }` 是空區塊。
  11. **`SettingsView.java`**：第 765–768 行 `for (Hit h : new ArrayList<>(hits))` 是一個內部只有 `continue` 的空迴圈；第 1148–1150 行 `wrap()` 從未呼叫；`AiConfig.maxImageDimension` 已在 2.6.3 停用，卻仍在 UI 表單顯示一個「圖片最長邊（2.6.3 起停用）」的可編輯輸入框（第 547 行）。
  12. **`KnowledgeEval.java`**：第 67–78 行 `if (c.expectMiss) { ... }` 完全相同的 6 行程式碼被連續貼了兩次。
- **建議的簡單務實改法**：
  - 逐一刪除上述死碼、空迴圈、未使用欄位與多餘 imports。
  - 若 `SettingsView` 不再需要調整已停用的 `maxImageDimension`，可從 UI 表單隱藏該欄位（`AiConfig` 保留欄位以維持舊 `config.json` 反序列化相容即可）。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - 在移除死碼前後，以測試確認 `KnowledgeIndex` 的 `collisionsFor`（跨模組同名衝突過濾）行為不變：
    - 建立兩個同模組同名的 `ItemInfo`（例如 `mod_a:rice_1` 與 `mod_a:rice_2`，`zh = "稻米"`）與一個跨模組同名的 `ItemInfo`（`mod_b:rice`，`zh = "稻米"`）。
    - 呼叫 `idx.collisionsFor(info)`，確認只回傳跨模組的 `mod_b:rice`，不會回傳同模組的項目。

---

### REV-07：〔P1〕`AdvisorScreen`（2,002 行，105 條邊）職責過載，應自然切分為獨立視圖與控制器

- **嚴重度**：P1（God Class 與可維護性）
- **分類**：1. 設計夠不夠乾淨 / 3. 模組化與邊界明確（大型類別如何自然切分）
- **確切檔案路徑與行號範圍**：
  - [AdvisorScreen.java](../src-client/lunchtime/ai/client/AdvisorScreen.java#L1-L2002)
- **問題說明**：
  知識圖譜指出 `AdvisorScreen` 是全專案第一大 God Node（105 條邊，Betweenness Centrality 0.102，社群內聚度僅 0.055）。閱讀原始碼可見它將以下完全可獨立的職責全部塞在同一個 2,002 行的類別中：
  1. **「狀態」分頁（Status Tab）的 JSON 解析與渲染**（第 688–780 行：`renderStatus`、`line`、`bar`、`compactTime`、`i`、`s`）：約 100 行，完全只讀取 `ClientState.statusJson` 與 `AiMode` 並繪製文字與進度條，與聊天分頁毫無耦合。
  2. **剪貼簿非同步讀取與貼上控制器**（第 1445–1459 行、第 1549–1690 行、第 1830–1849 行：`CLIP` 執行緒池、`PASTING`、`PASTE_GEN`、`pasteImageAsync`、`pasteClipboardText`、`setClipboard`、`clipboardText`、`attachShot`）：約 180 行，負責協調背景執行緒讀取圖片／文字、縮圖預先烘焙與世代號防呆。
  3. **待送出圖片晶片列（Attachment Chips）與縮圖材質快取**（第 77 行 `thumbs`、第 781–854 行：`CHIP_*`、`prepareThumb`、`pruneThumbs`、`renderChips`）：約 80 行，負責管理 `Map<String, UiDraw.Tex> thumbs` 的上傳與釋放。
  4. **聊天泡泡排版、文字選取與思考區塊摺疊（Chat View）**（第 89–102 行 `Bubble`、第 369–420 行、第 539–638 行、第 1032–1085 行、第 1180–1205 行）。
- **建議的簡單務實改法（不過度設計）**：
  **不要**引入複雜的 MVC 框架或事件匯流排，只需仿照現有的 `SettingsView` 與 `RecipePanel` 模式，將 `AdvisorScreen` 自然切出 2～3 個套件私有（package-private）的輔助類別：
  1. **`StatusView.java`**：搬移 `renderStatus`、`line`、`bar`、`compactTime`，提供 `int render(GuiGraphics g, int bodyX, int bodyY, int bodyW, int bodyH, int scroll)` 回傳 `maxScroll`。
  2. **`ClipboardController.java`**（或併入 `ClipboardImages` / `ClientImages`）：封裝 `CLIP` 執行緒、`PASTING` / `PASTE_GEN`、非同步貼圖／貼文字與 F2 截圖讀取，透過簡單的 callback 通知畫面 `addAttachments` 或 `toast`。
  3. 如此即可將 `AdvisorScreen` 瘦身至 ~1,300 行以內，專注於頂層分頁切換、輸入框（Composer）與聊天泡泡列表。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - 針對文字截斷與思考區塊預覽邏輯（`lastThinkLine`、`thinkBody`）建立單元測試：
    - 驗證多行思考文字在收合時只取最後一行非空白文字；當 `thinking` 為空且 `streaming == true` 時回退顯示 `stage`。

---

### REV-08：〔P1〕`SettingsView`（1,152 行）存在平行 `switch` 與重複狀態映射，且 `AiConfig` 與 `SettingsView` 預設值不一致

- **嚴重度**：P1（重複代碼與設定預設值不一致）
- **分類**：1. 設計夠不夠乾淨 / 4. 不過度設計 & 優先用簡單的做法
- **確切檔案路徑與行號範圍**：
  - [SettingsView.java](../src-client/lunchtime/ai/client/SettingsView.java#L35-L53)
  - [SettingsView.java](../src-client/lunchtime/ai/client/SettingsView.java#L320-L414)
  - [SettingsView.java](../src-client/lunchtime/ai/client/SettingsView.java#L1026-L1077)
  - [AiConfig.java](../src-server/lunchtime/ai/AiConfig.java#L22-L95)
  - [ConfigService.java](../src-server/lunchtime/ai/ConfigService.java#L38-L122)
- **問題說明**：
  1. **預設值不一致 Bug**：
     - 在 `AiConfig.java` 中：`cooldownSeconds = 10`（第 67 行）、`timeoutSeconds = 120`（第 64 行）、`maxImageDimension = 1280`（第 88 行）。
     - 但在 `SettingsView.java` 中（第 42、47、52 行與第 401、406、411 行的 `toSaveJson()` fallback）：卻硬編碼了 `cooldownSeconds = "8"`、`timeoutSeconds = "180"`、`maxImageDimension = "1600"`！當某個欄位被清空或解析失敗時，`SettingsView` 送出的預設值與伺服器 `AiConfig` 的預設值不同。
  2. **17 個欄位的五處平行映射**：
     在 `SettingsView` 中，每一個文字／數值設定欄位都必須在 5 個地方重複寫一次：
     - 獨立的 `String` 成員變數（第 35–52 行）
     - `load(String json)` 逐一讀取 JSON（第 329–347 行）
     - `toSaveJson()` 逐一轉回 JSON（第 394–412 行）
     - `field(String id)` 的 17 分支 `switch`（第 1026–1047 行）
     - `setField(String id, String v)` 的 17 分支 `switch`（第 1049–1070 行）
     - 以及 `isNumeric(String id)` 的 11 個 `||` 條件（第 1072–1077 行）。
     同様地，在 `ConfigService.snapshotJson` 與 `ConfigService.apply` 也手動逐欄位複製 `AiConfig` 與 `JsonObject`（而非善用 Gson + `sanitize()` 或欄位表）。
- **建議的簡單務實改法（不過度設計）**：
  1. 在 `SettingsView` 中，將所有文字／數值輸入欄位從 17 個獨立的 `String` 變數改存進一個 `Map<String, String> values = new LinkedHashMap<>()`（搭配一個簡單的 `Set<String> NUMERIC_FIELDS` 與預設值 Map）。如此一來，`field(id)` 與 `setField(id, v)` 直接變成 `values.getOrDefault(id, "")` 與 `values.put(id, v)`，直接消滅近 80 行的平行 `switch`！
  2. 統一 `SettingsView` 與 `AiConfig` 的預設值（`cooldownSeconds = 10`、`timeoutSeconds = 120`）。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - 撰寫 `AiConfig` 與 `ConfigService` 設定序列化／邊界清洗測試：
    - 測試 `AiConfig.sanitize()` 對極端值（例如 `timeoutSeconds = 5` → `15`、`timeoutSeconds = 999` → `300`、`compactThresholdPercent = 150` → `99`、`backend = "invalid"` → `"auto"`、`useWsl = "always"` → `"on"`、舊版 `maxImageBytes = 1500000` → 自動升級為 `ImageFit.MAX_BYTES`）的正規化行為。

---

### REV-09：〔P1〕`CliBackend`、`CliResident`、`ModelCatalog`、`McpSupport` 與 `WslSupport` 重複實作外部程序啟動與 WSL 包裝

- **嚴重度**：P1（重複邏輯與職責分散）
- **分類**：3. 模組化與邊界明確 / 5. 可重用性與合理抽離（CLI 參數組裝與程序執行）
- **確切檔案路徑與行號範圍**：
  - [CliBackend.java](../src-server/lunchtime/ai/CliBackend.java#L418-L427)
  - [CliBackend.java](../src-server/lunchtime/ai/CliBackend.java#L584-L665)
  - [CliResident.java](../src-server/lunchtime/ai/CliResident.java#L106-L154)
  - [CliResident.java](../src-server/lunchtime/ai/CliResident.java#L324-L333)
  - [ModelCatalog.java](../src-server/lunchtime/ai/ModelCatalog.java#L350-L388)
  - [WslSupport.java](../src-server/lunchtime/ai/WslSupport.java#L85-L179)
  - [CliResolver.java](../src-server/lunchtime/ai/CliResolver.java#L236-L270)
- **問題說明**：
  1. **四處重複的「啟動短命 CLI 指令並限時讀取輸出」**：
     - `CliBackend.exec`（第 584–665 行）
     - `CliBackend.grokSupportsImage`（第 418–427 行）：**Bug 隱患**——此處直接 `new ProcessBuilder(cli.invoke, "--help")` 卻**忘記處理 `cli.viaWsl`**，且在 `waitFor(5, SECONDS)` 之前就同步呼叫 `p.getInputStream().readAllBytes()`（若子程序卡住不關閉 stdout，`waitFor` 永遠不會被執行，直接永久卡死 worker 執行緒！）。
     - `CliResident.runHelp`（第 130–154 行）：有正確開 daemon thread slurp 再 `waitFor`，但**沒有呼叫 `WslSupport.enrichPath`**。
     - `ModelCatalog.run`（第 350–388 行）：自己又寫了一遍 `viaWsl` 轉換、`wrapForWsl`、`enrichPath`、兩條 `pump` 執行緒與 `waitFor` + `destroyForcibly`。
     - `WslSupport.whichLoginShell` / `whichInWsl`（第 128–178 行）：同樣在 `waitFor` 之前呼叫了阻塞式的 `p.getInputStream().readAllBytes()`！如果 `wsl.exe` 首次啟動卡住且未關閉 stdout，`waitFor(12, SECONDS)` 根本不會生效。
  2. **兩套重複的 `PATH` 搜尋邏輯**：
     - `WslSupport.whichOnPath(String name)`（`WslSupport.java` 第 85–112 行）
     - `CliResolver.findOnPath(String name)`（`CliResolver.java` 第 236–270 行）
     兩者都在切分 `System.getenv("PATH")`、附加 `.exe`/`.cmd`/`.bat` 並檢查 `Files.isRegularFile` 與 `Files.isExecutable`。
  3. **`CliBackend` 同時塞入「參數組裝」、「程序執行」與「串流/JSON 解析」**：
     `CliBackend.java`（1,021 行）中，`parseFor` / `parseFromStream` / `parseGrok` / `parseCodexJsonl` / `parseClaude`（第 667–864 行）其實與 `StreamEvents.java`（423 行）高度重疊（事實上 `parseFor` 第一步就是呼叫 `parseFromStream` 走 `StreamEvents.applyLine`！只有在非串流單一 JSON 時才退回 `parseGrok`/`parseClaude`，而 `StreamEvents.applyGrok` 第 297–314 行與 `applyClaude` 第 188–205 行**已經支援單一非串流 JSON `result` 物件**）。
- **建議的簡單務實改法**：
  1. **抽出共用的短命程序執行輔助方法**（放在 `WslSupport` 或新類別 `CliExec`）：統一處理 `viaWsl` 路徑包裝、`WslSupport.enrichPath`、背景執行緒讀取 stdout/stderr（絕不在 `waitFor` 前同步 `readAllBytes()`！）、逾時 `destroyForcibly()`。讓 `CliBackend.grokSupportsImage`、`CliResident.runHelp`、`ModelCatalog.run`、`WslSupport.whichInWsl` / `whichLoginShell` 共用此方法，一舉修掉 `readAllBytes()` 在 `waitFor` 前可能卡死的漏洞與 `grokSupportsImage` 漏掉 `viaWsl` 的 Bug。
  2. **合併 `WslSupport.whichOnPath` 與 `CliResolver.findOnPath`**：保留一份即可。
  3. **簡化 `CliBackend` 的輸出解析**：將 `parseGrok` / `parseCodexJsonl` / `parseClaude` 的重複邏輯收斂至 `StreamEvents`，讓 `StreamEvents` 成為唯一的 CLI 輸出解析器。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - 撰寫 `StreamEvents` 與 `CliBackend.parse` 的完整行為保護測試：
    - 測試 Grok 單一 JSON（含 `type: "error"`）、Grok NDJSON 串流、Codex JSONL（含 `turn.failed` 與 `error`）、Claude `stream-json` 與單一 `result` JSON（含 `is_error: true`）在 `CliBackend.parseFor` 下的解析結果（`ok()`、`exitCode`、`text`、`sessionId`、`usageTotal`、`usageSession`）完全一致。
  - 測試逾時保護：驗證當外部子程序掛起（例如 `sleep 30` 且不關閉 stdout）時，限時執行器能在指定毫秒數（如 500ms）內準時逾時返回並終止子程序，不會被 `readAllBytes()` 卡死。

---

### REV-10：〔P1〕`KnowledgeIndex`（1,007 行）職責混雜，且 `src-client` 直接跨層依賴 `src-server`

- **嚴重度**：P1（模組邊界與大型類別切分）
- **分類**：3. 模組化與邊界明確（`src-shared` / `src-server` / `src-client` 三層邊界、大型類別切分）
- **確切檔案路徑與行號範圍**：
  - [KnowledgeIndex.java](../src-server/lunchtime/ai/KnowledgeIndex.java#L1-L1007)
  - [ClientRecipes.java](../src-client/lunchtime/ai/client/ClientRecipes.java#L7)
  - [GRAPH_REPORT.md](../graphify-out/GRAPH_REPORT.md#L104-L110)
- **問題說明**：
  1. **三層目錄命名與實際依賴不符**：
     知識圖譜的 `Surprising Connections`（第 104–110 行）明確抓出：
     - `src-client/.../ClientRecipes.java` → `src-server/.../KnowledgeIndex.java`（直接建立並填入 `KnowledgeIndex.RecipeInfo`）
     - `src-client/.../LocalBrain.java` → `src-server/.../AiPeer.java`（以及 `AiConfig`、`AiDispatch`、`AskService`、`KnowledgeBase` 等 10 個 `src-server` 類別）
     - `src-client/.../LocalStructures.java` → `src-server/.../ShadowWorld.java` 與 `StructureService.java`
     因為專案最終打包成單一 Jar（`lunchtime-ai-2.6.3.jar`），真正的硬性邊界其實是：**「Dedicated Server 啟動時絕不能載入 `lunchtime.ai.client.*` 或任何客戶端專屬的 Minecraft / GLFW / AWT Clipboard 類別」**（目前由 `LunchtimeAi.java` 第 23 行 `if (FMLEnvironment.dist == Dist.CLIENT)` 保護，且 `src-server` 與 `src-shared` 確實沒有任何指向 `lunchtime.ai.client` 的逆向 import，這點做得很好）。
     然而將雙端共用的資料結構（如 `RecipeInfo`）放在 `KnowledgeIndex` 內部，導致 `ClientRecipes` 為了轉換同步配方而直接耦合整顆 `KnowledgeIndex` God Class。
  2. **`KnowledgeIndex`（1,007 行，86 條邊）內部混雜三大職責**：
     - **資料模型**：`ItemInfo`、`RecipeInfo`、`Chunk`、`Hit`、`RetrieveResult`、`MergeStats`。
     - **Jar 與資料包抽取器（Loader / Extractor）**：`indexJar`、`indexFaqDir`、`indexLang`、`indexRecipe`、`parseResult`、`collectIngredients`、`indexAdvancement`、`indexBookPage`（第 327–363 行、第 757–945 行）。
     - **BM25 與詞彙檢索器（Retriever）**：`retrieve`、`scoreItem`、`scoreChunk`、`tokenize`、`expandTerms`、`STOP` 停用詞表、`addStaticSynonyms`（第 389–755 行、第 946–974 行）。
- **建議的簡單務實改法（不過度設計）**：
  1. **不需搬動整個 `src-server` 目錄結構**（避免大規模 git history 斷裂與腳本失效），但應在架構文件與套件註解中明確定義：
     - `src-shared`：網路封包協定（`AiC2S`/`AiS2C`/`AiChannels`）與純工具（`ImageFit`、`ZhConv`）。
     - `src-server`：雙端共用的 AI 腦袋核心（`lunchtime.ai.*`）與伺服器端掛鉤（`ServerEvents`、`ServerPeer`），**嚴禁逆向引用 `lunchtime.ai.client.*` 或 `net.minecraft.client.*`**。
     - `src-client`：物理客戶端專屬 UI、配方檢視器 Adapter 與本地模式橋接（`lunchtime.ai.client.*`）。
  2. **自然切分 `KnowledgeIndex`**：
     - 將 Jar 檔案與 JSON 抽取邏輯（`indexJar`、`indexLang`、`indexRecipe`、`indexAdvancement`、`indexBookPage`、`parseResult`、`collectIngredients`）拆出至套件私有類別 `KbExtractor.java`（約 260 行），與現有的 `KbFacts.java` 並列。
     - 移除第 526–583 行的舊版 `retrieveLegacy` / `scoreTextLegacy`。
     - 如此 `KnowledgeIndex` 可從 1,007 行降至 ~650 行，專注於索引儲存、同名衝突表與 BM25 檢索。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - 針對 `KnowledgeIndex` 的核心純 Java 方法撰寫單元測試（無須讀取真實 70 個模組 Jar，可在記憶體或暫存目錄建立微型測試資料）：
    - 測試 `KnowledgeIndex.recipeIdOf("data/farmersdelight/recipe/cooking/tomato_sauce.json")` 回傳 `"farmersdelight:cooking/tomato_sauce"`。
    - 測試 `KnowledgeIndex.tokenize("Farmer's Delight 烹飪鍋怎麼用")` 的中英文斷詞與 CJK 2-gram / 3-gram 輸出。
    - 測試 `KnowledgeIndex.mergeSyncedRecipes`：驗證「兩邊都有時保留 jar 版（含 `#tag`）」、「伺服器沒有時移除（`dropped`）」、「伺服器獨有（如 `minecraft:` 原版配方）時新增並排在前面（`added`）」。

---

### REV-11：〔P2〕JSON 安全取值、字串截斷與 CJK 判定在 10+ 個類別中重複實作

- **嚴重度**：P2（重複小工具代碼）
- **分類**：5. 可重用性與合理抽離
- **確切檔案路徑與行號範圍**：
  - **JSON 安全取值（重複 7 處）**：
    - [CliBackend.java](../src-server/lunchtime/ai/CliBackend.java#L916-L923) (`prim`)
    - [StreamEvents.java](../src-server/lunchtime/ai/StreamEvents.java#L409-L416) (`prim`)
    - [ModelCatalog.java](../src-server/lunchtime/ai/ModelCatalog.java#L390-L397) (`has`, `prim`)
    - [ConfigService.java](../src-server/lunchtime/ai/ConfigService.java#L170-L180) (`has`, `str`, `num`)
    - [KbTools.java](../src-server/lunchtime/ai/KbTools.java#L549-L571) (`str`, `num`, `ids`)
    - [KnowledgeIndex.java](../src-server/lunchtime/ai/KnowledgeIndex.java#L993-L996) (`text`)
    - [KbFacts.java](../src-server/lunchtime/ai/KbFacts.java#L579-L582) (`textOf`)
    - [StructureTools.java](../src-server/lunchtime/ai/locate/StructureTools.java#L215-L217) (`has`, `str`, `bool`)
    - [AdvisorScreen.java](../src-client/lunchtime/ai/client/AdvisorScreen.java#L1991-L1996) (`i`, `s`)
    - [SettingsView.java](../src-client/lunchtime/ai/client/SettingsView.java#L1098-L1117) (`str`, `num`, `bool`)
  - **單行字串截斷＋省略號 `…`（重複 6 處）**：
    - [AskService.java](../src-server/lunchtime/ai/AskService.java#L605-L609) (`shorten`)
    - [KnowledgeBase.java](../src-server/lunchtime/ai/KnowledgeBase.java#L162-L166) (`shorten`)
    - [CliBackend.java](../src-server/lunchtime/ai/CliBackend.java#L925-L929) (`first`)
    - [ModelCatalog.java](../src-server/lunchtime/ai/ModelCatalog.java#L399-L402) (`first`——**注意：此處未檢查 `s == null`，若傳入 `null` 會拋出 `NullPointerException`**）
    - [StreamEvents.java](../src-server/lunchtime/ai/StreamEvents.java#L418-L422) (`shorten`)
    - [KbTools.java](../src-server/lunchtime/ai/KbTools.java#L573-L577) (`trim`)
    - [KnowledgeIndex.java](../src-server/lunchtime/ai/KnowledgeIndex.java#L1002-L1006) (`trim`)
  - **CJK 字元判定（重複 3 處且範圍不一致）**：
    - [Tokens.java](../src-server/lunchtime/ai/Tokens.java#L31-L37) (`Tokens.isCjk(int cp)`：使用 `Character.UnicodeBlock`，含 `CJK_SYMBOLS_AND_PUNCTUATION`)
    - [ItemNames.java](../src-client/lunchtime/ai/client/ItemNames.java#L195-L198) (`ItemNames.isCjk(int cp)`：使用 code point 區間 `0x3400..0x9FFF` 等，不含標點)
    - [MarkdownView.java](../src-client/lunchtime/ai/client/MarkdownView.java#L234-L238) (`isWordChar`：使用 `Character.UnicodeScript.HAN`)
- **問題說明**：
  超過 10 個類別各自複製貼上 Gson `JsonObject` 的 `str`/`num`/`bool` 取值輔助方法與 `shorten` 字串截斷方法，甚至在 `ModelCatalog.first(String s, int n)` 漏掉了 `null` 檢查。
  同時，`KnowledgeIndex.tokenize`（第 729 行）呼叫了 `Tokens.isCjk(cp)`，而 `Tokens.isCjk` 把 `CJK_SYMBOLS_AND_PUNCTUATION`（如全形句號 `。`、頓號 `、`、括號 `（）`）也當成 CJK 字元！這導致 `KnowledgeIndex.tokenize("稻米、番茄。")` **不會在頓號或句號處斷開 CJK 字串**，而是把 `"稻米、番茄。"` 當成單一連續 CJK 詞並產生跨標點的 2-gram（如 `"米、"`、`"`、番"`）！反觀 `ItemNames.isCjk` 則正確排除了標點符號。
- **建議的簡單務實改法**：
  1. **修正 `Tokens.isCjk` 與 `KnowledgeIndex.tokenize` 的標點符號 Bug**：將「是否為 CJK 表意文字（Ideograph，用於斷詞與字元覆蓋率）」與「是否包含全形標點（用於 Token 數估算）」分開。斷詞時絕不可將 `CJK_SYMBOLS_AND_PUNCTUATION` 視為詞的一部分！
  2. 在 `src-shared` 建立一個極簡的純靜態工具類別（例如 `lunchtime.ai.util.JsonUtil` 或併入 `src-shared` 既有套件），提供 `str(JsonObject, key, def)`、`intOf(JsonObject, key, def)`、`bool(JsonObject, key, def)`、`shorten(String, max)`，供 `src-server` 與 `src-client` 共用。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - 撰寫 `KnowledgeIndex.tokenize` 對含中文標點符號字串的測試：
    - **輸入**：`KnowledgeIndex.tokenize("稻米、番茄，高麗菜。")`
    - **預期行為**：全形標點 `、`、`，`、`。` 應作為分隔符將詞切開為 `"稻米"`、`"番茄"`、`"高麗菜"`（及其子詞），詞彙清單中不應出現包含 `、` 或 `。` 的 token（鎖定或重現此問題）。

---

### REV-12：〔P2〕配方檢視器區塊（`RecipePanel` 與 `EmiAdapter` / `JeiAdapter` / `ReiAdapter`）樣板重複與死碼

- **嚴重度**：P2（客戶端模組整潔度）
- **分類**：2. 多餘的代碼 / 5. 可重用性與合理抽離（配方轉換與 UI 繪製）
- **確切檔案路徑與行號範圍**：
  - [RecipePanel.java](../src-client/lunchtime/ai/client/recipe/RecipePanel.java#L403-L410)
  - [RecipePanel.java](../src-client/lunchtime/ai/client/recipe/RecipePanel.java#L786-L788)
  - [EmiAdapter.java](../src-client/lunchtime/ai/client/recipe/EmiAdapter.java#L62-L103)
  - [JeiAdapter.java](../src-client/lunchtime/ai/client/recipe/JeiAdapter.java#L40-L88)
  - [ReiAdapter.java](../src-client/lunchtime/ai/client/recipe/ReiAdapter.java#L40-L80)
  - [ViewerChrome.java](../src-client/lunchtime/ai/client/recipe/ViewerChrome.java#L24)
- **問題說明**：
  1. `RecipePanel.java` 中：
     - 第 403–410 行 `localX(Card c, int mx)` 與 `localY(Card c, int my)`、第 786–788 行 `cardHeight(...)` 從未被呼叫。
     - 第 139–146 行：`int wantGui = saved > 0 ? saved : content; if (book != null && saved <= 0) wantGui = Math.max(wantGui, content); if (saved <= 0) wantGui = Math.max(wantGui, content);`——三行都在檢查 `saved <= 0` 並設定 `wantGui = content`，完全是冗餘重複的賦值。
     - 第 856–864 行 `tabIcon(UnifiedCategory c)` 與 `RecipeAdapter.java` 第 40–47 行的 `renderCategoryIcon` 預設實作取圖示邏輯完全重複。
  2. `ViewerChrome.java` 第 24 行 `WS_ROW = 26` 從未使用（已被 `WS_TRAY = 28` 取代）。
  3. `EmiAdapter`、`JeiAdapter`、`ReiAdapter` 的 `lookup(ItemStack stack, boolean usages)` 前 15 行（初始化 `UnifiedRecipeBook`、設定 `viewerId`/`viewerVersion`/`usages`/`focus`、檢查 `stack == null || stack.isEmpty()`、截斷上限 `MAX = 20_000`、收尾設定 `preferredCategoryId` 與空結果警告）結構完全一致。
- **建議的簡單務實改法**：
  1. 清理 `RecipePanel`、`EmiAdapter`（見 REV-06）與 `ViewerChrome` 中的未使用方法、常數與第 141–145 行的重複賦值。
  2. 在 `UnifiedRecipeBook` 新增一個簡單的工廠方法 `UnifiedRecipeBook.create(String viewerId, String version, ItemStack focus, boolean usages)` 與收尾方法 `book.finishLookup()`，消除三個 Adapter 開頭與結尾的重複樣板（但**不要**過度抽象三個 Viewer 差異極大的內部查詢迴圈）。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - 針對 `UnifiedRecipeBook.UnifiedSlot.current(int tickIndex)` 輪播邏輯與 `UnifiedStack.isEmpty()` / `label()` 撰寫邊界測試（當不帶實際 `ItemStack`、僅設定 `id` 與 `displayName` 時可於純 Java 測試）。

---

### REV-13：〔P2〕建置與測試腳本重複組裝 Classpath，且 `scripts/run-tests.sh` 漏跑 6 個既有測試

- **嚴重度**：P2（建置與測試基礎設施）
- **分類**：2. 多餘的代碼（重複腳本） / 6. 可測試性與測試缺口
- **確切檔案路徑與行號範圍**：
  - [compile.sh](../compile.sh#L13-L106)
  - [scripts/compile.box.sh](../scripts/compile.box.sh#L1-L78)
  - [scripts/run-tests.sh](../scripts/run-tests.sh#L18-L98)
- **問題說明**：
  1. **三處重複的 Classpath 與 JDK 探索邏輯**：
     `compile.sh`、`scripts/compile.box.sh` 與 `scripts/run-tests.sh` 三個腳本各自寫了一遍 `pick_javac` / `pick_testenv` 與 25 個 Minecraft / NeoForge 依賴 Jar 的 `findjar` + `add` 迴圈。其中 `scripts/compile.box.sh` 還硬編碼了舊版 `lunchtime-ai-2.6.1.jar`（第 2、66 行），而程式碼已升級至 `2.6.3`。
  2. **`scripts/run-tests.sh` 編譯了 10 個測試檔，卻只執行了其中 4 個！**
     看 `scripts/run-tests.sh` 第 94–97 行：
     ```bash
     run lunchtime.ai.CliParseTest
     run lunchtime.ai.GrokArgvTest
     run lunchtime.ai.client.WindowsDibTest
     run lunchtime.ai.CliInvokeTest
     ```
     以下 **4 個已寫好的自動化單元／整合測試完全沒被加入 `run-tests.sh`**：
     - `lunchtime.ai.ImageFitTest`
     - `lunchtime.ai.CliResidentTest`
     - `lunchtime.ai.client.ItemNamesTest`
     - `lunchtime.ai.client.SlashCommandsTest`
     （另外 2 個 `KnowledgeEval` 與 `FreezeRepro` 屬於基準評估／重現工具）。這導致執行 `./scripts/run-tests.sh` 時，有半數的單元測試根本沒有跑！
- **建議的簡單務實改法**：
  1. 在 `scripts/run-tests.sh` 中補齊執行 `ImageFitTest`、`CliResidentTest`、`ItemNamesTest`、`SlashCommandsTest`。
  2. 此外，針對不需要 Minecraft / NeoForge `testenv` 的純 Java 測試（如 `ImageFitTest`、`ItemNamesTest`、`SlashCommandsTest`、`WindowsDibTest`），可在 `scripts/run-tests.sh`（或獨立模式）支援在缺少 `testenv` 時仍能直接用本機 JDK 編譯並執行這批純 Java 測試！
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - `@ticket-tester` 可直接更新 `scripts/run-tests.sh` 將上述 4 個遺漏的既有測試加上，並將新增的單元測試一併納入。

---

### REV-14：〔P2〕核心純邏輯類別因直接呼叫 `LunchtimeAi.LOGGER` 而與 NeoForge `@Mod` 耦合，阻礙無 `testenv` 的獨立單元測試

- **嚴重度**：P2（可測試性與測試缺口）
- **分類**：3. 模組化與邊界明確 / 6. 可測試性與測試缺口
- **確切檔案路徑與行號範圍**：
  - [LunchtimeAi.java](../src-server/lunchtime/ai/LunchtimeAi.java#L11-L16)
  - [AiConfig.java](../src-server/lunchtime/ai/AiConfig.java#L129)
  - [WslSupport.java](../src-server/lunchtime/ai/WslSupport.java#L1-L318)
  - [Tokens.java](../src-server/lunchtime/ai/Tokens.java#L1-L101)
  - [QueryRewriter.java](../src-server/lunchtime/ai/QueryRewriter.java#L1-L68)
- **問題說明**：
  在目前的架構中：
  - **完全零外部依賴（僅用 JDK 標準函式庫，連 Gson / NeoForge 都不用）** 的類別有：
    - `src-shared/lunchtime/ai/net/ImageFit.java`（註：同套件的 `AiC2S` 只用到常數 `MAX_CHUNK = 28000`，但因 `ImageFit` 引用了 `AiC2S.MAX_CHUNK`，而 `AiC2S` import 了 `net.minecraft.*`，導致單獨編譯 `ImageFit.java` 時會連帶要求編譯 `AiC2S.java`！）
    - `src-shared/lunchtime/ai/text/ZhConv.java`
    - `src-client/lunchtime/ai/client/ItemNames.java`
    - `src-client/lunchtime/ai/client/SlashCommands.java`
    - `src-client/lunchtime/ai/client/WindowsDib.java`
    - `src-server/lunchtime/ai/WslSupport.java`（除 `AiConfig` 參數外皆為純 JDK）
    - `src-server/lunchtime/ai/ActiveAsk.java`（除 `begin` 接收 `GameContext` 外）
  - **僅依賴 Gson，但因為呼叫 `LunchtimeAi.LOGGER` 而被迫拉入 `LunchtimeAi.java`（進而拉入 `net.neoforged.*`）** 的類別有：
    - `AiConfig`、`CliResolver`、`CliBackend`、`CliResident`、`AcpClient`、`McpSupport`、`KnowledgeBase`、`KbGateway`、`KbTools`、`ConversationStore`、`SessionStore`、`SessionPrompt`、`PromptSections`。
  - 如果把 `LOGGER` 抽到一個不帶 `@Mod` 與 `net.neoforged.*` import 的極小類別（例如 `AiLog.LOGGER`），或是讓 `ImageFit.MAX_CHUNK` 常數定義在 `ImageFit` 自身（讓 `AiC2S.MAX_CHUNK = ImageFit.MAX_CHUNK`），那麼**幾乎整個 `src-server` 的 AI 腦袋與 `ImageFit` 都可以在沒有 Minecraft / NeoForge jar 的純 JDK（+ Gson）環境下直接編譯與執行單元測試**！
- **建議的簡單務實改法**：
  1. 在 `ImageFit` 定義 `public static final int MAX_CHUNK = 28000;` 與 `MAX_BYTES = 256 * MAX_CHUNK;`，讓 `AiC2S.MAX_CHUNK` 引用 `ImageFit.MAX_CHUNK`（反轉常數依賴方向），使 `ImageFit` 成為 100% 零 Minecraft 依賴的純 Java 類別。
  2. （可選）若要在無 NeoForge 環境下單獨測試 `AiConfig` / `AcpClient` / `StreamEvents`，只需避免在純邏輯類別中觸發 `LunchtimeAi` 的 NeoForge import。
- **建議先補的測試項目（供 `@ticket-tester`）**：
  - 補齊目前完全沒有專屬單元測試的核心純邏輯類別測試：
    1. `ZhConvTest`：測試 `ZhConv.s2t`、`ZhConv.t2s`、`ZhConv.fold`（含台灣異體字 `糍/餈`、`裡/裏`、`灶/竈`、`麵/麪` 與 non-BMP 字元安全性）。
    2. `TokensAndWslTest`（或各自獨立）：測試 `Tokens.estimate`、`Tokens.parseUsageTotal`、`Tokens.parseSessionTokens`；以及 `WslSupport.windowsToWsl`、`maybeToWslArg`、`shellQuote`、`stripCr`、`looksLikeWsl`。
    3. `KnowledgeIndexUnitTest`：測試 `KnowledgeIndex.recipeIdOf`、`normName`、`dropStop`、`tokenize`、`mergeSyncedRecipes`、`collisionsFor`。
    4. `StructureToolsUnitTest`（或針對 `StructureCatalog.norm` / `prettify`）：測試結構搜尋的方位換算（8 方位：北、東北、東、東南、南、西南、西、西北與 `"就在這裡"`）、維度正規化（`主世界`/`地獄`/`下界`/`終界`/`末地`）與主世界↔地獄 `0.125` / `8.0` 座標比例換算。

---

## 3. 跨模組重用與抽離清單（「該抽共用」vs「保持簡單不要硬抽」）

為了堅持**不過度設計**原則，我們明確區分哪些重複邏輯值得抽離共用，哪些只用一兩次或語意不同、絕對不要硬抽抽象層：

### 3.1 該抽出來共用的邏輯（高重複度、曾出過 Bug 或多處不一致）

| 項目 | 目前散落位置 | 問題與風險 | 建議抽離位置與簡單做法 |
| :--- | :--- | :--- | :--- |
| **1. 圖片縮放與 JPEG 編碼** | `ImageFit.java`、`Pictures.java`（第 60–107 行）、`ClientImages.java`（第 69–91 行） | 三處各自實作 `ImageIO.getImageWritersByFormatName("jpeg")` 與縮放迴圈；後兩處在 2.6.3 後已成死碼 | **已具備 `src-shared/.../ImageFit.java`**。直接刪除 `Pictures` 與 `ClientImages` 中的重複死碼，全部收斂至 `ImageFit`。 |
| **2. 短命 CLI 子程序限時執行與 WSL 包裝** | `CliBackend.exec`、`CliBackend.grokSupportsImage`、`CliResident.runHelp`、`ModelCatalog.run`、`WslSupport.whichInWsl` / `whichLoginShell`、`McpSupport.python` | 6 處各自啟動 `ProcessBuilder`；其中 3 處在 `waitFor` 前同步 `readAllBytes()` 有永久死鎖風險；1 處漏了 `viaWsl`；1 處漏了 `enrichPath` | 在 `WslSupport`（或 `CliBackend` 套件私有方法）提供一個統一的 `runCommand(Resolved cli, AiConfig cfg, List<String> args, long timeoutMs)`：統一處理 `viaWsl`、背景執行緒 slurp stdout/stderr、限時 `waitFor` 與 `destroyForcibly`。 |
| **3. `PATH` 可執行檔搜尋** | `CliResolver.findOnPath`、`WslSupport.whichOnPath` | 兩套幾乎一樣的 Windows/Linux `PATH` 分割與副檔名（`.exe`/`.cmd`/`.bat`）探測 | 合併為 `WslSupport.findOnPath(String name)`，`CliResolver` 直接呼叫它。 |
| **4. Gson 安全取值與單行字串截斷** | `CliBackend`、`StreamEvents`、`ModelCatalog`、`ConfigService`、`KbTools`、`KnowledgeIndex`、`KbFacts`、`StructureTools`、`AdvisorScreen`、`SettingsView`（共 10 檔） | 10 個檔案各自實作 `prim`/`str`/`num`/`bool` 與 `shorten`/`first`/`trim`，且 `ModelCatalog.first` 漏了 null check | 在 `src-shared` 新增一個不超過 60 行的純靜態工具 `lunchtime.ai.util.JsonUtil`（或 `Texts`），統一提供 null-safe 的 `str`、`num`、`bool` 與 `shorten`。 |
| **5. CJK 表意文字判定** | `Tokens.isCjk`、`ItemNames.isCjk`、`MarkdownView.isWordChar` | `Tokens.isCjk` 把 `CJK_SYMBOLS_AND_PUNCTUATION` 當作 CJK 字，導致 `KnowledgeIndex.tokenize` 不會在全形標點處斷詞 | 在 `src-shared`（例如 `ZhConv.isCjkIdeograph(int cp)`）統一提供不含標點的 CJK 表意文字判定，供 `KnowledgeIndex.tokenize`、`ItemNames` 與 `Tokens` 共用。 |
| **6. 單一來源的 `lunchtime-kb-mcp` 腳本** | `scripts/lunchtime-kb-mcp`、`src-server/lunchtime/ai/kb/lunchtime-kb-mcp` | 385 行 Python 腳本一式兩份 | 只保留一份實體檔案，建置時由 `compile.sh` 複製到輸出目錄。 |

### 3.2 保持簡單、不要硬抽的部分（避免過度設計）

| 項目 | 為什麼不要硬抽抽象層 | 建議保持的做法 |
| :--- | :--- | :--- |
| **1. `EmiAdapter` / `JeiAdapter` / `ReiAdapter` 的內部配方查詢與 Widget 繪製** | 三大配方模組（EMI、JEI、REI）的 API 型別、Slot 角色定義、Widget 座標系與生命週期差異極大。若強行設計泛型 `AbstractViewerAdapter<TRecipe, TCategory, TSlot, TIngredient>`，只會產生充滿轉型與特例的龐大繼承樹。 | 維持三個獨立的 `final class` 實作 `RecipeAdapter` 介面，僅在 `UnifiedRecipeBook` 提供簡單的初始化／收尾輔助方法即可。 |
| **2. `AdvisorScreen` / `SettingsView` / `MarkdownView` 的自繪 UI 元件** | 本專案的 UI 只有「聊天泡泡」、「狀態頁」與「設定頁」三個固定畫面，且故意採用 Framebuffer 像素（`UiPx` + `UiFonts`）直接繪製（Immediate-mode style）以避開原版 GUI scale 模糊問題。 | **絕對不要**為此發明一套通用的 Widget Tree / DOM / CSS Layout Engine。只需在 `SettingsView` 用 `Map<String, String>` 消除平行 `switch`，並將 `AdvisorScreen` 的 Status 分頁拆成獨立的 `StatusView` 方法呼叫即可。 |
| **3. `AiConfig` / `SessionStore` / `ConversationStore` 的靜態存取模式** | 整個 Minecraft 模組在同一 JVM 內要嘛跑 Server Brain，要嘛跑 Client `LocalBrain`（兩者互斥）。若為了「消除 static」而把所有 30 個類別改寫成層層傳遞 `BrainContext` 實例或引入 DI 框架，會大幅改動所有方法簽名卻沒有實際收益。 | 維持現有靜態門面，只需把 `KbGateway` 的執行緒池洩漏修好、並在 `KnowledgeBase.ensureExtracted` 加上 `synchronized` 防止切換瞬間的背景執行緒競態即可。 |
| **4. 兩處 JSON 檔案持久化（`SessionStore` vs `ConversationStore`）** | `SessionStore` 存的是單一 `sessions.json`（所有玩家的 Map），`ConversationStore` 存的是每個玩家一個 `<uuid>.json` 加 60 秒記憶體快照，兩者讀寫粒度與資料結構完全不同。 | 不要硬抽泛型 `AbstractJsonFileStore<K, V>`，保持各自幾十行的直白讀寫最清楚。 |

---

## 4. 建議的 Ticket 拆解與優先順序

建議 `@ticket-tester` 依照以下 **P0 → P1 → P2** 順序拆解為 8 張結構清晰的 Tickets（`docs/tickets/T-01-*.md` ～ `T-08-*.md`），並為每張 Ticket 附上對應的行為保護測試或問題重現測試：

1. **`T-01-ask-quota-and-concurrency`（P0｜對應 REV-01、REV-02）**
   - **目標**：修正 `AskService` 中 `imagesPerDay` 因檢查 `!imgs.isEmpty()` 而漏檢 `rawList` 的配額漏洞；修正 `RawImage` 寫入 `ConversationStore` 硬編碼 `.jpg` 的問題；修正 `compactConversation` 誤將 `QUEUE` 計數器當作 CAS 鎖的競態問題。
   - **對應測試**：配額檢查、圖片副檔名識別與 per-player busy 狀態單元測試。

2. **`T-02-kbgateway-thread-leak-and-sync`（P0｜對應 REV-03）**
   - **目標**：修復 `KbGateway.start()` / `stop()` 未關閉 `FixedThreadPool(4)` 導致的執行緒洩漏；為 `KnowledgeBase.ensureExtracted` 加上同步保護與世代檢查，防止 `LocalBrain` 與 `ServerEvents` 切換時背景執行緒並發覆寫索引。
   - **對應測試**：`KbGateway` 多次啟動／停止之執行緒數量檢查與 HTTP 端點認證／錯誤碼測試。

3. **`T-03-dedup-mcp-script-and-image-encoding`（P1｜對應 REV-04、REV-05）**
   - **目標**：消除 `scripts/lunchtime-kb-mcp` 與 `src-server/lunchtime/ai/kb/lunchtime-kb-mcp` 的雙份維護；刪除 `Pictures.java` 與 `ClientImages.java` 中已被 `ImageFit` 取代的 70+ 行舊版 JPEG 壓縮死碼；解耦 `ImageFit` 對 `AiC2S` 的常數依賴方向。
   - **對應測試**：擴充 `ImageFitTest`（自給自足測試超限圖片壓縮、格式嗅探與無效輸入拒絕）與 MCP 腳本一致性檢查。

4. **`T-04-dead-code-cleanup`（P1｜對應 REV-06、REV-12 部分）**
   - **目標**：清理跨版本遺留的死碼，包含 `PromptJson`、`CliBackend.buildGrokJson`、`AskService` 恆假 `prefetch`、`KnowledgeIndex` 的 `&& false` 與未使用 `chunkDf`/`retrieveLegacy`、`KnowledgeBase` 未使用方法、`CliResolver.resolve`、`EmiAdapter` 未使用的 85 行反射／Widget 解析方法、`AdvisorScreen` 與 `SettingsView` 的空迴圈及重複分支。
   - **對應測試**：`KnowledgeIndex` 同名異模組衝突過濾（`collisionsFor`）與既有解析測試回歸驗證。

5. **`T-05-cli-process-runner-and-stream-parser`（P1｜對應 REV-09）**
   - **目標**：抽離共用的短命 CLI 程序限時執行器（修復 `grokSupportsImage` 漏掉 `viaWsl` 以及多處在 `waitFor` 前同步 `readAllBytes()` 的死鎖風險）；合併 `CliResolver.findOnPath` 與 `WslSupport.whichOnPath`；收斂 `CliBackend` 與 `StreamEvents` 的輸出解析邏輯。
   - **對應測試**：`StreamEvents` 與 `CliBackend` 各格式（Grok / Codex / Claude 串流與單一 JSON、錯誤訊息清理）解析測試，以及子程序逾時不死鎖測試。

6. **`T-06-knowledge-index-split-and-cjk-tokenize`（P1｜對應 REV-10、REV-11）**
   - **目標**：修正 `Tokens.isCjk` 包含全形標點導致 `KnowledgeIndex.tokenize` 跨標點黏連詞彙的 Bug；將 `KnowledgeIndex` 中的 Jar / JSON 抽取邏輯拆分為套件私有的 `KbExtractor`；抽離共用的 JSON 安全取值與字串截斷小工具（修復 `ModelCatalog.first` 的 NPE 風險）。
   - **對應測試**：`KnowledgeIndex` 含全形標點斷詞測試、`recipeIdOf`、`mergeSyncedRecipes` 配方合併測試、以及 `ZhConv` 繁簡與異體字轉換測試。

7. **`T-07-client-ui-decomposition`（P1/P2｜對應 REV-07、REV-08、REV-12）**
   - **目標**：將 `AdvisorScreen`（2,002 行）中的狀態分頁拆為 `StatusView`、剪貼簿非同步邏輯拆為 `ClipboardController`；將 `SettingsView`（1,152 行）的 17 個文字欄位改為 `Map<String, String>` 消除五處平行 `switch`，並修正與 `AiConfig` 不一致的預設值（`cooldownSeconds`、`timeoutSeconds`）。
   - **對應測試**：`AiConfig.sanitize()` 邊界值正規化測試、`AdvisorScreen` 思考區塊文字擷取與 `UnifiedRecipeBook.UnifiedSlot` 輪播測試。

8. **`T-08-test-runner-and-pure-java-testability`（P2｜對應 REV-13、REV-14）**
   - **目標**：更新 `scripts/run-tests.sh` 補齊漏跑的 `ImageFitTest`、`CliResidentTest`、`ItemNamesTest`、`SlashCommandsTest` 與本次新增的測試；支援在無 `testenv` 環境下直接編譯並執行所有純 Java 測試；為 `StructureTools` / `StructureCatalog` 的純計算邏輯（方位角、維度座標換算、結構名稱正規化）補上單元測試。
   - **對應測試**：純 Java 測試套件一鍵執行驗證與結構搜尋純演算法測試。
