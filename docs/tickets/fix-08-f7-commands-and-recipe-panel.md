# fix-08 F7 能打 /ai 指令、問鐵會開配方面板

- 級別：輕量　建議 worker：codex `gpt-6.2-sol`（medium）　版本號：票內不改，主控合併驗收時統一升。
- 來源：玩家回報（2026-12-06）。

## 做什麼
1. **F7 打 `/ai close` 顯示「未知指令」**：`SlashCommands.parse` 只認 compact／new／undo，其他都是 UNKNOWN。F7 輸入框裡打 `/ai <子指令>`（close、seed 等 `ServerEvents` 註冊在 `/ai` 底下的），不是本地指令時，改成把它當遊戲指令送給伺服器（例：`minecraft.getConnection().sendCommand("ai close")`），回覆照原樣在聊天欄出現，F7 顯示一行「已送出指令」之類的提示。不是 `/ai` 開頭的未知指令維持現在的提示。
   - 本地模式（AiMode.LOCAL，伺服器沒裝 mod）時，`/ai ...` 送不出去，提示說明要在有 mod 的伺服器才能用。
2. **問鐵的時候沒跳出配方面板**：送出時 `ItemQuery.isHowTo(q)` 與 `ItemQuery.resolve(q, null)` 決定要不要開配方面板。找出「鐵怎麼做」「鐵錠怎麼拿」「iron」這類問句為什麼沒開（是 isHowTo 沒判到、resolve 沒解析到、還是解析成沒有配方的東西），修好。回報寫出原因。
   - 「鐵」這種多義詞應解析成最常見的物品（鐵錠）。

## 驗收
- 有測試：`/ai close`、`/ai seed` 不再是 UNKNOWN，會變成要送給伺服器的指令字串；`/foo` 仍是 UNKNOWN；`/new` 等本地指令行為不變。
- 有測試（純 Java，不開遊戲）：「鐵怎麼做」「鐵錠怎麼拿」會判成 how-to，且解析目標是 `minecraft:iron_ingot`。若 resolve 需要遊戲物品表，把可測的部分（問句 → 候選 id）抽成純函式來測。
- 完整測試＋`--pure` 通過。

## 邊界
- 路徑在 `src-client/minechatlm/client/`，測試在 `tests/minechatlm/`。
- 可改：`SlashCommands.java`、`AdvisorScreen.java`（只限 `runSlash` 和送出時開面板那段）、`ItemQuery.java`、新測試、`scripts/run-tests.sh`（只加測試）。清單外的先寫在回報裡，不要動手；不順手重構。
- 改動量 +80 行以內（不含測試），超過先停下來說明。不要 commit，我代為 commit。
