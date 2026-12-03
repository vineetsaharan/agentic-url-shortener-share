-- Recreates the three CHECK constraints from V1 in an equivalent form that H2 2.4 can evaluate.
--
-- With H2 2.4.240 a CHECK of the form "col IN ('a', 'b', ...)" (two or more values, and also an OR chain, which H2 rewrites to the same
-- thing) fails every later insert from a different connection than the one that created it, with "Check constraint invalid" followed by
-- "The database has been closed". "col = ANY (ARRAY['a', 'b', ...])" means the same, is valid on PostgreSQL too, and does not trigger it.
-- V1 is left as it was: changing an applied migration changes its checksum and Flyway then refuses to start on existing databases.

ALTER TABLE runs DROP CONSTRAINT runs_status_known;
ALTER TABLE runs ADD CONSTRAINT runs_status_known
    CHECK (status = ANY (ARRAY['RUNNING', 'SUCCEEDED', 'FAILED', 'STOPPED', 'INTERRUPTED', 'ERROR']));

ALTER TABLE runs DROP CONSTRAINT runs_scenario_known;
ALTER TABLE runs ADD CONSTRAINT runs_scenario_known
    CHECK (scenario = ANY (ARRAY['greenfield', 'brownfield', 'ambiguous']));

ALTER TABLE run_nodes DROP CONSTRAINT run_nodes_state_known;
ALTER TABLE run_nodes ADD CONSTRAINT run_nodes_state_known
    CHECK (state = ANY (ARRAY['PENDING', 'READY', 'RUNNING', 'AWAITING_APPROVAL', 'SUCCEEDED',
        'FAILED', 'RETRYING', 'ROLLED_BACK', 'STALE', 'SKIPPED', 'CANCELLED']));
