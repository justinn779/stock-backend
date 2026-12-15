# stock-backend

台美股洗價/評分/回測/智慧單通知原型系統——**後端** repo（Spring Boot）。

2026-12-10 從 [stock](https://github.com/justinn779/stock) repo 拆分出來，
git 歷史用 `git filter-repo` 完整保留（原本在 `backend/` 子資料夾，現在在
這個 repo 的根目錄）。

相關 repo：
- [stock](https://github.com/justinn779/stock)：前端、GitHub Pages 部署
- [stock-spec](https://github.com/justinn779/stock-spec)：規格書、決策紀錄

## 本機啟動

```powershell
$env:JAVA_HOME = "<你的 JDK 17 路徑>"
$env:PATH = "$env:JAVA_HOME/bin;$env:PATH"
./mvnw.cmd spring-boot:run
```

## 打包與測試環境

前端 repo 要放在旁邊的 `../stock`，也可以用 `-FrontendRepo` 指定。

```powershell
# 把 React build 包進 jar，輸出到 dist/<編號>/，並印出 SHA-256
powershell -ExecutionPolicy Bypass -File scripts/package.ps1 -Stage jar -Id 003

# QA 的 Docker 測試環境（全新 PostgreSQL + 這個 jar）：http://localhost:18080
powershell -ExecutionPolicy Bypass -File scripts/qa-env.ps1 -Action up -Id 003 -Sha256 <SHA-256>
powershell -ExecutionPolicy Bypass -File scripts/qa-env.ps1 -Action down

# QA 通過後，用同一個 jar 做成部署檔 release/*.zip
powershell -ExecutionPolicy Bypass -File scripts/package.ps1 -Stage release -Id 003 -TestedSha256 <SHA-256>
```

正式部署一律手動，步驟在部署檔裡的 `DEPLOY.md`。

## 目前的雲端部署

Render 上的原型仍是前後端分開：推送版本標籤（`v*`）會觸發
`.github/workflows/deploy-backend.yml`。合併到 `main` 不會上線。
