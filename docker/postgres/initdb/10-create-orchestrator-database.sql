-- Runs once, on the first start of an empty data volume. The image creates the shortener's database (POSTGRES_DB); the orchestrator keeps
-- its run journal in a database of its own, so that the two services never share a schema or a Flyway history.
CREATE DATABASE orchestrator;
