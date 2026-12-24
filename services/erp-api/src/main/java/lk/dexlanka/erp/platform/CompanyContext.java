package lk.dexlanka.erp.platform;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.stereotype.Component;

/**
 * MB-28a: the company of the current request, and the one place that hands it to the database.
 *
 * <p>{@link SessionGuard} sets it for every signed-in request (the session's {@link Actor#company()}) and clears it when
 * the request ends. Every connection the application borrows ({@link CompanyDataSource}) starts with the database
 * setting {@code app.company_id} equal to it (empty outside a request), and {@link Store#lock} sets it again,
 * transaction-local, from the command's actor. The database uses the setting twice: {@code in_company(company_id)}
 * scopes every read of a company-owned table to the session company (no setting = every company of the tenant), and the
 * {@code company_fill} trigger stamps new rows with it. Company-owned tables are listed in {@code docs/database/MODEL.md};
 * {@code CompanyScopeScanTest} fails when a query reads one of them without {@code in_company}.
 *
 * <p>MB-1c: the company is a scope inside the workspace, never instead of it. {@link TenantContextDataSource} wraps the
 * same data source and sets {@code app.tenant_id} before each statement; the two wrappers work in either order, because
 * {@link #apply} touches no tenant-owned table (a {@code set_config} only), so it needs no workspace context and, inside
 * the tenant wrapper's own transaction, commits with it.
 */
public final class CompanyContext {
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private CompanyContext() {}

    /** The current request's company, or null outside a signed-in request. */
    public static String current() {
        return CURRENT.get();
    }

    static void set(String company) {
        if (company == null) CURRENT.remove();
        else CURRENT.set(company);
    }

    static void clear() {
        CURRENT.remove();
    }

    /** Puts the current company into {@code app.company_id} of a freshly borrowed connection. */
    static void apply(Connection connection) throws SQLException {
        String company = CURRENT.get();
        try (var statement = connection.prepareStatement("SELECT set_config('app.company_id', ?, false)")) {
            statement.setString(1, company == null ? "" : company);
            statement.execute();
        }
    }

    /** Wraps the application's data source so that every borrowed connection carries the request's company. */
    static final class CompanyDataSource extends DelegatingDataSource {
        CompanyDataSource(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            return prepared(super.getConnection());
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return prepared(super.getConnection(username, password));
        }

        private static Connection prepared(Connection connection) throws SQLException {
            try {
                apply(connection);
                return connection;
            } catch (SQLException | RuntimeException e) {
                connection.close();
                throw e;
            }
        }
    }

    /** Wraps the {@link DataSource} bean (embedded PostgreSQL in demo/test, the pooled one in production). */
    @Component
    static class Wrapper implements BeanPostProcessor {
        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (bean instanceof DataSource ds && !(bean instanceof CompanyDataSource)) return new CompanyDataSource(ds);
            return bean;
        }
    }
}
