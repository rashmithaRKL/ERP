package lk.dexlanka.erp.demo;

import lk.dexlanka.erp.platform.Actor;

/**
 * The fictional users that {@link DemoSeed} creates in the {@value #TENANT} tenant (sign in through {@code POST
 * /api/auth/demo?role=...}). Feature demo seeds post their commands as these actors so that audit trails, approvals
 * and self-approval rules behave exactly as in real use.
 */
public final class DemoPersonas {
    public static final String TENANT = "demo";
    public static final Actor ADMIN =
            new Actor("demo-admin", TENANT, "demo.admin@dexlanka.test", "Nimal Perera", "ADMIN");
    public static final Actor PLANNER =
            new Actor("demo-planner", TENANT, "demo.planner@dexlanka.test", "Dilini Fernando", "PLANNER");
    public static final Actor OPERATOR =
            new Actor("demo-operator", TENANT, "demo.operator@dexlanka.test", "Kasun Silva", "OPERATOR");
    public static final Actor WAREHOUSE =
            new Actor("demo-warehouse", TENANT, "demo.warehouse@dexlanka.test", "Amal Jayasinghe", "WAREHOUSE");
    public static final Actor QUALITY =
            new Actor("demo-quality", TENANT, "demo.quality@dexlanka.test", "Tharushi Senanayake", "QUALITY");
    /** V11: created by {@code maintenance.MaintenanceDemoSeed} (also in an existing demo database). */
    public static final Actor MAINTENANCE = new Actor(
            "demo-maintenance", TENANT, "demo.maintenance@dexlanka.test", "Ruwan Wickramasinghe", "MAINTENANCE");
    /** V24: the accountant, created by {@code accounting.AccountingDemoSeed} (also in an existing demo database). */
    public static final Actor FINANCE =
            new Actor("demo-finance", TENANT, "demo.finance@dexlanka.test", "Sanduni Rajapaksa", "FINANCE");
    /** V82: the HR officer, created by {@code workforce.WorkforceDemoSeed} (also in an existing demo database). */
    public static final Actor HR = new Actor("demo-hr", TENANT, "demo.hr@dexlanka.test", "Anjali Gunawardena", "HR");
    /** V84: the till cashier, created by {@code pos.PosDemoSeed} (also in an existing demo database). */
    public static final Actor CASHIER =
            new Actor("demo-cashier", TENANT, "demo.cashier@dexlanka.test", "Ishara Gunawardena", "CASHIER");

    private DemoPersonas() {}
}
