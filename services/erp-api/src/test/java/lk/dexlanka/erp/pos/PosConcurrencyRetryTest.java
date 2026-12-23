package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.concurrency.Race.statuses;
import static lk.dexlanka.erp.concurrency.Race.times;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.concurrency.Books;
import lk.dexlanka.erp.concurrency.Race;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;

/**
 * MB-27g (section 15, scenarios 1 and 2): POS sale completion, returns and session open and close sent several times at
 * once over HTTP, with the same and with different {@code Idempotency-Key}s. A retried checkout or return records one
 * document with one entry and one stock movement, two tills cannot both sell the last unit, a sale line cannot be
 * returned twice over, and a register or session opens and closes once.
 */
class PosConcurrencyRetryTest extends PosTestSupport {
    PosCommands.Complete checkout(String sessionId, String quantity, BigDecimal total) {
        return new PosCommands.Complete(
                sessionId, cart(null, line(bottle, quantity)), List.of(card(total)), total, null, null);
    }

    /** A second register on the same warehouse with its own cashier and open session; returns the session id. */
    String secondTill(Actor cashier2) throws Exception {
        String other = str(ok(manager, "/api/pos/registers", registerCommand("BC", "BC", true)), "id");
        ok(manager, "/api/pos/registers/" + other + "/cashiers", new PosCommands.Cashiers(List.of(cashier2.id())));
        return open(cashier2, other);
    }

    PosCommands.CloseSession counted(String amount) {
        return new PosCommands.CloseSession(
                List.of(new PosCommands.Count(methods.get("CASH"), bd(amount), null)), null, null);
    }

    void booksAreClean() {
        trialBalanceBalances();
        Books.assertBalanced(s, t.id());
        assertThat(Books.repeated(s, "pos_sales", "number", t.id())).isZero();
        assertThat(Books.repeated(s, "pos_returns", "number", t.id())).isZero();
        assertThat(Books.repeated(s, "pos_sessions", "number", t.id())).isZero();
    }

    @Test
    void aCheckoutRetriedAfterATimeoutRecordsOneSale() throws Exception {
        String lot = lot(bottle, "50", "12", null);
        BigDecimal total = quote(cashier, cart(null, line(bottle, "2")));
        var before = Books.of(s, t.id());
        ok(cashier, "/api/pos/sales", checkout(session, "2", total));
        var once = Books.of(s, t.id()).since(before).postings();
        assertThat(once.entries()).isPositive();
        assertThat(once.stockMoves()).isEqualTo(1);

        // The till retries the same checkout three times at once: one sale, one receipt number, one stock issue.
        String key = id();
        var body = checkout(session, "2", total);
        before = Books.of(s, t.id());
        var replies = Race.together(s, t.id(), times(3, () -> command(cashier, "/api/pos/sales", body, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        assertThat(replies)
                .extracting(r -> sale(r.json(s)).get("number"))
                .containsOnly(sale(replies.getFirst().json(s)).get("number"));
        assertThat(Books.of(s, t.id()).since(before))
                .isEqualTo(new Books(once.entries(), once.lines(), once.debits(), once.stockMoves(), 1));
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(2);
        assertThat(onHand(lot)).isEqualByComparingTo("46");

        // The key cannot be reused for another cart.
        command(cashier, "/api/pos/sales", checkout(session, "3", quote(cashier, cart(null, line(bottle, "3")))), key)
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(2);
        booksAreClean();
    }

    @Test
    void twoTillsSellingTheLastUnitAtOnceSellItOnce() throws Exception {
        String lot = lot(bottle, "1", "12", null);
        var cashier2 = createUser(t.id(), "CASHIER");
        String session2 = secondTill(cashier2);
        BigDecimal total = quote(cashier, cart(null, line(bottle, "1")));

        var before = Books.of(s, t.id());
        var replies = Race.together(
                s,
                t.id(),
                () -> command(cashier, "/api/pos/sales", checkout(session, "1", total)),
                () -> command(cashier2, "/api/pos/sales", checkout(session2, "1", total)));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        var refused = replies.stream().filter(r -> !r.ok()).findFirst().orElseThrow();
        assertThat(refused.get(s, "detail"))
                .isEqualTo("Not enough stock of SKU FG-B at this register: 0 free, 1 needed");
        var posted = Books.of(s, t.id()).since(before);
        assertThat(posted.entries()).isEqualTo(1);
        assertThat(posted.stockMoves()).isEqualTo(1);
        assertThat(posted.idempotencyKeys()).isEqualTo(1);
        String saleId = str(sale(Race.successes(replies).getFirst().json(s)), "id");
        assertThat(count("SELECT COUNT(*) FROM pos_sale_tenders WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(decimal(
                        "SELECT amount FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=? AND type='CARD'",
                        t.id(),
                        saleId))
                .isEqualByComparingTo(total);
        assertThat(onHand(lot)).isZero();
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM stock_ledger WHERE tenant_id=? AND lot_id=? AND delta<0", t.id(), lot))
                .isEqualTo(1);
        booksAreClean();
    }

    @Test
    void aReturnRetriedOrRacedNeverGivesBackMoreThanWasSold() throws Exception {
        String lot = lot(bottle, "100", "12", null);
        var receipt = sell(cart(null, line(bottle, "10")), total -> List.of(card(total)));
        String saleId = str(sale(receipt), "id");
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        BigDecimal sixPaid = quote(cashier, cart(null, line(bottle, "6")));

        // Two returns of six of the ten, each approved by the manager, sent at once with their own keys: one fits.
        var first = approvedReturn(saleId, lineId, "6", sixPaid);
        var second = approvedReturn(saleId, lineId, "6", sixPaid);
        var before = Books.of(s, t.id());
        var replies = Race.together(
                s,
                t.id(),
                () -> command(cashier, "/api/pos/returns", first, id()),
                () -> command(cashier, "/api/pos/returns", second, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        var once = Books.of(s, t.id()).since(before).postings();
        assertThat(once.stockMoves()).isEqualTo(1);
        assertThat(onHand(lot)).isEqualByComparingTo("96");
        assertThat(decimal("SELECT returned_quantity FROM pos_sale_lines WHERE tenant_id=? AND id=?", t.id(), lineId))
                .isEqualByComparingTo("6");

        // The remaining four, retried three times at once with one key: one return, one refund entry.
        BigDecimal fourPaid = quote(cashier, cart(null, line(bottle, "4")));
        var rest = approvedReturn(saleId, lineId, "4", fourPaid);
        String key = id();
        before = Books.of(s, t.id());
        replies = Race.together(s, t.id(), times(3, () -> command(cashier, "/api/pos/returns", rest, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        var four = Books.of(s, t.id()).since(before);
        assertThat(four.entries()).isEqualTo(once.entries());
        assertThat(four.stockMoves()).isEqualTo(1);
        assertThat(four.idempotencyKeys()).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM pos_returns WHERE tenant_id=?", t.id()))
                .isEqualTo(2);
        assertThat(onHand(lot)).isEqualByComparingTo("100");
        assertThat(decimal("SELECT returned_quantity FROM pos_sale_lines WHERE tenant_id=? AND id=?", t.id(), lineId))
                .isEqualByComparingTo("10");
        booksAreClean();
    }

    /** A return of {@code quantity} of the sale line refunded to the card, with the approval its quote asks for. */
    PosCommands.Return approvedReturn(String saleId, String lineId, String quantity, BigDecimal refund)
            throws Exception {
        var lines = List.of(new PosCommands.ReturnLine(lineId, null, null, null, bd(quantity), null, null));
        var quote = ok(cashier, "/api/pos/returns/quote", new PosCommands.ReturnQuote(session, saleId, null, lines));
        assertThat(dec(quote.get("total_amount"))).isEqualByComparingTo(refund);
        String approval = null;
        if (Boolean.TRUE.equals(quote.get("approval_required"))) {
            @SuppressWarnings("unchecked")
            var requirement = (Map<String, Object>) quote.get("approval");
            approval = grant(str(requirement, "action"), str(requirement, "subject"), dec(requirement.get("amount")));
        }
        return new PosCommands.Return(
                session,
                saleId,
                null,
                "Customer changed their mind",
                approval,
                lines,
                List.of(new PosCommands.Refund(methods.get("CARD"), refund, null)));
    }

    @Test
    void aSessionOpensAndClosesOnceUnderRetriesAndRaces() throws Exception {
        // The fixture's session closes once: two closes at once with their own keys, one close entry.
        var before = Books.of(s, t.id());
        var replies = Race.together(
                s,
                t.id(),
                () -> command(cashier, "/api/pos/sessions/" + session + "/close", counted("5000"), id()),
                () -> command(cashier, "/api/pos/sessions/" + session + "/close", counted("5000"), id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        var closeOnce = Books.of(s, t.id()).since(before).postings();
        assertThat(closeOnce.entries()).isPositive();
        assertThat(str(row("SELECT status FROM pos_sessions WHERE tenant_id=? AND id=?", t.id(), session), "status"))
                .isEqualTo("CLOSED");
        assertThat(balance("POS_CASH")).isZero();

        // Opening the register again, retried three times at once with one key: one session, one float entry.
        String key = id();
        var openBody = new PosCommands.OpenSession(register, bd("5000.00"), null);
        before = Books.of(s, t.id());
        replies = Race.together(s, t.id(), times(3, () -> command(cashier, "/api/pos/sessions", openBody, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        assertThat(replies)
                .extracting(r -> r.get(s, "id"))
                .containsOnly(replies.getFirst().get(s, "id"));
        var openOnce = Books.of(s, t.id()).since(before);
        assertThat(openOnce.idempotencyKeys()).isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_sessions WHERE tenant_id=? AND register_id=? AND status='OPEN'",
                        t.id(),
                        register))
                .isEqualTo(1);
        assertThat(balance("POS_CASH")).isEqualByComparingTo("5000.00");
        String reopened = str(replies.getFirst().json(s), "id");

        // That session's close, retried three times at once with one key: the same postings as the close above.
        String closeKey = id();
        before = Books.of(s, t.id());
        replies = Race.together(
                s,
                t.id(),
                times(
                        3,
                        () -> command(cashier, "/api/pos/sessions/" + reopened + "/close", counted("5000"), closeKey)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        assertThat(Books.of(s, t.id()).since(before))
                .isEqualTo(new Books(
                        closeOnce.entries(), closeOnce.lines(), closeOnce.debits(), closeOnce.stockMoves(), 1));
        assertThat(balance("POS_CASH")).isZero();
        assertThat(count("SELECT COUNT(*) FROM pos_sessions WHERE tenant_id=? AND status='OPEN'", t.id()))
                .isZero();
        booksAreClean();
    }
}
