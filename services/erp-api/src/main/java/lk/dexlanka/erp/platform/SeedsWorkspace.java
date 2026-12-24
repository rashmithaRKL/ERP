package lk.dexlanka.erp.platform;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * MB-1c: a startup seed that writes one fixed workspace. Every call into the bean (its {@code run}, and the
 * {@code seed()} methods the seed tests call directly) runs under that workspace's row-level security context
 * ({@link TenantContextConfig}). Only for demo seeds; seeds that create or look up their workspace set the context
 * themselves with {@link TenantContext#call}.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface SeedsWorkspace {
    /** The workspace id, for example {@code DemoPersonas.TENANT}. */
    String value();
}
