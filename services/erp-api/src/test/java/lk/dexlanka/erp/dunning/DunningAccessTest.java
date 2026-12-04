package lk.dexlanka.erp.dunning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.receivables.ReceivablesCommands;
import org.junit.jupiter.api.Test;

/**
 * V47: credit holds (placed by a hold level, lifted with a reason), letter rendering without placeholder injection, the
 * CSV export, the role matrix, the FINANCE module entitlement, cross-tenant denial and the {@code dunning} state key.
 */
class DunningAccessTest extends DunningFixture {

    /** A Final-notice customer issued today; returns {customer, invoice, run, letter, hold}. */
    Map<String, String> heldCustomer() {
        testLevels();
        String c = customer("Held customer");
        String invoice = overdue(c, 46, "5000");
        var run = issue(finance, today, c);
        String letter =
                String.valueOf(row("SELECT id FROM dunning_letters WHERE tenant_id=? AND run_id=?", t, run.get("id"))
                        .get("id"));
        var holds = rows("SELECT id FROM dunning_holds WHERE tenant_id=? AND customer_id=?", t, c);
        return Map.of(
                "customer", c,
                "invoice", invoice,
                "run", String.valueOf(run.get("id")),
                "letter", letter,
                "hold", holds.isEmpty() ? "" : String.valueOf(holds.getFirst().get("id")));
    }

    @Test
    void aHoldLevelPlacesACreditHoldThatFinanceLiftsWithAReason() throws Exception {
        var x = heldCustomer();
        String c = x.get("customer");
        assertThat(x.get("hold")).isNotBlank();
        assertThat(row("SELECT holds_placed FROM dunning_runs WHERE tenant_id=? AND id=?", t, x.get("run")))
                .containsEntry("holds_placed", 1);
        assertThat(row("SELECT hold_placed FROM dunning_letters WHERE tenant_id=? AND id=?", t, x.get("letter")))
                .containsEntry("hold_placed", true);
        assertThat(s.db().queryForObject("SELECT customer_dunning_hold(?,?)", Boolean.class, t, c))
                .isTrue();
        query(salesRep, "/api/dunning/customers/" + c + "/hold")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dunning_hold").value(true))
                .andExpect(jsonPath("$.hold.level_name").value("Final"));
        query(finance, "/api/state?days=14")
                .andExpect(jsonPath("$.dunning.active_holds").value(1))
                .andExpect(jsonPath("$.dunning.holds_clearable").value(0))
                .andExpect(jsonPath("$.dunning.holds[0].customer_id").value(c));
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='DUNNING_HOLD_PLACED'", t))
                .isEqualTo(1);

        String lift = "/api/dunning/holds/" + x.get("hold") + "/lift";
        command(salesRep, lift, new DunningCommands.Reason("Paid in full today"))
                .andExpect(status().isForbidden());
        command(finance, lift, new DunningCommands.Reason("Paid")).andExpect(status().isBadRequest());
        command(finance, lift, new DunningCommands.Reason("Customer paid by bank transfer"), "lift-key-1")
                .andExpect(status().isOk());
        command(finance, lift, new DunningCommands.Reason("Customer paid by bank transfer"), "lift-key-1")
                .andExpect(status().isOk());
        command(finance, lift, new DunningCommands.Reason("Lifted a second time"))
                .andExpect(status().isConflict());
        query(salesRep, "/api/dunning/customers/" + c + "/hold")
                .andExpect(jsonPath("$.dunning_hold").value(false));
        assertThat(s.db().queryForObject("SELECT customer_dunning_hold(?,?)", Boolean.class, t, c))
                .isFalse();
        assertThat(list(json(query(salesRep, "/api/dunning/holds")), "items")).isEmpty();
        assertThat(list(json(query(salesRep, "/api/dunning/holds?status=all")), "items"))
                .singleElement()
                .satisfies(h -> assertThat(h).containsEntry("lift_reason", "Customer paid by bank transfer"));
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='DUNNING_HOLD_LIFTED'", t))
                .isEqualTo(1);
        assertThatThrownBy(() -> update("UPDATE dunning_holds SET level_name='x' WHERE tenant_id=?", t))
                .hasMessageContaining("immutable");
        // Lifting does not make the level new again: no second Final letter, no second hold.
        assertThat(proposal(c)).isNull();
    }

    @Test
    void lettersFillPlaceholdersOnceAndKeepCustomerTextLiteral() throws Exception {
        update("UPDATE tenants SET name='Dex <b>Plastics</b>' WHERE id=?", t);
        dunning.saveLevels(
                finance,
                new DunningCommands.Levels(List.of(new DunningCommands.Level(
                        null,
                        "Reminder",
                        7,
                        bd("0"),
                        "{{level}}: {{customer}} owes {{total}}",
                        "To {{customer}} from {{company}} on {{date}}\n{{invoices}}\nTotal {{ total }}; oldest due"
                                + " {{oldest_due}}, {{days_overdue}} days overdue.",
                        false))),
                id());
        String c = customer("Acme <script>alert(1)</script> {{total}} & Sons");
        var due = today.minusDays(9);
        String invoice = String.valueOf(invoices.create(
                        finance,
                        new ReceivablesCommands.Invoice(
                                c,
                                due.toString(),
                                due.toString(),
                                "{{company}}",
                                "",
                                List.of(new ReceivablesCommands.InvoiceLine(
                                        null, "Moulds", bd("1"), "ea", bd("5000"), null, null, null))),
                        id())
                .get("id"));
        invoices.post(finance, invoice, id());
        String number =
                String.valueOf(row("SELECT number FROM customer_invoices WHERE tenant_id=? AND id=?", t, invoice)
                        .get("number"));
        var run = issue(finance, today, c);

        var letters = json(query(salesRep, "/api/dunning/runs/" + run.get("id") + "/letters")
                .andExpect(status().isOk()));
        var letter = list(letters, "letters").getFirst();
        String name = "Acme <script>alert(1)</script> {{total}} & Sons";
        String day = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
                .format(due);
        assertThat(letter.get("subject")).isEqualTo("Reminder: " + name + " owes Rs. 5,900.00");
        assertThat(String.valueOf(letter.get("body")))
                .startsWith("To " + name + " from Dex <b>Plastics</b> on "
                        + java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
                                .format(today))
                .contains("- " + number + " of " + day + ", due " + day + ", 9 days overdue: Rs. 5,900.00"
                        + " (your reference {{company}})")
                .contains("Total Rs. 5,900.00; oldest due " + day + ", 9 days overdue.");
        assertThat(list(letter, "lines"))
                .singleElement()
                .satisfies(l -> assertThat(l)
                        .containsEntry("invoice_number", number)
                        .containsEntry("days_overdue", 9)
                        .containsEntry("level_no", 1));
        assertThat(cast(letters.get("company"))).containsEntry("name", "Dex <b>Plastics</b>");
        query(salesRep, "/api/dunning/letters/" + letter.get("id"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.letter.customer").value(name))
                .andExpect(jsonPath("$.letter.lines[0].invoice_id").value(invoice));

        // The renderer itself: one pass, unknown placeholders stay, values never re-scanned.
        assertThat(DunningRules.render(
                        "{{customer}} {{ TOTAL }} {{other}}", Map.of("customer", "{{total}}", "total", "Rs. 1.00")))
                .isEqualTo("{{total}} Rs. 1.00 {{other}}");
        assertThat(DunningRules.unknownPlaceholders("{{customer}} {{fee}} {{interest}}"))
                .containsExactly("fee", "interest");
    }

    @Test
    void theRunExportsAsCsvWithFormulaTextNeutralized() throws Exception {
        testLevels();
        String c = customer("=HYPERLINK(\"http://example.test\")");
        overdue(c, 12, "1000");
        var run = issue(finance, today, c);
        query(salesRep, "/api/dunning/runs/" + run.get("id") + "/export")
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andExpect(content().string(containsString("Customer,Email,Level,Level name,Invoice")))
                .andExpect(content().string(containsString("\"'=HYPERLINK(\"\"http://example.test\"\")\"")))
                .andExpect(content().string(containsString(",1,\"Reminder\",")))
                .andExpect(content().string(containsString(",12,1180.00,1180.00,No")));
    }

    @Test
    void financeAndAdminActSalesReadsOtherRolesAreRefused() throws Exception {
        var x = heldCustomer();
        String run = "/api/dunning/runs/" + x.get("run");
        for (String path : List.of(
                "/api/dunning/levels",
                "/api/dunning/runs",
                run,
                run + "/letters",
                run + "/export",
                "/api/dunning/letters/" + x.get("letter"),
                "/api/dunning/customers/" + x.get("customer"),
                "/api/dunning/customers/" + x.get("customer") + "/hold",
                "/api/dunning/blocks",
                "/api/dunning/disputes",
                "/api/dunning/holds")) {
            query(salesRep, path).andExpect(status().isOk());
            query(finance, path).andExpect(status().isOk());
            query(admin, path).andExpect(status().isOk());
            query(planner, path).andExpect(status().isForbidden());
            query(viewer, path).andExpect(status().isForbidden());
        }
        query(salesRep, "/api/dunning/preview").andExpect(status().isForbidden());
        query(admin, "/api/dunning/preview").andExpect(status().isOk());
        query(finance, "/api/dunning/preview?asOf=not-a-date").andExpect(status().isBadRequest());
        String c = customer("Another customer");
        String invoice = overdue(c, 30, "5000");
        command(salesRep, "/api/dunning/runs", new DunningCommands.Issue(today.toString(), List.of(c), null))
                .andExpect(status().isForbidden());
        command(planner, "/api/dunning/blocks", new DunningCommands.Block(c, "Payment plan agreed", today.toString()))
                .andExpect(status().isForbidden());
        command(salesRep, "/api/dunning/disputes", new DunningCommands.Dispute(invoice, "Price not agreed"))
                .andExpect(status().isForbidden());
        command(finance, "/api/dunning/runs", new DunningCommands.Issue(today.toString(), List.of(), null))
                .andExpect(status().isBadRequest());
        command(finance, "/api/dunning/runs", new DunningCommands.Issue(today.toString(), List.of(c, c), null))
                .andExpect(status().isConflict());
        command(admin, "/api/dunning/runs", new DunningCommands.Issue(today.toString(), List.of(c), null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.letter_count").value(1));
        // Nothing was written by the refused commands.
        assertThat(count("SELECT COUNT(*) FROM dunning_blocks WHERE tenant_id=?", t))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM dunning_disputes WHERE tenant_id=?", t))
                .isZero();
    }

    @Test
    void anotherTenantsRecordsAreNotFound() throws Exception {
        var x = heldCustomer();
        var other = createTenant("Other dunning tenant");
        Actor stranger = createUser(other.id(), "FINANCE");
        String run = "/api/dunning/runs/" + x.get("run");
        for (String path : List.of(
                run,
                run + "/letters",
                run + "/export",
                "/api/dunning/letters/" + x.get("letter"),
                "/api/dunning/customers/" + x.get("customer"),
                "/api/dunning/customers/" + x.get("customer") + "/hold"))
            query(stranger, path).andExpect(status().isNotFound());
        assertThat(list(json(query(stranger, "/api/dunning/runs")), "items")).isEmpty();
        assertThat(list(json(query(stranger, "/api/dunning/holds?status=all")), "items"))
                .isEmpty();
        command(
                        stranger,
                        "/api/dunning/runs",
                        new DunningCommands.Issue(today.toString(), List.of(x.get("customer")), null))
                .andExpect(status().isNotFound());
        command(
                        stranger,
                        "/api/dunning/holds/" + x.get("hold") + "/lift",
                        new DunningCommands.Reason("Not ours at all"))
                .andExpect(status().isNotFound());
        command(stranger, "/api/dunning/disputes", new DunningCommands.Dispute(x.get("invoice"), "Not our invoice"))
                .andExpect(status().isNotFound());
        command(
                        stranger,
                        "/api/dunning/blocks",
                        new DunningCommands.Block(x.get("customer"), "Not our customer", today.toString()))
                .andExpect(status().isNotFound());
        assertThat(s.db().queryForObject("SELECT customer_dunning_hold(?,?)", Boolean.class, t, x.get("customer")))
                .isTrue();
    }

    @Test
    void theStateKeyIsForFinanceAndAdminAndFollowsTheFinanceModule() throws Exception {
        testLevels();
        String due = customer("Due customer");
        overdue(due, 22, "5000");
        query(finance, "/api/state?days=14")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dunning.due_customers").value(1))
                .andExpect(jsonPath("$.dunning.due[0].customer_id").value(due))
                .andExpect(jsonPath("$.dunning.due[0].level_no").value(2))
                .andExpect(jsonPath("$.dunning.last_run").isEmpty())
                .andExpect(jsonPath("$.dunning.active_holds").value(0));
        issue(finance, today, due);
        query(admin, "/api/state?days=14")
                .andExpect(jsonPath("$.dunning.due_customers").value(0))
                .andExpect(jsonPath("$.dunning.last_run_date").value(today.toString()));
        query(salesRep, "/api/state?days=14").andExpect(jsonPath("$.dunning").doesNotExist());
        query(planner, "/api/state?days=14").andExpect(jsonPath("$.dunning").doesNotExist());

        // A plan without the FINANCE module: the routes answer MODULE_NOT_ENTITLED and the state key is left out.
        String plan = "plan-" + id();
        update(
                "INSERT INTO subscription_plans(id,code,name,modules) VALUES(?,?,'Sales only',ARRAY['SALES_PROCUREMENT']::text[])",
                plan,
                "DUN_" + id().substring(0, 8).toUpperCase(Locale.ROOT));
        update("""
                INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,reason)
                VALUES(?,?,?,platform_business_date(),'Sales plan')""", id(), t, plan);
        query(finance, "/api/dunning/runs")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
        command(admin, "/api/dunning/blocks", new DunningCommands.Block(due, "Payment plan agreed", today.toString()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
        query(admin, "/api/state?days=14")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dunning").doesNotExist());
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> cast(Object value) {
        return (Map<String, Object>) value;
    }
}
