package io.github.vineetsaharan.agents.agent;

import java.util.List;

/**
 * An agent's declared autonomy boundary: what it reads, what it may write, and what it is asked to do.
 *
 * @param role           identity used in the audit log and as the provider's script key
 * @param promptResource name of the prompt file under {@code /prompts}
 * @param task           the specific job, appended to the standing prompt
 * @param inputArtifacts artifacts the agent reads; all must exist
 * @param writes         where the agent may write: an entry ending in "/" is a path prefix, anything else an
 *                       exact artifact name. A proposed artifact outside these fails the attempt.
 */
public record AgentDefinition(String role, String promptResource, String task, List<String> inputArtifacts,
                              List<String> writes) {

    public AgentDefinition {
        inputArtifacts = List.copyOf(inputArtifacts);
        writes = List.copyOf(writes);
    }

    public boolean mayWrite(String artifactName) {
        return allows(writes, artifactName);
    }

    /** True if {@code artifactName} matches a grant: a prefix when the grant ends in "/", otherwise an exact name. */
    public static boolean allows(List<String> grants, String artifactName) {
        for (String grant : grants) {
            if (grant.endsWith("/") ? artifactName.startsWith(grant) : artifactName.equals(grant)) {
                return true;
            }
        }
        return false;
    }
}
