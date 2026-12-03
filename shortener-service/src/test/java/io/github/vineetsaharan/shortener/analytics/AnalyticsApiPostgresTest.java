package io.github.vineetsaharan.shortener.analytics;

import io.github.vineetsaharan.shortener.support.PostgresDatabase;
import io.github.vineetsaharan.shortener.support.RequiresDocker;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** {@link AnalyticsApiTest}, unchanged, on a real PostgreSQL: click recording and the totals by country and by day. */
@RequiresDocker
class AnalyticsApiPostgresTest extends AnalyticsApiTest {

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        PostgresDatabase.useFreshDatabase(registry);
    }
}
