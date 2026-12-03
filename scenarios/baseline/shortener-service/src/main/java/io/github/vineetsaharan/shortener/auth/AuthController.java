package io.github.vineetsaharan.shortener.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/auth")
public class AuthController {

    /** Passwords are write-only: they are accepted here and never serialised or logged. */
    public record Credentials(@NotBlank @Size(max = 64) String username, @NotBlank @Size(max = 128) String password) {
        @Override
        public String toString() {
            return "Credentials[username=" + username + ", password=***]";
        }
    }

    public record TokenResponse(String accessToken, String tokenType, long expiresIn) { }

    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping("/register")
    public ResponseEntity<Void> register(@Valid @RequestBody Credentials credentials) {
        auth.register(credentials.username(), credentials.password());
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody Credentials credentials) {
        TokenService.Token token = auth.login(credentials.username(), credentials.password());
        return new TokenResponse(token.value(), "Bearer", token.lifetime().toSeconds());
    }
}
