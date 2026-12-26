package lk.dexlanka.erp.platform;

import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * MB-1c: the workspace whose rows the current thread may see under row-level security (plan section 5,
 * {@code docs/security/RLS.md}). {@link TenantContextDataSource} copies it into the database as the transaction-local
 * setting {@code app.tenant_id} before every statement; the policies compare {@code tenant_id} with
 * {@code app_current_tenant()}.
 *
 * <p>The workspace is, in this order: an explicit scope of this thread ({@link #call}/{@link #run}, which every method
 * taking an {@link Actor} opens for the actor's workspace through {@link TenantContextConfig}); otherwise the signed-in
 * workspace user of the current request (the {@link ErpUser} in Spring Security's context). It never comes from
 * request input. Without either there is no context, and a statement on a tenant-owned table fails (fail-closed:
 * {@code app_current_tenant()} raises, so a missing context never reads as "no rows").
 *
 * <p>Explicit scopes outside an actor's method are a reviewed allow-list ({@code TenantContextUsageTest}): pre-sign-in
 * paths after {@link WorkspaceLookup} found the workspace, platform operator commands on one workspace, and the demo
 * seeds. MB-1e: background work (schedulers, jobs, outbox consumers, worker threads) uses {@link TenantScope}, which
 * also binds the thread to the workspace.
 */
public final class TenantContext {
    private static final ThreadLocal<String> SCOPE = new ThreadLocal<>();

    private TenantContext() {}

    /** The workspace of the signed-in workspace user of this thread's request, or {@code null}. */
    static String signedInWorkspace() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof ErpUser user
                ? user.actor().tenant()
                : null;
    }

    /** A platform operator's request, or server-side work without any request (seeds, startup, workers). */
    static boolean operatorOrSystem() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication == null || authentication.getPrincipal() instanceof OperatorUser;
    }

    /** The current workspace id, or {@code null} when this thread has no workspace context. */
    public static String current() {
        String scoped = SCOPE.get();
        return scoped != null ? scoped : signedInWorkspace();
    }

    /** Runs {@code work} with {@code tenant} as the workspace context and restores the previous scope afterwards. */
    public static <T> T call(String tenant, Supplier<T> work) {
        if (tenant == null || tenant.isBlank()) throw new IllegalArgumentException("A workspace id is required");
        TenantScope.requireBound(tenant);
        String previous = SCOPE.get();
        if (Objects.equals(previous, tenant)) return work.get();
        SCOPE.set(tenant);
        try {
            return work.get();
        } finally {
            if (previous == null) SCOPE.remove();
            else SCOPE.set(previous);
        }
    }

    /** {@link #call} without a result. */
    public static void run(String tenant, Runnable work) {
        call(tenant, () -> {
            work.run();
            return null;
        });
    }

    /**
     * The scope of one method call that takes an {@link Actor} ({@link TenantContextConfig}); close restores. MB-1e:
     * refused for another workspace while the thread's background work is bound to one ({@link TenantScope}).
     */
    static Scope open(String tenant) {
        TenantScope.requireBound(tenant);
        String previous = SCOPE.get();
        SCOPE.set(tenant);
        return () -> {
            if (previous == null) SCOPE.remove();
            else SCOPE.set(previous);
        };
    }

    interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
