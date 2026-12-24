package lk.dexlanka.erp.dunning;

import static lk.dexlanka.erp.dunning.DunningRules.FINANCE;
import static lk.dexlanka.erp.dunning.DunningRules.SALES;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The dunning read model (V47). FINANCE and ADMIN read everything and preview runs; SALES reads levels, run history,
 * letters, a customer's dunning history, blocks, disputes and credit holds (as it reads receivables), but not the
 * preview.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class DunningQuery {
    static final List<String> STATUSES = List.of("active", "all");
    /** Most rows of the block, dispute and hold lists. */
    static final int LIST_LIMIT = 200;

    private final Store s;

    DunningQuery(Store s) {
        this.s = s;
    }

    /** The active levels in order and the placeholders their texts may use. */
    public Map<String, Object> levels(Actor a) {
        a.allow(FINANCE, SALES);
        var out = new LinkedHashMap<String, Object>();
        out.put(
                "items",
                DunningRules.levels(s, a.tenant()).stream()
                        .map(DunningRules.Level::row)
                        .toList());
        out.put("placeholders", DunningRules.PLACEHOLDERS);
        return out;
    }

    /**
     * The proposal as of {@code asOf} (default today): customers due for a letter with the proposed level and their
     * invoices, customers held back (blocked, below the minimum, nothing new to send) and disputed invoices.
     */
    public Map<String, Object> preview(Actor a, String asOf) {
        a.allow(FINANCE);
        var result = DunningRules.evaluate(s, a.tenant(), DunningRules.asOf(asOf));
        var out = new LinkedHashMap<String, Object>();
        out.put("asOf", result.asOf().toString());
        out.put("levels", result.levels().stream().map(DunningRules.Level::row).toList());
        out.put(
                "customers",
                result.proposals().stream().map(DunningRules.Proposal::row).toList());
        out.put("held_back", result.heldBack());
        out.put("disputed", result.disputed());
        var totals = new LinkedHashMap<String, Object>();
        totals.put("customers", result.proposals().size());
        totals.put("amount", result.total());
        totals.put(
                "holds",
                result.proposals().stream()
                        .filter(p -> p.level().placeHold() && !p.onHold())
                        .count());
        out.put("totals", totals);
        return out;
    }

    // ------------------------------------------------------------------ runs and letters

    /** Issued runs, newest first (keyset paged on created_at, id). */
    public Map<String, Object> runs(Actor a, int limit, String before) {
        a.allow(FINANCE, SALES);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String cursor = before == null || before.isBlank() ? null : before;
        var rows = s.list("""
                SELECT r.id,r.number,r.as_of::text AS as_of,r.letter_count,r.total_amount,r.holds_placed,r.notes,
                       r.created_at,u.name AS created_by_name
                FROM dunning_runs r JOIN users u ON u.id=r.created_by
                WHERE r.tenant_id=? AND in_company(r.company_id)
                  AND (?::text IS NULL OR (r.created_at,r.id) <
                       (SELECT c.created_at,c.id FROM dunning_runs c WHERE c.tenant_id=r.tenant_id AND in_company(c.company_id) AND c.id=?))
                ORDER BY r.created_at DESC,r.id DESC
                LIMIT ?""", a.tenant(), cursor, cursor, limit + 1);
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        out.put(
                "total",
                s.db().queryForObject(
                                "SELECT COUNT(*) FROM dunning_runs WHERE tenant_id=? AND in_company(dunning_runs.company_id)",
                                Long.class,
                                a.tenant()));
        return out;
    }

    /** One run: its header and one summary row per letter (customer, level, invoices, total, hold). */
    public Map<String, Object> run(Actor a, String id) {
        a.allow(FINANCE, SALES);
        var out = new LinkedHashMap<String, Object>();
        out.put("run", header(a, id));
        out.put("letters", s.list("""
                SELECT l.id,l.customer_id,l.customer_name AS customer,p.email,l.level_no,l.level_name,l.invoice_count,
                       l.total_amount,l.hold_placed,l.subject
                FROM dunning_letters l JOIN partners p ON p.tenant_id=l.tenant_id AND p.id=l.customer_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.run_id=?
                ORDER BY l.customer_name,l.id""", a.tenant(), id));
        return out;
    }

    /** Every letter of a run in full (rendered text and invoice lines), for printing and email drafts. */
    public Map<String, Object> letters(Actor a, String runId) {
        a.allow(FINANCE, SALES);
        var run = header(a, runId);
        var letters = s.list(
                LETTERS + " WHERE l.tenant_id=? AND l.run_id=? ORDER BY l.customer_name,l.id", a.tenant(), runId);
        withLines(a, letters);
        var out = new LinkedHashMap<String, Object>();
        out.put("run", run);
        out.put("company", company(a));
        out.put("letters", letters);
        return out;
    }

    /** One letter in full. */
    public Map<String, Object> letter(Actor a, String id) {
        a.allow(FINANCE, SALES);
        var letters = new ArrayList<Map<String, Object>>();
        letters.add(new LinkedHashMap<>(s.one(LETTERS + " WHERE l.tenant_id=? AND l.id=?", a.tenant(), id)));
        withLines(a, letters);
        var out = new LinkedHashMap<String, Object>();
        out.put("company", company(a));
        out.put("letter", letters.getFirst());
        return out;
    }

    private static final String LETTERS = """
            SELECT l.id,l.run_id,r.number AS run_number,r.as_of::text AS as_of,l.customer_id,l.customer_name AS customer,
                   l.billing_address,p.email,l.level_no,l.level_name,l.subject,l.body,l.invoice_count,l.total_amount,
                   l.hold_placed,l.created_at
            FROM dunning_letters l
            JOIN dunning_runs r ON in_company(l.company_id) AND r.tenant_id=l.tenant_id AND in_company(r.company_id) AND r.id=l.run_id
            JOIN partners p ON p.tenant_id=l.tenant_id AND p.id=l.customer_id""";

    private void withLines(Actor a, List<Map<String, Object>> letters) {
        if (letters.isEmpty()) return;
        var ids = new SqlArrayValue(
                "text", letters.stream().map(l -> str(l, "id")).toArray(String[]::new));
        var lines = s.list("""
                SELECT letter_id,invoice_id,invoice_number,invoice_date::text AS invoice_date,due_date::text AS due_date,
                       customer_reference,days_overdue,open_amount,level_no
                FROM dunning_letter_lines WHERE tenant_id=? AND in_company(dunning_letter_lines.company_id) AND letter_id = ANY(?::text[])
                ORDER BY due_date,invoice_number""", a.tenant(), ids);
        var byLetter = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (var l : lines)
            byLetter.computeIfAbsent(str(l, "letter_id"), k -> new ArrayList<>())
                    .add(l);
        for (var letter : letters) letter.put("lines", byLetter.getOrDefault(str(letter, "id"), List.of()));
    }

    private Map<String, Object> header(Actor a, String id) {
        return s.one("""
                SELECT r.id,r.number,r.as_of::text AS as_of,r.letter_count,r.total_amount,r.holds_placed,r.notes,
                       r.created_at,u.name AS created_by_name
                FROM dunning_runs r JOIN users u ON u.id=r.created_by
                WHERE r.tenant_id=? AND in_company(r.company_id) AND r.id=?""", a.tenant(), id);
    }

    private Map<String, Object> company(Actor a) {
        return s.one("SELECT name,currency FROM tenants WHERE id=?", a.tenant());
    }

    /** A run as CSV: one row per letter line (customer, level, invoice, dates, days overdue, open amount). */
    public String runCsv(Actor a, String id) {
        a.allow(FINANCE, SALES);
        var run = header(a, id);
        var rows = s.list("""
                SELECT l.customer_name,p.email,l.level_no,l.level_name,l.total_amount,l.hold_placed,
                       x.invoice_number,x.invoice_date::text AS invoice_date,x.due_date::text AS due_date,
                       x.customer_reference,x.days_overdue,x.open_amount
                FROM dunning_letters l
                JOIN partners p ON p.tenant_id=l.tenant_id AND p.id=l.customer_id
                JOIN dunning_letter_lines x ON x.tenant_id=l.tenant_id AND in_company(x.company_id) AND x.letter_id=l.id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.run_id=?
                ORDER BY l.customer_name,l.id,x.due_date,x.invoice_number""", a.tenant(), id);
        var out = new StringBuilder("﻿");
        out.append("Dunning run,")
                .append(cell(run.get("number")))
                .append("\r\nAs of,")
                .append(cell(run.get("as_of")))
                .append("\r\n\r\nCustomer,Email,Level,Level name,Invoice,Invoice date,Due date,Customer reference,"
                        + "Days overdue,Open amount,Letter total,Credit hold\r\n");
        for (var r : rows)
            out.append(String.join(
                            ",",
                            cell(r.get("customer_name")),
                            cell(r.get("email")),
                            String.valueOf(r.get("level_no")),
                            cell(r.get("level_name")),
                            cell(r.get("invoice_number")),
                            cell(r.get("invoice_date")),
                            cell(r.get("due_date")),
                            cell(r.get("customer_reference")),
                            String.valueOf(r.get("days_overdue")),
                            number(r.get("open_amount")),
                            number(r.get("total_amount")),
                            Boolean.TRUE.equals(r.get("hold_placed")) ? "Yes" : "No"))
                    .append("\r\n");
        return out.toString();
    }

    /** CSV text cell: quoted, with formula-like leading characters neutralized. */
    static String cell(Object value) {
        String raw = value == null ? "" : value.toString();
        if (!raw.isEmpty() && "=+-@\t\r".indexOf(raw.charAt(0)) >= 0) raw = "'" + raw;
        return "\"" + raw.replace("\"", "\"\"") + "\"";
    }

    private static String number(Object value) {
        return value == null ? "" : dec(value).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    // ------------------------------------------------------------------ customers

    /**
     * A customer's dunning history: the active hold, block and their history, every letter (newest first, up to 100)
     * and the customer's open overdue invoices with the level each has reached and any open dispute.
     */
    public Map<String, Object> customer(Actor a, String customerId) {
        a.allow(FINANCE, SALES);
        var customer = s.one(
                "SELECT id,name,email,billing_address,active FROM partners WHERE tenant_id=? AND id=? AND type='CUSTOMER'",
                a.tenant(),
                customerId);
        var out = new LinkedHashMap<String, Object>();
        out.put("customer", customer);
        var holds = s.list(
                HOLDS + " WHERE h.tenant_id=? AND h.customer_id=? ORDER BY h.placed_at DESC,h.id DESC LIMIT 50",
                a.tenant(),
                customerId);
        out.put(
                "hold",
                holds.stream()
                        .filter(h -> h.get("lifted_at") == null)
                        .findFirst()
                        .orElse(null));
        out.put("holds", holds);
        var blocks = s.list(
                BLOCKS + " WHERE b.tenant_id=? AND b.customer_id=? ORDER BY b.created_at DESC,b.id DESC LIMIT 50",
                Store.today(),
                a.tenant(),
                customerId);
        out.put(
                "block",
                blocks.stream()
                        .filter(b -> Boolean.TRUE.equals(b.get("active")))
                        .findFirst()
                        .orElse(null));
        out.put("blocks", blocks);
        out.put("letters", s.list("""
                SELECT l.id,l.run_id,r.number AS run_number,r.as_of::text AS as_of,l.level_no,l.level_name,l.subject,
                       l.invoice_count,l.total_amount,l.hold_placed,l.created_at,u.name AS created_by_name
                FROM dunning_letters l
                JOIN dunning_runs r ON r.tenant_id=l.tenant_id AND in_company(r.company_id) AND r.id=l.run_id
                JOIN users u ON u.id=r.created_by
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.customer_id=?
                ORDER BY l.created_at DESC,l.id DESC
                LIMIT 100""", a.tenant(), customerId));
        var today = Store.today();
        out.put("invoices", s.list("""
                SELECT i.id,i.number,i.invoice_date::text AS invoice_date,i.due_date::text AS due_date,i.open_amount,
                       GREATEST(?::date-i.due_date,0) AS days_overdue,
                       COALESCE((SELECT MAX(x.level_no) FROM dunning_letter_lines x
                                 WHERE x.tenant_id=i.tenant_id AND in_company(x.company_id) AND x.invoice_id=i.id),0) AS level_no,
                       d.id AS dispute_id,d.note AS dispute_note,d.opened_at AS disputed_at
                FROM customer_invoices i
                LEFT JOIN dunning_disputes d ON d.tenant_id=i.tenant_id AND in_company(d.company_id) AND d.invoice_id=i.id AND d.resolved_at IS NULL
                WHERE i.tenant_id=? AND in_company(i.company_id) AND i.customer_id=? AND i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0
                ORDER BY i.due_date,i.number
                LIMIT 200""", today, a.tenant(), customerId));
        return out;
    }

    /** Whether a customer is on dunning credit hold now (the sales order drawer's warning). */
    public Map<String, Object> hold(Actor a, String customerId) {
        a.allow(FINANCE, SALES);
        var customer = s.one(
                "SELECT id,name FROM partners WHERE tenant_id=? AND id=? AND type='CUSTOMER'", a.tenant(), customerId);
        var holds = s.list(
                HOLDS + " WHERE h.tenant_id=? AND h.customer_id=? AND h.lifted_at IS NULL", a.tenant(), customerId);
        var out = new LinkedHashMap<String, Object>();
        out.put("customer_id", customer.get("id"));
        out.put("customer", customer.get("name"));
        out.put("dunning_hold", !holds.isEmpty());
        out.put("hold", holds.isEmpty() ? null : holds.getFirst());
        return out;
    }

    // ------------------------------------------------------------------ blocks, disputes, holds

    private static final String BLOCKS = """
            SELECT b.id,b.customer_id,p.name AS customer,b.reason,b.until_date::text AS until_date,b.created_at,
                   cu.name AS created_by_name,b.ended_at,eu.name AS ended_by_name,b.end_reason,
                   (b.ended_at IS NULL AND b.until_date>=?) AS active
            FROM dunning_blocks b
            JOIN partners p ON in_company(b.company_id) AND p.tenant_id=b.tenant_id AND p.id=b.customer_id
            JOIN users cu ON cu.id=b.created_by
            LEFT JOIN users eu ON eu.id=b.ended_by""";

    private static final String HOLDS = """
            SELECT h.id,h.customer_id,p.name AS customer,h.letter_id,l.run_id,r.number AS run_number,h.level_no,h.level_name,
                   h.placed_at,pu.name AS placed_by_name,h.lifted_at,lu.name AS lifted_by_name,h.lift_reason,
                   customer_open_balance(h.tenant_id,h.customer_id) AS open_balance,
                   (SELECT COALESCE(SUM(i.open_amount),0) FROM customer_invoices i
                    WHERE i.tenant_id=h.tenant_id AND in_company(i.company_id) AND i.customer_id=h.customer_id
                      AND i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0
                      AND i.due_date<(now() AT TIME ZONE 'Asia/Colombo')::date) AS overdue_amount
            FROM dunning_holds h
            JOIN partners p ON in_company(h.company_id) AND p.tenant_id=h.tenant_id AND p.id=h.customer_id
            JOIN dunning_letters l ON l.tenant_id=h.tenant_id AND in_company(l.company_id) AND l.id=h.letter_id
            JOIN dunning_runs r ON r.tenant_id=l.tenant_id AND in_company(r.company_id) AND r.id=l.run_id
            JOIN users pu ON pu.id=h.placed_by
            LEFT JOIN users lu ON lu.id=h.lifted_by""";

    /** Dunning blocks: {@code active} (default; not ended and lasting until today or later) or {@code all}. */
    public Map<String, Object> blocks(Actor a, String status) {
        a.allow(FINANCE, SALES);
        boolean active = status(status);
        return Map.of(
                "items",
                s.list(
                        BLOCKS + " WHERE b.tenant_id=?"
                                + (active ? " AND b.ended_at IS NULL AND b.until_date>=?" : " AND ?::date IS NOT NULL")
                                + " ORDER BY b.created_at DESC,b.id DESC LIMIT " + LIST_LIMIT,
                        Store.today(),
                        a.tenant(),
                        Store.today()));
    }

    /** Invoice disputes: {@code active} (default; open) or {@code all}. */
    public Map<String, Object> disputes(Actor a, String status) {
        a.allow(FINANCE, SALES);
        boolean active = status(status);
        return Map.of(
                "items",
                s.list(
                        """
                        SELECT d.id,d.invoice_id,i.number,d.customer_id,p.name AS customer,i.due_date::text AS due_date,
                               i.open_amount,i.status AS invoice_status,d.note,d.opened_at,ou.name AS opened_by_name,
                               d.resolved_at,ru.name AS resolved_by_name,d.resolution
                        FROM dunning_disputes d
                        JOIN customer_invoices i ON i.tenant_id=d.tenant_id AND in_company(i.company_id) AND i.id=d.invoice_id
                        JOIN partners p ON p.tenant_id=d.tenant_id AND p.id=d.customer_id
                        JOIN users ou ON ou.id=d.opened_by
                        LEFT JOIN users ru ON ru.id=d.resolved_by
                        WHERE d.tenant_id=? AND in_company(d.company_id)"""
                                + (active ? " AND d.resolved_at IS NULL" : "")
                                + " ORDER BY d.opened_at DESC,d.id DESC LIMIT " + LIST_LIMIT,
                        a.tenant()));
    }

    /** Credit holds: {@code active} (default; not lifted) or {@code all}, with the customer's overdue amount now. */
    public Map<String, Object> holds(Actor a, String status) {
        a.allow(FINANCE, SALES);
        boolean active = status(status);
        return Map.of(
                "items",
                s.list(
                        HOLDS + " WHERE h.tenant_id=?" + (active ? " AND h.lifted_at IS NULL" : "")
                                + " ORDER BY h.placed_at DESC,h.id DESC LIMIT " + LIST_LIMIT,
                        a.tenant()));
    }

    private static boolean status(String status) {
        String value = status == null || status.isBlank() ? "active" : status;
        require(STATUSES.contains(value), "Use status active or all");
        return value.equals("active");
    }
}
