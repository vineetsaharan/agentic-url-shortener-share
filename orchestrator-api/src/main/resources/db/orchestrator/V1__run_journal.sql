-- Working state of runs, so a restarted service can pick an interrupted run up again.
-- The hash-chained audit log in each run's folder stays the authoritative history; nothing here is evidence.
-- Plain SQL that runs unchanged on PostgreSQL and on H2 in PostgreSQL mode.

CREATE TABLE runs (
    run_id        VARCHAR(100)             NOT NULL PRIMARY KEY,
    scenario      VARCHAR(20)              NOT NULL,
    request       VARCHAR(500)             NOT NULL,
    started_by    VARCHAR(100)             NOT NULL,
    started_at    TIMESTAMP WITH TIME ZONE NOT NULL,
    run_directory VARCHAR(1000)            NOT NULL,
    status        VARCHAR(20)              NOT NULL,
    reason        VARCHAR(2000)            NOT NULL,
    finished_at   TIMESTAMP WITH TIME ZONE,
    resume_count  INTEGER                  NOT NULL,
    CONSTRAINT runs_status_known CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED', 'STOPPED', 'INTERRUPTED', 'ERROR')),
    CONSTRAINT runs_scenario_known CHECK (scenario IN ('greenfield', 'brownfield', 'ambiguous'))
);

CREATE INDEX runs_by_start ON runs (started_at);
CREATE INDEX runs_by_status ON runs (status);

-- Last known state of every node that ever left PENDING; absence means PENDING.
CREATE TABLE run_nodes (
    run_id      VARCHAR(100)             NOT NULL,
    node_id     VARCHAR(100)             NOT NULL,
    description VARCHAR(500)             NOT NULL,
    depends_on  VARCHAR(2000)            NOT NULL,
    high_impact BOOLEAN                  NOT NULL,
    state       VARCHAR(20)              NOT NULL,
    reason      VARCHAR(2000)            NOT NULL,
    updated_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (run_id, node_id),
    CONSTRAINT run_nodes_run FOREIGN KEY (run_id) REFERENCES runs (run_id) ON DELETE CASCADE,
    CONSTRAINT run_nodes_state_known CHECK (state IN ('PENDING', 'READY', 'RUNNING', 'AWAITING_APPROVAL', 'SUCCEEDED',
        'FAILED', 'RETRYING', 'ROLLED_BACK', 'STALE', 'SKIPPED', 'CANCELLED'))
);

-- Every artifact version, immutable once written. content_hash lets a restore refuse content that was edited.
CREATE TABLE run_artifacts (
    run_id        VARCHAR(100)             NOT NULL,
    name          VARCHAR(500)             NOT NULL,
    version       INTEGER                  NOT NULL,
    content       TEXT                     NOT NULL,
    content_hash  CHAR(64)                 NOT NULL,
    produced_by   VARCHAR(100)             NOT NULL,
    producer_node VARCHAR(100),
    inputs        TEXT                     NOT NULL, -- an assembly cites every file it wrote
    rationale     VARCHAR(2000)            NOT NULL,
    created_at    TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (run_id, name, version),
    CONSTRAINT run_artifacts_run FOREIGN KEY (run_id) REFERENCES runs (run_id) ON DELETE CASCADE
);
