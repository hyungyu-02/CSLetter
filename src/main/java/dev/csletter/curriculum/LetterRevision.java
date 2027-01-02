package dev.csletter.curriculum;

import dev.csletter.common.*;
import jakarta.persistence.*;
import java.util.Objects;

@Entity
@Table(
        name = "letter_revisions",
        uniqueConstraints =
                @UniqueConstraint(
                        name = "uk_letter_revision",
                        columnNames = {"letter_id", "revision"}))
public class LetterRevision extends BaseEntity {
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "letter_id", nullable = false, updatable = false)
    private Letter letter;

    @Column(nullable = false, updatable = false)
    private int revision;

    @Column(nullable = false, length = 500, updatable = false)
    private String title;

    @Column(name = "content_markdown", nullable = false, columnDefinition = "text", updatable = false)
    private String contentMarkdown;

    protected LetterRevision() {}

    LetterRevision(Letter letter, int revision, String title, String contentMarkdown) {
        this.letter = Objects.requireNonNull(letter);
        if (revision < 1) throw new IllegalArgumentException("Revision must be positive");
        this.revision = revision;
        this.title = Checks.text(title, "title", 500);
        this.contentMarkdown = Checks.text(contentMarkdown, "content", Integer.MAX_VALUE);
    }

    public Letter getLetter() {
        return letter;
    }

    public int getRevision() {
        return revision;
    }

    public String getTitle() {
        return title;
    }

    public String getContentMarkdown() {
        return contentMarkdown;
    }
}
