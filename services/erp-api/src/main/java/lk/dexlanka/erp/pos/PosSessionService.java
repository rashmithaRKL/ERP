package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.backdating.BackdatingControl;
import lk.dexlanka.erp.backdating.BackdatingDocument;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.PosOverrideService.Requirement;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Till sessions (V84). A cashier opens a session on a register with an opening float (Dr POS_CASH / Cr the float
 * source, CASH by default) for today's business date (refused in a closed period); every document of the session posts
 * on that date. Cash in and out move money between the drawer and another account; a no-sale opening is recorded (V99:
 * with a manager's NO_SALE approval unless the register's {@code no_sale_requires_approval} is off). The
 * blind close takes the counts before showing what was expected: within the register's variance threshold the session
 * closes and posts (Dr the cash destination the counted cash, Dr/Cr CASH_OVER_SHORT the difference, Cr POS_CASH what
 * was expected); outside it the session waits for a manager's review (a second person when the register requires one),
 * who may recount, and then closes the same way. The X report reads an open session, the Z report a counted one.
 */
@Service
public class PosSessionService {
    private final Store s;
    private final PosAccess access;
    private final PosLedger ledger;
    private final PosOverrideService overrides;
    private final BackdatingControl backdating;

    PosSessionService(
            Store s, PosAccess access, PosLedger ledger, PosOverrideService overrides, BackdatingControl backdating) {
        this.s = s;
        this.access = access;
        this.ledger = ledger;
        this.overrides = overrides;
        this.backdating = backdating;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    static String rs(BigDecimal v) {
        return "Rs. " + PosOverrideService.cents(v).toPlainString();
    }

    /** An active, postable ASSET account other than the till cash (where a float comes from or cash goes to). */
    private void cashAccount(Actor a, String code, String what) {
        var rows =
                s.list("SELECT type,postable,active FROM gl_accounts WHERE tenant_id=? AND code=?", a.tenant(), code);
        require(!rows.isEmpty(), what + " " + code + " is not in the chart of accounts");
        var acc = rows.getFirst();
        require(
                Boolean.TRUE.equals(acc.get("postable")) && Boolean.TRUE.equals(acc.get("active")),
                what + " " + code + " is not an active, postable account");
        require(!code.equals(PosLedger.POS_CASH), what + " cannot be the till cash account itself");
        require(
                "ASSET".equals(acc.get("type")) && !SUBLEDGER_ASSETS.contains(code),
                what + " " + code + " must be a cash or bank account");
    }

    /** Asset accounts that their own documents post (stock, receivables): never a float source or cash destination. */
    private static final java.util.Set<String> SUBLEDGER_ASSETS =
            java.util.Set.of(PosLedger.AR, "RAW_INVENTORY", "WIP", "REWORK_WIP", "FG_INVENTORY");

    // ------------------------------------------------------------------ open

    @Transactional
    public Map<String, Object> open(Actor a, PosCommands.OpenSession c, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-session-open", c, () -> {
            var register = access.sellingRegister(a, c.registerId(), true);
            require(
                    s.list(
                                    "SELECT 1 FROM pos_sessions WHERE tenant_id=? AND register_id=? AND status='OPEN'",
                                    a.tenant(),
                                    c.registerId())
                            .isEmpty(),
                    "Register " + register.get("code") + " already has an open session; close it first");
            require(
                    s.list(
                                    "SELECT 1 FROM pos_sessions WHERE tenant_id=? AND cashier_id=? AND status='OPEN'",
                                    a.tenant(),
                                    a.id())
                            .isEmpty(),
                    "You already have an open session on another register");
            require(!access.recoveryPending(a, c.registerId()), "An earlier shift is waiting for recovery review");
            LocalDate date = Store.today();
            s.openPeriod(a, date);
            // The handover link names the latest counted shift (REVIEW or CLOSED) when another cashier worked it.
            var recent = s.list("""
                    SELECT id,number,status,cashier_id FROM pos_sessions
                    WHERE tenant_id=? AND register_id=? AND status IN ('REVIEW','CLOSED')
                    ORDER BY opened_at DESC,id DESC LIMIT 1
                    """, a.tenant(), c.registerId());
            Map<String, Object> predecessor = recent.isEmpty() ? Map.of() : recent.getFirst();
            boolean handover = !predecessor.isEmpty() && !a.id().equals(predecessor.get("cashier_id"));
            String source = blank(c.floatSource()) ? "CASH" : c.floatSource();
            cashAccount(a, source, "Float source");
            long no = s.db().queryForObject(
                            "UPDATE pos_registers SET last_session_no=last_session_no+1 WHERE tenant_id=? AND id=? RETURNING last_session_no",
                            Long.class,
                            a.tenant(),
                            c.registerId());
            String number = register.get("code") + "-S" + String.format("%05d", no);
            BigDecimal opening = PosOverrideService.cents(c.openingFloat());
            String entry = null;
            if (opening.signum() > 0) {
                var p = PosLedger.postings();
                PosLedger.add(p, PosLedger.POS_CASH, opening);
                PosLedger.add(p, source, opening.negate());
                entry = ledger.post(a, number, "Opening float of till session " + number, date, p);
            }
            String id = id();
            s.db().update(
                            """
                            INSERT INTO pos_sessions(id,tenant_id,number,register_id,cashier_id,business_date,opening_float,
                                                     float_source,open_entry_id,handover_from_session_id)
                            VALUES(?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            number,
                            c.registerId(),
                            a.id(),
                            date,
                            opening,
                            source,
                            entry,
                            handover ? predecessor.get("id") : null);
            s.audit(
                    a,
                    "POS_SESSION_OPENED",
                    number,
                    "Register " + register.get("code") + " · float " + rs(opening) + " · business date " + date
                            + (handover ? " · after shift " + str(predecessor, "number") : ""),
                    "POS_SESSION",
                    id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("business_date", date.toString());
            out.put("opening_float", opening);
            return out;
        });
    }

    // ------------------------------------------------------------------ cash in / out

    @Transactional
    public Map<String, Object> cash(Actor a, String sessionId, PosCommands.CashMovement c, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-cash:" + sessionId, c, () -> {
            var session = access.openSession(a, sessionId);
            var register = access.register(a, str(session, "register_id"), false);
            String number = s.number(a, "PCM");
            BigDecimal amount = PosOverrideService.cents(c.amount());
            LocalDate date = LocalDate.parse(String.valueOf(session.get("business_date")));
            String account = null;
            String entry = null;
            String override = null;
            if (c.kind().equals("NO_SALE")) {
                require(amount.signum() == 0, "A no-sale drawer opening has no amount");
                require(blank(c.account()), "A no-sale drawer opening has no account");
                if (Boolean.TRUE.equals(register.get("no_sale_requires_approval")))
                    override = overrides
                            .consume(
                                    a,
                                    str(register, "id"),
                                    sessionId,
                                    blank(c.overrideId()) ? List.of() : List.of(c.overrideId()),
                                    List.of(new Requirement(
                                            "NO_SALE",
                                            sessionId + ":NO_SALE",
                                            BigDecimal.ZERO,
                                            "register " + register.get("code")
                                                    + " needs a manager's approval to open the drawer without a sale")),
                                    number)
                            .getFirst();
            } else {
                require(
                        amount.signum() > 0,
                        "Enter the amount of cash " + (c.kind().equals("IN") ? "in" : "out"));
                account = blank(c.account()) ? "CASH" : c.account();
                cashAccount(a, account, "Account");
                var p = PosLedger.postings();
                if (c.kind().equals("IN")) {
                    PosLedger.add(p, PosLedger.POS_CASH, amount);
                    PosLedger.add(p, account, amount.negate());
                } else {
                    BigDecimal drawer = ledger.drawer(a, sessionId);
                    require(
                            amount.compareTo(drawer) <= 0,
                            "The drawer holds " + rs(drawer) + "; you cannot take out " + rs(amount));
                    if (amount.compareTo(dec(register.get("cash_out_limit"))) > 0) {
                        var used = overrides.consume(
                                a,
                                str(register, "id"),
                                sessionId,
                                blank(c.overrideId()) ? List.of() : List.of(c.overrideId()),
                                List.of(new Requirement(
                                        "CASH_OUT",
                                        "CASH_OUT",
                                        amount,
                                        "cash out of " + rs(amount) + " is above the register limit of "
                                                + rs(dec(register.get("cash_out_limit"))))),
                                number);
                        override = used.getFirst();
                    }
                    PosLedger.add(p, account, amount);
                    PosLedger.add(p, PosLedger.POS_CASH, amount.negate());
                }
                entry = ledger.post(
                        a,
                        number,
                        (c.kind().equals("IN") ? "Cash into till session " : "Cash out of till session ")
                                + session.get("number") + ": " + c.reason().strip(),
                        date,
                        p);
            }
            String id = id();
            s.db().update(
                            """
                            INSERT INTO pos_cash_movements(id,tenant_id,session_id,number,kind,amount,account,reason,override_id,
                                                           entry_id,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            sessionId,
                            number,
                            c.kind(),
                            amount,
                            account,
                            c.reason().strip(),
                            override,
                            entry,
                            a.id());
            s.audit(
                    a,
                    "POS_CASH_MOVED",
                    number,
                    switch (c.kind()) {
                                case "IN" -> "Cash in " + rs(amount) + " from " + account;
                                case "OUT" -> "Cash out " + rs(amount) + " to " + account;
                                default -> "No-sale drawer opening";
                            }
                            + " · " + session.get("number") + " · " + c.reason().strip(),
                    "POS_SESSION",
                    sessionId);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("kind", c.kind());
            out.put("amount", amount);
            out.put("entry_id", entry);
            return out;
        });
    }

    // ------------------------------------------------------------------ blind close and review

    /** Payment methods counted at close: CASH (required), CARD and BANK (optional). */
    private List<Map<String, Object>> countedMethods(Actor a) {
        return s.list(
                "SELECT * FROM pos_payment_methods WHERE tenant_id=? AND type IN ('CASH','CARD','BANK') ORDER BY sort_order,code",
                a.tenant());
    }

    /** What the session should hold per counted method: cash from the drawer, card and bank tenders less refunds. */
    BigDecimal expected(Actor a, Map<String, Object> session, Map<String, Object> method) {
        if (str(method, "type").equals("CASH")) return ledger.drawer(a, str(session, "id"));
        return dec(s.db().queryForObject(
                        """
                SELECT COALESCE((SELECT SUM(t.amount) FROM pos_sale_tenders t JOIN pos_sales p ON p.tenant_id=t.tenant_id AND p.id=t.sale_id
                                 WHERE p.tenant_id=? AND p.session_id=? AND t.method_id=?),0)
                     - COALESCE((SELECT SUM(f.amount) FROM pos_refunds f JOIN pos_returns r ON r.tenant_id=f.tenant_id AND r.id=f.return_id
                                 WHERE r.tenant_id=? AND r.session_id=? AND f.method_id=?),0)""",
                        BigDecimal.class,
                        a.tenant(),
                        session.get("id"),
                        method.get("id"),
                        a.tenant(),
                        session.get("id"),
                        method.get("id")));
    }

    @Transactional
    public Map<String, Object> close(Actor a, String sessionId, PosCommands.CloseSession c, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-session-close:" + sessionId, c, () -> submitCount(a, sessionId, c, null));
    }

    @Transactional
    public Map<String, Object> recover(Actor a, String sessionId, PosCommands.CloseSession c, String key) {
        a.allow(PosAccess.MANAGERS);
        String reason = c.note() == null ? "" : c.note().strip();
        // Characters as the V101 CHECK counts them (code points), so an emoji counts once.
        if (reason.codePointCount(0, reason.length()) < 5)
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Enter a recovery reason of at least five characters");
        return s.once(a, key, "pos-session-recover:" + sessionId, c, () -> submitCount(a, sessionId, c, reason));
    }

    private Map<String, Object> submitCount(
            Actor a, String sessionId, PosCommands.CloseSession c, String recoveryReason) {
        var probe = access.session(a, sessionId, false);
        var register = access.register(a, str(probe, "register_id"), true);
        var session = access.session(a, sessionId, true);
        require(str(session, "status").equals("OPEN"), "Session " + session.get("number") + " is already counted");
        require(
                a.id().equals(session.get("cashier_id")) || PosAccess.manager(a),
                "Only the session's cashier or a manager closes it");
        boolean recovery = recoveryReason != null;
        LocalDate businessDate = PosAccess.businessDate(session);
        LocalDate today = Store.today();
        require(
                recovery ? businessDate.isBefore(today) : businessDate.equals(today),
                recovery
                        ? "Only an earlier-day open shift can be recovered"
                        : "Use shift recovery for a different business date");
        require(!recovery || !a.id().equals(session.get("cashier_id")), "Another manager must recover your own shift");
        var methods = new LinkedHashMap<String, Map<String, Object>>();
        for (var m : countedMethods(a)) methods.put(str(m, "id"), m);
        var seen = new HashSet<String>();
        Map<String, Object> cashCount = null;
        for (var count : c.counts()) {
            var m = methods.get(count.methodId());
            require(m != null, "Only cash, card and bank methods are counted");
            require(seen.add(count.methodId()), m.get("name") + " is counted twice");
            if (count.denominations() != null && !count.denominations().isEmpty()) {
                BigDecimal sum = BigDecimal.ZERO;
                for (var d : count.denominations()) sum = sum.add(d.value().multiply(BigDecimal.valueOf(d.count())));
                require(
                        PosOverrideService.cents(sum).compareTo(PosOverrideService.cents(count.counted())) == 0,
                        "The denominations of " + m.get("name") + " add up to " + rs(sum) + ", not "
                                + rs(count.counted()));
            }
            if (str(m, "type").equals("CASH")) cashCount = Map.of("method", m, "counted", count.counted());
        }
        require(cashCount != null, "Count the cash in the drawer");
        String destination = blank(c.cashDestination()) ? "CASH" : c.cashDestination();
        cashAccount(a, destination, "Cash destination");
        BigDecimal expectedCash = BigDecimal.ZERO;
        BigDecimal countedCash = BigDecimal.ZERO;
        for (var count : c.counts()) {
            var m = methods.get(count.methodId());
            BigDecimal expected = PosOverrideService.cents(expected(a, session, m));
            BigDecimal counted = PosOverrideService.cents(count.counted());
            if (str(m, "type").equals("CASH")) {
                expectedCash = expected;
                countedCash = counted;
            }
            s.db().update(
                            """
                            INSERT INTO pos_session_counts(id,tenant_id,session_id,method_id,method_type,expected,counted,
                                                           denominations,counted_by)
                            VALUES(?,?,?,?,?,?,?,?::jsonb,?)""",
                            id(),
                            a.tenant(),
                            sessionId,
                            count.methodId(),
                            m.get("type"),
                            expected,
                            counted,
                            s.encode(count.denominations() == null ? List.of() : count.denominations()),
                            a.id());
        }
        BigDecimal variance = countedCash.subtract(expectedCash);
        boolean review = variance.abs().compareTo(dec(register.get("variance_threshold"))) > 0
                || (recovery && Boolean.TRUE.equals(register.get("second_person_override")));
        LocalDate postingDate = review ? null : (recovery ? today : businessDate);
        if (recovery && !review) s.openPeriod(a, postingDate);
        String entry = review ? null : postClose(a, session, expectedCash, countedCash, destination, postingDate);
        s.db().update(
                        """
                        UPDATE pos_sessions SET status=?,counted_by=?,counted_at=now(),expected_cash=?,counted_cash=?,variance=?,
                            cash_destination=?,close_note=?,closed_at=CASE WHEN ? THEN NULL ELSE now() END,close_entry_id=?,
                            recovery_reason=?,close_posting_date=?
                        WHERE tenant_id=? AND id=?""",
                        review ? "REVIEW" : "CLOSED",
                        a.id(),
                        expectedCash,
                        countedCash,
                        variance,
                        destination,
                        blank(c.note()) ? null : c.note().strip(),
                        review,
                        entry,
                        recoveryReason,
                        postingDate,
                        a.tenant(),
                        sessionId);
        String counted = "Counted " + rs(countedCash) + " · expected " + rs(expectedCash) + " · "
                + (variance.signum() == 0
                        ? "balanced"
                        : (variance.signum() > 0 ? "over " : "short ") + rs(variance.abs()));
        if (recovery) {
            String shift = "Shift of " + cashierName(a, session) + " from " + businessDate + " · " + counted + " · "
                    + recoveryReason;
            if (review)
                s.audit(
                        a,
                        "POS_SESSION_RECOVERY_REVIEW",
                        str(session, "number"),
                        shift + " · waiting for another manager's review",
                        "POS_SESSION",
                        sessionId);
            else s.audit(a, "POS_SESSION_RECOVERED", str(session, "number"), shift, "POS_SESSION", sessionId);
        } else if (review)
            s.audit(
                    a,
                    "POS_SESSION_REVIEW",
                    str(session, "number"),
                    counted + " · waiting for a manager's review",
                    "POS_SESSION",
                    sessionId);
        else s.audit(a, "POS_SESSION_CLOSED", str(session, "number"), counted, "POS_SESSION", sessionId);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", sessionId);
        out.put("number", session.get("number"));
        out.put("status", review ? "REVIEW" : "CLOSED");
        out.put("expected_cash", expectedCash);
        out.put("counted_cash", countedCash);
        out.put("variance", variance);
        out.put("close_entry_id", entry);
        return out;
    }

    @Transactional
    public Map<String, Object> review(Actor a, String sessionId, PosCommands.ReviewSession c, String key) {
        a.allow(PosAccess.MANAGERS);
        return s.once(a, key, "pos-session-review:" + sessionId, c, () -> {
            var probe = access.session(a, sessionId, false);
            var register = access.register(a, str(probe, "register_id"), true);
            var session = access.session(a, sessionId, true);
            require(
                    str(session, "status").equals("REVIEW"),
                    "Session " + session.get("number") + " is not waiting for review");
            require(!needsAnotherReviewer(a, register, session), "Another manager must review this shift");
            BigDecimal expected = dec(session.get("expected_cash"));
            BigDecimal counted = dec(session.get("counted_cash"));
            if (c.recountedCash() != null) {
                counted = PosOverrideService.cents(c.recountedCash());
                s.db().update(
                                "UPDATE pos_session_counts SET counted=?,counted_by=?,counted_at=now() WHERE tenant_id=? AND session_id=? AND method_type='CASH'",
                                counted,
                                a.id(),
                                a.tenant(),
                                sessionId);
                s.db().update(
                                "UPDATE pos_sessions SET counted_cash=?,variance=? WHERE tenant_id=? AND id=?",
                                counted,
                                counted.subtract(expected),
                                a.tenant(),
                                sessionId);
            }
            boolean recovery = session.get("recovery_reason") != null;
            LocalDate postingDate = recovery ? Store.today() : PosAccess.businessDate(session);
            // V101 requires an open recovery date even when a balanced zero count posts no journal.
            if (recovery) s.openPeriod(a, postingDate);
            String entry = postClose(a, session, expected, counted, str(session, "cash_destination"), postingDate);
            s.db().update("""
                            UPDATE pos_sessions SET status='CLOSED',closed_at=now(),close_entry_id=?,reviewed_by=?,reviewed_at=now(),
                                review_note=?,close_posting_date=? WHERE tenant_id=? AND id=?""", entry, a.id(), c.note().strip(), postingDate, a.tenant(), sessionId);
            BigDecimal variance = counted.subtract(expected);
            s.audit(
                    a,
                    "POS_SESSION_REVIEWED",
                    str(session, "number"),
                    (c.recountedCash() == null ? "Count accepted" : "Recounted " + rs(counted)) + " · "
                            + (variance.signum() == 0
                                    ? "balanced"
                                    : (variance.signum() > 0 ? "over " : "short ") + rs(variance.abs()))
                            + " · " + c.note().strip()
                            + (recovery
                                    ? " · recovered shift of " + cashierName(a, session) + " from "
                                            + PosAccess.businessDate(session)
                                    : ""),
                    "POS_SESSION",
                    sessionId);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", sessionId);
            out.put("status", "CLOSED");
            out.put("expected_cash", expected);
            out.put("counted_cash", counted);
            out.put("variance", variance);
            out.put("close_entry_id", entry);
            return out;
        });
    }

    /**
     * V101: a shift's own cashier never reviews it. A register that needs a second person also keeps the manager who
     * counted a recovery from approving it.
     */
    private static boolean needsAnotherReviewer(Actor a, Map<String, Object> register, Map<String, Object> session) {
        return a.id().equals(session.get("cashier_id"))
                || (Boolean.TRUE.equals(register.get("second_person_override"))
                        && session.get("recovery_reason") != null
                        && a.id().equals(session.get("counted_by")));
    }

    private String cashierName(Actor a, Map<String, Object> session) {
        return str(
                s.one("SELECT name FROM users WHERE tenant_id=? AND id=?", a.tenant(), session.get("cashier_id")),
                "name");
    }

    /**
     * Posts the close of a counted session: Dr the cash destination the counted cash, Dr (short) or Cr (over)
     * CASH_OVER_SHORT the difference, Cr POS_CASH what the drawer should hold. Null when there is nothing to post.
     */
    private String postClose(
            Actor a,
            Map<String, Object> session,
            BigDecimal expected,
            BigDecimal counted,
            String destination,
            LocalDate date) {
        var p = PosLedger.postings();
        PosLedger.add(p, destination, counted);
        PosLedger.add(p, PosLedger.OVER_SHORT, expected.subtract(counted));
        PosLedger.add(p, PosLedger.POS_CASH, expected.negate());
        if (p.values().stream().allMatch(amount -> Store.money(amount).signum() == 0)) return null;
        String number = str(session, "number");
        backdating.authorise(a, BackdatingDocument.POS_SESSION_CLOSE, str(session, "id"), date, number);
        return ledger.post(a, number, "Close of till session " + number, date, p);
    }

    // ------------------------------------------------------------------ X and Z reports

    /**
     * The X report of an open session or the Z report of a counted one. A cashier reads only their own sessions, and
     * the X report of an open session without the expected drawer and tender totals (the close is blind).
     */
    @Transactional(readOnly = true)
    public Map<String, Object> report(Actor a, String sessionId) {
        a.allow(PosAccess.READERS);
        var session = access.session(a, sessionId, false);
        var register = access.register(a, str(session, "register_id"), false);
        String t = a.tenant();
        boolean open = str(session, "status").equals("OPEN");
        boolean stale = open && PosAccess.businessDate(session).isBefore(Store.today());
        // V101: whoever counts an earlier-day shift counts blind, the manager included.
        boolean blind = open && (PosAccess.cashier(a) || stale);
        var out = new LinkedHashMap<String, Object>();
        boolean recover = stale && PosAccess.manager(a) && !a.id().equals(session.get("cashier_id"));
        out.put("stale", stale);
        out.put("can_recover", recover);
        out.put(
                "recovery_methods",
                recover
                        ? countedMethods(a).stream()
                                .map(method -> Map.of(
                                        "id", method.get("id"), "type", method.get("type"), "name", method.get("name")))
                                .toList()
                        : List.of());
        out.put("kind", open ? "X" : "Z");
        out.put("blind", blind);
        out.put(
                "can_review",
                "REVIEW".equals(session.get("status"))
                        && PosAccess.manager(a)
                        && !needsAnotherReviewer(a, register, session));
        var head = new LinkedHashMap<String, Object>(s.one("""
                SELECT x.id,x.number,x.status,x.business_date::text AS business_date,x.opening_float,x.opened_at,
                       x.counted_at,x.closed_at,x.close_note,x.review_note,x.reviewed_at,x.expected_cash,x.counted_cash,
                       x.variance,x.cash_destination,x.recovery_reason,x.close_posting_date::text AS close_posting_date,
                       prev.number AS handover_from_number,u.name AS cashier,cb.name AS counted_by_name,rb.name AS reviewed_by_name
                FROM pos_sessions x JOIN users u ON u.id=x.cashier_id
                LEFT JOIN pos_sessions prev ON prev.tenant_id=x.tenant_id AND prev.id=x.handover_from_session_id
                LEFT JOIN users cb ON cb.id=x.counted_by LEFT JOIN users rb ON rb.id=x.reviewed_by
                WHERE x.tenant_id=? AND x.id=?""", t, sessionId));
        if (blind) {
            head.remove("expected_cash");
            head.remove("variance");
        }
        out.put("session", head);
        out.put(
                "register",
                Map.of("id", register.get("id"), "code", register.get("code"), "name", register.get("name")));
        out.put("sales", s.one("""
                SELECT COUNT(*) FILTER (WHERE status='COMPLETED') AS completed,COUNT(*) FILTER (WHERE status='VOIDED') AS voided,
                       COALESCE(SUM(total_amount) FILTER (WHERE status='COMPLETED'),0) AS total_amount,
                       COALESCE(SUM(net_amount) FILTER (WHERE status='COMPLETED'),0) AS net_amount,
                       COALESCE(SUM(tax_amount) FILTER (WHERE status='COMPLETED'),0) AS tax_amount,
                       COALESCE(SUM(discount_total) FILTER (WHERE status='COMPLETED'),0) AS discount_total,
                       COALESCE(SUM(cost_amount) FILTER (WHERE status='COMPLETED'),0) AS cost_amount,
                       COALESCE(SUM(total_amount) FILTER (WHERE status='VOIDED'),0) AS voided_amount
                FROM pos_sales WHERE tenant_id=? AND session_id=?""", t, sessionId));
        out.put("returns", s.one("""
                SELECT COUNT(*) FILTER (WHERE kind='RETURN') AS returns,COALESCE(SUM(total_amount) FILTER (WHERE kind='RETURN'),0) AS returned_amount,
                       COUNT(*) FILTER (WHERE kind='POST_VOID') AS post_voids
                FROM pos_returns WHERE tenant_id=? AND session_id=?""", t, sessionId));
        out.put("cash", s.one("""
                SELECT COALESCE(SUM(amount) FILTER (WHERE kind='IN'),0) AS cash_in,COALESCE(SUM(amount) FILTER (WHERE kind='OUT'),0) AS cash_out,
                       COUNT(*) FILTER (WHERE kind='NO_SALE') AS no_sales
                FROM pos_cash_movements WHERE tenant_id=? AND session_id=?""", t, sessionId));
        out.put(
                "voids",
                s.one(
                        "SELECT COUNT(*) AS events,COALESCE(SUM(amount),0) AS amount FROM pos_void_events WHERE tenant_id=? AND session_id=?",
                        t,
                        sessionId));
        out.put(
                "parked",
                s.one(
                                "SELECT COUNT(*) AS parked FROM pos_parked_sales WHERE tenant_id=? AND session_id=? AND status='PARKED'",
                                t,
                                sessionId)
                        .get("parked"));
        out.put(
                "overrides",
                s.list(
                        "SELECT action,COUNT(*) AS used FROM pos_overrides WHERE tenant_id=? AND session_id=? AND status='USED' GROUP BY action ORDER BY action",
                        t,
                        sessionId));
        if (!blind) {
            var methods = new ArrayList<Map<String, Object>>();
            for (var m : s.list("""
                    SELECT m.id,m.code,m.name,m.type,
                           COALESCE((SELECT SUM(t.amount) FROM pos_sale_tenders t JOIN pos_sales p ON p.tenant_id=t.tenant_id AND p.id=t.sale_id
                                     WHERE p.tenant_id=m.tenant_id AND p.session_id=? AND t.method_id=m.id),0) AS taken,
                           COALESCE((SELECT SUM(f.amount) FROM pos_refunds f JOIN pos_returns r ON r.tenant_id=f.tenant_id AND r.id=f.return_id
                                     WHERE r.tenant_id=m.tenant_id AND r.session_id=? AND f.method_id=m.id),0) AS refunded,
                           c.expected,c.counted,c.variance
                    FROM pos_payment_methods m
                    LEFT JOIN pos_session_counts c ON c.tenant_id=m.tenant_id AND c.method_id=m.id AND c.session_id=?
                    WHERE m.tenant_id=? ORDER BY m.sort_order,m.code""", sessionId, sessionId, sessionId, t)) {
                var row = new LinkedHashMap<String, Object>(m);
                row.put("net", dec(m.get("taken")).subtract(dec(m.get("refunded"))));
                if (dec(m.get("taken")).signum() != 0
                        || dec(m.get("refunded")).signum() != 0
                        || m.get("counted") != null) methods.add(row);
            }
            out.put("methods", methods);
            out.put("expected_cash", open ? ledger.drawer(a, sessionId) : session.get("expected_cash"));
            out.put("tax", s.list("""
                    SELECT COALESCE(c.code,'Untaxed') AS code,SUM(x.net) AS net_amount,SUM(x.tax) AS tax_amount FROM (
                      SELECT l.tax_code_id,l.net_amount AS net,l.tax_amount AS tax FROM pos_sale_lines l
                      JOIN pos_sales p ON p.tenant_id=l.tenant_id AND p.id=l.sale_id WHERE p.tenant_id=? AND p.session_id=?
                      UNION ALL
                      SELECT l.tax_code_id,-l.net_amount,-l.tax_amount FROM pos_return_lines l
                      JOIN pos_returns r ON r.tenant_id=l.tenant_id AND r.id=l.return_id WHERE r.tenant_id=? AND r.session_id=?) x
                    LEFT JOIN tax_codes c ON c.tenant_id=? AND c.id=x.tax_code_id
                    GROUP BY c.code ORDER BY c.code""", t, sessionId, t, sessionId, t));
        }
        out.put("offline", offline(t, sessionId, str(session, "register_id")));
        if (!open) out.put("counts", s.list("""
                    SELECT m.code,m.name,c.method_type,c.expected,c.counted,c.variance,c.denominations
                    FROM pos_session_counts c JOIN pos_payment_methods m ON m.tenant_id=c.tenant_id AND m.id=c.method_id
                    WHERE c.tenant_id=? AND c.session_id=? ORDER BY m.sort_order,m.code""", t, sessionId));
        return out;
    }

    /**
     * V123: the shift's offline sales (count, amount, and the cash of held sales posted after the count, which the
     * counted drawer leaves out), those still in the Offline sync review, and the sales the register's devices last
     * reported as waiting to sync.
     */
    private Map<String, Object> offline(String t, String sessionId, String registerId) {
        var out = new LinkedHashMap<String, Object>(s.one("""
                SELECT COUNT(*) FILTER (WHERE p.offline_no IS NOT NULL) AS sales,
                       COALESCE(SUM(p.total_amount) FILTER (WHERE p.offline_no IS NOT NULL),0) AS amount,
                       COALESCE(SUM(p.total_amount) FILTER (WHERE p.settled_after_close),0) AS settled_after_count
                FROM pos_sales p WHERE p.tenant_id=? AND p.session_id=? AND p.status='COMPLETED'""", t, sessionId));
        out.putAll(s.one("""
                SELECT COUNT(*) FILTER (WHERE o.status='HELD' AND o.review_status='OPEN') AS held,
                       COUNT(*) FILTER (WHERE o.review_status='OPEN') AS to_review
                FROM pos_offline_sales o WHERE o.tenant_id=? AND o.session_id=?""", t, sessionId));
        out.put(
                "waiting",
                s.db().queryForObject(
                                "SELECT COALESCE(SUM(queued),0) FROM pos_offline_blocks WHERE tenant_id=? AND register_id=? AND status='ACTIVE'",
                                Long.class,
                                t,
                                registerId));
        return out;
    }
}
