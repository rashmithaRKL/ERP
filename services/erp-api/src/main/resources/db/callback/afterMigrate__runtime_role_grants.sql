-- MB-1b: the runtime role's privileges, re-applied after every Flyway `migrate` (also when nothing was pending).
--
-- Runs as the migration role (the schema owner) through lk.dexlanka.erp.deploy.SchemaMigrate: the compose `migrate`
-- services and the integration tests. Flyway runs it after the versioned migrations have been applied and committed,
-- in a transaction of its own: if it fails, the new migrations stay applied, the migrate step exits with 1 (the API
-- does not start) and the next run re-applies these grants. Not a versioned migration, so it never enters
-- flyway_schema_history and can change without a new slot. The Windows server keeps its
-- own superuser grants step (deploy/windows/sql/grants.sql, V35) and does not load this location.
--
-- Placeholders: ${runtime_role} (checked against ^[a-z][a-z0-9_]{0,62}$ by SchemaMigrate before Flyway runs) and
-- Flyway's ${flyway:defaultSchema} (public). The result is authoritative: everything the runtime role holds in the
-- schema is revoked and granted again, in one transaction, so drift (a manual GRANT TRUNCATE, say) is removed.
--
-- The runtime role gets: CONNECT on the database; USAGE on the schema; SELECT, INSERT, UPDATE, DELETE on every table;
-- SELECT only on views (the API never writes through them); USAGE, SELECT on sequences (nextval/currval, no setval);
-- EXECUTE on functions. Nothing else: no CREATE or TEMPORARY, no TRUNCATE, REFERENCES or TRIGGER, no ownership, no
-- role membership, read-only migration history.

-- ------------------------------------------------------------------ preconditions (fail closed)
DO $$
DECLARE
    runtime CONSTANT name := '${runtime_role}';
    schema_name CONSTANT name := '${flyway:defaultSchema}';
    r record;
    bad text;
BEGIN
    IF runtime = current_user THEN
        RAISE EXCEPTION 'MB-1b: the runtime role must differ from the migration role %', current_user;
    END IF;
    SELECT * INTO r FROM pg_roles WHERE rolname = runtime;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'MB-1b: the runtime role % does not exist (create it before migrating)', runtime;
    END IF;
    IF r.rolsuper OR r.rolbypassrls OR r.rolcreatedb OR r.rolcreaterole OR r.rolreplication THEN
        RAISE EXCEPTION 'MB-1b: the runtime role % must be NOSUPERUSER NOBYPASSRLS NOCREATEDB NOCREATEROLE NOREPLICATION',
            runtime;
    END IF;
    IF pg_has_role(runtime, current_user, 'MEMBER') THEN
        RAISE EXCEPTION 'MB-1b: the runtime role % is a member of the migration role %', runtime, current_user;
    END IF;
    -- No membership at all: inherited or through SET ROLE, any role (pg_read_all_data, pg_monitor, pg_signal_backend
    -- and the like included) would lend it rights these grants do not control.
    SELECT string_agg(DISTINCT g.rolname, ', ') INTO bad
    FROM pg_auth_members m JOIN pg_roles g ON g.oid = m.roleid WHERE m.member = r.oid;
    IF bad IS NOT NULL THEN
        RAISE EXCEPTION 'MB-1b: the runtime role % is a member of role(s) %; revoke the membership', runtime, bad;
    END IF;
    IF EXISTS (SELECT FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
               WHERE n.nspname = schema_name AND c.relowner = r.oid)
       OR EXISTS (SELECT FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
                  WHERE n.nspname = schema_name AND p.proowner = r.oid)
       OR EXISTS (SELECT FROM pg_namespace WHERE nspowner = r.oid)
       OR EXISTS (SELECT FROM pg_database WHERE datname = current_database() AND datdba = r.oid) THEN
        RAISE EXCEPTION 'MB-1b: the runtime role % owns objects in database %; hand them to the migration role',
            runtime, current_database();
    END IF;
    IF NOT pg_has_role(current_user, (SELECT datdba FROM pg_database WHERE datname = current_database()), 'MEMBER') THEN
        RAISE EXCEPTION 'MB-1b: the migration role % must own database %', current_user, current_database();
    END IF;
    IF NOT pg_has_role(current_user, (SELECT nspowner FROM pg_namespace WHERE nspname = schema_name), 'MEMBER') THEN
        RAISE EXCEPTION 'MB-1b: the migration role % must own schema %', current_user, schema_name;
    END IF;
END $$;

-- ------------------------------------------------------------------ database and schema
DO $$
BEGIN
    EXECUTE format('REVOKE ALL ON DATABASE %I FROM PUBLIC', current_database());
    EXECUTE format('REVOKE ALL ON DATABASE %I FROM %I', current_database(), '${runtime_role}');
    EXECUTE format('GRANT CONNECT ON DATABASE %I TO %I', current_database(), '${runtime_role}');
END $$;

REVOKE ALL ON SCHEMA "${flyway:defaultSchema}" FROM PUBLIC;
REVOKE ALL ON SCHEMA "${flyway:defaultSchema}" FROM "${runtime_role}";
GRANT USAGE ON SCHEMA "${flyway:defaultSchema}" TO "${runtime_role}";

-- ------------------------------------------------------------------ existing objects
REVOKE ALL ON ALL TABLES IN SCHEMA "${flyway:defaultSchema}" FROM "${runtime_role}";
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA "${flyway:defaultSchema}" TO "${runtime_role}";
-- Views are read-only for the API (ALL TABLES and the default privileges below include them).
DO $$
DECLARE
    v record;
BEGIN
    FOR v IN SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
             WHERE n.nspname = '${flyway:defaultSchema}' AND c.relkind IN ('v', 'm') LOOP
        EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON %I.%I FROM %I', '${flyway:defaultSchema}', v.relname,
                       '${runtime_role}');
    END LOOP;
END $$;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA "${flyway:defaultSchema}" FROM "${runtime_role}";
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA "${flyway:defaultSchema}" TO "${runtime_role}";
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA "${flyway:defaultSchema}" TO "${runtime_role}";

-- The migration history is read-only for the API (the API never migrates; read access is harmless).
REVOKE INSERT, UPDATE, DELETE, TRUNCATE ON TABLE "${flyway:defaultSchema}"."${flyway:table}" FROM "${runtime_role}";

-- ------------------------------------------------------------------ objects created by later migrations
-- Issued by the migration role, so they apply to every object it creates in the schema from now on.
ALTER DEFAULT PRIVILEGES IN SCHEMA "${flyway:defaultSchema}" REVOKE ALL ON TABLES FROM "${runtime_role}";
ALTER DEFAULT PRIVILEGES IN SCHEMA "${flyway:defaultSchema}"
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO "${runtime_role}";
ALTER DEFAULT PRIVILEGES IN SCHEMA "${flyway:defaultSchema}" REVOKE ALL ON SEQUENCES FROM "${runtime_role}";
ALTER DEFAULT PRIVILEGES IN SCHEMA "${flyway:defaultSchema}" GRANT USAGE, SELECT ON SEQUENCES TO "${runtime_role}";
ALTER DEFAULT PRIVILEGES IN SCHEMA "${flyway:defaultSchema}" GRANT EXECUTE ON FUNCTIONS TO "${runtime_role}";

-- ------------------------------------------------------------------ postconditions (fail closed)
DO $$
DECLARE
    runtime CONSTANT name := '${runtime_role}';
    schema_name CONSTANT name := '${flyway:defaultSchema}';
    bad text;
BEGIN
    SELECT string_agg(c.relname, ', ' ORDER BY c.relname) INTO bad
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname = schema_name AND c.relkind IN ('r', 'p', 'v', 'm', 'f')
      AND (has_table_privilege(runtime, c.oid, 'TRUNCATE')
           OR has_table_privilege(runtime, c.oid, 'REFERENCES')
           OR has_table_privilege(runtime, c.oid, 'TRIGGER'));
    IF bad IS NOT NULL THEN
        RAISE EXCEPTION 'MB-1b: the runtime role % still holds TRUNCATE, REFERENCES or TRIGGER on: %', runtime, bad;
    END IF;
    SELECT string_agg(c.relname, ', ' ORDER BY c.relname) INTO bad
    FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
    WHERE n.nspname = schema_name AND c.relkind IN ('v', 'm')
      AND (has_table_privilege(runtime, c.oid, 'INSERT') OR has_table_privilege(runtime, c.oid, 'UPDATE')
           OR has_table_privilege(runtime, c.oid, 'DELETE'));
    IF bad IS NOT NULL THEN
        RAISE EXCEPTION 'MB-1b: the runtime role % can still write through the views: %', runtime, bad;
    END IF;
    IF has_schema_privilege(runtime, schema_name, 'CREATE') THEN
        RAISE EXCEPTION 'MB-1b: the runtime role % can still create objects in schema %', runtime, schema_name;
    END IF;
    IF has_database_privilege(runtime, current_database(), 'CREATE')
       OR has_database_privilege(runtime, current_database(), 'TEMPORARY') THEN
        RAISE EXCEPTION 'MB-1b: the runtime role % can still create schemas or temporary tables in %',
            runtime, current_database();
    END IF;
END $$;
