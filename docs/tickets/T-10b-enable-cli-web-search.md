# T-10b 開放 CLI 網路搜尋

- 優先級：P1　依賴：無（與 T-10c 一起上線）

## 做什麼
- grok：拿掉 `--disable-web-search`
- codex、claude：用各 CLI **官方**方式開 web search（claude 是 `--allowedTools` 加 `WebSearch`、`WebFetch`；codex 的旗標要用 `codex --help` 驗證）
- 一般路徑（`CliBackend`）和常駐路徑（`CliResident`／`AcpClient`）要一致
- 不加新設定項

## 設計限制
- 各 backend 的 argv 若有重複組裝邏輯，改一處就好，不要每條路徑各改一次

## 測試
- 更新 `GrokArgvTest` 等既有 argv 測試
