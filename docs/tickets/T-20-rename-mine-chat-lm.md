# T-20 改名 Mine Chat LM＋prompt 通用化

- 優先級：P1　級別：正常（跨很多檔，但大多是機械式取代）　依賴：T-19　建議 worker：見回報
- 這張做完後，之後每張票的檔名、套件、設定路徑都用新名稱。

## 背景
這個 mod 要從「午餐時光整合包專用」改成通用 mod。名稱、設定資料夾、MCP 名稱全部換新；prompt 裡寫死的整合包名稱、MC／NeoForge 版本、整合包 FAQ 拿掉。
已查證：mod 沒有註冊物品或方塊，改 mod id 不影響存檔；`.mcp.json`、`.grok/config.toml` 每次整份重寫，不會殘留舊 MCP 名稱。

## 做什麼

### 一、改名（機械式取代，全部改，不留舊名相容）
| 項目 | 舊 | 新 |
|---|---|---|
| 顯示名 | `Lunchtime AI 諮詢`、`Lunchtime AI` | `Mine Chat LM` |
| mod id、資源命名空間、網路頻道 | `lunchtime_ai` | `mine_chat_lm` |
| Java 套件（src-server、src-shared、src-client、tests） | `lunchtime.ai` | `minechatlm`（子套件照舊，例如 `minechatlm.client`） |
| 主類別 | `LunchtimeAi` | `MineChatLm` |
| jar | `lunchtime-ai-v<版本>.jar` | `mine-chat-lm-<版本>.jar` |
| 設定資料夾 | `config/lunchtime-ai/` | `config/mine-chat-lm/` |
| MCP 名稱 | `lunchtime_kb`、`lunchtime_kb_acp` | `mine_chat_lm_kb`、`mine_chat_lm_kb_acp` |
| MCP 腳本 | `scripts/lunchtime-kb-mcp` | `scripts/mine-chat-lm-kb-mcp` |
| 環境變數（21 個） | `LUNCHTIME_*` | `MINE_CHAT_LM_*` |
| HTTP 標頭 | `X-Lunchtime-Ask` | `X-Mine-Chat-LM-Ask` |
| log 前綴、執行緒名稱 | `[lunchtime-ai]`、`lunchtime-ai-*` | `[mine-chat-lm]`、`mine-chat-lm-*` |
| 資源資料夾 | `assets/lunchtime_ai/` | `assets/mine_chat_lm/` |

- 搬檔用 `git mv`，讓 git 認得是改名。
- `CliBackend` 的 `MCPTool(lunchtime_kb__*)` 等工具白名單一起改。
- `.gitignore` 的 `config/lunchtime-ai/` 改新名。`README.md` 改名與路徑。
- `docs/` 下的舊文件不改（歷史紀錄）。

### 二、設定資料夾搬移（只寫一份，放 `src-shared`）
- 新增一個小類別（例如 `minechatlm.ConfigDir`），提供 `resolve(gameDir)` 回傳設定資料夾。server 的 `AiConfig`、用戶端的 `ClientDisplay`、`LocalBrain` 三處都改用它，不再各自拼路徑。
- 規則：
  1. `config/mine-chat-lm/` 存在 → 直接用。
  2. 不存在、`config/lunchtime-ai/` 存在 → 整個複製到 `config/mine-chat-lm.tmp/`（先刪掉殘留的 tmp），複製完再 `Files.move` 改名成 `config/mine-chat-lm/`（`ATOMIC_MOVE`）。成功記一行 info。
  3. 複製或改名失敗 → 刪掉 tmp、記一行 warn，這次照用舊資料夾。
  4. 兩個都不存在 → 回傳新路徑（照舊由呼叫端建立）。
  - 舊資料夾一律保留不刪。
  - 單人遊戲 server 和用戶端在同一個 JVM，方法要 `synchronized`，搬移只做一次。

### 三、prompt 通用化
1. `SessionPrompt.systemPrompt()` 開頭不再寫死「午餐時光 Trim Create & Delight」「Minecraft 1.21.1 / NeoForge 21.1.266」：
   - MC 版本、NeoForge 版本在執行期讀取（API 名稱要用 `javap` 到 testenv 的 jar 裡查證，不憑印象寫）。
   - 整合包名稱是 `config.json` 的選填欄位 `packName`（預設空字串）。有填就寫「（整合包：<名稱>）」，沒填就不提整合包名稱。
2. 整合包內容從 mod 內建移除：
   - 刪 `src-server/assets/lunchtime_ai/data/pack-mods.txt`（目前程式沒有讀它）。
   - 刪 `src-server/assets/lunchtime_ai/faq/` 下 6 份 FAQ，以及 `KnowledgeBase.seedFaq()` 寫死的檔名清單。
   - 伺服器主人自己放 `config/mine-chat-lm/faq/*.md`，索引照既有流程讀。
   - 範例：`faq/` 是空的時候寫一份 `faq/README.txt`（副檔名不是 `.md`，不會被索引），說明放什麼、格式，附一小段範例。內建在 jar 裡。
3. prompt 裡其他提到「這個包」的句子改成中性說法（例如「這個伺服器的模組」），只改字，不改規則。

### 四、版本號
r39 → r40：`compile.sh`、`scripts/compile.box.sh`、`neoforge.mods.toml`、`MineChatLm.VERSION`、`README.md`。

## 不做什麼
- 不改功能邏輯，除了上面第二、三項。
- 不留舊名相容（舊環境變數、舊 MCP 名稱、舊網路頻道都不認）。
- 不改 `docs/` 的舊文件。

## 驗收
- `compile.sh` 產出 `mine-chat-lm-1.0.0-beta2.6r40.jar`；`scripts/run-tests.sh` 完整測試全過。
- `grep -rniE "lunchtime|午餐" src-* tests scripts compile.sh README.md .gitignore` 沒有結果（只有第二項搬移邏輯裡的舊資料夾名稱例外）。
- 純 Java 測試（放進 `--pure`）：設定搬移的四種情況，用暫存資料夾測：只有新的、只有舊的（複製後內容一致、舊的還在、沒有 tmp 殘留）、都沒有、有殘留 tmp。
- prompt 測試：`packName` 空和有填兩種，開頭不含寫死的版本字串。
- 實機（你測）：用舊的 `config/lunchtime-ai/` 開服，log 有搬移那行，設定與登入狀態沿用；問問題時 AI 能呼叫 `mine_chat_lm_kb` 的工具。

## 邊界
- 可改：上面列到的所有檔（改名可以碰全部 `src-*`、`tests`、`scripts`、`compile.sh`、`README.md`、`.gitignore`），新的 `ConfigDir` 類別與測試。
- 改名以外的邏輯改動 +150 行以內（不含測試）。超過先停下來說明。
- 禁止順手重構、禁止改清單外的行為。不要 commit，我代為 commit。
