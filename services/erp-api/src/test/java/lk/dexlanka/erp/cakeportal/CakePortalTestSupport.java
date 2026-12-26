package lk.dexlanka.erp.cakeportal;

import org.springframework.context.ApplicationContext;

/** V131 test access to the cake portal's package-private parts, for tests in other packages. */
public final class CakePortalTestSupport {
    private CakePortalTestSupport() {}

    /** A form ticket of the workspace's order page issued {@code secondsAgo} seconds ago. */
    public static String ticket(ApplicationContext context, String tenant, int secondsAgo) {
        return context.getBean(CakePortalLinks.class).ticket(tenant, System.currentTimeMillis() - secondsAgo * 1000L);
    }

    /** The status-page token of a request (never stored; derived again from its id). */
    public static String statusToken(ApplicationContext context, String requestId) {
        return context.getBean(CakePortalLinks.class).statusToken(requestId);
    }

    /** The token of the workspace's share link (version 1 until rotated). */
    public static String shareToken(ApplicationContext context, String tenant, int version) {
        return context.getBean(CakePortalLinks.class).shareToken(tenant, version);
    }

    public static int submitsPerHour() {
        return PublicCakePortal.SUBMITS_PER_HOUR;
    }
}
