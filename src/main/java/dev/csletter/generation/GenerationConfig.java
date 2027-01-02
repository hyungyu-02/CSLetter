package dev.csletter.generation;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

@Configuration
@EnableConfigurationProperties({GenerationProperties.class, ResearchProperties.class})
public class GenerationConfig {
    @Bean
    LlmProvider llmProvider(
            GenerationProperties settings, Environment environment, ObjectMapper json, LlmCallBudget budget) {
        if (!settings.provider().equals("disabled")) {
            try {
                LetterWriter.prompt(settings.writerPromptVersion());
                LetterWriter.prompt(settings.reviewerPromptVersion());
            } catch (Exception exception) {
                throw new IllegalArgumentException("Configured prompt resource unavailable");
            }
        }
        return switch (settings.provider()) {
            case "fake" -> {
                if (!environment.matchesProfiles("local | test") || environment.matchesProfiles("prod"))
                    throw new IllegalArgumentException("Fake generation requires local/test without prod");
                yield new FakeLlmProvider(json);
            }
            case "openai" -> {
                if (environment.matchesProfiles("local")
                        || settings.apiKey().isBlank()
                        || settings.writerModel().isBlank()
                        || settings.reviewerModel().isBlank()
                        || settings.writerModel().length() > 128
                        || settings.reviewerModel().length() > 128)
                    throw new IllegalArgumentException("Explicit nonlocal OpenAI key and models required");
                yield new OpenAiLlmProvider(
                        HttpClient.newBuilder()
                                .connectTimeout(Duration.ofSeconds(5))
                                .build(),
                        URI.create("https://api.openai.com/v1/responses"),
                        settings.apiKey(),
                        json,
                        Duration.ofSeconds(settings.timeoutSeconds()),
                        settings.maxOutputTokens(),
                        request -> budget.consume(request.attemptId()));
            }
            case "disabled" ->
                new LlmProvider() {
                    public String name() {
                        return "disabled";
                    }

                    public Response complete(Request request) {
                        throw new GenerationFailure("GENERATION_DISABLED", false);
                    }
                };
            default -> throw new IllegalArgumentException("Unknown generation provider");
        };
    }

    @Bean(destroyMethod = "close")
    HttpSourceRetriever httpSourceRetriever(Clock clock) {
        return new HttpSourceRetriever(clock);
    }

    @Bean
    @Primary
    SourceRetriever sourceRetriever(LlmProvider provider, HttpSourceRetriever http, Clock clock) {
        if (provider.name().equals("fake")) return new FixtureSourceRetriever(clock);
        return ref -> {
            if (ref.fixtureKey() != null) throw new GenerationFailure("FIXTURE_NOT_ALLOWED_FOR_LIVE_GENERATION", false);
            return http.retrieve(ref);
        };
    }
}
