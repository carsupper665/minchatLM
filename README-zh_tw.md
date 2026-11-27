# Lunchtime AI 2.5.0（單一 jar）

日期：2026-11-27（Asia/Taipei, UTC+8）

本版是 2.4.0 的後續，**不改名**，仍是一份 `lunchtime-ai-2.5.0.jar`（專用伺服器與玩家客戶端都裝這份）。主要新增遊戲內「設定」介面，管理者不必再手改 `config/lunchtime-ai/config.json`。自訂封包仍是 optional：沒裝此模組的客戶端可以照常進服，並用原版聊天 `/ai`。`config/lunchtime-ai/` 的設定、白名單與 session 檔與 2.2／2.3 相容。

---

## 這版新增／修正了什麼

- **F7 右側配方面板**：在 AI 回覆（或自己送出的訊息）裡點 `[item:模組:物品]` 圖示，會在 F7 **右側**打開面板，顯示已安裝配方檢視器的配方。左鍵看配方、右鍵看用途。可切換分類、翻頁、點材料繼續往下查，不會因此關掉 F7。
- **優先使用包內的 EMI**；若沒裝 EMI 而裝了 JEI 或 REI，會改走對應的選擇性適配器。沒有任何檢視器時不會當掉，只會提示改問 AI。
- 能解讀的分類會盡量用該檢視器自己的配方版面（含 Create、農夫樂事等模組在 EMI 裡註冊的畫面）。解讀不到的分類改用通用槽位，不會閃退。
- 可選「在檢視器中開啟」（會離開 F7，打開 EMI／JEI／REI 自己的畫面）。F7 裡暫時不能「一鍵填入工作格」。
- **剪貼簿**：拖曳選取後 Ctrl+C，會同時寫入 GLFW 與系統（AWT）剪貼簿，減少 Linux 上複製不到的情況。

以下為 2.4.0 已有、本版保留的內容：

- **遊戲內設定（F7 → 設定）**：管理者可改 AI 後端、CLI 路徑／WSL、冷卻與每日上限、圖片限制、上下文與壓縮門檻、白名單（列表、加入、移除）。按「儲存並套用」後寫入 `config.json` 並**立即生效，不必重開伺服器**。
- **測試連線**：只檢查 CLI 版本與登入狀態，不會送出付費 prompt。
- **顯示設定（所有玩家、僅此裝置）**：視窗大小、字級、字型（Noto Sans CJK TC、IBM Plex Mono、Minecraft 預設、系統字型）。存在 `config/lunchtime-ai/client-display.json`，立即生效。
- **單人開檔玩家**：即使世界沒開作弊、不是 OP、白名單是空的，開檔玩家也可以用 AI，也可以改伺服器設定。白名單只限制其他玩家。拒絕時會說明要用 `/aiwl add` 或 `/aiwl off`。
- **F7 對話不會出現在原版聊天**。聊天欄的 `/ai` 仍會走原版聊天。
- **氣泡文字可滑鼠拖曳選取**，Ctrl+C 複製，每則訊息有「複製」按鈕。
- **IMBlocker**：輸入框聚焦時會切換原版 EditBox 焦點，讓 IMBlocker 能開啟 IME。
- 修正單人退出再進世界後，提問執行緒池已被關閉而出現 `ThreadPoolExecutor[Terminated…]` 的問題。
- 拿掉所有出貨用的示範／假對話與假圖片；沒有對話時只顯示空狀態說明。

---

## 安裝

1. 專用伺服器 `mods/` 放 `lunchtime-ai-2.5.0.jar`。**不要再放**舊的 `lunchtime-ai-2.3.0.jar`、`lunchtime-ai-2.2.0.jar` 或 `lunchtime-ai-client-*.jar`（同一個 modId，會衝突）。
2. 想用 F7 視窗的玩家，把**同一份** jar 放進客戶端 `mods/`。
3. 沒裝此 jar 的玩家仍可用聊天欄 `/ai`、`/ai status`、`/ai reset`（伺服器有裝即可）。
4. CLI（Grok／Codex／Claude）只裝在**開服那台 Windows 電腦**上，並在那裡登入訂閱。玩家電腦不必裝 CLI。

從 2.4 升級：換成 2.5.0 jar 後重開伺服器（或單人世界）一次即可。2.4 的設定、白名單與顯示選項可沿用。

---

## 使用教學（F7 設定）

1. 進入世界後按 **F7** 開啟 Lunchtime AI 視窗。上方有「對話」「狀態」「設定」分頁。
2. **對話**：在下方輸入問題，按 Enter 送出。沒有對話時會看到「還沒有對話。在下方輸入問題，按 Enter 送出。」可以拖曳選取回覆文字，用 Ctrl+C 或氣泡旁的「複製」按鈕。若訊息裡有物品圖示（`[item:minecraft:cake]` 這種標記），點一下會在右側打開配方；右鍵則看用途。
3. **顯示（設定頁最上方，所有人都能改）**：視窗大小、字級、字型。只存在你這台電腦，改了立刻套用，不必儲存到伺服器。
4. **伺服器 AI 設定**（僅管理者：OP 權限等級 2 以上，或單人世界的開檔玩家）：
   - **AI 後端**：Grok／Codex／Claude／自動。
   - **CLI 位置**：Windows／WSL／自動，以及 CLI 路徑（例如 `grok`、`wsl:grok` 或完整路徑）、WSL 發行版、額外 PATH。
   - **用量限制**：冷卻、每日次數上限、逾時、圖片上限等。
   - **上下文與壓縮**：token 視窗與壓縮門檻。
   - **白名單**：開啟／關閉、依名稱加入、移除。線上玩家可點一下填入。
5. 改完後按 **「儲存並套用」**。成功後設定會寫進伺服器的 `config/lunchtime-ai/config.json` 並立即生效。若尚未儲存，按鈕會顯示「儲存並套用*」。
6. **「測試連線」**會在伺服器上跑 CLI 的版本／登入檢查，不打付費提問。結果顯示在設定頁下方。
7. 非管理者打開設定時，仍可改顯示選項；伺服器欄位會隱藏，並提示需要管理者權限。按「儲存並套用」也會被拒絕。
8. 單人世界即使**沒開作弊**，開檔玩家也可以提問、也可以改伺服器設定。不必先執行 `/aiwl add`。

---

## Windows 開服時，CLI 要裝在哪裡

伺服器是在 **Windows** 上跑的。你只要選 CLI 的位置。也可在 F7 設定裡改這些欄位，不必手改 JSON。

### 1. CLI 直接裝在 Windows

在 Windows（PowerShell 或「命令提示字元」）安裝並登入後，在設定裡填 Windows 路徑，例如：

```json
{
  "backend": "codex",
  "cliPath": "C:\\Users\\你的名稱\\AppData\\Roaming\\npm\\codex.cmd",
  "useWsl": "off"
}
```

若 CLI 已在系統 PATH 裡，`cliPath` 可以留空，讓模組自己找 `grok`／`codex`／`claude`。

### 2. CLI 裝在 WSL（Ubuntu）裡，伺服器仍在 Windows 跑

伺服器本身不必「改去 WSL 裡開服」。只要告訴模組：用 `wsl.exe` 去呼叫 WSL 裡的那份 CLI。

```json
{
  "backend": "codex",
  "cliPath": "wsl:codex",
  "useWsl": "on",
  "wslDistro": "Ubuntu"
}
```

`cliPath` 也可寫絕對 Linux 路徑，例如 `wsl:/home/你的使用者/.npm-global/bin/claude`。`wslDistro` 留空則使用 WSL 預設發行版。世界與 `config/lunchtime-ai` 請放在 WSL 也讀得到的磁碟（例如 `C:` 會對應 `/mnt/c`）。

此路徑轉換與 `wsl.exe -e` 有實作與單元測試，但本開發機不是 Windows，**沒有**在真實 Windows 主機上跑過。

---

## 各後端登入（在開服那台 Windows 電腦做）

### Grok CLI

```text
grok login
或：grok login --device-code
```

設定 `"backend": "grok"`。沿用 2.1／2.2 的 headless 旗標；本版未重新做一次已登入的 Grok 實跑。

### OpenAI Codex CLI（ChatGPT 訂閱）

已核對版本：0.172.0。

```text
npm install -g @openai/codex
codex login
```

設定 `"backend": "codex"`。沒有官方 headless `/compact`（那是 TUI 指令），用量到門檻時會先請 CLI 寫摘要再開新 session。

### Claude Code CLI（Claude 訂閱）

已核對版本：2.1.332。

```text
npm install -g @anthropic-ai/claude-code
claude auth login
claude auth status
```

設定 `"backend": "claude"`。**不要**加 `--bare`（會跳過訂閱／鑰匙圈登入）。

---

## 已核對／未核對

見本回合交付說明。重點：開發機沒有登入任何訂閱 CLI；未在真實 Windows 上驗證 `wsl.exe`；未在 Linux 實機用中文 IME 打字（只核對了 IMBlocker 焦點切換）。2.4 在測試環境以 mock CLI 核對了專用伺服器開服、設定介面儲存並即時套用、測試連線、非 OP 無法改伺服器設定、F7 提問不進原版聊天、單人未開作弊的開檔玩家可提問與改設定、退出標題畫面再進世界後仍可提問，以及沒裝此模組的客戶端進服。

---

## 檔案與雜湊（sha256）

| 檔案 | sha256 |
| --- | --- |
| lunchtime-ai-2.5.0.jar | 2fa9c4dfb97c751a5c673cff7c7cc973171cb374522414691c10421313ea8e1b |
| Lunchtime-Trim-Create-Delight-1.21.1-NeoForge-server-v13.mrpack | 34074b836d56ec7618b4b3d2fd031b89c6123fd5a1e673c96fd49799152a676d |
| Lunchtime-Trim-Create-Delight-1.21.1-NeoForge-raw-v15.mrpack | d9e4561b652ff2d6245c90b60fe666f8f60d493f332acdc2c6fc8e76a38047bd |
