-- 기존 계정과 이력을 유지합니다. 기존 계정도 Magic Link를 소비한 뒤 인증됩니다.
ALTER TABLE users ADD COLUMN email_verified_at TIMESTAMPTZ;

CREATE TABLE auth_tokens (
    token_hash CHAR(64) PRIMARY KEY,
    email VARCHAR(320) NOT NULL,
    binding_hash CHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    CONSTRAINT ck_auth_token_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_auth_token_consumed CHECK (consumed_at IS NULL OR consumed_at >= created_at),
    CONSTRAINT ck_auth_token_email CHECK (email = lower(btrim(email)) AND email <> '')
);
CREATE INDEX ix_auth_tokens_expiry ON auth_tokens(expires_at);

CREATE TABLE auth_rate_limits (
    bucket_key CHAR(64) PRIMARY KEY,
    window_started_at TIMESTAMPTZ NOT NULL,
    request_count INTEGER NOT NULL CHECK (request_count > 0)
);
CREATE INDEX ix_auth_rate_limits_window ON auth_rate_limits(window_started_at);
