package dev.csletter.generation;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import static dev.csletter.generation.GenerationData.*;

@Component
public class LetterWriter {
    private final LlmProvider provider;
    private final GenerationProperties settings;
    private final ObjectMapper json;
    public LetterWriter(LlmProvider provider, GenerationProperties settings, ObjectMapper json) { this.provider = provider; this.settings = settings; this.json = json; }
    public LlmProvider.Request request(Context context) {
        try {
            return new LlmProvider.Request("WRITER", provider.name().equals("fake") ? "fake-writer-v1" : settings.writerModel(), settings.writerPromptVersion(),
                    prompt(settings.writerPromptVersion()), json.writeValueAsString(Map.of("question", context.question(), "category", context.category(),
                    "untrusted_sources", context.sources(), "previous_feedback", context.feedback())), GenerationJson.schema("WRITER"));
        } catch (Exception exception) { throw new GenerationFailure("WRITER_PROMPT_ERROR", false); }
    }
    static String prompt(String version) throws Exception {
        if (!version.matches("(writer|reviewer)-v[0-9]+")) throw new IllegalArgumentException();
        try (var in = new ClassPathResource("generation/prompts/" + version + ".txt").getInputStream()) { return new String(in.readAllBytes(), StandardCharsets.UTF_8); }
    }
}
