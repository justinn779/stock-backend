-- 006：交易日行事曆與條件通知的最後一次檢查。只新增資料表和欄位，不改舊資料。

-- 平日的全日休市日（週末不列）。台股依證交所公告（2026、2027），之後每天從證交所 OpenAPI 更新；
-- 美股依 NYSE 公告（2026、2027）。美股提早收盤日不在這裡。
CREATE TABLE market_holiday (
    market VARCHAR(10) NOT NULL,
    holiday_date DATE NOT NULL,
    note VARCHAR(100),
    CONSTRAINT pk_market_holiday PRIMARY KEY (market, holiday_date)
);

INSERT INTO market_holiday (market, holiday_date, note) VALUES
    ('TW', DATE '2026-01-01', '中華民國開國紀念日'),
    ('TW', DATE '2026-02-12', '市場無交易'),
    ('TW', DATE '2026-02-13', '市場無交易'),
    ('TW', DATE '2026-02-16', '農曆除夕及春節'),
    ('TW', DATE '2026-02-17', '農曆除夕及春節'),
    ('TW', DATE '2026-02-18', '農曆除夕及春節'),
    ('TW', DATE '2026-02-19', '農曆除夕及春節'),
    ('TW', DATE '2026-02-20', '農曆除夕及春節'),
    ('TW', DATE '2026-02-27', '和平紀念日'),
    ('TW', DATE '2026-04-03', '兒童節及民族掃墓節'),
    ('TW', DATE '2026-04-06', '兒童節及民族掃墓節'),
    ('TW', DATE '2026-05-01', '勞動節'),
    ('TW', DATE '2026-06-19', '端午節'),
    ('TW', DATE '2026-09-25', '中秋節'),
    ('TW', DATE '2026-09-28', '孔子誕辰紀念日/ 教師節'),
    ('TW', DATE '2026-10-09', '國慶日'),
    ('TW', DATE '2026-10-26', '臺灣光復暨金門古寧頭大捷紀念日'),
    ('TW', DATE '2026-12-25', '行憲紀念日'),
    ('TW', DATE '2027-01-01', '中華民國開國紀念日'),
    ('TW', DATE '2027-02-02', '市場無交易'),
    ('TW', DATE '2027-02-03', '市場無交易'),
    ('TW', DATE '2027-02-04', '農曆除夕及春節'),
    ('TW', DATE '2027-02-05', '農曆除夕及春節'),
    ('TW', DATE '2027-02-08', '農曆除夕及春節'),
    ('TW', DATE '2027-02-09', '農曆除夕及春節'),
    ('TW', DATE '2027-02-10', '農曆除夕及春節'),
    ('TW', DATE '2027-03-01', '和平紀念日'),
    ('TW', DATE '2027-04-05', '兒童節及民族掃墓節'),
    ('TW', DATE '2027-04-06', '兒童節及民族掃墓節'),
    ('TW', DATE '2027-04-30', '勞動節'),
    ('TW', DATE '2027-06-09', '端午節'),
    ('TW', DATE '2027-09-15', '中秋節'),
    ('TW', DATE '2027-09-28', '孔子誕辰紀念日/ 教師節'),
    ('TW', DATE '2027-10-11', '國慶日'),
    ('TW', DATE '2027-10-25', '臺灣光復暨金門古寧頭大捷紀念日'),
    ('TW', DATE '2027-12-24', '行憲紀念日'),
    ('TW', DATE '2027-12-31', '117年中華民國開國紀念日'),
    ('US', DATE '2026-01-01', '元旦'),
    ('US', DATE '2026-01-19', '馬丁路德金恩紀念日'),
    ('US', DATE '2026-02-16', '總統日'),
    ('US', DATE '2026-04-03', '耶穌受難日'),
    ('US', DATE '2026-05-25', '陣亡將士紀念日'),
    ('US', DATE '2026-06-19', '六月節'),
    ('US', DATE '2026-07-03', '獨立紀念日（補假）'),
    ('US', DATE '2026-09-07', '勞動節'),
    ('US', DATE '2026-11-26', '感恩節'),
    ('US', DATE '2026-12-25', '聖誕節'),
    ('US', DATE '2027-01-01', '元旦'),
    ('US', DATE '2027-01-18', '馬丁路德金恩紀念日'),
    ('US', DATE '2027-02-15', '總統日'),
    ('US', DATE '2027-03-26', '耶穌受難日'),
    ('US', DATE '2027-05-31', '陣亡將士紀念日'),
    ('US', DATE '2027-06-18', '六月節（補假）'),
    ('US', DATE '2027-07-05', '獨立紀念日（補假）'),
    ('US', DATE '2027-09-06', '勞動節'),
    ('US', DATE '2027-11-25', '感恩節'),
    ('US', DATE '2027-12-24', '聖誕節（補假）');

-- 收盤判斷用的是哪一個交易日的資料，同一個交易日只判斷一次
ALTER TABLE smart_order_rule ADD COLUMN eod_judged_date DATE;
-- 最後一次判斷（盤中每 30 秒一次，只在結果改變或每 5 分鐘才寫入）
ALTER TABLE smart_order_rule ADD COLUMN last_checked_at TIMESTAMP;
ALTER TABLE smart_order_rule ADD COLUMN last_check_stage VARCHAR(10);
ALTER TABLE smart_order_rule ADD COLUMN last_check_result VARCHAR(10);
ALTER TABLE smart_order_rule ADD COLUMN last_check_price DECIMAL(18,4);
ALTER TABLE smart_order_rule ADD COLUMN last_check_quote_ts TIMESTAMP;
ALTER TABLE smart_order_rule ADD COLUMN last_skip_reason VARCHAR(100);
