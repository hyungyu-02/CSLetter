package dev.csletter.archive;

import dev.csletter.curriculum.*;
import dev.csletter.delivery.LetterDelivery;
import dev.csletter.delivery.LetterDeliveryRepository;
import dev.csletter.email.SafeMarkdown;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사용자가 실제로 받은 레터만 다시 보여 줍니다.
 *
 * <p>고친 레터는 이미 받은 사용자에게도 최신 Revision으로 보여 주므로 받은 메일과 다를 수 있습니다. 운영자가 내린(ARCHIVED) 레터는 목록과 본문에서 모두 뺍니다.
 * 다른 사용자의 레터나 아직 받지 않은 레터는 존재 여부를 드러내지 않도록 똑같이 404로 응답합니다.
 */
@Service
@Transactional(readOnly = true)
public class LetterArchiveService {
    public record Summary(UUID letterId, int number, String title, String category, Instant sentAt) {}

    public record Detail(
            UUID letterId,
            int number,
            String title,
            String category,
            Instant sentAt,
            String html,
            UUID previousLetterId,
            UUID nextLetterId,
            int total) {}

    private final LetterDeliveryRepository deliveries;
    private final LetterRevisionRepository revisions;
    private final SafeMarkdown markdown;

    public LetterArchiveService(
            LetterDeliveryRepository deliveries, LetterRevisionRepository revisions, SafeMarkdown markdown) {
        this.deliveries = deliveries;
        this.revisions = revisions;
        this.markdown = markdown;
    }

    /** 최신순. number는 사용자가 받은 순서(1부터)입니다. */
    public List<Summary> list(UUID userId) {
        var received = received(userId);
        var titles =
                revisions
                        .findLatest(received.stream()
                                .map(delivery -> delivery.getLetter().getId())
                                .toList())
                        .stream()
                        .collect(Collectors.toMap(
                                revision -> revision.getLetter().getId(), LetterRevision::getTitle));
        var result = new ArrayList<Summary>(received.size());
        for (int i = received.size() - 1; i >= 0; i--) {
            var delivery = received.get(i);
            var letter = delivery.getLetter();
            result.add(new Summary(
                    letter.getId(),
                    i + 1,
                    titles.get(letter.getId()),
                    letter.getTopic().getCategory(),
                    delivery.getSentAt()));
        }
        return result;
    }

    public Optional<Detail> detail(UUID userId, UUID letterId) {
        var received = received(userId);
        for (int i = 0; i < received.size(); i++) {
            var delivery = received.get(i);
            if (!delivery.getLetter().getId().equals(letterId)) continue;
            var revision =
                    revisions.findFirstByLetterIdOrderByRevisionDesc(letterId).orElseThrow();
            var topic = delivery.getLetter().getTopic();
            return Optional.of(new Detail(
                    letterId,
                    i + 1,
                    revision.getTitle(),
                    topic.getCategory(),
                    delivery.getSentAt(),
                    markdown.toHtml(revision.getContentMarkdown()),
                    i > 0 ? received.get(i - 1).getLetter().getId() : null,
                    i < received.size() - 1 ? received.get(i + 1).getLetter().getId() : null,
                    received.size()));
        }
        return Optional.empty();
    }

    private List<LetterDelivery> received(UUID userId) {
        return deliveries.findSent(userId).stream()
                .filter(delivery -> delivery.getLetter().getStatus() != LetterStatus.ARCHIVED)
                .toList();
    }
}
