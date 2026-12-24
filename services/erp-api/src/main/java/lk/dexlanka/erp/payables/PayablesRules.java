package lk.dexlanka.erp.payables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Shared payables rules (V27). Not transactional: every method runs inside the calling command's transaction, after
 * its tenant lock, or inside a read-only snapshot.
 */
@Component
class PayablesRules {
    /** Post invoices, debit notes and payments (ADMIN always). */
    static final String FINANCE = "FINANCE";

    /** Read invoices, payments, runs, balances and statements. */
    static final String[] READERS = {"FINANCE", "PLANNER", "WAREHOUSE"};

    /** Open amount of an invoice: its total less every allocation (payments, advances, debit notes). */
    static final String OPEN_SQL =
            "si.total_amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x WHERE x.tenant_id=si.tenant_id AND in_company(x.company_id) AND x.invoice_id=si.id),0)";

    /** Amount of an invoice planned on other draft or submitted payments (not yet allocated). */
    static final String PENDING_SQL =
            "COALESCE((SELECT SUM(pl.amount) FROM supplier_payment_lines pl JOIN supplier_payments pp ON pp.tenant_id=pl.tenant_id AND in_company(pp.company_id) AND pp.id=pl.payment_id WHERE pl.tenant_id=si.tenant_id AND in_company(pl.company_id) AND pl.invoice_id=si.id AND pp.status IN ('DRAFT','SUBMITTED') AND pp.id IS DISTINCT FROM ?),0)";

    private final Store s;

    PayablesRules(Store s) {
        this.s = s;
    }

    /** A supplier of this tenant (404 when unknown, 409 when it is a customer). */
    Map<String, Object> supplier(Actor a, String supplierId) {
        var p = s.one("SELECT * FROM partners WHERE tenant_id=? AND id=?", a.tenant(), supplierId);
        require(p.get("type").equals("SUPPLIER"), p.get("name") + " is a customer; choose a supplier");
        return p;
    }

    /** An active supplier, for new invoices and payments. */
    Map<String, Object> activeSupplier(Actor a, String supplierId) {
        var p = supplier(a, supplierId);
        require(
                Boolean.TRUE.equals(p.get("active")),
                "Supplier " + p.get("name") + " is inactive; reactivate the supplier first");
        return p;
    }

    /** 409 unless {@code code} is an active postable account of {@code type} (any type when null). */
    Map<String, Object> account(Actor a, String code, String type, String what) {
        var rows = s.list("SELECT * FROM gl_accounts WHERE tenant_id=? AND code=?", a.tenant(), code);
        require(!rows.isEmpty(), what + " " + code + " is not in the chart of accounts");
        var account = rows.getFirst();
        require(
                Boolean.TRUE.equals(account.get("postable")),
                what + " " + code + " is a header account; choose one of its sub-accounts");
        require(Boolean.TRUE.equals(account.get("active")), what + " " + code + " is inactive");
        if (type != null)
            require(
                    type.equals(account.get("type")),
                    what + " " + code + " is " + article(str(account, "type")) + " account; choose " + article(type)
                            + " account");
        return account;
    }

    /** The invoice row with its open amount, locked for the command (404 when not ours). */
    Map<String, Object> invoice(Actor a, String invoiceId) {
        s.one(
                "SELECT id FROM supplier_invoices WHERE tenant_id=? AND in_company(supplier_invoices.company_id) AND id=? FOR UPDATE",
                a.tenant(),
                invoiceId);
        return s.one(
                "SELECT si.*," + OPEN_SQL
                        + " AS open_amount FROM supplier_invoices si WHERE si.tenant_id=? AND in_company(si.company_id) AND si.id=?",
                a.tenant(),
                invoiceId);
    }

    /** Open amount of an invoice less what other draft/submitted payments plan for it. */
    BigDecimal available(Actor a, String invoiceId, String exceptPaymentId) {
        return dec(s.one(
                        "SELECT " + OPEN_SQL + "-" + PENDING_SQL
                                + " AS available FROM supplier_invoices si WHERE si.tenant_id=? AND in_company(si.company_id) AND si.id=?",
                        exceptPaymentId,
                        a.tenant(),
                        invoiceId)
                .get("available"));
    }

    /** A document number such as {@code PAY-2026-1A2B3C}, unique in {@code table}. */
    String number(Actor a, String table, String prefix) {
        for (int attempt = 0; attempt < 20; attempt++) {
            String candidate = s.number(a, prefix);
            if (s.list("SELECT 1 FROM " + table + " WHERE tenant_id=? AND number=?", a.tenant(), candidate)
                    .isEmpty()) return candidate;
        }
        throw new IllegalStateException("Could not allocate a unique document number");
    }

    /** 409 when the supplier already has an invoice with this number (case-insensitive). */
    void uniqueReference(Actor a, String supplierId, String reference) {
        var duplicate = s.list(
                "SELECT number FROM supplier_invoices WHERE tenant_id=? AND in_company(supplier_invoices.company_id) AND supplier_id=? AND lower(supplier_reference)=lower(?) LIMIT 1",
                a.tenant(),
                supplierId,
                reference);
        require(
                duplicate.isEmpty(),
                "Supplier invoice " + reference + " from this supplier is already recorded as "
                        + (duplicate.isEmpty() ? "" : duplicate.getFirst().get("number")));
    }

    /** A yyyy-MM-dd date (400 otherwise). */
    static LocalDate date(String value, String what) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeException | NullPointerException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a valid yyyy-MM-dd " + what);
        }
    }

    /** An optional date: null when blank. */
    static LocalDate optionalDate(String value, String what) {
        return value == null || value.isBlank() ? null : date(value.strip(), what);
    }

    static LocalDate toDate(Object value) {
        if (value instanceof java.sql.Date d) return d.toLocalDate();
        if (value instanceof LocalDate d) return d;
        return LocalDate.parse(String.valueOf(value).substring(0, 10));
    }

    /** {@code Rs. 1,234.50}: an amount for audit details and messages. */
    static String rupees(BigDecimal value) {
        return "Rs. " + String.format(Locale.ROOT, "%,.2f", value.setScale(2, RoundingMode.HALF_UP));
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    static String text(String value) {
        return value == null ? "" : value.strip();
    }

    static String label(String code) {
        String lower = code.toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    private static String article(String type) {
        String word = type.toLowerCase(Locale.ROOT);
        return (List.of("asset", "income", "expense", "equity").contains(word) ? "an " : "a ") + word;
    }
}
