package io.github.vineetsaharan.shortener.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;

public interface LoginChallengeRepository extends JpaRepository<LoginChallenge, String> {

    long countByUserIdAndCreatedAtAfter(Long userId, Instant since);

    /** Only the newest challenge for an account may be completed; older pending ones are retired. */
    @Modifying
    @Query("update LoginChallenge c set c.consumed = true where c.userId = :userId and c.consumed = false")
    int retirePending(Long userId);
}
