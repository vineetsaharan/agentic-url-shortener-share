package io.github.vineetsaharan.shortener.auth;

/** What a correct password leads to: a token now, or a second step first. */
public sealed interface LoginResult {

    record Authenticated(TokenService.Token token) implements LoginResult { }

    record ChallengeRequired(ChallengeService.Issued challenge) implements LoginResult { }
}
