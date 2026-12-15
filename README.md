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

## 每日訊號篩選

`POST /api/screener/runs` 觸發一次（需要憑證，環境變數 `STOCKWASH_SCREENER_TRIGGER_TOKEN`；沒設定就拒絕所有觸發），工作在背景執行，
用 `GET /api/screener/runs/{id}` 查進度。正式環境由 `.github/workflows/daily-screener.yml` 在平日晚上觸發。
第一次執行會補 180 個交易日的歷史，每個來源的每一天存檔一次，中斷後再觸發會接著做。

## 固定資料模式（QA）

所有外部來源（證交所、櫃買中心、Yahoo、國發會、Telegram）改連假服務 `qa/fake-sources/server.py`，
它依請求的日期從 CSV 讀資料，用和真實來源相同的格式回覆。可執行的最小範例在 `qa/fixtures-example/`。

```powershell
# 啟動，並指定程式認定的現在時間（台北時間）
powershell -ExecutionPolicy Bypass -File scripts/qa-env.ps1 -Action up -Id 003 -Sha256 <SHA-256> -Fixtures qa/fixtures-example -Now 2026-12-14T22:07

# 觸發每日篩選。qa-local-trigger 只給本機測試環境使用
curl.exe -X POST -H "Authorization: Bearer qa-local-trigger" http://localhost:18080/api/screener/runs

# 只換時間並重啟 app，資料庫保留
powershell -ExecutionPolicy Bypass -File scripts/qa-env.ps1 -Action time -Now 2026-12-15T22:07
```

現在時間是固定的，不會往前走。沒有加 `-Fixtures` 時行為和以前相同，仍連真實來源。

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
| `faults.csv` | `source,date,mode` | 來源故障，見下方。`date` 空白代表所有日期 |

準備資料時要注意：

- 第一次執行要補 180 個交易日，所以股價（上市、上櫃都要有）和法人資料至少要涵蓋 180 個交易日，融資融券至少 20 日。用範圍寫一列就夠。
- 完整性檢查是「普通股檔數比前一個交易日少 10% 以上」。案例只有幾檔時，少一檔就會超過。停牌請把 `close` 留空，不要刪掉那一列。
- 走勢完全平坦或完全直線時，RSI、MACD 會落在邊界值。要讓分數明確，請像範例一樣用兩段不同的 `step`。

### 模擬故障與查看推播

`source` 用 API `failedSource` 的同一組代號：`TWSE_PRICE`、`TPEX_PRICE`、`TWSE_INSTITUTIONAL`、`TPEX_INSTITUTIONAL`、
`TWSE_MARGIN`、`TPEX_MARGIN`、`TWSE_VALUATION`、`TPEX_VALUATION`、`TWSE_REVENUE`、`TPEX_REVENUE`、`MACRO`、`YAHOO_MINUTE`、`TELEGRAM`。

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
| `GET /__control/requests` | 各路徑被呼叫的次數 |
| `POST /__control/subscriber` | `{"enabled": false}` 讓 app 找不到訂閱者。要在 app 啟動前設定才有效 |
| `POST /__control/reset` | 清空訊息、次數和故障設定 |

假服務固定有一個訂閱者（chat id `1001`），app 啟動後會自動綁定，所以第一則訊息是「已綁定成功」，篩選推播在它之後。

## 目前的雲端部署

Render 上的原型仍是前後端分開：推送版本標籤（`v*`）會觸發
`.github/workflows/deploy-backend.yml`。合併到 `main` 不會上線。
