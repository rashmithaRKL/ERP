package lk.dexlanka.erp.sales;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import lk.dexlanka.erp.accounting.AccountingCommands;
import lk.dexlanka.erp.manufacturing.ManufacturingCommands;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * EP-1c: production and stock postings belong to their operational documents. The manual GL reversal refuses a
 * manufacturing order's material issue and a stock posting, naming the document, while a manual journal stays
 * reversible.
 */
class OperationalEntryReversalTest extends SalesFixture {
    @Autowired
    ManufacturingService mo;

    @Test
    void productionAndStockEntriesAreNotReversedInTheLedgerAlone() throws Exception {
        openingStock(admin, resin, raw, "100", "10");
        String order = str(
                mo.create(
                        planner,
                        new ManufacturingCommands.Manufacture(
                                bom,
                                machine,
                                null,
                                bd("5"),
                                "NORMAL",
                                LocalDate.now().toString(),
                                null),
                        id()),
                "id");
        for (String step : List.of("approve", "reserve", "issue")) mo.transition(admin, order, step, id());
        String number = str(row("SELECT number FROM manufacturing_orders WHERE id=?", order), "number");
        String issue = str(
                row(
                        "SELECT id FROM journal_entries WHERE tenant_id=? AND reference=? AND description='Materials issued to production'",
                        t,
                        number),
                "id");
        String opening =
                str(row("SELECT id FROM journal_entries WHERE tenant_id=? AND reference='OPENING' LIMIT 1", t), "id");

        for (var e :
                List.of(List.of(issue, "manufacturing order " + number), List.of(opening, "stock posting OPENING"))) {
            assertThat(json(query(admin, "/api/accounting/entries/" + e.get(0)).andExpect(status().isOk())))
                    .containsEntry("owner", e.get(1))
                    .containsEntry("can_reverse", false);
            command(
                            admin,
                            "/api/accounting/entries/" + e.get(0) + "/reverse",
                            new AccountingCommands.Reverse(null, "Issued the wrong resin"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.owner").value(e.get(1)));
        }
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND source='REVERSAL'", t))
                .isZero();
        assertThat(journalImbalance()).isZero();
    }
}
