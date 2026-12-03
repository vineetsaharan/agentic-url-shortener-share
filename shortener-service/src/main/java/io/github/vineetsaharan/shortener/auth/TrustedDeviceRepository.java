package io.github.vineetsaharan.shortener.auth;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface TrustedDeviceRepository extends JpaRepository<TrustedDevice, Long> {

    boolean existsByUserId(Long userId);

    Optional<TrustedDevice> findByUserIdAndDeviceHash(Long userId, String deviceHash);
}
