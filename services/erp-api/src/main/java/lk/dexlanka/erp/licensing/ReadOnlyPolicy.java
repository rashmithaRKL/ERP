package lk.dexlanka.erp.licensing;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.util.AntPathMatcher;

/**
 * Which requests read-only mode never blocks. Deny by default: every unsafe request (POST, PUT, PATCH, DELETE) to
 * {@code /api} is a business write command and is refused in read-only mode, except:
 *
 * <ul>
 *   <li>safe methods (GET, HEAD, OPTIONS, TRACE): all reads, reports, CSV and audit exports;
 *   <li>{@code /api/auth/**}: sign-in and sign-out, password change, two-step sign-in set-up, code verification,
 *       recovery codes and turning it off ({@code /api/auth/mfa/*}, V17), demo persona;
 *   <li>{@code /api/tax/calculate}: a tax calculation that stores nothing (V25);
 *   <li>{@code /api/licence/**}: installing or replacing the licence, online check;
 *   <li>user deactivation (brings user counts within limits) and an administrator's password or MFA reset of another
 *       user (account recovery);
 *   <li>exports and backups that are POSTs ({@code …/export}, {@code …/backup(s)/…});
 *   <li>endpoints annotated {@link ReadOnlyAllowed} and the configured {@code app.licensing.read-only-allow} patterns.
 * </ul>
 *
 * Patterns are matched against the <em>route pattern</em> that Spring MVC selected for the request (for example {@code
 * /api/admin/users/{id}/deactivate}), not against the raw URI, so path tricks cannot reach a blocked handler through an
 * allowed-looking URL.
 */
final class ReadOnlyPolicy {
    static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    static final List<String> DEFAULT_ALLOW = List.of(
            "/api/auth/**",
            "/api/licence",
            "/api/licence/**",
            "/api/admin/users/*/deactivate",
            "/api/admin/users/*/reset-password",
            "/api/admin/users/*/mfa",
            "/api/admin/users/*/mfa/**",
            "/api/admin/users/*/mfa-*",
            "/api/admin/users/*/*-mfa",
            // V25: a read-only tax calculation (nothing is stored) behind the order drawers' tax breakdown.
            "/api/tax/calculate",
            "/api/**/export",
            "/api/**/export/**",
            "/api/**/exports",
            "/api/**/exports/**",
            "/api/**/backup",
            "/api/**/backup/**",
            "/api/**/backups",
            "/api/**/backups/**");

    private final AntPathMatcher matcher = new AntPathMatcher();
    private final List<String> allow;

    ReadOnlyPolicy(List<String> extra) {
        this.allow = Stream.concat(DEFAULT_ALLOW.stream(), extra.stream()).toList();
    }

    /** True when the request may run in read-only mode. */
    boolean allowed(String method, String routePattern, boolean annotated) {
        if (SAFE_METHODS.contains(method)) return true;
        if (annotated) return true;
        return routePattern != null && allow.stream().anyMatch(p -> matcher.match(p, routePattern));
    }
}
