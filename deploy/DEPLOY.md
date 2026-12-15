# 部署說明：需求 {{ID}}

由 Josh 手動執行。主機需要 Java 17 和 PostgreSQL。

| 項目 | 內容 |
| --- | --- |
| app.jar SHA-256 | `{{SHA256}}`（QA 測過的同一份） |
| 前端 | `{{FRONTEND}}` |
| 後端 | `{{BACKEND}}` |

## 這次新增的資料庫 migration

{{MIGRATIONS}}

## 步驟

1. 核對檔案：`(Get-FileHash app.jar).Hash` 要等於上面的 SHA-256。
2. **備份資料庫**。服務啟動時會自動執行 migration，而且不會自動還原。
3. 保留目前正在使用的資料夾，當作退回用的版本。
4. 把這個資料夾放到主機上，並放入 `prod.env`（第一次部署時從 `prod.env.example` 複製）。
5. 停掉舊服務，執行 `powershell -ExecutionPolicy Bypass -File start.ps1`。
6. 開啟網站，確認首頁和自選股正常。
7. 合併前後端兩個 PR，再告訴 PM 已部署。

## 每日訊號篩選（需求 003）

憑證不要貼到對話、Issue 或文件。

1. 在自己的 PowerShell 產生憑證。指令會直接放進剪貼簿，不顯示在畫面上：

   ```powershell
   $b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b) | Set-Clipboard
   ```

2. Render 後台 → 後端服務 → Environment，新增 `STOCKWASH_SCREENER_TRIGGER_TOKEN`，貼上。不是部署在 Render 時，寫在 `prod.env`。
3. GitHub → `stock-backend` → Settings → Secrets and variables → Actions，新增 Secret `SCREENER_TRIGGER_TOKEN`，貼上同一個值。
4. 合併並部署後，到 `stock-backend` 的 Actions 頁面手動執行「每日訊號篩選」，進行第一次補歷史，預計 1～3 小時。中斷時再執行一次，會從已存好的進度繼續。
   請在資料公布後（平日 22:00 以後）到隔天開盤前執行。其他時間執行仍會補歷史，但可能不會產生清單。
5. 確認 workflow 成功、網頁出現清單、收到 Telegram。失敗時把 workflow 顯示的來源代號告訴 PM。

要知道的事：

- **自選股的分數和智慧單的籌碼條件會改變。** 原本的籌碼資料是空值或日期錯誤，這次一併修正，這是預期結果。
- 補歷史時會覆蓋近 180 個交易日內錯誤的台股籌碼資料，並刪除日期不是交易日的台股籌碼資料。台股股價和籌碼只保留最近 430 個交易日，基本面每檔保留最近 30 筆；美股資料不受影響。
- 正式環境不可設定 `STOCKWASH_FIXED_NOW`，它只供測試使用。
- GitHub 會停用 60 天沒有活動的公開 repo 排程。網頁顯示資料過期時，到 Actions 頁面重新啟用。

## 退回

停掉新服務，啟動舊資料夾的版本。這次有 migration 時，舊版可能無法搭配新的資料表，要先還原步驟 2 的備份。
