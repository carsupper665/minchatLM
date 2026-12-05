# fix-03 將完整圖片的合併移出遊戲主執行緒

- 級別：正常　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。

修復順序 3/4，對應架構審查第 4 項。沿用 fix-02 的派工路徑。

## 現象

[AiDispatch](../../src-server/minechatlm/AiDispatch.java) 在伺服器 tick 或本機 render 執行緒呼叫 Assembly.concat()，對每張圖片配置完整陣列並逐段複製。現在只有後續壓縮與存檔在背景執行。

## 改動範圍

- [ImageInbox](../../src-server/minechatlm/ImageInbox.java) 提供完整分段的所有權移交。主執行緒只核對圖片數量、槽位與完整性，將完整分段從 inbox 取走；避免排隊期間其他封包修改已移交內容。
- AiDispatch 將分段交給 AskService；在 worker 上按序合併後沿用 Pictures.compressAndSave。核對 AskService.RawImage 既有呼叫者與 AskQuotaReproTest，維持配額、MIME 及檔名行為。封包格式維持相容。

## 驗收

- [ ] 本機與伺服器模式各送一筆多圖提問，確認完整影像配置、複製及壓縮都在 worker，接收端不再呼叫 concat()。
- [ ] 分段亂序、重複、缺段及多槽位都能正確處理；成功案例的位元組順序與圖序一致，失敗有原請求 ID。
- [ ] 配額拒收、缺段及關服丟棄排隊工作後，inbox 與佇列能釋放其持有的影像。

## 邊界

- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`AiDispatch.java`、`ImageInbox.java`、`AskService.java`（只限 `RawImage` 與合併位置）、`tests/minechatlm/AskQuotaReproTest.java`、新測試、`scripts/run-tests.sh`（只加測試）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +120 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
