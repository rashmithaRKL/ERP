package lk.dexlanka.erp.payments;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V127 card terminal end-of-day settlement (MB-27d card lifecycle): the terminal's batch total and count for a register
 * and business date, against the till's card tenders of that day less card refunds of returns dated that day (voided
 * receipts excluded). MATCHED when equal; otherwise DIFFERENCE with a note, and the MB-27f daily reconciliation flags it
 * (it recomputes the till side, so a later void or return shows up too). A recount supersedes the day's record.
 */
@Service
public class CardSettlements {
    static final String[] ROLES = {"SALES", "FINANCE"};

    /** The till's card total and count of a register and business date. */
    static final String TILL = """
            SELECT COALESCE((SELECT SUM(t.amount) FROM pos_sale_tenders t
                             JOIN pos_sales x ON x.tenant_id=t.tenant_id AND x.id=t.sale_id
                             WHERE t.tenant_id=? AND x.register_id=? AND x.business_date=? AND x.status='COMPLETED'
                               AND t.type='CARD'),0)
                 - COALESCE((SELECT SUM(f.amount) FROM pos_refunds f
                             JOIN pos_returns r ON r.tenant_id=f.tenant_id AND r.id=f.return_id
                             WHERE f.tenant_id=? AND r.register_id=? AND r.business_date=? AND f.type='CARD'),0) AS total,
                   (SELECT COUNT(*) FROM pos_sale_tenders t
                    JOIN pos_sales x ON x.tenant_id=t.tenant_id AND x.id=t.sale_id
                    WHERE t.tenant_id=? AND x.register_id=? AND x.business_date=? AND x.status='COMPLETED'
                      AND t.type='CARD') AS count""";

    private final Store s;
    private final CardTerminalGateway terminals;

    CardSettlements(Store s, CardTerminalGateway terminals) {
        this.s = s;
        this.terminals = terminals;
    }

    /** The till's card side of a register and day, the terminals its tenders name and any batch already recorded. */
    @Transactional(readOnly = true)
    public Map<String, Object> preview(Actor a, String registerId, String businessDate) {
        a.allow(ROLES);
        LocalDate day = day(businessDate);
        var register =
                s.one("SELECT id,code,name FROM pos_registers WHERE tenant_id=? AND id=?", a.tenant(), registerId);
        var till = till(a, registerId, day);
        var out = new LinkedHashMap<String, Object>();
        out.put("register", register);
        out.put("business_date", day.toString());
        out.put("till_total", till.get("total"));
        out.put("till_count", till.get("count"));
        out.put("terminals", s.db().queryForList("""
                        SELECT DISTINCT t.terminal_id FROM pos_sale_tenders t
                        JOIN pos_sales x ON x.tenant_id=t.tenant_id AND x.id=t.sale_id
                        WHERE t.tenant_id=? AND x.register_id=? AND x.business_date=? AND t.type='CARD'
                          AND t.terminal_id IS NOT NULL ORDER BY 1""", String.class, a.tenant(), registerId, day));
        var current = s.list("""
                SELECT * FROM pos_card_settlements
                WHERE tenant_id=? AND register_id=? AND business_date=? AND status<>'SUPERSEDED'""", a.tenant(), registerId, day);
        out.put("current", current.isEmpty() ? null : current.getFirst());
        return out;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> list(Actor a, String from, String to, String registerId) {
        a.allow(ROLES);
        LocalDate end = to == null || to.isBlank() ? Store.today() : day(to);
        LocalDate start = from == null || from.isBlank() ? end.minusDays(30) : day(from);
        var args = new ArrayList<Object>();
        args.add(a.tenant());
        args.add(start);
        args.add(end);
        String filter = "";
        if (registerId != null && !registerId.isBlank()) {
            filter = " AND c.register_id=?";
            args.add(registerId);
        }
        return Map.of("items", s.list("""
                        SELECT c.id,c.number,c.register_id,r.code AS register_code,r.name AS register_name,c.business_date,
                               c.terminal_id,c.batch_number,c.batch_total,c.batch_count,c.till_total,c.till_count,c.difference,
                               c.status,c.note,c.source,u.name AS recorded_by,c.recorded_at,c.superseded_at
                        FROM pos_card_settlements c
                        JOIN pos_registers r ON r.tenant_id=c.tenant_id AND r.id=c.register_id
                        LEFT JOIN users u ON u.tenant_id=c.tenant_id AND u.id=c.recorded_by
                        WHERE c.tenant_id=? AND c.business_date BETWEEN ? AND ?""" + filter + """
                         ORDER BY c.business_date DESC,r.code,c.recorded_at DESC""", args.toArray()));
    }

    @Transactional
    public Map<String, Object> record(Actor a, PaymentsCommands.CardSettlement c, String key) {
        a.allow(ROLES);
        return s.once(a, key, "pos-card-settlement", c, () -> {
            LocalDate day = LocalDate.parse(c.businessDate());
            require(!day.isAfter(Store.today()), "A terminal batch cannot be for a future day");
            var register = s.one(
                    "SELECT id,code FROM pos_registers WHERE tenant_id=? AND id=? FOR UPDATE",
                    a.tenant(),
                    c.registerId());
            var till = till(a, c.registerId(), day);
            BigDecimal tillTotal = dec(till.get("total")).setScale(2, RoundingMode.HALF_UP);
            int tillCount = ((Number) till.get("count")).intValue();
            String source = "MANUAL";
            BigDecimal batchTotal = c.batchTotal().setScale(2, RoundingMode.HALF_UP);
            int batchCount = c.batchCount();
            String batchNumber = c.batchNumber();
            Optional<CardTerminalGateway.Batch> reported = terminals.batch(a.tenant(), c.terminalId(), day);
            if (reported.isPresent()) {
                source = "TERMINAL";
                batchTotal = reported.get().total().setScale(2, RoundingMode.HALF_UP);
                batchCount = reported.get().count();
                batchNumber = reported.get().batchNumber();
            }
            BigDecimal difference = batchTotal.subtract(tillTotal);
            String note =
                    c.note() == null || c.note().isBlank() ? null : c.note().strip();
            require(
                    difference.signum() == 0 || (note != null && note.length() >= 3),
                    "The terminal batch differs from the till's card payments by " + PaymentIntents.rs(difference)
                            + "; explain the difference in a note");
            s.db().update("""
                    UPDATE pos_card_settlements SET status='SUPERSEDED',superseded_at=clock_timestamp()
                    WHERE tenant_id=? AND register_id=? AND business_date=? AND status<>'SUPERSEDED'""", a.tenant(), c.registerId(), day);
            String id = Store.id();
            String number = s.number(a, "CST");
            String status = difference.signum() == 0 ? "MATCHED" : "DIFFERENCE";
            s.db().update(
                            """
                            INSERT INTO pos_card_settlements(id,tenant_id,number,register_id,business_date,terminal_id,batch_number,
                                batch_total,batch_count,till_total,till_count,difference,status,note,source,recorded_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            number,
                            c.registerId(),
                            day,
                            c.terminalId(),
                            batchNumber,
                            batchTotal,
                            batchCount,
                            tillTotal,
                            tillCount,
                            difference,
                            status,
                            note,
                            source,
                            a.id());
            s.audit(
                    a,
                    "POS_CARD_SETTLEMENT_RECORDED",
                    number,
                    str(register, "code") + " " + day + " terminal " + c.terminalId() + " batch " + batchNumber + ": "
                            + PaymentIntents.rs(batchTotal) + " against till " + PaymentIntents.rs(tillTotal)
                            + (difference.signum() == 0
                                    ? " (matched)"
                                    : " (difference " + PaymentIntents.rs(difference) + ")"),
                    "POS_CARD_SETTLEMENT",
                    id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("status", status);
            out.put("till_total", tillTotal);
            out.put("batch_total", batchTotal);
            out.put("difference", difference);
            return out;
        });
    }

    /** A day from a query parameter: 400, not 500, when it is not a date. */
    private static LocalDate day(String value) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a valid date (YYYY-MM-DD)");
        }
    }

    private Map<String, Object> till(Actor a, String registerId, LocalDate day) {
        return s.one(TILL, a.tenant(), registerId, day, a.tenant(), registerId, day, a.tenant(), registerId, day);
    }
}
