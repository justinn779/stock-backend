# 後端專案簡介

每份需求開新對話時先讀這份，它取代 `stock/HANDOFF.md` 的後端部分。內容以 2026-12-22 的 `req/005-ui-cleanup` 為準。
程式改了就順手更新這份，尤其是「已知陷阱」。

## 1. 架構

- Java 17、Spring Boot 4、Maven wrapper、Flyway。單一 jar，React build 也包在裡面（`target/classes/static`），由 `scripts/package.ps1` 打包。
- 正式環境：後端在 Render 免費方案（美國維吉尼亞，512MB、0.1 CPU）；資料庫是 Supabase PostgreSQL（東京）；前端除了 jar 版，還有 GitHub Pages 版。
- 本機用 H2（`./data/stockwash`），測試用 H2 記憶體資料庫，QA 與正式環境用 PostgreSQL 16（`prod` profile，`ddl-auto: validate`）。
- 套件都在 `tw.justin.stockwash`，依功能分：`api`（共用端點）、`config`、`persistence`（JPA entity 與 repository），以及下表的各功能套件。

| 功能 | 套件／主要類別 |
| --- | --- |
| 台股全市場日資料（證交所、櫃買） | `market`：`MarketDataService`、`MarketHttpClient`（間隔與重試）、`HistoryBackfill`、`TwDailyRefresher` |
| 自選股的價格、籌碼、基本面、總經、大盤 | `price`、`chip`、`fundamental`、`macro`、`marketindex`，美股另有 `us*` 套件 |
| 評分（技術／籌碼／基本面／總經） | `scoring`：`ScoringService`、`ScoreFormula`、`StrategyParams` |
| 每日全市場篩選（003） | `screener`：`ScreenerRunService`、`ScreenerJob`、`SignalSelector`、`OutcomeService` |
| 回測與每週調整（004） | `strategy`：`TuningRunService`、`Tuner`、`Backtester`、`StrategyRollback` |
| 即時報價（010） | `quote`：`QuoteService`、`QuotePicker`、`QuoteViewer`、四個 `*QuoteFeed` |
| 條件通知／智慧單（006） | `smartorder`：`SmartOrderSchedulerService`、`ConditionEvaluator`、`RuleCheckStore`、`AlertMessage`、`TelegramNotifierService` |
| 交易時段、休市日、喚醒 | `schedule`：`MarketHoursService`、`MarketCalendar`、`KeepAliveService`、`DailyIngestionScheduler`；`api/HealthController` |
| 長時間工作的互斥 | `job`：`ExclusiveJob`、`JobLockStore`（資料庫鎖加心跳；1 篩選、2 調整、3 試算資料） |
| 我的策略（007-1，進行中） | `mystrategy`：資料 `StrategyDataService`（每日選股發布後補事件、報酬指數、快照 `SnapshotBuilder`）；試算 `TrialInput`→`TrialEngine`→`TrialSummary`；API `TrialService`（單執行緒排隊、記憶體結果、次數限制、每日選股開始時 `yieldToScreener`）、`TrialData`（壓縮快照放記憶體＋暫存檔，閒置 10 分鐘釋放）；條件清單 `TrialOptions`（`GET /options`，007-2，範圍要和 `TrialInput` 的檢查一致）；來源在 `market/EventReportClient` |
| 我的策略總覽（007-3） | `mystrategy`：`MyStrategyOverviewController`；今天的選股 `PicksService`（最新一天快照留記憶體，選股呼叫 `TrialEngine.selectOn`，和試算同一段）；範本 `TemplateInput`（匯入檢查）、`TemplateStore`、`TemplateService`（匯入後與每 15 分鐘檢查資料日，先算好 4 種金額的結果與同期大盤）；匯入腳本 `scripts/import-templates.ps1` |

API 合約以 `stock-spec/api.md` 為準，改 API 前先問 SA。

## 2. 時間、時區與排程

- **一律用注入的 `Clock`**（`config/ClockConfig`，時區台北）。不要寫 `LocalDate.now()` 這類沒有指定時區的「今天」，因為 Render 主機是 UTC。舊程式仍有幾處 `Instant.now()`，改到時順手換掉。
- 美股用 `MarketHoursService.NEW_YORK`（`America/New_York`），夏令、冬令由時區處理。美股的「今天」是紐約日期。
- QA 可以用 `STOCKWASH_FIXED_NOW` 固定時間。加上 `STOCKWASH_FIXED_NOW_TICKS=true` 時，時間會從那一刻開始前進。報價的 60 秒間隔用的是真實經過的時間（`nanoTime`），不受固定時鐘影響。
- 資料庫的時間欄位存 UTC 的 `TIMESTAMP`。寫入時用 `LocalDateTime.ofInstant(x, UTC)`，讀出時用 `toInstant(UTC)`。
- `stockwash.scheduler.enabled=false` 會讓所有排程方法直接返回。測試和 QA 預設都是關閉的；QA 要測時設 `QA_SCHEDULER_ENABLED=true`。

| 時間（台北） | 工作 |
| --- | --- |
| 週一～五 15:00 | 台股日資料（`DailyIngestionScheduler.refreshTwData`） |
| 週二～六 06:30 | 美股日資料 |
| 週一～五 15:15／週二～六 06:45 | 條件通知收盤判斷，台股／美股分開 |
| 每 30 秒 | 盤中檢查：盤中的市場先抓報價再判斷 |
| 每 60 秒 | Telegram `getUpdates` 輪詢，處理 `/start` 訂閱 |
| 每天 05:20 | 從證交所 OpenAPI 更新台股休市日 |
| 週一～五 22:10、22:50、23:40／週二～六 06:40 | 每日篩選自動觸發（`ScreenerSelfScheduler`，06:40 是最後一次機會；`stockwash.screener.self-schedule`，預設跟著 `scheduler.enabled`，測試一律關） |
| 每 10 分鐘 | 自我喚醒（呼叫公開網址的 `/api/health/wake`；用自己的計時執行緒，不走 `@Scheduled`） |

GitHub Actions 負責的排程（都在 `.github/workflows/`）：

- `daily-screener.yml`：每日篩選的備援（GitHub 常延後數小時，主要靠後端自己觸發），用 Bearer 憑證呼叫 `POST /api/screener/runs`，再等它完成。兩邊同時觸發會沿用同一筆。
- `weekly-tuning.yml`：每週調整。
- `wake-backend.yml`：開盤前喚醒，台北週一～五 08:40、21:10、22:10。

`deploy-backend.yml` 是**部署** workflow，任何 agent 都不能觸發。

## 3. 資料表與 migration

- Flyway 的 `src/main/resources/db/migration/V{n}__說明.sql`，目前到 V20（007-1：`corporate_event`、`corporate_event_progress`、`strategy_snapshot`、`screener_lock` 第 3 列）。**已經進 main 的 migration 不能改**，要改就新增下一號。
- 寫法要同時能在 H2 和 PostgreSQL 執行：避免用關鍵字當欄位名（V19 的休市日欄位因此叫 `holiday_date`），日期常數寫 `DATE '2026-01-01'`。
- 只新增資料表或可為空的欄位，不改舊資料，除非 spec 明寫。
- 新 migration 合併前，要用 QA 環境（PostgreSQL）啟動一次 jar，確認 Flyway 成功。
- 寫入頻繁的資料不要每次都寫資料庫，因為主機在美國、資料庫在東京，每次往返約 150ms 以上。做法是先放在記憶體，資料有改變或過了固定時間才寫（例如 `RuleCheckStore`、`QuoteService` 的存檔），而且要整批讀寫。
- 重要資料表：
  - 台股全市場日資料：`price_history`、`market_data_day`
  - 報價：`clean_quotes`、`raw_quotes`，raw 保留 7 天、clean 保留 30 天
  - 條件通知：`smart_order_rule`、`smart_order_trigger_log`
  - 休市日：`market_holiday`
  - 篩選與調整：`screener_*`、`strategy_*`
  - 自選股：`tracked_symbol`

## 4. 外部來源與逾時

- **外部 HTTP 一律用 `config/ExternalHttpClients`**。以前曾因為沒有設逾時，整個後端卡死。
  - `timeoutBuilder()`：連線 8 秒、讀取 15 秒；也可以自己指定逾時。
  - `quoteBuilder()`：8 秒，帶瀏覽器的 User-Agent。
  - `cookieBuilder()`：證交所要先拿首頁的 cookie 才會回資料。
- 台股日資料：證交所、櫃買中心、證交所 OpenAPI。同一個網站兩次請求之間有最短間隔，失敗會重試，間隔可以設定。
- 報價：富果 REST（`FUGLE_API_KEY`）、證交所 MIS、Yahoo chart、Alpaca snapshot（`ALPACA_API_KEY_ID`、`ALPACA_API_SECRET_KEY`）。
- 其他：國發會景氣指標、OECD 與 US Treasury（美股總經）、SEC EDGAR（內部人）、Telegram Bot API（`TELEGRAM_BOT_TOKEN`）。
- 所有來源的網址都能用 `STOCKWASH_*_BASE_URL` 覆寫。QA 的固定資料模式靠這個改連 `qa/fake-sources/server.py`，用法見 README「固定資料模式」。
- 金鑰只放在 Render 後台和 Josh 本機的 `local-env.ps1`，agent 不能讀取或輸出。`scripts/check-quote-sources.ps1` 可以在不印金鑰的情況下確認來源權限。

## 5. 測試與打包

- 測試：`./mvnw.cmd test`（約 3 分鐘，目前 153 項），PR 的 CI（`pr-check.yml`）也跑同一組。新功能要附測試。
- 測試寫法：
  - 外部來源用 `@MockitoBean` 換掉，或用 `com.sun.net.httpserver.HttpServer` 模擬回應。
  - 時間用 mock 的 `Clock`。
  - 整合測試用 `@SpringBootTest` 加上獨立的 H2 資料庫名稱，例如 `jdbc:h2:mem:alerts`。
  - 可以參考 `quote/QuoteFlowTest`、`smartorder/AlertFlowTest`。
- 打包：`powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/package.ps1 -Stage jar -Id <需求編號>`。
  - 會用 `../stock` 目前的 checkout build React，兩邊有未提交的變更就拒絕打包。
  - 產出 `dist/<Id>/app.jar` 和 `build-info.json`，裡面有兩邊的 commit 和 SHA-256。
  - 打包前確認 `../stock` 停在 PM 指定的前端 commit。不要切換別人的分支。
- QA 環境：`scripts/qa-env.ps1 -Action up -Id <Id> -Sha256 <SHA>`，網址 `http://localhost:18080`。加 `-Fixtures <資料夾> -Now <時間>` 就是固定資料模式。用完要 `-Action down`。
- 部署：不再打包部署檔，Render 從 main 建置。`package.ps1` 只用 `-Stage jar` 產生測試用的 jar。正式部署由 Josh 進行。
- PowerShell 腳本在本機用 `powershell.exe` 執行（沒有 `pwsh`）。含中文的 `.ps1` 要存成 UTF-8 with BOM。

## 6. 已知陷阱

- **Render 免費方案會休眠**：閒置約 15 分鐘後整個行程停掉，排程都不會跑。006 用兩層保護：
  - 每 10 分鐘從公開網址呼叫自己。網址讀 `RENDER_EXTERNAL_URL`，呼叫 localhost 沒有用。
  - GitHub 排程在開盤前備援。
  - 醒來時（喚醒端點、啟動完成）補做錯過的收盤判斷，靠 `eod_judged_date` 避免重複。
  - 每月 750 小時剛好夠一個服務 24 小時開著；再加一個 Render 服務就不夠了。
- **資源很少**（512MB、0.1 CPU）：
  - 長時間的工作（篩選、回測、補歷史）要放背景，並用 `ExclusiveJob` 互斥。
  - 不要一次把大量資料載入記憶體。
  - Spring 的 `@Scheduled` 只有一個執行緒：排程方法只把工作交給自己的執行緒就返回（參考 `SmartOrderSchedulerService`），不能在上面等網路。`DailyIngestionScheduler` 仍是同步的，跑的時候其他 `@Scheduled` 都會等；自我喚醒因此改用自己的計時執行緒（2026-12-24 美股日資料擋住喚醒，Render 休眠）。
- **美國主機連台灣來源**：
  - 回應跨洲傳輸比較慢，背景工作的讀取逾時要放寬（`cookieBuilder` 可以指定）。
  - 證交所會擋太密集的請求，要保留請求間隔。
  - MIS 在盤中會讓非瀏覽器的 User-Agent 等一分鐘以上才回應，開盤後也常常 8 秒內沒有回應。
- **010 報價規則**（`quote` 套件）：
  - 不取平均，採用單一來源：台股富果為主、MIS 備援與檢查；美股 Yahoo 為主、Alpaca 備援與檢查。
  - 富果用 `lastTrade`，不能用含試撮的 `lastPrice`。
  - MIS 的 `z` 常是 `-`，要用 `trade`；MIS 的成交時間會落後 1～3 分鐘。
  - Alpaca 只採用紐約時間 09:30～16:00 的成交。
  - 台股的基準價優先用 MIS 的 `y`（交易所基準價，除權息日正確）。
  - 狀態有 `OK`、`STALE`（5 分鐘）、`MISMATCH`（2%）、`CLOSED`、`NO_DATA`。報價狀態在讀取時才計算。
  - 新增自選股或規則時，立刻在背景抓那一檔。
- **使用者看得到的名稱（005 改名）**：
  - 網頁與 Telegram 一律用新名稱：每日清單（不是今日訊號）、評分、目標幅度、回測成功率、入選最低分數（不是進榜門檻）、本檔評分（`IndicatorKey` 的 label）、條件通知（不是智慧單）、盤後條件／盤中條件。log、註解、類別與 API 路徑（`smart-order`）照舊。
  - `IndicatorKey` 的列舉名稱存在規則的 JSON 裡，只能改 label，不能改名稱。
  - 舊資料裡的「進榜門檻」不改寫，由 `StrategyTexts.renameLegacy` 在 `StrategyStore`、`TuningRunStore` 讀出時替換。新增讀取 `change_summary`、`candidate_change` 的地方也要經過它。
  - 每日清單推播第二行固定是 `ScreenerNotifier.LOSS_WARNING`（「過去一年回測為虧損，僅供觀察」）。超過 4096 字時只縮短理由，標的、成績警示、系統警告、警語都不省略。
- **006 條件通知**：
  - 規則依市場分開判斷，`armedDate` 是該市場的當地日期。
  - 盤中檢查用到報價的條件時，報價不是 `OK` 就整條不判斷，原因記在最後一次檢查。只有「報價已過期」「報價來源不一致」會寫觸發紀錄，每條規則每種原因每天一筆。
  - Telegram 訊息不能出現條件代碼。
  - 盤中檢查的「已排隊」旗標要等檢查做完才清掉（`queueIntraday`）。如果太早清，同時進來的喚醒會再排一次，同一條規則就多送一則通知。
- **休市日**：
  - 台股從證交所每天更新；美股要每年手動新增下一年的 NYSE 休市日（新增 migration）。
  - 某一年沒有資料時，平日都當交易日。
  - 美股提早收盤（13:00）的日子仍當作 16:00 收盤。
- **證交所 OpenAPI 的回應沒有標示字元集**，要用位元組讀取、再以 UTF-8 解析。
- **PostgreSQL 驗證**：`PostgresV20Test` 平常略過；設定 `STOCKWASH_PG_TEST_URL`（空的 PostgreSQL，帳密 stockwash）才執行，檢查 V1～V20 與讀快照用二進位格式（pgjdbc 預設前 4 次用文字，`SnapshotStore` 已強制二進位，log 會印傳輸格式）。
- **007 試算設定**（QA 可縮小）：`STOCKWASH_LAB_TRIAL_DAYS`（250，快照數 = 這個 + 1）、`STOCKWASH_LAB_COST_PCT`（0.585）、`STOCKWASH_LAB_LIMIT_PER_MINUTE`（10）、`STOCKWASH_LAB_LIMIT_PER_HOUR`（60）、`STOCKWASH_LAB_LIMIT_GLOBAL_PER_HOUR`（200）。次數限制的 IP 取 `X-Forwarded-For` 最右邊的值。
- **007 事件來源**：查無資料時證交所回「沒有符合條件的資料」、櫃買回空 `data`，其他都算失敗。欄位依標題找（見 `EventTableReader`）。會觸發每日選股的測試要設 `stockwash.my-strategy.data-sync-enabled=false`，否則會連到真的證交所。
- **007-3 範本**：V21 三張表（`my_strategy_template`、`_result`、`_state`）。結果存 `TrialResult` 的 JSON 文字，用 Spring 的 Jackson 3 `JsonMapper` 寫讀（Jackson 2 沒有 `java.time`）。匯入沒變的範本保留舊結果；每日選股、每週調整、快照更新執行中不算。沒開排程時（QA），`GET /templates` 每 15 分鐘順便觸發一次檢查。
- 美股盤中按「更新」，會把當天還沒收盤的日線存進資料庫。報價邏輯會把收盤前存的日線排除，但其他地方讀日線時要注意。
- 舊的 `/api/*/run` 端點用 GET 觸發抓取，是歷史包袱（見 `api.md` 末段），不要再新增這種寫法。
