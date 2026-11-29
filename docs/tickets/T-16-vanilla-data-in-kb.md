# T-16 知識庫收進原版與 NeoForge 資料

- 優先級：P1　級別：正常　依賴：無　建議 worker：codex `gpt-6.2-sol`（medium）
- 建議順序：在 T-12c、T-17 之前（交易快照與通用工具要用原版物品與這裡的讀檔介面）
- worker：codex `gpt-6.2-sol` medium

## 問題
`KnowledgeBase` 只掃 `mods/` 資料夾的 jar。KB 裡 `minecraft:*` 只有 222 個（都是模組配方或 tag 順帶提到的），鑽石、麵包、腐肉、生鐵都查不到，原版的配方、掉落、tag 完全問不到。AI 也因此開終端機翻 jar、憑記憶講原版名稱。

## 原版資料在哪
- NeoForge 1.21.1 的原版 data／assets 在 `libraries/net/minecraft/client/<ver>/client-<ver>-extra.jar`（dedicated server 是 `server-<ver>-extra.jar`），裡面有 `data/minecraft/**` 和 `assets/minecraft/lang/en_us.json`。`-srg.jar`、`-slim.jar` 裡沒有資料。
- libraries 不一定在遊戲目錄裡（CurseForge 放在啟動器資料夾），不要猜路徑。在執行期用 classloader 找一個一定存在的資源（例如 `data/minecraft/loot_table/blocks/stone.json`），從它定位所屬的 jar 或 NIO 根目錄。
- NeoForge jar（`neoforge-<ver>-universal.jar`）裡有 `data/c/tags/**`（`c:` 共用標籤）與 NeoForge 自己的資料，也要收。用同樣的方法定位：挑一個只在 NeoForge jar 裡的資源（用 `jar tf` 查證，不要猜）。
- 原版 `zh_tw` 不在 jar 裡，在啟動器的 assets（`assets/indexes/<index>.json` 對到 `assets/objects/<hash 前兩碼>/<hash>`）。**找得到就讀，找不到退回 `en_us`**；不能把 Mojang 語系檔打包進 mod。assets 路徑的取得方式（例如啟動參數 `--assetsDir`／`--assetIndex`）worker 要查證；dedicated server 通常沒有，照常用 `en_us`。

## 做什麼
1. 找到原版來源，餵進**既有**的抽取流程（配方、tag、loot、lang），不另寫解析。
2. `KbExtractor` 目前用 `ZipFile` 讀 jar；原版來源可能是 NIO 路徑（union filesystem），抽出一層最小的讀檔介面，jar 和路徑共用。
3. 模組指紋要算進原版來源，但**用便宜的方式**（例如 jar 路徑、大小、修改時間，或 Minecraft 版本字串），不要每次啟動都讀完全部內容算 SHA-256（上一版這樣做）。
4. 原版物品的模組顯示名為 Minecraft；NeoForge 來源為 NeoForge。
5. 找不到原版或 NeoForge 來源時記一行 warn，照常只用 mods 建索引。
6. 版本號 r43 → r44：`compile.sh`、`scripts/compile.box.sh`、`src-server/META-INF/neoforge.mods.toml`、`MineChatLm.VERSION`、`README.md`。

## 驗收
- 純 Java：用 testenv 的 `client-1.21.1-20240808.144430-extra.jar`（`~/lunchtime/testenv/client/libraries/net/minecraft/client/1.21.1-20240808.144430/`）測：
  - `minecraft:*` 物品數接近原版總數（1300 個以上）；
  - `minecraft:diamond`、`minecraft:bread` 查得到，麵包有配方；
  - `minecraft:diamond` 的 loot 來源有 `minecraft:blocks/diamond_ore`。
  - 加上 testenv 的 NeoForge universal jar：`#c:ingots` 之類的 `c:` 標籤查得到。
  - zh_tw：用暫存資料夾做一份假的 assets index＋objects（只放一個 zh_tw 檔），名稱讀到中文；沒有 assets 時退回 en_us。
  - jar 不存在時測試自動略過；另寫一個小範例測試放進 `--pure`。
- 實機（你測）：進遊戲後 log 有「KB Minecraft data」那行，問鑽石怎麼拿查得到。

## 邊界
- 路徑都在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`。
- 可改：`KnowledgeBase.java`、`KnowledgeIndex.java`（只限 load 入口）、`KbExtractor.java`、`KbFacts.java`（只限 Minecraft 顯示名）、新的讀檔介面類別、`tests/minechatlm/` 新測試、`scripts/run-tests.sh`、版本號五處（只改版本字串）。
- 改動量 +250 行以內（不含測試）。不要 commit，我代為 commit。
