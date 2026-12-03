package dev.csletter.archive;

import dev.csletter.curriculum.LetterStatus;
import dev.csletter.delivery.LetterDelivery;
import dev.csletter.delivery.LetterDeliveryRepository;
import dev.csletter.email.SafeMarkdown;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사용자가 실제로 받은 레터만 다시 보여 줍니다.
 *
 * <p>발송 당시의 Revision을 그대로 보여 주고, 운영자가 내린(ARCHIVED) 레터는 목록과 본문에서 모두 뺍니다.
 * 다른 사용자의 레터나 아직 받지 않은 레터는 존재 여부를 드러내지 않도록 똑같이 404로 응답합니다.
 */
@Service
@Transactional(readOnly = true)
public class LetterArchiveService {
    public record Summary(UUID letterId, int number, String title, String category, Instant sentAt) { }
    public record Detail(UUID letterId, int number, String title, String category, Instant sentAt, String html,
                         UUID previousLetterId, UUID nextLetterId, int total) { }

    private final LetterDeliveryRepository deliveries;
    private final SafeMarkdown markdown;

    public LetterArchiveService(LetterDeliveryRepository deliveries, SafeMarkdown markdown) {
        this.deliveries = deliveries;
        this.markdown = markdown;
    }

    /** 최신순. number는 사용자가 받은 순서(1부터)입니다. */
    public List<Summary> list(UUID userId) {
        var received = received(userId);
        var result = new ArrayList<Summary>(received.size());
        for (int i = received.size() - 1; i >= 0; i--) result.add(summary(received.get(i), i + 1));
        return result;
    }

    public Optional<Detail> detail(UUID userId, UUID letterId) {
        var received = received(userId);
        for (int i = 0; i < received.size(); i++) {
            var delivery = received.get(i);
            if (!delivery.getLetter().getId().equals(letterId)) continue;
            var revision = delivery.getRevision();
            var topic = delivery.getLetter().getTopic();
            return Optional.of(new Detail(letterId, i + 1, revision.getTitle(), topic.getCategory(), delivery.getSentAt(),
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

    private Summary summary(LetterDelivery delivery, int number) {
        return new Summary(delivery.getLetter().getId(), number, delivery.getRevision().getTitle(),
                delivery.getLetter().getTopic().getCategory(), delivery.getSentAt());
    }
}
