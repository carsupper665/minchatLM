# fix-10 常駐 grok 答完幾十秒就自己掛掉

- 級別：正常　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。
- 來源：玩家回報（2026-12-06）：答完幾十秒常駐 grok 就掛，下一題要重開，比較慢。log 會出現 `resident CLI died player=...`（`CliResident.reapOnce`）。閒置回收是 15 分鐘，所以不是閒置回收。

## 做什麼
1. **先找原因**。從程式看可能的方向，逐一確認或排除，回報寫結論：
   - 我們這邊有沒有讀完 stdout／stderr？stderr 沒人讀、管線塞滿時子程序會卡死或被殺。
   - 有沒有在一輪結束後關掉 stdin、或對 process 呼叫 destroy（例如 cancel、timeout、handle close 的路徑在答完之後才觸發）？
   - fix-02e 之後 slot 以 handle 區分：舊 handle 的 close 會不會殺到剛答完的 slot？
   - grok 自己退出（看 exit code 和最後幾行 stderr）。
2. **讓下次看得到原因**：slot 判定 died 時，log 寫出 exit code、存活秒數、stderr 最後幾行（去掉敏感字）。
3. **修我們這邊造成的原因**。若確定是 grok 自己退出、我們無法避免，回報說明，並讓下一題重開時順利帶回 session（已有的 reload 路徑），不要多一次失敗。

## 驗收
- 有測試：用 mock 常駐 CLI 重現你找到的原因（例如大量寫 stderr、或答完被關 stdin），修之前會死、修之後答完 60 秒（測試裡可縮短時間）後同一個 process 還活著，第二題不重開。
- 有測試：process 真的自己退出時，log 有 exit code 和 stderr 尾巴，下一題能正常回答。
- 完整測試＋`--pure` 通過。

## 邊界
- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`，mock 在 `scripts/`。
- 可改：`CliResident.java`、`AcpClient.java`、`scripts/mock-grok`（或新增 mock）、新測試、`scripts/run-tests.sh`（只加測試）。不要改 `CliProvider.java`、`CliBackend.java`（別張票在改）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +100 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
