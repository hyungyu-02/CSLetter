package dev.csletter.curriculum;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class CurriculumService {
    private final TopicRepository topics;
    private final LetterRepository letters;
    private final LetterRevisionRepository revisions;

    public CurriculumService(TopicRepository topics, LetterRepository letters, LetterRevisionRepository revisions) {
        this.topics = topics;
        this.letters = letters;
        this.revisions = revisions;
    }

    /** LLM 파이프라인 없이 콘텐츠를 저장하고 공개하는 도메인 작업입니다. */
    public Letter publish(UUID topicId, String title, String markdown) {
        Topic topic = topics.lockById(topicId).orElseThrow(() -> new IllegalArgumentException("Topic not found"));
        if (topic.getStatus() == TopicStatus.ARCHIVED) throw new IllegalStateException("Topic archived");
        if (letters.findByTopicId(topicId).isPresent())
            throw new IllegalStateException("Letter already exists; append a revision");
        Letter letter = letters.save(new Letter(topic));
        revisions.save(new LetterRevision(letter, 1, title, markdown));
        topic.generated();
        letter.activate();
        return letter;
    }

    public LetterRevision revise(UUID letterId, String title, String markdown) {
        Letter letter = letters.lockById(letterId).orElseThrow(() -> new IllegalArgumentException("Letter not found"));
        if (letter.getStatus() == LetterStatus.ARCHIVED) throw new IllegalStateException("Letter archived");
        int number = revisions
                .findFirstByLetterIdOrderByRevisionDesc(letterId)
                .map(revision -> revision.getRevision() + 1)
                .orElse(1);
        return revisions.save(new LetterRevision(letter, number, title, markdown));
    }

    public void moveTopic(UUID topicId, long sortOrder) {
        Topic topic = topics.lockById(topicId).orElseThrow(() -> new IllegalArgumentException("Topic not found"));
        topic.moveTo(sortOrder);
        letters.findByTopicId(topicId).ifPresent(letter -> letter.moveTo(sortOrder));
    }

    public void archiveTopic(UUID topicId) {
        Topic topic = topics.lockById(topicId).orElseThrow(() -> new IllegalArgumentException("Topic not found"));
        topic.archive();
        letters.findByTopicId(topicId).ifPresent(Letter::archive);
    }
}
