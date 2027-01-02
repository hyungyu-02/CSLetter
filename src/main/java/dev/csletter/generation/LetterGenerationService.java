package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;

import dev.csletter.notify.GeneratedLetter;
import dev.csletter.notify.LetterNotifier;
import java.util.*;
import org.slf4j.*;
import org.springframework.stereotype.Service;

/** 한 호출은 한 시도입니다. 다음 호출/스케줄러가 retry_at 이후 재생성을 실행합니다. */
@Service
public class LetterGenerationService {
    private static final Logger log = LoggerFactory.getLogger(LetterGenerationService.class);
    private final GenerationStore store;
    private final SourceRetriever sources;
    private final LetterWriter writer;
    private final LetterReviewer reviewer;
    private final LetterValidator validator;
    private final LlmProvider provider;
    private final WebResearch research;
    private final LetterNotifier notifier;

    public LetterGenerationService(
            GenerationStore store,
            SourceRetriever sources,
            LetterWriter writer,
            LetterReviewer reviewer,
            LetterValidator validator,
            LlmProvider provider,
            WebResearch research,
            LetterNotifier notifier) {
        this.store = store;
        this.sources = sources;
        this.writer = writer;
        this.reviewer = reviewer;
        this.validator = validator;
        this.provider = provider;
        this.research = research;
        this.notifier = notifier;
    }

    public Optional<Map<String, Object>> generateNext() {
        return store.nextTopic().map(this::generate);
    }

    public Map<String, Object> generate(UUID topicId) {
        if (provider.name().equals("disabled")) throw new GenerationFailure("GENERATION_DISABLED", false);
        var optional = store.claim(topicId);
        if (optional.isEmpty()) return store.view(topicId);
        Claim claim = optional.get();
        String stage = "SOURCE";
        Draft published = null;
        try {
            if (claim.refs().isEmpty()) throw new GenerationFailure("NO_SOURCE_REFERENCES", false);
            Context context;
            if (research.enabled()) {
                stage = "RESEARCHER";
                context = research.collect(claim);
            } else {
                context = retrieveSources(claim);
            }
            stage = "WRITER";
            Draft draft = writeDraft(claim, context);
            stage = "REVIEWER";
            Review review = reviewDraft(claim, context, draft);
            stage = "REVIEW";
            if (!review.passed()) throw new GenerationFailure("REVIEW_REJECTED", true);
            stage = "RULE";
            validateDraft(claim, context, draft);
            stage = "DB_SAVE";
            if (store.publish(claim, draft)) published = draft;
        } catch (GenerationFailure failure) {
            store.fail(claim, stage, failure);
        } catch (org.springframework.dao.DataAccessException failure) {
            store.fail(claim, "DB_SAVE", new GenerationFailure("DB_SAVE_FAILED", true));
        } catch (Exception failure) {
            store.fail(claim, stage, new GenerationFailure("UNEXPECTED_GENERATION_ERROR", true));
        }
        if (published != null) notifyPublished(claim, published);
        return store.view(topicId);
    }

    private Context retrieveSources(Claim claim) {
        var retrieved = new ArrayList<Source>();
        for (var ref : claim.refs()) {
            Source source;
            try {
                source = sources.retrieve(ref);
                validateSource(ref, source);
            } catch (GenerationFailure failure) {
                store.source(claim, ref, null, failure.getMessage());
                throw failure;
            }
            store.source(claim, ref, source, null);
            retrieved.add(source);
        }
        return new Context(claim.question(), claim.category(), List.copyOf(retrieved), claim.feedback());
    }

    private void validateSource(SourceRef ref, Source source) {
        if (source == null) throw new GenerationFailure("INVALID_RETRIEVED_SOURCE", false);
        SourcePolicy.validate(source.url());
        if (!ref.id().equals(source.sourceId())
                || !ref.url().equals(source.url())
                || source.fetchedAt() == null
                || source.title() == null
                || source.title().length() > 500
                || source.kind() == null
                || !Set.of("LIVE", "FIXTURE").contains(source.kind())
                || source.content() == null
                || source.content().length() < 150
                || source.content().length() > 12000) throw new GenerationFailure("INVALID_RETRIEVED_SOURCE", false);
    }

    private Draft writeDraft(Claim claim, Context context) {
        var request = writer.request(context).forAttempt(claim.attemptId());
        store.callStarted(claim, request);
        var output = provider.complete(request);
        store.callReceived(claim, "WRITER", output);
        var raw = GenerationJson.usable(output);
        Draft draft = GenerationJson.draft(raw);
        store.draft(claim, raw);
        return draft;
    }

    private Review reviewDraft(Claim claim, Context context, Draft draft) {
        var request = reviewer.request(context, draft).forAttempt(claim.attemptId());
        store.callStarted(claim, request);
        var output = provider.complete(request);
        store.callReceived(claim, "REVIEWER", output);
        var raw = GenerationJson.usable(output);
        Review review = GenerationJson.review(raw);
        store.review(claim, raw);
        return review;
    }

    private void validateDraft(Claim claim, Context context, Draft draft) {
        var issues = validator.validate(context, draft);
        store.rules(claim, issues);
        if (!issues.isEmpty()) throw new GenerationFailure("RULE_REJECTED", true);
    }

    /** 공개(커밋) 이후에만 호출합니다. 알림 실패는 생성 결과에 영향을 주지 않습니다. */
    private void notifyPublished(Claim claim, Draft draft) {
        try {
            var info = store.publishedAttempt(claim);
            notifier.letterGenerated(new GeneratedLetter(
                    info.sortOrder(),
                    claim.category(),
                    draft.title(),
                    draft.markdown(),
                    info.cycle(),
                    info.attempt(),
                    info.completedAt()));
        } catch (Exception failure) {
            log.warn("Letter notification skipped code={}", failure.getClass().getSimpleName());
        }
    }
}
