-- LetterDelivery의 SENT는 Provider 접수입니다. 실제 전달 결과는 별도로 보존합니다.
CREATE TABLE delivery_dispatches (
    delivery_id UUID PRIMARY KEY REFERENCES letter_deliveries(id),
    provider VARCHAR(20) NOT NULL,
    idempotency_key VARCHAR(100) NOT NULL UNIQUE,
    payload JSONB NOT NULL,
    first_attempt_at TIMESTAMPTZ,
    started_at TIMESTAMPTZ,
    lease_token UUID,
    retry_at TIMESTAMPTZ,
    failure_kind VARCHAR(20),
    provider_message_id VARCHAR(200),
    outcome VARCHAR(20) NOT NULL DEFAULT 'NONE',
    outcome_at TIMESTAMPTZ,
    CONSTRAINT uk_dispatch_message UNIQUE(provider, provider_message_id),
    CONSTRAINT ck_dispatch_failure CHECK(failure_kind IN ('RETRYABLE','UNKNOWN','PERMANENT','EXHAUSTED','REVIEW')),
    CONSTRAINT ck_dispatch_outcome CHECK(outcome IN ('NONE','DELAYED','DELIVERED','FAILED','BOUNCED','COMPLAINED','SUPPRESSED')),
    CONSTRAINT ck_dispatch_lease CHECK((lease_token IS NULL) = (started_at IS NULL))
);
CREATE INDEX ix_dispatch_retry ON delivery_dispatches(retry_at) WHERE failure_kind IN ('RETRYABLE','UNKNOWN');

CREATE TABLE email_provider_limits (
    provider VARCHAR(20) PRIMARY KEY,
    next_allowed_at TIMESTAMPTZ NOT NULL
);

-- raw 이벤트/주소/본문을 저장하지 않습니다. 응답보다 먼저 도착한 이벤트도 연결 후 처리합니다.
CREATE TABLE email_provider_events (
    provider VARCHAR(20) NOT NULL,
    event_id VARCHAR(200) NOT NULL,
    message_id VARCHAR(200) NOT NULL,
    event_type VARCHAR(40) NOT NULL,
    event_at TIMESTAMPTZ NOT NULL,
    hard_bounce BOOLEAN NOT NULL,
    correlation_id UUID,
    delivery_id UUID REFERENCES letter_deliveries(id),
    processed_at TIMESTAMPTZ,
    PRIMARY KEY(provider, event_id)
);
CREATE INDEX ix_email_event_pending ON email_provider_events(provider, message_id) WHERE processed_at IS NULL;

-- 개발용 수동 발송은 명시적으로 생성한 테스트 계정에서만 사용합니다.
CREATE TABLE development_mail_users (
    user_id UUID PRIMARY KEY REFERENCES users(id)
);

-- ACTIVE 재개만으로 Hard Bounce/Complaint 수신자 억제가 해제되지 않습니다.
CREATE TABLE email_suppressions (
    user_id UUID PRIMARY KEY REFERENCES users(id),
    reason VARCHAR(20) NOT NULL CHECK(reason IN ('BOUNCED','COMPLAINED','SUPPRESSED')),
    created_at TIMESTAMPTZ NOT NULL
);
