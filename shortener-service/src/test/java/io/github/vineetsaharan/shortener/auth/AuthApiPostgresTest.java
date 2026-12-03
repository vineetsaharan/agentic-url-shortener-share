package io.github.vineetsaharan.shortener.auth;

import io.github.vineetsaharan.shortener.support.PostgresDatabase;
import io.github.vineetsaharan.shortener.support.RequiresDocker;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@link AuthApiTest}, unchanged, on a real PostgreSQL: registration, login, lockout and token handling. */
@RequiresDocker
class AuthApiPostgresTest extends AuthApiTest {

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        PostgresDatabase.useFreshDatabase(registry);
    }
}
