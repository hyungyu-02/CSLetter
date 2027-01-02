package dev.csletter.admin;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 관리자 조작 기록. detail에 회원 이메일이나 비밀값을 넣지 않습니다. */
@Service
class AdminAudit {
    private final JdbcTemplate jdbc;
    private final Clock clock;

    AdminAudit(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    void record(UUID admin, String action, UUID target, String detail) {
        String text = detail != null && detail.length() > 500 ? detail.substring(0, 500) : detail;
        jdbc.update(
                "INSERT INTO admin_audit_log(id,created_at,admin_user_id,action,target_id,detail) VALUES(?,?,?,?,?,?)",
                UUID.randomUUID(),
                Timestamp.from(clock.instant()),
                admin,
                action,
                target,
                text);
    }
}
