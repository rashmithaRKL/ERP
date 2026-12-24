package lk.dexlanka.erp.banking;

import static lk.dexlanka.erp.banking.BankingRules.FINANCE;
import static lk.dexlanka.erp.banking.BankingRules.amount;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bank reconciliations (V80): one per bank account and statement end date, in date order. OPEN while the user matches;
 * finalising (FINANCE or ADMIN) needs a zero difference ({@link ReconciliationFigures}) and locks every match cleared
 * by the end date, so those statement lines and ledger lines can no longer be unmatched and the entries behind the
 * ledger lines can no longer be reversed (database triggers). When the person finalising also created adjustment
 * journals from this period's statement lines, a second person (FINANCE or ADMIN, never the submitter or the journals'
 * creator) approves the finalisation instead — the independence rule of the approval policies. Only an administrator
 * reopens the latest finalised reconciliation, with a reason (audited); the next finalisation freezes a new version of
 * the outstanding items.
 */
@Service
public class ReconciliationService {
    private final Store s;
    private final ReconciliationFigures figures;

    ReconciliationService(Store s, ReconciliationFigures figures) {
        this.s = s;
        this.figures = figures;
    }

    @Transactional
    public Map<String, Object> create(Actor a, String accountId, BankingCommands.Reconciliation c, String key) {
        a.allow(FINANCE);
        LocalDate end = BankingRules.date(c.endDate(), "statement end date");
        return s.once(a, key, "bank-rec-create:" + accountId, c, () -> {
            var account = BankingRules.account(s, a, accountId, true);
            require(Boolean.TRUE.equals(account.get("active")), BankingRules.label(account) + " is inactive");
            checkEndDate(a, account, end, null);
            var open = s.list(
                    "SELECT number FROM bank_reconciliations WHERE tenant_id=? AND bank_account_id=? AND status<>'FINALISED'",
                    a.tenant(),
                    accountId);
            require(
                    open.isEmpty(),
                    "Reconciliation " + (open.isEmpty() ? "" : open.getFirst().get("number"))
                            + " of this bank account is still in progress; finish or delete it first");
            String id = Store.id();
            String number = BankingRules.number(s, a, "REC", "bank_reconciliations");
            s.db().update("""
                            INSERT INTO bank_reconciliations(id,tenant_id,bank_account_id,number,end_date,declared_balance,created_by,updated_by)
                            VALUES(?,?,?,?,?,?,?,?)""", id, a.tenant(), accountId, number, end, c.statementBalance(), a.id(), a.id());
            s.audit(
                    a,
                    "BANK_RECONCILIATION_CREATED",
                    number,
                    BankingRules.label(account) + " · statement end date " + end
                            + (c.statementBalance() == null
                                    ? ""
                                    : " · statement balance Rs. " + amount(c.statementBalance())));
            return result(a, id);
        });
    }

    @Transactional
    public Map<String, Object> update(Actor a, String id, BankingCommands.Reconciliation c, String key) {
        a.allow(FINANCE);
        LocalDate end = BankingRules.date(c.endDate(), "statement end date");
        return s.once(a, key, "bank-rec-update:" + id, c, () -> {
            var rec = locked(a, id);
            require("OPEN".equals(rec.get("status")), status(rec) + "; only an open reconciliation can be edited");
            var account = BankingRules.account(s, a, str(rec, "bank_account_id"), true);
            checkEndDate(a, account, end, id);
            s.db().update(
                            "UPDATE bank_reconciliations SET end_date=?,declared_balance=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            end,
                            c.statementBalance(),
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "BANK_RECONCILIATION_UPDATED",
                    str(rec, "number"),
                    "Statement end date " + end
                            + (c.statementBalance() == null
                                    ? " · statement balance from the imported lines"
                                    : " · statement balance Rs. " + amount(c.statementBalance())));
            return result(a, id);
        });
    }

    /** Finalises a zero-difference reconciliation, or sends it for approval when the finaliser made adjustments. */
    @Transactional
    public Map<String, Object> finalise(Actor a, String id, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "bank-rec-finalise:" + id, Map.of(), () -> {
            var rec = locked(a, id);
            require("OPEN".equals(rec.get("status")), status(rec) + "; only an open reconciliation can be finalised");
            var account = BankingRules.account(s, a, str(rec, "bank_account_id"), true);
            LocalDate end = LocalDate.parse(rec.get("end_date").toString());
            checkEndDate(a, account, end, id);
            var f = zeroDifference(a, rec, account, end);
            var own = adjustments(a, account, end, a.id());
            if (!own.isEmpty()) {
                String reason = "You recorded " + own.size()
                        + (own.size() == 1 ? " adjustment journal" : " adjustment journals") + " for this period ("
                        + String.join(", ", own) + "); a second person approves";
                s.db().update("""
                                UPDATE bank_reconciliations SET status='PENDING_APPROVAL',submitted_by=?,submitted_at=now(),approval_reason=?,
                                       returned_by=NULL,returned_at=NULL,return_reason=NULL,updated_by=?,updated_at=now()
                                WHERE tenant_id=? AND id=?""", a.id(), reason, a.id(), a.tenant(), id);
                s.audit(a, "BANK_RECONCILIATION_SUBMITTED", str(rec, "number"), reason);
                return result(a, id);
            }
            lock(a, rec, account, end, f, null);
            return result(a, id);
        });
    }

    @Transactional
    public Map<String, Object> approve(Actor a, String id, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "bank-rec-approve:" + id, Map.of(), () -> {
            var rec = locked(a, id);
            require(
                    "PENDING_APPROVAL".equals(rec.get("status")),
                    status(rec) + "; only a reconciliation awaiting approval can be approved");
            require(
                    !a.id().equals(rec.get("submitted_by")),
                    "A different authorized person must approve this reconciliation: you submitted it");
            var account = BankingRules.account(s, a, str(rec, "bank_account_id"), true);
            LocalDate end = LocalDate.parse(rec.get("end_date").toString());
            require(
                    adjustments(a, account, end, a.id()).isEmpty(),
                    "A different authorized person must approve this reconciliation: you recorded adjustment journals in it");
            var f = zeroDifference(a, rec, account, end);
            lock(a, rec, account, end, f, a.id());
            return result(a, id);
        });
    }

    /** PENDING_APPROVAL → OPEN with a reason (the approver sends it back, or the submitter withdraws it). */
    @Transactional
    public Map<String, Object> returnToOpen(Actor a, String id, BankingCommands.Reason c, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "bank-rec-return:" + id, c, () -> {
            var rec = locked(a, id);
            require(
                    "PENDING_APPROVAL".equals(rec.get("status")),
                    status(rec) + "; only a reconciliation awaiting approval can be returned");
            s.db().update("""
                            UPDATE bank_reconciliations SET status='OPEN',submitted_by=NULL,submitted_at=NULL,approval_reason=NULL,
                                   returned_by=?,returned_at=now(),return_reason=?,updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND id=?""", a.id(), c.reason().strip(), a.id(), a.tenant(), id);
            s.audit(
                    a,
                    "BANK_RECONCILIATION_RETURNED",
                    str(rec, "number"),
                    c.reason().strip());
            return result(a, id);
        });
    }

    /** Deletes an open reconciliation (nothing was locked by it). */
    @Transactional
    public Map<String, Object> delete(Actor a, String id, String key) {
        a.allow(FINANCE);
        return s.once(a, key, "bank-rec-delete:" + id, Map.of(), () -> {
            var rec = locked(a, id);
            require("OPEN".equals(rec.get("status")), status(rec) + "; only an open reconciliation can be deleted");
            require(
                    s.list(
                                    "SELECT 1 FROM bank_reconciliation_items WHERE tenant_id=? AND reconciliation_id=? LIMIT 1",
                                    a.tenant(),
                                    id)
                            .isEmpty(),
                    "Reconciliation " + rec.get("number") + " was finalised before; finalise it again instead");
            s.db().update("DELETE FROM bank_reconciliations WHERE tenant_id=? AND id=?", a.tenant(), id);
            s.audit(a, "BANK_RECONCILIATION_DELETED", str(rec, "number"), "Statement end date " + rec.get("end_date"));
            return Map.of("id", id, "number", rec.get("number"), "status", "DELETED");
        });
    }

    /**
     * ADMIN only, with a reason: the latest finalised reconciliation of a bank account goes back to OPEN and its locks
     * are released (matches can be undone, entries reversed).
     */
    @Transactional
    public Map<String, Object> reopen(Actor a, String id, BankingCommands.Reason c, String key) {
        a.allow("ADMIN");
        return s.once(a, key, "bank-rec-reopen:" + id, c, () -> {
            var rec = locked(a, id);
            require(
                    "FINALISED".equals(rec.get("status")),
                    status(rec) + "; only a finalised reconciliation can be reopened");
            String accountId = str(rec, "bank_account_id");
            BankingRules.account(s, a, accountId, true);
            var later = s.list(
                    "SELECT number FROM bank_reconciliations WHERE tenant_id=? AND bank_account_id=? AND status='FINALISED' AND end_date>? ORDER BY end_date DESC",
                    a.tenant(),
                    accountId,
                    rec.get("end_date"));
            require(
                    later.isEmpty(),
                    "Reconciliation " + (later.isEmpty() ? "" : later.getFirst().get("number"))
                            + " is later; reopen the latest reconciliation first");
            var open = s.list(
                    "SELECT number FROM bank_reconciliations WHERE tenant_id=? AND bank_account_id=? AND status<>'FINALISED'",
                    a.tenant(),
                    accountId);
            require(
                    open.isEmpty(),
                    "Reconciliation " + (open.isEmpty() ? "" : open.getFirst().get("number"))
                            + " is in progress; delete or finish it first");
            s.db().update("""
                            UPDATE bank_reconciliations SET status='OPEN',version=version+1,reopened_by=?,reopened_at=now(),reopen_reason=?,
                                   finalised_by=NULL,finalised_at=NULL,approved_by=NULL,submitted_by=NULL,submitted_at=NULL,approval_reason=NULL,
                                   statement_balance=NULL,book_balance=NULL,outstanding_deposits=NULL,unpresented_payments=NULL,
                                   unrecorded_items=NULL,difference=NULL,updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND id=?""", a.id(), c.reason().strip(), a.id(), a.tenant(), id);
            int released = s.db().update(
                            "UPDATE bank_matches SET reconciliation_id=NULL WHERE tenant_id=? AND reconciliation_id=?",
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "BANK_RECONCILIATION_REOPENED",
                    str(rec, "number"),
                    "Statement end date " + rec.get("end_date") + " · " + released
                            + (released == 1 ? " match unlocked: " : " matches unlocked: ")
                            + c.reason().strip(),
                    "BANK_RECONCILIATION",
                    id,
                    Map.of("status", str(rec, "status")),
                    Map.of("status", "OPEN", "reopen_reason", c.reason().strip()));
            return result(a, id);
        });
    }

    // ------------------------------------------------------------------ helpers

    private void checkEndDate(Actor a, Map<String, Object> account, LocalDate end, String self) {
        require(!end.isAfter(Store.today()), "The statement end date cannot be in the future");
        LocalDate opening = BankingRules.opening(account);
        require(end.isAfter(opening), "The statement end date must be after the opening date " + opening);
        LocalDate last = BankingRules.lastFinalised(s, a.tenant(), str(account, "id"));
        require(
                last == null || end.isAfter(last),
                "The statement end date must be after the last finalised reconciliation (" + last + ")");
        require(
                s.list(
                                "SELECT 1 FROM bank_reconciliations WHERE tenant_id=? AND bank_account_id=? AND end_date=? AND id<>?",
                                a.tenant(),
                                account.get("id"),
                                end,
                                self == null ? "" : self)
                        .isEmpty(),
                "A reconciliation of this bank account already ends on " + end);
    }

    private ReconciliationFigures.Figures zeroDifference(
            Actor a, Map<String, Object> rec, Map<String, Object> account, LocalDate end) {
        BigDecimal declared = rec.get("declared_balance") == null ? null : dec(rec.get("declared_balance"));
        var f = figures.compute(a.tenant(), account, end, declared, Integer.MAX_VALUE);
        require(
                f.difference().signum() == 0,
                "The difference is Rs. " + amount(f.difference()) + "; it must be zero to finalise"
                        + (f.openingDifference().signum() != 0
                                ? " (the opening reconciled balance differs from the book balance on the opening date by Rs. "
                                        + amount(f.openingDifference()) + ")"
                                : "")
                        + (f.statementGap().signum() != 0
                                ? " (the statement balance differs from the imported lines by Rs. "
                                        + amount(f.statementGap()) + ": lines may be missing)"
                                : ""));
        return f;
    }

    /** Posted journals created from this period's statement lines by {@code userId}. */
    private List<String> adjustments(Actor a, Map<String, Object> account, LocalDate end, String userId) {
        LocalDate last = BankingRules.lastFinalised(s, a.tenant(), str(account, "id"));
        LocalDate from = last == null ? BankingRules.opening(account) : last;
        return s.list("""
                        SELECT DISTINCT j.number FROM bank_statement_lines l
                        JOIN manual_journals j ON j.tenant_id=l.tenant_id AND in_company(j.company_id) AND j.id=l.journal_id
                        WHERE l.tenant_id=? AND l.bank_account_id=? AND l.txn_date>? AND l.txn_date<=?
                          AND j.created_by=? AND j.status='POSTED'
                        ORDER BY j.number""", a.tenant(), account.get("id"), from, end, userId).stream()
                .map(r -> str(r, "number"))
                .toList();
    }

    /** Locks the matches cleared by the end date, freezes the figures and the outstanding items, and finalises. */
    private void lock(
            Actor a,
            Map<String, Object> rec,
            Map<String, Object> account,
            LocalDate end,
            ReconciliationFigures.Figures f,
            String approver) {
        String id = str(rec, "id");
        int version = ((Number) rec.get("version")).intValue();
        int locked = s.db().update("""
                        UPDATE bank_matches SET reconciliation_id=?
                        WHERE tenant_id=? AND bank_account_id=? AND reconciliation_id IS NULL AND cleared_on<=?""", id, a.tenant(), account.get("id"), end);
        var items = new ArrayList<Object[]>();
        for (var r : f.outstanding()) {
            BigDecimal amt = dec(r.get("amount"));
            items.add(new Object[] {
                Store.id(),
                a.tenant(),
                id,
                version,
                amt.signum() > 0 ? "OUTSTANDING_DEPOSIT" : "UNPRESENTED_PAYMENT",
                LocalDate.parse(str(r, "posting_date")),
                str(r, "document").isBlank() ? str(r, "reference") : str(r, "document"),
                str(r, "description"),
                amt,
                r.get("id"),
                null
            });
        }
        for (var r : f.unrecorded())
            items.add(new Object[] {
                Store.id(),
                a.tenant(),
                id,
                version,
                "UNRECORDED_ITEM",
                LocalDate.parse(str(r, "txn_date")),
                str(r, "reference"),
                str(r, "description"),
                dec(r.get("amount")),
                null,
                r.get("id")
            });
        if (!items.isEmpty()) s.db().batchUpdate("""
                    INSERT INTO bank_reconciliation_items(id,tenant_id,reconciliation_id,version,kind,item_date,document,description,
                           amount,journal_line_id,statement_line_id)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?)""", items);
        s.db().update(
                        """
                        UPDATE bank_reconciliations SET status='FINALISED',statement_balance=?,book_balance=?,outstanding_deposits=?,
                               unpresented_payments=?,unrecorded_items=?,difference=?,finalised_by=?,finalised_at=now(),approved_by=?,
                               updated_by=?,updated_at=now()
                        WHERE tenant_id=? AND id=?""",
                        f.statementBalance(),
                        f.bookBalance(),
                        f.outstandingDeposits(),
                        f.unpresentedPayments(),
                        f.unrecordedItems(),
                        f.difference(),
                        a.id(),
                        approver,
                        a.id(),
                        a.tenant(),
                        id);
        String detail = BankingRules.label(account) + " as of " + end + " · statement Rs. "
                + amount(f.statementBalance()) + ", book Rs. " + amount(f.bookBalance())
                + " · outstanding deposits Rs. " + amount(f.outstandingDeposits()) + ", unpresented payments Rs. "
                + amount(f.unpresentedPayments()) + ", unrecorded items Rs. " + amount(f.unrecordedItems()) + " · "
                + locked + (locked == 1 ? " match locked" : " matches locked");
        // EP-1b: the lock is a sensitive change, recorded with the reconciliation's status before and after.
        // Two literal actions so AuditLabelCoverageTest can match each one to its label.
        Map<String, Object> before = Map.of("status", str(rec, "status"));
        Map<String, Object> after =
                Store.values("status", "FINALISED", "difference", f.difference(), "matches_locked", locked);
        if (approver == null) {
            s.audit(
                    a,
                    "BANK_RECONCILIATION_FINALISED",
                    str(rec, "number"),
                    detail,
                    "BANK_RECONCILIATION",
                    id,
                    before,
                    after);
        } else {
            s.audit(
                    a,
                    "BANK_RECONCILIATION_APPROVED",
                    str(rec, "number"),
                    detail,
                    "BANK_RECONCILIATION",
                    id,
                    before,
                    after);
        }
    }

    private Map<String, Object> locked(Actor a, String id) {
        return s.one("SELECT * FROM bank_reconciliations WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
    }

    private static String status(Map<String, Object> rec) {
        return "Reconciliation " + rec.get("number") + " is "
                + str(rec, "status").toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
    }

    private Map<String, Object> result(Actor a, String id) {
        return new LinkedHashMap<>(s.one("""
                SELECT id,number,status,end_date::text AS end_date,declared_balance,statement_balance,book_balance,difference,version
                FROM bank_reconciliations WHERE tenant_id=? AND id=?""", a.tenant(), id));
    }
}
