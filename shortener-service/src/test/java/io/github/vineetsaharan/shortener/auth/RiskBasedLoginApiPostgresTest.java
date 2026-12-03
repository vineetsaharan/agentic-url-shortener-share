package io.github.vineetsaharan.shortener.auth;

import io.github.vineetsaharan.shortener.support.PostgresDatabase;
import io.github.vineetsaharan.shortener.support.RequiresDocker;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@link RiskBasedLoginApiTest}, unchanged, on a real PostgreSQL: trusted devices and one-time challenges live in the new tables. */
@RequiresDocker
class RiskBasedLoginApiPostgresTest extends RiskBasedLoginApiTest {

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        PostgresDatabase.useFreshDatabase(registry);
    }
}
