-- AI 조사 요약과 API가 반환한 출처 메타데이터를 보존합니다. 수집한 원문과 구분합니다.
ALTER TABLE generation_attempts ADD COLUMN research JSONB;
ALTER TABLE generation_calls DROP CONSTRAINT generation_calls_role_check;
ALTER TABLE generation_calls ADD CONSTRAINT generation_calls_role_check
    CHECK(role IN ('RESEARCHER','WRITER','REVIEWER'));
