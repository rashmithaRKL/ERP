package lk.dexlanka.erp.banking;

import static lk.dexlanka.erp.banking.BankingRules.FINANCE;
import static lk.dexlanka.erp.banking.BankingRules.amount;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.accounting.AccountingCommands;
import lk.dexlanka.erp.accounting.ManualJournalService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Matching statement lines to the bank account's ledger lines (V80, FINANCE and ADMIN), and journals for bank charges,
 * interest and other unrecorded statement items.
 *
 * <p>A match is one statement line to one or more ledger lines, or several statement lines to one ledger line, whose
 * amounts add up exactly (money in positive on both sides). Lines are matched once; lines on or before the opening date
 * are not matched. Confirming a suggestion is a match of kind SUGGESTED (the rule and score are kept); nothing is ever
 * matched automatically except a journal created from a statement line, once it posts (database trigger). A match can be
 * undone until a finalised reconciliation locks it.
 *
 * <p>Journals go through the V24 manual-journal path ({@link ManualJournalService}: created and submitted in this
 * transaction, joining it), so the {@code MANUAL_JOURNAL} approval policy applies: a journal that needs a second person
 * waits for approval in Accounting → Journals and is matched when it is approved.
 */
@Service
public class MatchingService {
    private final Store s;
    private final ManualJournalService journals;

    MatchingService(Store s, ManualJournalService journals) {
        this.s = s;
        this.journals = journals;
    }

    @Transactional
    public Map<String, Object> match(Actor a, String accountId, BankingCommands.Match c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "bank-match:" + accountId, c, () -> {
            var account = BankingRules.account(s, a, accountId, true);
            BankingRules.notAwaitingApproval(s, a.tenant(), accountId);
            LocalDate opening = BankingRules.opening(account);
            String code = str(account, "account_code");
            var seenStatement = new HashSet<String>();
            var seenLedger = new HashSet<String>();
            var created = new ArrayList<Map<String, Object>>();
            BigDecimal total = BigDecimal.ZERO;
            for (var g : c.groups()) {
                require(
                        g.statementLineIds().size() == 1 || g.ledgerLineIds().size() == 1,
                        "Match one statement line to several ledger lines, or several statement lines to one ledger line");
                LocalDate last = opening;
                BigDecimal statementSum = BigDecimal.ZERO;
                for (String id : g.statementLineIds()) {
                    require(seenStatement.add(id), "A statement line is listed twice");
                    var line = s.one(
                            "SELECT *,txn_date::text AS d FROM bank_statement_lines WHERE tenant_id=? AND id=? FOR UPDATE",
                            a.tenant(),
                            id);
                    require(
                            accountId.equals(line.get("bank_account_id")),
                            "The statement line of " + line.get("d") + " belongs to another bank account");
                    require(
                            line.get("match_id") == null,
                            "The statement line of " + line.get("d") + " (Rs. " + amount(dec(line.get("amount")))
                                    + ") is already matched");
                    LocalDate d = LocalDate.parse(str(line, "d"));
                    require(
                            d.isAfter(opening),
                            "The statement line of " + d + " is before the opening date " + opening);
                    if (d.isAfter(last)) last = d;
                    statementSum = statementSum.add(dec(line.get("amount")));
                }
                BigDecimal ledgerSum = BigDecimal.ZERO;
                for (String id : g.ledgerLineIds()) {
                    require(seenLedger.add(id), "A ledger line is listed twice");
                    var line = s.one("""
                            SELECT l.*,e.posting_date::text AS d,e.reference FROM journal_lines l
                            JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                            WHERE l.tenant_id=? AND in_company(l.company_id) AND l.id=?""", a.tenant(), id);
                    require(
                            code.equals(line.get("account")),
                            "Ledger line " + line.get("reference") + " is not on account " + code);
                    require(
                            s.list(
                                            "SELECT 1 FROM bank_match_ledger_lines WHERE tenant_id=? AND journal_line_id=? FOR UPDATE",
                                            a.tenant(),
                                            id)
                                    .isEmpty(),
                            "Ledger line " + line.get("reference") + " of " + line.get("d") + " is already matched");
                    LocalDate d = LocalDate.parse(str(line, "d"));
                    require(
                            d.isAfter(opening),
                            "Ledger line " + line.get("reference") + " is dated on or before the opening date "
                                    + opening);
                    if (d.isAfter(last)) last = d;
                    ledgerSum = ledgerSum.add(dec(line.get("debit")).subtract(dec(line.get("credit"))));
                }
                require(
                        statementSum.compareTo(ledgerSum) == 0,
                        "The amounts do not add up: statement lines Rs. " + amount(statementSum) + ", ledger lines Rs. "
                                + amount(ledgerSum));
                String kind = g.kind() == null ? "MANUAL" : g.kind();
                String rule = g.rule() == null || g.rule().isBlank()
                        ? (g.statementLineIds().size() == 1 && g.ledgerLineIds().size() == 1
                                ? "Matched by hand"
                                : "Matched by hand: " + g.statementLineIds().size() + " statement line(s) to "
                                        + g.ledgerLineIds().size() + " ledger line(s), equal totals")
                        : g.rule().strip();
                String matchId = Store.id();
                s.db().update(
                                """
                                INSERT INTO bank_matches(id,tenant_id,bank_account_id,kind,rule,score,amount,cleared_on,created_by)
                                VALUES(?,?,?,?,?,?,?,?,?)""",
                                matchId,
                                a.tenant(),
                                accountId,
                                kind,
                                rule,
                                "SUGGESTED".equals(kind) ? g.score() : null,
                                statementSum,
                                last,
                                a.id());
                for (String id : g.ledgerLineIds())
                    s.db().update(
                                    "INSERT INTO bank_match_ledger_lines(tenant_id,match_id,journal_line_id) VALUES(?,?,?)",
                                    a.tenant(),
                                    matchId,
                                    id);
                for (String id : g.statementLineIds())
                    s.db().update(
                                    "UPDATE bank_statement_lines SET match_id=? WHERE tenant_id=? AND id=?",
                                    matchId,
                                    a.tenant(),
                                    id);
                total = total.add(statementSum);
                var m = new LinkedHashMap<String, Object>();
                m.put("id", matchId);
                m.put("kind", kind);
                m.put("amount", statementSum);
                m.put("clearedOn", last.toString());
                m.put("statementLines", g.statementLineIds().size());
                m.put("ledgerLines", g.ledgerLineIds().size());
                created.add(m);
            }
            long suggested = c.groups().stream()
                    .filter(g -> "SUGGESTED".equals(g.kind()))
                    .count();
            s.audit(
                    a,
                    "BANK_LINES_MATCHED",
                    BankingRules.label(account),
                    created.size() + (created.size() == 1 ? " match" : " matches") + " (" + suggested
                            + " confirmed suggestions) · " + seenStatement.size() + " statement and "
                            + seenLedger.size() + " ledger lines · net Rs. " + amount(total)
                            + (c.groups().size() == 1
                                    ? " · " + created.getFirst().get("kind") + ": "
                                            + rule(c.groups().getFirst())
                                    : ""));
            return Map.of("matches", created);
        });
    }

    private static String memo(Map<String, Object> line) {
        String text = str(line, "description").isBlank() ? str(line, "reference") : str(line, "description");
        return text.length() > 200 ? text.substring(0, 200) : text;
    }

    private static String rule(BankingCommands.Group g) {
        return g.rule() == null || g.rule().isBlank() ? "by hand" : g.rule().strip();
    }

    @Transactional
    public Map<String, Object> unmatch(Actor a, String matchId, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "bank-unmatch:" + matchId, Map.of(), () -> {
            var match = s.one("SELECT * FROM bank_matches WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), matchId);
            String accountId = str(match, "bank_account_id");
            var account = BankingRules.account(s, a, accountId, true);
            if (match.get("reconciliation_id") != null) {
                var rec = s.one(
                        "SELECT number,status FROM bank_reconciliations WHERE tenant_id=? AND id=?",
                        a.tenant(),
                        match.get("reconciliation_id"));
                require(
                        !"FINALISED".equals(rec.get("status")),
                        "This match is part of the finalised reconciliation " + rec.get("number")
                                + "; an administrator must reopen it first");
            }
            BankingRules.notAwaitingApproval(s, a.tenant(), accountId);
            int lines = s.db().update(
                            "UPDATE bank_statement_lines SET match_id=NULL WHERE tenant_id=? AND match_id=?",
                            a.tenant(),
                            matchId);
            int ledger = s.db().queryForObject(
                            "SELECT COUNT(*) FROM bank_match_ledger_lines WHERE tenant_id=? AND match_id=?",
                            Integer.class,
                            a.tenant(),
                            matchId);
            s.db().update("DELETE FROM bank_matches WHERE tenant_id=? AND id=?", a.tenant(), matchId);
            s.audit(
                    a,
                    "BANK_LINES_UNMATCHED",
                    BankingRules.label(account),
                    "Match of Rs. " + amount(dec(match.get("amount"))) + " undone (" + lines + " statement and "
                            + ledger
                            + " ledger lines; was " + str(match, "kind").toLowerCase(java.util.Locale.ROOT) + ": "
                            + match.get("rule") + ")");
            var out = new LinkedHashMap<String, Object>();
            out.put("id", matchId);
            out.put("statementLines", lines);
            out.put("ledgerLines", ledger);
            return out;
        });
    }

    /**
     * Creates a manual journal for an unmatched statement line and submits it: bank charges (money out, Dr {@code
     * BANK_CHARGES}), interest received (money in, Cr {@code INTEREST_INCOME}) or another account. Posted at once when
     * the MANUAL_JOURNAL policy needs no second person (and then matched by the database trigger); otherwise it awaits
     * approval.
     */
    @Transactional
    public Map<String, Object> journal(Actor a, String lineId, BankingCommands.LineJournal c, String key) {
        a.allow(FINANCE);
        LocalDate requested = BankingRules.optionalDate(c.postingDate(), "posting date");
        return s.once(a, key, "bank-journal:" + lineId, c, () -> {
            var line = s.one(
                    "SELECT *,txn_date::text AS d FROM bank_statement_lines WHERE tenant_id=? AND id=? FOR UPDATE",
                    a.tenant(),
                    lineId);
            var account = BankingRules.account(s, a, str(line, "bank_account_id"), true);
            BankingRules.notAwaitingApproval(s, a.tenant(), str(account, "id"));
            require(line.get("match_id") == null, "This statement line is already matched");
            if (line.get("journal_id") != null) {
                var j = s.one(
                        "SELECT number,status FROM manual_journals WHERE tenant_id=? AND in_company(manual_journals.company_id) AND id=?",
                        a.tenant(),
                        line.get("journal_id"));
                require(
                        false,
                        "Journal " + j.get("number") + " (" + str(j, "status").toLowerCase(java.util.Locale.ROOT)
                                + ") was already created from this statement line");
            }
            BigDecimal amount = dec(line.get("amount"));
            LocalDate lineDate = LocalDate.parse(str(line, "d"));
            LocalDate date = requested == null ? lineDate : requested;
            LocalDate opening = BankingRules.opening(account);
            require(date.isAfter(opening), "The journal must be dated after the opening date " + opening);
            require(!date.isAfter(Store.today()), "The journal cannot be dated in the future");
            s.openPeriod(a, date);
            String bank = str(account, "account_code");
            String counter;
            String what;
            switch (c.kind()) {
                case "CHARGE" -> {
                    require(amount.signum() < 0, "A bank charge is money out of the account; this line is money in");
                    counter = "BANK_CHARGES";
                    what = "Bank charges";
                }
                case "INTEREST" -> {
                    require(amount.signum() > 0, "Interest received is money into the account; this line is money out");
                    counter = "INTEREST_INCOME";
                    what = "Interest received";
                }
                default -> {
                    counter = BankingRules.blankToNull(c.account());
                    require(counter != null, "Choose the account to post this statement line to");
                    require(!counter.equals(bank), "Choose an account other than the bank account itself");
                    what = amount.signum() < 0 ? "Bank payment" : "Bank receipt";
                }
            }
            BigDecimal abs = amount.abs();
            var lines = amount.signum() < 0
                    ? List.of(
                            new AccountingCommands.Line(counter, abs, null, memo(line)),
                            new AccountingCommands.Line(bank, null, abs, "Bank statement " + lineDate))
                    : List.of(
                            new AccountingCommands.Line(bank, abs, null, "Bank statement " + lineDate),
                            new AccountingCommands.Line(counter, null, abs, memo(line)));
            String narration = BankingRules.blankToNull(c.narration()) != null
                    ? c.narration().strip()
                    : what + " per bank statement of " + lineDate + ": "
                            + (str(line, "description").isBlank() ? str(line, "reference") : str(line, "description"));
            if (narration.length() > 400) narration = narration.substring(0, 400);
            var created = journals.create(
                    a, new AccountingCommands.Journal(date.toString(), narration, lines), "bank-jv-" + Store.id());
            String journalId = str(created, "id");
            s.db().update(
                            "UPDATE bank_statement_lines SET journal_id=? WHERE tenant_id=? AND id=?",
                            journalId,
                            a.tenant(),
                            lineId);
            var submitted = journals.submit(a, journalId, "bank-jvs-" + Store.id());
            boolean matched =
                    s.one("SELECT match_id FROM bank_statement_lines WHERE tenant_id=? AND id=?", a.tenant(), lineId)
                                    .get("match_id")
                            != null;
            s.audit(
                    a,
                    "BANK_JOURNAL_CREATED",
                    str(created, "number"),
                    what + " Rs. " + amount(abs) + " from the statement line of " + lineDate + " ("
                            + BankingRules.label(account) + ") · " + counter + " · "
                            + ("POSTED".equals(submitted.get("status"))
                                    ? "posted and matched"
                                    : "awaiting approval; matched when posted"));
            var out = new LinkedHashMap<String, Object>();
            out.put("journalId", journalId);
            out.put("number", created.get("number"));
            out.put("status", submitted.get("status"));
            out.put("matched", matched);
            return out;
        });
    }
}
