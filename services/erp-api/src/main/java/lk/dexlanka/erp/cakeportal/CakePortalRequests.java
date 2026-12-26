package lk.dexlanka.erp.cakeportal;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.banking.BankingCommands;
import lk.dexlanka.erp.banking.MatchingService;
import lk.dexlanka.erp.notifications.Addresses;
import lk.dexlanka.erp.payments.PaymentIntents;
import lk.dexlanka.erp.payments.PortalDeposits;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.OnlineCakeOrders;
import lk.dexlanka.erp.receivables.OnlineReceipts;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V131 Point of sale → Online cakes: the requests customers sent from the shop's order page. The shop manager (SALES,
 * the owner as ADMIN) accepts a request (its deposit becomes payable), declines it with a reason, or proposes a new
 * price or pickup date that the customer accepts or turns down on the status page. Finance verifies a deposit paid by
 * bank transfer against a bank statement credit, with the V118 rules (same account, unmatched credit, date window,
 * amount tolerance, the request number as reference or a note). A PayHere deposit is confirmed by its notification
 * ({@link #confirm}, the payments' {@link PortalDeposits} hook). Either way the request becomes a normal cake order
 * (pos_pickup_orders) holding the deposit as its advance: the receipt is Dr bank or ONLINE_PAYMENT_CLEARING / Cr
 * CUSTOMER_ADVANCES, the same as every cake-order deposit.
 */
@Service
public class CakePortalRequests implements PortalDeposits {
    static final String[] EDITORS = CakePortalSetup.EDITORS;
    static final String[] READERS = CakePortalSetup.READERS;
    static final String REVIEWER = "FINANCE";
    static final Set<String> OPEN = Set.of("REQUESTED", "CHANGE_PROPOSED", "AWAITING_DEPOSIT");
    static final Set<String> STATUSES =
            Set.of("REQUESTED", "CHANGE_PROPOSED", "AWAITING_DEPOSIT", "CONFIRMED", "DECLINED", "CANCELLED", "EXPIRED");
    /** An open request whose pickup time has passed is shown as EXPIRED (nothing is written). */
    static final String EFFECTIVE = "(CASE WHEN r.status IN ('REQUESTED','CHANGE_PROPOSED','AWAITING_DEPOSIT')"
            + " AND GREATEST(r.pickup_at,COALESCE(r.proposed_pickup_at,r.pickup_at))"
            + "<=(clock_timestamp() AT TIME ZONE 'Asia/Colombo') THEN 'EXPIRED' ELSE r.status END)";

    private final Store s;
    private final CakePortalSetup setup;
    private final CakePortalLinks links;
    private final OnlineCakeOrders orders;
    private final PaymentIntents intents;
    private final MatchingService matching;

    CakePortalRequests(
            Store s,
            CakePortalSetup setup,
            CakePortalLinks links,
            OnlineCakeOrders orders,
            PaymentIntents intents,
            MatchingService matching) {
        this.s = s;
        this.setup = setup;
        this.links = links;
        this.orders = orders;
        this.intents = intents;
        this.matching = matching;
    }

    // ------------------------------------------------------------------ reads

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> list(Actor a, String status, String q, String after, int limit) {
        a.allow(READERS);
        require(limit >= 1 && limit <= 100, "Choose a page size between 1 and 100");
        require(status == null || status.isBlank() || STATUSES.contains(status), "Unknown status " + status);
        var sql = new StringBuilder("SELECT * FROM (SELECT r.id,r.number," + EFFECTIVE + """
                 AS status,r.product_name,r.customer_name,r.customer_phone,
                       TO_CHAR(r.pickup_at,'YYYY-MM-DD"T"HH24:MI') AS pickup_at,
                       TO_CHAR(r.proposed_pickup_at,'YYYY-MM-DD"T"HH24:MI') AS proposed_pickup_at,
                       r.price,r.proposed_price,r.deposit_amount,r.created_at,r.transfer_reported_at,r.paid_via,
                       p.number AS order_number,
                       (SELECT COUNT(*) FROM cake_portal_photos ph WHERE ph.tenant_id=r.tenant_id AND ph.request_id=r.id)
                           AS photos
                FROM cake_portal_requests r
                LEFT JOIN pos_pickup_orders p ON p.tenant_id=r.tenant_id AND p.id=r.pickup_id
                WHERE r.tenant_id=?""");
        var args = new ArrayList<Object>();
        args.add(a.tenant());
        if (q != null && !q.isBlank()) {
            sql.append(" AND (r.number ILIKE ? OR r.customer_name ILIKE ? OR r.customer_phone LIKE ?)");
            String like = "%" + q.strip().replace("%", "").replace("_", "") + "%";
            args.add(like);
            args.add(like);
            args.add("%" + q.replaceAll("[^0-9]", "") + "%");
        }
        if (after != null && !after.isBlank()) {
            sql.append(" AND (r.created_at,r.id)<(SELECT x.created_at,x.id FROM cake_portal_requests x"
                    + " WHERE x.tenant_id=? AND x.id=?)");
            args.add(a.tenant());
            args.add(after);
        }
        sql.append(") t");
        if (status != null && !status.isBlank()) {
            sql.append(" WHERE t.status=?");
            args.add(status);
        }
        sql.append(" ORDER BY t.created_at DESC,t.id DESC LIMIT ?");
        args.add(limit + 1);
        var rows = s.list(sql.toString(), args.toArray());
        var items = rows.subList(0, Math.min(limit, rows.size()));
        var counts = new LinkedHashMap<String, Object>();
        for (var r : s.list(
                "SELECT " + EFFECTIVE
                        + " AS status,COUNT(*) AS n FROM cake_portal_requests r WHERE r.tenant_id=? GROUP BY 1",
                a.tenant())) counts.put(str(r, "status"), ((Number) r.get("n")).longValue());
        return Map.of(
                "items", items, "next", rows.size() > limit ? items.getLast().get("id") : "", "counts", counts);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> detail(Actor a, String id) {
        a.allow(READERS);
        var r = s.one(
                "SELECT r.*," + EFFECTIVE + " AS effective_status,"
                        + "TO_CHAR(r.pickup_at,'YYYY-MM-DD\"T\"HH24:MI') AS pickup_local,"
                        + "TO_CHAR(r.proposed_pickup_at,'YYYY-MM-DD\"T\"HH24:MI') AS proposed_local"
                        + " FROM cake_portal_requests r WHERE r.tenant_id=? AND r.id=?",
                a.tenant(),
                id);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("number", r.get("number"));
        out.put("status", r.get("effective_status"));
        out.put("product_name", r.get("product_name"));
        out.put("product_code", r.get("product_code"));
        out.put("selection", setup.parse(r.get("selection").toString()));
        out.put("message", r.get("message"));
        out.put("notes", r.get("notes"));
        out.put("pickup_at", r.get("pickup_local"));
        out.put("customer_name", r.get("customer_name"));
        out.put("customer_phone", r.get("customer_phone"));
        out.put("customer_email", r.get("customer_email"));
        out.put("language", r.get("language"));
        out.put("quoted_total", r.get("quoted_total"));
        out.put("price", r.get("price"));
        out.put("deposit_amount", r.get("deposit_amount"));
        out.put("proposed_price", r.get("proposed_price"));
        out.put("proposed_pickup_at", r.get("proposed_local"));
        out.put("proposal_note", r.get("proposal_note"));
        out.put("decision_note", r.get("decision_note"));
        out.put("transfer_reported_at", r.get("transfer_reported_at"));
        out.put("transfer_reference", r.get("transfer_reference"));
        out.put("paid_via", r.get("paid_via"));
        out.put("bank_reference", r.get("number"));
        out.put("created_at", r.get("created_at"));
        out.put("status_url", links.statusUrl(id));
        out.put("photos", photos(a.tenant(), id));
        out.put("events", s.list("""
                SELECT e.kind,e.from_status,e.to_status,e.note,e.created_at,u.name AS actor
                FROM cake_portal_events e LEFT JOIN users u ON u.tenant_id=e.tenant_id AND u.id=e.actor_id
                WHERE e.tenant_id=? AND e.request_id=? ORDER BY e.created_at,e.id""", a.tenant(), id));
        out.put("payments", s.list("""
                SELECT i.id,i.number,i.status,i.amount,i.created_at,i.succeeded_at,i.attention
                FROM payment_intents i WHERE i.tenant_id=? AND in_company(i.company_id) AND i.portal_request_id=?
                ORDER BY i.created_at,i.id""", a.tenant(), id));
        out.put("order", r.get("pickup_id") == null ? null : s.one("""
                                SELECT p.id,p.number,p.status,COALESCE(p.cake_stage,'AWAITING_PRODUCTION') AS cake_stage,
                                       p.advance_amount,p.quoted_total
                                FROM pos_pickup_orders p WHERE p.tenant_id=? AND p.id=?""", a.tenant(), r.get("pickup_id")));
        var settings = setup.row(a.tenant());
        out.put("transfer_method_id", settings == null ? null : settings.get("transfer_method_id"));
        return out;
    }

    /** Finance: unmatched bank credits on the portal's transfer account that could be this deposit, best first. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> statementLines(Actor a, String id) {
        a.allow(REVIEWER);
        var r = s.one("SELECT * FROM cake_portal_requests WHERE tenant_id=? AND id=?", a.tenant(), id);
        var t = transferSettings(a);
        int window = ((Number) t.get("match_window_days")).intValue();
        LocalDate from = acceptedOn(r).minusDays(window);
        LocalDate to = Store.today().plusDays(window);
        BigDecimal deposit = r.get("deposit_amount") == null ? BigDecimal.ZERO : dec(r.get("deposit_amount"));
        var out = new ArrayList<Map<String, Object>>();
        for (var l : s.list("""
                SELECT l.id,l.txn_date::text AS date,l.description,l.reference,l.amount
                FROM bank_statement_lines l
                WHERE l.tenant_id=? AND l.bank_account_id=? AND l.amount>0 AND l.journal_id IS NULL AND l.match_id IS NULL
                  AND l.txn_date BETWEEN ? AND ?
                  AND NOT EXISTS (SELECT 1 FROM pos_bank_transfers b WHERE b.tenant_id=l.tenant_id AND b.statement_line_id=l.id)
                  AND NOT EXISTS (SELECT 1 FROM cake_portal_requests q WHERE q.tenant_id=l.tenant_id AND q.statement_line_id=l.id)
                ORDER BY l.txn_date DESC,l.id LIMIT 100""", a.tenant(), t.get("bank_account_id"), from, to)) {
            var m = new LinkedHashMap<String, Object>(l);
            boolean matched = referenceMatches(str(r, "number"), str(l, "reference"), str(l, "description"));
            BigDecimal difference = Store.money(dec(l.get("amount")).subtract(deposit));
            long days = Math.abs(
                    LocalDate.parse(str(l, "date")).toEpochDay() - acceptedOn(r).toEpochDay());
            m.put("reference_matched", matched);
            m.put("difference", difference);
            m.put("within_tolerance", difference.abs().compareTo(dec(t.get("amount_tolerance"))) <= 0);
            m.put("score", score(difference, matched, days));
            out.add(m);
        }
        out.sort(Comparator.comparing((Map<String, Object> m) -> -((Integer) m.get("score"))));
        return Map.of("items", out, "bank_reference", r.get("number"));
    }

    // ------------------------------------------------------------------ the owner's decisions

    @Transactional
    public Map<String, Object> accept(Actor a, String id, CakePortalCommands.Accept c, String key) {
        a.allow(EDITORS);
        return s.once(a, key, "cake-request-accept:" + id, c, () -> {
            var r = locked(a, id);
            requireStatus(r, Set.of("REQUESTED"), "accept");
            var settings = settings(a);
            LocalDateTime pickup = localTime(r.get("pickup_at"));
            require(pickup.isAfter(now()), "The pickup time has passed. Propose a new date instead");
            require(
                    !dayFull(a.tenant(), settings, pickup.toLocalDate(), id),
                    "That day already has its " + settings.get("daily_limit")
                            + " cakes. Propose another date or raise the daily limit");
            BigDecimal price = dec(r.get("price"));
            BigDecimal deposit = deposit(settings, price);
            String partner = partner(a, r);
            s.db().update("""
                            UPDATE cake_portal_requests SET status='AWAITING_DEPOSIT',accepted_by=?,accepted_at=now(),partner_id=?,
                                deposit_amount=?,version=version+1
                            WHERE tenant_id=? AND id=?""", a.id(), partner, deposit, a.tenant(), id);
            String note =
                    c.note() == null || c.note().isBlank() ? null : c.note().strip();
            event(a, id, "ACCEPTED", "REQUESTED", "AWAITING_DEPOSIT", note, a.id());
            s.audit(
                    a,
                    "CAKE_REQUEST_ACCEPTED",
                    str(r, "number"),
                    "Rs. " + rs(price) + " · deposit Rs. " + rs(deposit),
                    "CAKE_PORTAL_REQUEST",
                    id);
            return Map.of("id", id, "status", "AWAITING_DEPOSIT", "deposit_amount", deposit);
        });
    }

    @Transactional
    public Map<String, Object> decline(Actor a, String id, CakePortalCommands.Decline c, String key) {
        a.allow(EDITORS);
        return s.once(a, key, "cake-request-decline:" + id, c, () -> {
            var r = locked(a, id);
            requireStatus(r, Set.of("REQUESTED", "CHANGE_PROPOSED"), "decline");
            String reason = c.reason().strip();
            s.db().update("""
                            UPDATE cake_portal_requests SET status='DECLINED',decision_note=?,decided_by=?,decided_at=now(),
                                version=version+1
                            WHERE tenant_id=? AND id=?""", reason, a.id(), a.tenant(), id);
            event(a, id, "DECLINED", str(r, "status"), "DECLINED", reason, a.id());
            s.audit(a, "CAKE_REQUEST_DECLINED", str(r, "number"), reason, "CAKE_PORTAL_REQUEST", id);
            return Map.of("id", id, "status", "DECLINED");
        });
    }

    @Transactional
    public Map<String, Object> propose(Actor a, String id, CakePortalCommands.Propose c, String key) {
        a.allow(EDITORS);
        return s.once(a, key, "cake-request-propose:" + id, c, () -> {
            var r = locked(a, id);
            requireStatus(r, Set.of("REQUESTED", "CHANGE_PROPOSED"), "propose a change to");
            boolean date = c.pickupDate() != null && !c.pickupDate().isBlank();
            boolean time = c.pickupTime() != null && !c.pickupTime().isBlank();
            require(date == time, "Give both the new pickup date and time");
            require(c.price() != null || date, "Propose a new price, a new pickup date and time, or both");
            LocalDateTime pickup =
                    date ? LocalDateTime.of(LocalDate.parse(c.pickupDate()), LocalTime.parse(c.pickupTime())) : null;
            require(
                    pickup == null || pickup.isAfter(now().plusHours(CakeDates.MIN_HOURS)),
                    "Propose a pickup at least " + CakeDates.MIN_HOURS + " hours from now");
            BigDecimal price = c.price() == null ? null : Store.money(c.price());
            require(
                    price == null || price.compareTo(CakePricing.MAX_PRICE) <= 0,
                    "A cake can be priced at most Rs. 10,000,000");
            require(
                    (price != null && price.compareTo(dec(r.get("price"))) != 0)
                            || (pickup != null && !pickup.equals(localTime(r.get("pickup_at")))),
                    "That is what the customer asked for; accept the request instead");
            s.db().update("""
                            UPDATE cake_portal_requests SET status='CHANGE_PROPOSED',proposed_price=?,proposed_pickup_at=?,
                                proposal_note=?,proposed_by=?,proposed_at=now(),version=version+1
                            WHERE tenant_id=? AND id=?""", price, pickup, c.note().strip(), a.id(), a.tenant(), id);
            String what = (price == null ? "" : "price Rs. " + rs(price))
                    + (price != null && pickup != null ? ", " : "")
                    + (pickup == null ? "" : "pickup " + pickup.toString().replace('T', ' '));
            event(
                    a,
                    id,
                    "PROPOSED",
                    str(r, "status"),
                    "CHANGE_PROPOSED",
                    what + ": " + c.note().strip(),
                    a.id());
            s.audit(a, "CAKE_REQUEST_CHANGE_PROPOSED", str(r, "number"), what, "CAKE_PORTAL_REQUEST", id);
            return Map.of("id", id, "status", "CHANGE_PROPOSED");
        });
    }

    /** Cancels an accepted request that is still waiting for its deposit (its open payment links are closed). */
    @Transactional
    public Map<String, Object> cancel(Actor a, String id, CakePortalCommands.Cancel c, String key) {
        a.allow(EDITORS);
        return s.once(a, key, "cake-request-cancel:" + id, c, () -> {
            var r = locked(a, id);
            requireStatus(r, Set.of("AWAITING_DEPOSIT"), "cancel");
            String reason = c.reason().strip();
            s.db().update("""
                            UPDATE cake_portal_requests SET status='CANCELLED',decision_note=?,decided_by=?,decided_at=now(),
                                version=version+1
                            WHERE tenant_id=? AND id=?""", reason, a.id(), a.tenant(), id);
            intents.closePortalLinks(a, id, "Cake request " + r.get("number") + " cancelled");
            event(a, id, "CANCELLED", "AWAITING_DEPOSIT", "CANCELLED", reason, a.id());
            s.audit(a, "CAKE_REQUEST_CANCELLED", str(r, "number"), reason, "CAKE_PORTAL_REQUEST", id);
            return Map.of("id", id, "status", "CANCELLED");
        });
    }

    /**
     * Finance verifies a deposit paid by bank transfer: the statement credit becomes the customer's receipt (Dr bank /
     * Cr CUSTOMER_ADVANCES, the credited amount), is matched to it in Banking, and the request becomes its cake order.
     */
    @Transactional
    public Map<String, Object> verifyTransfer(Actor a, String id, CakePortalCommands.VerifyTransfer c, String key) {
        a.allow(REVIEWER);
        return s.once(a, key, "cake-request-verify:" + id, c, () -> {
            var r = locked(a, id);
            requireStatus(r, Set.of("AWAITING_DEPOSIT"), "verify a transfer for");
            var t = transferSettings(a);
            var line = s.one(
                    "SELECT *,txn_date::text AS d FROM bank_statement_lines WHERE tenant_id=? AND id=? FOR UPDATE",
                    a.tenant(),
                    c.statementLineId());
            var bank = s.one("""
                    SELECT b.*,g.code AS account_code FROM bank_accounts b
                    JOIN gl_accounts g ON g.tenant_id=b.tenant_id AND g.id=b.gl_account_id
                    WHERE b.tenant_id=? AND b.id=?""", a.tenant(), t.get("bank_account_id"));
            String label = bank.get("bank_name") + " ··" + bank.get("account_last4");
            require(
                    str(t, "bank_account_id").equals(line.get("bank_account_id")),
                    "That statement line is from another bank account; deposits are paid to " + label);
            BigDecimal credit = dec(line.get("amount"));
            require(credit.signum() > 0, "Only money into the account verifies a transfer; that line is money out");
            require(line.get("journal_id") == null, "A journal was already created from that bank credit");
            require(line.get("match_id") == null, "That bank credit is already matched in Banking");
            require(
                    s.list(
                                    "SELECT 1 FROM pos_bank_transfers WHERE tenant_id=? AND statement_line_id=?",
                                    a.tenant(),
                                    c.statementLineId())
                            .isEmpty(),
                    "That bank credit already verified a till transfer");
            LocalDate credited = LocalDate.parse(str(line, "d"));
            int window = ((Number) t.get("match_window_days")).intValue();
            LocalDate accepted = acceptedOn(r);
            require(
                    !credited.isBefore(accepted.minusDays(window)) && !credited.isAfter(Store.today()),
                    "The bank credit of " + credited + " is before the request was accepted on " + accepted);
            BigDecimal deposit = dec(r.get("deposit_amount"));
            BigDecimal difference = Store.money(credit.subtract(deposit));
            BigDecimal tolerance = dec(t.get("amount_tolerance"));
            require(
                    difference.abs().compareTo(tolerance) <= 0,
                    "The bank credit (Rs. " + rs(credit) + ") differs from the deposit of Rs. " + rs(deposit)
                            + " by more than the Rs. " + rs(tolerance) + " tolerance");
            String number = str(r, "number");
            boolean matched = referenceMatches(number, str(line, "reference"), str(line, "description"));
            String note =
                    c.note() == null || c.note().isBlank() ? null : c.note().strip();
            require(
                    matched || (note != null && note.length() >= 3),
                    "The bank credit does not show the reference " + number
                            + "; add a note on how you identified the payment");
            String problem = problem(a, r, credit);
            require(problem == null, problem);
            String bankCode = str(bank, "account_code");
            var receipt = OnlineReceipts.record(
                    s,
                    a,
                    str(r, "partner_id"),
                    credit,
                    Store.today(),
                    "BANK_TRANSFER",
                    bankCode,
                    number,
                    "Bank transfer deposit for online cake request " + number + " (statement " + credited + ")",
                    null);
            String ledgerLine = str(
                    s.one(
                            "SELECT id FROM journal_lines WHERE tenant_id=? AND in_company(journal_lines.company_id) AND entry_id=? AND account=? AND debit>0",
                            a.tenant(),
                            receipt.entryId(),
                            bankCode),
                    "id");
            String rule = "Online cake request " + number + " deposit verified"
                    + (matched ? "" : "; reference differs: " + note);
            matching.match(
                    a,
                    str(t, "bank_account_id"),
                    new BankingCommands.Match(List.of(new BankingCommands.Group(
                            List.of(c.statementLineId()),
                            List.of(ledgerLine),
                            "SUGGESTED",
                            rule.length() > 400 ? rule.substring(0, 400) : rule,
                            score(difference, matched, Math.abs(credited.toEpochDay() - accepted.toEpochDay()))))),
                    "cpr-match-" + id);
            var order = book(a, r, receipt.id(), credit, "BANK_TRANSFER", c.statementLineId());
            s.audit(
                    a,
                    "CAKE_REQUEST_TRANSFER_VERIFIED",
                    number,
                    "Rs. " + rs(credit) + " verified against " + label + " credit of " + credited
                            + (matched ? "" : " · reference differs: " + note) + " · order " + order.get("number"),
                    "CAKE_PORTAL_REQUEST",
                    id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("status", "CONFIRMED");
            out.put("receipt", receipt.number());
            out.put("order_number", order.get("number"));
            out.put("order_id", order.get("id"));
            return out;
        });
    }

    // ------------------------------------------------------------------ the deposit (PortalDeposits)

    @Override
    public boolean confirm(Actor a, String requestId, String receiptId, BigDecimal amount, String via) {
        var rows = s.list(
                "SELECT * FROM cake_portal_requests WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), requestId);
        if (rows.isEmpty() || problem(a, rows.getFirst(), amount) != null) return false;
        book(a, rows.getFirst(), receiptId, amount, via, null);
        return true;
    }

    /** Why the request cannot take this deposit now, or null. Never throws (a PayHere notification must not fail). */
    String problem(Actor a, Map<String, Object> r, BigDecimal amount) {
        if (!"AWAITING_DEPOSIT".equals(r.get("status")))
            return "Cake request " + r.get("number") + " is not awaiting its deposit";
        if (!localTime(r.get("pickup_at")).isAfter(now()))
            return "The pickup time of " + r.get("number") + " has passed";
        if (amount.compareTo(dec(r.get("price"))) > 0) return "The deposit is more than the cake's price";
        var settings = setup.row(a.tenant());
        if (settings == null || settings.get("register_id") == null) return "The online order register is not set";
        return orders.problem(a, str(settings, "register_id"), dec(r.get("price")));
    }

    private Map<String, Object> book(
            Actor a, Map<String, Object> r, String receiptId, BigDecimal amount, String via, String statementLine) {
        String id = str(r, "id");
        var settings = setup.row(a.tenant());
        var selection = setup.parse(r.get("selection").toString());
        String size = label(selection, "sizes");
        String flavour = join(" / ", label(selection, "flavours"), label(selection, "fillings"));
        String design = join(
                " · ",
                label(selection, "shapes"),
                label(selection, "icings") == null ? null : "icing " + label(selection, "icings"),
                str(r, "message").isBlank() ? null : "message “" + r.get("message") + "”",
                str(r, "notes").isBlank() ? null : str(r, "notes"));
        String instructions = cut(
                "Online cake request " + r.get("number") + ": " + r.get("product_name")
                        + (size == null ? "" : ", " + size) + (flavour == null ? "" : ", " + flavour)
                        + (design == null ? "" : ". " + design),
                1000);
        var order = orders.book(
                a,
                new OnlineCakeOrders.Booking(
                        str(settings, "register_id"),
                        str(r, "partner_id"),
                        localTime(r.get("pickup_at")),
                        dec(r.get("price")),
                        Store.money(amount),
                        receiptId,
                        str(r, "number"),
                        instructions,
                        cut(size, 120),
                        cut(flavour, 120),
                        cut(design, 1000)));
        s.db().update("""
                        UPDATE cake_portal_requests SET status='CONFIRMED',pickup_id=?,receipt_id=?,paid_via=?,statement_line_id=?,
                            confirmed_at=now(),version=version+1
                        WHERE tenant_id=? AND id=?""", order.get("id"), receiptId, via, statementLine, a.tenant(), id);
        event(
                a,
                id,
                "CONFIRMED",
                "AWAITING_DEPOSIT",
                "CONFIRMED",
                "Deposit Rs. " + rs(amount) + (via.equals("PAYHERE") ? " paid online" : " received by bank transfer")
                        + " · cake order " + order.get("number"),
                Store.SYSTEM.equals(a.role()) ? null : a.id());
        s.audit(
                a,
                "CAKE_REQUEST_CONFIRMED",
                str(r, "number"),
                "Deposit Rs. " + rs(amount) + " (" + (via.equals("PAYHERE") ? "PayHere" : "bank transfer")
                        + ") · cake order " + order.get("number"),
                "CAKE_PORTAL_REQUEST",
                id);
        return order;
    }

    // ------------------------------------------------------------------ shared with the public page

    Map<String, Object> locked(Actor a, String id) {
        return s.one("SELECT * FROM cake_portal_requests WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
    }

    Map<String, Object> settings(Actor a) {
        var row = setup.row(a.tenant());
        require(row != null, "Set up online cake orders first (Point of sale → Online cakes → Settings)");
        return row;
    }

    static BigDecimal deposit(Map<String, Object> settings, BigDecimal price) {
        return CakePricing.deposit(
                price,
                str(settings, "deposit_kind"),
                dec(settings.get("deposit_percent")),
                settings.get("deposit_fixed") == null ? null : dec(settings.get("deposit_fixed")));
    }

    /**
     * True when the day already has the daily cake limit: open cake orders of the portal's shop that day plus accepted
     * online requests still waiting for their deposit ({@code except} left out).
     */
    boolean dayFull(String tenant, Map<String, Object> settings, LocalDate day, String except) {
        if (settings.get("daily_limit") == null || settings.get("register_id") == null) return false;
        int limit = ((Number) settings.get("daily_limit")).intValue();
        return booked(tenant, str(settings, "register_id"), day, day, except).getOrDefault(day, 0) >= limit;
    }

    /** Cakes booked per day in a range (open cake orders of the register's warehouse and accepted online requests). */
    Map<LocalDate, Integer> booked(String tenant, String registerId, LocalDate from, LocalDate to, String except) {
        var out = new LinkedHashMap<LocalDate, Integer>();
        for (var r : s.list(
                """
                SELECT d::text AS day,COUNT(*) AS n FROM (
                    SELECT p.pickup_at::date AS d FROM pos_pickup_orders p
                    JOIN pos_registers reg ON reg.tenant_id=? AND reg.id=?
                    WHERE p.tenant_id=? AND p.kind='CAKE' AND p.status='OPEN' AND p.warehouse_id=reg.warehouse_id
                      AND p.pickup_at>=? AND p.pickup_at<?
                    UNION ALL
                    SELECT q.pickup_at::date FROM cake_portal_requests q
                    WHERE q.tenant_id=? AND q.status='AWAITING_DEPOSIT' AND q.id<>? AND q.pickup_at>=? AND q.pickup_at<?
                ) x GROUP BY d""",
                tenant,
                registerId,
                tenant,
                from.atStartOfDay(),
                to.plusDays(1).atStartOfDay(),
                tenant,
                except == null ? "" : except,
                from.atStartOfDay(),
                to.plusDays(1).atStartOfDay()))
            out.put(LocalDate.parse(str(r, "day")), ((Number) r.get("n")).intValue());
        return out;
    }

    /** The customer as a partner: the active customer with this mobile number, else a new one. */
    String partner(Actor a, Map<String, Object> r) {
        String phone = str(r, "customer_phone");
        String digits = phone.substring(1);
        String local = Addresses.local(phone).replaceAll("[^0-9]", "");
        var found = s.list("""
                SELECT id FROM partners WHERE tenant_id=? AND type='CUSTOMER' AND active
                  AND regexp_replace(COALESCE(phone,''),'[^0-9]','','g') IN (?,?)
                ORDER BY created_at,id LIMIT 1""", a.tenant(), digits, local);
        if (!found.isEmpty()) return str(found.getFirst(), "id");
        String id = id();
        String name = str(r, "customer_name").strip();
        s.db().update(
                        "INSERT INTO partners(id,tenant_id,name,type,email,phone) VALUES(?,?,?,'CUSTOMER',?,?)",
                        id,
                        a.tenant(),
                        name,
                        r.get("customer_email"),
                        phone);
        s.audit(
                a,
                "PARTNER_CREATED",
                name,
                "CUSTOMER · online cake request " + r.get("number"),
                "PARTNER",
                id,
                null,
                Store.values("name", name, "type", "CUSTOMER"));
        return id;
    }

    void event(Actor a, String requestId, String kind, String from, String to, String note, String actorId) {
        s.db().update(
                        "INSERT INTO cake_portal_events(id,tenant_id,request_id,kind,from_status,to_status,note,actor_id) VALUES(?,?,?,?,?,?,?,?)",
                        id(),
                        a.tenant(),
                        requestId,
                        kind,
                        from,
                        to,
                        cut(note, 400),
                        actorId);
    }

    List<Map<String, Object>> photos(String tenant, String requestId) {
        var out = new ArrayList<Map<String, Object>>();
        for (var p : s.list(
                "SELECT position,content_type,image,width,height FROM cake_portal_photos WHERE tenant_id=? AND request_id=? ORDER BY position",
                tenant,
                requestId)) {
            var m = new LinkedHashMap<String, Object>();
            m.put("position", p.get("position"));
            m.put("width", p.get("width"));
            m.put("height", p.get("height"));
            m.put("data_url", CakePhotos.dataUrl(str(p, "content_type"), (byte[]) p.get("image")));
            out.add(m);
        }
        return out;
    }

    static void requireStatus(Map<String, Object> r, Set<String> allowed, String what) {
        String status = str(r, "status");
        if (!allowed.contains(status))
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Cake request " + r.get("number") + " is "
                            + status.toLowerCase(Locale.ROOT).replace('_', ' ') + "; you cannot " + what + " it");
    }

    private Map<String, Object> transferSettings(Actor a) {
        var settings = settings(a);
        require(settings.get("transfer_method_id") != null, "Bank transfers are not set up for online cake orders");
        var t = s.one(
                "SELECT * FROM pos_transfer_settings WHERE tenant_id=? AND method_id=?",
                a.tenant(),
                settings.get("transfer_method_id"));
        require(Boolean.TRUE.equals(t.get("enabled")), "Bank-transfer verification is off for that method");
        return t;
    }

    private static LocalDate acceptedOn(Map<String, Object> r) {
        Object at = r.get("accepted_at");
        if (at == null) return Store.today();
        return ((Timestamp) at).toInstant().atZone(Store.BUSINESS_ZONE).toLocalDate();
    }

    static LocalDateTime localTime(Object v) {
        if (v instanceof Timestamp t) return t.toLocalDateTime();
        if (v instanceof LocalDateTime t) return t;
        return LocalDateTime.parse(v.toString().replace(' ', 'T'));
    }

    static LocalDateTime now() {
        return LocalDateTime.now(Store.BUSINESS_ZONE);
    }

    /** Letters and digits only, upper case: the request number compared with statement text (the V118 rule). */
    static boolean referenceMatches(String number, String lineReference, String lineDescription) {
        String wanted = normalize(number);
        if (wanted.isEmpty()) return false;
        return normalize(lineReference).contains(wanted)
                || normalize(lineDescription).contains(wanted);
    }

    private static String normalize(String text) {
        return text == null ? "" : text.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    /** 0–100: exact amount 50 (40 within the tolerance), reference 40, date 10 less one per day away (V118). */
    static int score(BigDecimal difference, boolean referenceMatched, long days) {
        int score = difference.signum() == 0 ? 50 : 40;
        if (referenceMatched) score += 40;
        score += (int) Math.max(0, 10 - days);
        return Math.min(100, score);
    }

    static String rs(BigDecimal value) {
        return String.format(Locale.ROOT, "%,.2f", value.setScale(2, RoundingMode.HALF_UP));
    }

    private static String label(com.fasterxml.jackson.databind.JsonNode selection, String group) {
        for (var p : selection.path("parts"))
            if (p.path("group").asText().equals(group)) return p.path("label").asText();
        return null;
    }

    private static String join(String separator, String... parts) {
        var kept = new ArrayList<String>();
        for (String p : parts) if (p != null && !p.isBlank()) kept.add(p);
        return kept.isEmpty() ? null : String.join(separator, kept);
    }

    static String cut(String v, int max) {
        if (v == null) return null;
        return v.length() <= max ? v : v.substring(0, max);
    }
}
