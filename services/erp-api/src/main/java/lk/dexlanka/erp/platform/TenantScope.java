package lk.dexlanka.erp.platform;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lk.dexlanka.erp.operations.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.security.access.AccessDeniedException;

/**
 * MB-1e: the one way background work enters a workspace: schedulers, job handlers (the job queue opens the scope),
 * outbox consumers, worker threads ({@code docs/security/ASYNC_TENANCY.md}). For the duration of the work, on this
 * thread only, a scope sets
 *
 * <ul>
 *   <li>the row-level security context ({@link TenantContext}), so every statement runs in the workspace;
 *   <li>the company of the actor, or none: the whole workspace ({@link CompanyContext}: connections borrowed inside the
 *       scope carry it; {@link Store#lock} sets it again for a command);
 *   <li>the logging context: the workspace, the actor's id and, when the thread has none yet, the worker as the route;
 *   <li>the binding: while the scope is open the thread works for this workspace only. A method taking an {@link Actor}
 *       of another workspace, a {@link TenantContext#call} or a {@code @WorkspaceId} method for another workspace is
 *       refused ({@link AccessDeniedException}), so a job, a message or a loop iteration for one workspace can never act
 *       for another.
 * </ul>
 *
 * Everything is restored in {@code finally}, after an exception too, so a pooled scheduler thread carries nothing into
 * the next workspace or the next run. Scopes nest only for the same workspace. {@code TenantContextUsageTest} pins the
 * callers: every {@code @Scheduled} method, job handler, outbox consumer and worker thread goes through here or is on
 * its reviewed list with a reason.
 */
public final class TenantScope {
    private static final Logger log = LoggerFactory.getLogger(TenantScope.class);
    private static final ThreadLocal<String> BOUND = new ThreadLocal<>();

    private TenantScope() {}

    /** The actor background work in {@code tenant} acts as when no person asked for it: no user id, role SYSTEM. */
    public static Actor system(String tenant, String worker) {
        return new Actor(null, tenant, null, worker, Store.SYSTEM);
    }

    /** Runs {@code work} in {@code actor}'s workspace (and company, when it has one), bound to it; see the class. */
    public static <T> T call(Actor actor, Supplier<T> work) {
        String tenant = actor.tenant();
        if (tenant == null || tenant.isBlank()) throw new IllegalArgumentException("A workspace id is required");
        requireBound(tenant);
        String boundBefore = BOUND.get();
        String companyBefore = CompanyContext.current();
        String route = MDC.get(LogContext.ROUTE);
        BOUND.set(tenant);
        try (var logging = LogContext.open(
                MDC.get(LogContext.REQUEST_ID), tenant, actor.id(), route != null ? route : actor.name())) {
            CompanyContext.set(actor.company());
            return TenantContext.call(tenant, work);
        } finally {
            CompanyContext.set(companyBefore);
            if (boundBefore == null) BOUND.remove();
            else BOUND.set(boundBefore);
        }
    }

    /** {@link #call(Actor, Supplier)} without a result. */
    public static void run(Actor actor, Runnable work) {
        call(actor, () -> {
            work.run();
            return null;
        });
    }

    /** {@link #call(Actor, Supplier)} as the workspace's {@link #system} actor named {@code worker}. */
    public static <T> T call(String tenant, String worker, Supplier<T> work) {
        return call(system(tenant, worker), work);
    }

    /** {@link #run(Actor, Runnable)} as the workspace's {@link #system} actor named {@code worker}. */
    public static void run(String tenant, String worker, Runnable work) {
        run(system(tenant, worker), work);
    }

    /**
     * Runs {@code work} once per workspace, each in a scope of its own ({@link #run(String, String, Runnable)}). A
     * failure is logged with the workspace and ends that workspace's turn only: the next workspace still runs, with a
     * clean context. Returns the workspaces whose work failed.
     */
    public static List<String> forEachTenant(Collection<String> tenants, String worker, Consumer<String> work) {
        var failed = new ArrayList<String>();
        for (String tenant : tenants) {
            try {
                run(tenant, worker, () -> work.accept(tenant));
            } catch (RuntimeException e) {
                failed.add(tenant);
                log.warn(
                        "{} failed for workspace {} [{}: {}]",
                        worker,
                        tenant,
                        e.getClass().getSimpleName(),
                        e.getMessage());
            }
        }
        return failed;
    }

    /** The workspace this thread's background work is bound to, or {@code null} outside a scope. */
    public static String bound() {
        return BOUND.get();
    }

    /** Refuses to enter {@code tenant} while this thread's background work is bound to another workspace. */
    static void requireBound(String tenant) {
        String bound = BOUND.get();
        if (bound != null && !bound.equals(tenant))
            throw new AccessDeniedException("Background work for one workspace cannot act for another");
    }
}
