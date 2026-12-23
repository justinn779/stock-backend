-- 007-3：我的策略的範本與範本結果。只新增資料表，不改舊資料。

-- 範本：用 POST /api/my-strategy/templates 整份取代，增減範本不必改程式
CREATE TABLE my_strategy_template (
    template_id VARCHAR(40) PRIMARY KEY,
    sort_order INT NOT NULL,
    name VARCHAR(20) NOT NULL,
    tagline VARCHAR(60) NOT NULL,
    horizon VARCHAR(10) NOT NULL,
    -- api.md 的 StrategyInput 與 validation，JSON 文字
    strategy_json TEXT NOT NULL,
    validation_json TEXT NOT NULL,
    imported_at TIMESTAMP NOT NULL
);

-- 每份範本在各種投入金額的試算結果（api.md 的 TrialResult，JSON 文字），只留最近一次
CREATE TABLE my_strategy_template_result (
    template_id VARCHAR(40) NOT NULL,
    principal BIGINT NOT NULL,
    data_date DATE NOT NULL,
    result_json TEXT NOT NULL,
    computed_at TIMESTAMP NOT NULL,
    CONSTRAINT pk_my_strategy_template_result PRIMARY KEY (template_id, principal)
);

-- 範本結果算到哪一天，以及同期大盤（沒有範本時也要提供），只有一列
CREATE TABLE my_strategy_template_state (
    id INT PRIMARY KEY,
    data_date DATE NOT NULL,
    benchmark_json TEXT NOT NULL,
    computed_at TIMESTAMP NOT NULL
);
