package io.github.vineetsaharan.agents.artifact;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The text format agents use to return files and documents:
 *
 * <pre>
 * ===ARTIFACT: path/or/name===
 * content
 * ===END===
 * </pre>
 *
 * Text outside blocks is treated as commentary and ignored, because models like to chat. Anything structurally
 * wrong (unterminated block, duplicate name, no blocks at all) is an error, so the attempt fails and the agent is
 * told why instead of a half-parsed answer slipping through.
 */
public final class ArtifactBlocks {

    public record Block(String name, String content) { }

    private static final Pattern START = Pattern.compile("^===ARTIFACT:\\s*(.+?)\\s*===\\s*$");
    private static final String END = "===END===";

    private ArtifactBlocks() {
    }

    public static List<Block> parse(String text) {
        List<Block> blocks = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String currentName = null;
        StringBuilder current = new StringBuilder();
        for (String line : text.split("\\R", -1)) {
            if (currentName == null) {
                Matcher start = START.matcher(line);
                if (start.matches()) {
                    currentName = start.group(1);
                    current.setLength(0);
                    if (!seen.add(currentName)) {
                        throw new IllegalArgumentException("Duplicate artifact block '" + currentName + "'");
                    }
                }
            } else if (line.strip().equals(END)) {
                blocks.add(new Block(currentName, current.toString()));
                currentName = null;
            } else {
                if (START.matcher(line).matches()) {
                    throw new IllegalArgumentException("Artifact block '" + currentName + "' was not closed with " + END);
                }
                if (!current.isEmpty()) {
                    current.append('\n');
                }
                current.append(line);
            }
        }
        if (currentName != null) {
            throw new IllegalArgumentException("Artifact block '" + currentName + "' was not closed with " + END);
        }
        if (blocks.isEmpty()) {
            throw new IllegalArgumentException("Response contains no ===ARTIFACT: name=== blocks");
        }
        return blocks;
    }

    public static String format(List<Block> blocks) {
        StringBuilder out = new StringBuilder();
        for (Block block : blocks) {
            out.append("===ARTIFACT: ").append(block.name()).append("===\n")
                    .append(block.content()).append('\n')
                    .append(END).append('\n');
        }
        return out.toString();
    }

    public static String format(Block... blocks) {
        return format(List.of(blocks));
    }
}
