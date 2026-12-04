# Flyway migrations

Naming: `V<yyyyMMddHHmm>__<what>.sql` (UTC timestamp), for example `V202612150900__create_organizations.sql`.

- Never edit a migration after it is merged; add a new one.
- Destructive changes happen in two steps: expand in one release, contract in a later one.
- Migrations run as `fleetops_owner` in the `fleetops` schema; the application runs as `fleetops_app`
  (ADR-0004). New tables get row privileges for `fleetops_app` and `SELECT` for `fleetops_readonly`
  automatically (default privileges, `V202612040600`). Don't add `GRANT`s unless a table needs less.
- Roles and the schema themselves are created outside Flyway by `../bootstrap/roles.sql`.
