package dev.csletter.email;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.time.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** 링크는 pause 권한만 가지며 로그인 권한은 없습니다. */
@Component
public class UnsubscribeTokens {
    private final EmailProperties properties;
    private final Environment environment;
    private final Clock clock;
    private byte[] cachedKey;

    public UnsubscribeTokens(EmailProperties properties, Environment environment, Clock clock) {
        this.properties = properties;
        this.environment = environment;
        this.clock = clock;
    }

    public String issue(UUID deliveryId, Instant now) {
        String payload = deliveryId + "." + now.plus(Duration.ofDays(90)).getEpochSecond();
        return payload + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(sign(payload));
    }

    public UUID verify(String token) {
        try {
            if (token == null || token.length() > 200) throw new IllegalArgumentException();
            var parts = token.split("\\.");
            if (parts.length != 3) throw new IllegalArgumentException();
            UUID id = UUID.fromString(parts[0]);
            long expires = Long.parseLong(parts[1]);
            if (expires <= clock.instant().getEpochSecond()
                    || !MessageDigest.isEqual(
                            sign(parts[0] + "." + parts[1]),
                            Base64.getUrlDecoder().decode(parts[2]))) {
                throw new IllegalArgumentException();
            }
            return id;
        } catch (Exception exception) {
            throw new EmailProblem(400, "INVALID_UNSUBSCRIBE_LINK");
        }
    }

    private byte[] sign(String value) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key(), "HmacSHA256"));
            return mac.doFinal(("csletter-pause/v1|" + value).getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException("Email link secret unavailable");
        }
    }

    private synchronized byte[] key() throws Exception {
        if (cachedKey != null) return cachedKey;
        if (!properties.linkSecret().isBlank()) cachedKey = Base64.getDecoder().decode(properties.linkSecret());
        else if (environment.matchesProfiles("local") && !environment.matchesProfiles("prod")) {
            // 로컬 전용 난수를 Git 제외 파일에 보관하여 앱 재시작 후에도 기존 메일 링크가 유효합니다.
            Path path = Path.of(".local/email-link.key");
            Files.createDirectories(path.getParent());
            if (!Files.exists(path)) {
                var random = new byte[32];
                new SecureRandom().nextBytes(random);
                try (var channel = Files.newByteChannel(
                        path,
                        Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
                    channel.write(java.nio.ByteBuffer.wrap(random));
                } catch (FileAlreadyExistsException ignored) {
                }
            }
            cachedKey = Files.readAllBytes(path);
        } else throw new IllegalStateException("Email link secret required");
        if (cachedKey.length < 32) {
            cachedKey = null;
            throw new IllegalArgumentException("Email link secret too short");
        }
        return cachedKey;
    }
}
