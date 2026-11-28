# T-04：清理跨版本遺留死碼、廢棄類別（`PromptJson`）與恆假／重複分支

- **對應審查發現**：REV-06、REV-12（部分）
- **優先級**：**P1**（降低認知負擔、消除廢棄路徑）
- **分類**：死碼清理
- **影響檔案**：
  - [PromptJson.java](../../src-server/lunchtime/ai/PromptJson.java#L1-L74)（整檔移除）
  - [CliBackend.java](../../src-server/lunchtime/ai/CliBackend.java#L432-L448)
  - [AskService.java](../../src-server/lunchtime/ai/AskService.java#L485-L486)
  - [KnowledgeIndex.java](../../src-server/lunchtime/ai/KnowledgeIndex.java#L112-L136)（及第 227、526–583 行）
  - [KnowledgeBase.java](../../src-server/lunchtime/ai/KnowledgeBase.java#L18-L20)（及第 75–93 行）
  - [SessionPrompt.java](../../src-server/lunchtime/ai/SessionPrompt.java#L291-L297)
  - [CliResolver.java](../../src-server/lunchtime/ai/CliResolver.java#L17-L23)（及第 50–53 行）
  - [CliResident.java](../../src-server/lunchtime/ai/CliResident.java#L73)
  - [AiNetwork.java](../../src-server/lunchtime/ai/net/AiNetwork.java#L61-L65)
  - [AdvisorScreen.java](../../src-client/lunchtime/ai/client/AdvisorScreen.java#L36)（及第 428–430、783、1058–1061、1095、1255–1276、1388–1400 行）
  - [ClientState.java](../../src-client/lunchtime/ai/client/ClientState.java#L16)（及第 170–171 行）
  - [EmiAdapter.java](../../src-client/lunchtime/ai/client/recipe/EmiAdapter.java#L455-L495)（及第 524–526、559–598 行）
  - [SettingsView.java](../../src-client/lunchtime/ai/client/SettingsView.java#L765-L768)（及第 1148–1150 行）
  - [KnowledgeEval.java](../../tests/lunchtime/ai/KnowledgeEval.java#L67-L78)

---

## 問題摘要與現況證據

快速迭代過程中留下了大量零呼叫者或永遠不會執行的程式碼：
- **廢棄類別與方法**：`PromptJson`、`CliBackend.buildGrokJson`、`KnowledgeBase.ItemInfo` / `retrieve` / `retrieveMeasured` / `retrieveDelta` / `tokenize`、`SessionPrompt.stillRelevantKb`、`CliResolver.DEFAULT_ASK` / `DEFAULT_COMPACT` / `resolve(AiConfig)`、`CliResident.SUPPORT`、`AiNetwork.estimate` 與 10 個未使用 imports、`EmiAdapter` 約 85 行未呼叫的反射與 Widget 解析方法、`ClientState.Msg.localSample` / `ensureSampleIfEmpty`、`AdvisorScreen` 多處未使用方法與重複的 `HIT_TAB_CHAT` 判斷（第 1255–1276 行永遠走不到）。
- **恆假與空邏輯**：`AskService` 第 485 行 `boolean prefetch = "mock".equalsIgnoreCase(kind) ? false : false;`、`KnowledgeIndex` 第 136 行 `out.removeIf(... && false)` 與未使用陣列 `chunkDf` / `statsReady`、`SettingsView` 第 765–768 行只有 `continue` 的空迴圈、`KnowledgeEval` 第 67–78 行重複貼上兩次的 `if (c.expectMiss)`。

---

## 設計原則（簡單務實／不過度設計）

- **純刪除重構**：只刪確認無副作用、無外部呼叫的死碼；不趁機更動功能行為。
- 針對 `AiConfig.maxImageDimension` / `maxPromptJsonChars` 等舊設定欄位，保留 JSON 欄位以維持既有 `config.json` 向下相容，僅在 UI（`SettingsView`）決定是否隱藏停用項目。
- 刪除 `PromptJson` / `CliBackend.buildGrokJson` 時，同步更新或移除 `GrokArgvTest` / `CliParseTest` 中只測該廢棄路徑的片段。

---

## 建議修改方向

1. 依上述清單逐檔刪除未使用欄位、方法、空迴圈、多餘 imports 與 `PromptJson.java`。
2. 清理 `KnowledgeIndex.collisionsFor` 第 136 行恆假 `out.removeIf(... && false)`，保留第 137–139 行實際生效的跨模組過濾迴圈。
3. 移除 `KnowledgeIndex.retrieveLegacy` / `scoreTextLegacy`（若 `KnowledgeEval` 仍需舊基準可移至測試內或一併簡化 `KnowledgeEval` 重複的 `expectMiss` 區塊）。
4. 執行完整編譯與測試，確認無任何殘留參考。

---

## 驗收標準（Acceptance Criteria）

- [ ] REV-06 列出的 14 項死碼均已移除或整理完成，且專案可乾淨編譯（無 unused / broken reference）。
- [ ] `KnowledgeIndex.collisionsFor` 行為不變（只回傳跨模組同名衝突，不含同模組或自己）。
- [ ] `KnowledgeIndexTest`、`CliParseTest`、`GrokArgvTest` 及 `scripts/run-tests.sh` 全部通過。

---

## 對應測試說明

- **行為保護測試**：[KnowledgeIndexTest.java](../../tests/lunchtime/ai/KnowledgeIndexTest.java)
  - 鎖定 `collisionsFor`（跨模組同名、排除同模組與自己、中英文雙向衝突）、`isAmbiguous`、`allCollisionGroups`、`recipeIdOf`、`normName`、`dropStop`、`tokenize` 與 `mergeSyncedRecipes`。
  - **本機驗證狀態**：已使用 Windows JDK 25 + Gson 2.10.1 **實際編譯並執行通過**。
