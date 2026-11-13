package dev.csletter.generation;

import java.util.*;
import org.springframework.stereotype.Service;
import static dev.csletter.generation.GenerationData.*;

/** 한 호출은 한 시도입니다. 다음 호출/스케줄러가 retry_at 이후 재생성을 실행합니다. */
@Service
public class LetterGenerationService {
    private final GenerationStore store;
    private final SourceRetriever sources;
    private final LetterWriter writer;
    private final LetterReviewer reviewer;
    private final LetterValidator validator;
    private final LlmProvider provider;
    private final WebResearch research;
    public LetterGenerationService(GenerationStore store, SourceRetriever sources, LetterWriter writer, LetterReviewer reviewer, LetterValidator validator, LlmProvider provider, WebResearch research) {
        this.store=store;this.sources=sources;this.writer=writer;this.reviewer=reviewer;this.validator=validator;this.provider=provider;this.research=research;
    }
    public Optional<Map<String,Object>> generateNext() {
        return store.nextTopic().map(this::generate);
    }
    public Map<String,Object> generate(UUID topicId) {
        if (provider.name().equals("disabled")) throw new GenerationFailure("GENERATION_DISABLED",false);
        var optional=store.claim(topicId);
        if(optional.isEmpty()) return store.view(topicId);
        Claim claim=optional.get(); String stage="SOURCE";
        try {
            if(claim.refs().isEmpty()) throw new GenerationFailure("NO_SOURCE_REFERENCES",false);
            Context context;
            if (research.enabled()) {
                stage="RESEARCHER";
                context=research.collect(claim);
            } else {
                var retrieved=new ArrayList<Source>();
                for(var ref:claim.refs()) {
                    Source source;
                    try {
                        source=sources.retrieve(ref);
                        if(source==null) throw new GenerationFailure("INVALID_RETRIEVED_SOURCE",false);
                        SourcePolicy.validate(source.url());
                        if(!ref.id().equals(source.sourceId()) || !ref.url().equals(source.url()) || source.fetchedAt()==null || source.title()==null || source.title().length()>500 || source.kind()==null || !Set.of("LIVE","FIXTURE").contains(source.kind()) || source.content()==null || source.content().length()<150 || source.content().length()>12000) throw new GenerationFailure("INVALID_RETRIEVED_SOURCE",false);
                    } catch(GenerationFailure failure){store.source(claim,ref,null,failure.getMessage());throw failure;}
                    store.source(claim,ref,source,null);retrieved.add(source);
                }
                context=new Context(claim.question(),claim.category(),List.copyOf(retrieved),claim.feedback());
            }
            stage="WRITER";
            var request=writer.request(context).forAttempt(claim.attemptId());store.callStarted(claim,request);
            var output=provider.complete(request);store.callReceived(claim,"WRITER",output);
            var raw=GenerationJson.usable(output); Draft draft=GenerationJson.draft(raw);store.draft(claim,raw);
            stage="REVIEWER";
            request=reviewer.request(context,draft).forAttempt(claim.attemptId());store.callStarted(claim,request);
            output=provider.complete(request);store.callReceived(claim,"REVIEWER",output);
            raw=GenerationJson.usable(output);Review review=GenerationJson.review(raw);store.review(claim,raw);
            stage="REVIEW";
            if(!review.passed()) throw new GenerationFailure("REVIEW_REJECTED",true);
            stage="RULE";
            var issues=validator.validate(context,draft);store.rules(claim,issues);
            if(!issues.isEmpty()) throw new GenerationFailure("RULE_REJECTED",true);
            stage="DB_SAVE";store.publish(claim,draft);
        } catch(GenerationFailure failure) {store.fail(claim,stage,failure);}
        catch(org.springframework.dao.DataAccessException failure){
            store.fail(claim,"DB_SAVE",new GenerationFailure("DB_SAVE_FAILED",true));
        } catch(Exception failure){store.fail(claim,stage,new GenerationFailure("UNEXPECTED_GENERATION_ERROR",true));}
        return store.view(topicId);
    }
}
