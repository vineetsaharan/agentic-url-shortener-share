package io.github.vineetsaharan.api.security;

import io.github.vineetsaharan.api.config.ApiProperties;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Who may use the API. Each reviewer has their own token, so a decision is always filed under the person who made it.
 * Tokens are kept only as hashes and compared in constant time. With no reviewers configured the service does not start:
 * an approval API that anyone can call would defeat the point of having approvals.
 */
@Component
public final class ReviewerDirectory {

    private static final Pattern NAME = Pattern.compile("[a-z0-9._-]{1,32}");
    private static final int MIN_TOKEN_LENGTH = 16;

    private final Map<String, byte[]> hashesByName = new LinkedHashMap<>();

    public ReviewerDirectory(ApiProperties properties) {
        properties.reviewers().forEach((name, token) -> {
            if (!NAME.matcher(name).matches()) {
                throw new IllegalStateException("Reviewer names are 1-32 characters of a-z, 0-9, '.', '_' or '-'");
            }
            if (token == null || token.length() < MIN_TOKEN_LENGTH) {
                throw new IllegalStateException("The token for reviewer '" + name + "' must be at least " + MIN_TOKEN_LENGTH + " characters");
            }
            hashesByName.put(name, sha256(token));
        });
        if (hashesByName.isEmpty()) {
            throw new IllegalStateException("No reviewers configured. Set an access token per reviewer in the environment, "
                    + "for example ORCHESTRATOR_REVIEWERS_ALICE=<a long random value>.");
        }
    }

    /** The reviewer who owns this token, if any. Every candidate is compared so timing does not reveal a match. */
    public Optional<String> authenticate(String token) {
        if (token == null || token.isEmpty()) {
            return Optional.empty();
        }
        byte[] candidate = sha256(token);
        String found = null;
        for (Map.Entry<String, byte[]> entry : hashesByName.entrySet()) {
            if (MessageDigest.isEqual(candidate, entry.getValue())) {
                found = entry.getKey();
            }
        }
        return Optional.ofNullable(found);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
