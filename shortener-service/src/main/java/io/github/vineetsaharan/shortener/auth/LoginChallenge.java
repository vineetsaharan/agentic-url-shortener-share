package io.github.vineetsaharan.shortener.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * A pending second step. Holds a keyed hash of the code, never the code, and is single-use: once consumed, expired or
 * out of attempts it can never succeed.
 */
@Entity
@Table(name = "login_challenges")
public class LoginChallenge {

    @Id
    private String id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "code_hash", nullable = false, updatable = false)
    private String codeHash;

    @Column(name = "device_hash", updatable = false)
    private String deviceHash;

    @Column(updatable = false)
    private String country;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(nullable = false)
    private int attempts;

    @Column(nullable = false)
    private boolean consumed;

    protected LoginChallenge() {
    }

    public LoginChallenge(String id, Long userId, String codeHash, String deviceHash, String country,
                          Instant createdAt, Instant expiresAt) {
        this.id = id;
        this.userId = userId;
        this.codeHash = codeHash;
        this.deviceHash = deviceHash;
        this.country = country;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public String getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public String getCodeHash() {
        return codeHash;
    }

    public String getDeviceHash() {
        return deviceHash;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public int getAttempts() {
        return attempts;
    }

    public boolean isConsumed() {
        return consumed;
    }

    public boolean isUsableAt(Instant now) {
        return !consumed && now.isBefore(expiresAt);
    }

    public void recordAttempt() {
        attempts++;
    }

    public void consume() {
        consumed = true;
    }
}
