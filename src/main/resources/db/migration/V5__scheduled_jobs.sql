-- 슬롯 시작/대상 선택만 관리합니다. 외부 발송·생성 상태는 기존 M4/M5 테이블이 기준입니다.
CREATE TABLE scheduled_job_runs (
    id UUID PRIMARY KEY,
    kind VARCHAR(12) NOT NULL CHECK (kind IN ('GENERATION','DELIVERY')),
    slot_date DATE NOT NULL,
    slot_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(12) NOT NULL CHECK (status IN ('RUNNING','COMPLETED')),
    topic_id UUID REFERENCES topics(id),
    started_at TIMESTAMPTZ NOT NULL,
    finished_at TIMESTAMPTZ,
    resume_at TIMESTAMPTZ NOT NULL,
    lease_token UUID,
    lease_until TIMESTAMPTZ,
    result_code VARCHAR(80),
    UNIQUE(kind,slot_date),
    CHECK ((lease_token IS NULL) = (lease_until IS NULL)),
    CHECK ((status='COMPLETED') = (finished_at IS NOT NULL))
);
CREATE TABLE scheduled_delivery_targets (
    run_id UUID NOT NULL REFERENCES scheduled_job_runs(id),
    user_id UUID NOT NULL REFERENCES users(id),
    status VARCHAR(10) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','DONE')),
    retry_at TIMESTAMPTZ NOT NULL,
    delivery_id UUID REFERENCES letter_deliveries(id),
    result_code VARCHAR(80),
    completed_at TIMESTAMPTZ,
    PRIMARY KEY(run_id,user_id),
    CHECK ((status='DONE') = (completed_at IS NOT NULL))
);
CREATE INDEX ix_scheduled_resume ON scheduled_job_runs(resume_at) WHERE status='RUNNING';
CREATE INDEX ix_scheduled_targets_pending ON scheduled_delivery_targets(run_id,retry_at,user_id) WHERE status='PENDING';
