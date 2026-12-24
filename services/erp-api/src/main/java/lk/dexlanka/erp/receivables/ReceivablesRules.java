package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Shared receivables rules (V26): roles, money to the cent, dates, invoice settlement status and journal building. */
final class ReceivablesRules {
    /** Post invoices, credit notes and receipts (ADMIN passes every {@code Actor.allow} check as well). */
    static final String FINANCE = "FINANCE";
    /** Prepare draft invoices and read every receivables document, statement and ageing. */
    static final String SALES = "SALES";

    static final String AR = "ACCOUNTS_RECEIVABLE";
    static final String REVENUE = "SALES_REVENUE";
    static final String RETURNS = "SALES_RETURNS";
    static final String ADVANCES = "CUSTOMER_ADVANCES";
    static final String BANK = "BANK";

    /** Statuses of a posted invoice with something still open. */
    static final List<String> OPEN = List.of("POSTED", "PARTLY_PAID");

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private ReceivablesRules() {}

    /** Rounds to the cent (HALF_UP), the scale of every receivables amount. */
    static BigDecimal cents(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    /** {@code quantity / factor x price x (100 - discount) / 100}, rounded once to the cent. */
    static BigDecimal lineAmount(BigDecimal quantity, BigDecimal factor, BigDecimal price, BigDecimal discount) {
        return cents(quantity.multiply(price)
                .multiply(HUNDRED.subtract(discount))
                .divide(HUNDRED.multiply(factor), 20, RoundingMode.HALF_UP));
    }

    /** A yyyy-MM-dd date (400 otherwise). */
    static LocalDate date(String value, String what) {
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeException | NullPointerException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a valid yyyy-MM-dd " + what);
        }
    }

    /** An optional yyyy-MM-dd date (null when blank). */
    static LocalDate optionalDate(String value, String what) {
        return value == null || value.isBlank() ? null : date(value, what);
    }

    /** 409 when {@code date} is after today's business date. */
    static void notFuture(LocalDate date, String what) {
        require(!date.isAfter(Store.today()), what + " cannot be dated in the future");
    }

    /** {@code Rs. 1,234.50} for audit details and messages. */
    static String rs(BigDecimal value) {
        return "Rs. " + String.format(Locale.ROOT, "%,.2f", cents(value));
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** Candidates tried before {@link #number} gives up. */
    static final int NUMBER_ATTEMPTS = 20;

    /**
     * MB-27c: a document number such as {@code INV-2026-1A2B3C} that {@code table} does not hold yet. {@link
     * Store#number} draws 6 random hex characters, so a busy workspace meets a repeat within a year; the {@code
     * UNIQUE (tenant_id, number)} key would then refuse the whole command. The caller holds the tenant lock ({@link
     * Store#once}), so the check cannot race another command of the workspace.
     */
    static String number(Store s, Actor a, String prefix, String table) {
        return number(s, a, table, () -> s.number(a, prefix));
    }

    static String number(Store s, Actor a, String table, Supplier<String> candidates) {
        for (int attempt = 0; attempt < NUMBER_ATTEMPTS; attempt++) {
            String candidate = candidates.get();
            if (s.list("SELECT 1 FROM " + table + " WHERE tenant_id=? AND number=?", a.tenant(), candidate)
                    .isEmpty()) return candidate;
        }
        throw new IllegalStateException("Could not allocate a unique document number in " + table);
    }

    /** The tenant's customer {@code id} (404 for another tenant's partner or a supplier). */
    static Map<String, Object> customer(Store s, Actor a, String id) {
        return s.one("SELECT * FROM partners WHERE tenant_id=? AND id=? AND type='CUSTOMER'", a.tenant(), id);
    }

    /**
     * The settlement status of a posted invoice from its gross, credited and settled amounts ({@code settled}: paid
     * plus, since V46, written off: a write-off settles an invoice like an allocation).
     */
    static String settlement(BigDecimal gross, BigDecimal credited, BigDecimal settled) {
        boolean open = gross.subtract(credited).subtract(settled).signum() > 0;
        if (open) return settled.signum() > 0 ? "PARTLY_PAID" : "POSTED";
        return settled.signum() > 0 ? "PAID" : "CREDITED";
    }

    /**
     * Adds {@code paid} and {@code credited} to a posted invoice (locked by the caller) and re-derives its status.
     * Returns the new status.
     */
    static String settle(Store s, Actor a, String invoiceId, BigDecimal paid, BigDecimal credited) {
        return settle(s, a, invoiceId, paid, credited, BigDecimal.ZERO);
    }

    /**
     * V46: adds {@code paid}, {@code credited} and {@code writtenOff} (negative on a reversal) to a posted invoice
     * (locked by the caller) and re-derives its status. Returns the new status.
     */
    static String settle(
            Store s, Actor a, String invoiceId, BigDecimal paid, BigDecimal credited, BigDecimal writtenOff) {
        var inv = s.one(
                "SELECT gross_amount,credited_amount,paid_amount,written_off_amount FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND id=?",
                a.tenant(),
                invoiceId);
        BigDecimal newPaid = dec(inv.get("paid_amount")).add(paid);
        BigDecimal newCredited = dec(inv.get("credited_amount")).add(credited);
        BigDecimal newWrittenOff = dec(inv.get("written_off_amount")).add(writtenOff);
        String status = settlement(dec(inv.get("gross_amount")), newCredited, newPaid.add(newWrittenOff));
        s.db().update(
                        "UPDATE customer_invoices SET paid_amount=?,credited_amount=?,written_off_amount=?,status=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                        newPaid,
                        newCredited,
                        newWrittenOff,
                        status,
                        a.id(),
                        a.tenant(),
                        invoiceId);
        return status;
    }

    /**
     * Posts one balanced SYSTEM entry from signed amounts per account (debit positive, credit negative; amounts of one
     * account are netted, zeros dropped). Returns the entry id, or null when nothing is left to post.
     */
    static String journal(
            Store s, Actor a, String reference, String description, LocalDate date, Map<String, BigDecimal> signed) {
        var lines = new ArrayList<Store.JournalLine>();
        for (var e : signed.entrySet()) {
            BigDecimal v = Store.money(e.getValue());
            if (v.signum() > 0) lines.add(new Store.JournalLine(e.getKey(), v, BigDecimal.ZERO, null));
            else if (v.signum() < 0) lines.add(new Store.JournalLine(e.getKey(), BigDecimal.ZERO, v.negate(), null));
        }
        if (lines.isEmpty()) return null;
        return s.journal(a, reference, description, date, Store.SYSTEM, null, lines);
    }

    /** Accumulates signed amounts per account in insertion order. */
    static void add(Map<String, BigDecimal> signed, String account, BigDecimal amount) {
        signed.merge(account, amount, BigDecimal::add);
    }

    static Map<String, BigDecimal> postings() {
        return new LinkedHashMap<>();
    }

    /** An account of the tenant's chart that may receive postings, or 409 with {@code what} in the message. */
    static Map<String, Object> postable(Store s, Actor a, String code, String what) {
        var rows = s.list("SELECT * FROM gl_accounts WHERE tenant_id=? AND code=?", a.tenant(), code);
        require(!rows.isEmpty(), what + " " + code + " is not in the chart of accounts");
        var account = rows.getFirst();
        require(
                Boolean.TRUE.equals(account.get("postable")),
                what + " " + code + " is a header account; choose one of its sub-accounts");
        require(Boolean.TRUE.equals(account.get("active")), what + " " + code + " is inactive");
        return account;
    }

    /** Open posted invoices of a customer dated on or before {@code date}, oldest due first (locked). */
    static List<Map<String, Object>> openInvoices(Store s, Actor a, String customerId, LocalDate date) {
        return s.list("""
                SELECT id,number,invoice_date,due_date,open_amount FROM customer_invoices
                WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND customer_id=? AND status IN ('POSTED','PARTLY_PAID') AND open_amount>0
                  AND invoice_date<=?
                ORDER BY due_date,invoice_date,number
                FOR UPDATE""", a.tenant(), customerId, date);
    }

    static String text(Map<String, ?> row, String key) {
        return str(row, key);
    }
}
