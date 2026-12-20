package lk.dexlanka.erp.payables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import lk.dexlanka.erp.backdating.BackdatingCommands;
import org.junit.jupiter.api.Test;

class BackdatingSupplierTest extends PayablesFixture {
    static final String WRITE_OFFS = "/api/payables/write-offs";
    static final String REQUESTS = "/api/backdating/requests";

    private String invoice(String paid) {
        return invoice("1000", paid);
    }

    private String invoice(String net, String paid) {
        var invoice = expenseInvoice(supplier, id(), daysAgo(10), null, expense("Service", "UTILITIES", net, null));
        String target = str(invoice, "id");
        postedPayment(finance, finance2, payment(supplier, daysAgo(5), paid, alloc(target, paid)));
        return target;
    }

    private BackdatingCommands.Request request(String subject) {
        return new BackdatingCommands.Request("SUPPLIER_WRITE_OFF", subject, daysAgo(4), "Unpaid remainder");
    }

    private void approve(String subject) throws Exception {
        String id = str(json(command(finance, REQUESTS, request(subject)).andExpect(status().isOk())), "id");
        command(admin, REQUESTS + "/" + id + "/approve", null).andExpect(status().isOk());
    }

    @Test
    void returnedDraftUsesItsWriteOffIdAndCreateDoesNotOfferARolledBackId() throws Exception {
        String target = invoice("10000", "5000");
        String other = invoice("1170");
        command(admin, "/api/backdating/settings", new BackdatingCommands.Settings(true, 0))
                .andExpect(status().isOk());
        var large = new SettlementCommands.WriteOff(
                "INVOICE", target, null, bd("6800"), daysAgo(4), "Review with supplier");
        String id = str(
                json(command(finance, WRITE_OFFS, large)
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value("SUBMITTED"))),
                "id");
        String path = WRITE_OFFS + "/" + id;
        command(finance2, path + "/return", new PayablesCommands.Reason("Adjust the amount"))
                .andExpect(status().isOk());
        command(finance, path, new SettlementCommands.WriteOffEdit(bd("10"), daysAgo(4), "Agreed amount"))
                .andExpect(status().isOk());
        command(finance, path + "/submit", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.subjectId").value(id));
        command(finance, REQUESTS, request(target)).andExpect(status().isNotFound());
        approve(id);
        var small = new SettlementCommands.WriteOff("INVOICE", other, null, bd("10"), daysAgo(4), "Invoice rounding");
        command(finance, WRITE_OFFS, small)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.subjectId").isEmpty());
        command(finance, path + "/submit", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"));
        approve(null);
        command(finance, WRITE_OFFS, small)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED"));
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void aBulkApprovalCoversOnlyTheSubmittedMembers() throws Exception {
        var ids = List.of(invoice("1170"), invoice("1150"));
        command(admin, "/api/backdating/settings", new BackdatingCommands.Settings(true, 0))
                .andExpect(status().isOk());
        approve(null);
        var bulk = new SettlementCommands.BulkWriteOff(bd("50"), supplier, daysAgo(4), "Rounding after payment", ids);
        command(finance, WRITE_OFFS + "/bulk", bulk)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.documentType").value("SUPPLIER_WRITE_OFF_BATCH"));
        var batch =
                new BackdatingCommands.Request("SUPPLIER_WRITE_OFF_BATCH", null, daysAgo(4), "Rounding after payment");
        String grant = str(json(command(finance, REQUESTS, batch).andExpect(status().isOk())), "id");
        command(admin, REQUESTS + "/" + grant + "/approve", null).andExpect(status().isOk());
        command(finance, WRITE_OFFS + "/bulk", bulk)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.posted").value(2));
        assertThat(row("SELECT status FROM backdating_approvals WHERE id=?", grant))
                .containsEntry("status", "USED");
        assertThat(row(
                        "SELECT status FROM backdating_approvals WHERE tenant_id=? AND document_type='SUPPLIER_WRITE_OFF'",
                        t))
                .containsEntry("status", "APPROVED");
        assertThat(count("SELECT count(*) FROM backdating_approvals WHERE tenant_id=? AND status='USED'", t))
                .isEqualTo(1);
    }
}
