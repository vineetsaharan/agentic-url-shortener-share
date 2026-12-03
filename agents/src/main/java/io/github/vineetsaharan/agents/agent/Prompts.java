package io.github.vineetsaharan.agents.agent;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Loads the standing instructions of each agent from {@code /prompts/<name>.md} on the classpath. */
public final class Prompts {

    private Prompts() {
    }

    public static String load(String name) {
        String path = "/prompts/" + name + ".md";
        try (InputStream in = Prompts.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalArgumentException("No prompt resource " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read prompt " + path, e);
        }
    }
}
