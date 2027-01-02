package dev.csletter.auth;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("csletter.auth")
public record AuthProperties(URI baseUrl, Duration tokenTtl) {
    public AuthProperties {
        if (baseUrl == null
                || baseUrl.getHost() == null
                || baseUrl.getUserInfo() != null
                || baseUrl.getQuery() != null
                || baseUrl.getFragment() != null
                || !(baseUrl.getScheme().equals("http") || baseUrl.getScheme().equals("https"))) {
            throw new IllegalArgumentException("Configure a valid trusted auth base URL");
        }
        if (tokenTtl == null
                || tokenTtl.isNegative()
                || tokenTtl.isZero()
                || tokenTtl.compareTo(Duration.ofMinutes(30)) > 0) {
            throw new IllegalArgumentException("Auth token TTL must be between 0 and 30 minutes");
        }
    }
}
