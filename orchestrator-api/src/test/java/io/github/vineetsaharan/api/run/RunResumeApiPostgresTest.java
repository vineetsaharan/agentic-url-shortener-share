package io.github.vineetsaharan.api.run;

import io.github.vineetsaharan.api.support.PostgresDatabase;
import io.github.vineetsaharan.api.support.RequiresDocker;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * {@link RunResumeApiTest}, unchanged, with the run journal in a real PostgreSQL: what a restarted service still knows, and resuming.
 * The base class's fake build is imported by name because a nested configuration is not inherited (see {@link RunApiPostgresTest}).
 */
@RequiresDocker
@Import(RunResumeApiTest.FakeBuild.class)
class RunResumeApiPostgresTest extends RunResumeApiTest {

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        PostgresDatabase.Access database = PostgresDatabase.fresh();
        registry.add("spring.datasource.url", database::url);
        registry.add("spring.datasource.username", database::user);
        registry.add("spring.datasource.password", database::password);
    }
}
