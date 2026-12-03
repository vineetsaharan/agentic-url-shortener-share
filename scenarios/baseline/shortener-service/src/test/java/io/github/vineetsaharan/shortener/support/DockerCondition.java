package io.github.vineetsaharan.shortener.support;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionConfigurationException;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.testcontainers.DockerClientFactory;

/**
 * Runs the PostgreSQL tests where Docker is available, skips them on a machine without it, and fails them when the CI variable is set:
 * a pipeline that cannot reach Docker must not pass by quietly not running the tests it was set up for.
 */
public final class DockerCondition implements ExecutionCondition {

    @Override
    public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
        if (DockerClientFactory.instance().isDockerAvailable()) {
            return ConditionEvaluationResult.enabled("Docker is available");
        }
        if (System.getenv("CI") != null) {
            throw new ExtensionConfigurationException("Docker is not available, but the CI variable is set: the PostgreSQL tests must "
                    + "run in CI and are not skipped there.");
        }
        return ConditionEvaluationResult.disabled("Docker is not available; the PostgreSQL tests are skipped on this machine");
    }
}
