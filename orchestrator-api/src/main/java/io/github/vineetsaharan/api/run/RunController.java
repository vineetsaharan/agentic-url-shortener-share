package io.github.vineetsaharan.api.run;

import io.github.vineetsaharan.api.run.RunDtos.Answers;
import io.github.vineetsaharan.api.run.RunDtos.AuditEntry;
import io.github.vineetsaharan.api.run.RunDtos.Decision;
import io.github.vineetsaharan.api.run.RunDtos.RunDetail;
import io.github.vineetsaharan.api.run.RunDtos.RunSummary;
import io.github.vineetsaharan.api.run.RunDtos.StartRun;
import io.github.vineetsaharan.api.run.RunDtos.StopRequest;
import io.github.vineetsaharan.api.security.ReviewerAuthFilter;
import io.github.vineetsaharan.orchestrator.metrics.ReliabilityMetrics;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api")
class RunController {

    private static final MediaType MARKDOWN = MediaType.parseMediaType("text/markdown;charset=UTF-8");

    private final RunService service;

    RunController(RunService service) {
        this.service = service;
    }

    @GetMapping("/runs")
    List<RunSummary> list() {
        return service.list();
    }

    @PostMapping("/runs")
    ResponseEntity<RunSummary> start(@RequestBody StartRun body,
                                     @RequestAttribute(ReviewerAuthFilter.REVIEWER_ATTRIBUTE) String reviewer) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(service.start(body.scenario(), body.request(), reviewer));
    }

    @GetMapping("/runs/{runId}")
    RunDetail detail(@PathVariable String runId) {
        return service.detail(runId);
    }

    @GetMapping("/runs/{runId}/events")
    List<AuditEntry> events(@PathVariable String runId, @RequestParam(defaultValue = "-1") long after) {
        return service.events(runId, after);
    }

    @PostMapping("/runs/{runId}/approvals/{nodeId}")
    ResponseEntity<Void> decide(@PathVariable String runId, @PathVariable String nodeId, @RequestBody Decision body,
                                @RequestAttribute(ReviewerAuthFilter.REVIEWER_ATTRIBUTE) String reviewer) {
        service.decide(runId, nodeId, body.decision(), body.comment(), reviewer);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/runs/{runId}/questions/{nodeId}")
    ResponseEntity<Void> answer(@PathVariable String runId, @PathVariable String nodeId, @RequestBody Answers body,
                                @RequestAttribute(ReviewerAuthFilter.REVIEWER_ATTRIBUTE) String reviewer) {
        service.answer(runId, nodeId, body.answers(), reviewer);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/runs/{runId}/stop")
    ResponseEntity<Void> stop(@PathVariable String runId, @RequestBody(required = false) StopRequest body,
                              @RequestAttribute(ReviewerAuthFilter.REVIEWER_ATTRIBUTE) String reviewer) {
        service.stop(runId, body == null ? null : body.reason(), reviewer);
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/runs/{runId}/resume")
    ResponseEntity<RunSummary> resume(@PathVariable String runId,
                                      @RequestAttribute(ReviewerAuthFilter.REVIEWER_ATTRIBUTE) String reviewer) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(service.resume(runId, reviewer));
    }

    @GetMapping("/runs/{runId}/report")
    ResponseEntity<String> report(@PathVariable String runId) {
        return ResponseEntity.ok().contentType(MARKDOWN).body(service.report(runId));
    }

    @GetMapping("/metrics")
    ReliabilityMetrics metrics() {
        return service.metrics();
    }
}
