package io.github.vineetsaharan.shortener.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** A device an account has successfully signed in from, remembered only as a keyed hash of its identifier. */
@Entity
@Table(name = "trusted_devices")
public class TrustedDevice {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "device_hash", nullable = false, updatable = false)
    private String deviceHash;

    @Column(name = "first_seen", nullable = false, updatable = false)
    private Instant firstSeen;

    @Column(name = "last_seen", nullable = false)
    private Instant lastSeen;

    protected TrustedDevice() {
    }

    public TrustedDevice(Long userId, String deviceHash, Instant now) {
        this.userId = userId;
        this.deviceHash = deviceHash;
        this.firstSeen = now;
        this.lastSeen = now;
    }

    public void seenAt(Instant now) {
        this.lastSeen = now;
    }
}
