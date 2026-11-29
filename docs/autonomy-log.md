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

## 進度
- 目前：使用者要求「Seed Map 查得到的 AI 都要查得到」。缺口分析在 `docs/gap-seed-map.md`，新增 T-24a（生態域、座標資訊、史萊姆區塊、F7 認 `/ai seed`）、T-24b（出生點、地物）、T-24c（洞穴峽谷），T-17c skill 加地圖查詢一節並排到 T-24 之後。
- 下一張：T-24a。
