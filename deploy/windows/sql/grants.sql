-- DexLanka ERP (V35): privileges inside one ERP database. Run as the cluster superuser, connected to that database
-- (the live one, or a restored copy), with psql variables db, owner, app, backup. Idempotent; re-run after every
-- migration, restore and upgrade (Set-ErpDatabaseRoles.ps1 does that).
\set ON_ERROR_STOP on

-- Only the three ERP roles may connect; nobody else may create objects.
REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
GRANT ALL ON DATABASE :"db" TO :"owner";
GRANT CONNECT, TEMPORARY ON DATABASE :"db" TO :"app";
GRANT CONNECT ON DATABASE :"db" TO :"backup";
ALTER SCHEMA public OWNER TO :"owner";
REVOKE ALL ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO :"app", :"backup";

-- Objects created by migrations belong to the owner (restores use pg_restore --no-owner as the owner).
SELECT format('ALTER TABLE public.%I OWNER TO %I', c.relname, :'owner')
FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p') AND pg_get_userbyid(c.relowner) <> :'owner' \gexec

-- The API: read and write data, nothing else (no TRUNCATE, REFERENCES or TRIGGER; no DDL).
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO :"app";
GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA public TO :"app";
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO :"app";
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner" IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO :"app";
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner" IN SCHEMA public GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO :"app";
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner" IN SCHEMA public GRANT EXECUTE ON FUNCTIONS TO :"app";

-- The migration history is read-only for the API (Flyway validates it at startup; only the owner migrates).
SELECT format('REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON TABLE public.flyway_schema_history FROM %I', :'app')
WHERE to_regclass('public.flyway_schema_history') IS NOT NULL \gexec
