-- V2: Add name column to bot_users safely for existing PostgreSQL & H2 databases
ALTER TABLE bot_users ADD COLUMN IF NOT EXISTS name VARCHAR(100);
UPDATE bot_users SET name = username WHERE name IS NULL OR name = '';
ALTER TABLE bot_users ALTER COLUMN name SET NOT NULL;
