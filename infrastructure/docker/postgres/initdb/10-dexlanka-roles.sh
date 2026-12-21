#!/usr/bin/env bash
# MB-1b: the ERP database roles and database of a Docker deployment (compose.yaml, compose.hosted.yaml).
#
# The postgres image runs this once, as its superuser, when it creates a new data volume
# (/docker-entrypoint-initdb.d). Run it again to adopt a volume created before MB-1b, or to set new role passwords:
#   docker compose exec db bash /docker-entrypoint-initdb.d/10-dexlanka-roles.sh
# It is idempotent: roles and the database are created when missing; attributes, passwords, ownership and the
# database/schema access rules are (re)applied. Data privileges inside the database are the migrate step's job (the
# Flyway afterMigrate callback), so the superuser is needed only here.
#
#   migration role  owns the database, the public schema and every object; used only by the one-shot `migrate` service
#   runtime role    the API: CONNECT only here; its data privileges come from the migrate step (no DDL, no TRUNCATE)
#
# Environment (set on the database service; never hard-coded): POSTGRES_USER (the image's superuser),
# DEXLANKA_DATABASE, DEXLANKA_MIGRATION_ROLE, DEXLANKA_RUNTIME_ROLE, and the two passwords DEXLANKA_MIGRATION_PASSWORD
# and DEXLANKA_RUNTIME_PASSWORD, or *_FILE variants naming Docker secret files. Passwords reach psql through its
# environment (\getenv), never its command line, and the role statements run with statement logging off.
# The image runs a non-executable script with `source`, so this file avoids `exit` and keeps the image's shell options.
set -Eeo pipefail

dexlanka_secret() { # NAME: the value of NAME, or of the file named by NAME_FILE (exactly one of them)
	local name="$1" file_name="${1}_FILE"
	local value="${!name:-}" file="${!file_name:-}"
	if [ -n "$value" ] && [ -n "$file" ]; then
		echo "10-dexlanka-roles: set either $name or $file_name, not both" >&2
		return 1
	fi
	if [ -n "$file" ]; then
		value="$(< "$file")"
	fi
	if [ -z "$value" ]; then
		echo "10-dexlanka-roles: $name (or $file_name) is required" >&2
		return 1
	fi
	printf '%s' "$value"
}

dexlanka_roles() {
	local database="${DEXLANKA_DATABASE:-dexlanka}"
	local migration_role="${DEXLANKA_MIGRATION_ROLE:-dexlanka_owner}"
	local runtime_role="${DEXLANKA_RUNTIME_ROLE:-dexlanka_app}"
	local name
	for name in "$database" "$migration_role" "$runtime_role"; do
		if ! [[ "$name" =~ ^[a-z][a-z0-9_]{0,62}$ ]]; then
			echo "10-dexlanka-roles: invalid database or role name: $name" >&2
			return 1
		fi
	done
	if [ "$migration_role" = "$runtime_role" ] || [ "$migration_role" = "$POSTGRES_USER" ] \
		|| [ "$runtime_role" = "$POSTGRES_USER" ]; then
		echo "10-dexlanka-roles: the superuser, migration role and runtime role must be three different roles" >&2
		return 1
	fi
	local migration_password runtime_password
	migration_password="$(dexlanka_secret DEXLANKA_MIGRATION_PASSWORD)"
	runtime_password="$(dexlanka_secret DEXLANKA_RUNTIME_PASSWORD)"
	if [ "$migration_password" = "$runtime_password" ]; then
		echo "10-dexlanka-roles: the migration and runtime passwords must differ" >&2
		return 1
	fi

	DEXLANKA_PSQL_MIGRATION_PASSWORD="$migration_password" DEXLANKA_PSQL_RUNTIME_PASSWORD="$runtime_password" \
		psql -v ON_ERROR_STOP=1 --no-psqlrc --username "$POSTGRES_USER" --dbname postgres \
		--set db="$database" --set owner="$migration_role" --set app="$runtime_role" <<-'SQL'
		-- Keep the role statements (they carry passwords) out of the server log, also when one fails.
		SET log_statement = 'none';
		SET log_min_duration_statement = -1;
		SET log_min_error_statement = panic;
		\getenv migration_password DEXLANKA_PSQL_MIGRATION_PASSWORD
		\getenv runtime_password DEXLANKA_PSQL_RUNTIME_PASSWORD

		SELECT format('CREATE ROLE %I', :'owner') WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'owner') \gexec
		SELECT format('CREATE ROLE %I', :'app') WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'app') \gexec
		ALTER ROLE :"owner" WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS INHERIT
			CONNECTION LIMIT 10 PASSWORD :'migration_password';
		ALTER ROLE :"app" WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS INHERIT
			CONNECTION LIMIT 60 PASSWORD :'runtime_password';
		-- The runtime role is a member of no role (SET ROLE would lend it that role's rights).
		SELECT format('REVOKE %I FROM %I', g.rolname, :'app')
		FROM pg_auth_members m JOIN pg_roles g ON g.oid = m.roleid JOIN pg_roles r ON r.oid = m.member
		WHERE r.rolname = :'app' \gexec

		SELECT format('CREATE DATABASE %I OWNER %I ENCODING ''UTF8'' TEMPLATE template0', :'db', :'owner')
		WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = :'db') \gexec
		ALTER DATABASE :"db" OWNER TO :"owner";
		REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
		GRANT CONNECT ON DATABASE :"db" TO :"app";
		-- The cluster's own databases are not for the ERP roles either (the superuser keeps its access).
		REVOKE CONNECT, TEMPORARY ON DATABASE postgres FROM PUBLIC;
		REVOKE CONNECT, TEMPORARY ON DATABASE template1 FROM PUBLIC;

		\connect :"db"
		ALTER SCHEMA public OWNER TO :"owner";
		REVOKE ALL ON SCHEMA public FROM PUBLIC;
		GRANT USAGE ON SCHEMA public TO :"app";
		-- A database created before MB-1b belongs to the old superuser: hand every object in public to the migration
		-- role (identity sequences and indexes follow their table). The next migrate step re-grants the runtime role.
		SELECT format('ALTER TABLE public.%I OWNER TO %I', c.relname, :'owner')
		FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
		WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'v', 'm', 'f')
		  AND c.relowner <> (SELECT oid FROM pg_roles WHERE rolname = :'owner') \gexec
		SELECT format('ALTER SEQUENCE public.%I OWNER TO %I', c.relname, :'owner')
		FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
		WHERE n.nspname = 'public' AND c.relkind = 'S'
		  AND NOT EXISTS (SELECT FROM pg_depend d WHERE d.objid = c.oid AND d.deptype IN ('a', 'i'))
		  AND c.relowner <> (SELECT oid FROM pg_roles WHERE rolname = :'owner') \gexec
		SELECT format('ALTER %s %s OWNER TO %I', CASE p.prokind WHEN 'p' THEN 'PROCEDURE' WHEN 'a' THEN 'AGGREGATE'
		              ELSE 'FUNCTION' END, p.oid::regprocedure, :'owner')
		FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
		WHERE n.nspname = 'public' AND p.proowner <> (SELECT oid FROM pg_roles WHERE rolname = :'owner') \gexec
		SELECT format('ALTER TYPE public.%I OWNER TO %I', t.typname, :'owner')
		FROM pg_type t JOIN pg_namespace n ON n.oid = t.typnamespace
		WHERE n.nspname = 'public' AND t.typtype IN ('e', 'd', 'r', 'm')
		  AND t.typowner <> (SELECT oid FROM pg_roles WHERE rolname = :'owner') \gexec
		SQL
	echo "10-dexlanka-roles: database $database ready (migration role $migration_role, runtime role $runtime_role)"
}

dexlanka_roles
