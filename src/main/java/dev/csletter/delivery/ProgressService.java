package dev.csletter.delivery;

import dev.csletter.curriculum.*;
import java.util.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class ProgressService {
    private final LetterRepository letters;
    private final TopicRepository topics;
    private final LetterDeliveryRepository deliveries;

    public ProgressService(LetterRepository letters, TopicRepository topics, LetterDeliveryRepository deliveries) {
        this.letters = letters;
        this.topics = topics;
        this.deliveries = deliveries;
    }

    public List<Letter> activeLetters() {
        return letters.findActive();
    }

    public List<LetterDelivery> sentLetters(UUID userId) {
        return deliveries.findSent(userId);
    }

    /** 조회 결과는 예약이 아닙니다. 실제 생성은 DeliveryService의 사용자 잠금 안에서 다시 조회합니다. */
    public Optional<Letter> nextLetter(UUID userId) {
        List<LetterDelivery> outstanding = deliveries.findOutstanding(userId, PageRequest.of(0, 1));
        if (!outstanding.isEmpty()) {
            Letter letter = outstanding.getFirst().getLetter();
            // 보류/처리 중/실패한 발송을 건너뛰지 않습니다. ARCHIVED 재시도는 명시적인 운영 판단이 필요합니다.
            return letter.getStatus() == LetterStatus.ACTIVE ? Optional.of(letter) : Optional.empty();
        }
        return letters.findUnsentActive(userId, PageRequest.of(0, 1)).stream()
                .findFirst()
                .filter(letter -> topics.countUnavailableBefore(letter.getSortOrder()) == 0);
    }
}
