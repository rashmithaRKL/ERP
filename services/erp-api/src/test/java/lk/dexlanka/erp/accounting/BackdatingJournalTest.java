package lk.dexlanka.erp.accounting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lk.dexlanka.erp.backdating.BackdatingCommands;
import org.junit.jupiter.api.Test;

class BackdatingJournalTest extends AccountingTestSupport {
    @Test
    void independentDocumentApprovalIsRecordedAndClosedPeriodWinsOnReversal() throws Exception {
        var date = today.minusDays(2);
        command(admin, "/api/backdating/settings", new BackdatingCommands.Settings(true, 0))
                .andExpect(status().isOk());
        String journal = posted(date, dr("CASH", "100"), cr("BANK", "100"));
        assertThat(row("SELECT * FROM backdating_approvals WHERE tenant_id=?", t))
                .containsEntry("source", "DOCUMENT_APPROVAL")
                .containsEntry("status", "USED")
                .containsEntry("requested_by", finance.id())
                .containsEntry("approved_by", finance2.id())
                .containsEntry("used_by", finance2.id())
                .containsEntry("subject_id", journal);
        String entry = entryOf(journal);
        String path = "/api/accounting/entries/" + entry + "/reverse";
        var reverse = new AccountingCommands.Reverse(date.toString(), "Wrong cash account");
        command(finance, path, reverse)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.documentType").value("JOURNAL_REVERSAL"));
        var request = new BackdatingCommands.Request("JOURNAL_REVERSAL", entry, date.toString(), "Wrong cash account");
        String id =
                str(json(command(finance, "/api/backdating/requests", request).andExpect(status().isOk())), "id");
        command(admin, "/api/backdating/requests/" + id + "/approve", null).andExpect(status().isOk());
        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?,true)", t, date);
        command(finance, path, reverse)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("The financial period covering " + date + " is closed"));
        assertThat(row("SELECT status FROM backdating_approvals WHERE id=?", id))
                .containsEntry("status", "APPROVED");
    }
}
