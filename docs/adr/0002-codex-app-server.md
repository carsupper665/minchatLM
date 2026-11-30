# 0002 codex 走 app-server（常駐，取代 exec）

- 日期：2026-11-30
- 狀態：已採用（T-22）

## 背景
`codex exec` 每次問答開一個新程序，沒有可以攔截工具使用的核准點，工具審核（0001）接不上；接續對話要靠 `exec resume`，跟 grok／claude 的常駐 ACP 是兩套結構。

## 決定
- codex 改用 `codex app-server`（JSON-RPC over stdio），每位玩家一個常駐程序，跟 grok／claude 走 `CliResident` 同一套生命週期（閒置回收、/new、清空、compact）。
- 完全取代 exec，不留退路，不做 read-only 過渡版本。
- 伺服器發來的核准請求統一交給 `CliResident.approve()`，工具審核只接這一個地方。
- 協定照 `codex app-server generate-ts`／`generate-json-schema` 產出的定義；測試用錄下來的真實流量回放，另有 `MINE_CHAT_LM_CONTRACT=1` 才跑的 contract test。

## 後果
- app-server 在 codex 0.167.0 標示 experimental，協定可能變；contract test 用來及早發現。
- 舊的 exec JSONL 解析與 compact fallback 刪除。
