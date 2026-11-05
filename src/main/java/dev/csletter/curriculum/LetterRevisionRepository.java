package dev.csletter.curriculum;

import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LetterRevisionRepository extends JpaRepository<LetterRevision, UUID> {
    Optional<LetterRevision> findFirstByLetterIdOrderByRevisionDesc(UUID letterId);
}
