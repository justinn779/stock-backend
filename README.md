# stock-screener-backend

選股儀表板：台美股洗價/評分/回測/智慧單通知原型系統——**後端** repo（Spring Boot）。
2026-12-24 由 `stock-backend` 改名為 `stock-screener-backend`；程式內部代號 `stockwash`（Java 套件、資料庫、Render 網址）不變。

2026-12-10 從 [stock-screener](https://github.com/justinn779/stock-screener)（當時叫 `stock`）repo 拆分出來，
git 歷史用 `git filter-repo` 完整保留（原本在 `backend/` 子資料夾，現在在
這個 repo 的根目錄）。

相關 repo：
- [stock-screener](https://github.com/justinn779/stock-screener)：前端、GitHub Pages 部署
- [stock-screener-spec](https://github.com/justinn779/stock-screener-spec)：規格書、決策紀錄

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

## 每日訊號篩選

`POST /api/screener/runs` 觸發一次（需要憑證，環境變數 `STOCKWASH_SCREENER_TRIGGER_TOKEN`；沒設定就拒絕所有觸發），工作在背景執行，
用 `GET /api/screener/runs/{id}` 查進度。正式環境由 `.github/workflows/daily-screener.yml` 在平日晚上觸發。
第一次執行會補 180 個交易日的歷史，每個來源的每一天存檔一次，中斷後再觸發會接著做。

## 選股策略與每週調整

選股用的短期參數存成版本（`v1`、`v2`…），只有每日選股會使用，`/api/scoring` 等其他評分固定用 v1 的參數。
`POST /api/strategy/tuning-runs` 觸發一次調整（沿用每日篩選的觸發憑證）：補齊 430 個交易日的股價與法人、回測目前版本和候選，
四個條件都符合才換上新版本。正式環境由 `.github/workflows/weekly-tuning.yml` 在週末觸發。

- 每日選股優先：平日 21:30 到隔天 09:00，或每日選股正在執行時會回 409，執行到一半也會停下來，狀態是 `INTERRUPTED`。再觸發會從已補好的歷史繼續。
- 同一個資料日完成後不會重跑。
- 退回版本和開關自動更換用另一個憑證 `STOCKWASH_STRATEGY_ADMIN_TOKEN`，至少 32 個字元，而且不能和觸發憑證相同，否則拒絕所有變更。

## 固定資料模式（QA）

所有外部來源（證交所、櫃買中心、Yahoo、國發會、富果、Alpaca、Telegram）改連假服務 `qa/fake-sources/server.py`，
它依請求的日期從 CSV 讀資料，用和真實來源相同的格式回覆。可執行的最小範例在 `qa/fixtures-example/`。

```powershell
# 啟動，並指定程式認定的現在時間（台北時間）
powershell -ExecutionPolicy Bypass -File scripts/qa-env.ps1 -Action up -Id 003 -Sha256 <SHA-256> -Fixtures qa/fixtures-example -Now 2026-12-14T22:07

# 觸發每日篩選。qa-local-trigger 只給本機測試環境使用
curl.exe -X POST -H "Authorization: Bearer qa-local-trigger" http://localhost:18080/api/screener/runs

# 只換時間並重啟 app，資料庫保留
powershell -ExecutionPolicy Bypass -File scripts/qa-env.ps1 -Action time -Now 2026-12-15T22:07
```

現在時間預設是固定的，不會往前走。下列環境變數在啟動前設定，`-Action time` 重啟後會保留：

| 環境變數 | 說明 |
| --- | --- |
| `STOCKWASH_FIXED_NOW_TICKS=true` | 時間從 `-Now` 開始正常前進，用來測報價過期、來源恢復 |
| `QA_SCHEDULER_ENABLED=true` | 開啟排程，用來測條件通知：盤中每 30 秒檢查、收盤判斷、啟動與喚醒時補做 |
| `QA_KEEPALIVE_URL=http://localhost:8080` | 開啟自我喚醒，呼叫測試環境自己的 `/api/health/wake`；空白（預設）不呼叫 |
| `QA_KEEPALIVE_INTERVAL=PT1M` | 自我喚醒的間隔，預設 `PT10M`（10 分鐘） |

沒有加 `-Fixtures` 時行為和以前相同，仍連真實來源。

### 回測與每週調整的設定

預設需要 430 個交易日的歷史。啟動前設定下列環境變數可以縮小規模，`-Action time` 重啟後會保留；`time` 之前重新設定的值優先。
實際使用的值會列在每次執行的 `settings`。

| 環境變數 | 預設 | 說明 |
| --- | --- | --- |
| `STOCKWASH_STRATEGY_BACKTEST_DAYS` | 250 | 選股日總數。需要的歷史是 180 ＋ 這個數字 |
| `STOCKWASH_STRATEGY_VALIDATION_DAYS` | 60 | 驗證期。調整期 ＝ 總數 − 驗證期 − 1 |
| `STOCKWASH_STRATEGY_MIN_TUNING_TRADES` | 300 | 候選在調整期的最低筆數 |
| `STOCKWASH_STRATEGY_MIN_VALIDATION_TRADES` | 100 | 候選在驗證期的最低筆數 |
| `STOCKWASH_STRATEGY_ROLLBACK_MIN_RESULTS` | 50 | 累積幾筆實際結果後開始檢查自動退回 |
| `STOCKWASH_STRATEGY_COST_PCT` | 0.585 | 來回成本（%） |

```powershell
$env:STOCKWASH_STRATEGY_BACKTEST_DAYS = "20"; $env:STOCKWASH_STRATEGY_VALIDATION_DAYS = "8"

# 先完成一次每日篩選（才有資料日），再把時間換到 21:30 以前或週末，觸發調整
curl.exe -X POST -H "Authorization: Bearer qa-local-trigger" http://localhost:18080/api/strategy/tuning-runs
```

本機測試環境的管理憑證是 `qa-local-admin-token-for-tests-only`。

### 我的策略（007）的設定

每日選股發布後會接著補公司事件、報酬指數和快照（快照數 ＝ 試算天數 ＋ 1）。也可以手動觸發：
`curl.exe -X POST -H "Authorization: Bearer qa-local-trigger" http://localhost:18080/api/my-strategy/snapshot-runs`。

| 環境變數 | 預設 | 說明 |
| --- | --- | --- |
| `STOCKWASH_LAB_TRIAL_DAYS` | 250 | 試算的選股日數。快照、歷史都跟著縮小；每個快照日仍要有約 128 個交易日的股價 |
| `STOCKWASH_LAB_COST_PCT` | 0.585 | 來回成本（%） |
| `STOCKWASH_LAB_LIMIT_PER_MINUTE` | 10 | 每個 IP 每分鐘的試算次數 |
| `STOCKWASH_LAB_LIMIT_PER_HOUR` | 60 | 每個 IP 每小時 |
| `STOCKWASH_LAB_LIMIT_GLOBAL_PER_HOUR` | 200 | 全站每小時 |

### 資料檔

UTF-8 的 CSV（Excel 存的 BOM 可以），第一列是欄位名稱，`#` 開頭是註解。修改後約 1 秒生效，不必重啟。
`stocks.csv` 和 `prices.csv` 必填，其他檔案沒有就當作沒有資料。格式有錯時，來源會回 500，原因在 `sources` 容器的 log。

共同規則：

- `date` 可寫單日 `2026-12-14`，或範圍 `2026-01-05..2026-12-14`。範圍只展開平日，並跳過 `holidays.csv`。
- 同一天同一檔出現多次時，後面的列蓋掉前面的。所以先用範圍寫底，再寫要測的那幾天。
- 某個來源在某天一列都沒有，就會回覆真實來源的「沒有資料」，等於非交易日或尚未公布。

| 檔案 | 欄位 | 說明 |
| --- | --- | --- |
| `stocks.csv` | `code,name,exchange` | `exchange` 是 `TWSE` 或 `TPEX`。可放 ETF 等非普通股，驗證有沒有被排除 |
| `holidays.csv` | `date` | 範圍展開時要跳過的日子 |
| `prices.csv` | `date,code,open,high,low,close,volume,amount,step` | `close` 空白代表當天沒有成交，來源仍會列出該檔。開高低空白等於收盤價。`amount` 是成交金額（元），空白等於收盤價 × 股數。`step` 是範圍內每個交易日的價格增減 |
| `institutional.csv` | `date,code,foreign,trust,dealer` | 外資、投信、自營商買賣超股數，合計自動計算 |
| `margin.csv` | `date,code,margin,margin_prev,short,short_prev` | 融資、融券的今日與前日餘額 |
| `valuation.csv` | `date,code,pe,yield,pb` | `pe` 空白代表沒有本益比 |
| `revenue.csv` | `year_month,code,revenue,mom,yoy` | `year_month` 寫 `2026-11`。只放最新月份 |
| `macro.csv` | `year_month,leading,coincident,lagging,score,light` | 景氣指標，至少兩個月才有增減 |
| `minutes.csv` | `date,code,time,open,high,low,close` | Yahoo 1 分鐘線。`time` 可寫 `09:42` 或 `09:00..13:24`；價格全空代表那一分鐘沒有成交；整天沒有列代表 Yahoo 查無資料 |
| `quotes.csv` | `source,code,date,time,price,reference,reference_date,z` | 即時報價，見下方 |
| `faults.csv` | `source,date,mode` | 來源故障，見下方。`date` 空白代表所有日期 |
| `events.csv` | `date,code,type,prev_close,reference` | 007 公司事件。`type`：`DIVIDEND`（除權息）、`CAPITAL_REDUCTION`、`PAR_VALUE_CHANGE`、`SPLIT`（只有上市）。`date` 是除權息日或恢復買賣日，只能寫單日。還原係數 ＝ `prev_close` ÷ `reference` |
| `index_tr.csv` | `date,close,step` | 007 加權股價報酬指數（含股利）。沒有這個檔時，每個有股價的日子都是 40,000 |

準備資料時要注意：

- 第一次執行要補 180 個交易日，所以股價（上市、上櫃都要有）和法人資料至少要涵蓋 180 個交易日，融資融券至少 20 日。用範圍寫一列就夠。
- 完整性檢查是「普通股檔數比前一個交易日少 10% 以上」。案例只有幾檔時，少一檔就會超過。停牌請把 `close` 留空，不要刪掉那一列。
- 走勢完全平坦或完全直線時，RSI、MACD 會落在邊界值。要讓分數明確，請像範例一樣用兩段不同的 `step`。

### 即時報價

每個來源、每檔股票一筆，後面的列蓋掉前面的。沒有列出的股票，來源會回覆查無資料。美股代號不必寫進 `stocks.csv`。

- `source`：`FUGLE`、`TWSE_MIS`（台股），`YAHOO`、`ALPACA`（美股）。
- `date`、`time`：成交日期與時間，台股是台北時間，美股是紐約時間。`price` 空白代表當天還沒有成交。
- `reference`：比較基準，`ALPACA` 不使用。`reference_date` 是基準所屬的交易日，空白等於 `date`，只有 `YAHOO` 使用。
- `z`：MIS 的 `z` 欄位，空白是 `-`（真實來源盤中常見），成交價另外放在 `trade`。

富果的 `lastPrice`、`previousClose` 固定回 9999，用來確認程式沒有取錯欄位。

### 模擬故障與查看推播

`source` 用 API `failedSource` 的同一組代號：`TWSE_PRICE`、`TPEX_PRICE`、`TWSE_INSTITUTIONAL`、`TPEX_INSTITUTIONAL`、
`TWSE_MARGIN`、`TPEX_MARGIN`、`TWSE_VALUATION`、`TPEX_VALUATION`、`TWSE_REVENUE`、`TPEX_REVENUE`、`MACRO`、`YAHOO_MINUTE`、`TELEGRAM`。
即時報價另有 `FUGLE`、`TWSE_MIS`、`YAHOO`、`ALPACA`，支援 `error`、`timeout`、`pending`，`date` 請留空白。
007 另有 `TWSE_EVENT`、`TPEX_EVENT`（`date` 對應查詢期間的第一天）和 `TWSE_INDEX_TR`（`date` 請留空白），支援 `error`、`timeout`、`pending`。

| `mode` | 行為 |
| --- | --- |
| `error` | 回 HTTP 500 |
| `timeout` | 收到請求後 30 秒不回應。`TELEGRAM` 用來模擬「不確定有沒有送達」 |
| `pending` | 回覆「沒有資料」（尚未公布） |
| `partial` | 只回前一半的資料 |
| `wrong_date` | 回覆的日期是前一天 |

`pending`、`partial`、`wrong_date` 對 `MACRO`、`TELEGRAM` 沒有作用，`wrong_date` 只影響有日期的來源。

控制介面在 `http://localhost:18081`：

| 請求 | 用途 |
| --- | --- |
| `GET /__control/messages` | 收到的 Telegram 訊息：`chatId`、`text`、`receivedAt`、`delivered`（`error` 時為 `false`） |
| `POST /__control/faults` | 設定故障，body 是陣列，例如 `[{"source":"TPEX_PRICE","date":"2026-12-14","mode":"pending"}]`。設定後以這裡為準，不再看 `faults.csv`；送 `[]` 代表全部正常 |
| `POST /__control/quotes` | 執行中更換全部即時報價，body 是陣列，欄位和 `quotes.csv` 相同，值用字串。設定後不再看 `quotes.csv` |
| `GET /__control/requests` | 各路徑被呼叫的次數 |
| `POST /__control/subscriber` | `{"enabled": false}` 讓 app 找不到訂閱者。要在 app 啟動前設定才有效 |
| `POST /__control/reset` | 清空訊息、次數、故障和報價設定 |

假服務固定有一個訂閱者（chat id `1001`），app 啟動後會自動綁定，所以第一則訊息是「已綁定成功」，篩選推播在它之後。

## 目前的雲端部署

後端在 Render、資料庫在 Supabase、前端在 GitHub Pages，都從 `main` 的原始碼建置。合併到 `main` 不會上線，
要在 Render 選 Manual Deploy，並在 `stock` 的 Actions 手動執行前端部署。步驟見 [deploy/DEPLOY.md](deploy/DEPLOY.md)。
`deploy-backend.yml`（版本標籤部署）目前不能用。
