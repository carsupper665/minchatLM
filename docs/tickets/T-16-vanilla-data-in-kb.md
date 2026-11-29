# T-16 知識庫收進原版資料

- 優先級：P1　級別：重型　依賴：無

## 問題
`KnowledgeBase` 只掃 `mods/` 資料夾的 jar，原版資料不在裡面。KB 裡 `minecraft:*` 只有 222 個（都是模組配方或 tag 順帶提到的），鑽石、麵包、腐肉、生鐵都查不到。原版的配方、掉落、礦物生成、tag 完全問不到，T-12 的取得途徑對原版物品也就沒用。
實機也看到 AI 因此改用終端機翻 jar、憑記憶講原版附魔名稱。

## 原版資料在哪
- NeoForge 1.21.1 的原版 data／assets 在 `libraries/net/minecraft/client/<ver>/client-<ver>-extra.jar`（dedicated server 是 `.../server/<ver>/server-<ver>-extra.jar`）。裡面有 `data/minecraft/**`（1183 個 loot table、42 個 enchantment、配方、tag、worldgen）和 `assets/minecraft/lang/en_us.json`。`-srg.jar`／`-slim.jar` 裡沒有資料。
- libraries 不一定在遊戲目錄底下（CurseForge 放在啟動器自己的資料夾），所以不要硬猜路徑。建議在執行期用 classloader 找一個一定存在的資源（例如 `data/minecraft/loot_table/blocks/stone.json`），從 URL 取得所屬的 jar 或 NIO 檔案系統根目錄，再走訪。
- 原版 `zh_tw` 不在 jar 裡，在啟動器的 assets 物件庫（`assets/indexes/<index>.json` 對應 hash）。能可靠找到就讀；找不到就只用 `en_us`，不要硬做。

## 做什麼
1. 找到原版資料來源後，把它當成一個來源餵進現有的抽取流程（配方、tag、loot、lang，以及 T-12 的 obtain／worldgen），不要另寫一套解析。
2. `KbExtractor` 目前用 `ZipFile` 讀 jar；如果原版來源是 NIO 路徑（union filesystem），就抽出一層最小的「讀檔來源」介面，讓 jar 和路徑都能用。
3. 模組指紋（`fingerprint`）要把原版來源算進去。
4. 物品的模組顯示名，原版顯示為 Minecraft。

## 驗收
- 純 Java：用 testenv 的 `client-1.21.1-20240808.144430-extra.jar`（`~/lunchtime/testenv/client/libraries/net/minecraft/client/1.21.1-20240808.144430/`）實測：`minecraft:diamond` 查得到，obtain 有鑽石礦（含絲綢之觸／時運條件）；`minecraft:rotten_flesh` 有殭屍掉落（kind=entity）；`minecraft:bread` 有配方。jar 不存在時測試要自動略過。
- `minecraft:*` 物品數量要接近原版物品總數（1.21.1 約 1300 個以上）。
