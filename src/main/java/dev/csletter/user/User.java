package dev.csletter.user;

import dev.csletter.common.BaseEntity;
import dev.csletter.common.Checks;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Locale;

@Entity
@Table(name = "users", uniqueConstraints = @UniqueConstraint(name = "uk_users_email", columnNames = "email"))
public class User extends BaseEntity {
    @Column(nullable = false, length = 320, updatable = false)
    private String email;

    @Column(name = "email_verified_at", updatable = false)
    private Instant emailVerifiedAt;

    protected User() {}

    public User(String email) {
        this.email = Checks.text(email, "email", 320).strip().toLowerCase(Locale.ROOT);
        if (!this.email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) {
            throw new IllegalArgumentException("Invalid email format");
        }
    }

    public String getEmail() {
        return email;
    }

    public Instant getEmailVerifiedAt() {
        return emailVerifiedAt;
    }
}
