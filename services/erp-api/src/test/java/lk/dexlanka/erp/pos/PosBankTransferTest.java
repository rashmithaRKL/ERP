package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.banking.BankingCommands;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * V118 (MB-27d): a bank transfer taken at the till waits in POS_TRANSFER_CLEARING until finance verifies it against an
 * imported bank credit of the configured account (Dr bank / Cr clearing, the credit matched in Banking and used once),
 * rejects it or expires it (Dr loss / Cr clearing). Nobody decides a transfer they took; a cashier sees only their own;
 * another workspace sees nothing. A pending transfer is refunded whole or not at all, a decided one only in cash. The
 * daily reconciliation keeps the clearing account equal to the transfers still pending.
 */
class PosBankTransferTest extends PosTestSupport {
    private static final String CLEARING = "POS_TRANSFER_CLEARING";
    private static final String DAILY = "/api/accounting/reconciliation/daily";
    private static final BankingCommands.Mapping SIGNED =
            new BankingCommands.Mapping(1, "yyyy-MM-dd", 0, 1, 2, "SIGNED", 3, null, null, null, ".");

    String bank;
    LocalDate today;

    @BeforeEach
    void bankAccount() throws Exception {
        today = Store.today();
        String gl = str(row("SELECT id FROM gl_accounts WHERE tenant_id=? AND code='BANK'", t.id()), "id");
        bank = str(
                ok(
                        finance,
                        "/api/banking/accounts",
                        new BankingCommands.Account(
                                gl,
                                "Lanka Test Bank",
                                "1234 5678 9012",
                                today.minusDays(30).toString(),
                                bd("0"))),
                "id");
        lot(bottle, "500", "10", null);
    }

    Map<String, Object> enable(String tolerance, int window) throws Exception {
        return ok(
                finance,
                "/api/banking/pos-transfer-settings/" + methods.get("BANK_QR"),
                new PosTransferCommands.Settings(
                        true, bank, null, "Pay to Lanka Test Bank 1234", bd(tolerance), window, 7, null));
    }

    PosCommands.Tender transfer(BigDecimal amount, String reference) {
        return new PosCommands.Tender(methods.get("BANK_QR"), amount, reference, null, null);
    }

    /** Sells {@code bottles} bottles paid by bank transfer with this reference; returns the transfer row. */
    Map<String, Object> sellByTransfer(Actor a, String sessionId, String bottles, String reference) throws Exception {
        var sale = sale(
                sell(a, sessionId, cart(null, line(bottle, bottles)), total -> List.of(transfer(total, reference))));
        return row("SELECT * FROM pos_bank_transfers WHERE tenant_id=? AND sale_id=?", t.id(), sale.get("id"));
    }

    String credit(LocalDate date, String description, String reference, BigDecimal amount) throws Exception {
        var rows = new ArrayList<List<String>>();
        rows.add(List.of("Date", "Description", "Reference", "Amount"));
        rows.add(List.of(
                date.toString(),
                description,
                reference,
                amount.setScale(2, RoundingMode.HALF_UP).toPlainString()));
        ok(
                finance,
                "/api/banking/accounts/" + bank + "/imports",
                new BankingCommands.Import("statement.csv", SIGNED, rows, null, null, false));
        return str(
                row(
                        "SELECT id FROM bank_statement_lines WHERE tenant_id=? AND bank_account_id=? AND description=?",
                        t.id(),
                        bank,
                        description),
                "id");
    }

    String path(Map<String, Object> transfer, String action) {
        return "/api/banking/pos-transfers/" + transfer.get("id") + "/" + action;
    }

    List<Map<String, Object>> daily() throws Exception {
        return list(get(finance, DAILY), "sections").stream()
                .flatMap(section -> list(section, "lines").stream())
                .toList();
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> state(Actor a) throws Exception {
        return (Map<String, Object>) get(a, "/api/state?days=14").get("pos_transfers");
    }

    @Test
    void aTransferWaitsInClearingUntilFinanceVerifiesItAgainstOneBankCredit() throws Exception {
        var settings = enable("0", 3);
        assertThat(settings).containsEntry("account", CLEARING).containsEntry("settle_account", "BANK");
        assertThat(row(
                        "SELECT account,reference_required FROM pos_payment_methods WHERE tenant_id=? AND id=?",
                        t.id(),
                        methods.get("BANK_QR")))
                .containsEntry("account", CLEARING)
                .containsEntry("reference_required", true);

        String expected = "FC-" + today.format(DateTimeFormatter.ofPattern("yyMMdd")) + "-001";
        var offered = list(get(cashier, "/api/pos/bank-transfer-methods?sessionId=" + session), "items");
        assertThat(offered)
                .singleElement()
                .satisfies(m -> assertThat(m)
                        .containsEntry("suggested_reference", expected)
                        .containsEntry("bank_name", "Lanka Test Bank")
                        .containsEntry("account_last4", "9012"));

        var pending = sellByTransfer(cashier, session, "2", expected);
        BigDecimal amount = dec(pending.get("amount"));
        assertThat(pending).containsEntry("status", "PENDING").containsEntry("cashier_id", cashier.id());
        assertThat(str(pending, "number")).endsWith("-T1");
        assertThat(balance(CLEARING)).isEqualByComparingTo(amount);
        assertThat(balance("BANK")).isZero();
        assertThat(state(finance))
                .containsEntry("pending", 1)
                .containsEntry("awaiting_my_review", 1)
                .containsEntry("overdue", 0);
        assertThat(state(manager)).containsEntry("awaiting_my_review", 0);
        assertThat(list(get(cashier, "/api/pos/bank-transfers?status=PENDING"), "items"))
                .extracting(r -> r.get("id"))
                .containsExactly(pending.get("id"));

        String line = credit(today, "CEFT " + expected.toLowerCase() + " K PERERA", "", amount);
        String noise = credit(today, "Unrelated deposit", "", amount.add(bd("1")));
        var candidates = get(finance, path(pending, "candidates"));
        assertThat(list(candidates, "items"))
                .singleElement()
                .satisfies(c -> assertThat(c)
                        .containsEntry("id", line)
                        .containsEntry("reference_matched", true)
                        .containsEntry("score", 100));
        assertThat(noise).isNotEqualTo(line);

        var verify = new PosTransferCommands.Verify(line, null);
        post(cashier, path(pending, "verify"), verify).andExpect(status().isForbidden());
        post(manager, path(pending, "verify"), verify).andExpect(status().isForbidden());

        String key = id();
        var verified =
                json(command(finance, path(pending, "verify"), verify, key).andExpect(status().isOk()));
        assertThat(verified).containsEntry("status", "VERIFIED").containsEntry("statement_line_id", line);
        assertThat(json(command(finance, path(pending, "verify"), verify, key).andExpect(status().isOk())))
                .isEqualTo(verified);
        command(finance, path(pending, "verify"), new PosTransferCommands.Verify(noise, null), key)
                .andExpect(status().isConflict());
        post(finance, path(pending, "verify"), verify)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("already verified")));

        assertThat(balance(CLEARING)).isZero();
        assertThat(balance("BANK")).isEqualByComparingTo(amount);
        assertThat(row("SELECT match_id FROM bank_statement_lines WHERE tenant_id=? AND id=?", t.id(), line)
                        .get("match_id"))
                .isEqualTo(verified.get("match_id"));
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='POS_TRANSFER_VERIFIED' AND reference=?",
                        t.id(),
                        pending.get("number")))
                .isEqualTo(1);
        var detail = get(finance, "/api/pos/bank-transfers/" + pending.get("id"));
        assertThat(detail).containsEntry("status", "VERIFIED").containsEntry("may_decide", false);
        assertThat(list(detail, "journal")).extracting(j -> j.get("account")).containsExactly("BANK", CLEARING);

        // The credit is used once: not for another transfer of the same amount, not by a journal, not re-matched.
        var second = sellByTransfer(cashier, session, "2", "FC-SECOND-002");
        post(finance, path(second, "verify"), verify).andExpect(status().isConflict());
        update("UPDATE bank_statement_lines SET match_id=NULL WHERE tenant_id=? AND id=?", t.id(), line);
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_bank_transfers WHERE tenant_id=? AND statement_line_id=?",
                        t.id(),
                        line))
                .isEqualTo(1);
        post(finance, path(second, "verify"), verify)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("already verified " + pending.get("number"))));

        assertThat(daily())
                .filteredOn(l -> Boolean.TRUE.equals(l.get("flagged")))
                .extracting(l -> l.get("code"))
                .isEmpty();
        var check = daily().stream()
                .filter(l -> "POS_TRANSFERS_PENDING".equals(l.get("code")))
                .findFirst()
                .orElseThrow();
        assertThat(dec(check.get("source"))).isEqualByComparingTo(dec(second.get("amount")));
        assertThat(dec(check.get("ledger"))).isEqualByComparingTo(dec(second.get("amount")));
        trialBalanceBalances();
    }

    @Test
    void theAmountDateAndReferenceMustAgreeAndNobodyDecidesTheirOwnTransfer() throws Exception {
        enable("5.00", 2);
        var pending = sellByTransfer(cashier, session, "1", "FC-OWN-001");
        BigDecimal amount = dec(pending.get("amount"));

        String early = credit(today.minusDays(3), "Too early FC-OWN-001", "", amount);
        String far = credit(today, "Too far FC-OWN-001", "", amount.add(bd("5.01")));
        String bare = credit(today, "Transfer from K Perera", "", amount.subtract(bd("2.50")));
        assertThat(list(get(finance, path(pending, "candidates")), "items"))
                .extracting(c -> c.get("id"))
                .containsExactly(bare);
        post(finance, path(pending, "verify"), new PosTransferCommands.Verify(early, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("2-day window")));
        post(finance, path(pending, "verify"), new PosTransferCommands.Verify(far, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("tolerance")));
        post(finance, path(pending, "verify"), new PosTransferCommands.Verify(bare, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("add a note")));
        var verified = ok(
                finance,
                path(pending, "verify"),
                new PosTransferCommands.Verify(bare, "Customer showed the bank app; paid Rs. 2.50 short"));
        assertThat(dec(verified.get("difference"))).isEqualByComparingTo("-2.50");
        assertThat(verified).containsEntry("reference_matched", false);
        assertThat(balance("CASH_OVER_SHORT")).isEqualByComparingTo("2.50");
        assertThat(balance(CLEARING)).isZero();

        // ADMIN sells on a second register and may not verify or reject their own transfer; finance may.
        String second = str(ok(manager, "/api/pos/registers", registerCommand("BK", "BK", true)), "id");
        ok(manager, "/api/pos/registers/" + second + "/cashiers", new PosCommands.Cashiers(List.of(admin.id())));
        String adminSession = open(admin, second);
        var own = sale(sell(
                admin, adminSession, cart(null, line(bottle, "1")), total -> List.of(transfer(total, "BK-OWN-1"))));
        var ownTransfer =
                row("SELECT * FROM pos_bank_transfers WHERE tenant_id=? AND sale_id=?", t.id(), own.get("id"));
        String ownLine = credit(today, "Payment BK-OWN-1", "", dec(ownTransfer.get("amount")));
        post(admin, path(ownTransfer, "verify"), new PosTransferCommands.Verify(ownLine, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("you took this payment")));
        post(admin, path(ownTransfer, "reject"), new PosTransferCommands.Reject("Not received"))
                .andExpect(status().isConflict());
        assertThat(get(admin, "/api/pos/bank-transfers/" + ownTransfer.get("id")))
                .containsEntry("may_decide", false);
        ok(finance, path(ownTransfer, "verify"), new PosTransferCommands.Verify(ownLine, null));
        trialBalanceBalances();
    }

    @Test
    void rejectedExpiredAndRefundedTransfersLeaveTheClearingAccountWithOnlyWhatIsPending() throws Exception {
        enable("0", 3);
        var rejected = sellByTransfer(cashier, session, "1", "FC-REJ-001");
        var expired = sellByTransfer(cashier, session, "2", "FC-EXP-002");
        var refunded = sellByTransfer(cashier, session, "3", "FC-REF-003");
        var partly = sellByTransfer(cashier, session, "2", "FC-PRT-004");
        var stays = sellByTransfer(cashier, session, "4", "FC-STY-005");

        post(finance, path(rejected, "reject"), Map.of("reason", "")).andExpect(status().isBadRequest());
        ok(
                finance,
                path(rejected, "reject"),
                new PosTransferCommands.Reject("No credit; customer's app showed a failed payment"));
        assertThat(balance("CASH_OVER_SHORT")).isEqualByComparingTo(dec(rejected.get("amount")));

        withTriggersOff(j -> j.update(
                "UPDATE pos_bank_transfers SET expires_on=? WHERE tenant_id=? AND id=?",
                today.minusDays(1),
                t.id(),
                expired.get("id")));
        assertThat(list(get(finance, "/api/pos/bank-transfers?status=OVERDUE"), "items"))
                .extracting(r -> r.get("id"))
                .containsExactly(expired.get("id"));
        assertThat(state(finance)).containsEntry("overdue", 1);
        var expiry = ok(finance, "/api/banking/pos-transfers/expire", new PosTransferCommands.Expire(null));
        assertThat(expiry).containsEntry("expired", 1).containsEntry("skipped_own", 0);
        assertThat(str(row("SELECT status FROM pos_bank_transfers WHERE id=?", expired.get("id")), "status"))
                .isEqualTo("EXPIRED");

        // A post-void refunds the whole pending transfer; a partial refund to it is refused.
        var refundedSale = row("SELECT * FROM pos_sales WHERE id=?", refunded.get("sale_id"));
        String approval = grant(
                "VOID_SALE",
                str(refundedSale, "number"),
                dec(refundedSale.get("total_amount")).setScale(2, RoundingMode.HALF_UP));
        ok(
                cashier,
                "/api/pos/sales/" + refunded.get("sale_id") + "/void",
                new PosCommands.PostVoid(session, "Customer cancelled the transfer", approval));
        assertThat(str(row("SELECT status FROM pos_bank_transfers WHERE id=?", refunded.get("id")), "status"))
                .isEqualTo("REFUNDED");

        String saleLine = str(row("SELECT id FROM pos_sale_lines WHERE sale_id=?", partly.get("sale_id")), "id");
        var lines = List.of(new PosCommands.ReturnLine(saleLine, null, null, null, bd("1"), null, null));
        var quote = ok(
                cashier,
                "/api/pos/returns/quote",
                new PosCommands.ReturnQuote(session, str(partly, "sale_id"), null, lines));
        String returnApproval = null;
        if (Boolean.TRUE.equals(quote.get("approval_required"))) {
            @SuppressWarnings("unchecked")
            var requirement = (Map<String, Object>) quote.get("approval");
            returnApproval =
                    grant(str(requirement, "action"), str(requirement, "subject"), dec(requirement.get("amount")));
        }
        post(
                        cashier,
                        "/api/pos/returns",
                        new PosCommands.Return(
                                session,
                                str(partly, "sale_id"),
                                null,
                                "One bottle back",
                                returnApproval,
                                lines,
                                List.of(new PosCommands.Refund(
                                        methods.get("BANK_QR"), dec(quote.get("total_amount")), null))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("refund all of it")));

        // Turning verification off waits for the pending transfers.
        post(
                        finance,
                        "/api/banking/pos-transfer-settings/" + methods.get("BANK_QR"),
                        new PosTransferCommands.Settings(false, null, null, null, null, null, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(containsString("still await verification")));

        BigDecimal open = dec(partly.get("amount")).add(dec(stays.get("amount")));
        assertThat(balance(CLEARING)).isEqualByComparingTo(open);
        assertThat(state(finance)).containsEntry("pending", 2);
        var lines2 = daily();
        assertThat(lines2)
                .filteredOn(l -> Boolean.TRUE.equals(l.get("flagged")))
                .extracting(l -> l.get("code"))
                .isEmpty();
        assertThat(lines2)
                .filteredOn(l -> "POS_TRANSFERS_PENDING".equals(l.get("code")))
                .singleElement()
                .satisfies(l -> assertThat(dec(l.get("source"))).isEqualByComparingTo(open));
        trialBalanceBalances();
    }

    @Test
    void aCashierSeesOnlyTheirOwnTransfersAndAnotherWorkspaceSeesNone() throws Exception {
        enable("0", 3);
        var pending = sellByTransfer(cashier, session, "1", "FC-SCOPE-001");
        String line = credit(today, "FC-SCOPE-001", "", dec(pending.get("amount")));

        Actor otherCashier = createUser(t.id(), "CASHIER");
        query(otherCashier, "/api/pos/bank-transfers/" + pending.get("id")).andExpect(status().isNotFound());
        assertThat(list(get(otherCashier, "/api/pos/bank-transfers"), "items")).isEmpty();
        query(cashier, "/api/banking/pos-transfer-settings").andExpect(status().isForbidden());
        query(cashier, path(pending, "candidates")).andExpect(status().isForbidden());

        var other = createTenant("Other workspace");
        Actor outsider = createUser(other.id(), "FINANCE");
        query(outsider, "/api/pos/bank-transfers/" + pending.get("id")).andExpect(status().isNotFound());
        query(outsider, path(pending, "candidates")).andExpect(status().isNotFound());
        post(outsider, path(pending, "verify"), new PosTransferCommands.Verify(line, null))
                .andExpect(status().isNotFound());
        post(outsider, path(pending, "reject"), new PosTransferCommands.Reject("Not ours"))
                .andExpect(status().isNotFound());
        assertThat(list(get(outsider, "/api/pos/bank-transfers"), "items")).isEmpty();
        post(
                        outsider,
                        "/api/banking/pos-transfer-settings/" + methods.get("BANK_QR"),
                        new PosTransferCommands.Settings(true, bank, null, null, null, null, null, null))
                .andExpect(status().isNotFound());
        assertThat(str(row("SELECT status FROM pos_bank_transfers WHERE id=?", pending.get("id")), "status"))
                .isEqualTo("PENDING");
    }

    @Test
    void receiptsShowEachTransferTendersVerificationStatus() throws Exception {
        enable("0", 3);
        var receipt = sell(
                cart(null, line(bottle, "2")),
                total -> List.of(cash("10.00"), transfer(total.subtract(bd("10.00")), "FC-RCPT-001")));
        var sale = sale(receipt);
        assertThat(list(receipt, "tenders"))
                .extracting(r -> r.get("type"), r -> r.get("transfer_status"))
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("CASH", null),
                        org.assertj.core.groups.Tuple.tuple("BANK", "PENDING"));
        assertThat(list(get(cashier, "/api/pos/sales/" + sale.get("id")), "tenders"))
                .extracting(r -> r.get("transfer_status"))
                .containsExactlyInAnyOrder(null, "PENDING");

        var pending = row("SELECT * FROM pos_bank_transfers WHERE tenant_id=? AND sale_id=?", t.id(), sale.get("id"));
        String line = credit(today, "FC-RCPT-001 transfer", "", dec(pending.get("amount")));
        ok(finance, path(pending, "verify"), new PosTransferCommands.Verify(line, null));
        assertThat(list(
                        ok(cashier, "/api/pos/sales/" + sale.get("id") + "/reprint", new PosCommands.Reprint(null)),
                        "tenders"))
                .extracting(r -> r.get("transfer_status"))
                .containsExactlyInAnyOrder(null, "VERIFIED");
        assertThat(list(
                        ok(
                                cashier,
                                "/api/pos/sales/" + sale.get("id") + "/print",
                                new PosCommands.ReceiptPrint("PRINT", null)),
                        "tenders"))
                .extracting(r -> r.get("transfer_status"))
                .containsExactlyInAnyOrder(null, "VERIFIED");
    }
}
