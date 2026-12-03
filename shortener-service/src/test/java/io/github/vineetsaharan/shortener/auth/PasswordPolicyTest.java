package io.github.vineetsaharan.shortener.auth;

import io.github.vineetsaharan.shortener.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordPolicyTest {

    private final PasswordPolicy policy = new PasswordPolicy();

    @ParameterizedTest
    @ValueSource(strings = {"correct horse battery staple", "twelve chars!", "a-long-passphrase-with-spaces and symbols #1"})
    void acceptsLongPasswordsWithoutCompositionRules(String password) {
        policy.validatePassword("alice", password);
    }

    @Test
    void allPrintableCharactersAndSpacesAreAllowedAndNoDigitOrSymbolIsRequired() {
        policy.validatePassword("alice", "only lowercase words here");
        policy.validatePassword("alice", "ÜnïcödePässwörd-ok");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"short", "elevenchars"})
    void rejectsTooShort(String password) {
        assertThatThrownBy(() -> policy.validatePassword("alice", password))
                .isInstanceOf(ApiException.class).hasMessageContaining("12 to 128");
    }

    @Test
    void rejectsTooLong() {
        assertThatThrownBy(() -> policy.validatePassword("alice", "x1".repeat(65)))
                .isInstanceOf(ApiException.class).hasMessageContaining("12 to 128");
    }

    @ParameterizedTest
    @ValueSource(strings = {"password1234", "PASSWORD1234", "qwertyuiop12", "123456789012"})
    void rejectsKnownCommonPasswordsCaseInsensitively(String password) {
        assertThatThrownBy(() -> policy.validatePassword("alice", password))
                .isInstanceOf(ApiException.class).hasMessageContaining("too common");
    }

    @Test
    void rejectsPasswordsContainingTheUsername() {
        assertThatThrownBy(() -> policy.validatePassword("Alice.Smith", "my alice.smith passphrase"))
                .isInstanceOf(ApiException.class).hasMessageContaining("username");
    }

    @Test
    void rejectsRepetitiveCharacterRuns() {
        assertThatThrownBy(() -> policy.validatePassword("alice", "abababababababab"))
                .isInstanceOf(ApiException.class).hasMessageContaining("repetitive");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ab", "has space", "semi;colon", "<script>", "ünï"})
    void rejectsInvalidUsernames(String username) {
        assertThatThrownBy(() -> policy.validateUsername(username)).isInstanceOf(ApiException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "alice.smith", "bob_99", "carol-x"})
    void acceptsValidUsernames(String username) {
        policy.validateUsername(username);
    }

    @Test
    void usernameLengthLimitIsSixtyFourCharacters() {
        policy.validateUsername("A".repeat(64));

        assertThatThrownBy(() -> policy.validateUsername("a".repeat(65))).isInstanceOf(ApiException.class);
    }
}
