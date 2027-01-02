package dev.csletter.generation;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("csletter.generation.research")
public record ResearchProperties(String mode, String model, int maxToolCalls, int timeoutSeconds) {
    public ResearchProperties {
        mode = mode == null ? "web" : mode;
        model = model == null ? "" : model;
        maxToolCalls = maxToolCalls == 0 ? 3 : maxToolCalls;
        timeoutSeconds = timeoutSeconds == 0 ? 120 : timeoutSeconds;
        if (!mode.equals("web") && !mode.equals("http")
                || model.length() > 128
                || maxToolCalls < 1
                || maxToolCalls > 5
                || timeoutSeconds < 1
                || timeoutSeconds > 180) throw new IllegalArgumentException("Invalid research settings");
    }

    public boolean enabled(LlmProvider provider) {
        return mode.equals("web") && provider.name().equals("openai");
    }
}
