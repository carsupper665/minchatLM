# 自主推進紀錄（2026-11-30 起）

給使用者起來看的。每張票一段。

## T-19 測試腳本每次重新編譯（完成，commit 7732b1b）
- 使用者在場時完成，見對話。

## T-20 改名 Mine Chat LM＋prompt 通用化（完成，commit f39bff6）
- worker：codex `gpt-6.2-sol` medium。
- 自己決定：設定欄位名 `packName`；FAQ 範例用 `faq/README.txt`（不會被索引）；`docs/` 舊文件不改名。
- 我修的：`ConfigDir` 拿掉 worker 自己加的「舊資料夾與暫存路徑重疊」防護（票沒要求，約 8 行）。
- 四項審查：
  1. 品質：設定搬移照票（先刪殘留 tmp → 複製 → ATOMIC_MOVE；失敗刪 tmp、用舊資料夾；`synchronized`）。三處路徑都改用 `ConfigDir`。完整測試＋`--pure` 全過（沙盒外重跑）。
  2. 精簡：改名以外邏輯約 +120 行。`SessionPrompt` 讀 NeoForge 版本時有一段「獨立 classpath 測試」分支（模組沒命名時改讀 jar manifest），是為了測試能跑而放在正式程式裡，可接受但不漂亮。
  3. 邊界：`faq/` 空才寫 README；`packName` 空／有填都有測試；設定搬移四種情況有測試。
  4. 計畫一致性：grep `lunchtime|午餐` 只剩搬移要認的舊資料夾名。worker 額外改了 `authors` 為 `Mine Chat LM contributors`、測試裡的舊開發機路徑也被機械式改名（無作用，留著）。
- 清單外未改、留給你決定：`README-zh_tw.md`（2.5.0 時代的玩家說明，整份舊名）、`docs/TESTING.md` 提到已刪的整合包 FAQ。
- 留給你實機測：用舊的 `config/lunchtime-ai/` 開服，看 log 有「Migrated config」、設定沿用；AI 能呼叫 `mine_chat_lm_kb` 工具。
- 根目錄舊 jar（r38、r39 舊名）沒刪。

## T-15 讀程式碼工具兩個錯誤＋prompt 兩句（完成）
- worker：codex `gpt-6.2-sol` medium。
- 我修的兩處：
  1. `ModCode.read` 不帶 method 放不下時，worker 先清空參考清單算大綱預算、再把參考清單加回去，結果會超過上限（超出量＝參考清單大小）。改成參考清單留著直接算預算。
  2. `run-tests.sh` 找 ASM jar 用 `find "$TESTENV"`，`testenv` 是連結，`find` 不跟進去，完整測試 `ModCodeFactsTest` 找不到 ASM。改成 `"$TESTENV/"`。
- 四項審查：
  1. 品質：`isMenu` 跳過 `.client.` 並多 catch `RuntimeException`；不帶 method 先拿掉 package／import，放不下回 ASM 大綱（類別宣告、欄位、方法簽名，標示「指定 method 可讀完整方法」）。沒有手寫 tokenizer。完整＋`--pure` 全過。
  2. 精簡：+80 行內。ASM 不在時 `--pure` 下載到 /tmp，沿用既有 GSON 的同一種寫法。
  3. 邊界：大綱有逐 token 預算測試（1～100）；字串區塊裡的 `import` 不會被誤刪（有測試）。參考清單本身就超過上限時大綱為空（極端情況，可接受）。
  4. 計畫一致性：只動清單內的檔。
- 留給你實機測：dedicated server 問 cooking_pot 相關，不再崩；不指定 method 讀大類別會拿到大綱。

## T-18 滑鼠指著物品按 F7（進行中）
- 票改寫：新路徑、版號 r42。
- worker：票原本建議 Claude Sonnet 5.5（前端），但自主期間 Claude 額度不足，改用 codex `gpt-6.2-sol` medium。審查時加嚴看 UI 程式。

## 進度
- 目前：T-18 已派工（tmux `T-18`）。
- 下一張：T-14。
