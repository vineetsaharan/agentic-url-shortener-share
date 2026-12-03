package io.github.vineetsaharan.shortener.url;

import io.github.vineetsaharan.shortener.support.PostgresDatabase;
import io.github.vineetsaharan.shortener.support.RequiresDocker;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@link UrlApiTest}, unchanged, on a real PostgreSQL: creating, redirecting, expiring and deleting links through the HTTP layer. */
@RequiresDocker
class UrlApiPostgresTest extends UrlApiTest {

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        PostgresDatabase.useFreshDatabase(registry);
    }
}
