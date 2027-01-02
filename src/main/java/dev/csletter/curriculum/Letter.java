package dev.csletter.curriculum;

import dev.csletter.common.*;
import jakarta.persistence.*;
import java.util.Objects;

@Entity
@Table(
        name = "letters",
        uniqueConstraints = {
            @UniqueConstraint(name = "uk_letter_topic", columnNames = "topic_id"),
            @UniqueConstraint(name = "uk_letter_order", columnNames = "sort_order")
        })
public class Letter extends BaseEntity {
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "topic_id", nullable = false, updatable = false)
    private Topic topic;

    @Column(name = "sort_order", nullable = false)
    private long sortOrder;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private LetterStatus status = LetterStatus.DRAFT;

    protected Letter() {}

    Letter(Topic topic) {
        this.topic = Objects.requireNonNull(topic);
        this.sortOrder = topic.getSortOrder();
    }

    void activate() {
        if (status == LetterStatus.ARCHIVED) throw new IllegalStateException("Archived letter cannot be activated");
        status = LetterStatus.ACTIVE;
    }

    void moveTo(long order) {
        sortOrder = Checks.order(order);
    }

    void archive() {
        status = LetterStatus.ARCHIVED;
    }

    public Topic getTopic() {
        return topic;
    }

    public long getSortOrder() {
        return sortOrder;
    }

    public LetterStatus getStatus() {
        return status;
    }
}
