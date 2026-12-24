package lk.dexlanka.erp.banking;

import static lk.dexlanka.erp.banking.BankingRules.FINANCE;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read model of bank reconciliation (V80, FINANCE and ADMIN): bank accounts with their reconciliation status, imports,
 * keyset-paged statement lines and candidate ledger lines, auto-match suggestions, reconciliations with their figures
 * and items, and the reconciliation report as CSV.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class BankingQuery {
    private final Store s;
    private final ReconciliationFigures figures;

    BankingQuery(Store s, ReconciliationFigures figures) {
        this.s = s;
        this.figures = figures;
    }

    // ------------------------------------------------------------------ bank accounts

    /** Every bank account with its last finalised reconciliation, the one in progress and unmatched counts. */
    public Map<String, Object> accounts(Actor a) {
        a.allow(FINANCE);
        var items = s.list("""
                SELECT b.id,b.bank_name,b.account_last4,b.currency,b.opening_date::text AS opening_date,b.opening_balance,b.active,
                       g.code AS account_code,g.name AS account_name,
                       (SELECT MAX(r.end_date)::text FROM bank_reconciliations r
                         WHERE r.tenant_id=b.tenant_id AND r.bank_account_id=b.id AND r.status='FINALISED') AS last_reconciled,
                       (SELECT r.id FROM bank_reconciliations r
                         WHERE r.tenant_id=b.tenant_id AND r.bank_account_id=b.id AND r.status<>'FINALISED') AS open_reconciliation_id,
                       (SELECT r.number FROM bank_reconciliations r
                         WHERE r.tenant_id=b.tenant_id AND r.bank_account_id=b.id AND r.status<>'FINALISED') AS open_reconciliation,
                       (SELECT r.status FROM bank_reconciliations r
                         WHERE r.tenant_id=b.tenant_id AND r.bank_account_id=b.id AND r.status<>'FINALISED') AS open_status,
                       (SELECT COUNT(*) FROM bank_statement_lines l
                         WHERE l.tenant_id=b.tenant_id AND l.bank_account_id=b.id AND l.match_id IS NULL AND l.txn_date>b.opening_date) AS unmatched_lines,
                       (SELECT MAX(l.txn_date)::text FROM bank_statement_lines l
                         WHERE l.tenant_id=b.tenant_id AND l.bank_account_id=b.id) AS statement_to,
                       COALESCE((SELECT SUM(l.debit-l.credit) FROM journal_lines l
                         JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                         WHERE l.tenant_id=b.tenant_id AND in_company(l.company_id) AND l.account=g.code AND e.posting_date<=?),0) AS book_balance
                FROM bank_accounts b JOIN gl_accounts g ON g.tenant_id=b.tenant_id AND g.id=b.gl_account_id
                WHERE b.tenant_id=?
                ORDER BY b.active DESC,b.bank_name,b.account_last4,b.id
                LIMIT 200""", Store.today(), a.tenant());
        var out = new ArrayList<Map<String, Object>>();
        LocalDate today = Store.today();
        for (var r : items) {
            var row = new LinkedHashMap<>(r);
            LocalDate since = LocalDate.parse(
                    r.get("last_reconciled") == null ? str(r, "opening_date") : str(r, "last_reconciled"));
            long days = ChronoUnit.DAYS.between(since, today);
            row.put("days_since_reconciled", days);
            row.put("stale", Boolean.TRUE.equals(r.get("active")) && days > BankingRules.STALE_DAYS);
            out.add(row);
        }
        return Map.of("items", out, "staleDays", BankingRules.STALE_DAYS);
    }

    /** The ledger accounts that may be registered ({@link BankingRules#ELIGIBLE}, not yet registered) with balances. */
    public Map<String, Object> eligible(Actor a, String asOf) {
        a.allow(FINANCE);
        LocalDate date = asOf == null || asOf.isBlank() ? Store.today() : BankingRules.date(asOf, "date");
        var items = s.list(
                """
                SELECT g.id,g.code,g.name,
                       COALESCE((SELECT SUM(l.debit-l.credit) FROM journal_lines l
                         JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                         WHERE l.tenant_id=g.tenant_id AND in_company(l.company_id) AND l.account=g.code AND e.posting_date<=?),0) AS balance
                FROM gl_accounts g
                WHERE g.tenant_id=? AND g.id IN (""" + BankingRules.ELIGIBLE + """
                ) AND g.postable AND g.active AND g.type='ASSET'
                  AND NOT EXISTS (SELECT 1 FROM bank_accounts b WHERE b.tenant_id=g.tenant_id AND b.gl_account_id=g.id)
                ORDER BY g.code<>'BANK',g.code
                LIMIT 200""",
                date,
                a.tenant(),
                a.tenant(),
                a.tenant(),
                a.tenant(),
                a.tenant(),
                a.tenant());
        var out = new LinkedHashMap<String, Object>();
        out.put("asOf", date.toString());
        out.put("items", items);
        out.put(
                "currency",
                s.one("SELECT currency FROM tenants WHERE id=?", a.tenant()).get("currency"));
        return out;
    }

    /** One bank account with its saved import template and today's figures. */
    public Map<String, Object> account(Actor a, String id) {
        a.allow(FINANCE);
        var account = BankingRules.account(s, a, id, false);
        var out = new LinkedHashMap<String, Object>(BankAccountService.result(account));
        out.put("accountName", account.get("account_name"));
        out.put("glAccountId", account.get("gl_account_id"));
        out.put(
                "importTemplate",
                account.get("import_template") == null
                        ? null
                        : s.decode(account.get("import_template").toString()));
        out.put("lastReconciled", str0(BankingRules.lastFinalised(s, a.tenant(), id)));
        LocalDate today = Store.today();
        out.put("today", figures.compute(a.tenant(), account, today, null, 0).toMap());
        out.put("hasFinalised", BankingRules.lastFinalised(s, a.tenant(), id) != null);
        return out;
    }

    // ------------------------------------------------------------------ imports

    public Map<String, Object> imports(Actor a, String accountId, int limit, String before) {
        a.allow(FINANCE);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        BankingRules.account(s, a, accountId, false);
        var rows = s.list("""
                SELECT i.id,i.number,i.status,i.file_name,i.period_from::text AS period_from,i.period_to::text AS period_to,
                       i.line_count,i.skipped_count,i.total_amount,i.opening_balance,i.closing_balance,i.balance_source,
                       i.created_at,u.name AS created_by_name,i.deleted_at,i.delete_reason,
                       (SELECT COUNT(*) FROM bank_statement_lines l WHERE l.tenant_id=i.tenant_id AND l.import_id=i.id AND l.match_id IS NOT NULL) AS matched_lines,
                       (SELECT COUNT(*) FROM bank_statement_lines l WHERE l.tenant_id=i.tenant_id AND l.import_id=i.id AND l.journal_id IS NOT NULL) AS journal_lines
                FROM bank_statement_imports i LEFT JOIN users u ON u.id=i.created_by
                WHERE i.tenant_id=? AND i.bank_account_id=?
                  AND (?::text IS NULL OR (i.created_at,i.id) <
                       (SELECT c.created_at,c.id FROM bank_statement_imports c WHERE c.tenant_id=i.tenant_id AND c.id=?))
                ORDER BY i.created_at DESC,i.id DESC
                LIMIT ?""", a.tenant(), accountId, before, before, limit + 1);
        return page(rows, limit);
    }

    public Map<String, Object> importDetail(Actor a, String id) {
        a.allow(FINANCE);
        var row = s.one("""
                SELECT i.*,i.period_from::text AS period_from,i.period_to::text AS period_to,u.name AS created_by_name,
                       d.name AS deleted_by_name
                FROM bank_statement_imports i LEFT JOIN users u ON u.id=i.created_by LEFT JOIN users d ON d.id=i.deleted_by
                WHERE i.tenant_id=? AND i.id=?""", a.tenant(), id);
        var out = new LinkedHashMap<String, Object>(row);
        out.put("mapping", s.decode(row.get("mapping").toString()));
        out.put("report", s.decode(row.get("report").toString()));
        return out;
    }

    // ------------------------------------------------------------------ statement lines and candidates

    /**
     * Statement lines of a bank account in date order (keyset-paged): {@code status} unmatched (after the opening date),
     * matched or all; optional dates and a search over description, reference and amount. Each matched line names its
     * match, rule and the ledger documents it was matched to, and whether a finalised reconciliation locks it.
     */
    public Map<String, Object> statementLines(
            Actor a, String accountId, String status, String from, String to, String q, int limit, String before) {
        a.allow(FINANCE);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        require(List.of("all", "unmatched", "matched").contains(status), "Unknown status filter");
        var account = BankingRules.account(s, a, accountId, false);
        LocalDate f = BankingRules.optionalDate(from, "start date");
        LocalDate t = BankingRules.optionalDate(to, "end date");
        String search = BankingRules.blankToNull(q);
        var rows = s.list(
                """
                SELECT l.id,l.import_id,i.number AS import_number,l.line_no,l.row_no,l.txn_date::text AS txn_date,l.description,
                       l.reference,l.amount,l.running_balance,l.match_id,m.kind AS match_kind,m.rule AS match_rule,
                       m.score AS match_score,m.cleared_on::text AS cleared_on,
                       (SELECT r.number FROM bank_reconciliations r WHERE r.tenant_id=m.tenant_id AND r.id=m.reconciliation_id
                          AND r.status='FINALISED') AS locked_by,
                       l.journal_id,j.number AS journal_number,j.status AS journal_status,
                       (l.txn_date<=?) AS before_opening,
                       (SELECT string_agg(COALESCE(d.number,e.reference),', ' ORDER BY e.posting_date)
                          FROM bank_match_ledger_lines ml
                          JOIN journal_lines jl ON jl.tenant_id=ml.tenant_id AND in_company(jl.company_id) AND jl.id=ml.journal_line_id
                          JOIN journal_entries e ON e.tenant_id=jl.tenant_id AND in_company(e.company_id) AND e.id=jl.entry_id
                          LEFT JOIN manual_journals d ON d.tenant_id=e.tenant_id AND in_company(d.company_id) AND d.entry_id=e.id
                          WHERE ml.tenant_id=l.tenant_id AND ml.match_id=l.match_id) AS matched_to
                FROM bank_statement_lines l
                JOIN bank_statement_imports i ON i.tenant_id=l.tenant_id AND i.id=l.import_id
                LEFT JOIN bank_matches m ON m.tenant_id=l.tenant_id AND m.id=l.match_id
                LEFT JOIN manual_journals j ON j.tenant_id=l.tenant_id AND in_company(j.company_id) AND j.id=l.journal_id
                WHERE l.tenant_id=? AND l.bank_account_id=?
                  AND (?='all' OR (?='unmatched' AND l.match_id IS NULL AND l.txn_date>?) OR (?='matched' AND l.match_id IS NOT NULL))
                  AND (?::date IS NULL OR l.txn_date>=?::date) AND (?::date IS NULL OR l.txn_date<=?::date)
                  AND (?::text IS NULL OR l.description ILIKE '%'||?||'%' OR l.reference ILIKE '%'||?||'%'
                       OR to_char(abs(l.amount),'FM999999999990.00') LIKE '%'||?||'%')
                  AND (?::text IS NULL OR (l.txn_date,i.created_at,l.line_no,l.id) >
                       (SELECT c.txn_date,ci.created_at,c.line_no,c.id FROM bank_statement_lines c
                        JOIN bank_statement_imports ci ON ci.tenant_id=c.tenant_id AND ci.id=c.import_id
                        WHERE c.tenant_id=l.tenant_id AND c.id=?))
                ORDER BY l.txn_date,i.created_at,l.line_no,l.id
                LIMIT ?""",
                BankingRules.opening(account),
                a.tenant(),
                accountId,
                status,
                status,
                BankingRules.opening(account),
                status,
                f,
                f,
                t,
                t,
                search,
                search,
                search,
                search,
                before,
                before,
                limit + 1);
        var out = page(rows, limit);
        out.put(
                "totals",
                s.one("""
                SELECT COUNT(*) AS lines,COUNT(*) FILTER (WHERE match_id IS NULL AND txn_date>?) AS unmatched,
                       COALESCE(SUM(amount) FILTER (WHERE match_id IS NULL AND txn_date>?),0) AS unmatched_amount
                FROM bank_statement_lines WHERE tenant_id=? AND bank_account_id=?""", BankingRules.opening(account), BankingRules.opening(account), a.tenant(), accountId));
        return out;
    }

    /**
     * The bank account's ledger lines (the cash book) after the opening date (keyset-paged, date order): {@code status}
     * unmatched (the candidates), matched or all, with their source document; a search over document, reference,
     * description, party and amount.
     */
    public Map<String, Object> candidates(
            Actor a, String accountId, String status, String from, String to, String q, int limit, String before) {
        a.allow(FINANCE);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        require(List.of("all", "unmatched", "matched").contains(status), "Unknown status filter");
        var account = BankingRules.account(s, a, accountId, false);
        LocalDate f = BankingRules.optionalDate(from, "start date");
        LocalDate t = BankingRules.optionalDate(to, "end date");
        String search = BankingRules.blankToNull(q);
        var rows = s.list(
                "SELECT * FROM (" + BankingRules.LEDGER + """
                WHERE l.tenant_id=? AND l.account=? AND e.posting_date>?
                ) x
                LEFT JOIN LATERAL (SELECT ml.match_id,m.kind AS match_kind,m.rule AS match_rule,
                       (SELECT r.number FROM bank_reconciliations r WHERE r.tenant_id=m.tenant_id AND r.id=m.reconciliation_id
                          AND r.status='FINALISED') AS locked_by
                       FROM bank_match_ledger_lines ml JOIN bank_matches m ON m.tenant_id=ml.tenant_id AND m.id=ml.match_id
                       WHERE ml.tenant_id=? AND ml.journal_line_id=x.id) mm ON true
                WHERE (?='all' OR (?='unmatched' AND mm.match_id IS NULL) OR (?='matched' AND mm.match_id IS NOT NULL))
                  AND (?::date IS NULL OR x.posting_date::date>=?::date) AND (?::date IS NULL OR x.posting_date::date<=?::date)
                  AND (?::text IS NULL OR x.reference ILIKE '%'||?||'%' OR x.description ILIKE '%'||?||'%'
                       OR COALESCE(x.document,'') ILIKE '%'||?||'%' OR COALESCE(x.document_reference,'') ILIKE '%'||?||'%'
                       OR COALESCE(x.party,'') ILIKE '%'||?||'%' OR to_char(abs(x.amount),'FM999999999990.00') LIKE '%'||?||'%')
                  AND (?::text IS NULL OR (x.posting_date::date,x.created_at,x.id) >
                       (SELECT ce.posting_date,ce.created_at,cl.id FROM journal_lines cl
                        JOIN journal_entries ce ON ce.tenant_id=cl.tenant_id AND in_company(ce.company_id) AND ce.id=cl.entry_id
                        WHERE cl.tenant_id=? AND in_company(cl.company_id) AND cl.id=?))
                ORDER BY x.posting_date,x.created_at,x.id
                LIMIT ?""",
                a.tenant(),
                str(account, "account_code"),
                BankingRules.opening(account),
                a.tenant(),
                status,
                status,
                status,
                f,
                f,
                t,
                t,
                search,
                search,
                search,
                search,
                search,
                search,
                search,
                before,
                a.tenant(),
                before,
                limit + 1);
        return page(rows, limit);
    }

    /** Auto-match suggestions over all unmatched lines of the bank account ({@link AutoMatcher}); nothing is saved. */
    public Map<String, Object> suggestions(Actor a, String accountId, Integer days) {
        a.allow(FINANCE);
        int window = days == null ? AutoMatcher.DEFAULT_DAYS : days;
        require(window >= 0 && window <= AutoMatcher.MAX_DAYS, "Choose 0 to " + AutoMatcher.MAX_DAYS + " days");
        var account = BankingRules.account(s, a, accountId, false);
        LocalDate opening = BankingRules.opening(account);
        var statementRows = s.list("""
                SELECT l.id,l.txn_date::text AS txn_date,l.description,l.reference,l.amount
                FROM bank_statement_lines l JOIN bank_statement_imports i ON i.tenant_id=l.tenant_id AND i.id=l.import_id
                WHERE l.tenant_id=? AND l.bank_account_id=? AND l.match_id IS NULL AND l.txn_date>?
                ORDER BY l.txn_date,i.created_at,l.line_no,l.id
                LIMIT 2000""", a.tenant(), accountId, opening);
        var ledgerRows = s.list(BankingRules.LEDGER + """
                WHERE l.tenant_id=? AND l.account=? AND e.posting_date>?
                  AND NOT EXISTS (SELECT 1 FROM bank_match_ledger_lines ml WHERE ml.tenant_id=l.tenant_id AND ml.journal_line_id=l.id)
                ORDER BY e.posting_date,e.created_at,l.id
                LIMIT 2000""", a.tenant(), str(account, "account_code"), opening);
        var statements = new ArrayList<AutoMatcher.Statement>();
        var statementById = new HashMap<String, Map<String, Object>>();
        for (int i = 0; i < statementRows.size(); i++) {
            var r = statementRows.get(i);
            statementById.put(str(r, "id"), r);
            statements.add(new AutoMatcher.Statement(
                    str(r, "id"),
                    LocalDate.parse(str(r, "txn_date")),
                    dec(r.get("amount")),
                    str(r, "description") + " " + str(r, "reference"),
                    i));
        }
        var ledger = new ArrayList<AutoMatcher.Ledger>();
        var ledgerById = new HashMap<String, Map<String, Object>>();
        for (int i = 0; i < ledgerRows.size(); i++) {
            var r = ledgerRows.get(i);
            ledgerById.put(str(r, "id"), r);
            var tokens = new ArrayList<String>();
            for (String k : List.of("reference", "document", "document_reference"))
                if (r.get(k) != null && !str(r, k).isBlank()) tokens.add(str(r, k));
            ledger.add(new AutoMatcher.Ledger(
                    str(r, "id"), LocalDate.parse(str(r, "posting_date")), dec(r.get("amount")), tokens, i));
        }
        var items = new ArrayList<Map<String, Object>>();
        for (var sug : AutoMatcher.suggest(statements, ledger, window)) {
            var st = statementById.get(sug.statementLineId());
            var le = ledgerById.get(sug.ledgerLineId());
            var row = new LinkedHashMap<String, Object>();
            row.put("statementLineId", sug.statementLineId());
            row.put("ledgerLineId", sug.ledgerLineId());
            row.put("rule", sug.rule());
            row.put("score", sug.score());
            row.put("days", sug.days());
            row.put("alternatives", sug.alternatives());
            row.put("explanation", sug.explanation());
            row.put("amount", st.get("amount"));
            row.put("statementDate", st.get("txn_date"));
            row.put("statementDescription", st.get("description"));
            row.put("statementReference", st.get("reference"));
            row.put("ledgerDate", le.get("posting_date"));
            row.put("ledgerDocument", le.get("document") == null ? le.get("reference") : le.get("document"));
            row.put("ledgerDescription", le.get("description"));
            row.put("ledgerParty", le.get("party"));
            items.add(row);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("days", window);
        out.put("items", items);
        out.put("unmatchedStatementLines", statementRows.size());
        out.put("unmatchedLedgerLines", ledgerRows.size());
        return out;
    }

    // ------------------------------------------------------------------ reconciliations

    public Map<String, Object> reconciliations(Actor a, String accountId, int limit, String before) {
        a.allow(FINANCE);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        BankingRules.account(s, a, accountId, false);
        var rows = s.list("""
                SELECT r.id,r.number,r.status,r.end_date::text AS end_date,r.declared_balance,r.statement_balance,r.book_balance,
                       r.outstanding_deposits,r.unpresented_payments,r.unrecorded_items,r.difference,r.version,
                       r.finalised_at,f.name AS finalised_by_name,ap.name AS approved_by_name,r.reopened_at,r.reopen_reason
                FROM bank_reconciliations r LEFT JOIN users f ON f.id=r.finalised_by LEFT JOIN users ap ON ap.id=r.approved_by
                WHERE r.tenant_id=? AND r.bank_account_id=?
                  AND (?::text IS NULL OR (r.end_date,r.id) <
                       (SELECT c.end_date,c.id FROM bank_reconciliations c WHERE c.tenant_id=r.tenant_id AND c.id=?))
                ORDER BY r.end_date DESC,r.id DESC
                LIMIT ?""", a.tenant(), accountId, before, before, limit + 1);
        return page(rows, limit);
    }

    /**
     * A reconciliation: its live figures and items while open or awaiting approval, the frozen ones once finalised; the
     * adjustment journals of its period, who acted, and what the viewer may do.
     */
    public Map<String, Object> reconciliation(Actor a, String id) {
        a.allow(FINANCE);
        var rec = s.one("""
                SELECT r.*,r.end_date::text AS end_date,c.name AS created_by_name,sb.name AS submitted_by_name,
                       f.name AS finalised_by_name,ap.name AS approved_by_name,ro.name AS reopened_by_name,rt.name AS returned_by_name
                FROM bank_reconciliations r
                LEFT JOIN users c ON c.id=r.created_by LEFT JOIN users sb ON sb.id=r.submitted_by
                LEFT JOIN users f ON f.id=r.finalised_by LEFT JOIN users ap ON ap.id=r.approved_by
                LEFT JOIN users ro ON ro.id=r.reopened_by LEFT JOIN users rt ON rt.id=r.returned_by
                WHERE r.tenant_id=? AND r.id=?""", a.tenant(), id);
        var account = BankingRules.account(s, a, str(rec, "bank_account_id"), false);
        LocalDate end = LocalDate.parse(str(rec, "end_date"));
        var out = new LinkedHashMap<String, Object>();
        out.put("reconciliation", rec);
        out.put("account", BankAccountService.result(account));
        out.put(
                "company",
                s.one("SELECT name FROM tenants WHERE id=?", a.tenant()).get("name"));
        boolean finalised = "FINALISED".equals(rec.get("status"));
        if (finalised) {
            var items = s.list("""
                    SELECT kind,item_date::text AS item_date,document,description,amount,journal_line_id,statement_line_id
                    FROM bank_reconciliation_items WHERE tenant_id=? AND reconciliation_id=? AND version=?
                    ORDER BY kind,item_date,document,id""", a.tenant(), id, rec.get("version"));
            var f = new LinkedHashMap<String, Object>();
            f.put("endDate", end.toString());
            f.put("bookBalance", rec.get("book_balance"));
            f.put("statementBalance", rec.get("statement_balance"));
            f.put("outstandingDeposits", rec.get("outstanding_deposits"));
            f.put("unpresentedPayments", rec.get("unpresented_payments"));
            f.put("unrecordedItems", rec.get("unrecorded_items"));
            BigDecimal bank = dec(rec.get("statement_balance"))
                    .add(dec(rec.get("outstanding_deposits")))
                    .subtract(dec(rec.get("unpresented_payments")));
            f.put("adjustedBank", bank);
            f.put("adjustedBook", dec(rec.get("book_balance")).add(dec(rec.get("unrecorded_items"))));
            f.put("difference", rec.get("difference"));
            out.put("figures", f);
            out.put("frozen", true);
            out.put(
                    "deposits",
                    items.stream()
                            .filter(r -> "OUTSTANDING_DEPOSIT".equals(r.get("kind")))
                            .toList());
            out.put(
                    "payments",
                    items.stream()
                            .filter(r -> "UNPRESENTED_PAYMENT".equals(r.get("kind")))
                            .toList());
            out.put(
                    "unrecorded",
                    items.stream()
                            .filter(r -> "UNRECORDED_ITEM".equals(r.get("kind")))
                            .toList());
            out.put(
                    "locked",
                    s.one(
                                    "SELECT COUNT(*) AS n FROM bank_matches WHERE tenant_id=? AND reconciliation_id=?",
                                    a.tenant(),
                                    id)
                            .get("n"));
        } else {
            BigDecimal declared = rec.get("declared_balance") == null ? null : dec(rec.get("declared_balance"));
            var f = figures.compute(a.tenant(), account, end, declared);
            out.put("figures", f.toMap());
            out.put("frozen", false);
            out.put(
                    "deposits",
                    f.outstanding().stream()
                            .filter(r -> dec(r.get("amount")).signum() > 0)
                            .toList());
            out.put(
                    "payments",
                    f.outstanding().stream()
                            .filter(r -> dec(r.get("amount")).signum() < 0)
                            .toList());
            out.put("unrecorded", f.unrecorded());
            out.put("locked", 0);
        }
        LocalDate last = BankingRules.lastFinalised(s, a.tenant(), str(account, "id"));
        LocalDate from = last == null || !last.isBefore(end) ? BankingRules.opening(account) : last;
        var adjustments = s.list("""
                SELECT j.id,j.number,j.status,j.posting_date::text AS posting_date,j.total_debit AS amount,j.narration,
                       u.name AS created_by_name,j.created_by,l.txn_date::text AS statement_date
                FROM bank_statement_lines l JOIN manual_journals j ON j.tenant_id=l.tenant_id AND in_company(j.company_id) AND j.id=l.journal_id
                LEFT JOIN users u ON u.id=j.created_by
                WHERE l.tenant_id=? AND l.bank_account_id=? AND l.txn_date>? AND l.txn_date<=?
                ORDER BY l.txn_date,j.number""", a.tenant(), account.get("id"), from, end);
        out.put("adjustments", adjustments);
        String status = str(rec, "status");
        boolean finance = "ADMIN".equals(a.role()) || FINANCE.equals(a.role());
        var can = new LinkedHashMap<String, Object>();
        can.put("edit", finance && "OPEN".equals(status));
        can.put("finalise", finance && "OPEN".equals(status));
        can.put("delete", finance && "OPEN".equals(status) && rec.get("reopened_at") == null);
        boolean ownAdjustment = adjustments.stream()
                .anyMatch(j -> a.id().equals(j.get("created_by")) && "POSTED".equals(j.get("status")));
        can.put(
                "approve",
                finance
                        && "PENDING_APPROVAL".equals(status)
                        && !a.id().equals(rec.get("submitted_by"))
                        && !ownAdjustment);
        can.put("return", finance && "PENDING_APPROVAL".equals(status));
        can.put(
                "reopen",
                "ADMIN".equals(a.role())
                        && finalised
                        && end.equals(last)
                        && s.list(
                                        "SELECT 1 FROM bank_reconciliations WHERE tenant_id=? AND bank_account_id=? AND status<>'FINALISED'",
                                        a.tenant(),
                                        account.get("id"))
                                .isEmpty());
        out.put("can", can);
        return out;
    }

    /** The reconciliation report as CSV (the same figures and items as the print view). */
    public String reconciliationCsv(Actor a, String id) {
        var r = reconciliation(a, id);
        @SuppressWarnings("unchecked")
        var rec = (Map<String, Object>) r.get("reconciliation");
        @SuppressWarnings("unchecked")
        var acc = (Map<String, Object>) r.get("account");
        @SuppressWarnings("unchecked")
        var f = (Map<String, Object>) r.get("figures");
        var out = new StringBuilder("﻿");
        line(out, "Bank reconciliation", rec.get("number"));
        line(out, "Company", r.get("company"));
        line(
                out,
                "Bank account",
                acc.get("bankName") + " ··" + acc.get("accountLast4") + " (" + acc.get("accountCode") + ")");
        line(out, "Statement end date", rec.get("end_date"));
        line(out, "Status", rec.get("status"));
        out.append("\r\n");
        line(out, "Balance per bank statement", number(f.get("statementBalance")));
        line(out, "Add: outstanding deposits", number(f.get("outstandingDeposits")));
        line(out, "Less: unpresented payments", number(f.get("unpresentedPayments")));
        line(out, "Adjusted bank balance", number(f.get("adjustedBank")));
        line(out, "Balance per books", number(f.get("bookBalance")));
        line(out, "Add: unrecorded statement items", number(f.get("unrecordedItems")));
        line(out, "Adjusted book balance", number(f.get("adjustedBook")));
        line(out, "Difference", number(f.get("difference")));
        out.append("\r\nSection,Date,Document,Description,Amount\r\n");
        section(out, "Outstanding deposit", r.get("deposits"), "posting_date", "item_date");
        section(out, "Unpresented payment", r.get("payments"), "posting_date", "item_date");
        section(out, "Unrecorded statement item", r.get("unrecorded"), "txn_date", "item_date");
        return out.toString();
    }

    /** Downloads of the reconciliation report are audited. */
    @Transactional
    public void recordExport(Actor a, String id) {
        a.allow(FINANCE);
        var rec = s.one("SELECT number,end_date FROM bank_reconciliations WHERE tenant_id=? AND id=?", a.tenant(), id);
        s.audit(
                a,
                "BANK_RECONCILIATION_EXPORTED",
                str(rec, "number"),
                "Reconciliation report as of " + rec.get("end_date") + " downloaded as CSV");
    }

    // ------------------------------------------------------------------ helpers

    @SuppressWarnings("unchecked")
    private static void section(StringBuilder out, String label, Object rows, String liveDate, String frozenDate) {
        for (var row : (List<Map<String, Object>>) rows) {
            Object d = row.containsKey(frozenDate) ? row.get(frozenDate) : row.get(liveDate);
            Object document = row.containsKey("document") && row.get("document") != null
                    ? row.get("document")
                    : row.containsKey("reference") ? row.get("reference") : "";
            out.append(cell(label))
                    .append(',')
                    .append(cell(d))
                    .append(',')
                    .append(cell(document))
                    .append(',')
                    .append(cell(row.get("description")))
                    .append(',')
                    .append(number(row.get("amount")))
                    .append("\r\n");
        }
    }

    private static void line(StringBuilder out, String label, Object value) {
        out.append(cell(label)).append(',').append(cell(value)).append("\r\n");
    }

    private static String number(Object value) {
        return value == null
                ? ""
                : dec(value).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    /** A CSV cell: quoted, with formula-like starts neutralized. */
    static String cell(Object value) {
        String text = value == null ? "" : value.toString();
        if (!text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0 && !text.matches("-?\\d+(\\.\\d+)?"))
            text = "'" + text;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    private static String str0(LocalDate d) {
        return d == null ? null : d.toString();
    }

    private static Map<String, Object> page(List<Map<String, Object>> rows, int limit) {
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        return out;
    }
}
