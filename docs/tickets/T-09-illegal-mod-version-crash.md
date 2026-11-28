# T-09 mod 版本號 `v1.0.0-beta2.6r4` 不合法，遊戲啟動即崩潰

- 優先級：**P0**（實機無法開遊戲）
- 來源：commit `444d156` / `a6f372a`（grok）把版本改成 `v1.0.0-beta2.6r4`

## 症狀

實機（Modrinth、NeoForge 21.1 / fml_loader 4.0.45）開遊戲，mod 載入失敗：

```
File mods\lunchtime-ai-v1.0.0-beta2.6r4.jar is not a valid mod file
InvalidModFileException: Illegal version number specified v1.0.0-beta2.6r4
```

裝了 carpet 時，錯誤會被蓋掉：mod 載入失敗後，carpet 的 mixin 在 `CarpetSettings.<clinit>` 找不到自己的 mod container（`Optional.orElseThrow`），
所以 crash report 只看得到 carpet 的錯，看不到 lunchtime。

## 根因

`src-server/META-INF/neoforge.mods.toml` 的 `version` 必須是 Maven 格式、以數字開頭。`v` 開頭不合法，
NeoForge 在掃描 mod 階段（`ModInfo.<init>`）直接拒絕這個 jar。

## 修法（最小）

- `neoforge.mods.toml`：`version="1.0.0-beta2.6r4"`（拿掉 `v`）
- `LunchtimeAi.VERSION` 同步改成 `1.0.0-beta2.6r4`，兩處保持一致
- jar 檔名、README 的 `v1.0.0-beta2.6r4` 是給人看的名字，不影響載入，不改

## 防回歸

新增純 Java 測試 `tests/lunchtime/ai/ModVersionTest.java`：讀 `neoforge.mods.toml`，檢查 `version` 以數字開頭，
且和 `LunchtimeAi.VERSION` 相同；加進 `scripts/run-tests.sh`。

## 驗收

- 測試通過
- 實機：新 jar 放進 mods，carpet 開著也能進主選單
