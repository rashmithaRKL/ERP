package lk.dexlanka.erp.deploy;

import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * MB-1b: the API refuses to start on a privileged database connection. Outside the loopback demo and the tests, the
 * connection must be the least-privilege runtime role ({@code dexlanka_app}): not a superuser, not BYPASSRLS, owner of
 * no relation in the schema (directly or through a role it belongs to), and not the schema's or the database's owner
 * or a member of them. A deployment that still connects as the old superuser or as the migration role stops here,
 * before any startup task reads or writes data, with a message that says what to change.
 *
 * <p>The demo profile connects as its embedded cluster's superuser on purpose (a throwaway loopback database); the
 * integration tests already connect as the runtime role ({@code TestDatabase}) and call {@link #problems} directly.
 */
@Component
@Profile("!demo & !test")
class RuntimeRoleCheck implements InitializingBean {
    static final String HELP = "Connect the API as the runtime role (DATABASE_USER=dexlanka_app) and run migrations"
            + " as the migration role in the separate migrate step; see docs/deployment/OPERATIONS.md, \"Database roles"
            + " and the migrate step (MB-1b)\".";

    private final DataSource dataSource;

    RuntimeRoleCheck(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void afterPropertiesSet() {
        refuseUnsafe(new JdbcTemplate(dataSource));
    }

    /** Throws when {@link #problems} finds any. */
    static void refuseUnsafe(JdbcTemplate db) {
        var problems = problems(db);
        if (!problems.isEmpty())
            throw new IllegalStateException("Refusing to start: the database connection is not a least-privilege"
                    + " runtime role. " + String.join("; ", problems) + ". " + HELP);
    }

    /** What makes the connection's {@code current_user} unsafe for the API; empty when it is a proper runtime role. */
    static List<String> problems(JdbcTemplate db) {
        var out = new ArrayList<String>();
        var role = db.queryForMap("""
                SELECT r.rolname::text AS name, r.rolsuper AS superuser, r.rolbypassrls AS bypassrls
                FROM pg_roles r WHERE r.rolname = current_user""");
        String name = (String) role.get("name");
        if (Boolean.TRUE.equals(role.get("superuser"))) out.add("role " + name + " is a superuser");
        if (Boolean.TRUE.equals(role.get("bypassrls"))) out.add("role " + name + " has BYPASSRLS");
        var owners = db.queryForList("""
                SELECT DISTINCT pg_get_userbyid(c.relowner)::text
                FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = current_schema() AND pg_has_role(current_user, c.relowner, 'MEMBER')
                ORDER BY 1""", String.class);
        if (!owners.isEmpty())
            out.add("role " + name + " owns relations in schema "
                    + db.queryForObject("SELECT current_schema()::text", String.class)
                    + (owners.equals(List.of(name)) ? "" : " (as or through " + String.join(", ", owners) + ")"));
        var owner = db.queryForMap("""
                SELECT (SELECT pg_get_userbyid(nspowner)::text FROM pg_namespace
                        WHERE nspname = current_schema() AND pg_has_role(current_user, nspowner, 'MEMBER')) AS schema,
                       (SELECT pg_get_userbyid(datdba)::text FROM pg_database
                        WHERE datname = current_database() AND pg_has_role(current_user, datdba, 'MEMBER')) AS database""");
        if (owner.get("schema") != null)
            out.add("role " + name + " is or belongs to " + owner.get("schema") + ", the owner of the schema");
        if (owner.get("database") != null)
            out.add("role " + name + " is or belongs to " + owner.get("database") + ", the owner of the database");
        return out;
    }
}
