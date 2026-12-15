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

## 退回

停掉新服務，啟動舊資料夾的版本。這次有 migration 時，舊版可能無法搭配新的資料表，要先還原步驟 2 的備份。
