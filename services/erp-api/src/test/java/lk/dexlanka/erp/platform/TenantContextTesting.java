package lk.dexlanka.erp.platform;

/** Tests only: opens a workspace scope for a whole test method ({@link lk.dexlanka.erp.InWorkspace}). */
public final class TenantContextTesting {
    private TenantContextTesting() {}

    public static AutoCloseable open(String tenant) {
        return TenantContext.open(tenant);
    }
}
