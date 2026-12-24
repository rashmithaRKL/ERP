package lk.dexlanka.erp.platform;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * MB-1c: marks the parameter that names the workspace a platform operator's method acts in (the operator console, which
 * has no workspace of its own). A call through the bean runs under that workspace's row-level security context
 * ({@link TenantContextConfig}). Only for methods that already require a signed-in operator; {@code
 * TenantContextUsageTest} keeps the list of such methods.
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface WorkspaceId {}
