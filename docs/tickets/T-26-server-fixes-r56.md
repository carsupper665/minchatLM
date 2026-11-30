# T-26 伺服器端修正（r56 實測 issue）

- 優先級：P0（codex 起不來）　級別：正常　依賴：無　建議 worker：GPT `gpt-6.2-sol`，思考 medium
- 來源 issue：#2、#4、#5、#6、#7、#9（部分）
- 版本號：票內不改，主控合併驗收時統一升（使用者 2026-11-30 改定，取代 Q25）。

## 做什麼

### 1. codex 起不來（#2）
- `approval_policy` 從 `"untrusted"` 改成 `"on-request"`，`sandbox_mode` 維持 `"read-only"`。
- `CodexAppServerTest.contract()`（約 178 行）自己寫死啟動參數，所以沒抓到。把 codex 的基本啟動參數抽成 `CodexAppServer.java` 裡的純 Java static 方法，`CliResident.argv` 與 `contract()` 都呼叫它。不能讓測試直接呼叫 `CliResident`：`--pure` 只編 `CodexAppServer.java`，`CliResident` 牽到 NeoForge 會編不過。

### 2. 常駐 grok 讀不到 skill（#4）
- `CliResident.open` 的 ProcessBuilder 補 `GROK_FOLDER_TRUST=0`，WSL 時補 `WSLENV`。寫法與 `CliBackend.java:532-539` 相同，抽成一個共用 static 方法，兩邊都呼叫它。

### 3. 開服 log（#5）
- `ConfigDir.java`、`TradeSnapshot.java`、`ToolPolicy.java` 的 `System.getLogger` 改用 slf4j（`LoggerFactory.getLogger`），才會進 `latest.log`。三個都在 `--pure` 清單裡，`run-tests.sh` 的 pure classpath 補 slf4j-api。
- `KnowledgeBase.java:96`：改印 69 行已算好的 `builtinSources.minecraft()`、`builtinSources.neoForge()`。

### 4. 載入失敗的錯誤要記下來
- `RecipeAdapters.construct`（約 77 行）：把例外本身傳給 logger（有完整 stack trace），不要只傳 `t.toString()`。

### 5. `compile.sh` 少了 EMI／JEI／REI 就編不過（#9）
- 找不到 EMI jar：不編 `recipe/EmiAdapter.java`；找不到 JEI jar：不編 `recipe/JeiAdapter.java`、`recipe/JeiPluginBridge.java`；找不到 REI jar：不編 `recipe/ReiAdapter.java`。各印一行警告（哪個整合沒編進去）。
- `scripts/compile.box.sh` 只是轉呼叫 `compile.sh`，不用改。
- `README.md` 與 `docs/TESTING.md` 的「選用」說明補一句：少了它們，編出來的 jar 沒有那一家的整合。

### 6. `resolve_tag` 帶 `#` 會報錯（#9）
- 在純 Java 的 `KbLookup.registryId`（17-21 行）開頭去掉 `#`，`KbTools.resolveTag` 已經經過它就不用另外改；若 `resolveTag` 沒經過它，改成經過它。

### 7. `world_info` 溫度不對（#9）
- `locate/BiomeTools.java:91` 的 `temperature` 改成生態域本身的溫度（`Biome` 的 base temperature），不是氣候噪聲值。其他噪聲欄位不動。

### 8. 鑽石被判成同名歧義（#6）
- `KnowledgeIndex.langKeyToId`（177-188 行）：`rest` 裡有第二個 `.`（`rest.indexOf('.', dot + 1) >= 0`）就回 `null`。原版的物品／方塊／流體／實體 key 只有 `prefix.<ns>.<name>` 兩段，多一段的都是說明或提示文字。拿掉原本把 `.` 換成 `_` 的轉換。
- 不改提示語。

### 9. 地牢預測幾乎全錯（#7）
- 原因：`FeatureTools` 只回傳 placement 算出的「嘗試位置」，沒跑地物本身的檢查。
- 改法：每個候選點呼叫原版地物的 `place()`，只回傳成功的點。不新增類別，擴充現有的：
  - 世界介面：擴充 `FeatureTools.samplingLevel`（約 146-158 行）現有的 Proxy。讀方塊用 `ShadowWorld.column()`（185 行），同一區塊內的 `NoiseColumn` 用 map 快取；`method.isDefault()` 時用 `InvocationHandler.invokeDefault` 走介面預設實作。
  - 寫入相關方法不能丟例外：`setBlock` 回 `true`（並丟棄）、`getBlockEntity` 回 `null`、`markPosForPostProcessing` 不做事、`getBlockTicks`／`getFluidTicks`／`scheduleTick` 回空的實作或不做事。實際要哪些，用地牢、晶洞、沙漠水井跑一次就知道。
  - **亂數順序**：原版是「抽一個點 → 立刻跑 `place()` → 再抽下一個點」，`place()` 失敗也會消耗亂數。所以 `FeatureTools.java:98-103` 不能先 `.toList()` 抽完全部再跑，要改成邊抽邊跑，`place()` 用同一個 `random`。
  - `place()` 丟 `UnsupportedOperationException`（例如本地模式的化石需要伺服器的結構資料）：退回現在的做法，回傳嘗試位置，並在該筆標註「未驗證」。
- 這個檢查套用到所有走 `FeatureTools` 的地物。
- 工具說明補一句已知限制：雕刻洞穴與較早生成的地物不在 `getBaseColumn` 裡，結果不是百分之百。

### 10. 洞穴有點在天空（#7）
- `CarverTools` 的 `starts` 回呼（約 79-83 行）收進 `hits` 之前，用 `world.baseBlock(d, start.pos()).isAir()` 判斷，是空氣就略過、繼續搜尋。不能等最後才濾：63 行收滿 `count` 個就會提早結束迴圈，最後才濾可能剩 0 筆。

## 不做什麼
- 不下載或打包原版中文語言檔、不改提示語。
- 不讀存檔裡的區塊。
- 不改 grok 的 `yoloMode`（T-28）。
- 不改版本號。

## 驗收
- `compile.sh` 編得過；`scripts/run-tests.sh` 完整測試與 `--pure` 全過。
- 把 xei-jars 與 EMI jar 移開，`compile.sh` 仍編得過，並印出警告。
- `MINE_CHAT_LM_CONTRACT=1` 跑真 codex，`CodexAppServerTest` 通過。
- 純 Java（`--pure`）：`KbLookupTest` 帶 `#` 與不帶 `#` 結果相同；說明文字 key 回 `null`，兩段式 key 照舊。
- 需 TESTENV 的測試（`StructureLogicTest`）：`world_info` 在櫻花樹林回 0.5。
- 地牢：種子 `20261130`，用 issue #7 的查詢重跑，回傳的點不在半空中；在已探索區域抽 5 個點確認有生怪磚，回報命中幾個。晶洞、沙漠水井的結果仍然正確。
- 實機（使用者測）：開服 `latest.log` 有 Migrated config、Trade sampling、KB 路徑三行；codex 能問答；grok 的 `inspect` 看得到 `mine-chat-lm-research`。

## 邊界
- 可改：`CliResident.java`、`CodexAppServer.java`（只限抽啟動參數）、`CliBackend.java`（只限抽 grok 環境變數）、`ConfigDir.java`、`TradeSnapshot.java`、`ToolPolicy.java`（只限 logger）、`KnowledgeBase.java`（只限 96 行的 log）、`client/recipe/RecipeAdapters.java`（只限 log）、`compile.sh`、`README.md`、`docs/TESTING.md`（只限選用說明）、`KbLookup.java`、`KbTools.java`（只限 resolve_tag 接到 `registryId`）、`locate/BiomeTools.java`、`KnowledgeIndex.java`（只限 langKeyToId）、`locate/FeatureTools.java`、`locate/FeaturePlacement.java`、`locate/CarverTools.java`、相關測試、`scripts/run-tests.sh`。
- 改動合計 +200 行以內（不含測試）。超過先停下來說明。
- 禁止順手重構、禁止改清單外的行為。不要 commit。
