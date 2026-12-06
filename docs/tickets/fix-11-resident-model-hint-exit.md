# fix-11 常駐 grok 的模型、codex 登入提示、grok 被關掉的記錄

- 級別：正常　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。
- 來源：玩家實測回報（2026-12-07），fix-10 合併之後。

## 做什麼
1. **grok 沒用到設定的模型**：設定與啟動參數都指定 `grok-4.7-build-fast`，但 5 次提問實際都跑在 `grok-4.7`。`grok agent stdio` 的 `-m` 只設 CLI 層，ACP session 要另外用 `session/set_model` 釘住（第三方回報：sleep2agi/agent-network issue #1958、PR #1961）。
   - `session/new` 和 `session/load` 成功後，有設定模型時就送 `session/set_model`（參數名照 ACP 規格／`session/new` 回傳的 `models` 欄位確認，回報寫出來）。
   - `session/new` 回傳若帶目前模型、可用模型清單：設定的模型不在清單裡時，log 一行警告並告訴玩家實際用的是哪個，不要靜默。
   - `set_model` 失敗時不擋住這一輪，log 警告、照用預設模型。
2. **codex 沒登入的提示還是叫人跑 `grok login`**：`CliResident.fail(msg)` 建的 `Result` 沒帶 backend 種類，`Result.problem()` 用 `looksLoggedOut` 判到後呼叫 `loginHint("")`，落到 grok 的提示。讓 `fail` 帶上 slot／呼叫端的 kind（或任何能讓 `problem()` 拿到正確 kind 的最小改法），所有 `fail(...)` 呼叫點都要帶。
3. **grok 答完 30～60 秒後被關掉（exitCode=143）**：143 是 SIGTERM。我們的程式只用 `destroyForcibly()`（SIGKILL，會是 137），沒有地方送 SIGTERM，所以多半是 grok 自己或它的父程序。目前查不到原因，這張先做兩件事：
   - **記錄要能看出原因**：
     - `stderrTail` 改成只遮蔽敏感片段（token、Bearer、api key、cookie、`sk-…`、`xai-…`、長 hex／base64 串），不要整行換成 `[redacted]`。網址只遮 query string 和帳密部分。
     - died log 加上：距離上一輪結束幾秒、最後 5 則收到的 ACP 訊息的 method／sessionUpdate 種類（不含內容）、我們這邊有沒有送過 cancel、這個 slot 之前開過幾次 process。
     - 在 `CliResident` 每次啟動任何 grok 相關的程序（含 `probeAsync` 的 `grok agent --help`）時 log 一行時間，方便對照「是不是另一個 grok 程序一啟動就把舊的關掉」。
   - **讓下一題不用等重開**：slot 判定 died、但玩家還持有名額時，在背景馬上重開 process 並 `session/load` 原本的 session（照現有 reload 路徑），下一題直接用。背景重開失敗就照現在的流程（下一題再開）。同一個 slot 10 分鐘內連續死超過 3 次就不再背景重開，log 一行。

## 驗收
- 有測試（mock ACP）：有設定模型時，`session/new` 和 `session/load` 之後都送出 `session/set_model`，帶正確的 session id 與模型；`set_model` 回錯誤時這一輪仍正常回答。
- 有測試：codex 種類的 `fail(...)` 結果經 `problem()` 得到 `codex login` 提示，不含 `grok`；claude 同理。
- 有測試：stderr 一行含網址加 token 時，只有 token 被遮，其餘文字保留。
- 有測試：mock 程序答完後自己以 143 退出，背景重開並載入原 session，下一題不需要再開 process（可用 PID 或計數驗）；連續死超過 3 次後不再背景重開。
- 完整測試＋`--pure` 通過。

## 邊界
- 路徑在 `src-server/minechatlm/`，測試在 `tests/minechatlm/`，mock 在 `scripts/`。
- 可改：`CliResident.java`、`AcpClient.java`、`CliBackend.java`（只限 `Result`／`problem()` 拿到 kind）、`scripts/mock-grok*`、新測試、`scripts/run-tests.sh`（只加測試）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +150 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
