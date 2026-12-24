package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V118 reads: the transfer methods the till offers (with the suggested reference), the transfer list and detail (a
 * cashier: their own tenders), and for finance the settings and the bank credits that could verify a transfer.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class PosTransferQuery {
    static final List<String> STATUSES = List.of("PENDING", "OVERDUE", "VERIFIED", "REJECTED", "EXPIRED", "REFUNDED");
    private static final DateTimeFormatter YYMMDD = DateTimeFormatter.ofPattern("yyMMdd");
    /** Candidate credits listed for one transfer. */
    static final int CANDIDATES = 20;

    private static final String ROW = """
            SELECT t.id,t.number,t.status,(t.status='PENDING' AND t.expires_on<?) AS overdue,t.amount,t.reference,
                   t.business_date::text AS business_date,t.expires_on::text AS expires_on,t.created_at,
                   t.sale_id,p.number AS sale_number,t.session_id,ss.number AS session_number,
                   t.register_id,g.code AS register_code,g.name AS register_name,
                   t.method_id,m.name AS method_name,t.cashier_id,cu.name AS cashier_name,
                   t.bank_account_id,b.bank_name,b.account_last4,
                   du.name AS decided_by_name,t.decided_at,t.decided_on::text AS decided_on,t.note,
                   t.statement_line_id,t.bank_amount,t.difference,t.reference_matched,t.entry_id
            FROM pos_bank_transfers t
            JOIN pos_sales p ON p.tenant_id=t.tenant_id AND p.id=t.sale_id
            JOIN pos_sessions ss ON ss.tenant_id=t.tenant_id AND ss.id=t.session_id
            JOIN pos_registers g ON g.tenant_id=t.tenant_id AND g.id=t.register_id
            JOIN pos_payment_methods m ON m.tenant_id=t.tenant_id AND m.id=t.method_id
            JOIN users cu ON cu.id=t.cashier_id
            JOIN bank_accounts b ON b.tenant_id=t.tenant_id AND b.id=t.bank_account_id
            LEFT JOIN users du ON du.id=t.decided_by
            WHERE t.tenant_id=?""";

    private final Store s;
    private final PosAccess access;
    private final PosTransferService transfers;
    private final WarehouseScope scope;

    PosTransferQuery(Store s, PosAccess access, PosTransferService transfers, WarehouseScope scope) {
        this.s = s;
        this.access = access;
        this.transfers = transfers;
        this.scope = scope;
    }

    // ------------------------------------------------------------------ till

    /**
     * Active bank transfer methods with verification on, with their bank account and checkout hint; for a session the
     * actor may see, the reference format rendered for its register and business date ({@code suggested_reference}).
     */
    public Map<String, Object> methods(Actor a, String sessionId) {
        a.allow(PosAccess.TILL);
        String registerCode = null;
        LocalDate day = null;
        long next = 0;
        if (!blank(sessionId)) {
            var session = access.session(a, sessionId, false);
            var register = access.register(a, str(session, "register_id"), false);
            registerCode = str(register, "code");
            day = PosAccess.businessDate(session);
            next = 1
                    + s.db().queryForObject(
                                    "SELECT COUNT(*) FROM pos_bank_transfers WHERE tenant_id=? AND register_id=? AND business_date=?",
                                    Long.class,
                                    a.tenant(),
                                    register.get("id"),
                                    day);
        }
        var items = new ArrayList<Map<String, Object>>();
        for (var r : s.list("""
                SELECT m.id AS method_id,m.code,m.name,x.bank_account_id,b.bank_name,b.account_last4,x.reference_format,
                       x.reference_hint
                FROM pos_transfer_settings x
                JOIN pos_payment_methods m ON m.tenant_id=x.tenant_id AND m.id=x.method_id
                JOIN bank_accounts b ON b.tenant_id=x.tenant_id AND b.id=x.bank_account_id
                WHERE x.tenant_id=? AND x.enabled AND m.active
                ORDER BY m.sort_order,m.code""", a.tenant())) {
            var row = new LinkedHashMap<String, Object>(r);
            String format = str(r, "reference_format");
            row.put(
                    "suggested_reference",
                    registerCode == null || format.isEmpty() ? null : render(format, registerCode, day, next));
            items.add(row);
        }
        return Map.of("items", items);
    }

    /** The format with {REGISTER}, {DATE} (yyMMdd) and {SEQ} (three digits or more) filled in. */
    static String render(String format, String registerCode, LocalDate day, long seq) {
        String out = format.replace("{REGISTER}", registerCode)
                .replace("{DATE}", day.format(YYMMDD))
                .replace("{SEQ}", String.format("%03d", seq));
        return out.length() > 80 ? out.substring(0, 80) : out;
    }

    // ------------------------------------------------------------------ list and detail

    public Map<String, Object> list(
            Actor a, String status, String sessionId, String registerId, String q, int limit, String before) {
        a.allow(PosAccess.READERS);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String wanted = blank(status) ? "ALL" : status.strip().toUpperCase(java.util.Locale.ROOT);
        require(wanted.equals("ALL") || STATUSES.contains(wanted), "Unknown transfer status " + status);
        LocalDate today = Store.today();
        var sql = new StringBuilder(ROW);
        var args = new ArrayList<Object>();
        args.add(today);
        args.add(a.tenant());
        var snapshot = scope.snapshot(a);
        sql.append(" AND COALESCE(g.warehouse_id = ANY(?::text[]), true)");
        args.add(snapshot.warehouseIds());
        if (PosAccess.cashier(a)) {
            sql.append(" AND t.cashier_id=?");
            args.add(a.id());
        }
        switch (wanted) {
            case "ALL" -> {}
            case "OVERDUE" -> {
                sql.append(" AND t.status='PENDING' AND t.expires_on<?");
                args.add(today);
            }
            default -> {
                sql.append(" AND t.status=?");
                args.add(wanted);
            }
        }
        if (!blank(sessionId)) {
            sql.append(" AND t.session_id=?");
            args.add(sessionId);
        }
        if (!blank(registerId)) {
            sql.append(" AND t.register_id=?");
            args.add(registerId);
        }
        if (!blank(q)) {
            String like = "%" + q.strip().toLowerCase(java.util.Locale.ROOT) + "%";
            sql.append(" AND (lower(t.number) LIKE ? OR lower(t.reference) LIKE ? OR lower(p.number) LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (!blank(before)) {
            sql.append(" AND (t.created_at,t.id) < (SELECT y.created_at,y.id FROM pos_bank_transfers y"
                    + " WHERE y.tenant_id=t.tenant_id AND y.id=?)");
            args.add(before);
        }
        sql.append(" ORDER BY t.created_at DESC,t.id DESC LIMIT ?");
        args.add(limit + 1);
        var rows = s.list(sql.toString(), args.toArray());
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        return out;
    }

    public Map<String, Object> detail(Actor a, String id) {
        a.allow(PosAccess.READERS);
        var t = transfers.transfer(a, id, false);
        var out = new LinkedHashMap<String, Object>(row(a, id));
        out.put(
                "statement_line",
                t.get("statement_line_id") == null
                        ? null
                        : s.one(
                                "SELECT id,txn_date::text AS txn_date,description,reference,amount FROM bank_statement_lines WHERE tenant_id=? AND id=?",
                                a.tenant(),
                                t.get("statement_line_id")));
        if (t.get("entry_id") != null) {
            out.put(
                    "entry_reference",
                    s.one(
                                    "SELECT reference FROM journal_entries WHERE tenant_id=? AND in_company(journal_entries.company_id) AND id=?",
                                    a.tenant(),
                                    t.get("entry_id"))
                            .get("reference"));
            out.put(
                    "journal",
                    s.list(
                            "SELECT account,debit,credit FROM journal_lines WHERE tenant_id=? AND in_company(journal_lines.company_id) AND entry_id=? ORDER BY debit DESC,account",
                            a.tenant(),
                            t.get("entry_id")));
        } else {
            out.put("entry_reference", null);
            out.put("journal", List.of());
        }
        boolean reviewer = a.role().equals("ADMIN") || a.role().equals(PosTransferService.REVIEWER);
        out.put("may_decide", reviewer && str(t, "status").equals("PENDING") && !a.id().equals(t.get("cashier_id")));
        return out;
    }

    private Map<String, Object> row(Actor a, String id) {
        return s.one(ROW + " AND t.id=?", Store.today(), a.tenant(), id);
    }

    // ------------------------------------------------------------------ finance

    /** Every BANK method with its verification settings (defaults when never configured), bank and loss accounts. */
    public Map<String, Object> settings(Actor a) {
        a.allow(PosTransferService.REVIEWER);
        var items = s.list("""
                SELECT m.id AS method_id,m.code,m.name,m.active,m.account,COALESCE(x.enabled,false) AS enabled,
                       x.bank_account_id,b.bank_name,b.account_last4,COALESCE(x.settle_account,m.account) AS settle_account,
                       COALESCE(x.reference_format,?) AS reference_format,COALESCE(x.reference_hint,'') AS reference_hint,
                       COALESCE(x.amount_tolerance,0) AS amount_tolerance,COALESCE(x.match_window_days,3) AS match_window_days,
                       COALESCE(x.expiry_days,7) AS expiry_days,COALESCE(x.loss_account,?) AS loss_account,x.updated_at,
                       (SELECT COUNT(*) FROM pos_bank_transfers t WHERE t.tenant_id=m.tenant_id AND t.method_id=m.id
                          AND t.status='PENDING') AS pending
                FROM pos_payment_methods m
                LEFT JOIN pos_transfer_settings x ON x.tenant_id=m.tenant_id AND x.method_id=m.id
                LEFT JOIN bank_accounts b ON b.tenant_id=x.tenant_id AND b.id=x.bank_account_id
                WHERE m.tenant_id=? AND m.type='BANK'
                ORDER BY m.sort_order,m.code""", PosTransferService.DEFAULT_FORMAT, PosTransferService.DEFAULT_LOSS, a.tenant());
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("bank_accounts", s.list("""
                        SELECT b.id,b.bank_name,b.account_last4,g.code AS account_code FROM bank_accounts b
                        JOIN gl_accounts g ON g.tenant_id=b.tenant_id AND g.id=b.gl_account_id
                        WHERE b.tenant_id=? AND b.active ORDER BY b.bank_name,b.account_last4""", a.tenant()));
        out.put(
                "loss_accounts",
                s.list(
                        "SELECT code,name FROM gl_accounts WHERE tenant_id=? AND type='EXPENSE' AND postable AND active ORDER BY code",
                        a.tenant()));
        return out;
    }

    /**
     * Credits that could verify the transfer: money into its bank account, not matched and without a journal, not used
     * by another transfer, after the account's opening date, within the date window and the amount tolerance; best
     * first.
     */
    public Map<String, Object> candidates(Actor a, String id) {
        a.allow(PosTransferService.REVIEWER);
        var t = transfers.transfer(a, id, false);
        var settings = s.one(
                "SELECT * FROM pos_transfer_settings WHERE tenant_id=? AND method_id=?",
                a.tenant(),
                t.get("method_id"));
        LocalDate sold = LocalDate.parse(str(t, "business_day"));
        int window = ((Number) settings.get("match_window_days")).intValue();
        BigDecimal tolerance = dec(settings.get("amount_tolerance"));
        BigDecimal amount = dec(t.get("amount"));
        LocalDate from = sold.minusDays(window);
        LocalDate to = sold.plusDays(window);
        var items = new ArrayList<Map<String, Object>>();
        if (str(t, "status").equals("PENDING")) {
            for (var l : s.list("""
                    SELECT l.id,l.txn_date::text AS txn_date,l.description,l.reference,l.amount
                    FROM bank_statement_lines l
                    JOIN bank_accounts b ON b.tenant_id=l.tenant_id AND b.id=l.bank_account_id
                    WHERE l.tenant_id=? AND l.bank_account_id=? AND l.amount>0 AND l.match_id IS NULL AND l.journal_id IS NULL
                      AND l.txn_date>b.opening_date AND l.txn_date BETWEEN ? AND ? AND abs(l.amount-?)<=?
                      AND NOT EXISTS (SELECT 1 FROM pos_bank_transfers x WHERE x.tenant_id=l.tenant_id AND x.statement_line_id=l.id)
                    ORDER BY l.txn_date,l.id LIMIT 500""", a.tenant(), t.get("bank_account_id"), from, to, amount, tolerance)) {
                var row = new LinkedHashMap<String, Object>(l);
                BigDecimal difference = Store.money(dec(l.get("amount")).subtract(amount));
                boolean matched = PosTransferService.referenceMatches(
                        str(t, "reference"), str(l, "reference"), str(l, "description"));
                long days = Math.abs(LocalDate.parse(str(l, "txn_date")).toEpochDay() - sold.toEpochDay());
                row.put("difference", difference);
                row.put("days", days);
                row.put("reference_matched", matched);
                row.put("score", PosTransferService.score(difference, matched, days));
                items.add(row);
            }
            items.sort(Comparator.comparingInt((Map<String, Object> r) -> (Integer) r.get("score"))
                    .reversed()
                    .thenComparing(r -> str(r, "txn_date"))
                    .thenComparing(r -> str(r, "id")));
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("transfer", row(a, id));
        out.put("window", Map.of("from", from.toString(), "to", to.toString()));
        out.put("tolerance", tolerance);
        out.put("items", items.size() > CANDIDATES ? items.subList(0, CANDIDATES) : items);
        return out;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }
}
