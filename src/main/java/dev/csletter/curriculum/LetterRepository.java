package dev.csletter.curriculum;

import jakarta.persistence.LockModeType;
import java.util.*;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;

public interface LetterRepository extends JpaRepository<Letter, UUID> {
    Optional<Letter> findByTopicId(UUID topicId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from Letter l where l.id = :id")
    Optional<Letter> lockById(UUID id);

    @Query(
            """
        select l from Letter l join fetch l.topic t
        where l.status = dev.csletter.curriculum.LetterStatus.ACTIVE
          and t.status = dev.csletter.curriculum.TopicStatus.GENERATED
        order by l.sortOrder, l.id
        """)
    List<Letter> findActive();

    @Query(
            """
        select l from Letter l join fetch l.topic t
        where l.status = dev.csletter.curriculum.LetterStatus.ACTIVE
          and t.status = dev.csletter.curriculum.TopicStatus.GENERATED
          and not exists (select d.id from LetterDelivery d
              where d.user.id = :userId and d.letter = l and d.status = dev.csletter.delivery.DeliveryStatus.SENT)
        order by l.sortOrder, l.id
        """)
    List<Letter> findUnsentActive(UUID userId, Pageable page);
}
