# T-15 讀程式碼工具的兩個錯誤＋prompt 兩句

- 優先級：P1　級別：輕量　依賴：無　建議 worker：codex `gpt-6.2-sol`（medium）

## 問題（實機回報）
1. **`find_mod_class` 查 cooking_pot 時 `isMenu` 會崩**：用名字找 menu 的備援，把 `CookingPotScreen` 這種只在用戶端存在的類別也拿去 `Class.forName`。dedicated server 會丟 `RuntimeException`（invalid dist），沒被 catch。
2. **不指定 method 時，`read_class_source` 只回傳 import**：`ModCodeFacts.truncate` 從檔頭開始截，預算被 package／import 用光。AI 拿到截斷的程式碼還下了結論（例：說盜獵附魔「必定失敗」）。
3. **AI 不用知識庫工具**：改用終端機 grep、寫 Python 翻 jar，PowerShell 還亂碼；程式碼截斷時仍下定論。

## 做什麼
1. `isMenu`：名字含 `.client.` 的直接略過；catch 再加上 `RuntimeException`。
2. `read_class_source` 不帶 method 時：
   - 先拿掉 package／import，放得下就回傳全文。
   - 放不下就回傳**類別大綱**：類別宣告、欄位、方法簽名，並標示「指定 method 可讀完整方法」。
   - **大綱用 ASM 讀 class 檔產生**（`ModCode` 已經在用 ASM），或沿用既有的 `signatures()`。**不要手寫 Java 原始碼掃描器**（上一版寫了 70 行的手刻 tokenizer，太脆弱）。
3. `SessionPrompt.evidencePolicy()` 加兩句：查資料一律用 mine_chat_lm_kb 的工具，不要用終端機、不要自己寫程式翻 jar（之後的工具審核會直接擋掉終端機）；程式碼被截斷或沒讀到關鍵方法時，不要下結論，照實說無法確認。
4. 版本號 r40 → r41：`compile.sh`、`scripts/compile.box.sh`、`src-server/META-INF/neoforge.mods.toml`、`MineChatLm.VERSION`、`README.md`。

## 驗收
- 純 Java 測試：拿掉 import 的邏輯；大綱有欄位和方法、不超過預算（測試可以用 repo 裡任一已編譯的 class 檔當輸入）。
- 完整測試通過，`compile.sh` 產出 `mine-chat-lm-1.0.0-beta2.6r41.jar`。

## 邊界
- 可改：`src-server/minechatlm/ModCode.java`（只限 `isMenu` 和 `read` 不帶 method 的路徑）、`ModCodeFacts.java`、`SessionPrompt.java`（只限兩句）、`tests/minechatlm/ModCodeFactsTest.java`、版本號五處（只改版本字串）、`scripts/run-tests.sh`（只加測試）。
- 改動量 +80 行以內（不含測試）。不要 commit，我代為 commit。
