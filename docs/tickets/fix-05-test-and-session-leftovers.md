# fix-05 測試腳本與存檔的三個舊問題

- 級別：輕量　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。
- 來源：fix-04 審查順便查到的舊問題（不是 fix-04 造成的）。三件互不相關，各自小改。

## 做什麼
1. **測試腳本找不到 testenv 裡的 jar**：`scripts/run-tests.sh` 第 66、76 行左右用 `find "$TESTENV" -name ...` 找 gson、slf4j。`testenv` 是符號連結時 `find` 不會跟進去，結果找不到、改去網路下載。改成 `find "$TESTENV/"`（跟第 54 行 ASM 那行同寫法）。
2. **當機留下的暫存檔**：fix-04 之後，存檔到一半被殺會在設定資料夾留下 `sessions-*.tmp`，沒人清。`SessionStore.load` 時刪掉同目錄的 `sessions-*.tmp`（刪不掉只記 log，不影響載入）。
3. **`SendLagReproTest` 隨機失敗**：40 ms 門檻在本機 WSL 負載高時常超過（實測 40.3～64 ms），讓完整測試隨機紅燈。門檻不改。改成最多 3 輪、每輪量 3 次，輪間停 200 ms，取全部的最小值比對；有一輪過了就不再量（2026-12-05 定案：電腦忙不亂紅，真的變慢 2 倍仍會紅）。

## 驗收
- `testenv` 是符號連結時，`--pure` 用本機 jar，不下載（log 沒有 curl）。
- 目錄裡先放兩個 `sessions-*.tmp`，`load` 後被刪掉，`sessions.json` 照常載入；有測試。
- `SendLagReproTest` 還是能抓到真的變慢（例如測試裡改成一定很慢時會失敗）。
- 完整測試＋`--pure` 通過。

## 邊界
- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`scripts/run-tests.sh`（只限那兩行 `find`）、`SessionStore.java`（只限 `load`）、`SendLagReproTest.java`（只限量測次數）、`tests/minechatlm/SessionStoreTest.java`（加暫存檔清理的測試）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +30 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
