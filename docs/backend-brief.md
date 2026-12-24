# 後端專案簡介

每份需求開新對話時先讀這份（取代 `stock/HANDOFF.md` 的後端部分），以 2026-12-24 的 main 為準。改了程式就順手更新，尤其是「已知陷阱」；全文維持 1 萬字元內。

## 1. 架構

- Java 17、Spring Boot 4、Maven wrapper、Flyway。單一 jar，React build 包在 `target/classes/static`，由 `scripts/package.ps1` 打包。
- 正式環境：Render 免費方案（美國，512MB、0.1 CPU）＋ Supabase PostgreSQL（東京）；前端另有 GitHub Pages 版。
- 本機 H2（`./data/stockwash`）、測試 H2 記憶體、QA 與正式 PostgreSQL 16（`prod` profile，`ddl-auto: validate`）。
- 套件在 `tw.justin.stockwash`：`api`、`config`、`persistence`，以及：

| 功能 | 套件／主要類別 |
| --- | --- |
| 台股全市場日資料 | `market`：`MarketDataService`、`MarketHttpClient`（間隔與重試）、`HistoryBackfill`、`TwDailyRefresher` |
| 自選股價格、籌碼、基本面、總經、大盤 | `price`、`chip`、`fundamental`、`macro`、`marketindex`，美股 `us*` |
| 評分 | `scoring`：`ScoringService`、`ScoreFormula`、`StrategyParams` |
| 每日篩選（003） | `screener`：`ScreenerRunService`、`ScreenerJob`、`SignalSelector`、`OutcomeService` |
| 回測與每週調整（004） | `strategy`：`TuningRunService`、`Tuner`、`Backtester` |
| 即時報價（010） | `quote`：`QuoteService`、`QuotePicker`、四個 `*QuoteFeed` |
| 條件通知（006） | `smartorder`：`SmartOrderSchedulerService`、`ConditionEvaluator`、`RuleCheckStore`、`TelegramNotifierService`、`RuleHistoryBackfill`（008） |
| 交易時段、休市日、喚醒 | `schedule`：`MarketHoursService`、`MarketCalendar`、`KeepAliveService`、`DailyIngestionScheduler` |
| 長時間工作互斥 | `job`：`ExclusiveJob`、`JobLockStore`（資料庫鎖＋心跳；1 篩選、2 調整、3 試算資料） |
| 我的策略（007） | `mystrategy`：資料 `StrategyDataService`→`SnapshotBuilder`；試算 `TrialInput`→`TrialEngine`→`TrialSummary`，`TrialService` 排隊、`TrialData` 快取；條件清單 `TrialOptions`；總覽 `PicksService`、`TemplateService` |

API 合約以 `stock-spec/api.md` 為準，改 API 前先問 SA。

## 2. 時間與排程

- **一律用注入的 `Clock`**（台北時區）；Render 是 UTC，不要用沒指定時區的 `now()`。美股用 `MarketHoursService.NEW_YORK`。
- QA 用 `STOCKWASH_FIXED_NOW` 固定時間，加 `STOCKWASH_FIXED_NOW_TICKS=true` 會往前走。
- 資料庫時間欄位存 UTC `TIMESTAMP`（`LocalDateTime.ofInstant(x, UTC)`）。
- `stockwash.scheduler.enabled=false` 讓排程直接返回；測試與 QA 預設關，QA 用 `QA_SCHEDULER_ENABLED=true` 開。
- 資料日：平日 14:00 前算前一個平日（`TwDates.dataDate`）。

| 時間（台北） | 工作 |
| --- | --- |
| 週一～五 15:00／週二～六 06:30 | 台股／美股日資料（`DailyIngestionScheduler`，同步） |
| 週一～五 15:15／週二～六 06:45 | 條件通知收盤判斷 |
| 每 30 秒／60 秒 | 盤中檢查／Telegram 輪詢 |
| 每天 05:20 | 更新台股休市日 |
| 週一～五 22:10、22:50、23:40／週二～六 06:40 | 每日篩選自動觸發（`ScreenerSelfScheduler`，06:40 是最後一次機會；開關 `stockwash.screener.self-schedule`，預設跟著 `scheduler.enabled`，測試一律關） |
| 每 10 分鐘 | 自我喚醒（自己的計時執行緒，不走 `@Scheduled`） |

GitHub Actions（`.github/workflows/`）：`daily-screener.yml`（每日篩選的備援，GitHub 常延後數小時；`POST /api/screener/runs` 並等完成，和後端同時觸發會沿用同一筆）、`weekly-tuning.yml`、`strategy-snapshot.yml`（補策略快照）、`wake-backend.yml`，共用 `.github/scripts/run-job.sh`。`deploy-backend.yml` 是部署，agent 不能觸發。

## 3. 資料表與 migration

- `db/migration/V{n}__說明.sql`，目前到 V22（008 通知紀錄的規則快照）。**進 main 的 migration 不能改**，要改就加下一號。
- 要同時能在 H2 和 PostgreSQL 跑：不用關鍵字當欄位名、日期寫 `DATE '2026-01-01'`。只新增表或可為空的欄位。
- 新 migration 合併前用 QA（PostgreSQL）啟動一次確認 Flyway。
- 主機在美國、資料庫在東京（往返約 150ms）：頻繁寫入先放記憶體，有變才整批寫（`RuleCheckStore`、`QuoteService`）。
- 重要表：`price_history`、`market_data_day`、`clean_quotes`／`raw_quotes`、`smart_order_*`、`market_holiday`、`screener_*`、`strategy_*`、`tracked_symbol`、`stock_listing`。

## 4. 外部來源

- **外部 HTTP 一律用 `ExternalHttpClients`**：`timeoutBuilder()`（連線 8 秒、讀取 15 秒）、`quoteBuilder()`、`cookieBuilder()`（證交所要先拿 cookie）。
- 台股：證交所、櫃買、證交所 OpenAPI，同網站有最短間隔與重試。報價：富果、MIS、Yahoo、Alpaca。其他：國發會、OECD、Treasury、SEC EDGAR、Telegram。
- 網址都能用 `STOCKWASH_*_BASE_URL` 覆寫，QA 固定資料模式靠它連 `qa/fake-sources/server.py`。
- 金鑰只在 Render 後台與 Josh 的 `local-env.ps1`，agent 不能讀或輸出。

## 5. 測試與打包

- `./mvnw.cmd test`（約 5 分鐘、約 300 項），CI（`pr-check.yml`）跑同一組。新功能要附測試。
- 外部來源用 `@MockitoBean` 或 `com.sun.net.httpserver.HttpServer` 模擬；時間用 mock `Clock`；整合測試 `@SpringBootTest` 配獨立 H2 名稱。參考 `smartorder/AlertFlowTest`。
- 打包：`powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/package.ps1 -Stage jar -Id <Id> -FrontendRepo <stock 目錄>`，產出 `dist/<Id>/app.jar` 與 SHA-256。前端目錄要停在指定 commit 且沒有未提交變更；不要切別人的分支，需要時自己開 worktree。同一個前端目錄不要兩人同時打包（`npm ci` 會互相清掉）。
- QA 環境：`scripts/qa-env.ps1 -Action up -Id <Id> -Sha256 <SHA>`（`http://localhost:18080`），用完 `-Action down`。
- 部署：Render 從 main 建置，由 Josh 進行。含中文的 `.ps1` 存 UTF-8 with BOM。

## 6. 已知陷阱

- **Render 會休眠**：15 分鐘沒有外部請求就停掉。保護：每 10 分鐘從公開網址（`RENDER_EXTERNAL_URL`）呼叫自己、GitHub 開盤前喚醒、醒來時補做錯過的收盤判斷（`eod_judged_date`）。每月 750 小時只夠一個服務。
- **`@Scheduled` 只有一個執行緒**：排程方法只把工作交給自己的執行緒就返回，不能在上面等網路。`DailyIngestionScheduler` 仍同步，跑的時候其他排程都要等；所以喚醒用自己的計時執行緒（12-24 美股日資料擋住喚醒而休眠）。
- **資源少**：長工作放背景並用 `ExclusiveJob` 互斥，不要一次載入大量資料。
- **美國連台灣來源**：較慢，背景工作逾時要放寬；證交所擋密集請求；MIS 盤中常 8 秒內不回。
- **010 報價**：單一來源不取平均（台股富果、美股 Yahoo，MIS／Alpaca 備援與檢查）。富果用 `lastTrade`；MIS 用 `trade`，基準價用 `y`；Alpaca 只採 09:30～16:00。狀態 `OK`／`STALE`（5 分鐘）／`MISMATCH`（2%）／`CLOSED`／`NO_DATA`，讀取時計算。
- **005 名稱**：網頁與 Telegram 用新名稱（每日清單、評分、入選最低分數、條件通知…），log 與 API 路徑照舊。`IndicatorKey` 名稱存在規則 JSON，只能改 label。舊資料的「進榜門檻」由 `StrategyTexts.renameLegacy` 讀出時替換。推播第二行固定是 `ScreenerNotifier.LOSS_WARNING`。
- **006 條件通知**：依市場分開判斷；報價不是 `OK` 就整條不判斷；訊息不能出現條件代碼；`queueIntraday` 的已排隊旗標要等檢查做完才清，否則同時的喚醒會多送一則。
- **休市日**：台股每天更新；美股每年手動加下一年（新 migration）；沒有資料的年份平日都算交易日。
- **證交所 OpenAPI 沒標字元集**：用位元組讀、以 UTF-8 解析。
- **PostgreSQL 驗證**：`PostgresV20Test` 要設 `STOCKWASH_PG_TEST_URL` 才跑；`SnapshotStore` 強制二進位傳輸。
- **007 試算設定**：`STOCKWASH_LAB_TRIAL_DAYS`（250，快照數 = 這個 + 1）、`_COST_PCT`、`_LIMIT_*`。次數限制的 IP 取 `X-Forwarded-For` 最右邊。
- **007 400 訊息**：直接顯示給使用者，不能有欄位代號（代號只放 `field`），用 `FieldLabels`。條件數值範圍來自 `TrialOptions.indicator`，`GET /options` 和檢查用同一份。範本匯入只給管理者，保留代號。
- **008 規則股票**：每天抓資料的範圍是 `market/FetchTargets`（自選股 ∪ 啟用中的個股規則），新的每日抓取要用它，不要直接讀 `tracked_symbol`；網頁的自選股清單與 `/api/quotes` 只看自選股。新增或修改規則時日線不到 20 筆，`RuleHistoryBackfill` 在背景補一次；會建立個股規則的整合測試要把它換成 mock，否則會連到真的證交所。
- **008 通知紀錄**：寫入時用 `SmartOrderTriggerLog.withRule(rule)` 複製規則名稱、範圍、市場、代號；V22 之前的紀錄是 null。
- **007 快照與歷史**：快照只能建在已有日線的交易日上；每日選股只補 `STOCKWASH_SCREENER_BACKFILL_DAYS` 個交易日（預設 180，正式環境 12-24 起設 260）。不足 251 天時 `readyDate` 為空，範本與大盤不算，進度訊息會寫「可用交易日只有 N 天」。
- **007 補快照時段**：選股發布後自動補；平日 21:30 後只算最新一天。手動觸發（`POST /api/my-strategy/snapshot-runs`）若碰上自動的那次，會沿用同一筆並接著補齊（`bulkWanted`）。
- **007 11% 檢查**：只記警告。資料中途第一次成交的股票，前 5 個交易日不檢查（新上市沒有漲跌幅限制）。
- **007 事件來源**：證交所「沒有符合條件的資料」、櫃買空 `data` 算查無；欄位依標題找。會觸發每日選股的測試要設 `stockwash.my-strategy.data-sync-enabled=false`。
- **007-3 範本**：結果存 JSON，用 Spring 的 Jackson 3 `JsonMapper`（Jackson 2 沒有 `java.time`）。沒變的範本保留舊結果；選股、調整、快照執行中與使用者試算時不算。
- 美股盤中按「更新」會存入未收盤日線，讀日線時注意。舊的 `GET /api/*/run` 是歷史包袱，不要再新增。
