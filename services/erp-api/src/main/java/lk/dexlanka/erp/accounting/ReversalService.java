package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.accounting.AccountingRules.FINANCE;
import static lk.dexlanka.erp.accounting.AccountingRules.amount;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.backdating.BackdatingControl;
import lk.dexlanka.erp.backdating.BackdatingDocument;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

/**
 * Reversal of a posted journal entry (V24, FINANCE and ADMIN): a manual journal's entry, at most once (unique index
 * {@code journal_entries_reversed_once}), never a reversal itself. The REVERSAL entry repeats the original lines with
 * debit and credit swapped, keeps the original reference, and is dated in an open period on or after the original
 * posting date (default today). Reversing a manual journal's entry marks the journal REVERSED. Audited with the reason.
 *
 * <p>V79: a year-end CLOSING entry is not reversed here; reopening its fiscal year reverses it ({@link #reverseClosing},
 * the same reversal dated the year's last day). {@link EntryOwner} names its year-end close for the entry view.
 *
 * <p>EP-1c: an entry owned by a document ({@link EntryOwner}: every SYSTEM posting, and any entry a document links
 * through {@code entry_id} or {@code reversal_entry_id}) is refused with HTTP 409 naming the document (property {@code
 * owner}). Reversing it here would correct the ledger only and leave the document, stock and subledgers out of step;
 * the document's own reversal or correction (receipt or payment reversal, credit note, return, adjustment) keeps them
 * together.
 *
 * <p>V80: an entry with bank lines in a finalised bank reconciliation is refused by the database
 * ({@code journal_entries_bank_reconciled}, 409) until an administrator reopens that reconciliation.
 */
@Service
public class ReversalService {
    private final Store s;
    private final BackdatingControl backdating;

    ReversalService(Store s, BackdatingControl backdating) {
        this.s = s;
        this.backdating = backdating;
    }

    @Transactional
    public Map<String, Object> reverse(Actor a, String entryId, AccountingCommands.Reverse c, String key) {
        a.allow(FINANCE);
        LocalDate requested = AccountingRules.optionalDate(c.postingDate(), "posting date");
        return s.once(a, key, "je-reverse:" + entryId, c, () -> {
            var entry = s.one(
                    "SELECT * FROM journal_entries WHERE tenant_id=? AND in_company(journal_entries.company_id) AND id=? FOR UPDATE",
                    a.tenant(),
                    entryId);
            String reference = str(entry, "reference");
            // V79: a year-end closing journal is reversed only by reopening its fiscal year (ADMIN, audited).
            require(
                    !Store.CLOSING.equals(entry.get("source")),
                    "Entry " + reference + " is a year-end closing journal; reopen its fiscal year to reverse it");
            require(
                    !Store.REVERSAL.equals(entry.get("source")),
                    "Entry " + reference + " is itself a reversal; post a new manual journal instead");
            String owner = EntryOwner.of(s, a.tenant(), entry);
            if (owner != null) {
                var problem = ProblemDetail.forStatusAndDetail(
                        HttpStatus.CONFLICT,
                        "Entry " + reference + " belongs to " + owner
                                + "; reverse or correct it through that document so the document, stock and ledger"
                                + " stay in step");
                problem.setProperty("owner", owner);
                throw new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
            }
            return reverseEntry(a, entry, requested, c.reason().strip());
        });
    }

    /**
     * V79: reverses a closing journal when its fiscal year is reopened ({@link YearEndService#reopen}, inside its
     * transaction): the same reversal as {@link #reverse}, dated {@code date}. The EP-1c owner guard does not apply:
     * the reopen is the closing journal's own (audited, ADMIN-only) correction.
     */
    Map<String, Object> reverseClosing(Actor a, String entryId, LocalDate date, String reason) {
        var entry = s.one(
                "SELECT * FROM journal_entries WHERE tenant_id=? AND in_company(journal_entries.company_id) AND id=? FOR UPDATE",
                a.tenant(),
                entryId);
        require(
                Store.CLOSING.equals(entry.get("source")),
                "Entry " + str(entry, "reference") + " is no closing journal");
        return reverseEntry(a, entry, date, reason);
    }

    /** The reversal of one locked entry row (the body of both commands). */
    private Map<String, Object> reverseEntry(Actor a, Map<String, Object> entry, LocalDate requested, String reason) {
        String entryId = str(entry, "id");
        String reference = str(entry, "reference");
        require(
                !Store.REVERSAL.equals(entry.get("source")),
                "Entry " + reference + " is itself a reversal; post a new manual journal instead");
        var earlier = s.list(
                "SELECT reference,posting_date::text AS posting_date FROM journal_entries WHERE tenant_id=? AND in_company(journal_entries.company_id) AND reverses_entry_id=?",
                a.tenant(),
                entryId);
        require(
                earlier.isEmpty(),
                "Entry " + reference + " was already reversed on "
                        + earlier.stream()
                                .findFirst()
                                .map(r -> str(r, "posting_date"))
                                .orElse(""));
        LocalDate original = LocalDate.parse(entry.get("posting_date").toString());
        LocalDate date = requested == null ? Store.today() : requested;
        if (requested == null && date.isBefore(original)) date = original;
        require(!date.isBefore(original), "A reversal cannot be dated before the entry it reverses (" + original + ")");
        var lines = new ArrayList<Store.JournalLine>();
        BigDecimal total = BigDecimal.ZERO;
        for (var l : s.list(
                "SELECT * FROM journal_lines WHERE tenant_id=? AND in_company(journal_lines.company_id) AND entry_id=? ORDER BY debit DESC,id",
                a.tenant(),
                entryId)) {
            String account = str(l, "account");
            AccountingRules.postable(s, a.tenant(), account, "Cannot reverse: ");
            lines.add(new Store.JournalLine(account, dec(l.get("credit")), dec(l.get("debit")), "Reversal"));
            total = total.add(dec(l.get("debit")));
        }
        // MB-27h: a reversal dated before the backdating window needs an approval; a closing journal's (year reopen)
        // is dated the year's last day by definition and has its own controls.
        if (!Store.CLOSING.equals(entry.get("source")))
            backdating.authorise(a, BackdatingDocument.JOURNAL_REVERSAL, entryId, date, reference);
        String reversal = s.journal(
                a,
                reference,
                "Reversal of " + str(entry, "description") + " · " + reason,
                date,
                Store.REVERSAL,
                entryId,
                lines);
        int journals = s.db().update("""
                        UPDATE manual_journals SET status='REVERSED',reversal_entry_id=?,reversed_by=?,reversed_at=now(),reversal_reason=?
                        WHERE tenant_id=? AND entry_id=? AND status='POSTED'""", reversal, a.id(), reason, a.tenant(), entryId);
        s.audit(
                a,
                "JOURNAL_REVERSED",
                reference,
                (journals > 0 ? "Manual journal" : "Entry") + " of " + original + " (Rs. " + amount(total)
                        + ") reversed on " + date + ": " + reason);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", reversal);
        out.put("reversesEntryId", entryId);
        out.put("reference", reference);
        out.put("postingDate", date.toString());
        out.put("total", total);
        return out;
    }
}
