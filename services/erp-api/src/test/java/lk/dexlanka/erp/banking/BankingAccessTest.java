package lk.dexlanka.erp.banking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * V80 access: FINANCE and ADMIN only (reopen ADMIN only), tenant isolation, the {@code banking} state key and its
 * attention data, the FINANCE plan module, read-only workspaces (reads allowed, writes refused) and warehouse-scoped
 * accounts (never reach banking).
 */
class BankingAccessTest extends BankingTestSupport {

    @Test
    void onlyFinanceAndAdminReadOrWrite() throws Exception {
        String account = register("0");
        var sales = createUser(t, "SALES");
        var viewer = createUser(t, "VIEWER");
        var warehouse = createUser(t, "WAREHOUSE");
        for (var who : List.of(planner, sales, viewer, warehouse)) {
            query(who, BANKING + "/accounts").andExpect(status().isForbidden());
            query(who, BANKING + "/accounts/" + account + "/statement-lines").andExpect(status().isForbidden());
            command(
                            who,
                            BANKING + "/accounts/" + account + "/imports",
                            statement(signed(false), csv(today + ";X;;1.00")))
                    .andExpect(status().isForbidden());
        }
        query(admin, BANKING + "/accounts").andExpect(status().isOk());
        query(finance2, BANKING + "/accounts/" + account).andExpect(status().isOk());
        command(admin, BANKING + "/accounts/" + account + "/imports", statement(signed(false), csv(today + ";X;;1.00")))
                .andExpect(status().isOk());
    }

    @Test
    void anotherWorkspaceSeesNothing() throws Exception {
        String account = register("0");
        String ledger = bankLine(today.minusDays(2), "10.00", "RCT-X1");
        importRows(account, today.minusDays(2) + ";Deposit;RCT-X1;10.00");
        String line = statementLine(account, "Deposit");
        var other = createTenant("Other bank fixture");
        var stranger = createUser(other.id(), "FINANCE");
        var strangerAdmin = createUser(other.id(), "ADMIN");
        query(stranger, BANKING + "/accounts/" + account).andExpect(status().isNotFound());
        query(stranger, BANKING + "/accounts/" + account + "/statement-lines").andExpect(status().isNotFound());
        query(stranger, BANKING + "/accounts/" + account + "/suggestions").andExpect(status().isNotFound());
        command(stranger, BANKING + "/accounts/" + account + "/matches", group(List.of(line), List.of(ledger)))
                .andExpect(status().isNotFound());
        command(
                        stranger,
                        BANKING + "/statement-lines/" + line + "/journal",
                        new BankingCommands.LineJournal("INTEREST", null, null, null))
                .andExpect(status().isNotFound());
        assertThat((List<?>) get(strangerAdmin, BANKING + "/accounts").get("items"))
                .isEmpty();
        // Nor can it register this workspace's ledger account.
        command(
                        stranger,
                        BANKING + "/accounts",
                        new BankingCommands.Account(
                                bankAccountGl(), "Mine", "9999", opening.toString(), BigDecimal.ZERO))
                .andExpect(status().isNotFound());
        assertThat(count("SELECT COUNT(*) FROM bank_matches WHERE tenant_id=?", t))
                .isZero();
    }

    @Test
    void theStateKeyFlagsStaleAccountsAndUnmatchedLines() throws Exception {
        opening = today.minusDays(40);
        String account = register("0");
        importRows(account, today.minusDays(3) + ";Fee;;-5.00", today.minusDays(2) + ";Fee 2;;-6.00");
        query(finance, "/api/state?days=14")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.banking.accounts").value(1))
                .andExpect(jsonPath("$.banking.stale_count").value(1))
                .andExpect(jsonPath("$.banking.stale[0].id").value(account))
                .andExpect(jsonPath("$.banking.stale[0].days").value(40))
                .andExpect(jsonPath("$.banking.unmatched_lines").value(2))
                .andExpect(jsonPath("$.banking.unmatched[0].unmatched").value(2));
        query(admin, "/api/state?days=14")
                .andExpect(jsonPath("$.banking.stale_days").value(35));
        query(planner, "/api/state?days=14").andExpect(jsonPath("$.banking").doesNotExist());

        // A plan without the FINANCE module: routes answer MODULE_NOT_ENTITLED, the state key is left out.
        plan("ARRAY['SALES_PROCUREMENT']", false);
        query(finance, BANKING + "/accounts")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
        query(admin, "/api/state?days=14").andExpect(jsonPath("$.banking").doesNotExist());
    }

    @Test
    void aReadOnlyWorkspaceStillReadsButDoesNotWrite() throws Exception {
        String account = register("0");
        plan("ARRAY['FINANCE']", true);
        var body = statement(signed(false), csv(today + ";X;;1.00"));
        query(finance, BANKING + "/accounts").andExpect(status().isOk());
        command(finance, BANKING + "/accounts/" + account + "/imports", body)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_EXPIRED"));
    }

    /** The import preview stores nothing, so an ended trial may still validate a statement; the import stays refused. */
    @Test
    void anEndedTrialStillPreviewsAStatementImportButCannotImportIt() throws Exception {
        String account = register("0");
        plan("ARRAY['FINANCE']", true);
        var body = statement(signed(false), csv(today + ";Fee;;-5.00"));
        command(finance, BANKING + "/accounts/" + account + "/imports/preview", body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0].status").value("IMPORT"));
        command(finance, BANKING + "/accounts/" + account + "/imports", body)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_EXPIRED"));
        assertThat(count("SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id=?", t))
                .isZero();
        // Another write route of the same page is still refused in the ended trial.
        command(finance, BANKING + "/accounts/" + account + "/reconciliations", null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_EXPIRED"));
    }

    /** The preview exemption only skips the read-only check: a plan without FINANCE still refuses it. */
    @Test
    void thePreviewStaysRefusedWhenThePlanLacksFinance() throws Exception {
        String account = register("0");
        plan("ARRAY['SALES_PROCUREMENT']", true);
        command(
                        finance,
                        BANKING + "/accounts/" + account + "/imports/preview",
                        statement(signed(false), csv(today + ";Fee;;-5.00")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
    }

    @Test
    void warehouseScopedAccountsNeverReachBanking() throws Exception {
        register("0");
        update("UPDATE users SET warehouse_scoped=true WHERE tenant_id=? AND id=?", t, finance2.id());
        update(
                "INSERT INTO user_warehouse_grants(tenant_id,user_id,warehouse_id) VALUES(?,?,?)",
                t,
                finance2.id(),
                tenant.rawWarehouse());
        query(finance2, BANKING + "/accounts")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WAREHOUSE_SCOPE_REQUIRED"));
        command(finance2, BANKING + "/accounts/x/imports/preview", statement(signed(false), csv(today + ";X;;1.00")))
                .andExpect(status().isForbidden());
    }

    /** Puts the workspace on a plan with these modules; {@code ended} = a trial that ended today (read-only). */
    private void plan(String modules, boolean ended) {
        String plan = "plan-" + id();
        update(
                "INSERT INTO subscription_plans(id,code,name,modules) VALUES(?,?,'Test plan'," + modules + "::text[])",
                plan,
                "BNK_" + id().substring(0, 8).toUpperCase(Locale.ROOT));
        update(
                "INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,trial_ends_on,reason)"
                        + " VALUES(?,?,?,platform_business_date(),"
                        + (ended ? "platform_business_date()" : "NULL")
                        + ",'Test plan')",
                id(),
                t,
                plan);
    }
}
