-- 기존 데이터에 동의를 소급 부여하지 않습니다.
ALTER TABLE auth_tokens ADD COLUMN privacy_version VARCHAR(30);
ALTER TABLE users ADD COLUMN privacy_version VARCHAR(30);
ALTER TABLE users ADD COLUMN privacy_consented_at TIMESTAMPTZ;
ALTER TABLE subscriptions ADD COLUMN consent_version VARCHAR(30);
ALTER TABLE subscriptions ADD COLUMN consented_at TIMESTAMPTZ;

-- 인증 메일은 학습 진도가 아닙니다. 원문 링크·이메일·payload를 저장하지 않습니다.
CREATE TABLE auth_mail_requests (
    id UUID PRIMARY KEY,
    recipient_hash CHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    provider_message_id VARCHAR(200) UNIQUE,
    finished_at TIMESTAMPTZ
);
CREATE INDEX ix_auth_mail_recipient ON auth_mail_requests(recipient_hash);

-- 재가입으로 Bounce/Complaint 차단을 우회하지 않도록 90일간 최소 지문만 보관합니다.
-- 해시도 개인정보로 취급합니다. 원문 주소를 복원하거나 로그에 출력하지 않습니다.
CREATE TABLE recipient_suppressions (
    recipient_hash CHAR(64) PRIMARY KEY,
    reason VARCHAR(20) NOT NULL CHECK(reason IN ('BOUNCED','COMPLAINED','SUPPRESSED')),
    expires_at TIMESTAMPTZ NOT NULL
);
-- 이미 운영 중이던 계정 기반 차단도 새 지문 정책으로 이어갑니다.
INSERT INTO recipient_suppressions(recipient_hash,reason,expires_at)
SELECT encode(sha256(convert_to('csletter-recipient/v1:' || u.email,'UTF8')),'hex'),
       s.reason, CURRENT_TIMESTAMP + INTERVAL '90 days'
FROM email_suppressions s JOIN users u ON u.id=s.user_id;
CREATE TABLE llm_daily_usage (
    usage_date DATE PRIMARY KEY,
    call_count INTEGER NOT NULL CHECK(call_count > 0)
);
