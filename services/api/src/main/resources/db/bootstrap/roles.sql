-- FleetOps database roles and schema (ADR-004, CR-13, FND-07).
--
-- Run once per database by an administrator (a superuser, or a role with CREATEROLE that owns the
-- database), BEFORE the first migration. Safe to run again: it only creates what is missing and
-- re-applies the same settings. Passwords are NOT set here; scripts/db-roles.sh sets them from
-- environment variables, and in the cloud they come from the secret store.
--
--   fleetops_owner     owns the schema and every table; used only by migrations (Flyway)
--   fleetops_app       the running API: reads and writes rows, owns nothing, can't bypass RLS
--   fleetops_web       the website's own login (ID-2, ADR-0018): ONLY its session table in schema
--                      web_session; no access to any business, tenant or membership table
--   fleetops_operator  NOLOGIN group for people who provision carriers (provision_organization);
--                      grant it to a named operator login. Has no table privileges of its own.
--   fleetops_readonly  reports: read only, also subject to RLS. NOLOGIN until reporting is designed:
--                      like any role it could set app.org_id to any tenant itself, so it must not be
--                      usable by anything that isn't trusted to choose the tenant (follow-up issue).
--
-- No role here is a superuser, can create roles or databases, or has BYPASSRLS. Table privileges
-- for fleetops_app and fleetops_readonly are granted by the first migration (default privileges),
-- so every table the owner creates later gets them automatically.

DO $$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'fleetops_owner') THEN
        CREATE ROLE fleetops_owner LOGIN;
    END IF;
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'fleetops_app') THEN
        CREATE ROLE fleetops_app LOGIN;
    END IF;
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'fleetops_web') THEN
        CREATE ROLE fleetops_web LOGIN;
    END IF;
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'fleetops_operator') THEN
        CREATE ROLE fleetops_operator NOLOGIN;
    END IF;
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'fleetops_readonly') THEN
        CREATE ROLE fleetops_readonly NOLOGIN;
    END IF;
END
$$;

ALTER ROLE fleetops_owner    NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS LOGIN;
ALTER ROLE fleetops_app      NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS LOGIN NOINHERIT;
ALTER ROLE fleetops_web      NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS LOGIN NOINHERIT;
ALTER ROLE fleetops_operator NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOLOGIN NOINHERIT;
ALTER ROLE fleetops_readonly NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOLOGIN NOINHERIT;

-- One schema for all FleetOps tables, owned by the owner role.
CREATE SCHEMA IF NOT EXISTS fleetops AUTHORIZATION fleetops_owner;
ALTER SCHEMA fleetops OWNER TO fleetops_owner;
REVOKE ALL ON SCHEMA fleetops FROM PUBLIC;
GRANT USAGE ON SCHEMA fleetops TO fleetops_app, fleetops_readonly, fleetops_operator;

-- The website's session store lives in its own schema (ID-2, ADR-0018). Owned by the owner role so
-- migrations create its table; only fleetops_web may use it, and fleetops_web may use nothing else.
CREATE SCHEMA IF NOT EXISTS web_session AUTHORIZATION fleetops_owner;
ALTER SCHEMA web_session OWNER TO fleetops_owner;
REVOKE ALL ON SCHEMA web_session FROM PUBLIC;
GRANT USAGE ON SCHEMA web_session TO fleetops_web;
REVOKE ALL ON SCHEMA fleetops FROM fleetops_web;

-- WF-02 (#87, DSP-04, K-08): the exclusion constraint that refuses overlapping bookings compares uuid and
-- text columns with "=" inside a GiST index, which needs btree_gist. Extensions are the administrator's job;
-- the migration role can't create them (it has no CREATE right on the database), so it is created here.
CREATE EXTENSION IF NOT EXISTS btree_gist WITH SCHEMA public;

-- Nobody but the administrator creates objects in the public schema (already the default since
-- PostgreSQL 15; repeated so older or hand-made databases end up the same).
REVOKE CREATE ON SCHEMA public FROM PUBLIC;

ALTER ROLE fleetops_owner    SET search_path = fleetops;
ALTER ROLE fleetops_app      SET search_path = fleetops;
ALTER ROLE fleetops_readonly SET search_path = fleetops;
ALTER ROLE fleetops_web      SET search_path = web_session;

-- Only these roles may connect; none of them may create temporary tables or schemas.
DO $$
BEGIN
    EXECUTE format('REVOKE ALL ON DATABASE %I FROM PUBLIC', current_database());
    EXECUTE format('GRANT CONNECT ON DATABASE %I TO fleetops_owner, fleetops_app, fleetops_readonly, fleetops_web',
                   current_database());
END
$$;
