CREATE TABLE IF NOT EXISTS economy_currencies (
    network_id VARCHAR(64) NOT NULL,
    server_id VARCHAR(64) NOT NULL,
    decimal_places INTEGER NOT NULL,
    PRIMARY KEY (network_id, server_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS economy_accounts (
    network_id VARCHAR(64) NOT NULL,
    server_id VARCHAR(64) NOT NULL,
    player_uuid VARCHAR(36) NOT NULL,
    balance BIGINT NOT NULL CHECK (balance >= 0),
    created_at_ms BIGINT NOT NULL,
    updated_at_ms BIGINT NOT NULL,
    PRIMARY KEY (network_id, server_id, player_uuid)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS economy_transactions (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    network_id VARCHAR(64) NOT NULL,
    server_id VARCHAR(64) NOT NULL,
    transaction_type VARCHAR(24) NOT NULL,
    sender_uuid VARCHAR(36),
    recipient_uuid VARCHAR(36),
    amount BIGINT NOT NULL,
    sender_balance_before BIGINT,
    sender_balance_after BIGINT,
    recipient_balance_before BIGINT,
    recipient_balance_after BIGINT,
    actor VARCHAR(128) NOT NULL,
    source VARCHAR(64) NOT NULL,
    reason VARCHAR(512),
    created_at_ms BIGINT NOT NULL
) ENGINE=InnoDB;

CREATE INDEX idx_economy_leaderboard ON economy_accounts (network_id, server_id, balance, player_uuid);
CREATE INDEX idx_economy_sender ON economy_transactions (network_id, server_id, sender_uuid, id);
CREATE INDEX idx_economy_recipient ON economy_transactions (network_id, server_id, recipient_uuid, id);
