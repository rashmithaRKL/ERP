package lk.dexlanka.erp;

import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * MB-1c, tests only: every test method of the class runs in this workspace's row-level security context, as if signed
 * in to it. For tests of one workspace that call services or seeds outside Spring's advisors (built with {@code new},
 * or taking a workspace id instead of an {@code Actor}), and that assert inside a transaction. Not for tests that act
 * in several workspaces: the context wins over the signed-in user.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Inherited
public @interface InWorkspace {
    String value();
}
