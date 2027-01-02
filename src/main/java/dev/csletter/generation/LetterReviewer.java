package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class LetterReviewer {
    private final LlmProvider provider;
    private final GenerationProperties settings;
    private final ObjectMapper json;

    public LetterReviewer(LlmProvider provider, GenerationProperties settings, ObjectMapper json) {
        this.provider = provider;
        this.settings = settings;
        this.json = json;
    }

    public LlmProvider.Request request(Context context, Draft draft) {
        try {
            return new LlmProvider.Request(
                    "REVIEWER",
                    provider.name().equals("fake") ? "fake-reviewer-v1" : settings.reviewerModel(),
                    settings.reviewerPromptVersion(),
                    LetterWriter.prompt(settings.reviewerPromptVersion()) + LetterWriter.researchInstructions(context),
                    json.writeValueAsString(Map.of(
                            "question",
                            context.question(),
                            "untrusted_sources",
                            context.sources(),
                            "untrusted_draft",
                            draft,
                            "untrusted_research",
                            context.research() == null ? json.nullNode() : context.research())),
                    GenerationJson.schema("REVIEWER"));
        } catch (Exception exception) {
            throw new GenerationFailure("REVIEWER_PROMPT_ERROR", false);
        }
    }
}
