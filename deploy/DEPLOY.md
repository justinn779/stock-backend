# 部署說明：需求 {{ID}}

由 Josh 手動執行。正式環境是 Render（後端）、Supabase（資料庫）、GitHub Pages（前端）。
Render 會從 `stock-screener-backend` 的 `main` 重新建置，不使用這裡的 `app.jar`；`app.jar` 是 QA 測過的版本，供核對和自行架設使用。

| 項目 | 內容 |
| --- | --- |
| app.jar SHA-256 | `{{SHA256}}`（QA 測過的同一份） |
| 前端 | `{{FRONTEND}}` |
| 後端 | `{{BACKEND}}` |

## 這次新增的資料庫 migration

{{MIGRATIONS}}

## 步驟

憑證不要貼到對話、Issue 或文件。

1. 確認 `stock-screener`、`stock-screener-backend` 兩個 PR 的 CI 都通過，而且最新 commit 等於上面表格的 commit。不同時先問 PM，不要合併。
2. **備份資料庫。** 服務啟動時會自動執行 migration，而且不會自動還原。
3. 設定新的環境變數，見下方「這次要設定的憑證」。
4. 合併兩個 PR。只合併不會上線。
5. 後端：Render 後台 → 後端服務 → **Manual Deploy** → Deploy latest commit。等到狀態變成 Live，log 沒有錯誤。
6. 前端：GitHub `stock` → Actions → **Deploy frontend to GitHub Pages** → Run workflow，分支選 `main`。後端完成後再做，新畫面才有介面可用。
7. 開啟網站，確認自選股、「訊號」和「策略」分頁正常。
8. 告訴 PM 已部署。

目前不要用版本標籤（`v*`）部署，標籤部署還不能用。

## 這次要設定的憑證

退回策略版本、開關自動更換時，要在「策略」分頁輸入管理憑證。

1. 在自己的 PowerShell 產生。指令會直接放進剪貼簿，不顯示在畫面上：

   ```powershell
   $b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b) | Set-Clipboard
   ```

2. **先存進密碼管理員**，之後在網頁操作時要用。
3. Render 後台 → 後端服務 → Environment，新增 `STOCKWASH_STRATEGY_ADMIN_TOKEN`，貼上。一定要重新產生，不能和 `STOCKWASH_SCREENER_TRIGGER_TOKEN` 相同，相同時後端會拒絕所有變更。
4. GitHub Secret 不用新增，每週調整沿用現有的 `SCREENER_TRIGGER_TOKEN`。

## 第一次策略調整

1. 先確認部署當晚的每日選股正常。
2. 挑**週末白天**，到 `stock-screener-backend` 的 Actions 手動執行「每週策略調整」。第一次要補 250 個交易日的歷史，估計 1～3 小時。不手動執行也可以，下個週六 14:17 會自動開始。
3. workflow 成功後，「策略」分頁會出現 v1 的回測數字。多數時候結果是維持原版本，這是正常的。

要知道的事：

- 來源暫時失敗時，workflow 會等 3 分鐘自動再觸發，最多 10 次。最後仍失敗或中斷時，手動再執行一次，會從已補好的歷史繼續。平日 21:30 到隔天 09:00 要讓給每日選股，不會執行。
- 換上新版本後，清單上的短期分數可能和同一檔的個股評分不同。個股評分、自選股、智慧單都不跟著策略版本改變。
- 資料庫超過 450 MB 時會停止補歷史，失敗原因會顯示在 workflow。
- 執行超過 60 分鐘（不含第一次補歷史）或服務因記憶體不足重啟時，告訴 PM。
- 正式環境不要設定 `STOCKWASH_FIXED_NOW` 和其他 `STOCKWASH_STRATEGY_` 開頭的變數，它們只供測試使用。
- GitHub 會停用 60 天沒有活動的公開 repo 排程。網頁顯示資料過期時，到 Actions 頁面重新啟用。

## 退回

- **只想換回舊的策略版本**：在「策略」分頁選擇版本並輸入管理憑證，不用重新部署。
- **程式有問題**：Render 後台 → Events，對上一個成功的部署選 Rollback。前端要先還原 `main` 上的 commit，再執行一次步驟 6。這次的 migration 只新增資料表，舊版程式可以直接使用；資料有問題時才需要還原步驟 2 的備份。

## 自行架設（選用）

不使用 Render 時才需要。主機要有 Java 17 和 PostgreSQL。

1. 核對檔案：`(Get-FileHash app.jar).Hash` 要等於上面的 SHA-256。
2. 備份資料庫，並保留目前使用的資料夾，當作退回用的版本。
3. 從 `prod.env.example` 複製成 `prod.env` 並填入設定。
4. 停掉舊服務，執行 `powershell -ExecutionPolicy Bypass -File start.ps1`。
