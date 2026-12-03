package io.github.vineetsaharan.api.run;

import io.github.vineetsaharan.api.support.PostgresDatabase;
import io.github.vineetsaharan.api.support.RequiresDocker;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * {@link RunApiTest}, unchanged, with the run journal in a real PostgreSQL instead of H2.
 *
 * <p>The fake build the base class declares as a nested configuration is not inherited by a subclass, so it is imported by name; without
 * it every run executes a real Maven build and the tests pass, but each takes half a minute.
 */
@RequiresDocker
@Import(RunApiTest.FakeBuild.class)
class RunApiPostgresTest extends RunApiTest {

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        PostgresDatabase.Access database = PostgresDatabase.fresh();
        registry.add("spring.datasource.url", database::url);
        registry.add("spring.datasource.username", database::user);
        registry.add("spring.datasource.password", database::password);
    }
}
