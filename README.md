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

本機測試環境（PostgreSQL）：`docker compose up -d`，詳見 `stock` repo 的
`.claude/scripts/start-staging.ps1`。

部署：合併到 `main` 不會自動上線，打版本標籤（`v*`）才會觸發
`.github/workflows/deploy-backend.yml` 部署到 Render。
