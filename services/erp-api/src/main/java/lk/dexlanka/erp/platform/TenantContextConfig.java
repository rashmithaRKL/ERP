package lk.dexlanka.erp.platform;

import java.lang.reflect.Method;
import javax.sql.DataSource;
import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.Advisor;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.security.access.AccessDeniedException;

/**
 * MB-1c wiring of the tenant context ({@code docs/security/RLS.md}):
 *
 * <ul>
 *   <li>the application's {@link DataSource} is wrapped in {@link TenantContextDataSource}, so every connection —
 *       {@code JdbcTemplate}, transactions, {@code NamedParameterJdbcTemplate} — carries the context;
 *   <li>every method of an application bean that takes an {@link Actor} runs in the actor's workspace (the first
 *       {@code Actor} argument). Actors come from the signed-in principal ({@link Actor#of}) or from server-side code
 *       acting for a workspace (jobs, seeds, the platform's commands), never from request input, so this only states
 *       on the connection what the code already filters by. During a workspace user's request the actor must belong
 *       to that user's workspace; anything else is refused, and so is (MB-1e) an actor of another workspace than the one
 *       the thread's background work is bound to ({@link TenantScope}). It is ordered first, ahead of
 *       {@code @Transactional};
 *   <li>every method of a bean annotated {@link SeedsWorkspace} runs in that workspace (the demo seeds);
 *   <li>a platform operator's method runs in the workspace named by its {@link WorkspaceId} parameter. It is refused
 *       in any request that is not a platform operator's (a workspace user's, an anonymous one); server-side code
 *       without a request (seeds, startup) may call it. The operator commands write their own platform audit.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class TenantContextConfig {
    @Bean
    static BeanPostProcessor tenantContextDataSources() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                return bean instanceof DataSource dataSource && !(bean instanceof TenantContextDataSource)
                        ? new TenantContextDataSource(dataSource)
                        : bean;
            }
        };
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static Advisor actorTenantContext() {
        MethodInterceptor scope = invocation -> {
            for (Object argument : invocation.getArguments())
                if (argument instanceof Actor actor) {
                    if (actor.tenant() == null || actor.tenant().isBlank()) break;
                    String signedIn = TenantContext.signedInWorkspace();
                    if (signedIn != null && !signedIn.equals(actor.tenant()))
                        throw new AccessDeniedException("This action belongs to another workspace");
                    try (var ignored = TenantContext.open(actor.tenant())) {
                        return invocation.proceed();
                    }
                }
            return invocation.proceed();
        };
        var advisor = new DefaultPointcutAdvisor(new ActorMethods(), scope);
        advisor.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return advisor;
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static Advisor seededWorkspaceContext() {
        MethodInterceptor scope = invocation -> {
            var seeds = invocation.getMethod().getDeclaringClass().getAnnotation(SeedsWorkspace.class);
            if (seeds == null && invocation.getThis() != null)
                seeds = invocation.getThis().getClass().getAnnotation(SeedsWorkspace.class);
            if (seeds == null) return invocation.proceed();
            try (var ignored = TenantContext.open(seeds.value())) {
                return invocation.proceed();
            }
        };
        var advisor = new DefaultPointcutAdvisor(new AnnotationMatchingPointcut(SeedsWorkspace.class, true), scope);
        advisor.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return advisor;
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static Advisor operatorWorkspaceContext() {
        MethodInterceptor scope = invocation -> {
            Object target = invocation.getThis();
            Method method = target == null
                    ? invocation.getMethod()
                    : AopUtils.getMostSpecificMethod(invocation.getMethod(), target.getClass());
            int index = WorkspaceMethods.parameter(method);
            Object workspace = index < 0 ? null : invocation.getArguments()[index];
            if (!(workspace instanceof String id) || id.isBlank()) return invocation.proceed();
            if (!TenantContext.operatorOrSystem())
                throw new AccessDeniedException("Only the platform operator works across workspaces");
            try (var ignored = TenantContext.open(id)) {
                return invocation.proceed();
            }
        };
        var advisor = new DefaultPointcutAdvisor(new WorkspaceMethods(), scope);
        advisor.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return advisor;
    }

    /** Methods of the application's own classes with a {@link WorkspaceId} parameter. */
    static final class WorkspaceMethods extends StaticMethodMatcherPointcut {
        WorkspaceMethods() {
            setClassFilter(type -> type.getName().startsWith("lk.dexlanka.erp."));
        }

        static int parameter(Method method) {
            var annotations = method.getParameterAnnotations();
            for (int i = 0; i < annotations.length; i++)
                for (var annotation : annotations[i]) if (annotation instanceof WorkspaceId) return i;
            return -1;
        }

        @Override
        public boolean matches(Method method, Class<?> targetClass) {
            return parameter(AopUtils.getMostSpecificMethod(method, targetClass)) >= 0;
        }
    }

    /** Methods of the application's own classes with an {@link Actor} parameter. */
    static final class ActorMethods extends StaticMethodMatcherPointcut {
        ActorMethods() {
            setClassFilter(type -> type.getName().startsWith("lk.dexlanka.erp."));
        }

        @Override
        public boolean matches(Method method, Class<?> targetClass) {
            for (Class<?> parameter : method.getParameterTypes()) if (parameter == Actor.class) return true;
            return false;
        }
    }
}
