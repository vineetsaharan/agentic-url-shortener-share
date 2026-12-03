package io.github.vineetsaharan.api.security;

import io.github.vineetsaharan.api.config.ApiProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReviewerDirectoryTest {

    private static ReviewerDirectory directory(Map<String, String> reviewers) {
        return new ReviewerDirectory(new ApiProperties(".", "runs", Duration.ofMinutes(1), false, 2, 10,
                reviewers, null));
    }

    @Test
    void theServiceRefusesToStartWithoutReviewers() {
        assertThatThrownBy(() -> directory(Map.of())).isInstanceOf(IllegalStateException.class).hasMessageContaining("No reviewers configured");
    }

    @Test
    void shortTokensAndOddNamesAreRefused() {
        assertThatThrownBy(() -> directory(Map.of("alice", "short"))).hasMessageContaining("at least 16");
        assertThatThrownBy(() -> directory(Map.of("Alice Smith", "a-long-enough-token-1234"))).hasMessageContaining("Reviewer names");
    }

    @Test
    void aTokenIdentifiesExactlyItsOwner() {
        ReviewerDirectory directory = directory(Map.of("alice", "alice-token-0123456789", "bob", "bob-token-0123456789abc"));
        assertThat(directory.authenticate("alice-token-0123456789")).contains("alice");
        assertThat(directory.authenticate("bob-token-0123456789abc")).contains("bob");
        assertThat(directory.authenticate("alice-token-0123456780")).isEmpty();
        assertThat(directory.authenticate("")).isEmpty();
        assertThat(directory.authenticate(null)).isEmpty();
    }
}
