package lk.dexlanka.erp.backup;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.flywaydb.core.Flyway;

/** JDBC and Flyway helpers of the server tool (V35). Every connection names itself {@code dexlanka-server-tool}. */
final class DatabaseTools {
    private DatabaseTools() {}

    static Connection connect(String url, ServerConfig.Login login, String application) throws SQLException {
        var props = new Properties();
        props.setProperty("user", login.role());
        props.setProperty("password", login.password());
        props.setProperty("ApplicationName", application);
        props.setProperty("connectTimeout", "15");
        return DriverManager.getConnection(url, props);
    }

    /** The newest successfully applied Flyway version, or null when the database has no schema history. */
    static String schemaVersion(Connection c) throws SQLException {
        if (!exists(c, "flyway_schema_history")) return null;
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT version FROM flyway_schema_history WHERE success AND version"
                        + " IS NOT NULL ORDER BY installed_rank DESC LIMIT 1")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    static String serverVersion(Connection c) throws SQLException {
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SHOW server_version")) {
            rs.next();
            return rs.getString(1);
        }
    }

    static boolean exists(Connection c, String table) throws SQLException {
        try (var ps = c.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            ps.setString(1, "public." + table);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }

    static List<String> tables(Connection c) throws SQLException {
        var out = new ArrayList<String>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid ="
                        + " c.relnamespace WHERE n.nspname = 'public' AND c.relkind IN ('r','p') ORDER BY 1")) {
            while (rs.next()) out.add(rs.getString(1));
        }
        return out;
    }

    /** Exact row counts of every table in the {@code public} schema (in the connection's current transaction). */
    static Map<String, Long> rowCounts(Connection c) throws SQLException {
        var out = new LinkedHashMap<String, Long>();
        for (String table : tables(c)) {
            try (Statement st = c.createStatement();
                    ResultSet rs =
                            st.executeQuery("SELECT count(*) FROM public.\"" + table.replace("\"", "\"\"") + "\"")) {
                rs.next();
                out.put(table, rs.getLong(1));
            }
        }
        return out;
    }

    /**
     * Consistency checks of a restored ERP database: every journal entry balances, every stock balance equals its
     * ledger, no failed migration is recorded, and at least one tenant has an active administrator.
     */
    static Map<String, Object> smokeChecks(Connection c) throws SQLException {
        var out = new LinkedHashMap<String, Object>();
        out.put("unbalancedJournalEntries", count(c, """
                SELECT count(*) FROM (SELECT entry_id FROM journal_lines GROUP BY tenant_id, entry_id
                HAVING sum(debit) <> sum(credit)) e"""));
        out.put("unreconciledLots", count(c, """
                SELECT count(*) FROM stock_balances b
                LEFT JOIN (SELECT tenant_id, lot_id, sum(delta) AS qty, sum(value_delta) AS val
                           FROM stock_ledger GROUP BY tenant_id, lot_id) l USING (tenant_id, lot_id)
                WHERE b.quantity <> coalesce(l.qty, 0) OR b.value_amount <> coalesce(l.val, 0)"""));
        out.put("failedMigrations", count(c, "SELECT count(*) FROM flyway_schema_history WHERE NOT success"));
        out.put("tenants", count(c, "SELECT count(*) FROM tenants"));
        out.put("tenantsWithActiveAdmin", count(c, """
                SELECT count(DISTINCT tenant_id) FROM users WHERE role = 'ADMIN' AND active"""));
        boolean ok = ((Long) out.get("unbalancedJournalEntries")) == 0
                && ((Long) out.get("unreconciledLots")) == 0
                && ((Long) out.get("failedMigrations")) == 0
                && ((Long) out.get("tenantsWithActiveAdmin")) >= 1
                && out.get("tenantsWithActiveAdmin").equals(out.get("tenants"));
        out.put("ok", ok);
        return out;
    }

    private static long count(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    /** Flyway over the migrations inside this application (the same settings as the API's Spring Boot defaults). */
    static Flyway flyway(String url, ServerConfig.Login login) {
        return Flyway.configure(DatabaseTools.class.getClassLoader())
                .dataSource(url, login.role(), login.password())
                .locations("classpath:db/migration")
                .cleanDisabled(true)
                .load();
    }
}
