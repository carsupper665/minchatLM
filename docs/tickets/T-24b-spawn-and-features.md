# T-24b 世界出生點＋地物（地牢、晶洞、化石、沙漠水井、熔岩池、礦脈）

- 優先級：P2　級別：正常（偏難）　依賴：T-24a　worker：codex `gpt-6.2-sol` medium
- 背景：見 `docs/gap-seed-map.md`。

## 做什麼
1. **`world_spawn()`**：伺服器模式讀伺服器的出生點；本地模式依原版出生點演算法在種子重建的世界算（API 與演算法用 javap／原版程式確認），標明「推算值」。
2. **`locate_feature(feature, x?, z?, count?, radius?)`**：依地物的放置規則（`PlacedFeature` 的放置修飾：次數、機率、高度、生態域過濾）模擬它會落在哪些區塊，回最近的幾個。
   - 支援：地牢（`monster_room`）、紫水晶晶洞（`amethyst_geode`）、化石（`fossil_upper`／`fossil_lower`）、沙漠水井（`desert_well`）、熔岩池（`lake_lava_*`）、礦脈（`ore_vein` 是雜訊產生的，回某範圍內銅／鐵礦脈的位置）。也接受模組的 placed feature id。
   - 名稱可用中文（語系表反查）或 id。
   - 只模擬放置，不真的生成方塊；回傳標明「可能不存在」（例如地牢被洞穴挖掉、晶洞被地形切掉，Seed Map 也這樣註明）。
   - 需要地形高度的修飾（例如 heightmap）用 `ShadowWorld` 的地形取樣；做不到的修飾要回報，不要猜。
3. 放進 `StructureService` 同一套，時間上限沿用。MCP 腳本同步。

## 版本號
r49 → r50（五處）。

## 驗收
- 純 Java：放置修飾的模擬（次數、機率、高度範圍）用小範例測；放進 `--pure`。
- 完整測試通過；`compile.sh` 產出 r50 jar。
- 實機（使用者測）：問出生點、最近的地牢／晶洞／沙漠水井，跟 Seed Map 同種子對照（允許少數 Seed Map 也標示可能不存在的差異）。

## 邊界
- 可改：同 T-24a 的 `locate/` 範圍、`KbTools.java`（只限接新工具）、`scripts/mine-chat-lm-kb-mcp`（只限新工具）、新測試、`scripts/run-tests.sh`、版本號五處。
- 改動量 +300 行以內（不含測試）。超過先停下來說明。不要 commit。
