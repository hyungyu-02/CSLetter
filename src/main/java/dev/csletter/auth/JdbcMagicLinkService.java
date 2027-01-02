package dev.csletter.auth;

import dev.csletter.user.User;
import java.sql.Timestamp;
import java.time.*;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.ott.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class JdbcMagicLinkService implements OneTimeTokenService {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final AuthProperties properties;

    public JdbcMagicLinkService(JdbcTemplate jdbc, Clock clock, AuthProperties properties) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.properties = properties;
    }

    @Override
    @Transactional
    public OneTimeToken generate(GenerateOneTimeTokenRequest request) {
        String email = new User(request.getUsername()).getEmail();
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", email);
        String raw = TokenSecrets.random();
        Instant now = clock.instant();
        Instant expires = now.plus(properties.tokenTtl());
        jdbc.update(
                """
            insert into auth_tokens (token_hash, email, created_at, expires_at, privacy_version)
            values (?, ?, ?, ?, ?)
            """,
                TokenSecrets.hash(raw),
                email,
                Timestamp.from(now),
                Timestamp.from(expires),
                PrivacyNotice.VERSION);
        return new DefaultOneTimeToken(raw, email, expires);
    }

    @Override
    @Transactional
    public OneTimeToken consume(OneTimeTokenAuthenticationToken request) {
        String raw = request.getTokenValue();
        if (raw == null || !raw.matches("[A-Za-z0-9_-]{43}")) return null;
        var owners = jdbc.queryForList(
                "SELECT email FROM auth_tokens WHERE token_hash=?", String.class, TokenSecrets.hash(raw));
        if (owners.isEmpty()) return null;
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", owners.getFirst());
        // 잠금을 기다리는 동안 만료됐을 수 있으므로 실제 소비 직전에 시각을 읽습니다.
        Instant now = clock.instant();
        var emails = jdbc.queryForList(
                """
            update auth_tokens set consumed_at = ?
            where token_hash = ? and consumed_at is null and expires_at > ? and privacy_version = ?
            returning email
            """,
                String.class,
                Timestamp.from(now),
                TokenSecrets.hash(raw),
                Timestamp.from(now),
                PrivacyNotice.VERSION);
        if (emails.isEmpty()) return null;
        String email = emails.getFirst();
        // 다른 토큰을 동시에 소비해도 UNIQUE(email)과 upsert로 계정 하나만 만듭니다.
        jdbc.update(
                """
            insert into users (id, email, created_at, email_verified_at) values (?, ?, ?, ?)
            on conflict (email) do update set email_verified_at = coalesce(users.email_verified_at, excluded.email_verified_at)
            """,
                UUID.randomUUID(),
                email,
                Timestamp.from(now),
                Timestamp.from(now));
        jdbc.update(
                "UPDATE users SET privacy_version=?,privacy_consented_at=? WHERE email=?",
                PrivacyNotice.VERSION,
                Timestamp.from(now),
                email);
        return new DefaultOneTimeToken(raw, email, now);
    }

    /** 링크를 소비하지 않고, 아직 쓸 수 있는 링크라면 로그인될 이메일을 돌려줍니다. */
    public Optional<String> preview(String raw) {
        if (raw == null || !raw.matches("[A-Za-z0-9_-]{43}")) return Optional.empty();
        return jdbc
                .queryForList(
                        """
            select email from auth_tokens
            where token_hash = ? and consumed_at is null and expires_at > ? and privacy_version = ?
            """,
                        String.class,
                        TokenSecrets.hash(raw),
                        Timestamp.from(clock.instant()),
                        PrivacyNotice.VERSION)
                .stream()
                .findFirst();
    }

    @Transactional
    public void revoke(String raw) {
        jdbc.update(
                "update auth_tokens set consumed_at = ? where token_hash = ? and consumed_at is null",
                Timestamp.from(clock.instant()),
                TokenSecrets.hash(raw));
    }
}
