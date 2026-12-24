package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.banking.BankingCommands;
import lk.dexlanka.erp.banking.MatchingService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V118 bank-transfer verification (MB-27d; FINANCE and ADMIN). A BANK payment method with verification on posts its
 * tenders to {@value #CLEARING}, and each tender opens a PENDING transfer (database trigger on the tender). Here finance
 * configures a method, verifies a transfer against one imported bank credit of its bank account (V80), rejects it or
 * expires the overdue ones. Nobody decides a transfer they took at the till.
 *
 * <ul>
 *   <li>Verify: Dr the bank account's ledger account (the statement amount) / Cr {@value #CLEARING} (the transfer
 *       amount), a difference within the tolerance to the loss account; dated today. The statement line is matched in
 *       Banking to that bank debit through {@link MatchingService} (kind SUGGESTED, the rule names the transfer), so it
 *       counts once in the bank reconciliation; the database keeps each credit to one transfer.
 *   <li>Reject and expire: Dr the loss account / Cr {@value #CLEARING} for the transfer amount; dated today.
 * </ul>
 */
@Service
public class PosTransferService {
    static final String CLEARING = "POS_TRANSFER_CLEARING";
    static final String DEFAULT_FORMAT = "{REGISTER}-{DATE}-{SEQ}";
    static final String DEFAULT_LOSS = PosLedger.OVER_SHORT;
    /** The role that verifies transfers against the bank statement (ADMIN passes every check). */
    static final String REVIEWER = "FINANCE";
    /** Transfers one expiry command decides at most (the workspace lock is held while it runs). */
    static final int EXPIRE_BATCH = 100;

    private final Store s;
    private final PosAccess access;
    private final PosLedger ledger;
    private final MatchingService matching;
    private final WarehouseScope scope;

    PosTransferService(Store s, PosAccess access, PosLedger ledger, MatchingService matching, WarehouseScope scope) {
        this.s = s;
        this.access = access;
        this.ledger = ledger;
        this.matching = matching;
        this.scope = scope;
    }

    // ------------------------------------------------------------------ settings

    @Transactional
    public Map<String, Object> configure(Actor a, String methodId, PosTransferCommands.Settings c, String key) {
        a.allow(REVIEWER);
        return s.once(a, key, "pos-transfer-settings:" + methodId, c, () -> {
            var method = s.one(
                    "SELECT * FROM pos_payment_methods WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), methodId);
            require(
                    str(method, "type").equals("BANK"),
                    method.get("name")
                            + " is not a bank transfer method; only bank transfer / QR payments are verified");
            var rows = s.list(
                    "SELECT * FROM pos_transfer_settings WHERE tenant_id=? AND method_id=? FOR UPDATE",
                    a.tenant(),
                    methodId);
            var before = rows.isEmpty() ? null : rows.getFirst();
            boolean enabled = c.enabled();
            String bankAccountId = blank(c.bankAccountId())
                    ? (before == null ? null : str(before, "bank_account_id"))
                    : c.bankAccountId().strip();
            require(bankAccountId != null, "Choose the bank account that receives these transfers");
            var bank = bankAccount(a, bankAccountId);
            require(
                    !enabled || Boolean.TRUE.equals(bank.get("active")),
                    "Bank account " + label(bank) + " is inactive; choose an active bank account");
            String format = c.referenceFormat() == null
                    ? (before == null ? DEFAULT_FORMAT : str(before, "reference_format"))
                    : c.referenceFormat().strip();
            require(
                    format.isEmpty() || format.contains("{SEQ}"),
                    "The reference format needs {SEQ}, so that every transfer of the day gets its own reference");
            String hint = c.referenceHint() == null
                    ? (before == null ? "" : str(before, "reference_hint"))
                    : c.referenceHint().strip();
            BigDecimal tolerance = c.amountTolerance() != null
                    ? c.amountTolerance().setScale(2, RoundingMode.HALF_UP)
                    : before == null ? BigDecimal.ZERO : dec(before.get("amount_tolerance"));
            int window = c.matchWindowDays() != null
                    ? c.matchWindowDays()
                    : before == null ? 3 : ((Number) before.get("match_window_days")).intValue();
            int expiry = c.expiryDays() != null
                    ? c.expiryDays()
                    : before == null ? 7 : ((Number) before.get("expiry_days")).intValue();
            String loss = c.lossAccount() != null
                    ? c.lossAccount()
                    : before == null ? DEFAULT_LOSS : str(before, "loss_account");
            var lossRows = s.list("SELECT * FROM gl_accounts WHERE tenant_id=? AND code=?", a.tenant(), loss);
            require(
                    !lossRows.isEmpty()
                            && str(lossRows.getFirst(), "type").equals("EXPENSE")
                            && Boolean.TRUE.equals(lossRows.getFirst().get("postable"))
                            && Boolean.TRUE.equals(lossRows.getFirst().get("active")),
                    "Choose an active, postable expense account for rejected transfers, not " + loss);
            String current = str(method, "account");
            if (!enabled && current.equals(CLEARING)) {
                long pending = s.db().queryForObject(
                                "SELECT COUNT(*) FROM pos_bank_transfers WHERE tenant_id=? AND method_id=? AND status='PENDING'",
                                Long.class,
                                a.tenant(),
                                methodId);
                // Their refunds credit the method's account, which must stay the clearing account until they close.
                require(
                        pending == 0,
                        pending + " bank transfer" + (pending == 1 ? "" : "s") + " of " + method.get("name")
                                + " still await verification; verify, reject or expire them before turning it off");
            }
            // The method's own account, restored when verification is turned off.
            String settle = current.equals(CLEARING) ? str(before, "settle_account") : current;
            String id;
            if (before == null) {
                id = Store.id();
                s.db().update(
                                """
                                INSERT INTO pos_transfer_settings(id,tenant_id,method_id,enabled,bank_account_id,settle_account,
                                    reference_format,reference_hint,amount_tolerance,match_window_days,expiry_days,loss_account,
                                    created_by,updated_by)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                                id,
                                a.tenant(),
                                methodId,
                                enabled,
                                bankAccountId,
                                settle,
                                format,
                                hint,
                                tolerance,
                                window,
                                expiry,
                                loss,
                                a.id(),
                                a.id());
            } else {
                id = str(before, "id");
                s.db().update(
                                """
                                UPDATE pos_transfer_settings SET enabled=?,bank_account_id=?,settle_account=?,reference_format=?,
                                    reference_hint=?,amount_tolerance=?,match_window_days=?,expiry_days=?,loss_account=?,
                                    updated_by=?,updated_at=now()
                                WHERE tenant_id=? AND id=?""",
                                enabled,
                                bankAccountId,
                                settle,
                                format,
                                hint,
                                tolerance,
                                window,
                                expiry,
                                loss,
                                a.id(),
                                a.tenant(),
                                id);
            }
            // Settings first, then the method: the database lets a method post to the clearing account exactly while
            // its verification is on.
            if (enabled && !current.equals(CLEARING)) s.db().update("""
                                UPDATE pos_payment_methods SET account=?,reference_required=true,updated_by=?,updated_at=now()
                                WHERE tenant_id=? AND id=?""", CLEARING, a.id(), a.tenant(), methodId);
            if (!enabled && current.equals(CLEARING))
                s.db().update(
                                "UPDATE pos_payment_methods SET account=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                                settle,
                                a.id(),
                                a.tenant(),
                                methodId);
            var after = Store.values(
                    "enabled", enabled,
                    "bank_account", label(bank),
                    "reference_format", format,
                    "reference_hint", hint,
                    "amount_tolerance", tolerance.toPlainString(),
                    "match_window_days", window,
                    "expiry_days", expiry,
                    "loss_account", loss);
            var previous = before == null
                    ? null
                    : Store.values(
                            "enabled", before.get("enabled"),
                            "bank_account", label(bankAccount(a, str(before, "bank_account_id"))),
                            "reference_format", before.get("reference_format"),
                            "reference_hint", before.get("reference_hint"),
                            "amount_tolerance",
                                    dec(before.get("amount_tolerance"))
                                            .setScale(2, RoundingMode.HALF_UP)
                                            .toPlainString(),
                            "match_window_days", before.get("match_window_days"),
                            "expiry_days", before.get("expiry_days"),
                            "loss_account", before.get("loss_account"));
            s.audit(
                    a,
                    "POS_TRANSFER_SETTINGS_SAVED",
                    str(method, "code"),
                    method.get("name") + ": transfer verification "
                            + (enabled
                                    ? "on · " + label(bank) + " · tolerance Rs. " + rs(tolerance) + ", ±" + window
                                            + " days · expires after " + expiry + " days · losses to " + loss
                                    : "off · tenders post to " + settle + " again"),
                    "POS_METHOD",
                    methodId,
                    previous,
                    after);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("method_id", methodId);
            out.put("enabled", enabled);
            out.put("bank_account_id", bankAccountId);
            out.put("settle_account", settle);
            out.put("account", enabled ? CLEARING : settle);
            out.put("reference_format", format);
            out.put("reference_hint", hint);
            out.put("amount_tolerance", tolerance);
            out.put("match_window_days", window);
            out.put("expiry_days", expiry);
            out.put("loss_account", loss);
            return out;
        });
    }

    // ------------------------------------------------------------------ decisions

    @Transactional
    public Map<String, Object> verify(Actor a, String id, PosTransferCommands.Verify c, String key) {
        a.allow(REVIEWER);
        return s.once(a, key, "pos-transfer-verify:" + id, c, () -> {
            var t = transfer(a, id, true);
            pendingAndIndependent(a, t, "verify");
            var settings = settings(a, t);
            var line = s.one(
                    "SELECT *,txn_date::text AS d FROM bank_statement_lines WHERE tenant_id=? AND id=? FOR UPDATE",
                    a.tenant(),
                    c.statementLineId());
            var bank = bankAccount(a, str(t, "bank_account_id"));
            require(
                    str(t, "bank_account_id").equals(line.get("bank_account_id")),
                    "That statement line is from another bank account; " + t.get("number") + " was paid to "
                            + label(bank));
            BigDecimal credit = dec(line.get("amount"));
            require(credit.signum() > 0, "Only money into the account verifies a transfer; that line is money out");
            require(line.get("journal_id") == null, "A journal was already created from that bank credit");
            require(line.get("match_id") == null, "That bank credit is already matched in Banking");
            var claimed = s.list(
                    "SELECT number FROM pos_bank_transfers WHERE tenant_id=? AND statement_line_id=?",
                    a.tenant(),
                    c.statementLineId());
            require(claimed.isEmpty(), "That bank credit already verified " + firstNumber(claimed));
            LocalDate credited = LocalDate.parse(str(line, "d"));
            LocalDate sold = LocalDate.parse(str(t, "business_day"));
            int window = ((Number) settings.get("match_window_days")).intValue();
            require(
                    !credited.isBefore(sold.minusDays(window)) && !credited.isAfter(sold.plusDays(window)),
                    "The bank credit of " + credited + " is outside the " + window + "-day window around the sale on "
                            + sold);
            BigDecimal amount = dec(t.get("amount"));
            BigDecimal difference = Store.money(credit.subtract(amount));
            BigDecimal tolerance = dec(settings.get("amount_tolerance"));
            require(
                    difference.abs().compareTo(tolerance) <= 0,
                    "The bank credit (Rs. " + rs(credit) + ") differs from " + t.get("number") + " (Rs. " + rs(amount)
                            + ") by more than the Rs. " + rs(tolerance) + " tolerance");
            boolean referenceMatched =
                    referenceMatches(str(t, "reference"), str(line, "reference"), str(line, "description"));
            String note = blank(c.note()) ? null : c.note().strip();
            require(
                    referenceMatched || (note != null && note.length() >= 3),
                    "The bank credit does not show the reference " + t.get("reference")
                            + "; add a note on how you identified the payment");
            String bankCode = str(bank, "account_code");
            String loss = str(settings, "loss_account");
            LocalDate today = Store.today();
            var p = PosLedger.postings();
            PosLedger.add(p, bankCode, credit);
            PosLedger.add(p, CLEARING, amount.negate());
            PosLedger.add(p, loss, difference.negate());
            String entry = ledger.post(
                    a,
                    str(t, "number"),
                    "Bank transfer " + t.get("number") + " verified against the bank statement of " + credited + " ("
                            + label(bank) + ")",
                    today,
                    p);
            String ledgerLine = str(
                    s.one(
                            "SELECT id FROM journal_lines WHERE tenant_id=? AND in_company(journal_lines.company_id) AND entry_id=? AND account=? AND debit>0",
                            a.tenant(),
                            entry,
                            bankCode),
                    "id");
            int score = score(difference, referenceMatched, Math.abs(credited.toEpochDay() - sold.toEpochDay()));
            String rule = "POS transfer " + t.get("number") + " (" + t.get("reference") + ") verified"
                    + (referenceMatched ? "" : "; reference differs: " + note);
            if (rule.length() > 400) rule = rule.substring(0, 400);
            var matched = matching.match(
                    a,
                    str(t, "bank_account_id"),
                    new BankingCommands.Match(List.of(new BankingCommands.Group(
                            List.of(c.statementLineId()), List.of(ledgerLine), "SUGGESTED", rule, score))),
                    "pos-trf-match-" + id);
            @SuppressWarnings("unchecked")
            var matches = (List<Map<String, Object>>) matched.get("matches");
            s.db().update(
                            """
                            UPDATE pos_bank_transfers SET status='VERIFIED',statement_line_id=?,bank_account_code=?,bank_amount=?,
                                difference=?,reference_matched=?,note=?,decided_by=?,decided_at=now(),decided_on=?,entry_id=?
                            WHERE tenant_id=? AND id=?""",
                            c.statementLineId(),
                            bankCode,
                            credit,
                            difference,
                            referenceMatched,
                            note,
                            a.id(),
                            today,
                            entry,
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "POS_TRANSFER_VERIFIED",
                    str(t, "number"),
                    "Rs. " + rs(amount) + " (" + t.get("reference") + ") verified against " + label(bank)
                            + " credit of " + credited + " (Rs. " + rs(credit) + ")"
                            + (difference.signum() == 0 ? "" : " · difference Rs. " + rs(difference) + " to " + loss)
                            + (referenceMatched ? "" : " · reference differs: " + note),
                    "POS_BANK_TRANSFER",
                    id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", t.get("number"));
            out.put("status", "VERIFIED");
            out.put("statement_line_id", c.statementLineId());
            out.put("bank_amount", credit);
            out.put("difference", difference);
            out.put("reference_matched", referenceMatched);
            out.put("entry_id", entry);
            out.put("match_id", matches.getFirst().get("id"));
            return out;
        });
    }

    @Transactional
    public Map<String, Object> reject(Actor a, String id, PosTransferCommands.Reject c, String key) {
        a.allow(REVIEWER);
        return s.once(a, key, "pos-transfer-reject:" + id, c, () -> {
            var t = transfer(a, id, true);
            pendingAndIndependent(a, t, "reject");
            String reason = c.reason().strip();
            require(reason.length() >= 3, "Give the reason for rejecting the transfer");
            String loss = str(settings(a, t), "loss_account");
            String entry = close(a, t, "REJECTED", reason, loss);
            s.audit(
                    a,
                    "POS_TRANSFER_REJECTED",
                    str(t, "number"),
                    "Rs. " + rs(dec(t.get("amount"))) + " (" + t.get("reference") + ") rejected: " + reason + " · to "
                            + loss,
                    "POS_BANK_TRANSFER",
                    id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("number", t.get("number"));
            out.put("status", "REJECTED");
            out.put("entry_id", entry);
            return out;
        });
    }

    /** Expires up to {@value #EXPIRE_BATCH} overdue pending transfers in the actor's scope, other than their own. */
    @Transactional
    public Map<String, Object> expire(Actor a, PosTransferCommands.Expire c, String key) {
        a.allow(REVIEWER);
        return s.once(a, key, "pos-transfer-expire", c, () -> {
            LocalDate today = Store.today();
            s.openPeriod(a);
            var snapshot = scope.snapshot(a);
            var rows = s.list("""
                    SELECT t.*,t.business_date::text AS business_day,t.expires_on::text AS expires_day
                    FROM pos_bank_transfers t JOIN pos_registers r ON r.tenant_id=t.tenant_id AND r.id=t.register_id
                    WHERE t.tenant_id=? AND t.status='PENDING' AND t.expires_on<?
                      AND COALESCE(r.warehouse_id = ANY(?::text[]), true)
                    ORDER BY t.expires_on,t.number LIMIT ? FOR UPDATE OF t""", a.tenant(), today, snapshot.warehouseIds(), EXPIRE_BATCH + 1);
            int skipped = 0;
            var numbers = new ArrayList<String>();
            for (var t : rows) {
                if (numbers.size() >= EXPIRE_BATCH) break;
                if (a.id().equals(t.get("cashier_id"))) {
                    skipped++;
                    continue;
                }
                String note = blank(c.note())
                        ? "No matching bank credit by " + t.get("expires_day")
                        : c.note().strip();
                if (note.length() > 400) note = note.substring(0, 400);
                String loss = str(settings(a, t), "loss_account");
                close(a, t, "EXPIRED", note, loss);
                s.audit(
                        a,
                        "POS_TRANSFER_EXPIRED",
                        str(t, "number"),
                        "Rs. " + rs(dec(t.get("amount"))) + " (" + t.get("reference") + ") expired: " + note + " · to "
                                + loss,
                        "POS_BANK_TRANSFER",
                        str(t, "id"));
                numbers.add(str(t, "number"));
            }
            var out = new LinkedHashMap<String, Object>();
            out.put("expired", numbers.size());
            out.put("skipped_own", skipped);
            out.put("numbers", numbers);
            return out;
        });
    }

    /** Rejection and expiry: Dr the loss account / Cr the clearing account, dated today. */
    private String close(Actor a, Map<String, Object> t, String status, String note, String loss) {
        LocalDate today = Store.today();
        BigDecimal amount = dec(t.get("amount"));
        var p = PosLedger.postings();
        PosLedger.add(p, loss, amount);
        PosLedger.add(p, CLEARING, amount.negate());
        String entry = ledger.post(
                a,
                str(t, "number"),
                "Bank transfer " + t.get("number") + " " + status.toLowerCase(Locale.ROOT) + ": " + note,
                today,
                p);
        s.db().update("""
                        UPDATE pos_bank_transfers SET status=?,note=?,decided_by=?,decided_at=now(),decided_on=?,entry_id=?
                        WHERE tenant_id=? AND id=?""", status, note, a.id(), today, entry, a.tenant(), t.get("id"));
        return entry;
    }

    // ------------------------------------------------------------------ shared rules

    /**
     * The transfer if the actor may see it: back office any transfer of a register in scope, a cashier only their own
     * (404 otherwise, like every record outside the actor's reach). {@code lock} takes its row lock.
     */
    public Map<String, Object> transfer(Actor a, String id, boolean lock) {
        var rows = s.list(
                "SELECT t.*,t.business_date::text AS business_day,t.expires_on::text AS expires_day"
                        + " FROM pos_bank_transfers t WHERE t.tenant_id=? AND t.id=?" + (lock ? " FOR UPDATE" : ""),
                a.tenant(),
                id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Bank transfer not found");
        var t = rows.getFirst();
        if (PosAccess.cashier(a) && !a.id().equals(t.get("cashier_id")))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Bank transfer not found");
        access.register(a, str(t, "register_id"), false);
        return t;
    }

    private static void pendingAndIndependent(Actor a, Map<String, Object> t, String what) {
        require(
                str(t, "status").equals("PENDING"),
                "Bank transfer " + t.get("number") + " is already "
                        + str(t, "status").toLowerCase(Locale.ROOT));
        require(
                !a.id().equals(t.get("cashier_id")),
                "A different person must " + what + " bank transfer " + t.get("number")
                        + ": you took this payment at the till");
    }

    private Map<String, Object> settings(Actor a, Map<String, Object> t) {
        return s.one(
                "SELECT * FROM pos_transfer_settings WHERE tenant_id=? AND method_id=?",
                a.tenant(),
                t.get("method_id"));
    }

    private Map<String, Object> bankAccount(Actor a, String id) {
        return s.one("""
                SELECT b.*,g.code AS account_code FROM bank_accounts b
                JOIN gl_accounts g ON g.tenant_id=b.tenant_id AND g.id=b.gl_account_id
                WHERE b.tenant_id=? AND b.id=?""", a.tenant(), id);
    }

    static String label(Map<String, Object> bank) {
        return bank.get("bank_name") + " ··" + bank.get("account_last4");
    }

    /** Letters and digits only, upper case: how references are compared with statement text. */
    static String normalize(String text) {
        return text == null ? "" : text.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    /** The statement line's reference or description contains the transfer reference (letters and digits, any case). */
    static boolean referenceMatches(String transferReference, String lineReference, String lineDescription) {
        String wanted = normalize(transferReference);
        if (wanted.isEmpty()) return false;
        return normalize(lineReference).contains(wanted)
                || normalize(lineDescription).contains(wanted);
    }

    /** 0–100: exact amount 50 (40 within the tolerance), reference 40, date 10 less one per day away. */
    static int score(BigDecimal difference, boolean referenceMatched, long days) {
        int score = difference.signum() == 0 ? 50 : 40;
        if (referenceMatched) score += 40;
        score += (int) Math.max(0, 10 - days);
        return Math.min(100, score);
    }

    private static String firstNumber(List<Map<String, Object>> rows) {
        return rows.isEmpty() ? "" : str(rows.getFirst(), "number");
    }

    static String rs(BigDecimal value) {
        return String.format(Locale.ROOT, "%,.2f", value.setScale(2, RoundingMode.HALF_UP));
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }
}
