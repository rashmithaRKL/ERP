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
 * request input. Without either there is no context: the database shows no workspace row and refuses to write one
 * (fail-closed).
 *
 * <p>Explicit scopes outside an actor's method are a reviewed allow-list ({@code TenantContextUsageTest}): pre-sign-in
 * paths after {@link WorkspaceLookup} found the workspace, platform operator commands on one workspace, background
 * workers per claimed workspace, and the demo seeds.
 */
public final class TenantContext {
    private static final ThreadLocal<String> SCOPE = new ThreadLocal<>();

    private TenantContext() {}

    /** The current workspace id, or {@code null} when this thread has no workspace context. */
    public static String current() {
        String scoped = SCOPE.get();
        if (scoped != null) return scoped;
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof ErpUser user)
            return user.actor().tenant();
        return null;
    }

    /** Runs {@code work} with {@code tenant} as the workspace context and restores the previous scope afterwards. */
    public static <T> T call(String tenant, Supplier<T> work) {
        if (tenant == null || tenant.isBlank()) throw new IllegalArgumentException("A workspace id is required");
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

    /** The scope of one method call that takes an {@link Actor} ({@link TenantContextConfig}); close restores. */
    static Scope open(String tenant) {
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
