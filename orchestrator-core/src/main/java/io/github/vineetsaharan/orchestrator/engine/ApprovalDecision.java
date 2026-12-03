package io.github.vineetsaharan.orchestrator.engine;

import java.time.Instant;

public record ApprovalDecision(boolean approved, String approver, String comment, Instant decidedAt) {
}
