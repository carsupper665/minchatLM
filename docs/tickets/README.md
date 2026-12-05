# Lunchtime AI 架構與品質改善 Tickets 總覽

> 依據：[docs/architecture-review.md](../architecture-review.md)（共 14 項審查發現：P0 × 3、P1 × 7、P2 × 4）
> 整理原則：依 **P0 → P1 → P2** 排定順序；每張 Ticket 皆附上行為保護測試（Characterization Tests）或問題重現測試（Repro Tests），堅持「簡單務實、不過度設計」。

> **注意**：下表是 T-01～T-08 那一批，路徑還是改名前的 `lunchtime/ai`；現在是 `src-server/minechatlm/`、`tests/minechatlm/`。T-09 之後各票看檔名即可，進度記在 `docs/autonomy-log.md`。
>
> 目前待做：[T-12a](./T-12a-loot-chance-and-conditions.md)、[T-12b](./T-12b-worldgen-routes.md)、[fix-01](./fix-01-ask-admission.md)、[fix-02 系列](./fix-02-player-concurrency.md)、[fix-03](./fix-03-image-worker.md)、[fix-04](./fix-04-atomic-session-save.md)。

## Ticket 總覽表

| 編號 | 標題 | 對應 REV | 優先級 | 分類 | 主要影響檔案 | 對應測試檔 | 建議執行順序 |
| :--- | :--- | :--- | :---: | :--- | :--- | :--- | :---: |
| [T-01](./T-01-ask-quota-and-concurrency.md) | 修正 `AskService` 圖片配額漏洞、副檔名硬編碼與 `QUEUE` 鎖競態 | REV-01、REV-02 | **P0** | 狀態管理與並行安全 | `src-server/lunchtime/ai/AskService.java` | [AskQuotaReproTest.java](../../tests/lunchtime/ai/AskQuotaReproTest.java)、[AiConfigAndWslTest.java](../../tests/lunchtime/ai/AiConfigAndWslTest.java) | 1 |
| [T-02](./T-02-kbgateway-thread-leak-and-sync.md) | 修復 `KbGateway` 執行緒池洩漏與 `KnowledgeBase` 重建競態 | REV-03 | **P0** | 資源管理與同步邊界 | `src-server/lunchtime/ai/KbGateway.java`、`KnowledgeBase.java`、`LocalBrain.java` | [KbGatewayTest.java](../../tests/lunchtime/ai/KbGatewayTest.java) | 2 |
| [T-03](./T-03-dedup-mcp-script-and-image-encoding.md) | 統一 `lunchtime-kb-mcp` 單一來源、移除重複 JPEG 壓縮死碼並反轉 `ImageFit` 常數依賴 | REV-04、REV-05、REV-14 | **P1** | 重複檔案與死碼清理 | `scripts/lunchtime-kb-mcp`、`src-server/.../Pictures.java`、`src-client/.../ClientImages.java`、`src-shared/.../ImageFit.java`、`AiC2S.java`、`compile.sh` | [McpScriptSyncTest.java](../../tests/lunchtime/ai/McpScriptSyncTest.java)、[ImageFitSelfTest.java](../../tests/lunchtime/ai/ImageFitSelfTest.java) | 3 |
| [T-04](./T-04-dead-code-cleanup.md) | 清理跨版本遺留死碼、廢棄類別（`PromptJson`）與恆假／重複分支 | REV-06、REV-12（部分） | **P1** | 死碼清理與整潔度 | `PromptJson.java`、`CliBackend.java`、`AskService.java`、`KnowledgeIndex.java`、`KnowledgeBase.java`、`CliResolver.java`、`AdvisorScreen.java`、`EmiAdapter.java` 等 14 檔 | [KnowledgeIndexTest.java](../../tests/lunchtime/ai/KnowledgeIndexTest.java) | 4 |
| [T-05](./T-05-cli-process-runner-and-stream-parser.md) | 抽出共用短命 CLI 限時執行器、合併 `PATH` 搜尋並收斂輸出解析器 | REV-09 | **P1** | 重用抽離與防卡死 | `CliBackend.java`、`CliResident.java`、`ModelCatalog.java`、`WslSupport.java`、`CliResolver.java`、`StreamEvents.java` | [StreamEventsTest.java](../../tests/lunchtime/ai/StreamEventsTest.java)、[AiConfigAndWslTest.java](../../tests/lunchtime/ai/AiConfigAndWslTest.java) | 5 |
| [T-06](./T-06-knowledge-index-split-and-cjk-tokenize.md) | 修正 CJK 全形標點黏詞 Bug、拆出 `KbExtractor` 並抽離共用的 JSON／截斷小工具 | REV-10、REV-11 | **P1** | 模組切分與工具重用 | `KnowledgeIndex.java`、`Tokens.java`、`ZhConv.java`、`ModelCatalog.java` 及 10+ 檔 | [TokenizePunctuationReproTest.java](../../tests/lunchtime/ai/TokenizePunctuationReproTest.java)、[KnowledgeIndexTest.java](../../tests/lunchtime/ai/KnowledgeIndexTest.java)、[ZhConvTest.java](../../tests/lunchtime/ai/text/ZhConvTest.java)、[TokensTest.java](../../tests/lunchtime/ai/TokensTest.java) | 6 |
| [T-07](./T-07-client-ui-decomposition.md) | 切分 `AdvisorScreen`、簡化 `SettingsView` 平行 `switch` 與統一設定預設值 | REV-07、REV-08、REV-12 | **P1/P2** | God Class 切分與 UI 簡化 | `AdvisorScreen.java`、`SettingsView.java`、`RecipePanel.java`、`UnifiedRecipeBook.java`、`EmiAdapter.java`、`JeiAdapter.java`、`ReiAdapter.java` | [AiConfigAndWslTest.java](../../tests/lunchtime/ai/AiConfigAndWslTest.java)、[AdvisorScreenThinkTest.java](../../tests/lunchtime/ai/client/AdvisorScreenThinkTest.java)、[UnifiedRecipeBookTest.java](../../tests/lunchtime/ai/client/recipe/UnifiedRecipeBookTest.java) | 7 |
| [T-08](./T-08-test-runner-and-pure-java-testability.md) | 補齊 `scripts/run-tests.sh` 漏跑測試、支援無 `testenv` 純 Java 模式並補齊結構邏輯測試 | REV-13、REV-14 | **P2** | 測試基礎設施與可測試性 | `scripts/run-tests.sh`、`compile.sh`、`scripts/compile.box.sh`、`src-server/lunchtime/ai/LunchtimeAi.java`（可選） | [StructureLogicTest.java](../../tests/lunchtime/ai/locate/StructureLogicTest.java) 及全套純 Java 測試 | 8 |

## 測試分類與執行說明

本批次新增的測試明確區分為兩類：
1. **行為保護測試（Characterization Tests）**：鎖定重構前後應保持一致的現行行為，現行程式碼即通過，已納入 [scripts/run-tests.sh](../../scripts/run-tests.sh)。
2. **問題重現測試（Repro Tests）**：刻意重現尚未修正的 Bug（修正前預期失敗 `exit 1`，修正後轉綠燈）：
   - `lunchtime.ai.TokenizePunctuationReproTest`（REV-11，已在本機實測重現失敗）
   - `lunchtime.ai.AskQuotaReproTest`（REV-01，依賴 `testenv`，待具備 `testenv` 環境執行）
   - `lunchtime.ai.KbGatewayTest`（REV-03，依賴 `testenv`，待具備 `testenv` 環境執行）

> 註：這 3 個重現測試在對應 Ticket 修正完成前**暫不放入** `scripts/run-tests.sh` 的預設必跑清單，以免在修 Bug 前造成整體回歸腳本紅燈；每張對應 Ticket 皆附有單獨執行指令，修復完成後請一併加入 `scripts/run-tests.sh`。
