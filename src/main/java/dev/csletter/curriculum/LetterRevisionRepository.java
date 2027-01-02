package dev.csletter.curriculum;

import java.util.*;
import org.springframework.data.jpa.repository.*;

public interface LetterRevisionRepository extends JpaRepository<LetterRevision, UUID> {
    Optional<LetterRevision> findFirstByLetterIdOrderByRevisionDesc(UUID letterId);

    /** 레터마다 가장 최근 수정본 하나씩입니다. */
    @Query(
            """
        select r from LetterRevision r where r.letter.id in :letterIds
          and r.revision = (select max(x.revision) from LetterRevision x where x.letter = r.letter)
        """)
    List<LetterRevision> findLatest(Collection<UUID> letterIds);
}
