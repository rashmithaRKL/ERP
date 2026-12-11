package lk.dexlanka.erp.banking;

import static lk.dexlanka.erp.banking.BankingRules.FINANCE;
import static lk.dexlanka.erp.banking.BankingRules.amount;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;

import java.math.BigDecimal;
import java.time.LocalDate;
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
 * Bank statement imports (V80, FINANCE and ADMIN). The browser reads the CSV file and sends its rows with a column
 * mapping; nothing is stored but the statement lines. Validation (the same for the preview and the import):
 *
 * <ul>
 *   <li>every row parses (date in the chosen format, amounts with the chosen decimal separator, never both a debit and a
 *       credit) and no line is dated in the future;
 *   <li>running balances follow from line to line (files listed newest first are read in date order), and agree with
 *       the opening and closing balances printed on the statement when those are given;
 *   <li>a line with the same date, amount, reference and description as one already imported for the bank account is a
 *       duplicate and skipped (as many times as it was imported before); lines without an amount, on or before the
 *       opening date or inside an already finalised reconciliation are skipped too — all reported.
 * </ul>
 *
 * An import is idempotent (Idempotency-Key) and audited; it can be deleted while none of its lines is matched or has a
 * journal.
 */
@Service
public class StatementImportService {
    private final Store s;

    StatementImportService(Store s) {
        this.s = s;
    }

    /** One row's outcome: IMPORT, ERROR or SKIPPED with a reason (DUPLICATE, ZERO, BEFORE_OPENING, RECONCILED). */
    record Outcome(StatementParser.Row row, String status, String reason, String message) {}

    record Analysis(
            List<Outcome> rows,
            List<String> errors,
            List<String> warnings,
            LocalDate from,
            LocalDate to,
            BigDecimal opening,
            BigDecimal closing,
            String balanceSource) {
        List<Outcome> importable() {
            return rows.stream().filter(o -> o.status().equals("IMPORT")).toList();
        }

        List<Outcome> skipped() {
            return rows.stream().filter(o -> o.status().equals("SKIPPED")).toList();
        }
    }

    /** The validation of an import without saving anything. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> preview(Actor a, String accountId, BankingCommands.Import c) {
        a.allow(FINANCE);
        var account = BankingRules.account(s, a, accountId, false);
        var analysis = analyse(a, account, c);
        var out = summary(analysis);
        var rows = new ArrayList<Map<String, Object>>();
        for (var o : analysis.rows()) {
            var r = new LinkedHashMap<String, Object>();
            r.put("row", o.row().row());
            r.put("date", o.row().date() == null ? null : o.row().date().toString());
            r.put("description", o.row().description());
            r.put("reference", o.row().reference());
            r.put("amount", o.row().amount());
            r.put("balance", o.row().balance());
            r.put("status", o.status());
            r.put("reason", o.reason());
            r.put("message", o.message());
            rows.add(r);
        }
        out.put("rows", rows);
        return out;
    }

    @Transactional
    public Map<String, Object> importStatement(Actor a, String accountId, BankingCommands.Import c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "bank-import:" + accountId, c, () -> {
            var account = BankingRules.account(s, a, accountId, true);
            require(Boolean.TRUE.equals(account.get("active")), BankingRules.label(account) + " is inactive");
            BankingRules.notAwaitingApproval(s, a.tenant(), accountId);
            var analysis = analyse(a, account, c);
            require(
                    analysis.errors().isEmpty(),
                    "The statement has " + analysis.errors().size()
                            + (analysis.errors().size() == 1 ? " problem: " : " problems: ")
                            + String.join(
                                    "; ",
                                    analysis.errors()
                                            .subList(
                                                    0,
                                                    Math.min(
                                                            3, analysis.errors().size())))
                            + (analysis.errors().size() > 3 ? "; …" : ""));
            var lines = analysis.importable();
            long duplicates = analysis.skipped().stream()
                    .filter(o -> o.reason().equals("DUPLICATE"))
                    .count();
            require(
                    !lines.isEmpty(),
                    "Nothing new to import: " + analysis.skipped().size() + " rows skipped"
                            + (duplicates > 0 ? " (" + duplicates + " already imported)" : ""));
            String id = Store.id();
            String number = BankingRules.number(s, a, "BSI", "bank_statement_imports");
            BigDecimal total = lines.stream().map(o -> o.row().amount()).reduce(BigDecimal.ZERO, BigDecimal::add);
            var skipped = new ArrayList<Map<String, Object>>();
            for (var o : analysis.skipped()) {
                if (skipped.size() >= 500) break;
                var r = new LinkedHashMap<String, Object>();
                r.put("row", o.row().row());
                r.put("date", o.row().date().toString());
                r.put("amount", o.row().amount());
                r.put("description", o.row().description());
                r.put("reference", o.row().reference());
                r.put("reason", o.reason());
                r.put("message", o.message());
                skipped.add(r);
            }
            var report = new LinkedHashMap<String, Object>();
            report.put("skipped", skipped);
            report.put("warnings", analysis.warnings());
            report.put("duplicates", duplicates);
            s.db().update(
                            """
                            INSERT INTO bank_statement_imports(id,tenant_id,bank_account_id,number,file_name,period_from,period_to,
                                   line_count,skipped_count,total_amount,opening_balance,closing_balance,balance_source,mapping,report,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb,?)""",
                            id,
                            a.tenant(),
                            accountId,
                            number,
                            c.fileName() == null ? "" : c.fileName().strip(),
                            analysis.from(),
                            analysis.to(),
                            lines.size(),
                            analysis.skipped().size(),
                            total,
                            analysis.opening(),
                            analysis.closing(),
                            analysis.balanceSource(),
                            s.encode(c.mapping()),
                            s.encode(report),
                            a.id());
            var args = new ArrayList<Object[]>();
            int lineNo = 0;
            for (var o : lines) {
                var r = o.row();
                args.add(new Object[] {
                    Store.id(),
                    a.tenant(),
                    accountId,
                    id,
                    ++lineNo,
                    r.row(),
                    r.date(),
                    r.description(),
                    r.reference(),
                    r.amount(),
                    r.balance(),
                    StatementParser.fingerprint(r.date(), r.amount(), r.reference(), r.description())
                });
            }
            s.db().batchUpdate("""
                    INSERT INTO bank_statement_lines(id,tenant_id,bank_account_id,import_id,line_no,row_no,txn_date,description,
                           reference,amount,running_balance,fingerprint)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""", args);
            if (Boolean.TRUE.equals(c.saveTemplate()))
                s.db().update(
                                "UPDATE bank_accounts SET import_template=?::jsonb,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                                s.encode(c.mapping()),
                                a.id(),
                                a.tenant(),
                                accountId);
            s.audit(
                    a,
                    "BANK_STATEMENT_IMPORTED",
                    number,
                    BankingRules.label(account) + " · " + lines.size() + (lines.size() == 1 ? " line" : " lines")
                            + " imported (net Rs. " + amount(total) + "), "
                            + analysis.skipped().size() + " skipped"
                            + (duplicates > 0 ? " (" + duplicates + " duplicates)" : "") + " · " + analysis.from()
                            + " to " + analysis.to()
                            + (c.fileName() == null || c.fileName().isBlank()
                                    ? ""
                                    : " · " + c.fileName().strip())
                            + (Boolean.TRUE.equals(c.saveTemplate()) ? " · mapping saved as the template" : ""));
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", number);
            out.put("imported", lines.size());
            out.put("skipped", analysis.skipped().size());
            out.put("duplicates", duplicates);
            out.put("periodFrom", analysis.from().toString());
            out.put("periodTo", analysis.to().toString());
            out.put("warnings", analysis.warnings());
            return out;
        });
    }

    /** Deletes an import whose lines are all unmatched and have no journal (the record stays, marked DELETED). */
    @Transactional
    public Map<String, Object> delete(Actor a, String importId, BankingCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "bank-import-delete:" + importId, c, () -> {
            var imp = s.one(
                    "SELECT * FROM bank_statement_imports WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), importId);
            require("IMPORTED".equals(imp.get("status")), "Import " + imp.get("number") + " was already deleted");
            String accountId = imp.get("bank_account_id").toString();
            var account = BankingRules.account(s, a, accountId, true);
            BankingRules.notAwaitingApproval(s, a.tenant(), accountId);
            long matched = s.db().queryForObject(
                            "SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id=? AND import_id=? AND match_id IS NOT NULL",
                            Long.class,
                            a.tenant(),
                            importId);
            require(
                    matched == 0,
                    matched + (matched == 1 ? " line of " : " lines of ") + imp.get("number")
                            + " are matched; unmatch them before deleting the import");
            long journals = s.db().queryForObject(
                            "SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id=? AND import_id=? AND journal_id IS NOT NULL",
                            Long.class,
                            a.tenant(),
                            importId);
            require(
                    journals == 0,
                    "A journal was created from " + journals + (journals == 1 ? " line" : " lines") + " of "
                            + imp.get("number") + "; cancel the journal before deleting the import");
            int lines = s.db().update(
                            "DELETE FROM bank_statement_lines WHERE tenant_id=? AND import_id=?", a.tenant(), importId);
            s.db().update("""
                            UPDATE bank_statement_imports SET status='DELETED',deleted_by=?,deleted_at=now(),delete_reason=?
                            WHERE tenant_id=? AND id=?""", a.id(), c.reason().strip(), a.tenant(), importId);
            s.audit(
                    a,
                    "BANK_STATEMENT_IMPORT_DELETED",
                    imp.get("number").toString(),
                    BankingRules.label(account) + " · " + lines + (lines == 1 ? " line" : " lines") + " removed: "
                            + c.reason().strip());
            var out = new LinkedHashMap<String, Object>();
            out.put("id", importId);
            out.put("number", imp.get("number"));
            out.put("status", "DELETED");
            out.put("removed", lines);
            return out;
        });
    }

    // ------------------------------------------------------------------ validation

    Analysis analyse(Actor a, Map<String, Object> account, BankingCommands.Import c) {
        var m = c.mapping();
        if ("SIGNED".equals(m.amountMode())) require(m.amountColumn() != null, "Choose the amount column");
        else
            require(
                    m.debitColumn() != null && m.creditColumn() != null,
                    "Choose the debit (money out) and credit (money in) columns");
        var parsed = StatementParser.parse(m, c.rows());
        require(!parsed.isEmpty(), "The file has no statement rows after the " + m.skipRows() + " header rows");
        var errors = new ArrayList<String>();
        var warnings = new ArrayList<String>();
        var ok = new ArrayList<StatementParser.Row>();
        var outcomes = new ArrayList<Outcome>();
        for (var r : parsed) {
            if (r.ok()) ok.add(r);
            else {
                errors.add(r.error());
                outcomes.add(new Outcome(r, "ERROR", null, r.error()));
            }
        }
        // Read the statement in date order: a file listed newest first is reversed.
        if (ok.size() > 1 && ok.getFirst().date().isAfter(ok.getLast().date())) java.util.Collections.reverse(ok);
        for (int i = 1; i < ok.size(); i++)
            if (ok.get(i).date().isBefore(ok.get(i - 1).date())) {
                warnings.add("The rows are not in date order (row " + ok.get(i).row()
                        + "); running balances are checked in file order");
                break;
            }

        // Running balances, opening and closing.
        BigDecimal opening = null;
        BigDecimal closing = null;
        String source = "NONE";
        long withBalance = ok.stream().filter(r -> r.balance() != null).count();
        if (!ok.isEmpty() && withBalance > 0) {
            if (withBalance < ok.size())
                warnings.add((ok.size() - withBalance) + " rows have no running balance; they were not checked");
            for (int i = 1; i < ok.size(); i++) {
                var prev = ok.get(i - 1);
                var cur = ok.get(i);
                if (prev.balance() == null || cur.balance() == null) continue;
                BigDecimal expected = prev.balance().add(cur.amount());
                if (expected.compareTo(cur.balance()) != 0)
                    errors.add("Row " + cur.row() + ": the running balance is " + amount(cur.balance())
                            + " but the previous balance and this amount give " + amount(expected));
            }
            if (ok.getFirst().balance() != null) {
                opening = ok.getFirst().balance().subtract(ok.getFirst().amount());
                source = "RUNNING";
            }
            if (ok.getLast().balance() != null) {
                closing = ok.getLast().balance();
                source = "RUNNING";
            }
        }
        BigDecimal total = ok.stream().map(StatementParser.Row::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (c.openingBalance() != null) {
            if (opening != null && opening.compareTo(c.openingBalance()) != 0)
                errors.add("The statement's opening balance is " + amount(c.openingBalance())
                        + " but its first running balance implies " + amount(opening));
            opening = c.openingBalance();
            if ("NONE".equals(source)) source = "DECLARED";
        }
        if (c.closingBalance() != null) {
            if (closing != null && closing.compareTo(c.closingBalance()) != 0)
                errors.add("The statement's closing balance is " + amount(c.closingBalance())
                        + " but its last running balance is " + amount(closing));
            if (opening != null && opening.add(total).compareTo(c.closingBalance()) != 0)
                errors.add("Opening balance " + amount(opening) + " plus the lines (" + amount(total) + ") gives "
                        + amount(opening.add(total)) + ", not the closing balance " + amount(c.closingBalance()));
            closing = c.closingBalance();
            if ("NONE".equals(source)) source = "DECLARED";
        }

        // Classify the rows.
        LocalDate openingDate = BankingRules.opening(account);
        LocalDate reconciled =
                BankingRules.lastFinalised(s, a.tenant(), account.get("id").toString());
        LocalDate today = Store.today();
        var fingerprints = new ArrayList<String>();
        for (var r : ok)
            fingerprints.add(StatementParser.fingerprint(r.date(), r.amount(), r.reference(), r.description()));
        var existing = new HashMap<String, Integer>();
        if (!fingerprints.isEmpty())
            for (var row : s.list("""
                    SELECT fingerprint,COUNT(*) AS n FROM bank_statement_lines
                    WHERE tenant_id=? AND bank_account_id=? AND fingerprint IN (SELECT jsonb_array_elements_text(?::jsonb))
                    GROUP BY fingerprint""", a.tenant(), account.get("id"), s.encode(fingerprints)))
                existing.put(row.get("fingerprint").toString(), ((Number) row.get("n")).intValue());
        for (int i = 0; i < ok.size(); i++) {
            var r = ok.get(i);
            String fp = fingerprints.get(i);
            if (r.date().isAfter(today)) {
                String msg = "Row " + r.row() + ": dated " + r.date() + ", in the future";
                errors.add(msg);
                outcomes.add(new Outcome(r, "ERROR", null, msg));
            } else if (r.amount().signum() == 0) {
                outcomes.add(new Outcome(r, "SKIPPED", "ZERO", "No amount (a balance or information row)"));
            } else if (existing.getOrDefault(fp, 0) > 0) {
                existing.merge(fp, -1, Integer::sum);
                outcomes.add(new Outcome(
                        r, "SKIPPED", "DUPLICATE", "Already imported (same date, amount, reference and description)"));
            } else if (!r.date().isAfter(openingDate)) {
                outcomes.add(new Outcome(
                        r, "SKIPPED", "BEFORE_OPENING", "On or before the opening reconciled date " + openingDate));
            } else if (reconciled != null && !r.date().isAfter(reconciled)) {
                outcomes.add(new Outcome(
                        r, "SKIPPED", "RECONCILED", "Inside the reconciliation finalised up to " + reconciled));
            } else outcomes.add(new Outcome(r, "IMPORT", null, null));
        }
        outcomes.sort(java.util.Comparator.comparingInt(o -> o.row().row()));
        LocalDate from = ok.stream()
                .map(StatementParser.Row::date)
                .min(LocalDate::compareTo)
                .orElse(null);
        LocalDate to = ok.stream()
                .map(StatementParser.Row::date)
                .max(LocalDate::compareTo)
                .orElse(null);
        // Does the statement start where the lines already imported end?
        if (opening != null && from != null && from.isAfter(openingDate)) {
            BigDecimal before = dec(account.get("opening_balance"))
                    .add(dec(s.db().queryForObject(
                                    "SELECT COALESCE(SUM(amount),0) FROM bank_statement_lines WHERE tenant_id=? AND bank_account_id=? AND txn_date>? AND txn_date<?",
                                    BigDecimal.class,
                                    a.tenant(),
                                    account.get("id"),
                                    openingDate,
                                    from)));
            if (before.compareTo(opening) != 0)
                warnings.add("The statement opens at " + amount(opening) + " but the opening balance and the lines "
                        + "imported before " + from + " add up to " + amount(before)
                        + ": lines may be missing between statements");
        }
        return new Analysis(outcomes, errors, warnings, from, to, opening, closing, source);
    }

    private static Map<String, Object> summary(Analysis analysis) {
        var out = new LinkedHashMap<String, Object>();
        var importable = analysis.importable();
        var reasons = new LinkedHashMap<String, Long>();
        for (var o : analysis.skipped()) reasons.merge(o.reason(), 1L, Long::sum);
        out.put("ok", analysis.errors().isEmpty() && !importable.isEmpty());
        out.put("total", analysis.rows().size());
        out.put("importable", importable.size());
        out.put(
                "importAmount",
                importable.stream().map(o -> o.row().amount()).reduce(BigDecimal.ZERO, BigDecimal::add));
        out.put("skipped", analysis.skipped().size());
        out.put("skippedByReason", reasons);
        out.put("errors", analysis.errors());
        out.put("warnings", analysis.warnings());
        out.put("periodFrom", analysis.from() == null ? null : analysis.from().toString());
        out.put("periodTo", analysis.to() == null ? null : analysis.to().toString());
        out.put("openingBalance", analysis.opening());
        out.put("closingBalance", analysis.closing());
        out.put("balanceSource", analysis.balanceSource());
        return out;
    }
}
