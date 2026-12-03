package io.github.vineetsaharan.orchestrator.run;

@FunctionalInterface
public interface TransitionListener {

    /** Called after every successful transition, in the order transitions happened. */
    void onTransition(TransitionEvent event);
}
