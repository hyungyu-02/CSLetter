ALTER TABLE llm_daily_usage DROP CONSTRAINT llm_daily_usage_call_count_check;
ALTER TABLE llm_daily_usage ADD CONSTRAINT llm_daily_usage_call_count_check CHECK(call_count >= 0);
ALTER TABLE llm_daily_usage ADD COLUMN reserved_calls INTEGER NOT NULL DEFAULT 0 CHECK(reserved_calls >= 0);

-- 예약은 시도에 귀속됩니다. 재시작 뒤에도 남고, 완료/실패/소유권 만료 때 미사용분을 반환합니다.
CREATE TABLE llm_attempt_budgets (
    attempt_id UUID PRIMARY KEY REFERENCES generation_attempts(id),
    usage_date DATE NOT NULL REFERENCES llm_daily_usage(usage_date),
    remaining_calls INTEGER NOT NULL CHECK(remaining_calls BETWEEN 0 AND 3)
);
