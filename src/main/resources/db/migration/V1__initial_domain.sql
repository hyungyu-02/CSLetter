CREATE TABLE users (
    id UUID PRIMARY KEY,
    email VARCHAR(320) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_users_email UNIQUE (email),
    CONSTRAINT ck_users_email_normalized CHECK (email = lower(btrim(email)) AND email <> '')
);

CREATE TABLE subscriptions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id),
    status VARCHAR(10) NOT NULL,
    schedule_changed_at TIMESTAMPTZ NOT NULL,
    last_delivery_slot TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_subscription_user UNIQUE (user_id),
    CONSTRAINT ck_subscription_status CHECK (status IN ('ACTIVE', 'PAUSED'))
);

CREATE TABLE subscription_schedules (
    id UUID PRIMARY KEY,
    subscription_id UUID NOT NULL REFERENCES subscriptions(id),
    weekday VARCHAR(10) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_schedule_weekday UNIQUE (subscription_id, weekday),
    CONSTRAINT ck_schedule_weekday CHECK (weekday IN ('MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY'))
);

CREATE TABLE topics (
    id UUID PRIMARY KEY,
    category VARCHAR(100) NOT NULL,
    question VARCHAR(500) NOT NULL,
    sort_order BIGINT NOT NULL,
    status VARCHAR(12) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_topic_order UNIQUE (sort_order),
    CONSTRAINT ck_topic_order CHECK (sort_order > 0),
    CONSTRAINT ck_topic_status CHECK (status IN ('PENDING', 'GENERATED', 'DEFERRED', 'ARCHIVED')),
    CONSTRAINT ck_topic_text CHECK (btrim(category) <> '' AND btrim(question) <> '')
);

CREATE TABLE letters (
    id UUID PRIMARY KEY,
    topic_id UUID NOT NULL REFERENCES topics(id),
    sort_order BIGINT NOT NULL,
    status VARCHAR(10) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_letter_topic UNIQUE (topic_id),
    CONSTRAINT uk_letter_order UNIQUE (sort_order),
    CONSTRAINT ck_letter_order CHECK (sort_order > 0),
    CONSTRAINT ck_letter_status CHECK (status IN ('DRAFT', 'ACTIVE', 'ARCHIVED'))
);

CREATE TABLE letter_revisions (
    id UUID PRIMARY KEY,
    letter_id UUID NOT NULL REFERENCES letters(id),
    revision INTEGER NOT NULL,
    title VARCHAR(500) NOT NULL,
    content_markdown TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_letter_revision UNIQUE (letter_id, revision),
    CONSTRAINT uk_revision_letter_id UNIQUE (letter_id, id),
    CONSTRAINT ck_revision_number CHECK (revision > 0),
    CONSTRAINT ck_revision_text CHECK (btrim(title) <> '' AND btrim(content_markdown) <> '')
);

CREATE TABLE letter_deliveries (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id),
    letter_id UUID NOT NULL REFERENCES letters(id),
    revision_id UUID NOT NULL REFERENCES letter_revisions(id),
    scheduled_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(12) NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    sent_at TIMESTAMPTZ,
    failure_code VARCHAR(100),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_delivery_user_letter UNIQUE (user_id, letter_id),
    CONSTRAINT uk_delivery_user_slot UNIQUE (user_id, scheduled_at),
    CONSTRAINT fk_delivery_revision_letter FOREIGN KEY (letter_id, revision_id)
        REFERENCES letter_revisions(letter_id, id),
    CONSTRAINT ck_delivery_status CHECK (status IN ('PENDING', 'PROCESSING', 'SENT', 'FAILED')),
    CONSTRAINT ck_delivery_attempts CHECK (attempt_count >= 0),
    CONSTRAINT ck_delivery_sent CHECK ((status = 'SENT') = (sent_at IS NOT NULL)),
    CONSTRAINT ck_delivery_sent_time CHECK (sent_at IS NULL OR sent_at >= scheduled_at),
    CONSTRAINT ck_delivery_failure CHECK ((status = 'FAILED') = (failure_code IS NOT NULL))
);

-- ACTIVE 커리큘럼의 앞쪽부터 조회합니다. UUID는 순서가 같은 경우의 안정적인 보조 정렬입니다.
CREATE INDEX ix_letters_active_order ON letters(sort_order, id) WHERE status = 'ACTIVE';
-- NOT EXISTS(SENT) 및 미완료 발송 우선 조회를 지원합니다.
CREATE INDEX ix_deliveries_sent ON letter_deliveries(user_id, letter_id) WHERE status = 'SENT';
CREATE INDEX ix_deliveries_outstanding ON letter_deliveries(user_id, created_at, id) WHERE status <> 'SENT';
CREATE INDEX ix_schedule_weekday ON subscription_schedules(weekday, subscription_id);
CREATE INDEX ix_topics_unavailable_order ON topics(sort_order) WHERE status IN ('PENDING', 'DEFERRED');
