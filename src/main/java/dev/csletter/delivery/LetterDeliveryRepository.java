package dev.csletter.delivery;

import java.time.Instant;
import java.util.*;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;

public interface LetterDeliveryRepository extends JpaRepository<LetterDelivery, UUID> {
    Optional<LetterDelivery> findByUserIdAndLetterId(UUID userId, UUID letterId);

    Optional<LetterDelivery> findByUserIdAndScheduledAt(UUID userId, Instant scheduledAt);

    @Query("select d.user.id from LetterDelivery d where d.id = :id")
    Optional<UUID> findOwnerId(UUID id);

    @Query(
            """
        select d from LetterDelivery d join fetch d.letter join fetch d.revision
        where d.user.id = :userId and d.status <> dev.csletter.delivery.DeliveryStatus.SENT
        order by d.createdAt, d.id
        """)
    List<LetterDelivery> findOutstanding(UUID userId, Pageable page);

    @Query(
            """
        select d from LetterDelivery d join fetch d.letter join fetch d.revision
        where d.user.id = :userId and d.status = dev.csletter.delivery.DeliveryStatus.SENT
        order by d.sentAt, d.id
        """)
    List<LetterDelivery> findSent(UUID userId);
}
