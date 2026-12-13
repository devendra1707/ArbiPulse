-- V1: Safe idempotent schema creation & upgrade for PostgreSQL and H2
-- Safely handles existing tables without failing on NOT NULL columns

CREATE TABLE IF NOT EXISTS bot_users (
    id BIGSERIAL PRIMARY KEY,
    username VARCHAR(64) NOT NULL,
    email VARCHAR(120),
    mobile_number VARCHAR(20),
    password_hash VARCHAR(120) NOT NULL,
    role VARCHAR(32) NOT NULL DEFAULT 'OPERATOR',
    failed_attempts INTEGER NOT NULL DEFAULT 0,
    locked_until_epoch_ms BIGINT NOT NULL DEFAULT 0,
    created_at_ist VARCHAR(48) NOT NULL DEFAULT ''
);

ALTER TABLE bot_users ADD COLUMN IF NOT EXISTS email VARCHAR(120);
ALTER TABLE bot_users ADD COLUMN IF NOT EXISTS mobile_number VARCHAR(20);
ALTER TABLE bot_users ADD COLUMN IF NOT EXISTS role VARCHAR(32) DEFAULT 'OPERATOR';
ALTER TABLE bot_users ADD COLUMN IF NOT EXISTS failed_attempts INTEGER DEFAULT 0;
ALTER TABLE bot_users ADD COLUMN IF NOT EXISTS locked_until_epoch_ms BIGINT DEFAULT 0;
ALTER TABLE bot_users ADD COLUMN IF NOT EXISTS created_at_ist VARCHAR(48) DEFAULT '';

UPDATE bot_users SET email = CONCAT(LOWER(username), '@arbipulse.local') WHERE email IS NULL OR email = '';
UPDATE bot_users SET mobile_number = CONCAT('90000000', id) WHERE mobile_number IS NULL OR mobile_number = '';

ALTER TABLE bot_users ALTER COLUMN email SET NOT NULL;
ALTER TABLE bot_users ALTER COLUMN mobile_number SET NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uk_bot_users_username ON bot_users (username);
CREATE UNIQUE INDEX IF NOT EXISTS uk_bot_users_email ON bot_users (email);
CREATE UNIQUE INDEX IF NOT EXISTS uk_bot_users_mobile ON bot_users (mobile_number);

CREATE TABLE IF NOT EXISTS security_audit_logs (
    id BIGSERIAL PRIMARY KEY,
    username VARCHAR(64) NOT NULL,
    event_type VARCHAR(40) NOT NULL,
    ip_address VARCHAR(64) NOT NULL,
    location VARCHAR(120) NOT NULL DEFAULT 'Unknown',
    user_agent VARCHAR(200) NOT NULL,
    details VARCHAR(400) NOT NULL,
    timestamp_ist VARCHAR(48) NOT NULL,
    created_epoch_ms BIGINT NOT NULL
);

ALTER TABLE security_audit_logs ADD COLUMN IF NOT EXISTS location VARCHAR(120) DEFAULT 'Unknown';
UPDATE security_audit_logs SET location = 'Unknown' WHERE location IS NULL;
ALTER TABLE security_audit_logs ALTER COLUMN location SET NOT NULL;

CREATE TABLE IF NOT EXISTS trade_executions (
    id VARCHAR(24) PRIMARY KEY,
    mode VARCHAR(16) NOT NULL,
    asset VARCHAR(16) NOT NULL,
    expiry VARCHAR(16) NOT NULL,
    strike DOUBLE PRECISION NOT NULL,
    option_type VARCHAR(8) NOT NULL,
    buy_exchange VARCHAR(32) NOT NULL,
    sell_exchange VARCHAR(32) NOT NULL,
    qty DOUBLE PRECISION NOT NULL,
    entry_buy_ask DOUBLE PRECISION NOT NULL,
    entry_sell_bid DOUBLE PRECISION NOT NULL,
    entry_cost_usd DOUBLE PRECISION NOT NULL DEFAULT 0,
    entry_net_edge_usd DOUBLE PRECISION NOT NULL,
    target_profit_usd DOUBLE PRECISION NOT NULL DEFAULT 0,
    current_spread_usd DOUBLE PRECISION NOT NULL,
    pnl_usd DOUBLE PRECISION NOT NULL,
    pnl_inr DOUBLE PRECISION NOT NULL,
    status VARCHAR(16) NOT NULL,
    close_reason VARCHAR(32) NOT NULL,
    opened_at VARCHAR(48) NOT NULL,
    closed_at VARCHAR(48) NOT NULL,
    operator_username VARCHAR(64) NOT NULL DEFAULT 'system'
);

ALTER TABLE trade_executions ADD COLUMN IF NOT EXISTS entry_cost_usd DOUBLE PRECISION DEFAULT 0;
ALTER TABLE trade_executions ADD COLUMN IF NOT EXISTS target_profit_usd DOUBLE PRECISION DEFAULT 0;
ALTER TABLE trade_executions ADD COLUMN IF NOT EXISTS operator_username VARCHAR(64) DEFAULT 'system';
UPDATE trade_executions SET entry_cost_usd = 0 WHERE entry_cost_usd IS NULL;
UPDATE trade_executions SET target_profit_usd = 0 WHERE target_profit_usd IS NULL;
UPDATE trade_executions SET operator_username = 'system' WHERE operator_username IS NULL;
ALTER TABLE trade_executions ALTER COLUMN entry_cost_usd SET NOT NULL;
ALTER TABLE trade_executions ALTER COLUMN target_profit_usd SET NOT NULL;
ALTER TABLE trade_executions ALTER COLUMN operator_username SET NOT NULL;
