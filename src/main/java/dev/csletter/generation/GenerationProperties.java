package dev.csletter.generation;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("csletter.generation")
public record GenerationProperties(
        String provider,
        String apiKey,
        String writerModel,
        String reviewerModel,
        String writerPromptVersion,
        String reviewerPromptVersion,
        int timeoutSeconds,
        int maxOutputTokens) {
    public GenerationProperties {
        provider = provider == null ? "disabled" : provider;
        apiKey = apiKey == null ? "" : apiKey;
        writerModel = writerModel == null ? "" : writerModel;
        reviewerModel = reviewerModel == null ? "" : reviewerModel;
        writerPromptVersion = writerPromptVersion == null ? "writer-v4" : writerPromptVersion;
        reviewerPromptVersion = reviewerPromptVersion == null ? "reviewer-v4" : reviewerPromptVersion;
        timeoutSeconds = timeoutSeconds == 0 ? 60 : timeoutSeconds;
        maxOutputTokens = maxOutputTokens == 0 ? 6000 : maxOutputTokens;
        if (!writerPromptVersion.matches("writer-v[0-9]+")
                || !reviewerPromptVersion.matches("reviewer-v[0-9]+")
                || writerPromptVersion.length() > 50
                || reviewerPromptVersion.length() > 50) throw new IllegalArgumentException("Invalid prompt versions");
        if (timeoutSeconds < 1 || timeoutSeconds > 90 || maxOutputTokens < 100 || maxOutputTokens > 16000)
            throw new IllegalArgumentException("Invalid generation limits");
    }

    @Override
    public String toString() {
        return "GenerationProperties[provider=" + provider + ", secrets=redacted]";
    }
}
