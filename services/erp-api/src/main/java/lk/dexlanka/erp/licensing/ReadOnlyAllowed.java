package lk.dexlanka.erp.licensing;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a write endpoint (controller method or whole controller) that must keep working while the workspace is
 * read-only because of the licence — for example a backup or an export that is a POST. Sign-in/out, password and MFA
 * routes ({@code /api/auth/**}), licence upload, user deactivation and password resets, exports and backups are
 * already allowed by path ({@link ReadOnlyPolicy}); reads (GET) are never blocked.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface ReadOnlyAllowed {}
