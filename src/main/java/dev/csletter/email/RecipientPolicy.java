package dev.csletter.email;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RecipientPolicy {
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public RecipientPolicy(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public static String hash(String email) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(("csletter-recipient/v1:" + email.strip().toLowerCase(Locale.ROOT))
                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public boolean blocked(String email) {
        return jdbc.queryForObject(
                        "SELECT count(*) FROM recipient_suppressions WHERE recipient_hash=? AND expires_at>?",
                        Integer.class,
                        hash(email),
                        Timestamp.from(clock.instant()))
                > 0;
    }

    @Transactional
    public void suppress(String email, String reason) {
        String normalized = email.strip().toLowerCase(Locale.ROOT);
        // 주소를 아는 학습 메일 경로는 기존 이메일 UNIQUE 인덱스로 해당 사용자만 조회합니다.
        var ids = jdbc.queryForList("SELECT id FROM users WHERE email=? FOR UPDATE", UUID.class, normalized);
        suppressUsers(ids, reason);
        saveHash(hash(normalized), reason);
    }

    @Transactional
    public List<UUID> lockByHash(String hash) {
        // V6와 같은 지문 계산입니다. 전체 이메일 목록을 애플리케이션으로 가져오지 않습니다.
        return jdbc.queryForList(
                """
            SELECT id FROM users
            WHERE encode(sha256(convert_to('csletter-recipient/v1:' || email,'UTF8')),'hex')=?
            ORDER BY id FOR UPDATE
            """,
                UUID.class,
                hash);
    }

    @Transactional
    public void suppressHash(String hash, String reason) {
        // 인증 이메일의 Bounce도 이미 있는 구독을 정지합니다.
        suppressUsers(lockByHash(hash), reason);
        saveHash(hash, reason);
    }

    private void suppressUsers(List<UUID> ids, String reason) {
        for (var id : ids) {
            jdbc.update("UPDATE subscriptions SET status='PAUSED' WHERE user_id=?", id);
            jdbc.update(
                    "INSERT INTO email_suppressions(user_id,reason,created_at) VALUES(?,?,?) ON CONFLICT(user_id) DO NOTHING",
                    id,
                    reason,
                    Timestamp.from(clock.instant()));
        }
    }

    private void saveHash(String hash, String reason) {
        jdbc.update(
                """
            INSERT INTO recipient_suppressions(recipient_hash,reason,expires_at) VALUES(?,?,?)
            ON CONFLICT(recipient_hash) DO UPDATE SET expires_at=GREATEST(recipient_suppressions.expires_at,EXCLUDED.expires_at),
                reason=CASE WHEN recipient_suppressions.reason='COMPLAINED' THEN recipient_suppressions.reason ELSE EXCLUDED.reason END
            """,
                hash,
                reason,
                Timestamp.from(clock.instant().plus(Duration.ofDays(90))));
    }
}
