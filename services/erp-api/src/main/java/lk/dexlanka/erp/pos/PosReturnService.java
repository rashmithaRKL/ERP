package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.catalog.KitService;
import lk.dexlanka.erp.catalog.UnitService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.PosOverrideService.Requirement;
import lk.dexlanka.erp.receivables.PosReceivables;
import lk.dexlanka.erp.serials.SerialHooks;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;
import lk.dexlanka.erp.tax.TaxService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Returns, exchanges and post-voids (V84), posted in the cashier's open session on its business date.
 *
 * <ul>
 *   <li>With a receipt: never more than sold less already returned per line; the refund is the line's share of what
 *       was paid (the last return of a line takes exactly what is left); tax is worked out like the sale (same code,
 *       date and inclusive/exclusive basis). Goods go back into the lots they were issued from at their issue cost, or
 *       into a new QUARANTINE lot with a RETURN inspection when damaged.
 *   <li>Without a receipt: a RETURN_NO_RECEIPT override for the refund total; priced from the price book (or the keyed
 *       price); goods always go to quarantine at the item's standard cost.
 *   <li>Refunds: cash from the drawer (never more than it holds), the original card or bank tender (never more than
 *       it paid less earlier refunds), the customer's account (an advance applied to the receipt's open invoice) or
 *       store credit (a new advance of a named customer). They add up to the return total. V99: cash refunded against
 *       a receipt beyond the cash it kept (its cash tenders after change, less the cash already refunded against it)
 *       needs a REFUND_TENDER_CHANGE approval for the sale and the cash above that limit.
 *   <li>Post-void: a receipt of the same open session, nothing returned yet, a VOID_SALE override; everything is
 *       reversed exactly to the original tenders, accounts and lots, and the receipt is marked VOIDED.
 * </ul>
 *
 * One entry: Dr SALES_RETURNS (charges: their income account; a post-void: the original accounts) and the output tax
 * / Cr the refunds; Dr inventory / Cr cost of goods sold for restocked goods. The tax register gets negative POS_RETURN
 * lines. An exchange is a return followed by a new sale that names it ({@code exchangeReturnId}).
 */
@Service
public class PosReturnService {
    private final Store s;
    private final PosAccess access;
    private final PosPricing pricing;
    private final PosLedger ledger;
    private final PosOverrideService overrides;
    private final TaxService taxes;
    private final UnitService units;
    private final PosQuery query;
    private final KitService kits;
    private final SerialHooks serials;

    PosReturnService(
            Store s,
            PosAccess access,
            PosPricing pricing,
            PosLedger ledger,
            PosOverrideService overrides,
            TaxService taxes,
            UnitService units,
            PosQuery query,
            KitService kits,
            SerialHooks serials) {
        this.s = s;
        this.access = access;
        this.pricing = pricing;
        this.ledger = ledger;
        this.overrides = overrides;
        this.taxes = taxes;
        this.units = units;
        this.query = query;
        this.kits = kits;
        this.serials = serials;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    /** One returned line before tax. */
    private static final class Draft {
        int lineNo;
        Map<String, Object> saleLine;
        String kind;
        String itemId;
        String chargeCode;
        String sku;
        String itemType;
        String description;
        String unit;
        BigDecimal factor;
        BigDecimal quantity;
        BigDecimal base;
        BigDecimal amount;
        String taxCodeId;
        String incomeAccount;
        String restock;
        BigDecimal standardCost;
        BigDecimal net;
        BigDecimal tax;
        BigDecimal gross;
        String appliedCode;
        String taxAccount;
        BigDecimal cost = BigDecimal.ZERO;
        /** Set when the draft reverses what is left of a sale line: its exact net and tax (else the engine's). */
        BigDecimal exactNet;

        BigDecimal exactTax;
        /** lotId, sourceLotId, quantity, cost, itemId, itemType (the item differs from the line's for a kit, V104). */
        final List<String[]> lots = new ArrayList<>();
    }

    /** One refund line resolved to its method and (for card/bank/account) the sale tenders it pays back. */
    private record RefundPlan(
            Map<String, Object> method, BigDecimal amount, String reference, String tenderId, BigDecimal applied) {}

    // ------------------------------------------------------------------ returns

    private record PricedReturn(
            Map<String, Object> session,
            Map<String, Object> register,
            Map<String, Object> sale,
            String customerId,
            LocalDate date,
            List<Draft> lines,
            TaxService.Result taxes,
            BigDecimal total) {}

    /**
     * The return's total and the approvals it needs: {@code approval} (no receipt, or a cashier's refund against a
     * receipt) and, V99, {@code cash_refundable} (what may still be refunded in cash against the receipt without an
     * approval; null without a receipt) with {@code tender_approval} when the cash of the quoted {@code refunds} (the
     * whole total when none are given) goes above it, for exactly the cash above it.
     */
    @Transactional
    public Map<String, Object> quote(Actor a, PosCommands.ReturnQuote c) {
        a.allow(PosAccess.TILL);
        var priced = priceReturn(a, c, false);
        var approval = approval(a, c.linesOnly(), priced);
        var out = new LinkedHashMap<String, Object>();
        out.put("total_amount", priced.total());
        out.put("approval_required", approval != null);
        if (approval != null) out.put("approval", approval);
        BigDecimal refundable = priced.sale() == null ? null : cashRefundable(a, priced.sale());
        out.put("cash_refundable", refundable);
        var tender = refundable == null
                ? null
                : tenderApproval(
                        priced.sale(), c.refunds() == null ? priced.total() : cashIn(a, c.refunds()), refundable);
        if (tender != null) out.put("tender_approval", tender);
        return out;
    }

    /**
     * The cash a receipt can still refund without an approval: its cash tenders as settled (after change) less the
     * cash already refunded by its returns, never below zero.
     */
    BigDecimal cashRefundable(Actor a, Map<String, Object> sale) {
        BigDecimal kept = dec(s.db().queryForObject(
                        "SELECT COALESCE(SUM(amount),0) FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=? AND type='CASH'",
                        BigDecimal.class,
                        a.tenant(),
                        sale.get("id")));
        BigDecimal refunded = dec(s.db().queryForObject("""
                        SELECT COALESCE(SUM(f.amount),0) FROM pos_refunds f
                        JOIN pos_returns r ON r.tenant_id=f.tenant_id AND r.id=f.return_id
                        WHERE f.tenant_id=? AND r.sale_id=? AND f.type='CASH'""", BigDecimal.class, a.tenant(), sale.get("id")));
        return PosOverrideService.cents(kept.subtract(refunded).max(BigDecimal.ZERO));
    }

    /** The REFUND_TENDER_CHANGE approval a cash refund of {@code cash} needs against the receipt, or null. */
    private static Requirement tenderApproval(Map<String, Object> sale, BigDecimal cash, BigDecimal refundable) {
        if (cash.compareTo(refundable) <= 0) return null;
        return new Requirement(
                "REFUND_TENDER_CHANGE",
                str(sale, "id"),
                cash.subtract(refundable),
                "a cash refund of " + PosSessionService.rs(cash) + " is more than the "
                        + PosSessionService.rs(refundable) + " receipt " + sale.get("number")
                        + " can still refund in cash");
    }

    /** The cash among a return's refund lines (their methods' type), before the refunds are resolved. */
    private BigDecimal cashIn(Actor a, List<PosCommands.Refund> refunds) {
        BigDecimal cash = BigDecimal.ZERO;
        for (var r : refunds) {
            var m = s.one("SELECT type FROM pos_payment_methods WHERE tenant_id=? AND id=?", a.tenant(), r.methodId());
            if (str(m, "type").equals("CASH")) cash = cash.add(PosOverrideService.cents(r.amount()));
        }
        return cash;
    }

    private Requirement approval(Actor a, PosCommands.ReturnQuote command, PricedReturn priced) {
        if (priced.sale() == null)
            return new Requirement("RETURN_NO_RECEIPT", "RETURN", priced.total(), "Return without a receipt");
        if (!PosAccess.cashier(a)) return null;
        return new Requirement(
                "RETURN_WITH_RECEIPT",
                Store.sha256(s.encode(command)),
                priced.total(),
                "Refund against receipt " + priced.sale().get("number"));
    }

    private PricedReturn priceReturn(Actor a, PosCommands.ReturnQuote c, boolean allocate) {
        var session = access.openSession(a, c.sessionId());
        var register = access.register(a, str(session, "register_id"), false);
        LocalDate date = LocalDate.parse(String.valueOf(session.get("business_date")));
        var sale = blank(c.saleId()) ? null : lockSale(a, c.saleId());
        if (sale != null)
            require(str(sale, "status").equals("COMPLETED"), "Receipt " + sale.get("number") + " is voided");
        String customerId = sale != null && sale.get("customer_id") != null
                ? str(sale, "customer_id")
                : (blank(c.customerId()) ? null : str(pricing.customer(a, c.customerId()), "id"));
        var drafts = new ArrayList<Draft>();
        var seen = new java.util.HashSet<String>();
        for (var line : c.lines()) {
            int no = drafts.size() + 1;
            if (sale != null) require(seen.add(line.saleLineId()), "Enter each receipt line once");
            drafts.add(
                    sale == null ? unreceipted(a, register, date, no, line) : receipted(a, sale, no, line, allocate));
        }
        boolean inclusive = Boolean.TRUE.equals((sale == null ? register : sale).get("prices_include_tax"));
        LocalDate taxDate = sale == null ? date : LocalDate.parse(String.valueOf(sale.get("business_date")));
        var result = tax(a, drafts, customerId, inclusive, taxDate);
        var total = drafts.stream().map(d -> d.gross).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new PricedReturn(session, register, sale, customerId, date, drafts, result, total);
    }

    @Transactional
    public Map<String, Object> create(Actor a, PosCommands.Return c, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-return:" + c.sessionId(), c, () -> {
            var draft = new PosCommands.ReturnQuote(c.sessionId(), c.saleId(), c.customerId(), c.lines());
            var priced = priceReturn(a, draft, true);
            String number = nextNumber(a, priced.register());
            BigDecimal total = priced.total();
            // Both approvals are checked together, so one refusal lists everything still missing.
            var required = new ArrayList<Requirement>();
            var provided = new ArrayList<String>();
            var approval = approval(a, draft, priced);
            if (approval != null) {
                required.add(approval);
                if (!blank(c.overrideId())) provided.add(c.overrideId());
            }
            var tender = priced.sale() == null
                    ? null
                    : tenderApproval(priced.sale(), cashIn(a, c.refunds()), cashRefundable(a, priced.sale()));
            if (tender != null) {
                required.add(tender);
                if (!blank(c.tenderOverrideId())) provided.add(c.tenderOverrideId());
            }
            var used = overrides.consume(a, str(priced.register(), "id"), c.sessionId(), provided, required, number);
            String override = approval == null ? null : used.getFirst();
            String tenderOverride = tender == null ? null : used.getLast();
            var refunds = refunds(a, c.refunds(), priced.sale(), priced.customerId(), total, c.sessionId());
            var posted = post(
                    a,
                    priced.session(),
                    priced.register(),
                    priced.sale(),
                    priced.customerId(),
                    "RETURN",
                    number,
                    c.reason().strip(),
                    override,
                    tenderOverride,
                    priced.lines(),
                    priced.taxes(),
                    refunds,
                    priced.date());
            // V112 (MB-6b): returned serial units come back RETURNED, awaiting inspection.
            serials.posReturnPosted(
                    a,
                    number,
                    c.lines().stream().map(PosCommands.ReturnLine::serials).toList());
            return posted;
        });
    }

    // ------------------------------------------------------------------ post-void

    @Transactional
    public Map<String, Object> postVoid(Actor a, String saleId, PosCommands.PostVoid c, String key) {
        a.allow(PosAccess.TILL);
        return s.once(a, key, "pos-post-void:" + saleId, c, () -> {
            var session = access.openSession(a, c.sessionId());
            var register = access.register(a, str(session, "register_id"), false);
            var sale = lockSale(a, saleId);
            require(str(sale, "status").equals("COMPLETED"), "Receipt " + sale.get("number") + " is already voided");
            require(
                    c.sessionId().equals(sale.get("session_id")),
                    "A receipt is post-voided only in the session that sold it; use a return instead");
            var lines = s.list(
                    "SELECT * FROM pos_sale_lines WHERE tenant_id=? AND sale_id=? ORDER BY line_no FOR UPDATE",
                    a.tenant(),
                    saleId);
            for (var l : lines)
                require(
                        dec(l.get("returned_quantity")).signum() == 0,
                        "Receipt " + sale.get("number") + " already has returns; return the rest instead");
            String number = nextNumber(a, register);
            var used = overrides.consume(
                    a,
                    str(register, "id"),
                    c.sessionId(),
                    List.of(c.overrideId()),
                    List.of(new Requirement(
                            "VOID_SALE",
                            str(sale, "number"),
                            dec(sale.get("total_amount")),
                            "post-void of " + sale.get("number"))),
                    number);
            var drafts = new ArrayList<Draft>();
            int no = 0;
            for (var l : lines) {
                no++;
                var d = new Draft();
                d.lineNo = no;
                d.saleLine = l;
                fromSaleLine(d, l);
                d.quantity = dec(l.get("quantity"));
                d.base = dec(l.get("base_quantity"));
                d.amount = dec(l.get("amount"));
                d.exactNet = dec(l.get("net_amount"));
                d.exactTax = dec(l.get("tax_amount"));
                d.incomeAccount = str(l, "income_account");
                d.restock = d.kind.equals("ITEM") && ItemTypes.movesStock(d.itemType) ? "ORIGINAL_LOT" : "NONE";
                s.db().update(
                                "UPDATE pos_sale_lines SET returned_quantity=quantity WHERE tenant_id=? AND id=?",
                                a.tenant(),
                                l.get("id"));
                allocateLots(a, d);
                drafts.add(d);
            }
            String customerId = (String) sale.get("customer_id");
            var result = tax(
                    a,
                    drafts,
                    customerId,
                    Boolean.TRUE.equals(sale.get("prices_include_tax")),
                    LocalDate.parse(String.valueOf(sale.get("business_date"))));
            // Refunds mirror the tenders: cash, card and bank back to the same accounts; account and store credit
            // become one advance applied to the receipt's open invoice (the rest restores the customer's credit).
            var refunds = new ArrayList<RefundPlan>();
            BigDecimal credit = BigDecimal.ZERO;
            Map<String, Object> creditMethod = null;
            for (var t : s.list(
                    "SELECT t.*,m.name,m.code FROM pos_sale_tenders t JOIN pos_payment_methods m ON m.tenant_id=t.tenant_id AND m.id=t.method_id WHERE t.tenant_id=? AND t.sale_id=? ORDER BY t.line_no",
                    a.tenant(),
                    saleId)) {
                String type = str(t, "type");
                var method = s.one(
                        "SELECT * FROM pos_payment_methods WHERE tenant_id=? AND id=?", a.tenant(), t.get("method_id"));
                if (type.equals("ON_ACCOUNT") || type.equals("STORE_CREDIT")) {
                    credit = credit.add(dec(t.get("amount")));
                    if (creditMethod == null || type.equals("ON_ACCOUNT")) creditMethod = method;
                    s.db().update(
                                    "UPDATE pos_sale_tenders SET refunded_amount=amount WHERE tenant_id=? AND id=?",
                                    a.tenant(),
                                    t.get("id"));
                    continue;
                }
                refunds.add(new RefundPlan(method, dec(t.get("amount")), str(sale, "number"), str(t, "id"), null));
                s.db().update(
                                "UPDATE pos_sale_tenders SET refunded_amount=amount WHERE tenant_id=? AND id=?",
                                a.tenant(),
                                t.get("id"));
            }
            if (credit.signum() > 0) {
                BigDecimal applied = credit.min(PosReceivables.open(s, a, str(sale, "invoice_id")));
                refunds.add(new RefundPlan(creditMethod, credit, str(sale, "number"), null, applied));
            }
            BigDecimal cash = BigDecimal.ZERO;
            for (var r : refunds) if (str(r.method(), "type").equals("CASH")) cash = cash.add(r.amount());
            BigDecimal drawer = ledger.drawer(a, c.sessionId());
            require(
                    cash.compareTo(drawer) <= 0,
                    "The drawer holds " + PosSessionService.rs(drawer) + "; the cash refund is "
                            + PosSessionService.rs(cash));
            var out = post(
                    a,
                    session,
                    register,
                    sale,
                    customerId,
                    "POST_VOID",
                    number,
                    c.reason().strip(),
                    used.getFirst(),
                    null,
                    drafts,
                    result,
                    refunds,
                    LocalDate.parse(String.valueOf(session.get("business_date"))));
            s.db().update(
                            "UPDATE pos_sales SET status='VOIDED',voided_by=?,voided_at=now(),void_reason=?,void_return_id=? WHERE tenant_id=? AND id=?",
                            a.id(),
                            c.reason().strip(),
                            out.get("id"),
                            a.tenant(),
                            saleId);
            serials.posSaleVoided(a, saleId, str(out, "id")); // V112: the receipt's units go back in stock
            s.audit(
                    a,
                    "POS_SALE_VOIDED",
                    str(sale, "number"),
                    PosSessionService.rs(dec(sale.get("total_amount"))) + " reversed by " + number + " · "
                            + c.reason().strip(),
                    "POS_SALE",
                    saleId);
            return query.returnReceipt(a, str(out, "id"));
        });
    }

    // ------------------------------------------------------------------ lines

    private Map<String, Object> lockSale(Actor a, String saleId) {
        var sale = s.one("SELECT * FROM pos_sales WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), saleId);
        access.register(a, str(sale, "register_id"), false);
        // V116: how a refund treats a balance the courier has not collected yet awaits the owner's decision.
        require(
                s.list(
                                "SELECT 1 FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=? AND type='COD'",
                                a.tenant(),
                                saleId)
                        .isEmpty(),
                "Receipt " + sale.get("number") + " was paid by cash on delivery; returns of delivered orders are not"
                        + " supported yet");
        return sale;
    }

    private String nextNumber(Actor a, Map<String, Object> register) {
        long no = s.db().queryForObject(
                        "UPDATE pos_registers SET last_return_no=last_return_no+1 WHERE tenant_id=? AND id=? RETURNING last_return_no",
                        Long.class,
                        a.tenant(),
                        register.get("id"));
        return register.get("receipt_prefix") + "-R" + String.format("%06d", no);
    }

    private void fromSaleLine(Draft d, Map<String, Object> l) {
        d.kind = str(l, "kind");
        d.itemId = (String) l.get("item_id");
        d.chargeCode = (String) l.get("charge_code");
        d.description = str(l, "description");
        d.unit = str(l, "unit");
        d.factor = dec(l.get("factor"));
        d.taxCodeId = (String) l.get("tax_code_id");
        if (d.itemId != null) {
            var it = s.one(
                    "SELECT sku,type,standard_cost FROM items WHERE tenant_id=? AND id=?",
                    l.get("tenant_id"),
                    d.itemId);
            d.sku = str(it, "sku");
            d.itemType = str(it, "type");
        }
    }

    private Draft receipted(Actor a, Map<String, Object> sale, int no, PosCommands.ReturnLine r, boolean allocate) {
        require(!blank(r.saleLineId()), "Line " + no + ": choose the receipt line to return");
        var l = s.one(
                "SELECT * FROM pos_sale_lines WHERE tenant_id=? AND sale_id=? AND id=? FOR UPDATE",
                a.tenant(),
                sale.get("id"),
                r.saleLineId());
        var d = new Draft();
        d.lineNo = no;
        d.saleLine = l;
        fromSaleLine(d, l);
        BigDecimal sold = dec(l.get("quantity"));
        BigDecimal left = sold.subtract(dec(l.get("returned_quantity")));
        require(
                r.quantity().compareTo(left) <= 0,
                d.description + ": " + left.stripTrailingZeros().toPlainString() + " " + d.unit
                        + " can still be returned, not "
                        + r.quantity().stripTrailingZeros().toPlainString());
        d.quantity = r.quantity();
        boolean last = r.quantity().compareTo(left) == 0;
        var prior = s.one("""
                SELECT COALESCE(SUM(amount),0) AS amount,COALESCE(SUM(base_quantity),0) AS base,
                       COALESCE(SUM(net_amount),0) AS net,COALESCE(SUM(tax_amount),0) AS tax
                FROM pos_return_lines WHERE tenant_id=? AND sale_line_id=?""", a.tenant(), l.get("id"));
        if (last) {
            // The last return of a line takes exactly what is left, so the returns add up to the line to the cent.
            d.amount = dec(l.get("amount")).subtract(dec(prior.get("amount")));
            d.base = dec(l.get("base_quantity")).subtract(dec(prior.get("base")));
            d.exactNet = dec(l.get("net_amount")).subtract(dec(prior.get("net")));
            d.exactTax = dec(l.get("tax_amount")).subtract(dec(prior.get("tax")));
        } else {
            d.amount = PosPricing.round2(
                    dec(l.get("amount")).multiply(r.quantity()).divide(sold, 12, RoundingMode.HALF_UP));
            d.base = dec(l.get("base_quantity")).multiply(r.quantity()).divide(sold, 6, RoundingMode.HALF_UP);
            if (d.itemId != null) d.base = units.toBaseExact(a, d.itemId, r.quantity(), d.unit);
        }
        require(d.base.signum() > 0, "Line " + no + ": the quantity is too small");
        d.incomeAccount = d.kind.equals("ITEM") ? PosLedger.RETURNS : str(l, "income_account");
        d.restock = d.kind.equals("CHARGE") ? "NONE" : (blank(r.restock()) ? "ORIGINAL_LOT" : r.restock());
        // V104: services, non-stock, digital and made-to-order items put nothing back (they never left stock).
        if (d.kind.equals("ITEM") && !ItemTypes.movesStock(d.itemType)) d.restock = "NONE";
        if (allocate) {
            s.db().update(
                            "UPDATE pos_sale_lines SET returned_quantity=returned_quantity+? WHERE tenant_id=? AND id=?",
                            r.quantity(),
                            a.tenant(),
                            l.get("id"));
            if (d.kind.equals("ITEM")) allocateLots(a, d);
        }
        return d;
    }

    /**
     * Spreads the returned base quantity over the line's issued lots (in issue order) and takes their cost share. A kit
     * returns each component's share of what the receipt issued (V104); items without stock return nothing.
     */
    private void allocateLots(Actor a, Draft d) {
        if (!d.kind.equals("ITEM") || !ItemTypes.movesStock(d.itemType)) return;
        if (ItemTypes.kit(d.itemType)) {
            allocateKit(a, d);
            return;
        }
        spread(
                a,
                d,
                s.list(
                        "SELECT * FROM pos_sale_line_lots WHERE tenant_id=? AND sale_line_id=? AND returned_quantity<quantity ORDER BY id FOR UPDATE",
                        a.tenant(),
                        d.saleLine.get("id")),
                d.base,
                d.itemId,
                d.itemType);
    }

    /**
     * V104 kits: each component returns the kit's returned share of what the receipt issued of it (the kit's list may
     * have changed since the sale), and the line's last return takes exactly what is left, so the returns add up to the
     * issue to the unit and the cent.
     */
    private void allocateKit(Actor a, Draft d) {
        var line = s.one(
                "SELECT quantity,returned_quantity,base_quantity FROM pos_sale_lines WHERE tenant_id=? AND id=?",
                a.tenant(),
                d.saleLine.get("id"));
        boolean last = dec(line.get("returned_quantity")).compareTo(dec(line.get("quantity"))) >= 0;
        BigDecimal sold = dec(line.get("base_quantity"));
        var byComponent = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (var lot : s.list("""
                SELECT sl.*,l.item_id,i.type AS item_type FROM pos_sale_line_lots sl
                JOIN lots l ON l.tenant_id=sl.tenant_id AND in_company(l.company_id) AND l.id=sl.lot_id
                JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                WHERE sl.tenant_id=? AND sl.sale_line_id=? ORDER BY sl.id FOR UPDATE OF sl""", a.tenant(), d.saleLine.get("id")))
            byComponent
                    .computeIfAbsent(str(lot, "item_id"), k -> new ArrayList<>())
                    .add(lot);
        require(!byComponent.isEmpty(), d.description + ": the receipt issued no kit components");
        for (var component : byComponent.entrySet()) {
            BigDecimal issued = BigDecimal.ZERO;
            BigDecimal remaining = BigDecimal.ZERO;
            for (var lot : component.getValue()) {
                issued = issued.add(dec(lot.get("quantity")));
                remaining = remaining.add(dec(lot.get("quantity")).subtract(dec(lot.get("returned_quantity"))));
            }
            BigDecimal take = last
                    ? remaining
                    : issued.multiply(d.base)
                            .divide(sold, 6, RoundingMode.HALF_UP)
                            .min(remaining);
            if (take.signum() > 0)
                spread(
                        a,
                        d,
                        component.getValue(),
                        take,
                        component.getKey(),
                        str(component.getValue().getFirst(), "item_type"));
        }
    }

    /** Takes {@code quantity} of one item from its issued lots in order, with each lot's cost share. */
    private void spread(
            Actor a, Draft d, List<Map<String, Object>> lots, BigDecimal quantity, String itemId, String itemType) {
        BigDecimal left = quantity;
        for (var lot : lots) {
            if (left.signum() <= 0) break;
            BigDecimal remaining = dec(lot.get("quantity")).subtract(dec(lot.get("returned_quantity")));
            if (remaining.signum() <= 0) continue;
            BigDecimal take = left.min(remaining);
            BigDecimal cost;
            if (take.compareTo(remaining) == 0) {
                BigDecimal priorCost = dec(s.db().queryForObject(
                                """
                        SELECT COALESCE(SUM(rl.cost_amount),0) FROM pos_return_lots rl
                        JOIN pos_return_lines r ON r.tenant_id=rl.tenant_id AND r.id=rl.return_line_id
                        WHERE rl.tenant_id=? AND r.sale_line_id=? AND rl.source_lot_id=?""", BigDecimal.class, a.tenant(), d.saleLine.get("id"), lot.get("lot_id")));
                cost = dec(lot.get("cost_amount")).subtract(priorCost);
            } else
                cost = Store.money(dec(lot.get("cost_amount"))
                        .multiply(take)
                        .divide(dec(lot.get("quantity")), 12, RoundingMode.HALF_UP));
            s.db().update(
                            "UPDATE pos_sale_line_lots SET returned_quantity=returned_quantity+? WHERE tenant_id=? AND id=?",
                            take,
                            a.tenant(),
                            lot.get("id"));
            d.lots.add(new String[] {
                str(lot, "lot_id"), str(lot, "lot_id"), take.toPlainString(), cost.toPlainString(), itemId, itemType
            });
            d.cost = d.cost.add(cost);
            left = left.subtract(take);
        }
        require(left.signum() <= 0, d.description + ": the issued lots do not cover the returned quantity");
    }

    private Draft unreceipted(Actor a, Map<String, Object> register, LocalDate date, int no, PosCommands.ReturnLine r) {
        require(blank(r.saleLineId()), "Line " + no + ": a receipt line needs the receipt");
        boolean item = !blank(r.itemId());
        require(item != !blank(r.chargeCode()), "Line " + no + ": choose an item or a charge");
        var d = new Draft();
        d.lineNo = no;
        d.quantity = r.quantity();
        Map<String, Object> entry;
        if (item) {
            var it = s.one(
                    "SELECT id,sku,name,uom,type,standard_cost FROM items WHERE tenant_id=? AND id=?",
                    a.tenant(),
                    r.itemId());
            d.kind = "ITEM";
            d.itemId = r.itemId();
            d.sku = str(it, "sku");
            d.itemType = str(it, "type");
            d.description = str(it, "name");
            d.unit = blank(r.unit()) ? str(it, "uom") : r.unit().strip();
            d.factor = units.factor(a, d.itemId, d.unit);
            d.base = units.toBaseExact(a, d.itemId, r.quantity(), d.unit);
            d.standardCost = dec(it.get("standard_cost"));
            d.incomeAccount = PosLedger.RETURNS;
            require(
                    blank(r.restock()) || r.restock().equals("QUARANTINE"),
                    "Goods returned without a receipt go to quarantine");
            d.restock = ItemTypes.movesStock(d.itemType) ? "QUARANTINE" : "NONE";
            entry = pricing.entry(a, str(register, "id"), d.itemId, d.unit, null, date);
        } else {
            entry = pricing.entry(a, str(register, "id"), null, null, r.chargeCode(), date);
            require(entry != null, "No price for the charge " + r.chargeCode());
            d.kind = "CHARGE";
            d.chargeCode = r.chargeCode();
            d.description = str(entry, "name");
            d.unit = "each";
            d.factor = BigDecimal.ONE;
            d.base = r.quantity();
            d.incomeAccount = str(entry, "income_account");
            d.restock = "NONE";
        }
        require(d.base.signum() > 0, "Line " + no + ": the quantity is too small");
        BigDecimal price = r.unitPrice() != null ? r.unitPrice() : entry == null ? null : dec(entry.get("price"));
        require(price != null, "Line " + no + ": enter the refund price of " + d.description);
        d.amount = PosPricing.round2(r.quantity().multiply(price));
        d.taxCodeId = entry == null ? null : (String) entry.get("tax_code_id");
        if (item && ItemTypes.kit(d.itemType)) {
            // V104: a kit returned without a receipt quarantines its components at their standard cost.
            var parts = kits.components(a, d.itemId);
            require(!parts.isEmpty(), "Kit " + d.sku + " has no components to take back");
            for (var part : parts) {
                BigDecimal quantity = dec(part.get("quantity")).multiply(d.base);
                BigDecimal cost = Store.money(dec(part.get("standard_cost")).multiply(quantity));
                d.lots.add(new String[] {
                    null,
                    null,
                    quantity.toPlainString(),
                    cost.toPlainString(),
                    str(part, "component_item_id"),
                    str(part, "type")
                });
                d.cost = d.cost.add(cost);
            }
        } else if (item && ItemTypes.stocked(d.itemType)) {
            BigDecimal cost = Store.money(d.standardCost.multiply(d.base));
            d.cost = cost;
        }
        return d;
    }

    /** The tax of the returned lines (negative amounts, like a credit note), filled into the drafts as positives. */
    private TaxService.Result tax(Actor a, List<Draft> drafts, String customerId, boolean inclusive, LocalDate date) {
        var inputs = new ArrayList<TaxService.LineInput>();
        for (var d : drafts)
            inputs.add(
                    new TaxService.LineInput(d.lineNo, d.itemId, BigDecimal.ONE.negate(), d.amount, null, d.taxCodeId));
        var result =
                taxes.calculate(a, new TaxService.Document("OUTPUT", date, customerId, inclusive, List.copyOf(inputs)));
        var byNo = new HashMap<Integer, TaxService.LineTax>();
        for (var lt : result.lines()) byNo.put(lt.lineNo(), lt);
        var lines = new ArrayList<TaxService.LineTax>();
        for (var d : drafts) {
            var lt = byNo.get(d.lineNo);
            // What is left of a line (its last return, a post-void) is reversed exactly as the sale recorded it, so
            // revenue, output tax and the tax register return to zero; single-component codes only (a compound code
            // keeps the engine's rounding).
            if (d.exactNet != null && lt.components().size() <= 1) {
                var components = lt.components().stream()
                        .map(c -> new TaxService.ComponentTax(
                                c.componentId(),
                                c.seq(),
                                c.name(),
                                c.compound(),
                                c.rateVersionId(),
                                c.rate(),
                                c.effectiveFrom(),
                                d.exactNet.negate(),
                                d.exactTax.negate()))
                        .toList();
                lt = new TaxService.LineTax(
                        lt.lineNo(),
                        lt.itemId(),
                        lt.amount(),
                        lt.taxCodeId(),
                        lt.code(),
                        lt.codeName(),
                        lt.kind(),
                        lt.source(),
                        lt.accountCode(),
                        d.exactNet.negate(),
                        d.exactTax.negate(),
                        d.exactNet.add(d.exactTax).negate(),
                        components);
            }
            lines.add(lt);
            d.net = PosPricing.round2(lt.base().negate());
            d.tax = PosPricing.round2(lt.tax().negate());
            d.gross = d.net.add(d.tax);
            d.appliedCode = lt.taxCodeId();
            d.taxAccount = lt.accountCode();
        }
        return new TaxService.Result(
                result.currency(),
                result.scale(),
                result.date(),
                result.direction(),
                result.partnerId(),
                result.pricesIncludeTax(),
                result.rounding(),
                List.copyOf(lines),
                result.codes(),
                result.net(),
                result.tax(),
                result.gross(),
                result.warnings());
    }

    /** Resolves the refund lines of a return; they must add up to its total. */
    private List<RefundPlan> refunds(
            Actor a,
            List<PosCommands.Refund> lines,
            Map<String, Object> sale,
            String customerId,
            BigDecimal total,
            String sessionId) {
        var out = new ArrayList<RefundPlan>();
        BigDecimal sum = BigDecimal.ZERO;
        BigDecimal cash = BigDecimal.ZERO;
        for (var r : lines) {
            var m = s.one("SELECT * FROM pos_payment_methods WHERE tenant_id=? AND id=?", a.tenant(), r.methodId());
            String type = str(m, "type");
            BigDecimal amount = PosOverrideService.cents(r.amount());
            sum = sum.add(amount);
            switch (type) {
                case "CASH" -> {
                    cash = cash.add(amount);
                    out.add(new RefundPlan(m, amount, r.reference(), null, null));
                }
                case "CARD", "BANK", "ON_ACCOUNT" -> {
                    require(sale != null, m.get("name") + " refunds go back to a tender of the receipt");
                    BigDecimal left = amount;
                    for (var t : s.list(
                            "SELECT * FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=? AND method_id=? AND refunded_amount<amount ORDER BY line_no FOR UPDATE",
                            a.tenant(),
                            sale.get("id"),
                            r.methodId())) {
                        if (left.signum() <= 0) break;
                        BigDecimal take = left.min(dec(t.get("amount")).subtract(dec(t.get("refunded_amount"))));
                        s.db().update(
                                        "UPDATE pos_sale_tenders SET refunded_amount=refunded_amount+? WHERE tenant_id=? AND id=?",
                                        take,
                                        a.tenant(),
                                        t.get("id"));
                        BigDecimal applied = type.equals("ON_ACCOUNT")
                                ? take.min(PosReceivables.open(s, a, str(sale, "invoice_id")))
                                : null;
                        out.add(new RefundPlan(m, take, r.reference(), str(t, "id"), applied));
                        left = left.subtract(take);
                    }
                    require(
                            left.signum() <= 0,
                            "Receipt " + sale.get("number") + " has " + PosSessionService.rs(amount.subtract(left))
                                    + " left to refund by " + m.get("name") + ", not " + PosSessionService.rs(amount));
                }
                case "STORE_CREDIT" -> {
                    require(customerId != null, "Store credit needs a named customer");
                    out.add(new RefundPlan(m, amount, r.reference(), null, BigDecimal.ZERO));
                }
                default -> require(false, "Unknown payment method type");
            }
        }
        require(
                sum.compareTo(total) == 0,
                "The refunds (" + PosSessionService.rs(sum) + ") must add up to the return total ("
                        + PosSessionService.rs(total) + ")");
        if (cash.signum() > 0) {
            BigDecimal drawer = ledger.drawer(a, sessionId);
            require(
                    cash.compareTo(drawer) <= 0,
                    "The drawer holds " + PosSessionService.rs(drawer) + "; the cash refund is "
                            + PosSessionService.rs(cash));
        }
        return out;
    }

    // ------------------------------------------------------------------ posting

    private Map<String, Object> post(
            Actor a,
            Map<String, Object> session,
            Map<String, Object> register,
            Map<String, Object> sale,
            String customerId,
            String kind,
            String number,
            String reason,
            String overrideId,
            String tenderOverrideId,
            List<Draft> drafts,
            TaxService.Result result,
            List<RefundPlan> refunds,
            LocalDate date) {
        String warehouse = str(register, "warehouse_id");
        // Restock first (the stock ledger rows reference the return number).
        for (var d : drafts) {
            if (!d.kind.equals("ITEM") || d.restock.equals("NONE")) continue;
            if (d.restock.equals("ORIGINAL_LOT")) {
                for (var l : d.lots)
                    ledger.restockOriginal(a, l[0], new BigDecimal(l[2]), new BigDecimal(l[3]), number);
            } else if (ItemTypes.kit(d.itemType)) {
                // V104: one quarantine lot per kit component, at the component's returned cost.
                var byComponent = new LinkedHashMap<String, List<String[]>>();
                for (var l : d.lots)
                    byComponent.computeIfAbsent(l[4], k -> new ArrayList<>()).add(l);
                for (var component : byComponent.entrySet()) {
                    BigDecimal quantity = BigDecimal.ZERO;
                    BigDecimal value = BigDecimal.ZERO;
                    for (var l : component.getValue()) {
                        quantity = quantity.add(new BigDecimal(l[2]));
                        value = value.add(new BigDecimal(l[3]));
                    }
                    String lot = ledger.restockQuarantine(a, component.getKey(), warehouse, quantity, value, number);
                    for (var l : component.getValue()) l[0] = lot;
                }
            } else {
                String lot = ledger.restockQuarantine(a, d.itemId, warehouse, d.base, d.cost, number);
                if (d.lots.isEmpty())
                    d.lots.add(new String[] {lot, null, d.base.toPlainString(), d.cost.toPlainString()});
                else for (var l : d.lots) l[0] = lot;
            }
        }

        var p = PosLedger.postings();
        BigDecimal net = BigDecimal.ZERO;
        BigDecimal tax = BigDecimal.ZERO;
        BigDecimal cost = BigDecimal.ZERO;
        for (var d : drafts) {
            PosLedger.add(p, d.incomeAccount, d.net);
            if (d.tax.signum() != 0) PosLedger.add(p, d.taxAccount, d.tax);
            if (d.cost.signum() > 0 && !d.restock.equals("NONE")) {
                // A kit debits each component's inventory account (V104); any other line its own.
                if (ItemTypes.kit(d.itemType))
                    for (var l : d.lots)
                        PosLedger.add(p, PosLedger.inventoryAccount(l[5]), Store.money(new BigDecimal(l[3])));
                else PosLedger.add(p, PosLedger.inventoryAccount(d.itemType), d.cost);
                PosLedger.add(p, PosLedger.COGS, d.cost.negate());
            }
            net = net.add(d.net);
            tax = tax.add(d.tax);
            cost = cost.add(d.cost);
        }
        for (var r : refunds) {
            String type = str(r.method(), "type");
            if (type.equals("ON_ACCOUNT") || type.equals("STORE_CREDIT")) {
                BigDecimal applied = r.applied() == null ? BigDecimal.ZERO : r.applied();
                PosLedger.add(p, PosLedger.AR, applied.negate());
                PosLedger.add(p, PosLedger.ADVANCES, applied.subtract(r.amount()));
            } else PosLedger.add(p, str(r.method(), "account"), r.amount().negate());
        }
        String entry = ledger.post(
                a,
                number,
                (kind.equals("POST_VOID") ? "Post-void of " + sale.get("number") : "Point-of-sale return " + number)
                        + (sale == null || kind.equals("POST_VOID") ? "" : " of " + sale.get("number")),
                date,
                p);
        require(entry != null, "There is nothing to return");

        String id = id();
        long returnNo = Long.parseLong(number.substring(number.lastIndexOf("-R") + 2));
        s.db().update(
                        """
                        INSERT INTO pos_returns(id,tenant_id,register_id,session_id,return_no,number,kind,sale_id,business_date,
                            customer_id,reason,override_id,tender_override_id,net_amount,tax_amount,total_amount,cost_amount,
                            entry_id,created_by)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                        id,
                        a.tenant(),
                        register.get("id"),
                        session.get("id"),
                        returnNo,
                        number,
                        kind,
                        sale == null ? null : sale.get("id"),
                        date,
                        customerId,
                        reason,
                        overrideId,
                        tenderOverrideId,
                        net,
                        tax,
                        net.add(tax),
                        Store.money(cost),
                        entry,
                        a.id());
        for (var d : drafts) {
            String lineId = id();
            s.db().update(
                            """
                            INSERT INTO pos_return_lines(id,tenant_id,return_id,line_no,sale_line_id,kind,item_id,charge_code,
                                description,unit,factor,quantity,base_quantity,amount,net_amount,tax_amount,gross_amount,
                                tax_code_id,income_account,restock,cost_amount)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            lineId,
                            a.tenant(),
                            id,
                            d.lineNo,
                            d.saleLine == null ? null : d.saleLine.get("id"),
                            d.kind,
                            d.itemId,
                            d.chargeCode,
                            d.description,
                            d.unit,
                            d.factor,
                            d.quantity,
                            d.base,
                            d.amount,
                            d.net,
                            d.tax,
                            d.gross,
                            d.appliedCode,
                            d.incomeAccount,
                            d.restock,
                            Store.money(d.cost));
            if (!d.restock.equals("NONE"))
                for (var l : d.lots)
                    s.db().update(
                                    "INSERT INTO pos_return_lots(id,tenant_id,return_line_id,lot_id,source_lot_id,quantity,cost_amount) VALUES(?,?,?,?,?,?,?)",
                                    id(),
                                    a.tenant(),
                                    lineId,
                                    l[0],
                                    l[1],
                                    new BigDecimal(l[2]),
                                    Store.money(new BigDecimal(l[3])));
        }
        int no = 0;
        for (var r : refunds) {
            no++;
            String type = str(r.method(), "type");
            String receipt = null;
            if (type.equals("ON_ACCOUNT") || type.equals("STORE_CREDIT"))
                receipt = PosReceivables.refundAdvance(
                        s,
                        a,
                        customerId,
                        r.amount(),
                        date,
                        number,
                        entry,
                        r.applied() != null && r.applied().signum() > 0 ? str(sale, "invoice_id") : null);
            s.db().update(
                            """
                            INSERT INTO pos_refunds(id,tenant_id,return_id,line_no,method_id,type,account,amount,sale_tender_id,
                                                    receipt_id,reference)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
                            id(),
                            a.tenant(),
                            id,
                            no,
                            r.method().get("id"),
                            type,
                            type.equals("ON_ACCOUNT") || type.equals("STORE_CREDIT")
                                    ? PosLedger.ADVANCES
                                    : r.method().get("account"),
                            r.amount(),
                            r.tenderId(),
                            receipt,
                            blank(r.reference()) ? null : r.reference().strip());
        }
        var coded = result.lines().stream().filter(lt -> lt.taxCodeId() != null).toList();
        if (!coded.isEmpty())
            taxes.record(
                    a,
                    new TaxService.Source(
                            "POS_RETURN",
                            id,
                            number,
                            date,
                            new TaxService.Result(
                                    result.currency(),
                                    result.scale(),
                                    result.date(),
                                    result.direction(),
                                    result.partnerId(),
                                    result.pricesIncludeTax(),
                                    result.rounding(),
                                    coded,
                                    result.codes(),
                                    result.net(),
                                    result.tax(),
                                    result.gross(),
                                    result.warnings())));
        DocumentSnapshots.capture(s, a, DocumentSnapshots.POS_RETURN, id);
        if (kind.equals("RETURN"))
            s.audit(
                    a,
                    "POS_RETURN_POSTED",
                    number,
                    PosSessionService.rs(net.add(tax)) + " · " + drafts.size() + " line"
                            + (drafts.size() == 1 ? "" : "s")
                            + (sale == null ? " · without a receipt" : " · receipt " + sale.get("number"))
                            + (tenderOverrideId == null ? "" : " · cash above the receipt's cash approved") + " · "
                            + reason,
                    "POS_RETURN",
                    id);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("number", number);
        out.put("total_amount", net.add(tax));
        out.put("entry_id", entry);
        if (kind.equals("RETURN")) return query.returnReceipt(a, id);
        return out;
    }
}
