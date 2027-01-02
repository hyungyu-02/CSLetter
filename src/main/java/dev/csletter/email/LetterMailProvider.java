package dev.csletter.email;

public interface LetterMailProvider {
    String name();

    boolean supportsIdempotency();

    ProviderResult send(String payload, String idempotencyKey);

    default ProviderResult lookup(String messageId) {
        return ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "LOOKUP_UNAVAILABLE");
    }
}
