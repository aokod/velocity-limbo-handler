-- Schema version 1 for VelocityLimboHandler auth storage.
-- Compatible with H2 and MySQL 8+.

CREATE TABLE IF NOT EXISTS schema_version (
    version      INT          NOT NULL PRIMARY KEY,
    applied_at   TIMESTAMP    NOT NULL
);

CREATE TABLE IF NOT EXISTS accounts (
    uuid              VARCHAR(36)  NOT NULL PRIMARY KEY,
    username          VARCHAR(32)  NOT NULL,
    username_lower    VARCHAR(32)  NOT NULL,
    premium           BOOLEAN      NOT NULL DEFAULT FALSE,
    password_hash     VARCHAR(255),
    email             VARCHAR(255),
    totp_secret       VARCHAR(64),
    created_at        TIMESTAMP    NOT NULL,
    updated_at        TIMESTAMP    NOT NULL,
    last_login_at     TIMESTAMP,
    last_ip           VARCHAR(64),
    last_server       VARCHAR(64)
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_accounts_username_lower ON accounts (username_lower);
CREATE INDEX IF NOT EXISTS idx_accounts_premium ON accounts (premium);

CREATE TABLE IF NOT EXISTS trusted_sessions (
    id                  BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    account_uuid        VARCHAR(36)  NOT NULL,
    ip                  VARCHAR(64)  NOT NULL,
    eagler_cookie_hash  VARCHAR(128),
    created_at          TIMESTAMP    NOT NULL,
    expires_at          TIMESTAMP    NOT NULL,
    CONSTRAINT fk_trusted_session_account FOREIGN KEY (account_uuid)
        REFERENCES accounts (uuid) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_trusted_sessions_account_ip ON trusted_sessions (account_uuid, ip);
CREATE INDEX IF NOT EXISTS idx_trusted_sessions_expires ON trusted_sessions (expires_at);

CREATE TABLE IF NOT EXISTS login_audit (
    id            BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    account_uuid  VARCHAR(36),
    username      VARCHAR(32),
    event         VARCHAR(32)  NOT NULL,
    ip            VARCHAR(64),
    client        VARCHAR(128),
    detail        VARCHAR(255),
    at            TIMESTAMP    NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_login_audit_account ON login_audit (account_uuid, at);
CREATE INDEX IF NOT EXISTS idx_login_audit_ip ON login_audit (ip, at);

CREATE TABLE IF NOT EXISTS reserved_names (
    name_lower    VARCHAR(32)  NOT NULL PRIMARY KEY,
    reason        VARCHAR(128) NOT NULL,
    created_at    TIMESTAMP    NOT NULL
);
