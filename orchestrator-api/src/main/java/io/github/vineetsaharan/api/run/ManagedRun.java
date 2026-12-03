package io.github.vineetsaharan.api.run;

import io.github.vineetsaharan.cli.DemoRunner;
import io.github.vineetsaharan.cli.Reviewer;

import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;

/** A run this process is executing: what was asked for, who asked, and the live handles used to show and steer it. */
final class ManagedRun {

    final String id;
    final String scenario;
    final String startedBy;
    final Instant startedAt;
    final Path directory;
    /** The reviewer who resumed this run, or null when it is the original execution. */
    final String resumedBy;

    /** Set once the engine is up; null while the workspace is still being prepared. */
    volatile Reviewer.Session session;
    volatile DemoRunner.Result result;
    volatile String error;
    volatile Instant finishedAt;
    /** Completes when the engine is up, or exceptionally when a resume was refused before the run could continue. */
    final CompletableFuture<Void> ready = new CompletableFuture<>();

    ManagedRun(String id, String scenario, String startedBy, Instant startedAt, Path directory) {
        this(id, scenario, startedBy, startedAt, directory, null);
    }

    ManagedRun(String id, String scenario, String startedBy, Instant startedAt, Path directory, String resumedBy) {
        this.id = id;
        this.scenario = scenario;
        this.startedBy = startedBy;
        this.startedAt = startedAt;
        this.directory = directory;
        this.resumedBy = resumedBy;
    }

    boolean finished() {
        return result != null || error != null;
    }

    String state() {
        if (error != null) {
            return "ERROR";
        }
        return result != null ? result.report().status().name() : "RUNNING";
    }
}
