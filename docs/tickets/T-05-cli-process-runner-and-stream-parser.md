# T-05：抽出共用短命 CLI 限時執行器、合併 `PATH` 搜尋並收斂輸出解析器

- **對應審查發現**：REV-09
- **優先級**：**P1**（消除程序死鎖隱患、修正 WSL 遺漏並減少重複）
- **分類**：重用抽離、防卡死與模組收斂
- **影響檔案**：
  - [CliBackend.java](../../src-server/lunchtime/ai/CliBackend.java#L418-L427)（及第 584–864 行）
  - [CliResident.java](../../src-server/lunchtime/ai/CliResident.java#L106-L154)
  - [ModelCatalog.java](../../src-server/lunchtime/ai/ModelCatalog.java#L350-L388)
  - [WslSupport.java](../../src-server/lunchtime/ai/WslSupport.java#L85-L179)
  - [CliResolver.java](../../src-server/lunchtime/ai/CliResolver.java#L236-L270)
  - [StreamEvents.java](../../src-server/lunchtime/ai/StreamEvents.java#L44-L358)

---

## 問題摘要與現況證據

1. **多處重複的短命子程序執行邏輯，且存在阻塞死鎖與 WSL 遺漏 Bug**：
   - `CliBackend.grokSupportsImage`（第 418–427 行）：直接 `new ProcessBuilder(cli.invoke, "--help")`，**忘記處理 `cli.viaWsl`**，且在 `waitFor(5, SECONDS)` 前同步呼叫 `readAllBytes()`，子程序若未關閉 stdout 會永久卡死 worker。
   - `WslSupport.whichLoginShell` / `whichInWsl`（第 128–178 行）：同樣在 `waitFor` 之前同步呼叫阻塞式 `readAllBytes()`，逾時保護在 stdout 未關閉時失效。
   - `CliResident.runHelp`（第 130–154 行）漏掉 `WslSupport.enrichPath`；`ModelCatalog.run`（第 350–388 行）又重複寫了一遍 `wrapForWsl` + `enrichPath` + 兩條 pump 執行緒 + `waitFor`。
2. **兩套重複的 `PATH` 探測實作**：
   - `WslSupport.whichOnPath`（第 85–112 行）與 `CliResolver.findOnPath`（第 236–270 行）幾乎相同。
3. **`CliBackend` 與 `StreamEvents` 輸出解析重複**：
   - `CliBackend.parseFor` 已先走 `StreamEvents.applyLine`，而 `StreamEvents.applyGrok` 與 `applyClaude` 其實已支援非串流的單一 JSON 結果物件，但 `CliBackend` 仍保留了重複的 `parseGrok` / `parseCodexJsonl` / `parseClaude`。

---

## 設計原則（簡單務實／不過度設計）

- 不設計龐大的 Process Framework，只在 `WslSupport`（或套件私有 `CliExec`）提供一個簡單的靜態限時執行方法 `runCommand(...)`。
- 唯一鐵律：**絕不在 `waitFor(timeout)` 之前同步呼叫 `readAllBytes()`**，一律用 daemon 執行緒背景讀取 stdout/stderr，逾時立即 `destroyForcibly()`。

---

## 建議修改方向

1. 在 `WslSupport`（或 `CliExec`）抽出共用的短命程序限時執行輔助方法：統一處理 `viaWsl`（`wrapForWsl`）、`WslSupport.enrichPath`、背景 daemon 執行緒讀取 stdout/stderr、限時 `waitFor`、逾時 `destroyForcibly()` 與回傳 `{exitCode, stdout, stderr, timedOut}`。
2. 讓 `CliBackend.grokSupportsImage`、`CliResident.runHelp`、`ModelCatalog.run`、`WslSupport.whichInWsl` 與 `WslSupport.whichLoginShell` 全部改呼叫這個共用方法。
3. 合併 `CliResolver.findOnPath` 與 `WslSupport.whichOnPath`，只保留一份。
4. 將 `CliBackend.parseGrok` / `parseCodexJsonl` / `parseClaude` 的重複解析邏輯收斂到 `StreamEvents`，由 `StreamEvents` 作為唯一 CLI 輸出解析入口。

---

## 驗收標準（Acceptance Criteria）

- [ ] `CliBackend.grokSupportsImage` 正確支援 `cli.viaWsl == true`，且專案中所有短命子程序呼叫都不再於 `waitFor` 前同步 `readAllBytes()`。
- [ ] 當子程序掛起（例如 `sleep 30` 且保持 stdout 開啟）時，限時執行器能在指定逾時時間內返回並終止子程序。
- [ ] `PATH` 搜尋邏輯僅保留單一實作。
- [ ] `StreamEventsTest`、`AiConfigAndWslTest`、`CliParseTest`、`CliInvokeTest`、`CliResidentTest` 全數通過。

---

## 對應測試說明

- **行為保護測試 1**：[StreamEventsTest.java](../../tests/lunchtime/ai/StreamEventsTest.java)
  - 完整鎖定 Grok 單一 JSON / NDJSON / error、Codex JSONL / `item.updated` / `turn.failed` / `error`、Claude `stream-json` / 單一 `result` / `assistant` / `is_error: true` 以及非 JSON 雜訊略過行為。
  - **本機驗證狀態**：已使用 Windows JDK 25 + Gson 2.10.1 **實際編譯並執行通過**。
- **行為保護測試 2**：[AiConfigAndWslTest.java](../../tests/lunchtime/ai/AiConfigAndWslTest.java)
  - 鎖定 `WslSupport.windowsToWsl`、`maybeToWslArg`、`shellQuote`、`stripCr`、`looksLikeWsl` 與 `toCliPath`。
  - **本機驗證狀態**：於本機 Windows JDK 25 + Gson 驗證（詳見最終執行結果）。
- **建議實作後補充**：抽出共用限時執行器後，補一個 500ms 逾時測試（呼叫 `sleep 30` 或等效子程序驗證在 1.5s 內返回且子程序已結束）。
