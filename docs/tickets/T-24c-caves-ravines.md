# T-24c 洞穴、峽谷

- 優先級：P3　級別：正常（難）　依賴：T-24b　worker：codex `gpt-6.2-sol` medium

## 做什麼
- **`locate_carver(kind, x?, z?, count?)`**：`kind` 為 `cave`、`ravine`（canyon）。依原版 carver 的機率與起點規則（`ConfiguredWorldCarver` 的 `probability`、起點高度）模擬哪些區塊會產生洞穴／峽谷起點，回最近的幾個起點座標與大概走向。
- 只回起點與機率條件，不模擬完整形狀；回傳標明「起點位置」。
- 放進 `StructureService` 同一套；MCP 腳本同步。

## 版本號
r50 → r51（五處）。

## 驗收
- 純 Java：carver 起點機率模擬的小範例測；放進 `--pure`。
- 完整測試通過；r51 jar。
- 實機（使用者測）：問最近的峽谷，跟 Seed Map 同種子對照。

## 邊界
- 可改：同 T-24b。改動量 +200 行以內（不含測試）。不要 commit。
