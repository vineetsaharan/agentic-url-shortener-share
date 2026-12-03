package io.github.vineetsaharan.shortener.auth;

import io.github.vineetsaharan.shortener.analytics.ClientInfo;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/auth")
public class AuthController {

    static final String DEVICE_HEADER = "X-Device-Id";
    private static final Pattern DEVICE_ID = Pattern.compile("^[A-Za-z0-9._-]{8,64}$");

    /** Passwords are write-only: they are accepted here and never serialised or logged. */
    public record Credentials(@NotBlank @Size(max = 64) String username, @NotBlank @Size(max = 128) String password) {
        @Override
        public String toString() {
            return "Credentials[username=" + username + ", password=***]";
        }
    }

    public record TokenResponse(String accessToken, String tokenType, long expiresIn) { }

    /** The second step is required; the code itself travels out of band and is never in this response. */
    public record ChallengeResponse(String challengeId, String method, long expiresIn) { }

    public record VerifyRequest(@NotBlank @Size(max = 64) String challengeId, @NotBlank @Size(max = 12) String code) {
        @Override
        public String toString() {
            return "VerifyRequest[challengeId=" + challengeId + ", code=***]";
        }
    }

    private final AuthService auth;
    private final Clock clock;

    public AuthController(AuthService auth, Clock clock) {
        this.auth = auth;
        this.clock = clock;
    }

    @PostMapping("/register")
    public ResponseEntity<Void> register(@Valid @RequestBody Credentials credentials) {
        auth.register(credentials.username(), credentials.password());
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody Credentials credentials, HttpServletRequest request) {
        LoginResult result = auth.login(credentials.username(), credentials.password(), context(request));
        return switch (result) {
            case LoginResult.Authenticated authenticated -> ResponseEntity.ok(tokenResponse(authenticated.token()));
            case LoginResult.ChallengeRequired required -> ResponseEntity.status(HttpStatus.ACCEPTED).body(
                    new ChallengeResponse(required.challenge().challengeId(), "otp", required.challenge().validFor().toSeconds()));
        };
    }

    @PostMapping("/login/verify")
    public TokenResponse verify(@Valid @RequestBody VerifyRequest body, HttpServletRequest request) {
        return tokenResponse(auth.verify(body.challengeId(), body.code(), context(request)));
    }

    private LoginContext context(HttpServletRequest request) {
        String device = request.getHeader(DEVICE_HEADER);
        return new LoginContext(device != null && DEVICE_ID.matcher(device).matches() ? device : null,
                ClientInfo.country(request), clock.instant());
    }

    private static TokenResponse tokenResponse(TokenService.Token token) {
        return new TokenResponse(token.value(), "Bearer", token.lifetime().toSeconds());
    }
}
