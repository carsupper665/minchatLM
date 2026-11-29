# T-19 測試腳本每次重新編譯、計時測試加暖機

- 優先級：P1　級別：輕量　依賴：無　建議 worker：codex `gpt-6.1-terra`（low）
- 建議順序：第 1 張（讓之後每張票的測試結果可信）

## 問題
1. `scripts/run-tests.sh` 只要 `out/lunchtime` 存在就不重新編譯，直接拿舊的 class 跑測試。上一輪兩次「一堆 errors」的假失敗都是這樣來的。
2. `SendLagReproTest` 冷啟動時偶爾超過 40 ms 的預算（實測 54 ms，重跑約 27 ms）。

## 做什麼
1. 完整模式（非 `--pure`）每次都先跑 `compile.sh`，不再判斷 `out/` 是否存在。
2. `SendLagReproTest.underBudget` 計時前先暖機幾次，預算數字不變。
3. 版本號 r38 → r39：`compile.sh`（註解與預設 jar 名）、`scripts/compile.box.sh`（註解）、`src-server/META-INF/neoforge.mods.toml`、`src-server/lunchtime/ai/LunchtimeAi.java`（`VERSION`）、`README.md`。

## 不做什麼
- 不改其他測試；`compile.sh` 只改版本字串。

## 驗收
- 改一個 server 檔後直接跑 `scripts/run-tests.sh`，用到的是新編譯的 class。
- 完整測試全過。
- `compile.sh` 產出 `lunchtime-ai-v1.0.0-beta2.6r39.jar`。

## 邊界
- 可改：`scripts/run-tests.sh`、`tests/lunchtime/ai/client/SendLagReproTest.java`、版本號五處（只改版本字串）。
- 改動量 +15 行以內（不含版本字串）。不要 commit，我代為 commit。
