# Flyway migrations

Naming: `V<yyyyMMddHHmm>__<what>.sql` (UTC timestamp), for example `V202612150900__create_organizations.sql`.

- Never edit a migration after it is merged; add a new one.
- Destructive changes happen in two steps: expand in one release, contract in a later one.
- From FND-07, migrations run as the owner role; the application runs as `fleetops_app`.

The first real migration arrives with FND-07 / FND-08.
