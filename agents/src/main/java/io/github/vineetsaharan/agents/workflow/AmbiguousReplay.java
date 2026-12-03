package io.github.vineetsaharan.agents.workflow;

import io.github.vineetsaharan.agents.model.ScriptedModelProvider;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/** Replay for the ambiguous scenario: the clarifier's questions, then the brownfield change that a clear decision leads to. */
public final class AmbiguousReplay {

    /** The vague request used by the scenario. */
    public static final String VAGUE_REQUEST = "Make login more secure";

    /**
     * The answers a reviewer would give to reach the supported change. Used only by unattended demonstration runs, where
     * they are labelled as automatic and not as a person's decision.
     */
    public static final java.util.Map<String, String> DEMO_ANSWERS = java.util.Map.of(
            "threat", "account takeover from an unfamiliar device",
            "friction", AmbiguousWorkflows.RISKY_ONLY,
            "delivery", "email",
            "passwordless", "not now");

    private AmbiguousReplay() {
    }

    public static ScriptedModelProvider provider(Path baselineRoot, Path changedRoot) {
        return BrownfieldReplay.provider(baselineRoot, changedRoot).onText("clarifier", resource("clarifier.md"));
    }

    private static String resource(String name) {
        try (InputStream in = AmbiguousReplay.class.getResourceAsStream("/recordings/ambiguous/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Missing recording /recordings/ambiguous/" + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read recording " + name, e);
        }
    }
}
