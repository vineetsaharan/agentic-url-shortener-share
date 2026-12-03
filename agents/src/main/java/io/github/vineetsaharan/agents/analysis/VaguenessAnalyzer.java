package io.github.vineetsaharan.agents.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides, with plain rules a reviewer can read, whether a request is specific enough to plan or needs a person to
 * answer questions first. A request is vague when it asks for a quality ("more secure") without naming how or how
 * much. The score is explained finding by finding, so the decision to interrupt a human is never a black box.
 */
public final class VaguenessAnalyzer {

    /** At or above this score a person is asked before any planning. */
    public static final int CLARIFY_THRESHOLD = 50;

    private static final Pattern SCORE = Pattern.compile("(?m)^score: (\\d+)\\s*$");
    private static final List<String> VAGUE_WORDS = List.of(
            "more secure", "secure", "safer", "safe", "better", "improve", "enhance", "stronger", "harder", "faster", "easier",
            "robust", "modern", "user-friendly", "cleaner");
    private static final List<String> MECHANISMS = List.of(
            "mfa", "2fa", "otp", "one-time", "passkey", "webauthn", "fido", "totp", "captcha", "lockout", "rate limit", "rate-limit",
            "password policy", "step-up", "risk-based", "token", "session", "encryption", "hash", "oauth", "saml", "jwt", "sso");
    private static final Pattern MEASURABLE = Pattern.compile("\\d|%|\\b(seconds?|minutes?|hours?|within|at least|at most|no more than)\\b");

    public record Finding(String code, int points, String message) { }

    public record Report(String request, int score, List<Finding> findings) {

        public Report {
            findings = List.copyOf(findings);
        }

        public boolean needsClarification() {
            return score >= CLARIFY_THRESHOLD;
        }

        public String toMarkdown() {
            StringBuilder md = new StringBuilder("# Ambiguity report\n\n**Request:** ").append(request).append("\n\n");
            md.append("score: ").append(score).append("\n\n");
            md.append("A person is asked before planning when the score is ").append(CLARIFY_THRESHOLD).append(" or more. ")
                    .append(needsClarification() ? "It is, so the request will be clarified.\n\n" : "It is not, so planning can start from the request as written.\n\n");
            md.append("## Findings\n\n");
            if (findings.isEmpty()) {
                md.append("- (none)\n");
            }
            findings.forEach(f -> md.append("- [").append(f.code()).append("] +").append(f.points()).append(": ").append(f.message()).append('\n'));
            return md.toString();
        }
    }

    private VaguenessAnalyzer() {
    }

    public static Report analyze(String request) {
        String text = request.toLowerCase(Locale.ROOT);
        List<Finding> findings = new ArrayList<>();

        for (String word : VAGUE_WORDS) {
            if (Pattern.compile("\\b" + Pattern.quote(word) + "\\b").matcher(text).find()) {
                findings.add(new Finding("VAGUE-QUALITY", 25, "asks for a quality ('" + word + "') without a measurable target"));
                break;
            }
        }
        if (MECHANISMS.stream().noneMatch(text::contains)) {
            findings.add(new Finding("NO-MECHANISM", 30, "names no mechanism (such as a second factor, lockout or a token policy)"));
        }
        if (!MEASURABLE.matcher(text).find()) {
            findings.add(new Finding("NO-CRITERION", 15, "states no measurable way to tell the change worked"));
        }
        if (text.split("\\s+").length < 6) {
            findings.add(new Finding("TOO-SHORT", 10, "is very short, so there is little context to plan from"));
        }
        int score = Math.min(100, findings.stream().mapToInt(Finding::points).sum());
        return new Report(request, score, findings);
    }

    /** Reads the score back out of a rendered report; -1 if there is none. */
    public static int parseScore(String markdown) {
        Matcher matcher = SCORE.matcher(markdown);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : -1;
    }
}
