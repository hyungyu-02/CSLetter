package dev.csletter.email;

import java.time.Duration;

public record ProviderResult(Kind kind, String code, String messageId, Duration retryAfter, String outcome) {
    public enum Kind {
        ACCEPTED,
        RETRYABLE,
        UNKNOWN,
        PERMANENT
    }

    public static ProviderResult accepted(String id) {
        return new ProviderResult(Kind.ACCEPTED, "ACCEPTED", id, Duration.ZERO, "NONE");
    }

    public static ProviderResult failure(Kind kind, String code) {
        return new ProviderResult(kind, code, null, Duration.ZERO, "NONE");
    }
}
