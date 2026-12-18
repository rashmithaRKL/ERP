package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.pos.PosDemoSeed;
import lk.dexlanka.erp.tax.TaxAdminService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Bakery POS audit F02: the base and V84 point-of-sale demo seeds in one rolled-back transaction. Both demo shifts draw
 * their Rs. 5,000 float from CASH (the default float source), the first shift's count returns to CASH, and the second
 * float stays in the drawer (POS_CASH).
 */
class PosDemoSeedTest extends IntegrationTestBase {
    private static final String T = DemoPersonas.TENANT;

    @Autowired
    DemoSeed base;

    @Autowired
    TaxAdminService taxAdmin;

    @Autowired
    PosDemoSeed pos;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void theShopCashTraceReconcilesAndCashOnHandNeverGoesNegative() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            base.seedDemo();
            taxAdmin.applyTemplate(DemoPersonas.ADMIN, "LK", "test-v101-f02-template");
            BigDecimal cashBefore = balance("CASH");
            pos.seed();

            var closed = row(
                    "SELECT number,counted_cash,expected_cash FROM pos_sessions WHERE tenant_id=? AND status='CLOSED'",
                    T);
            var open = row("SELECT number,opening_float FROM pos_sessions WHERE tenant_id=? AND status='OPEN'", T);
            BigDecimal floats = cash("Opening float of till session %");
            BigDecimal returned = cash("Close of till session %");
            BigDecimal funding = cash("Demonstration shop opening cash");
            System.out.printf(
                    "F02 trace: CASH before %s, opening cash %s, floats %s, close of %s %s (expected %s), CASH %s, POS_CASH %s%n",
                    cashBefore,
                    funding,
                    floats,
                    closed.get("number"),
                    returned,
                    closed.get("expected_cash"),
                    balance("CASH"),
                    balance("POS_CASH"));

            assertThat(floats).isEqualByComparingTo("-10000.00");
            assertThat(returned).isEqualByComparingTo(amount(closed.get("counted_cash")));
            assertThat(balance("CASH"))
                    .isEqualByComparingTo(cashBefore.add(funding).add(floats).add(returned));
            assertThat(balance("POS_CASH")).isEqualByComparingTo(amount(open.get("opening_float")));
            // Cash on hand plus the drawer hold the opening cash and the first shift's net cash takings.
            assertThat(balance("CASH").add(balance("POS_CASH")))
                    .isEqualByComparingTo(cashBefore.add(funding).add(returned).subtract(new BigDecimal("5000.00")));
            assertThat(balance("CASH").signum()).isGreaterThanOrEqualTo(0);
            status.setRollbackOnly();
        });
    }

    /** The signed CASH movement (debit - credit) of the demo tenant's journals whose description matches. */
    private BigDecimal cash(String description) {
        return decimal("""
                SELECT COALESCE(SUM(l.debit-l.credit),0) FROM journal_lines l
                JOIN journal_entries e ON e.tenant_id=l.tenant_id AND e.id=l.entry_id
                WHERE l.tenant_id=? AND l.account='CASH' AND e.description LIKE ?""", T, description);
    }

    private BigDecimal balance(String account) {
        return decimal(
                "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=? AND account=?", T, account);
    }

    private static BigDecimal amount(Object value) {
        return new BigDecimal(String.valueOf(value));
    }
}
