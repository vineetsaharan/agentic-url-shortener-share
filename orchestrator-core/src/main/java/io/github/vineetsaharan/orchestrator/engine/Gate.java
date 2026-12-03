package io.github.vineetsaharan.orchestrator.engine;

/**
 * A named check that must pass before a node starts (entry gate) or before its output is accepted
 * (exit gate). Policy guardrails plug in as gates.
 */
public interface Gate {

    String name();

    GateResult check(GateContext context);

    @FunctionalInterface
    interface Check {
        GateResult check(GateContext context);
    }

    static Gate of(String name, Check check) {
        return new Gate() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public GateResult check(GateContext context) {
                return check.check(context);
            }
        };
    }
}
