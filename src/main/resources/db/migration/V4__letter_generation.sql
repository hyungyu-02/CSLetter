CREATE TABLE topic_sources (
    id UUID PRIMARY KEY,
    topic_id UUID NOT NULL REFERENCES topics(id),
    url VARCHAR(2000) NOT NULL,
    fixture_key VARCHAR(50),
    UNIQUE(topic_id,url)
);
CREATE TABLE topic_generation_jobs (
    topic_id UUID PRIMARY KEY REFERENCES topics(id),
    status VARCHAR(20) NOT NULL DEFAULT 'READY' CHECK(status IN ('READY','PROCESSING','WAITING','DEFERRED','SUCCEEDED','CANCELLED')),
    cycle INTEGER NOT NULL DEFAULT 1 CHECK(cycle>0),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK(attempt_count BETWEEN 0 AND 4),
    lease_token UUID,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    retry_at TIMESTAMPTZ,
    failure_stage VARCHAR(20),
    failure_code VARCHAR(80),
    letter_id UUID REFERENCES letters(id),
    CHECK((lease_token IS NULL) = (status<>'PROCESSING'))
);
CREATE INDEX ix_generation_retry ON topic_generation_jobs(retry_at,topic_id) WHERE status IN ('WAITING','DEFERRED','PROCESSING');
CREATE TABLE generation_attempts (
    id UUID PRIMARY KEY,
    topic_id UUID NOT NULL REFERENCES topic_generation_jobs(topic_id),
    cycle INTEGER NOT NULL,
    attempt INTEGER NOT NULL CHECK(attempt BETWEEN 1 AND 4),
    question VARCHAR(500) NOT NULL,
    category VARCHAR(100) NOT NULL,
    status VARCHAR(20) NOT NULL CHECK(status IN ('PROCESSING','PASSED','FAILED','ABANDONED')),
    started_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    failure_stage VARCHAR(20),
    failure_code VARCHAR(80),
    draft JSONB,
    review JSONB,
    rule_issues JSONB,
    UNIQUE(topic_id,cycle,attempt)
);
CREATE TABLE generation_sources (
    attempt_id UUID NOT NULL REFERENCES generation_attempts(id),
    source_id UUID NOT NULL REFERENCES topic_sources(id),
    url VARCHAR(2000) NOT NULL,
    title VARCHAR(500),
    fetched_at TIMESTAMPTZ NOT NULL,
    kind VARCHAR(10) NOT NULL CHECK(kind IN ('LIVE','FIXTURE','FAILED')),
    content TEXT,
    content_sha256 VARCHAR(64),
    failure_code VARCHAR(80),
    PRIMARY KEY(attempt_id,source_id)
);
CREATE TABLE generation_calls (
    attempt_id UUID NOT NULL REFERENCES generation_attempts(id),
    role VARCHAR(10) NOT NULL CHECK(role IN ('WRITER','REVIEWER')),
    provider VARCHAR(20) NOT NULL,
    requested_model VARCHAR(128) NOT NULL,
    actual_model VARCHAR(128),
    prompt_version VARCHAR(50) NOT NULL,
    response_id VARCHAR(200),
    request_id VARCHAR(200),
    input_tokens BIGINT CHECK(input_tokens>=0),
    cached_input_tokens BIGINT CHECK(cached_input_tokens>=0),
    output_tokens BIGINT CHECK(output_tokens>=0),
    status VARCHAR(20) NOT NULL,
    failure_code VARCHAR(80),
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY(attempt_id,role)
);
CREATE TABLE generation_provider_limits (
    provider VARCHAR(20) PRIMARY KEY,
    retry_at TIMESTAMPTZ NOT NULL
);
CREATE TABLE development_generation_topics (
    topic_id UUID PRIMARY KEY REFERENCES topics(id),
    fixture_key VARCHAR(50) NOT NULL UNIQUE
);
