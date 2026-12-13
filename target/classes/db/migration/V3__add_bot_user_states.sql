-- V3: Persist per-user bot active state, wallet, and config so bots keep running across logout & restarts
CREATE TABLE IF NOT EXISTS bot_user_states (
    username VARCHAR(64) PRIMARY KEY,
    active BOOLEAN NOT NULL DEFAULT FALSE,
    mode VARCHAR(16) NOT NULL DEFAULT 'PAPER',
    wallet_balance_usd DOUBLE PRECISION NOT NULL DEFAULT 5.0,
    min_net_edge_usd DOUBLE PRECISION NOT NULL DEFAULT 0.25,
    min_diff_pct DOUBLE PRECISION NOT NULL DEFAULT 5.0,
    max_open_positions INTEGER NOT NULL DEFAULT 3,
    max_capital_per_trade_usd DOUBLE PRECISION NOT NULL DEFAULT 5.0,
    take_profit_pct DOUBLE PRECISION NOT NULL DEFAULT 45.0,
    max_loss_usd DOUBLE PRECISION NOT NULL DEFAULT 1.50,
    adaptive_diff_penalty_pct DOUBLE PRECISION NOT NULL DEFAULT 0.0,
    updated_at_ist VARCHAR(48) NOT NULL DEFAULT ''
);
