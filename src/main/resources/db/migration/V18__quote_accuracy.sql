-- 報價正確性（需求 010）。只新增可為空的欄位，不改寫既有資料；source 是空的就是舊的平均價，不再採用。

ALTER TABLE clean_quotes ADD COLUMN trade_date DATE;
ALTER TABLE clean_quotes ADD COLUMN trade_time TIMESTAMP;
ALTER TABLE clean_quotes ADD COLUMN fetched_at TIMESTAMP;
ALTER TABLE clean_quotes ADD COLUMN source VARCHAR(20);
ALTER TABLE clean_quotes ADD COLUMN check_source VARCHAR(20);
ALTER TABLE clean_quotes ADD COLUMN reference_price DECIMAL(18,4);
ALTER TABLE clean_quotes ADD COLUMN reference_type VARCHAR(20);
