-- 007-1：我的策略的試算引擎。只新增資料表與一列鎖，不改舊資料。

-- 除權息、減資、面額變更、ETF 分割。還原係數 = 前收盤價 ÷ 參考價，載入時才計算
CREATE TABLE corporate_event (
    code VARCHAR(10) NOT NULL,
    event_date DATE NOT NULL,
    event_type VARCHAR(20) NOT NULL,
    prev_close DECIMAL(18,4) NOT NULL,
    reference_price DECIMAL(18,4) NOT NULL,
    -- TWSE 或 TPEX：重抓一段期間時只取代同一個來源的事件
    exchange VARCHAR(10) NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT pk_corporate_event PRIMARY KEY (code, event_date, event_type)
);
CREATE INDEX idx_corporate_event_date ON corporate_event(event_date);

-- 每個事件來源抓到哪一天（含）
CREATE TABLE corporate_event_progress (
    source VARCHAR(30) PRIMARY KEY,
    fetched_through DATE NOT NULL,
    updated_at TIMESTAMP NOT NULL
);

-- 每個交易日一列，內容是壓縮後的二進位資料；算法改變時提高 format_version 並整批重算
CREATE TABLE strategy_snapshot (
    snapshot_date DATE PRIMARY KEY,
    format_version INT NOT NULL,
    stock_count INT NOT NULL,
    payload BYTEA NOT NULL,
    created_at TIMESTAMP NOT NULL
);

-- 快照工作自己的鎖（1 = 每日選股、2 = 每週調整）
INSERT INTO screener_lock (id) VALUES (3);
