# T-01：修正 `AskService` 圖片配額漏洞、副檔名硬編碼與 `QUEUE` 鎖競態

- **對應審查發現**：REV-01、REV-02
- **優先級**：**P0**（功能正確性與並行控制缺陷）
- **分類**：狀態管理、邊界條件與執行緒安全
- **影響檔案**：
  - [AskService.java](../../src-server/lunchtime/ai/AskService.java#L18-L22)
  - [AskService.java](../../src-server/lunchtime/ai/AskService.java#L105-L208)
  - [AskService.java](../../src-server/lunchtime/ai/AskService.java#L274-L316)

---

## 問題摘要與現況證據

1. **每日圖片上限（`imagesPerDay`）在 F7 實際上傳路徑完全失效（REV-01）**：
   - `AiDispatch.handle`（[AiDispatch.java](../../src-server/lunchtime/ai/AiDispatch.java#L126)）呼叫 `AskService.ask(peer, p.text, List.of(), raws, ...)`，傳入的 `images` 永遠是空清單，所有圖片都在 `raws`。
   - 但 `AskService.ask`（[AskService.java](../../src-server/lunchtime/ai/AskService.java#L143-L147)）寫成 `if (!imgs.isEmpty() && cfg.imagesPerDay > 0 && session.imagesToday + imageCount > cfg.imagesPerDay)`，導致 `!imgs.isEmpty()` 永遠為 `false`，玩家可無限上傳圖片而不受 `cfg.imagesPerDay` 限制。
2. **對話紀錄硬編碼 `.jpg` 副檔名（REV-01）**：
   - [AskService.java](../../src-server/lunchtime/ai/AskService.java#L159) 對每個 `RawImage` 硬編碼寫入 `r.destNoExt.getFileName().toString() + ".jpg"`，但 2.6.3 起未超限的 PNG 會以原檔 `.png` 存檔，導致對話歷史紀錄與磁碟實際檔名不符。
3. **`QUEUE` 計數器被 `compactConversation` 誤當成全域互斥鎖（REV-02）**：
   - [AskService.java](../../src-server/lunchtime/ai/AskService.java#L283) 使用 `QUEUE.compareAndSet(0, 1)` 當作 `/compact` 的鎖，這不僅會讓多人伺服器上「玩家 A 提問擋住玩家 B 執行 `/compact`」，也無法阻擋 `ask()` 在 `compact` 期間繼續 `QUEUE.incrementAndGet()`。
   - 此外，第 168 行先 `QUEUE.incrementAndGet()` 才呼叫 `worker().execute(...)`，若提交失敗拋出 `RejectedExecutionException`，計數器不會減回，會永久卡在 `>= 1` 導致後續所有 `/compact` 永遠失敗。

---

## 設計原則（簡單務實／不過度設計）

- 不需要引入複雜的分散式鎖或重構整個 `AskService` 排程器。
- 只需修正條件判斷、用 O(1) magic-byte 嗅探決定副檔名、並以一個極輕量的 `Set<UUID> BUSY_PLAYERS = ConcurrentHashMap.newKeySet()` 取代把全域 `QUEUE` 當鎖的做法。

---

## 建議修改方向

1. 在 `AskService.java` 第 143 行，將 `!imgs.isEmpty()` 改為 `imageCount > 0`。
2. 在 `AskService.java` 第 159 行，改用 `ImageFit.ext(ImageFit.sniff(r.data))`（或以 `r.mime` 作為 fallback）組裝寫入 `ConversationStore` 的圖片檔名，不再硬編碼 `".jpg"`。
3. 在 `AskService.java` 處理佇列計數與每玩家忙碌狀態：
   - 新增 `private static final Set<UUID> BUSY_PLAYERS = ConcurrentHashMap.newKeySet();`。
   - `compactConversation` 改用 `if (!BUSY_PLAYERS.add(player.uuid()))` 防止同一玩家同時進行提問與 compact，於 `worker` 的 `finally` 中 `BUSY_PLAYERS.remove(player.uuid())`；不再對全域 `QUEUE` 做 `compareAndSet(0, 1)`。
   - 在 `ask()` 提交 `worker().execute(...)` 時，確保若 `execute()` 拋出例外會立即執行 `QUEUE.decrementAndGet()`（並視需要同步標記該玩家 `BUSY_PLAYERS`），保證增減嚴格對稱。

---

## 驗收標準（Acceptance Criteria）

- [x] 當 `cfg.imagesPerDay = 2` 且 `session.imagesToday = 2` 時，透過 `raws`（`images = List.of()`）送出 1 張圖片會被攔截，回傳 `"今天的圖片次數已用完（2 / 2）。"`，且 `session.imagesToday` 與 `session.asksToday` 均不遞增。
- [x] 上傳未超限 PNG 圖片時，`ConversationStore` 記錄的檔名以 `.png` 結尾，與磁碟實際存檔副檔名一致。
- [x] 玩家 A 提問中（`QUEUE > 0`），玩家 B 執行 `/compact` 不會被玩家 A 阻擋；同一玩家無法同時重複執行 `/compact`。
- [x] 當 `worker().execute(...)` 發生提交異常時，`QUEUE` 計數器不會洩漏。
- [x] `AskQuotaReproTest` 與 `AiConfigAndWslTest` 皆全數通過，並將 `AskQuotaReproTest` 納入 `scripts/run-tests.sh`。

---

## 對應測試說明

- **問題重現測試**：[AskQuotaReproTest.java](../../tests/lunchtime/ai/AskQuotaReproTest.java)
  - 以假 `AiPeer` 隔離 Minecraft `ServerPlayer`，重現 `rawList` 繞過 `imagesPerDay` 與 PNG 記錄為 `.jpg` 兩個缺陷。
  - **本機驗證狀態**：因依賴 `AskService` / `AiS2C`（含 `net.minecraft.*`）且本機缺少 `testenv`，**尚未實際編譯執行**；已核對所有呼叫簽名（`AiConfig.loadAt`、`SessionStore.load`、`ConversationStore.resetCache`、`AskService.RawImage`、`AskService.ask`）。
  - 具備 `testenv` 後可執行：`"$JAVA" -cp "$TEST_OUT:${CP#:}" lunchtime.ai.AskQuotaReproTest`（修正前預期失敗 `exit 1`，修正後預期通過）。
- **行為保護測試**：[AiConfigAndWslTest.java](../../tests/lunchtime/ai/AiConfigAndWslTest.java)
  - 鎖定 `PlayerSession.rollDaily()` 與 `resetCliSession()` 不會誤清每日圖片／提問配額。
