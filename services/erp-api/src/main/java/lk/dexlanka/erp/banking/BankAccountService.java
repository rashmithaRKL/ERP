package lk.dexlanka.erp.banking;

import static lk.dexlanka.erp.banking.BankingRules.FINANCE;
import static lk.dexlanka.erp.banking.BankingRules.amount;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bank accounts for reconciliation (V80, FINANCE and ADMIN): a ledger account of the bank kind ({@link
 * BankingRules#ELIGIBLE}) with the bank's name, the last four digits of the account number, the workspace currency and
 * the opening reconciled balance and date. The opening fields change only until a reconciliation is finalised.
 */
@Service
public class BankAccountService {
    private final Store s;

    BankAccountService(Store s) {
        this.s = s;
    }

    @Transactional
    public Map<String, Object> register(Actor a, BankingCommands.Account c, String key) {
        a.allow(FINANCE);
        LocalDate opening = BankingRules.date(c.openingDate(), "opening date");
        String last4 = BankingRules.last4(c.accountNumber());
        return s.once(a, key, "bank-account-create", c, () -> {
            var gl = s.one("SELECT * FROM gl_accounts WHERE tenant_id=? AND id=?", a.tenant(), c.glAccountId());
            require(
                    s.list(
                                            "SELECT 1 FROM (" + BankingRules.ELIGIBLE + ") x WHERE x.id=?",
                                            a.tenant(),
                                            a.tenant(),
                                            a.tenant(),
                                            a.tenant(),
                                            a.tenant(),
                                            c.glAccountId())
                                    .size()
                            == 1,
                    "Account " + gl.get("code")
                            + " is not a bank account: choose BANK or an asset account grouped with it");
            require(
                    Boolean.TRUE.equals(gl.get("active")) && Boolean.TRUE.equals(gl.get("postable")),
                    "Account " + gl.get("code") + " is inactive or a header account");
            require(
                    s.list(
                                    "SELECT 1 FROM bank_accounts WHERE tenant_id=? AND gl_account_id=?",
                                    a.tenant(),
                                    c.glAccountId())
                            .isEmpty(),
                    "Account " + gl.get("code") + " is already registered for bank reconciliation");
            require(!opening.isAfter(Store.today()), "The opening date cannot be in the future");
            String id = Store.id();
            s.db().update(
                            """
                            INSERT INTO bank_accounts(id,tenant_id,gl_account_id,bank_name,account_last4,currency,opening_date,
                                                      opening_balance,created_by,updated_by)
                            VALUES(?,?,?,?,?,(SELECT currency FROM tenants WHERE id=?),?,?,?,?)""",
                            id,
                            a.tenant(),
                            c.glAccountId(),
                            c.bankName().strip(),
                            last4,
                            a.tenant(),
                            opening,
                            c.openingBalance(),
                            a.id(),
                            a.id());
            var account = BankingRules.account(s, a, id, false);
            s.audit(
                    a,
                    "BANK_ACCOUNT_REGISTERED",
                    BankingRules.label(account),
                    "Ledger account " + gl.get("code") + " · opening reconciled balance Rs. "
                            + amount(c.openingBalance()) + " on " + opening,
                    "BANK_ACCOUNT",
                    id,
                    null,
                    audited(account));
            return result(account);
        });
    }

    @Transactional
    public Map<String, Object> update(Actor a, String id, BankingCommands.AccountUpdate c, String key) {
        a.allow(FINANCE);
        LocalDate opening = BankingRules.date(c.openingDate(), "opening date");
        String last4 = c.accountNumber() == null ? null : BankingRules.last4(c.accountNumber());
        return s.once(a, key, "bank-account-update:" + id, c, () -> {
            var before = BankingRules.account(s, a, id, true);
            boolean openingChanged = !opening.equals(BankingRules.opening(before))
                    || Store.dec(before.get("opening_balance")).compareTo(c.openingBalance()) != 0;
            if (openingChanged) {
                require(
                        BankingRules.lastFinalised(s, a.tenant(), id) == null,
                        "The opening balance cannot change after a reconciliation was finalised");
                require(!opening.isAfter(Store.today()), "The opening date cannot be in the future");
                require(
                        s.list("""
                                        SELECT 1 FROM bank_statement_lines WHERE tenant_id=? AND bank_account_id=? AND match_id IS NOT NULL
                                        AND txn_date<=? LIMIT 1""", a.tenant(), id, opening).isEmpty(),
                        "Matched statement lines are dated on or before " + opening + "; unmatch them first");
                require(
                        s.list("""
                                        SELECT 1 FROM bank_match_ledger_lines ml JOIN bank_matches m ON m.tenant_id=ml.tenant_id AND m.id=ml.match_id
                                        JOIN journal_lines l ON l.tenant_id=ml.tenant_id AND in_company(l.company_id) AND l.id=ml.journal_line_id
                                        JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                                        WHERE ml.tenant_id=? AND m.bank_account_id=? AND e.posting_date<=? LIMIT 1""", a.tenant(), id, opening).isEmpty(),
                        "Matched ledger lines are dated on or before " + opening + "; unmatch them first");
            }
            s.db().update(
                            """
                            UPDATE bank_accounts SET bank_name=?,account_last4=COALESCE(?,account_last4),opening_date=?,opening_balance=?,
                                   active=?,updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND id=?""",
                            c.bankName().strip(),
                            last4,
                            opening,
                            c.openingBalance(),
                            c.active(),
                            a.id(),
                            a.tenant(),
                            id);
            var account = BankingRules.account(s, a, id, false);
            s.audit(
                    a,
                    "BANK_ACCOUNT_UPDATED",
                    BankingRules.label(account),
                    (openingChanged
                                    ? "Opening reconciled balance Rs. " + amount(c.openingBalance()) + " on " + opening
                                    : "Details updated")
                            + (Boolean.TRUE.equals(before.get("active")) && !c.active() ? " · deactivated" : "")
                            + (!Boolean.TRUE.equals(before.get("active")) && c.active() ? " · reactivated" : ""),
                    "BANK_ACCOUNT",
                    id,
                    audited(before),
                    audited(account));
            return result(account);
        });
    }

    /** EP-1b: the fields of a bank account recorded before and after a change (no full account number is stored). */
    private static Map<String, Object> audited(Map<String, Object> account) {
        return Store.values(
                "bank_name", account.get("bank_name"),
                "account_last4", account.get("account_last4"),
                "opening_date", account.get("opening_date_text"),
                "opening_balance", account.get("opening_balance"),
                "active", account.get("active"));
    }

    static Map<String, Object> result(Map<String, Object> account) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", account.get("id"));
        out.put("bankName", account.get("bank_name"));
        out.put("accountLast4", account.get("account_last4"));
        out.put("accountCode", str(account, "account_code"));
        out.put("currency", account.get("currency"));
        out.put("openingDate", account.get("opening_date_text"));
        out.put("openingBalance", account.get("opening_balance"));
        out.put("active", account.get("active"));
        return out;
    }
}
