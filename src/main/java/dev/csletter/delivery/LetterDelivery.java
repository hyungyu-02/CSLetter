package dev.csletter.delivery;

import dev.csletter.common.*;
import dev.csletter.curriculum.*;
import dev.csletter.user.User;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;

@Entity
@Table(
        name = "letter_deliveries",
        uniqueConstraints = {
            @UniqueConstraint(
                    name = "uk_delivery_user_letter",
                    columnNames = {"user_id", "letter_id"}),
            @UniqueConstraint(
                    name = "uk_delivery_user_slot",
                    columnNames = {"user_id", "scheduled_at"})
        })
public class LetterDelivery extends BaseEntity {
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "letter_id", nullable = false, updatable = false)
    private Letter letter;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "revision_id", nullable = false, updatable = false)
    private LetterRevision revision;

    @Column(name = "scheduled_at", nullable = false, updatable = false)
    private Instant scheduledAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private DeliveryStatus status = DeliveryStatus.PENDING;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "failure_code", length = 100)
    private String failureCode;

    protected LetterDelivery() {}

    public LetterDelivery(User user, Letter letter, LetterRevision revision, Instant scheduledAt) {
        this.user = Objects.requireNonNull(user);
        this.letter = Objects.requireNonNull(letter);
        this.revision = Objects.requireNonNull(revision);
        if (letter.getId() == null
                || !letter.getId().equals(revision.getLetter().getId())) {
            throw new IllegalArgumentException("Revision must belong to this persisted Letter");
        }
        this.scheduledAt = Objects.requireNonNull(scheduledAt);
    }

    void start() {
        if (status != DeliveryStatus.PENDING && status != DeliveryStatus.FAILED) {
            throw new IllegalStateException("Only pending or failed deliveries can start");
        }
        status = DeliveryStatus.PROCESSING;
        attemptCount++;
        failureCode = null;
    }

    /** 다음 발송일에 새 재시도 묶음을 시작합니다. 레터와 Revision은 그대로입니다. */
    void restart() {
        if (status != DeliveryStatus.FAILED) throw new IllegalStateException("Only failed deliveries can restart");
        attemptCount = 0;
    }

    void sent(Instant at) {
        if (status != DeliveryStatus.PROCESSING) throw new IllegalStateException("Delivery is not processing");
        if (Objects.requireNonNull(at).isBefore(scheduledAt)) throw new IllegalArgumentException("Invalid sent time");
        status = DeliveryStatus.SENT;
        sentAt = at;
    }

    void fail(String code) {
        if (status != DeliveryStatus.PROCESSING) throw new IllegalStateException("Delivery is not processing");
        failureCode = Checks.text(code, "failureCode", 100);
        status = DeliveryStatus.FAILED;
    }

    /** 접수 증거(HTTP/서명된 이벤트)가 도착하면 불명확한 실패도 해소합니다. */
    void accepted(Instant at) {
        if (status == DeliveryStatus.SENT) return;
        if (status != DeliveryStatus.PROCESSING && status != DeliveryStatus.FAILED) {
            throw new IllegalStateException("Delivery was not attempted");
        }
        status = DeliveryStatus.SENT;
        sentAt = at.isBefore(scheduledAt) ? scheduledAt : at;
        failureCode = null;
    }

    public User getUser() {
        return user;
    }

    public Letter getLetter() {
        return letter;
    }

    public LetterRevision getRevision() {
        return revision;
    }

    public Instant getScheduledAt() {
        return scheduledAt;
    }

    public DeliveryStatus getStatus() {
        return status;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public Instant getSentAt() {
        return sentAt;
    }

    public String getFailureCode() {
        return failureCode;
    }
}
