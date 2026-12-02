-- DexLanka ERP (V35): login roles and the ERP database. Run by Initialize-ErpPostgres.ps1 as the cluster superuser,
-- connected to the "postgres" database, with psql variables db, owner, app, backup (dexlanka, dexlanka_owner,
-- dexlanka_app, dexlanka_backup) and, in psql's environment (never on its command line), the SCRAM-SHA-256 verifiers
-- DEXLANKA_OWNER_VERIFIER, DEXLANKA_APP_VERIFIER and DEXLANKA_BACKUP_VERIFIER (never plain passwords).
-- Idempotent: roles and the database are created when missing; attributes and passwords are (re)applied.
--
--   owner  owns the schema and every object; used only for migrations, restores and upgrades
--   app    the API at runtime: data read/write only (no DDL, no TRUNCATE, no superuser, no CREATEDB/CREATEROLE)
--   backup pg_dump only: pg_read_all_data, no write access
\set ON_ERROR_STOP on
\getenv owner_verifier DEXLANKA_OWNER_VERIFIER
\getenv app_verifier DEXLANKA_APP_VERIFIER
\getenv backup_verifier DEXLANKA_BACKUP_VERIFIER
-- Keep role statements (they carry password verifiers) out of the server log.
SET log_statement = 'none';
SET log_min_duration_statement = -1;

SELECT format('CREATE ROLE %I', :'owner') WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'owner') \gexec
SELECT format('CREATE ROLE %I', :'app') WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'app') \gexec
SELECT format('CREATE ROLE %I', :'backup') WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'backup') \gexec

ALTER ROLE :"owner" WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS INHERIT CONNECTION LIMIT 10 PASSWORD :'owner_verifier';
ALTER ROLE :"app" WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS INHERIT CONNECTION LIMIT 60 PASSWORD :'app_verifier';
ALTER ROLE :"backup" WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS INHERIT CONNECTION LIMIT 4 PASSWORD :'backup_verifier';
GRANT pg_read_all_data TO :"backup";

SELECT format('CREATE DATABASE %I OWNER %I ENCODING ''UTF8'' TEMPLATE template0', :'db', :'owner')
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = :'db') \gexec
