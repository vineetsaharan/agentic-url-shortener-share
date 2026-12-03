package io.github.vineetsaharan.orchestrator.policy.rules;

import io.github.vineetsaharan.orchestrator.engine.GateContext;
import io.github.vineetsaharan.orchestrator.engine.ProducedArtifact;
import io.github.vineetsaharan.orchestrator.policy.Category;
import io.github.vineetsaharan.orchestrator.policy.PolicyRule;
import io.github.vineetsaharan.orchestrator.policy.Severity;
import io.github.vineetsaharan.orchestrator.policy.Violation;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * CMP-001: no personal or payment data in generated artifacts such as sample data, fixtures and docs. Flags
 * US social security number formats and card numbers that pass the Luhn check. Published test card numbers
 * are Luhn-valid too, so they are flagged as well; use obviously fake values in fixtures.
 */
public final class SensitiveDataRule implements PolicyRule {

    private static final Pattern SSN = Pattern.compile("\\b\\d{3}-\\d{2}-\\d{4}\\b");
    private static final Pattern CARD_CANDIDATE = Pattern.compile("\\b(?:\\d[ -]?){13,19}\\b");
    /** UUIDs are everywhere in code and tests and can be all digits; they are identifiers, not card numbers. */
    private static final Pattern UUID = Pattern.compile(
            "\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");
    /**
     * A number made of one repeated digit passes the checksum trivially (0000000000000000) but is not a card. The bar is
     * deliberately low: published test cards such as 4111 1111 1111 1111 use only two digits and must still be flagged.
     */
    private static final int MIN_DISTINCT_DIGITS = 2;

    @Override
    public String id() {
        return "CMP-001";
    }

    @Override
    public Category category() {
        return Category.COMPLIANCE;
    }

    @Override
    public List<Violation> evaluate(GateContext context) {
        List<Violation> violations = new ArrayList<>();
        for (ProducedArtifact artifact : context.outputs()) {
            if (SSN.matcher(artifact.content()).find()) {
                violations.add(violation(artifact, "social security number"));
            }
            Matcher card = CARD_CANDIDATE.matcher(UUID.matcher(artifact.content()).replaceAll(" "));
            while (card.find()) {
                String digits = card.group().replaceAll("[ -]", "");
                if (luhnValid(digits) && digits.chars().distinct().count() >= MIN_DISTINCT_DIGITS) {
                    violations.add(violation(artifact, "payment card number"));
                    break;
                }
            }
        }
        return violations;
    }

    private Violation violation(ProducedArtifact artifact, String kind) {
        return new Violation(id(), category(), Severity.BLOCK, artifact.name(),
                "possible " + kind + " in artifact '" + artifact.name() + "' (value withheld)");
    }

    static boolean luhnValid(String digits) {
        if (digits.length() < 13 || digits.length() > 19) {
            return false;
        }
        int sum = 0;
        boolean doubleIt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int digit = digits.charAt(i) - '0';
            if (doubleIt) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
            doubleIt = !doubleIt;
        }
        return sum % 10 == 0;
    }
}
