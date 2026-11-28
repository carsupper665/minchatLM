# T-08：補齊 `scripts/run-tests.sh` 漏跑測試、支援無 `testenv` 純 Java 模式並補齊結構邏輯測試

- **對應審查發現**：REV-13、REV-14
- **優先級**：**P2**（測試覆蓋與開發回饋速度）
- **分類**：測試基礎設施與可測試性
- **影響檔案**：
  - [scripts/run-tests.sh](../../scripts/run-tests.sh#L18-L98)
  - [compile.sh](../../compile.sh#L13-L106)
  - [scripts/compile.box.sh](../../scripts/compile.box.sh#L1-L78)
  - [LunchtimeAi.java](../../src-server/lunchtime/ai/LunchtimeAi.java#L11-L16)（可選：解耦 `LOGGER`）

---

## 問題摘要與現況證據

1. **`scripts/run-tests.sh` 漏跑半數既有測試（REV-13）**：
   - `scripts/run-tests.sh` 編譯了 `tests/` 下全部測試檔，卻只執行了 4 個（`CliParseTest`、`GrokArgvTest`、`WindowsDibTest`、`CliInvokeTest`），漏跑 `ImageFitTest`、`CliResidentTest`、`ItemNamesTest`、`SlashCommandsTest`。
   - `compile.sh`、`scripts/compile.box.sh`、`scripts/run-tests.sh` 三處重複撰寫 25 個 Jar 的 Classpath 探索邏輯，且 `scripts/compile.box.sh` 仍硬編碼舊版 `2.6.1`。
2. **純邏輯類別因綁定 `LunchtimeAi.LOGGER` 或 `AiC2S.MAX_CHUNK` 無法脫離 `testenv` 編譯（REV-14）**：
   - 許多核心純邏輯（`ZhConv`、`ItemNames`、`SlashCommands`、`WindowsDib`、`Tokens`、`KnowledgeIndex`、`StreamEvents`、`ImageFit`、`AiConfig`、`WslSupport`）本質上只需 JDK（或 JDK + Gson），卻因缺少獨立執行模式或間接引用 `LunchtimeAi`（帶 `@Mod` / NeoForge import）而必須整套 `testenv` 才能驗證。
   - `StructureTools` / `StructureCatalog` 的純計算邏輯（8 方位、維度正規化、主世界↔地獄座標換算、結構名稱折疊）原本完全缺乏單元測試。

---

## 設計原則（簡單務實／不過度設計）

- 不引入 Gradle / JUnit / Mockito 等外部測試框架，維持專案原本零框架 `public static void main` 測試執行器風格。
- 本次已先於 [scripts/run-tests.sh](../../scripts/run-tests.sh) 補齊既有漏跑測試與本次新增的行為保護測試；後續可再補上 `--pure` 模式與（可選的）`AiLog.LOGGER` 解耦。

---

## 建議修改方向

1. **測試執行器補齊（已於本次先行更新 `scripts/run-tests.sh`）**：
   - 納入既有的 `ImageFitTest`、`CliResidentTest`、`ItemNamesTest`、`SlashCommandsTest`。
   - 納入本次新增的行為保護測試：`ZhConvTest`、`TokensTest`、`KnowledgeIndexTest`、`StreamEventsTest`、`McpScriptSyncTest`、`ImageFitSelfTest`、`AiConfigAndWslTest`、`StructureLogicTest`、`UnifiedRecipeBookTest`、`AdvisorScreenThinkTest`。
2. **支援無 `testenv` 的純 Java 快速模式**：
   - 在 `scripts/run-tests.sh` 增加 `--pure` 參數（或於找不到 `testenv` 時提示可用 `--pure`），僅需本機 JDK（與可選的 `gson.jar`）即可編譯執行所有純 Java 測試。
3. **（可選）解耦 `LunchtimeAi.LOGGER` 並清理 `compile.box.sh`**：
   - 若要讓 `AiConfig`、`WslSupport`、`CliBackend`、`AcpClient` 等在無 NeoForge 環境也能單獨編譯，可將 `LOGGER` 抽至不帶 `@Mod` 的極小類別（例如 `AiLog.LOGGER`）。
   - 更新或移除過時的 `scripts/compile.box.sh`（硬編碼 `2.6.1`），並視需要抽出一份共用的 `scripts/_classpath.sh` 供 `compile.sh` 與 `run-tests.sh` `source`。

---

## 驗收標準（Acceptance Criteria）

- [ ] 執行 `./scripts/run-tests.sh` 會完整執行所有既有與新增的行為保護測試，不再漏跑 `ImageFitTest`、`CliResidentTest`、`ItemNamesTest`、`SlashCommandsTest`。
- [ ] 在沒有 `testenv` 的環境下，透過純 Java 模式仍可執行 `ZhConvTest`、`ItemNamesTest`、`SlashCommandsTest`、`WindowsDibTest`、`McpScriptSyncTest`（搭配 Gson 可再跑 `TokensTest`、`KnowledgeIndexTest`、`StreamEventsTest`；完成 T-03 後還可直接跑 `ImageFitSelfTest`）。
- [ ] `StructureLogicTest` 在 `testenv` 環境下全數通過。
- [ ] `scripts/compile.box.sh` 不再殘留過時的 `2.6.1` 版本號或重複過期設定。

---

## 對應測試說明

- **行為保護測試**：[StructureLogicTest.java](../../tests/lunchtime/ai/locate/StructureLogicTest.java)
  - 鎖定 `StructureTools.direction`（8 方位 + `"就在這裡"`）、`normDim`（繁簡維度名稱）、`scale`（主世界↔地獄 `0.125` / `8.0`）、`StructureCatalog.norm`（繁簡折疊與 `蹟==跡`）與 `prettify`。
  - **本機驗證狀態**：因 `StructureTools` / `StructureCatalog` 類別含 `net.minecraft.*` import 且本機缺少 `testenv`，**尚未實際編譯執行**；已核對全部 package-private 方法簽名。
- **純 Java 測試套件**：`ZhConvTest`、`TokensTest`、`KnowledgeIndexTest`、`StreamEventsTest`、`McpScriptSyncTest`、`ImageFitSelfTest`、`AiConfigAndWslTest` 與既有 `SlashCommandsTest`、`ItemNamesTest`、`WindowsDibTest` 皆已於本機透過 Windows JDK 25（`--release 21`）實際驗證。
