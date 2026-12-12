package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.sites.SiteAccessDemoSeed;
import org.junit.jupiter.api.Test;

/**
 * The demo persona switch covers workspace roles, the warehouse-scoped persona, the platform operator and the trial
 * administrator. {@code POST /api/auth/demo} is off outside the demo profile, so
 * the map itself is checked here; the switch re-checks the scoped persona's workspace and account id and the
 * operator persona's id before signing in.
 */
class DemoPersonaSwitchTest {
    @Test
    void everyPersonaOfBothFeaturesCanBeSelected() {
        assertThat(AuthController.DEMO_PERSONAS)
                .containsOnlyKeys(
                        "admin",
                        "planner",
                        "operator",
                        "warehouse",
                        "quality",
                        "maintenance",
                        "finance",
                        "hr",
                        "cashier",
                        "scoped",
                        "platform",
                        "trial")
                .containsEntry("scoped", SiteAccessDemoSeed.USER_EMAIL)
                .containsEntry("platform", OperatorBootstrap.DEMO_EMAIL)
                .containsEntry("hr", "demo.hr@dexlanka.test")
                .containsEntry("cashier", DemoPersonas.CASHIER.email())
                .containsEntry("trial", "demo.trial@dexlanka.test")
                .containsEntry("warehouse", "demo.warehouse@dexlanka.test");
        // The two account stores never share a sign-in name (V42 triggers), so no persona can resolve to the other.
        assertThat(AuthController.DEMO_PERSONAS.values()).doesNotHaveDuplicates();
    }
}
