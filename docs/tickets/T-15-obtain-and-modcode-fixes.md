# T-15 取得途徑與讀程式碼的小錯修正

- 優先級：P1　級別：正常　依賴：無

## 問題（實機回報＋程式碼確認）
1. **生物掉落被歸成 `other`**：`KbObtain.lootKind()` 用 `kind + "s/"` 比對路徑，`entity` 會變成 `entitys/`，但原版和模組都用 `entities/`。沒寫 `type` 的表就落到 `other`。
2. **`find_mod_class` 查 cooking_pot 時 `isMenu` 會崩**：用名字找 menu 的備援會把 `CookingPotScreen` 這類用戶端類別也當候選。`Class.forName` 在 dedicated server 載入用戶端類別時，NeoForge 會丟 `RuntimeException`（invalid dist），這個例外沒被 catch。
3. **不指定 method 時，`read_class_source` 只回傳 import**：`ModCodeFacts.truncate` 從檔頭開始截，預算全被 package／import 用光。結果 AI 拿到被截斷的程式碼還下了結論（實機例子：說盜獵附魔「必定失敗」）。
4. **`SendLagReproTest` 冷啟動不穩**：第一次跑 54 ms，超過 40 ms 預算；重跑都在 27 ms 左右。
5. **prompt**：AI 不太用 lunchtime_kb 工具，改用終端機 grep、寫 Python 翻 jar，還遇到 PowerShell 亂碼；程式碼截斷時仍下定論；最終回答寫了 `weapon.is(KNIVES)`、`isFail` 這類程式細節。

## 做什麼
1. `lootKind`：`entity` 要對到 `entities/`，其他類型的複數也一併確認，加測試。
2. `isMenu`：同時 catch `RuntimeException`，名字裡有 `.client.` 的候選直接略過。
3. `read_class_source` 不帶 method 時：先拿掉 package／import；仍超過預算時，回傳類別宣告加上欄位與方法簽名的大綱，並標示「指定 method 可讀完整方法」。邏輯放進 `ModCodeFacts` 純函式並加測試。
4. `SendLagReproTest`：計時前先暖機跑幾次，預算不變。
5. `SessionPrompt.evidencePolicy()` 加兩句：查資料先用 lunchtime_kb 工具，工具查不到才用終端機；程式碼被截斷或沒讀到關鍵方法時，不要下結論，照實說無法確認。

## 驗證
- 純 Java 測試全過，完整 `run-tests.sh` 全過，`compile.sh` 通過。
