package lk.dexlanka.erp.payments;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V127 reads: the payments log (filters: status, provider, purpose, attention, dates, text), one payment with its state
 * history, the payouts, and the till's LankaQR code. The effective status shows an open link past its validity as
 * EXPIRED before any command records it.
 */
@Service
public class PaymentsQuery {
    static final String[] READERS = {"SALES", "FINANCE"};
    static final String STATUS = """
            CASE WHEN i.status IN ('CREATED','FAILED') AND i.expires_at<=clock_timestamp() THEN 'EXPIRED'
                 ELSE i.status END""";
    private static final Set<String> STATUSES =
            Set.of("CREATED", "PENDING", "SUCCEEDED", "FAILED", "EXPIRED", "REFUNDED");

    private final Store s;
    private final PaymentSettings settings;
    private final PaymentIntents intents;
    private final PayHere payhere;

    PaymentsQuery(Store s, PaymentSettings settings, PaymentIntents intents, PayHere payhere) {
        this.s = s;
        this.settings = settings;
        this.intents = intents;
        this.payhere = payhere;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> list(
            Actor a,
            String status,
            String provider,
            String purpose,
            boolean attention,
            String from,
            String to,
            String q,
            Integer limit) {
        a.allow(READERS);
        var sql = new StringBuilder("""
                SELECT i.id,i.number,i.provider,i.purpose,i.amount,i.currency,""" + STATUS + """
                        AS status,i.status AS recorded_status,i.attention,i.reference,i.provider_payment_id,i.provider_method,
                       i.created_at,i.succeeded_at,i.expires_at,i.refunded_at,i.refund_reference,i.payout_id,
                       c.name AS customer,u.name AS created_by,i.pickup_id,i.invoice_id,i.sale_id,i.transfer_id,
                       r.number AS receipt_number
                FROM payment_intents i
                LEFT JOIN partners c ON c.tenant_id=i.tenant_id AND c.id=i.customer_id
                LEFT JOIN users u ON u.tenant_id=i.tenant_id AND u.id=i.created_by
                LEFT JOIN customer_receipts r ON r.tenant_id=i.tenant_id AND in_company(r.company_id) AND r.id=i.receipt_id
                WHERE i.tenant_id=? AND in_company(i.company_id)""");
        var args = new ArrayList<Object>();
        args.add(a.tenant());
        if (status != null && !status.isBlank()) {
            require(STATUSES.contains(status), "Unknown status " + status);
            sql.append(" AND ").append(STATUS).append("=?");
            args.add(status);
        }
        if (provider != null && !provider.isBlank()) {
            require(Set.of("PAYHERE", "LANKAQR").contains(provider), "Unknown provider " + provider);
            sql.append(" AND i.provider=?");
            args.add(provider);
        }
        if (purpose != null && !purpose.isBlank()) {
            require(
                    Set.of("DEPOSIT", "INVOICE", "POS_SALE", "PORTAL_DEPOSIT").contains(purpose),
                    "Unknown purpose " + purpose);
            sql.append(" AND i.purpose=?");
            args.add(purpose);
        }
        if (attention) sql.append(" AND i.attention IS NOT NULL AND i.status<>'REFUNDED'");
        if (from != null && !from.isBlank()) {
            sql.append(" AND (i.created_at AT TIME ZONE 'Asia/Colombo')::date>=?");
            args.add(LocalDate.parse(from));
        }
        if (to != null && !to.isBlank()) {
            sql.append(" AND (i.created_at AT TIME ZONE 'Asia/Colombo')::date<=?");
            args.add(LocalDate.parse(to));
        }
        if (q != null && !q.isBlank()) {
            sql.append(
                    " AND (i.number ILIKE ? OR i.reference ILIKE ? OR c.name ILIKE ? OR i.provider_payment_id ILIKE ?)");
            String like =
                    "%" + q.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            for (int k = 0; k < 4; k++) args.add(like);
        }
        int n = limit == null ? 100 : Math.max(1, Math.min(500, limit));
        sql.append(" ORDER BY i.created_at DESC,i.id DESC LIMIT ").append(n);
        var items = s.list(sql.toString(), args.toArray());
        var totals = new LinkedHashMap<String, Object>();
        BigDecimal succeeded = BigDecimal.ZERO;
        BigDecimal unpaidOut = BigDecimal.ZERO;
        for (var r : items) {
            if ("SUCCEEDED".equals(r.get("status"))) {
                succeeded = succeeded.add((BigDecimal) r.get("amount"));
                if ("PAYHERE".equals(r.get("provider")) && r.get("payout_id") == null)
                    unpaidOut = unpaidOut.add((BigDecimal) r.get("amount"));
            }
        }
        totals.put("succeeded", succeeded);
        totals.put("awaiting_payout", unpaidOut);
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("totals", totals);
        return out;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> get(Actor a, String id) {
        a.allow(READERS);
        var rows = s.list("SELECT i.*," + STATUS + """
                        AS effective_status,c.name AS customer,u.name AS created_by_name,
                       p.number AS pickup_number,v.number AS invoice_number,x.number AS sale_number,
                       t.number AS transfer_number,r.number AS receipt_number,o.number AS payout_number
                FROM payment_intents i
                LEFT JOIN partners c ON c.tenant_id=i.tenant_id AND c.id=i.customer_id
                LEFT JOIN users u ON u.tenant_id=i.tenant_id AND u.id=i.created_by
                LEFT JOIN pos_pickup_orders p ON p.tenant_id=i.tenant_id AND p.id=i.pickup_id
                LEFT JOIN customer_invoices v ON v.tenant_id=i.tenant_id AND in_company(v.company_id) AND v.id=i.invoice_id
                LEFT JOIN pos_sales x ON x.tenant_id=i.tenant_id AND x.id=i.sale_id
                LEFT JOIN pos_bank_transfers t ON t.tenant_id=i.tenant_id AND t.id=i.transfer_id
                LEFT JOIN customer_receipts r ON r.tenant_id=i.tenant_id AND in_company(r.company_id) AND r.id=i.receipt_id
                LEFT JOIN payment_payouts o ON o.tenant_id=i.tenant_id AND in_company(o.company_id) AND o.id=i.payout_id
                WHERE i.tenant_id=? AND in_company(i.company_id) AND i.id=?""", a.tenant(), id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
        var out = new LinkedHashMap<String, Object>(rows.getFirst());
        out.remove("token_hash");
        out.put("status", out.remove("effective_status"));
        out.put("events", s.list("""
                        SELECT e.id,e.source,e.outcome,e.from_status,e.to_status,e.provider_status,e.amount,e.currency,e.detail,
                               e.created_at,u.name AS actor
                        FROM payment_intent_events e LEFT JOIN users u ON u.tenant_id=e.tenant_id AND u.id=e.actor_id
                        WHERE e.tenant_id=? AND e.intent_id=? ORDER BY e.created_at,e.id""", a.tenant(), id));
        boolean linkRole = Set.of("ADMIN", "SALES", "CASHIER", "FINANCE").contains(a.role());
        out.put("link", linkRole ? intents.link(a, id) : null);
        return out;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> payouts(Actor a) {
        a.allow("FINANCE");
        return Map.of("items", s.list("""
                        SELECT o.id,o.number,o.provider,o.payout_date,o.gross,o.fees,o.net,o.reference,o.intents,o.entry_id,
                               b.bank_name,b.account_last4,u.name AS created_by,o.created_at
                        FROM payment_payouts o
                        JOIN bank_accounts b ON b.tenant_id=o.tenant_id AND b.id=o.bank_account_id
                        LEFT JOIN users u ON u.tenant_id=o.tenant_id AND u.id=o.created_by
                        WHERE o.tenant_id=? AND in_company(o.company_id) ORDER BY o.payout_date DESC,o.id DESC LIMIT 200""", a.tenant()));
    }

    /**
     * The till's LankaQR: without {@code amount}, whether it is on and which method carries it; with it, the payload for
     * that amount and transfer reference (static when the workspace shows the bank's static code).
     */
    @Transactional(readOnly = true)
    public Map<String, Object> lankaqr(Actor a, String sessionId, BigDecimal amount, String reference) {
        a.allow("SALES", "CASHIER");
        var row = settings.row(a);
        var out = new LinkedHashMap<String, Object>();
        boolean enabled = Boolean.TRUE.equals(row.get("lankaqr_enabled"));
        out.put("enabled", enabled);
        // Whether the till offers "Pay deposit online" (links on and the provider configured).
        out.put("online_links", Boolean.TRUE.equals(row.get("online_enabled")) && payhere.configured());
        if (!enabled) return out;
        out.put("method_id", row.get("lankaqr_method_id"));
        out.put("static_only", Boolean.TRUE.equals(row.get("lankaqr_static_only")));
        out.put("merchant_name", row.get("lankaqr_merchant_name"));
        out.put("merchant_city", row.get("lankaqr_merchant_city"));
        String terminal = null;
        if (sessionId != null && !sessionId.isBlank()) {
            var session = s.one("""
                    SELECT x.cashier_id,x.status,r.code FROM pos_sessions x
                    JOIN pos_registers r ON r.tenant_id=x.tenant_id AND r.id=x.register_id
                    WHERE x.tenant_id=? AND x.id=?""", a.tenant(), sessionId);
            require("OPEN".equals(session.get("status")), "The shift is closed");
            if ("CASHIER".equals(a.role()))
                require(a.id().equals(session.get("cashier_id")), "This is another cashier's shift");
            terminal = str(session, "code");
        }
        var merchant = new LankaQr.Merchant(
                str(row, "lankaqr_account_tag"),
                str(row, "lankaqr_gui"),
                str(row, "lankaqr_merchant_id"),
                str(row, "lankaqr_merchant_name"),
                str(row, "lankaqr_merchant_city"),
                str(row, "lankaqr_mcc"));
        boolean dynamic = amount != null && !Boolean.TRUE.equals(row.get("lankaqr_static_only"));
        try {
            out.put("payload", LankaQr.payload(merchant, dynamic ? amount : null, reference, terminal));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        }
        out.put("dynamic", dynamic);
        out.put("amount", dynamic ? amount : null);
        out.put("reference", reference);
        return out;
    }

    static List<String> statuses() {
        return List.copyOf(STATUSES);
    }
}
