package io.github.vineetsaharan.api.run;

import io.github.vineetsaharan.agents.tools.BuildResult;
import io.github.vineetsaharan.agents.tools.CommandBuildRunner;
import io.github.vineetsaharan.api.config.ApiProperties;
import io.github.vineetsaharan.orchestrator.engine.Sleeper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Duration;

@Configuration
class RunConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    Sleeper sleeper() {
        return Sleeper.system();
    }

    @Bean
    BuildRunners buildRunners(ApiProperties properties) {
        if (properties.skipBuild()) {
            return workspace -> path -> new BuildResult(true, 0, "BUILD SKIPPED (orchestrator.skip-build is set)", Duration.ZERO);
        }
        return workspace -> CommandBuildRunner.mavenWrapper(workspace.root(), Duration.ofMinutes(15));
    }
}
