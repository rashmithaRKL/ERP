package lk.dexlanka.erp.platform;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * MB-1c: the one component that sets the database's tenant context (plan section 5). Every connection the application
 * takes from its pool is wrapped so that, right before each statement, the transaction-local setting
 * {@code app.tenant_id} holds {@link TenantContext#current()}:
 *
 * <ul>
 *   <li><b>Inside a transaction</b> (Spring's {@code @Transactional} and {@code TransactionTemplate}, which switch the
 *       connection's auto-commit off): before the first statement, and again whenever the context changed since, it
 *       runs {@code SELECT set_config('app.tenant_id', ?, true)}. The value disappears at commit or rollback, so the
 *       next borrower of the pooled connection never sees it.
 *   <li><b>Outside a transaction</b> (a plain {@code JdbcTemplate} call in auto-commit mode) with a workspace context:
 *       each statement runs in a transaction of its own (set the context, execute, commit; roll back on failure), which
 *       is what auto-commit did, plus the context. Errors surface from the statement as before, deferred constraints
 *       included. Without a context the connection stays in auto-commit, and a statement on a tenant-owned table
 *       fails in the database ({@code app_current_tenant()} raises "No workspace context").
 * </ul>
 *
 * Nothing ever sets {@code app.tenant_id} for the session ({@code TenantContextUsageTest} checks the sources).
 */
public class TenantContextDataSource extends DelegatingDataSource implements AutoCloseable {
    static final String APPLY = "SELECT set_config('app.tenant_id', ?, true)";

    public TenantContextDataSource(DataSource target) {
        super(target);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrap(obtainTargetDataSource().getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrap(obtainTargetDataSource().getConnection(username, password));
    }

    /** Closes the pool on context shutdown (the wrapped bean keeps Spring's inferred destroy method). */
    @Override
    public void close() throws Exception {
        if (obtainTargetDataSource() instanceof AutoCloseable closeable) closeable.close();
    }

    static Connection wrap(Connection target) {
        return (Connection) Proxy.newProxyInstance(
                TenantContextDataSource.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                new TenantConnection(target));
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static void apply(Connection target, String tenant) throws SQLException {
        try (var statement = target.prepareStatement(APPLY)) {
            statement.setString(1, tenant == null ? "" : tenant);
            statement.executeQuery().close();
        }
    }

    /** One pooled connection: tracks what the open transaction's context is. */
    private static final class TenantConnection implements InvocationHandler {
        private final Connection target;
        /** This wrapper switched auto-commit off to run each statement in its own transaction (see the class). */
        private boolean own;
        /** In {@link #own} mode: a statement's transaction is open. */
        private boolean open;
        /** Outside {@link #own} mode: the context set in the caller's open transaction is {@link #applied}. */
        private boolean known = true;

        private String applied;

        TenantConnection(Connection target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "createStatement", "prepareStatement", "prepareCall" -> {
                    prepare();
                    Object statement = TenantContextDataSource.invoke(target, method, args);
                    return own ? ownStatement((Statement) statement, method.getReturnType(), proxy) : statement;
                }
                case "getAutoCommit" -> {
                    return own || target.getAutoCommit();
                }
                case "setAutoCommit" -> {
                    if (own) leaveOwn();
                    TenantContextDataSource.invoke(target, method, args);
                    forget(true);
                    return null;
                }
                case "commit" -> {
                    if (own) return null;
                    TenantContextDataSource.invoke(target, method, args);
                    forget(true);
                    return null;
                }
                case "rollback" -> {
                    if (own) return null;
                    TenantContextDataSource.invoke(target, method, args);
                    // A rollback to a savepoint may restore an earlier context: set it again before the next statement.
                    forget(args == null || args.length == 0);
                    return null;
                }
                case "close" -> {
                    try {
                        if (own) leaveOwn();
                    } finally {
                        target.close();
                    }
                    return null;
                }
                case "unwrap" -> {
                    return ((Class<?>) args[0]).isInstance(proxy) ? proxy : target.unwrap((Class<?>) args[0]);
                }
                case "isWrapperFor" -> {
                    return ((Class<?>) args[0]).isInstance(proxy) || target.isWrapperFor((Class<?>) args[0]);
                }
                case "equals" -> {
                    return proxy == args[0];
                }
                case "hashCode" -> {
                    return System.identityHashCode(proxy);
                }
                case "toString" -> {
                    return "TenantContextConnection[" + target + "]";
                }
                default -> {
                    return TenantContextDataSource.invoke(target, method, args);
                }
            }
        }

        private void forget(boolean transactionEnded) {
            known = transactionEnded;
            applied = null;
        }

        /** Before a statement is created: own mode for a context outside a transaction, else bring the context up to date. */
        private void prepare() throws SQLException {
            if (own) return;
            String wanted = TenantContext.current();
            if (target.getAutoCommit()) {
                if (wanted == null) return;
                target.setAutoCommit(false);
                own = true;
                open = false;
                return;
            }
            if (known && Objects.equals(wanted, applied)) return;
            apply(target, wanted);
            applied = wanted;
            known = true;
        }

        private void leaveOwn() throws SQLException {
            own = false;
            try {
                if (open) target.rollback();
            } finally {
                open = false;
                target.setAutoCommit(true);
            }
        }

        /** Own mode: one statement's transaction with the current context. */
        private void begin() throws SQLException {
            if (open) return;
            apply(target, TenantContext.current());
            open = true;
        }

        private void end(boolean success) throws SQLException {
            if (!open) return;
            open = false;
            if (success) target.commit();
            else target.rollback();
        }

        private Object ownStatement(Statement statement, Class<?> type, Object connection) {
            return Proxy.newProxyInstance(
                    TenantContextDataSource.class.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
                        String name = method.getName();
                        if (name.startsWith("execute")) {
                            // Auto-commit never streams: a cursor would not survive the commit below.
                            statement.setFetchSize(0);
                            begin();
                            Object result;
                            try {
                                result = TenantContextDataSource.invoke(statement, method, args);
                            } catch (Throwable failure) {
                                try {
                                    end(false);
                                } catch (SQLException rollback) {
                                    failure.addSuppressed(rollback);
                                }
                                throw failure;
                            }
                            end(true);
                            return result;
                        }
                        return switch (name) {
                            case "getConnection" -> connection;
                            case "unwrap" ->
                                ((Class<?>) args[0]).isInstance(proxy) ? proxy : statement.unwrap((Class<?>) args[0]);
                            case "isWrapperFor" ->
                                ((Class<?>) args[0]).isInstance(proxy) || statement.isWrapperFor((Class<?>) args[0]);
                            case "equals" -> proxy == args[0];
                            case "hashCode" -> System.identityHashCode(proxy);
                            case "toString" -> "TenantContextStatement[" + statement + "]";
                            default -> TenantContextDataSource.invoke(statement, method, args);
                        };
                    });
        }
    }
}
