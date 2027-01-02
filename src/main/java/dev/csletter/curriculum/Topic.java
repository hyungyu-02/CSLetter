package dev.csletter.curriculum;

import dev.csletter.common.*;
import jakarta.persistence.*;

@Entity
@Table(name = "topics", uniqueConstraints = @UniqueConstraint(name = "uk_topic_order", columnNames = "sort_order"))
public class Topic extends BaseEntity {
    @Column(nullable = false, length = 100)
    private String category;

    @Column(nullable = false, length = 500)
    private String question;

    @Column(name = "sort_order", nullable = false)
    private long sortOrder;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private TopicStatus status = TopicStatus.PENDING;

    protected Topic() {}

    public Topic(String category, String question, long sortOrder) {
        this.category = Checks.text(category, "category", 100);
        this.question = Checks.text(question, "question", 500);
        this.sortOrder = Checks.order(sortOrder);
    }

    void moveTo(long order) {
        sortOrder = Checks.order(order);
    }

    void generated() {
        if (status == TopicStatus.ARCHIVED) throw new IllegalStateException("Archived topic cannot be generated");
        status = TopicStatus.GENERATED;
    }

    void archive() {
        status = TopicStatus.ARCHIVED;
    }

    public void defer() {
        if (status != TopicStatus.PENDING) throw new IllegalStateException("Only pending topics can be deferred");
        status = TopicStatus.DEFERRED;
    }

    public String getCategory() {
        return category;
    }

    public String getQuestion() {
        return question;
    }

    public long getSortOrder() {
        return sortOrder;
    }

    public TopicStatus getStatus() {
        return status;
    }
}
