# T-03：統一 `lunchtime-kb-mcp` 單一來源、移除重複 JPEG 壓縮死碼並反轉 `ImageFit` 常數依賴

- **對應審查發現**：REV-04、REV-05、REV-14（`ImageFit` 常數解耦部分）
- **優先級**：**P1**（消除雙份維護與重複圖片編碼死碼）
- **分類**：重複檔案清理、死碼移除與模組解耦
- **影響檔案**：
  - [scripts/lunchtime-kb-mcp](../../scripts/lunchtime-kb-mcp#L1-L385)
  - [src-server/lunchtime/ai/kb/lunchtime-kb-mcp](../../src-server/lunchtime/ai/kb/lunchtime-kb-mcp#L1-L385)
  - [compile.sh](../../compile.sh#L124-L128)
  - [Pictures.java](../../src-server/lunchtime/ai/Pictures.java#L60-L107)
  - [ClientImages.java](../../src-client/lunchtime/ai/client/ClientImages.java#L69-L91)
  - [ImageFit.java](../../src-shared/lunchtime/ai/net/ImageFit.java#L33)
  - [AiC2S.java](../../src-shared/lunchtime/ai/net/AiC2S.java#L26)

---

## 問題摘要與現況證據

1. **雙份 385 行 Python MCP 腳本（REV-04）**：
   - `scripts/lunchtime-kb-mcp` 與 `src-server/lunchtime/ai/kb/lunchtime-kb-mcp` 位元組完全相同，開發測試走前者、正式打包走後者，極易發生只改一邊的維護事故。
   - 腳本第 278 行變數 `first` 宣告後未使用。
2. **兩份與 `ImageFit` 重複的舊版 JPEG 壓縮死碼（REV-05）**：
   - 2.6.3 改由 `src-shared` 的 `ImageFit` 統一處理圖片縮放與壓縮後，`Pictures.java` 第 60–107 行（`shrinkJpeg` / `shrinkLoop` / `scale` / `jpeg`）與 `ClientImages.java` 第 69–91 行（`jpeg`）皆已零呼叫者。
3. **`ImageFit` 因一個整數常數耦合到 Minecraft 類別（REV-14）**：
   - `ImageFit.MAX_BYTES = 256 * AiC2S.MAX_CHUNK;` 使純 JDK 工具 `ImageFit` 被迫依賴 `AiC2S`（import `net.minecraft.*`），無法在無 `testenv` 下單獨編譯測試。

---

## 設計原則（簡單務實／不過度設計）

- 單一來源原則（Single Source of Truth）：腳本只留一份，圖片編碼只留 `ImageFit` 一份。
- 反轉單一常數依賴方向，零執行期行為改變。

---

## 建議修改方向

1. 刪除 `src-server/lunchtime/ai/kb/lunchtime-kb-mcp`，改以 `scripts/lunchtime-kb-mcp` 為唯一來源；更新 `compile.sh` 第 125–128 行（及 `scripts/compile.box.sh` 對應段落）改從 `$ROOT/scripts/lunchtime-kb-mcp` 複製至 `$OUT/lunchtime/ai/kb/lunchtime-kb-mcp`。
2. 順手刪除 `scripts/lunchtime-kb-mcp` 第 278 行未使用的 `first = ...`。
3. 刪除 `Pictures.java` 第 60–107 行與頂部多餘 `java.awt.*` / `javax.imageio.*` imports；刪除 `ClientImages.java` 第 69–91 行與多餘 imports。
4. 在 `ImageFit.java` 定義 `public static final int MAX_CHUNK = 28000;` 與 `public static final int MAX_BYTES = 256 * MAX_CHUNK;`，並將 `AiC2S.MAX_CHUNK` 改為 `public static final int MAX_CHUNK = ImageFit.MAX_CHUNK;`。

---

## 驗收標準（Acceptance Criteria）

- [ ] 專案內只保留一份 `lunchtime-kb-mcp` 實體檔案，且 `compile.sh` 打包出的 jar 仍包含 `/lunchtime/ai/kb/lunchtime-kb-mcp`。
- [ ] `Pictures.java` 與 `ClientImages.java` 不再殘留未使用的 `shrinkJpeg` / `shrinkLoop` / `scale` / `jpeg` 方法。
- [ ] `ImageFit.java` 可在不帶 `testenv` 與任何替身類別的情況下，直接以標準 `javac` 單獨編譯通過。
- [ ] `McpScriptSyncTest`、`ImageFitSelfTest` 與既有 `ImageFitTest` 全數通過。

---

## 對應測試說明

- **行為保護測試 1**：[McpScriptSyncTest.java](../../tests/lunchtime/ai/McpScriptSyncTest.java)
  - 過渡期驗證兩份腳本位元組一致；整併為單一來源後驗證至少留存一份且包含全部 8 個 MCP 工具定義。
  - **本機驗證狀態**：已使用 Windows JDK 25（`--release 21`）**實際編譯並執行通過**。
- **行為保護測試 2**：[ImageFitSelfTest.java](../../tests/lunchtime/ai/ImageFitSelfTest.java)
  - 自給自足（不依賴外部圖檔參數）測試 `sniff` / `ext` / `mb`、400×400 雜訊大圖超限壓縮（`fit` 與 `fitImage`）、以及無效／損壞位元組拒絕。
  - **本機驗證狀態**：已使用 Windows JDK 25 + `AiC2S` 常數替身**實際編譯並執行通過**；完成本 Ticket 第 4 項常數反轉後即可完全移除替身直接以純 JDK 編譯。
