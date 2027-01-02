package dev.csletter.curriculum;

import jakarta.persistence.LockModeType;
import java.util.*;
import org.springframework.data.jpa.repository.*;

public interface TopicRepository extends JpaRepository<Topic, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Topic t where t.id = :id")
    Optional<Topic> lockById(UUID id);

    /** 앞선 미생성 Topic 또는 DRAFT Letter를 건너뛰지 않도록 합니다. */
    @Query(
            """
        select count(t) from Topic t
        where t.sortOrder < :order
          and t.status <> dev.csletter.curriculum.TopicStatus.ARCHIVED
          and (t.status in (dev.csletter.curriculum.TopicStatus.PENDING, dev.csletter.curriculum.TopicStatus.DEFERRED)
            or exists (select l.id from Letter l where l.topic = t and l.status = dev.csletter.curriculum.LetterStatus.DRAFT))
        """)
    long countUnavailableBefore(long order);
}
