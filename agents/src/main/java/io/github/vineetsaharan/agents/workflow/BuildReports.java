package io.github.vineetsaharan.agents.workflow;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads the facts out of a build report, in one place, so every consumer interprets Maven output the same way. */
public final class BuildReports {

    private static final Pattern TOTALS = Pattern.compile("Tests run: (\\d+), Failures: (\\d+), Errors: (\\d+), Skipped: (\\d+)\\s*$",
            Pattern.MULTILINE);

    /** The last test summary line of a report: run, failures, errors, skipped. */
    public record TestTotals(int run, int failures, int errors, int skipped, String line) {
        public boolean clean() {
            return run > 0 && failures == 0 && errors == 0;
        }
    }

    private BuildReports() {
    }

    /** True only if the report records a successful build; a skipped or missing build is not success. */
    public static boolean buildSucceeded(String report) {
        return report.contains("result: SUCCESS") && report.contains("BUILD SUCCESS");
    }

    public static Optional<TestTotals> testTotals(String report) {
        Matcher matcher = TOTALS.matcher(report);
        TestTotals last = null;
        while (matcher.find()) {
            last = new TestTotals(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
                    Integer.parseInt(matcher.group(3)), Integer.parseInt(matcher.group(4)), matcher.group().strip());
        }
        return Optional.ofNullable(last);
    }
}
