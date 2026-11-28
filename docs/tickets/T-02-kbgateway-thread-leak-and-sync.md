# T-02：修復 `KbGateway` 執行緒池洩漏與 `KnowledgeBase` 重建競態

- **對應審查發現**：REV-03
- **優先級**：**P0**（執行緒洩漏與跨模式狀態競態）
- **分類**：資源管理與同步邊界
- **影響檔案**：
  - [KbGateway.java](../../src-server/lunchtime/ai/KbGateway.java#L28-L64)
  - [KnowledgeBase.java](../../src-server/lunchtime/ai/KnowledgeBase.java#L1-L166)
  - [LocalBrain.java](../../src-client/lunchtime/ai/client/LocalBrain.java#L44-L138)
  - [ServerEvents.java](../../src-server/lunchtime/ai/ServerEvents.java#L28-L50)

---

## 問題摘要與現況證據

1. **`KbGateway` 每次 `start()` 皆洩漏 4 條執行緒**：
   - [KbGateway.java](../../src-server/lunchtime/ai/KbGateway.java#L37-L41) 在 `start()` 建立了 `Executors.newFixedThreadPool(4, ...)`（名稱 `"lunchtime-ai-kb-http"`）交給 `HttpServer`。
   - [KbGateway.java](../../src-server/lunchtime/ai/KbGateway.java#L56-L64) 的 `stop()` 只呼叫 `server.stop(0)`，未關閉該 `ExecutorService`。JDK `HttpServer.stop()` 不會關閉外部傳入的執行緒池，因此每次重啟或伺服器 `/reload` 觸發重建索引，都會永久累積 4 條閒置核心執行緒。
2. **`LocalBrain` 與 `ServerEvents` 切換時的背景索引重建競態**：
   - `LocalBrain.rebuildKb`（`lunchtime-ai-local-kb` 執行緒）與 `ServerEvents.onStarting`（`lunchtime-ai-kb` 執行緒）都呼叫無同步保護的 `KnowledgeBase.ensureExtracted(...)`，若玩家從遠端伺服器斷線並立刻進入單人世界，兩條背景執行緒會並發寫入全域靜態 `READY` / `INDEX`、快照與 `KbGateway.start()`。

---

## 設計原則（簡單務實／不過度設計）

- **維持現有靜態門面**，不引入 DI 容器或將整個 `src-server` 改寫成實例傳遞（同一 JVM 內 Server Brain 與 LocalBrain 本就互斥）。
- 只做兩處精準修復：明確管理 `KbGateway` 的 `ExecutorService` 生命週期，並以鎖 + 世代檢查保護 `KnowledgeBase.ensureExtracted`。

---

## 建議修改方向

1. 在 `KbGateway` 新增靜態欄位 `private static ExecutorService httpPool;`：
   - `start()` 先呼叫 `stop()`，建立新 pool 後存入 `httpPool` 再傳給 `s.setExecutor(httpPool)`。
   - `stop()` 在 `server.stop(0)` 後，若 `httpPool != null`，呼叫 `httpPool.shutdownNow()` 並設為 `null`。
2. 在 `KnowledgeBase` 為 `ensureExtracted(...)` 加上同步鎖（`synchronized` 或私有 `EXTRACT_LOCK`），並提供可傳入取消／世代檢查（`BooleanSupplier cancelled`）的重載方法，在發佈 `INDEX`、寫快照與呼叫 `KbGateway.start()` 前檢查是否已被新世代取代。
3. 在 `LocalBrain.rebuildKb` 傳入 `() -> !running || kbGeneration != gen`，避免過期的背景重建覆寫單人世界剛啟動的知識庫。

---

## 驗收標準（Acceptance Criteria）

- [ ] 連續呼叫 `KbGateway.start()` 5 次並對 `/health` 發送請求，存活的 `"lunchtime-ai-kb-http"` 執行緒數不超過 4 條。
- [ ] 呼叫 `KbGateway.stop()` 後，`KbGateway.isRunning()` 為 `false`，且 `"lunchtime-ai-kb-http"` 存活執行緒數歸零。
- [ ] `/health` 回傳 200、缺 Token 或錯 Token 回傳 401、非 GET/POST 回傳 405、`/tool/` 缺工具名回傳 400。
- [ ] `KnowledgeBase.ensureExtracted` 具備同步保護，不會與 `LocalBrain` / `ServerEvents` 切換時的過期任務並發互踩。
- [ ] `KbGatewayTest` 全數通過並納入 `scripts/run-tests.sh`。

---

## 對應測試說明

- **行為保護 + 問題重現測試**：[KbGatewayTest.java](../../tests/lunchtime/ai/KbGatewayTest.java)
  - 涵蓋 `/health` 200、401 未授權、405 方法不允許、400 缺工具名，以及連續 5 次 `start()` + `stop()` 後 `"lunchtime-ai-kb-http"` 執行緒數量檢查。
  - **本機驗證狀態**：因 `KbGateway` 呼叫 `AiConfig` / `KbTools` / `McpSupport` / `LunchtimeAi` 且本機缺少 `testenv`，**尚未實際編譯執行**；已核對全部方法簽名。
  - 具備 `testenv` 後可執行：`"$JAVA" -cp "$TEST_OUT:${CP#:}" lunchtime.ai.KbGatewayTest`（修正前執行緒數量斷言預期失敗 `exit 1`，修正後預期通過）。
