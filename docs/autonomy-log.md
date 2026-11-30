# 自主推進紀錄（2026-11-30 起）

給使用者起來看的。每張票一段。

## T-19 測試腳本每次重新編譯（完成，commit 7732b1b）
- 使用者在場時完成，見對話。

## T-20 改名 Mine Chat LM＋prompt 通用化（完成，commit f39bff6）
- worker：codex `gpt-6.2-sol` medium。
- 自己決定：設定欄位名 `packName`；FAQ 範例用 `faq/README.txt`（不會被索引）；`docs/` 舊文件不改名。
- 我修的：`ConfigDir` 拿掉 worker 自己加的「舊資料夾與暫存路徑重疊」防護（票沒要求，約 8 行）。
- 四項審查：
  1. 品質：設定搬移照票（先刪殘留 tmp → 複製 → ATOMIC_MOVE；失敗刪 tmp、用舊資料夾；`synchronized`）。三處路徑都改用 `ConfigDir`。完整測試＋`--pure` 全過（沙盒外重跑）。
  2. 精簡：改名以外邏輯約 +120 行。`SessionPrompt` 讀 NeoForge 版本時有一段「獨立 classpath 測試」分支（模組沒命名時改讀 jar manifest），是為了測試能跑而放在正式程式裡，可接受但不漂亮。
  3. 邊界：`faq/` 空才寫 README；`packName` 空／有填都有測試；設定搬移四種情況有測試。
  4. 計畫一致性：grep `lunchtime|午餐` 只剩搬移要認的舊資料夾名。worker 額外改了 `authors` 為 `Mine Chat LM contributors`、測試裡的舊開發機路徑也被機械式改名（無作用，留著）。
- 清單外未改、留給你決定：`README-zh_tw.md`（2.5.0 時代的玩家說明，整份舊名）、`docs/TESTING.md` 提到已刪的整合包 FAQ。
- 留給你實機測：用舊的 `config/lunchtime-ai/` 開服，看 log 有「Migrated config」、設定沿用；AI 能呼叫 `mine_chat_lm_kb` 工具。
- 根目錄舊 jar（r38、r39 舊名）沒刪。

## T-15 讀程式碼工具兩個錯誤＋prompt 兩句（完成）
- worker：codex `gpt-6.2-sol` medium。
- 我修的兩處：
  1. `ModCode.read` 不帶 method 放不下時，worker 先清空參考清單算大綱預算、再把參考清單加回去，結果會超過上限（超出量＝參考清單大小）。改成參考清單留著直接算預算。
  2. `run-tests.sh` 找 ASM jar 用 `find "$TESTENV"`，`testenv` 是連結，`find` 不跟進去，完整測試 `ModCodeFactsTest` 找不到 ASM。改成 `"$TESTENV/"`。
- 四項審查：
  1. 品質：`isMenu` 跳過 `.client.` 並多 catch `RuntimeException`；不帶 method 先拿掉 package／import，放不下回 ASM 大綱（類別宣告、欄位、方法簽名，標示「指定 method 可讀完整方法」）。沒有手寫 tokenizer。完整＋`--pure` 全過。
  2. 精簡：+80 行內。ASM 不在時 `--pure` 下載到 /tmp，沿用既有 GSON 的同一種寫法。
  3. 邊界：大綱有逐 token 預算測試（1～100）；字串區塊裡的 `import` 不會被誤刪（有測試）。參考清單本身就超過上限時大綱為空（極端情況，可接受）。
  4. 計畫一致性：只動清單內的檔。
- 留給你實機測：dedicated server 問 cooking_pot 相關，不再崩；不指定 method 讀大類別會拿到大綱。

## T-18 滑鼠指著物品按 F7（完成）
- worker：codex `gpt-6.2-sol` medium（原建議 Claude Sonnet，因額度改用 codex）。我沒有修改。
- 四項審查：
  1. 品質：配方檢視模組（EMI／JEI／REI）優先，再看原版 slot；文字輸入框有焦點（含配方模組搜尋框）時不觸發；諮詢畫面已開時照舊關閉。API 名稱 worker 都用 javap 查過（報告附版本）。完整＋`--pure` 全過。
  2. 精簡：+120／−17。`insertAtCaret` 從貼上功能抽出共用，F7 與剪貼簿走同一份。
  3. 邊界：EMI 多選一的材料照 EMI 每秒輪替取當下那個；`hoveredSlot` 用 `ObfuscationReflectionHelper` 讀（編譯用的原版 jar 沒有 NeoForge 的 getter）。EMI 用到非公開 API `dev.emi.emi.screen.RecipeScreen`，EMI 改版可能失效。
  4. 計畫一致性：只動清單內的檔。行為變化：聊天欄等文字框有焦點時 F7 不再開諮詢畫面（票要求）。
- 留給你實機測：背包、JEI／EMI／REI 清單指著物品按 F7 → 輸入框出現 `[item:...]`；空白處照舊開關；搜尋框打字時不觸發。

## T-14 聊天物品小圖示、捲動（完成）
- worker：codex `gpt-6.2-sol` medium。
- 我加的：一條測試，確認 `[item:minecraft:stone]` 不會再被當成裸 id 重複加圖示。
- 四項審查：
  1. 品質：一般文字裡的 `modid:path` 查得到物品（不是 air）就在前面加可點圖示，id 文字保留；行內 code、code block、網址、時間不處理。prompt 兩處改成一律 `[item:...]`。重新排版時：原本貼底就繼續貼底，否則記住畫面頂端的泡泡與泡泡內比例。沒貼底時右下角顯示 ↓ 圓鈕，hover 變色，點了捲到底。完整＋`--pure` 全過。
  2. 精簡：+128 行。`init()` 拿掉三行重複的貼底設定（`relayout` 已處理）。
  3. 邊界：句尾句點（`minecraft:stone.`）先用完整字串查、查不到再去掉句點查；`a:b:c`、大寫、`/a:b` 不算。
  4. 計畫一致性：只動清單內的檔。
- 留給你實機測：連 server 時回覆有圖示；點中間某則的圖示開合成面板，畫面不跳；往上捲出現 ↓，點了回到底部。

## T-16 原版＋NeoForge 資料收進知識庫（完成）
- worker：codex `gpt-6.2-sol` medium。
- 我修的：worker 在 server 端的 `KnowledgeBase` 直接 import 用戶端類別 `net.minecraft.client.Minecraft`（讀 zh_tw 用）。dedicated server 雖然不會執行到，但 NeoForge 可能在載入時擋下。改成放進只在用戶端才會被載入的內部類別 `ClientOnly`。
- 四項審查：
  1. 品質：用 classloader 找標記資源定位原版（`data/minecraft/loot_table/blocks/stone.json`）和 NeoForge（`data/neoforge/data_maps/item/furnace_fuels.json`，worker 用 `jar tf` 查證）。jar 和 NIO 路徑共用 `KbResources` 讀檔介面，餵進既有抽取流程。zh_tw 用原版 `VanillaPackResources.listRawPaths`（會經過啟動器 assets index），比自己解析 `--assetsDir` 乾淨。指紋用 MC／NeoForge 版本字串，不讀全部內容。完整＋`--pure` 全過；實際 jar 索引到 2538 個 `minecraft:*`。
  2. 精簡：+152 行（上限 250）。
  3. 邊界：找不到來源記 warn、只用 mods；dedicated server 不讀 zh_tw、用 en_us；模組配方與原版同 id 時模組優先。
  4. 計畫一致性：只動清單內的檔。
- 清單外發現（沒改）：`KbTools` 既有的關鍵字篩選，「鑽石在哪裡掉落」會帶出礦石掉落，「鑽石怎麼拿」只回配方、沒有掉落。之後的通用工具／舊工具整理那兩張可以一起處理。
- 留給你實機測：進遊戲 log 有「KB Minecraft data」那行；問鑽石怎麼拿查得到；物品名稱是繁中。

## T-12c 村民與流浪商人交易（完成）
- worker：codex `gpt-6.2-sol` medium。我沒有修改。
- 四項審查：
  1. 品質：開服後背景 daemon 執行緒取樣（不佔主執行緒），2 秒上限，到時把已取得的部分換上並記 log（含花費毫秒）；單一交易例外不影響其他；藏寶圖交易用 Mojang 類別名事先排除；停服清掉。worker 用 javap 查證 NeoForge 的交易事件會寫回同一份表。完整＋`--pure` 全過。
  2. 精簡：+120 行內。
  3. 邊界：obtain 已滿 8 筆時讓出最後一格給一筆交易；取樣沒做完前 obtain 不含交易。風險：在背景執行緒建立村民實體（不加進世界），理論上不保證執行緒安全；超時後無視中斷的交易可能繼續跑，但結果會被丟掉。
  4. 計畫一致性：只動清單內的檔。實驗性的 `TRADE_REBALANCE` 交易表沒涵蓋（票沒要求）。
- 留給你實機測：問綠寶石或村民會賣的東西，取得途徑有 `trade`；開服 log 有「Trade sampling completed after N ms」，啟動沒變慢。

## T-13 Ponder／手冊整段、get_doc 分段（完成）
- worker：codex `gpt-6.2-sol` medium。我沒有修改。
- 四項審查：
  1. 品質：Ponder 同場景組成一份、`text_N` 依數字排序；手冊依頁序組裝、zh_tw → zh_cn → en_us 翻譯；`search_docs` 以場景為單位，場景名完全符合的排最前；`get_doc` 有上限、超過附 `next_offset`。Create 6.0.10 實際 jar 五個查詢第一筆都對。完整＋`--pure` 全過。
  2. 精簡：+299 行（上限 300）。`retrieve` 與 `searchDocs` 共用抽出的 `queryTerms`、`docHit`。
  3. 邊界：分段以 code point 切（不切壞中文／emoji），中繼資料本身超過上限回錯誤。
  4. 計畫一致性：同義詞放在既有 `addStaticSynonyms`（票允許），沒寫死在檢索程式。網頁全文：claude、codex 已可；grok 需要加允許規則，但要改的 `CliBackend.java` 不在清單內，沒改，所以也沒有 contract test。
- 留給你決定：`addStaticSynonyms` 原本就是整合包專用詞（炒鍋、飛龍石、花飄飄…），跟「通用 mod」方向不一致，可考慮改成伺服器主人放在 `config/mine-chat-lm/` 的設定檔。另外 grok 讀網頁全文要不要開允許規則。
- 清單外發現（沒改）：離線快照寫入仍把文件截在 1200 字。
- 留給你實機測：問壓床、齒輪箱怎麼用，回答引用 Ponder。

## T-17 通用工具（已拆三張，票已寫好）
- 自己決定：原本估 +400 行，超過每張 150～350 行，拆成 T-17a 讀檔工具（`list_mods`、`list_files`、`read_file`）、T-17b（`resolve_tag`、`lookup_lang`、`find_references`）、T-17c（skill `mine-chat-lm-research`＋物品程式碼索引＋prompt 一句）。版號 r47、r48、r49。
- 自己決定的細節：`list_files` 上限 200 筆、`contains` 只看文字檔；`read_file` 同路徑多來源時，`data/` 用執行期 ResourceManager 標生效來源；`resolve_tag` 上限 300；`lookup_lang` 反查最多 20；`find_references` 上限 50 筆、5 秒，不掃原版與 NeoForge 的 class。
- skill 內容寫進：附魔要查類別覆寫 `supportsEnchantment`／`isPrimaryItemFor`；掉落機率的正確算法（`alternatives` 只取第一個符合分支、`match_tool` 是分支條件、`explosion_decay` 玩家挖掘不算）。
- 要等 T-13 commit 後才派（兩張都改 `KbTools` 和 MCP 腳本）。

## T-17a 讀檔工具 list_mods／list_files／read_file（完成）
- worker：codex `gpt-6.2-sol` medium。
- 我修的：worker 新寫的分段（`KbFileTools.page`）和 T-13 的 `KnowledgeIndex.docPage` 是同一套做法（兩份）。改成 `docPage` 共用 `KbFileTools.page`。第一次改時多保留 8 token 讓剛好放得下的文件也被切兩段，測試抓到，已修（先試整段，放不下才保留）。
- 四項審查：
  1. 品質：三個工具走 `KbTools.dispatch`，MCP 腳本同步；來源＝原版 extra jar＋NeoForge universal jar（正式環境 union 路徑用 `LibraryFinder` 對回實體 jar）＋`mods/`。`read_file` 在 server 執行中時用 `ResourceManager.getResourceStack` 列 `resource_stack` 與 `effective_pack`。完整＋`--pure` 全過；原版附魔 42 筆、Create 衝壓配方篩選有結果。
  2. 精簡：+250 行（上限 250）；分段只剩一份。
  3. 邊界：200 筆上限附總數；`contains` 只看文字檔；非文字檔 `read_file` 回錯誤；分段以 code point 切。`list_mods` 用反射讀版本（獨立編譯 classpath 沒有 `ArtifactVersion`）。
  4. 計畫一致性：只動清單內的檔（`KnowledgeIndex.docPage` 是我為了去重複改的，清單外）。
- 留給你實機測：問「Create 的衝壓機能做哪些東西」，AI 用 `list_files` 列出。

## T-17b resolve_tag／lookup_lang／find_references（完成）
- worker：codex `gpt-6.2-sol` medium 做到一半（額度用完，約 95k token），使用者指示改由 agy `gemini-4-argon-medium` 接續完成（約 205k token，含 cache 讀取另計 3.3M；400 秒）。我沒有修改。
- 四項審查：
  1. 品質：`resolve_tag` 用執行期 registry（`registryAccess().registry(...).getTag(...)`），server 沒跑回錯誤；`lookup_lang` 用建索引時保存的語系表（zh_tw → zh_cn → en_us，標 `effective_locale`），key 查詢＋反查；`find_references` 用 ASM 掃常數池的字串與類別參考，5 秒／50 筆上限，跳過原版與 NeoForge。worker 實測 FD jar 能找到流浪商人交易的 `VillagerEvents`。完整＋`--pure` 全過。
  2. 精簡：+247 行（上限 250）。`ModCode` 的平台類別判斷與類別名轉換抽到 `ModCodeFacts` 共用。
  3. 邊界：tag 300、反查 20、引用 50 筆上限；registry 短名自動補 `minecraft:`。
  4. 計畫一致性：只動清單內的檔。代價：語系表常駐記憶體（三種語言、所有模組），可能數十 MB；`KbExtractor` 建教學索引時另有一份暫存語系（清單外，沒合併）。
- 留給你實機測：問鑽石劍能上哪些附魔（AI 用 `resolve_tag`）；問 FD 番茄種子怎麼拿（AI 用 `find_references`）。

## T-24a 生態域、座標資訊、史萊姆區塊、F7 認 /ai seed（完成，r49）
- worker：agy `gemini-4-argon-medium`（codex 額度用完）。
- 我修的：`seedArg`（解析 F7 輸入框的 `/ai seed`）原本放在世界工具 `WorldTools`，職責不對，搬到管斜線指令的 `SlashCommands`，測試一起搬。
- 四項審查：
  1. 品質：`locate_biome`（id／中英文名／#tag，y＝地表／地下／底部／數字）、`world_info`（生態域、地表高度、六個氣候值）、`slime_chunks`（原版公式，逐項對過：加總後再 XOR salt、Random 打亂常數、nextInt(10) 重抽規則；不回傳種子）。都走 `StructureService` 同一套世界來源。F7 視窗認 `/ai seed`、提示文字改成「這個視窗或原版聊天欄」。完整＋`--pure` 全過。
  2. 精簡：+249 行（上限 250）。
  3. 邊界：半徑 32～30000、史萊姆最多 20 筆、找不到回 `found:false`、超時回 `timed_out`。
  4. 計畫一致性：票寫「用原版同一套方法」，但原版 `findClosestBiome3d` 需要真實世界物件，種子重建的世界沒有；worker 照原版演算法自寫（螺旋、水平 32 格、垂直 64 格），結果等價，接受。
- 留給你實機測：「暖海在哪」「我腳下什麼生態域、溫度多少」「最近的史萊姆區塊」，跟 Seed Map 同種子對照；F7 視窗輸入 `/ai seed <種子>`。

## T-23 網路筆記（完成，在 worktree 平行做，合併時升 r50）
- worker：agy `gemini-4-argon-medium`。
- 我修的：worker 在 `WebNotes` 抄了一份 glob、列檔、讀檔、分段（約 70 行，跟 `KbFileTools` 重複）。改成筆記資料夾當 `list_files`／`read_file` 的一個來源（`Source` 加路徑前綴 `notes/`、`.md` 算文字檔），刪掉複本。
- 四項審查：
  1. 品質：筆記暫存檔＋ATOMIC_MOVE；索引每次從全部筆記重建、同樣原子寫；`synchronized`；防路徑穿越（modid／topic 白名單＋normalize 後檢查父目錄）；重點上限 2000 字。合併後完整＋`--pure` 全過。
  2. 精簡：+~140 行（我刪掉複本後）。
  3. 邊界：非法 modid／topic、超長、空重點都有測試；沒給模組版本時從 ModList 查。
  4. 計畫一致性：只動清單內的檔（`KbFileTools` 是我為了去重複改的）。合併衝突只在工具清單（MCP 腳本、`McpScriptSyncTest`），兩邊都保留。
- 留給你實機測：問一個要查網路的模組問題，AI 存筆記；再問一次先讀筆記。

## T-24b 出生點、地物（完成，r51）
- worker：agy 額度用完沒動到，改由 codex `gpt-6.2-sol` medium 在 08:30 自動接手完成。
- 我補的：`McpScriptSyncTest` 工具清單加 `world_spawn`、`locate_feature`（worker 回報不在它的白名單）。
- 四項審查：
  1. 品質：`world_spawn` 伺服器模式讀存檔出生點，本地模式照原版 `setInitialSpawn`／`PlayerRespawnLogic` 的搜尋順序在種子地形上推算並標「推算值」；`locate_feature` 用 `FeatureSorter` 取得各步驟地物、用原版裝飾亂數種子（`setDecorationSeed`／`setFeatureSeed`）套放置修飾算位置，礦脈取樣雜訊柱。不支援的放置修飾會列出 id。worker 用 javap 查證 API。完整＋`--pure` 全過（第一次 `SendLagReproTest` 因我同時在錄 codex、機器忙而超時，重跑通過）。
  2. 精簡：+299 行（上限 300）；座標、維度沿用 T-24a 的 `BiomeTools` 方法。
  3. 邊界：結果標明是放置估算（地形取樣沒有挖洞與表層處理，地物可能不存在）；礦脈每區塊取 4 欄。
  4. 計畫一致性：地物沒有官方中文名，worker 寫了一份小對照表（地牢、晶洞、化石、沙漠水井、熔岩池、礦脈），比照結構名稱的做法，接受。取樣世界用 `java.lang.reflect.Proxy` 做最小的 level 介面（為了跑原版放置修飾），有點取巧但範圍小。
- 留給你實機測：問出生點、最近的地牢／晶洞／沙漠水井，跟 Seed Map 同種子對照。

## T-22 codex 改用 app-server（完成，worktree 平行做，合併升 r53）
- worker：agy `gemini-4-argon-medium` 做一半（額度用完，約 394k token）→ codex `gpt-6.2-sol` medium 接手完成 → 審查退回一輪後 codex 修正。
- 我做的：worker 錄 fixture 時用沒登入的暫存 codex 設定，只錄到失敗回合。我在沙盒外用使用者登入的 codex 錄 `tests/fixtures/codex-app-server/turn-success.jsonl`（兩輪成功回答、token 用量、compact、一次核准請求被拒），遮掉安裝 id、方案、家目錄路徑。
- 退回的兩件事（codex 已修）：缺成功回合測試；app-server 路徑沒把推理／指令／工具／網路搜尋進度送到遊戲內進度顯示（exec 時代有）。
- 四項審查：
  1. 品質：`CodexAppServer`（JSON-RPC、請求 id 對應、讀寫執行緒、stderr、關閉）；`CliResident` 對 codex 走 app-server（每位玩家一個 slot、thread 開／接續、文字＋圖片、串流、用量、中斷、compact、閒置回收）；codex exec 路徑刪除；核准請求統一進 `CliResident.approve()`，暫時維持 exec 的預設（never，回拒絕）。協定名稱照 `generate-ts`。完整＋`--pure`＋`MINE_CHAT_LM_CONTRACT=1` 的 contract test 都過（沙盒外）。
  2. 精簡：+350 行（上限 350），刪掉 exec 相關約 300 行。
  3. 邊界：fixture 沒有推理內容、非指令工具呼叫、改檔核准，這三種沒有回放測試。
  4. 計畫一致性：只動清單內的檔。清單外：`docs/AI-BRAIN.md` 還寫 codex 只能 spawn；`StreamEvents.java` 留著舊 exec 解析器（沒人用了，可在後續票刪）。
- 留給你實機測：codex 後端連問三題同一 thread 接續；/new 開新 thread；閒置 15 分鐘回收；遊戲內看得到推理／工具進度。

## T-24c 洞穴、峽谷（完成，r52）
- worker：codex `gpt-6.2-sol` medium。我沒有修改。
- 四項審查：
  1. 品質：`locate_carver(kind=cave|ravine)` 用原版 carver 的種子（`setLargeFeatureSeed(seed+index, cx, cz)`）與機率，洞穴的起點讓原版 `CaveWorldCarver` 自己抽（攔截 createRoom／createTunnel 不碰地形），峽谷取起點與初始走向。主世界、下界洞穴都支援。完整＋`--pure` 全過。
  2. 精簡：+198 行（上限 200）。
  3. 邊界：半徑 2048、最多 20 筆、逾時回 `timed_out`；只回起點，標明是推算。
  4. 計畫一致性：只動清單內的檔。跟 `FeatureTools` 有少量相似的「找最近 N 個」排序寫法（`FeatureTools` 不在白名單，沒合併）。
- 留給你實機測：問最近的峽谷／洞穴，跟 Seed Map 同種子對照。

## 其他文件
- ADR：`docs/adr/0001-no-terminal-generic-tools.md`、`docs/adr/0002-codex-app-server.md`。
- 新票：`T-25-tool-cleanup.md`（舊工具整理，含「鑽石怎麼拿」漏掉落）、`T-21-tool-review.md`（工具審核）。

## T-17c 通用 skill＋物品程式碼索引（完成，r54）
- worker：codex `gpt-6.2-sol` medium。
- 我修的：讀模組版本的反射程式重複三處（`KbTools` 兩處、`ModCode` 一處）→ 抽成 `ModVersion.of`；拿掉只是轉呼叫的 `ModCode.modFileFor`；skill 描述「整合包」改「伺服器」。
- 四項審查：
  1. 品質：skill 內容含資料位置、資料 vs 程式碼的判斷、附魔流程（含查類別覆寫 `supportsEnchantment`／`isPrimaryItemFor`）、掉落機率正確算法、列某類配方、地圖查詢（列出現有全部地圖工具與精度說明、多條件查詢組合）、網路筆記。隨 jar 打包，寫到工作資料夾 `.claude/skills`、`.agents/skills`、`.grok/skills`。prompt 一句指向 skill；玩家訊息有 `[item:...]` 時附最多 3 個物品的模組、版本、jar、物品／方塊／方塊實體類別。完整＋`--pure` 全過。
  2. 精簡：+104 行（上限 150，不含 SKILL.md）。
  3. 邊界：skill 資源缺失記 warn；物品查不到類別就略過。
  4. 計畫一致性：grok 專案 skill 位置 `.grok/skills/` worker 沒查證；我看使用者機器的 `~/.grok/skills/<名稱>/SKILL.md` 結構一致，先接受，但專案層級沒有官方文件佐證。CLI 啟動參數會不會擋掉專案 skill 也沒實測。
- 留給你實機測：問鑽石菜刀能上哪些附魔，AI 照 skill 查（含類別覆寫），不開終端機；三家 CLI 是否讀到 skill。

## T-25 舊工具整理（完成，r55）
- worker：codex `gpt-6.2-sol` medium。
- 我修的：清單外還有地方用已刪的工具——`AskService` 給 AI 的提示寫「用 get_recipe 查」（會叫到不存在的工具）、`scripts/mock-grok` 呼叫 `get_recipe`，都改成 `get_item`；三處註解的舊工具名也改掉。
- 四項審查：
  1. 品質：`get_recipe`／`get_usage` 刪除，`get_item` 回 `recipes`（產出）與 `usages`（當材料）；`find_mod_class` 只收完整 id，依名稱找類別改用 `list_files("**/*Trash*.class")`；`list_structures` 併進 `locate_structure`（省略 query 或 `list=true`）；寫死的 `plantHints` 整段刪除；取得途徑不再看問句關鍵字，一律附（有上限），修掉「鑽石怎麼拿」漏掉落。完整＋`--pure` 全過。
  2. 精簡：淨增 +141 行、刪 254 行。
  3. 邊界：`find_mod_class` 沒給 id 回錯誤；清單模式沿用原本的結構清單格式。
  4. 計畫一致性：只動清單內的檔（我改的 `AskService`、`mock-grok`、三處註解是清單外）。
- 留給你實機測：問「鑽石怎麼拿」有掉落；問某物品合成與用途一次拿到；問「有哪些結構」。

## T-21 工具審核（完成，r56）
- worker：codex `gpt-6.2-sol` medium。
- 我修的（清單外，但不改工具審核就形同虛設）：
  1. codex 啟動設 `approval_policy="never"`，永遠不送核准請求 → 改成 `untrusted`（app-server 最嚴的選項，用 `generate-ts` 確認可用值）＋ `sandbox_mode="read-only"`。
  2. grok 啟動帶 `--always-approve`，全部自動放行 → 拿掉，權限請求走 `AcpClient.pickAllow` → `ToolPolicy`。
  3. contract test 抓到既有錯誤：claude 單次模式 `-p --output-format stream-json` 少 `--verbose`，claude 直接拒跑（只在沒有玩家的單次路徑會遇到）→ 補上。
- 四項審查：
  1. 品質：`ToolPolicy` 准 `mine_chat_lm_kb`（含 `_acp`）MCP 工具、WebSearch、WebFetch、讀上傳資料夾內的截圖；其餘擋下並回「請改用 mine_chat_lm_kb 的通用工具」。接到 ACP（pickAllow）、claude 單次（`--settings` 掛 PreToolUse hook，規則常數共用）、codex（`approve()`）。被擋寫 log、狀態分頁顯示次數與最近一筆。完整＋`--pure`＋`MINE_CHAT_LM_CONTRACT=1` 全過——contract test 實際讓 claude 跑 Bash，被擋且有記錄。
  2. 精簡：+267 行（上限 300）。hook 是 Python，判斷邏輯 Java、Python 各一份，規則字串共用。
  3. 邊界：`..` 穿越、上傳資料夾外截圖、符號連結都有測試。
  4. 計畫一致性：清單內＋我改的三處。
- **已知限制**：codex `untrusted` 仍讓內建「已知安全」的唯讀指令（`ls`、`cat`）不經核准就跑（沙盒唯讀、無網路），找不到完全關 shell 的設定；codex 預設開著 `apps`、`browser_use`、`computer_use`，沒處理。grok 沒安裝、沒錄到真實 `session/request_permission`、沒實測。
- 留給你實機測：三家 CLI 各問會想開終端機的問題，AI 被擋後改用通用工具；狀態分頁有被擋次數；grok 拿掉 `--always-approve` 後是否正常。

## 總結（2026-11-30）
- 全部票完成，main 在 r56，**沒有 push**。
- 完成：T-19、T-20、T-15、T-18、T-14、T-16、T-12c、T-13、T-17a、T-17b、T-24a、T-23、T-24b、T-24c、T-22、T-17c、T-25、T-21；ADR 0001、0002；缺口分析 `docs/gap-seed-map.md`。
- worker：codex `gpt-6.2-sol` medium 為主；codex 額度用完期間改用 agy `gemini-4-argon-medium`（T-17b 後半、T-24a、T-23、T-22 前半）。
- 每張都由我逐檔讀 diff、沙盒外重跑完整＋`--pure`、四項審查；我修的都記在各票。
- **要你決定**：
  1. `addStaticSynonyms` 是整合包專用詞，要不要改成伺服器主人的設定檔。
  2. grok 讀網頁全文要不要加允許規則。
  3. `README-zh_tw.md`、`docs/TESTING.md`、`docs/AI-BRAIN.md` 還是舊名／舊說明。
  4. codex 工具審核的已知限制要不要再處理。
  5. 根目錄舊 jar（`lunchtime-ai-*r38/r39.jar`）可刪。
  6. push 時機。
- **實機要測**：見各票。最新 jar：`mine-chat-lm-1.0.0-beta2.6r56.jar`（移除 `mods/` 裡舊的 `lunchtime-ai-*.jar`）。

## 進度
- 全部完成（見上方總結）。
