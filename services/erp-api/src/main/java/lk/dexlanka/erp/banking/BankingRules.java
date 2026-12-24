package lk.dexlanka.erp.banking;

import static lk.dexlanka.erp.platform.Store.require;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Shared bank reconciliation rules (V80): who acts, bank account lookups, numbering, dates and the ledger SQL. */
final class BankingRules {
    /** The accountant role; ADMIN passes every {@code Actor.allow} check as well. */
    static final String FINANCE = "FINANCE";

    /** A bank account not reconciled for more than this many days is an attention item. */
    static final int STALE_DAYS = 35;

    private BankingRules() {}

    /**
     * Ledger accounts that may be reconciled against a bank: {@code BANK}, any active postable asset account below it
     * and any active postable asset account grouped with it under the same header (unless that header is a top-level
     * one such as ASSETS) — the bank side of the V28 cash-book accounts. {@code CASH} and accounts under it are not bank
     * accounts. Parameters: tenant ×5.
     */
    static final String ELIGIBLE = """
            WITH RECURSIVE base AS (
                SELECT id,parent_id FROM gl_accounts WHERE tenant_id=? AND code='BANK'),
            groups AS (
                SELECT id FROM base
                UNION
                SELECT p.id FROM base b JOIN gl_accounts p ON p.tenant_id=? AND p.id=b.parent_id
                WHERE p.parent_id IS NOT NULL),
            tree(id) AS (
                SELECT id FROM groups
                UNION
                SELECT g.id FROM gl_accounts g JOIN tree ON g.tenant_id=? AND g.parent_id=tree.id),
            cash(id) AS (
                SELECT id FROM gl_accounts WHERE tenant_id=? AND code='CASH'
                UNION
                SELECT g.id FROM gl_accounts g JOIN cash ON g.tenant_id=? AND g.parent_id=cash.id)
            SELECT id FROM tree WHERE id NOT IN (SELECT id FROM cash)""";

    /**
     * One ledger line of a bank account with its entry and source document (receipt, supplier payment, customer or
     * supplier refund, manual journal): number, own reference and party. Append {@code WHERE …}.
     */
    static final String LEDGER = """
            SELECT l.id,l.entry_id,e.posting_date::text AS posting_date,e.reference,e.description,e.source,
                   l.memo,l.debit,l.credit,(l.debit-l.credit) AS amount,e.created_at,
                   COALESCE(r.number,p.number,cf.number,sf.number,m.number) AS document,
                   CASE WHEN r.id IS NOT NULL THEN 'CUSTOMER_RECEIPT' WHEN p.id IS NOT NULL THEN 'SUPPLIER_PAYMENT'
                        WHEN cf.id IS NOT NULL THEN 'CUSTOMER_REFUND' WHEN sf.id IS NOT NULL THEN 'SUPPLIER_REFUND'
                        WHEN m.id IS NOT NULL THEN 'MANUAL_JOURNAL' END AS document_type,
                   COALESCE(r.id,p.id,cf.id,sf.id,m.id) AS document_id,
                   COALESCE(r.reference,p.reference,cf.reference,NULLIF(sf.reference,'')) AS document_reference,
                   COALESCE(rc.name,ps.name,cfc.name,sfs.name) AS party
            FROM journal_lines l
            JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND in_company(l.company_id) AND e.id=l.entry_id
            LEFT JOIN customer_receipts r ON r.tenant_id=e.tenant_id AND in_company(r.company_id) AND (r.entry_id=e.id OR r.reversal_entry_id=e.id)
            LEFT JOIN partners rc ON rc.tenant_id=r.tenant_id AND rc.id=r.customer_id
            LEFT JOIN supplier_payments p ON p.tenant_id=e.tenant_id AND in_company(p.company_id) AND (p.entry_id=e.id OR p.reversal_entry_id=e.id)
            LEFT JOIN partners ps ON ps.tenant_id=p.tenant_id AND ps.id=p.supplier_id
            LEFT JOIN customer_refunds cf ON cf.tenant_id=e.tenant_id AND in_company(cf.company_id) AND (cf.entry_id=e.id OR cf.reversal_entry_id=e.id)
            LEFT JOIN partners cfc ON cfc.tenant_id=cf.tenant_id AND cfc.id=cf.customer_id
            LEFT JOIN supplier_refunds sf ON sf.tenant_id=e.tenant_id AND in_company(sf.company_id) AND (sf.entry_id=e.id OR sf.reversal_entry_id=e.id)
            LEFT JOIN partners sfs ON sfs.tenant_id=sf.tenant_id AND sfs.id=sf.supplier_id
            LEFT JOIN manual_journals m ON m.tenant_id=e.tenant_id AND in_company(m.company_id) AND (m.entry_id=e.id OR m.reversal_entry_id=e.id)
            """;

    /** The bank account with its ledger account code and name (404 when it is not the tenant's). */
    static Map<String, Object> account(Store s, Actor a, String id, boolean lock) {
        return s.one("""
                SELECT b.*,b.opening_date::text AS opening_date_text,g.code AS account_code,g.name AS account_name
                FROM bank_accounts b JOIN gl_accounts g ON g.tenant_id=b.tenant_id AND g.id=b.gl_account_id
                WHERE b.tenant_id=? AND b.id=?""" + (lock ? " FOR UPDATE OF b" : ""), a.tenant(), id);
    }

    static LocalDate opening(Map<String, Object> account) {
        return LocalDate.parse(account.get("opening_date_text").toString());
    }

    /** "Lanka Commerce Bank ··4821": how a bank account is named in audit details and messages. */
    static String label(Map<String, Object> account) {
        return account.get("bank_name") + " ··" + account.get("account_last4");
    }

    /** The end date of the latest finalised reconciliation of the account, or null. */
    static LocalDate lastFinalised(Store s, String tenant, String accountId) {
        var rows = s.list(
                "SELECT MAX(end_date)::text AS d FROM bank_reconciliations WHERE tenant_id=? AND bank_account_id=? AND status='FINALISED'",
                tenant,
                accountId);
        Object d = rows.isEmpty() ? null : rows.getFirst().get("d");
        return d == null ? null : LocalDate.parse(d.toString());
    }

    /** 409 while a reconciliation of the account awaits approval: its matches and statement lines are frozen. */
    static void notAwaitingApproval(Store s, String tenant, String accountId) {
        var rows = s.list(
                "SELECT number FROM bank_reconciliations WHERE tenant_id=? AND bank_account_id=? AND status='PENDING_APPROVAL'",
                tenant,
                accountId);
        require(
                rows.isEmpty(),
                "Reconciliation " + (rows.isEmpty() ? "" : rows.getFirst().get("number"))
                        + " of this bank account awaits approval; approve or return it first");
    }

    /** A document number such as {@code REC-2026-1A2B3C}, unique in the table. */
    static String number(Store s, Actor a, String prefix, String table) {
        for (int attempt = 0; attempt < 20; attempt++) {
            String number = s.number(a, prefix);
            if (s.list("SELECT 1 FROM " + table + " WHERE tenant_id=? AND number=?", a.tenant(), number)
                    .isEmpty()) return number;
        }
        throw new IllegalStateException("Could not allocate a " + prefix + " number");
    }

    /** A yyyy-MM-dd date (400 otherwise). */
    static LocalDate date(String value, String what) {
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeException | NullPointerException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a valid yyyy-MM-dd " + what);
        }
    }

    static LocalDate optionalDate(String value, String what) {
        return value == null || value.isBlank() ? null : date(value, what);
    }

    /** {@code 1,234.50}: an amount for messages and audit details (Rs. is added by the caller). */
    static String amount(BigDecimal value) {
        return String.format(java.util.Locale.ROOT, "%,.2f", value.setScale(2, RoundingMode.HALF_UP));
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** The last four digits of an account number (spaces and hyphens ignored). */
    static String last4(String accountNumber) {
        String digits = accountNumber.replaceAll("[^0-9]", "");
        require(digits.length() >= 4, "Enter at least the last four digits of the bank account number");
        return digits.substring(digits.length() - 4);
    }
}
