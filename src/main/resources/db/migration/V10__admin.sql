-- 관리자 화면에서 바꾼 운영 설정. 행이 없으면 환경변수 값을 그대로 씁니다. 켜기/끄기는 1/0입니다.
CREATE TABLE runtime_settings (
    name VARCHAR(40) PRIMARY KEY,
    value INTEGER NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL
);

-- 관리자 조작 기록. 회원 이메일은 넣지 않습니다. 회원이 탈퇴하면 target_id를 비웁니다.
CREATE TABLE admin_audit_log (
    id UUID PRIMARY KEY,
    created_at TIMESTAMPTZ NOT NULL,
    admin_user_id UUID NOT NULL,
    action VARCHAR(40) NOT NULL,
    target_id UUID,
    detail VARCHAR(500)
);
CREATE INDEX ix_admin_audit_created ON admin_audit_log(created_at DESC, id);
