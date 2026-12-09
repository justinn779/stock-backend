CREATE TABLE telegram_poll_state (
    id BIGINT PRIMARY KEY,
    last_update_id BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP NOT NULL
);
INSERT INTO telegram_poll_state (id, last_update_id, updated_at) VALUES (1, 0, CURRENT_TIMESTAMP);
