-- 008 BE2：通知紀錄存觸發當時的規則快照（名稱、範圍、市場、代號）。只加可為空的欄位，舊紀錄維持 NULL，不回填。
ALTER TABLE smart_order_trigger_log ADD COLUMN rule_name VARCHAR(100);
ALTER TABLE smart_order_trigger_log ADD COLUMN rule_scope VARCHAR(10);
ALTER TABLE smart_order_trigger_log ADD COLUMN rule_market VARCHAR(10);
ALTER TABLE smart_order_trigger_log ADD COLUMN rule_code VARCHAR(20);
