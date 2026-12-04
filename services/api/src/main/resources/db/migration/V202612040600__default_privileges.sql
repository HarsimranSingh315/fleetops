-- FND-07 (CR-13, ADR-004): privileges for every table and sequence the owner creates from now on.
-- Runs as fleetops_owner. The runtime role gets row access only (no ALTER, DROP, TRUNCATE,
-- REFERENCES or TRIGGER); the read-only role gets SELECT. Tables that must be insert-only (audit,
-- SEC-08) revoke UPDATE and DELETE in their own migration.

ALTER DEFAULT PRIVILEGES FOR ROLE fleetops_owner IN SCHEMA fleetops
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO fleetops_app;

ALTER DEFAULT PRIVILEGES FOR ROLE fleetops_owner IN SCHEMA fleetops
    GRANT USAGE, SELECT ON SEQUENCES TO fleetops_app;

ALTER DEFAULT PRIVILEGES FOR ROLE fleetops_owner IN SCHEMA fleetops
    GRANT SELECT ON TABLES TO fleetops_readonly;

-- Functions are callable by PUBLIC by default in PostgreSQL; limit them to our roles.
ALTER DEFAULT PRIVILEGES FOR ROLE fleetops_owner IN SCHEMA fleetops
    REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;

ALTER DEFAULT PRIVILEGES FOR ROLE fleetops_owner IN SCHEMA fleetops
    GRANT EXECUTE ON FUNCTIONS TO fleetops_app, fleetops_readonly;
