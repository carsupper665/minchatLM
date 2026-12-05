# T-12c 村民與流浪商人交易

> **已完成**（見 `docs/autonomy-log.md`）。下面的 r44→r45 是當時的版本號，現在不適用。

- 優先級：P2　級別：正常　依賴：T-16（用原版物品驗收）　worker：codex `gpt-6.2-sol` medium

## 做什麼
- server 啟動後，從生效的交易表（`VillagerTrades.TRADES`、流浪商人交易池，含其他模組透過 NeoForge 事件加進去的）建立一份交易快照：職業、等級、價格樣本、換得物品。停服時清掉。
- `get_item` 的取得途徑（`KbTools.obtainArr`）合併這份快照，沿用既有欄位格式：`kind` 為 `trade`，`source` 為職業 id（流浪商人為 `wandering_trader`），另加 `level`、`price`（樣本）、`sample: true`。
- 版本號 r44 → r45：`compile.sh`、`scripts/compile.box.sh`、`src-server/META-INF/neoforge.mods.toml`、`MineChatLm.VERSION`、`README.md`。

## 上一版的問題（這次要避免）
- 取樣在 **server 主執行緒**逐一呼叫每個交易的 `getOffer`。原版藏寶圖交易會搜尋結構，上一版用類別名跳過，但其他模組的類似交易仍可能卡住啟動。這次要：
  - 取樣不在 server 主執行緒做：開服後丟一條背景 daemon 執行緒，做完一次把整份快照換上去（沒做完前 obtain 就不含交易）；
  - 用 `getOffer` 前先排除已知會搜尋結構的類型；
  - 整體取樣有時間上限（例如 2 秒），超過就停，記 log，已取得的照樣用；
  - 任何單一交易例外都不能影響啟動。
- 不要用混淆名（例如 `C_1133_`）比對類別，1.21 執行期是 Mojang 名稱。

## 不做什麼
- 不保證列出所有隨機結果（例如隨機附魔書），只列樣本，並在輸出標示「樣本」。

## 驗收
- `compile.sh` 產出 `mine-chat-lm-1.0.0-beta2.6r45.jar`、完整測試通過。
- 純 Java 測試（放進 `--pure`）：快照合併進 obtain 的格式、時間上限到了會停、單一交易丟例外不影響其他。
- 實機（你測）：問綠寶石或某個村民會賣的東西，取得途徑有交易；伺服器啟動時間沒有明顯變長（log 會印取樣花了多久）。

## 邊界
- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：新的交易快照類別、`ServerEvents.java`（只限掛啟動／停止）、`KbTools.java`（只限把交易併進 obtain）、新測試、`scripts/run-tests.sh`（只加測試）、版本號五處（只改版本字串）。
- 改動量 +120 行以內（不含測試）。不要 commit，我代為 commit。
