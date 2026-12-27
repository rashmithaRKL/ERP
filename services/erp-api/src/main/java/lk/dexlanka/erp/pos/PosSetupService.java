package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import lk.dexlanka.erp.branches.BranchDirectory;
import lk.dexlanka.erp.catalog.UnitService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * POS setup (V84; ADMIN and SALES): registers and their cashiers, payment methods, the price book and quick keys.
 * The first register also creates the default payment methods (cash, card, bank/QR, on account, store credit).
 * V99: a register's {@code void_approval_amount} (null = voids never need an approval; an edit that leaves it out keeps
 * it, an explicit JSON null clears it) and {@code no_sale_requires_approval} (default true; an edit that leaves it out
 * keeps it); register audit rows carry the before and after of the loss-prevention settings.
 */
@Service
public class PosSetupService {
    private final Store s;
    private final PosAccess access;
    private final WarehouseScope scope;
    private final UnitService units;
    private final BranchDirectory branches;

    PosSetupService(Store s, PosAccess access, WarehouseScope scope, UnitService units, BranchDirectory branches) {
        this.s = s;
        this.access = access;
        this.scope = scope;
        this.units = units;
        this.branches = branches;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    private static String text(String v) {
        return v == null ? "" : v.strip();
    }

    // ------------------------------------------------------------------ registers

    /** The register's loss-prevention settings, for the before/after of its audit rows (V99). */
    private static Map<String, Object> controls(Map<String, Object> r) {
        return Store.values(
                "max_discount_pct",
                r.get("max_discount_pct"),
                "second_person_override",
                r.get("second_person_override"),
                "variance_threshold",
                r.get("variance_threshold"),
                "cash_out_limit",
                r.get("cash_out_limit"),
                "void_approval_amount",
                r.get("void_approval_amount"),
                "no_sale_requires_approval",
                r.get("no_sale_requires_approval"),
                "active",
                r.get("active"));
    }

    @Transactional
    public Map<String, Object> createRegister(Actor a, PosCommands.Register c, String key) {
        a.allow(PosAccess.MANAGERS);
        return s.once(a, key, "pos-register", c, () -> {
            warehouse(a, c.warehouseId());
            // V132: a branch with its own receipt prefix numbers the receipts of its registers under it.
            var branch = branches.ofWarehouse(a.tenant(), c.warehouseId());
            if (branch != null && branch.get("receipt_prefix") != null)
                require(
                        c.receiptPrefix().startsWith(str(branch, "receipt_prefix")),
                        "Registers of " + branch.get("name") + " use receipt prefixes starting with "
                                + branch.get("receipt_prefix"));
            require(
                    s.list("SELECT 1 FROM pos_registers WHERE tenant_id=? AND code=?", a.tenant(), c.code())
                            .isEmpty(),
                    "A register with code " + c.code() + " already exists");
            require(
                    s.list(
                                    "SELECT 1 FROM pos_registers WHERE tenant_id=? AND receipt_prefix=?",
                                    a.tenant(),
                                    c.receiptPrefix())
                            .isEmpty(),
                    "Receipt prefix " + c.receiptPrefix() + " is already used by another register");
            String id = id();
            s.db().update(
                            """
                            INSERT INTO pos_registers(id,tenant_id,code,name,warehouse_id,receipt_prefix,receipt_width,header_text,
                                footer_text,prices_include_tax,max_discount_pct,second_person_override,variance_threshold,
                                cash_out_limit,active,void_approval_amount,no_sale_requires_approval,receipt_language,
                                created_by,updated_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            c.code(),
                            c.name().strip(),
                            c.warehouseId(),
                            c.receiptPrefix(),
                            c.receiptWidth() == null ? "80" : c.receiptWidth(),
                            text(c.headerText()),
                            text(c.footerText()),
                            c.pricesIncludeTax() == null || c.pricesIncludeTax(),
                            c.maxDiscountPct() == null ? BigDecimal.TEN : c.maxDiscountPct(),
                            c.secondPersonOverride() == null || c.secondPersonOverride(),
                            c.varianceThreshold() == null ? BigDecimal.valueOf(500) : c.varianceThreshold(),
                            c.cashOutLimit() == null ? BigDecimal.valueOf(10000) : c.cashOutLimit(),
                            c.active() == null || c.active(),
                            c.voidApprovalAmount() == null
                                    ? null
                                    : c.voidApprovalAmount().orElse(null),
                            c.noSaleRequiresApproval() == null || c.noSaleRequiresApproval(),
                            c.receiptLanguage() == null ? "EN" : c.receiptLanguage(),
                            a.id(),
                            a.id());
            ensureDefaultMethods(a);
            s.audit(
                    a,
                    "POS_REGISTER_CREATED",
                    c.code(),
                    c.name().strip(),
                    "POS_REGISTER",
                    id,
                    null,
                    controls(s.one("SELECT * FROM pos_registers WHERE tenant_id=? AND id=?", a.tenant(), id)));
            return Map.of("id", id, "code", c.code());
        });
    }

    @Transactional
    public Map<String, Object> updateRegister(Actor a, String id, PosCommands.Register c, String key) {
        a.allow(PosAccess.MANAGERS);
        return s.once(a, key, "pos-register:" + id, c, () -> {
            var r = access.register(a, id, true);
            require(r.get("code").equals(c.code()), "A register keeps its code");
            require(r.get("receipt_prefix").equals(c.receiptPrefix()), "A register keeps its receipt prefix");
            if (!c.warehouseId().equals(r.get("warehouse_id"))) {
                warehouse(a, c.warehouseId());
                require(
                        s.list(
                                        "SELECT 1 FROM pos_sessions WHERE tenant_id=? AND register_id=? AND status<>'CLOSED'",
                                        a.tenant(),
                                        id)
                                .isEmpty(),
                        "Close the register's sessions before moving it to another warehouse");
            }
            if (Boolean.FALSE.equals(c.active()))
                require(
                        s.list(
                                        "SELECT 1 FROM pos_sessions WHERE tenant_id=? AND register_id=? AND status='OPEN'",
                                        a.tenant(),
                                        id)
                                .isEmpty(),
                        "Close the open session before deactivating the register");
            s.db().update(
                            """
                            UPDATE pos_registers SET name=?,warehouse_id=?,receipt_width=?,header_text=?,footer_text=?,
                                prices_include_tax=?,max_discount_pct=?,second_person_override=?,variance_threshold=?,
                                cash_out_limit=?,active=?,void_approval_amount=?,no_sale_requires_approval=?,
                                receipt_language=?,updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND id=?""",
                            c.name().strip(),
                            c.warehouseId(),
                            c.receiptWidth() == null ? r.get("receipt_width") : c.receiptWidth(),
                            text(c.headerText()),
                            text(c.footerText()),
                            c.pricesIncludeTax() == null ? r.get("prices_include_tax") : c.pricesIncludeTax(),
                            c.maxDiscountPct() == null ? r.get("max_discount_pct") : c.maxDiscountPct(),
                            c.secondPersonOverride() == null
                                    ? r.get("second_person_override")
                                    : c.secondPersonOverride(),
                            c.varianceThreshold() == null ? r.get("variance_threshold") : c.varianceThreshold(),
                            c.cashOutLimit() == null ? r.get("cash_out_limit") : c.cashOutLimit(),
                            c.active() == null ? r.get("active") : c.active(),
                            c.voidApprovalAmount() == null
                                    ? r.get("void_approval_amount")
                                    : c.voidApprovalAmount().orElse(null),
                            c.noSaleRequiresApproval() == null
                                    ? r.get("no_sale_requires_approval")
                                    : c.noSaleRequiresApproval(),
                            c.receiptLanguage() == null ? r.get("receipt_language") : c.receiptLanguage(),
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "POS_REGISTER_UPDATED",
                    c.code(),
                    c.name().strip(),
                    "POS_REGISTER",
                    id,
                    controls(r),
                    controls(s.one("SELECT * FROM pos_registers WHERE tenant_id=? AND id=?", a.tenant(), id)));
            return Map.of("id", id, "code", c.code());
        });
    }

    @Transactional
    public Map<String, Object> cashiers(Actor a, String registerId, PosCommands.Cashiers c, String key) {
        a.allow(PosAccess.MANAGERS);
        return s.once(a, key, "pos-cashiers:" + registerId, c, () -> {
            var r = access.register(a, registerId, true);
            var ids = new LinkedHashSet<>(c.userIds());
            var names = new java.util.ArrayList<String>();
            for (String user : ids) {
                var u = s.one("SELECT id,name,role,active FROM users WHERE tenant_id=? AND id=?", a.tenant(), user);
                require(
                        java.util.List.of("CASHIER", "SALES", "ADMIN").contains(str(u, "role")),
                        u.get("name") + " is not a cashier or sales user");
                require(Boolean.TRUE.equals(u.get("active")), u.get("name") + " is inactive");
                names.add(str(u, "name"));
            }
            s.db().update(
                            "DELETE FROM pos_register_cashiers WHERE tenant_id=? AND register_id=?",
                            a.tenant(),
                            registerId);
            for (String user : ids)
                s.db().update(
                                "INSERT INTO pos_register_cashiers(tenant_id,register_id,user_id,assigned_by) VALUES(?,?,?,?)",
                                a.tenant(),
                                registerId,
                                user,
                                a.id());
            s.audit(
                    a,
                    "POS_CASHIERS_ASSIGNED",
                    str(r, "code"),
                    names.isEmpty() ? "No cashiers" : String.join(", ", names),
                    "POS_REGISTER",
                    registerId);
            return Map.of("id", registerId, "cashiers", ids.size());
        });
    }

    private void warehouse(Actor a, String warehouseId) {
        var w = s.one("SELECT id,name,active FROM warehouses WHERE tenant_id=? AND id=?", a.tenant(), warehouseId);
        scope.snapshot(a).requireWarehouse(warehouseId);
        require(Boolean.TRUE.equals(w.get("active")), "Warehouse " + w.get("name") + " is inactive");
    }

    // ------------------------------------------------------------------ payment methods

    /** The default methods of a new workspace's first register (idempotent per code and per singleton type). */
    void ensureDefaultMethods(Actor a) {
        Object[][] defaults = {
            {"CASH", "Cash", "CASH", PosLedger.POS_CASH, false, 10},
            {"CARD", "Card", "CARD", "CARD_CLEARING", false, 20},
            {"BANK_QR", "Bank transfer / QR", "BANK", "BANK", true, 30},
            {"ON_ACCOUNT", "On account", "ON_ACCOUNT", PosLedger.AR, false, 40},
            {"STORE_CREDIT", "Store credit", "STORE_CREDIT", PosLedger.ADVANCES, false, 50}
        };
        for (var d : defaults) {
            boolean exists = !s.list(
                            "SELECT 1 FROM pos_payment_methods WHERE tenant_id=? AND (code=? OR (type=? AND type IN ('CASH','ON_ACCOUNT','STORE_CREDIT')))",
                            a.tenant(),
                            d[0],
                            d[2])
                    .isEmpty();
            if (exists) continue;
            s.db().update("""
                            INSERT INTO pos_payment_methods(id,tenant_id,code,name,type,account,reference_required,sort_order,
                                                            created_by,updated_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?)""", id(), a.tenant(), d[0], d[1], d[2], d[3], d[4], d[5], a.id(), a.id());
        }
    }

    @Transactional
    public Map<String, Object> createMethod(Actor a, PosCommands.PaymentMethod c, String key) {
        a.allow(PosAccess.MANAGERS);
        return s.once(a, key, "pos-method", c, () -> {
            String account = methodAccount(a, c);
            require(
                    s.list("SELECT 1 FROM pos_payment_methods WHERE tenant_id=? AND code=?", a.tenant(), c.code())
                            .isEmpty(),
                    "A payment method with code " + c.code() + " already exists");
            require(
                    !java.util.List.of("CASH", "ON_ACCOUNT", "STORE_CREDIT").contains(c.type())
                            || s.list(
                                            "SELECT 1 FROM pos_payment_methods WHERE tenant_id=? AND type=?",
                                            a.tenant(),
                                            c.type())
                                    .isEmpty(),
                    "There is already a " + c.type().toLowerCase().replace('_', ' ') + " payment method");
            String id = id();
            s.db().update(
                            """
                            INSERT INTO pos_payment_methods(id,tenant_id,code,name,type,account,reference_required,active,
                                                            sort_order,created_by,updated_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            c.code(),
                            c.name().strip(),
                            c.type(),
                            account,
                            Boolean.TRUE.equals(c.referenceRequired()),
                            c.active() == null || c.active(),
                            c.sortOrder() == null ? 0 : c.sortOrder(),
                            a.id(),
                            a.id());
            s.audit(a, "POS_METHOD_SAVED", c.code(), c.name().strip() + " · " + account, "POS_METHOD", id);
            return Map.of("id", id, "code", c.code());
        });
    }

    @Transactional
    public Map<String, Object> updateMethod(Actor a, String id, PosCommands.PaymentMethod c, String key) {
        a.allow(PosAccess.MANAGERS);
        return s.once(a, key, "pos-method:" + id, c, () -> {
            var m = s.one("SELECT * FROM pos_payment_methods WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            require(m.get("code").equals(c.code()), "A payment method keeps its code");
            require(m.get("type").equals(c.type()), "A payment method keeps its type");
            String account = methodAccount(a, c);
            s.db().update(
                            """
                            UPDATE pos_payment_methods SET name=?,account=?,reference_required=?,active=?,sort_order=?,
                                updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?""",
                            c.name().strip(),
                            account,
                            Boolean.TRUE.equals(c.referenceRequired()),
                            c.active() == null || c.active(),
                            c.sortOrder() == null ? m.get("sort_order") : c.sortOrder(),
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(a, "POS_METHOD_SAVED", c.code(), c.name().strip() + " · " + account, "POS_METHOD", id);
            return Map.of("id", id, "code", c.code());
        });
    }

    /** CASH, ON_ACCOUNT and STORE_CREDIT settle to fixed accounts; CARD and BANK to an active, postable ASSET account. */
    private String methodAccount(Actor a, PosCommands.PaymentMethod c) {
        switch (c.type()) {
            case "CASH":
                return PosLedger.POS_CASH;
            case "ON_ACCOUNT":
                return PosLedger.AR;
            case "STORE_CREDIT":
                return PosLedger.ADVANCES;
            default:
                require(!blank(c.account()), "Choose the account card or bank payments settle to");
                var rows = s.list("SELECT * FROM gl_accounts WHERE tenant_id=? AND code=?", a.tenant(), c.account());
                require(!rows.isEmpty(), "Account " + c.account() + " is not in the chart of accounts");
                var acc = rows.getFirst();
                require(
                        Boolean.TRUE.equals(acc.get("postable")) && Boolean.TRUE.equals(acc.get("active")),
                        "Account " + c.account() + " is not an active, postable account");
                require(str(acc, "type").equals("ASSET"), "Card and bank payments settle to an ASSET account");
                require(
                        !java.util.List.of(
                                        PosLedger.POS_CASH,
                                        PosLedger.AR,
                                        PosLedger.ADVANCES,
                                        "RAW_INVENTORY",
                                        "WIP",
                                        "REWORK_WIP",
                                        "FG_INVENTORY")
                                .contains(c.account()),
                        "Choose a clearing or bank account, not " + c.account());
                return c.account();
        }
    }

    // ------------------------------------------------------------------ price book

    @Transactional
    public Map<String, Object> createPrice(Actor a, PosCommands.PriceEntry c, String key) {
        a.allow(PosAccess.MANAGERS);
        return s.once(a, key, "pos-price", c, () -> {
            boolean item = c.kind().equals("ITEM");
            String unit = null;
            String label;
            if (item) {
                require(!blank(c.itemId()), "Choose the item");
                require(
                        blank(c.chargeCode()) && blank(c.incomeAccount()),
                        "An item price has no charge code or income account");
                var it = s.one("SELECT id,sku,uom FROM items WHERE tenant_id=? AND id=?", a.tenant(), c.itemId());
                unit = blank(c.unit()) ? str(it, "uom") : c.unit().strip();
                units.factor(a, c.itemId(), unit);
                label = it.get("sku") + " / " + unit;
            } else {
                require(blank(c.itemId()) && blank(c.unit()), "A charge has no item or unit");
                require(!blank(c.chargeCode()) && !blank(c.name()), "A charge needs a code and a name");
                require(!blank(c.incomeAccount()), "A charge needs an income account");
                var acc = s.list(
                        "SELECT type,postable,active FROM gl_accounts WHERE tenant_id=? AND code=?",
                        a.tenant(),
                        c.incomeAccount());
                require(
                        !acc.isEmpty()
                                && str(acc.getFirst(), "type").equals("INCOME")
                                && Boolean.TRUE.equals(acc.getFirst().get("postable"))
                                && Boolean.TRUE.equals(acc.getFirst().get("active")),
                        "Charges are credited to an active, postable INCOME account");
                label = c.chargeCode();
            }
            if (!blank(c.registerId())) access.register(a, c.registerId(), false);
            // V132: a branch price is for every till of the branch; a register price already names one till.
            if (!blank(c.branchId())) {
                require(blank(c.registerId()), "A price is for one register or one branch, not both");
                require(branches.byId(a.tenant(), c.branchId()) != null, "Branch not found");
            }
            if (!blank(c.taxCodeId()))
                s.one("SELECT id FROM tax_codes WHERE tenant_id=? AND id=?", a.tenant(), c.taxCodeId());
            boolean open = Boolean.TRUE.equals(c.openPrice());
            require(
                    open == (c.minPrice() != null && c.maxPrice() != null),
                    open
                            ? "An open price needs a minimum and a maximum"
                            : "Only an open price has a minimum and maximum");
            if (open)
                require(
                        c.minPrice().compareTo(c.maxPrice()) <= 0
                                && c.price().compareTo(c.minPrice()) >= 0
                                && c.price().compareTo(c.maxPrice()) <= 0,
                        "The default price must be between the minimum and the maximum");
            LocalDate from = LocalDate.parse(c.effectiveFrom());
            LocalDate to = blank(c.effectiveTo()) ? null : LocalDate.parse(c.effectiveTo());
            require(to == null || !to.isBefore(from), "The end date is before the start date");
            String id = id();
            s.db().update(
                            """
                            INSERT INTO pos_price_entries(id,tenant_id,kind,item_id,unit,charge_code,name,register_id,price,open_price,
                                min_price,max_price,tax_code_id,income_account,effective_from,effective_to,created_by,updated_by,branch_id)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            c.kind(),
                            item ? c.itemId() : null,
                            unit,
                            item ? null : c.chargeCode(),
                            blank(c.name()) ? null : c.name().strip(),
                            blank(c.registerId()) ? null : c.registerId(),
                            c.price(),
                            open,
                            open ? c.minPrice() : null,
                            open ? c.maxPrice() : null,
                            blank(c.taxCodeId()) ? null : c.taxCodeId(),
                            item ? null : c.incomeAccount(),
                            from,
                            to,
                            a.id(),
                            a.id(),
                            blank(c.branchId()) ? null : c.branchId());
            s.audit(
                    a,
                    "POS_PRICE_SAVED",
                    label,
                    "Rs. " + PosOverrideService.cents(c.price()).toPlainString() + " from " + from
                            + (to == null ? "" : " to " + to) + (blank(c.registerId()) ? "" : " (one register)"),
                    "POS_PRICE",
                    id);
            return Map.of("id", id);
        });
    }

    /** Ends an entry on a date (inclusive), or deactivates it when no date is given. */
    @Transactional
    public Map<String, Object> endPrice(Actor a, String id, PosCommands.EndPrice c, String key) {
        a.allow(PosAccess.MANAGERS);
        return s.once(a, key, "pos-price-end:" + id, c, () -> {
            var e = s.one("SELECT * FROM pos_price_entries WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            require(Boolean.TRUE.equals(e.get("active")), "This price is already inactive");
            if (blank(c.effectiveTo())) {
                s.db().update(
                                "UPDATE pos_price_entries SET active=false,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                                a.id(),
                                a.tenant(),
                                id);
            } else {
                LocalDate to = LocalDate.parse(c.effectiveTo());
                require(
                        !to.isBefore(LocalDate.parse(String.valueOf(e.get("effective_from")))),
                        "The end date is before the start date");
                s.db().update(
                                "UPDATE pos_price_entries SET effective_to=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                                to,
                                a.id(),
                                a.tenant(),
                                id);
            }
            s.audit(
                    a,
                    "POS_PRICE_ENDED",
                    e.get("item_id") != null ? String.valueOf(e.get("unit")) : str(e, "charge_code"),
                    blank(c.effectiveTo()) ? "Deactivated" : "Ends " + c.effectiveTo(),
                    "POS_PRICE",
                    id);
            return Map.of("id", id);
        });
    }

    // ------------------------------------------------------------------ quick keys

    @Transactional
    public Map<String, Object> createQuickKey(Actor a, PosCommands.QuickKey c, String key) {
        a.allow(PosAccess.MANAGERS);
        return s.once(a, key, "pos-quick-key", c, () -> {
            boolean item = !blank(c.itemId());
            require(item != !blank(c.chargeCode()), "A quick key sells one item or one charge");
            String unit = null;
            if (item) {
                var it = s.one("SELECT uom FROM items WHERE tenant_id=? AND id=?", a.tenant(), c.itemId());
                unit = blank(c.unit()) ? str(it, "uom") : c.unit().strip();
                units.factor(a, c.itemId(), unit);
            }
            if (!blank(c.registerId())) access.register(a, c.registerId(), false);
            require(
                    s.list(
                                    "SELECT 1 FROM pos_quick_keys WHERE tenant_id=? AND COALESCE(register_id,'')=? AND category=? AND position=?",
                                    a.tenant(),
                                    blank(c.registerId()) ? "" : c.registerId(),
                                    c.category().strip(),
                                    c.position())
                            .isEmpty(),
                    "Position " + c.position() + " of " + c.category().strip() + " is taken");
            String id = id();
            s.db().update(
                            """
                            INSERT INTO pos_quick_keys(id,tenant_id,register_id,category,position,label,item_id,unit,charge_code,created_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            a.tenant(),
                            blank(c.registerId()) ? null : c.registerId(),
                            c.category().strip(),
                            c.position(),
                            c.label().strip(),
                            item ? c.itemId() : null,
                            unit,
                            item ? null : c.chargeCode(),
                            a.id());
            s.audit(
                    a,
                    "POS_QUICK_KEY_SAVED",
                    c.label().strip(),
                    c.category().strip() + " #" + c.position(),
                    "POS_QUICK_KEY",
                    id);
            return Map.of("id", id);
        });
    }

    @Transactional
    public Map<String, Object> deleteQuickKey(Actor a, String id, String key) {
        a.allow(PosAccess.MANAGERS);
        return s.once(a, key, "pos-quick-key-delete:" + id, Map.of("id", id), () -> {
            var k = s.one("SELECT * FROM pos_quick_keys WHERE tenant_id=? AND id=?", a.tenant(), id);
            if (k.get("register_id") != null) access.register(a, str(k, "register_id"), false);
            s.db().update("DELETE FROM pos_quick_keys WHERE tenant_id=? AND id=?", a.tenant(), id);
            s.audit(a, "POS_QUICK_KEY_REMOVED", str(k, "label"), str(k, "category"), "POS_QUICK_KEY", id);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("removed", true);
            return out;
        });
    }

    static BigDecimal amount(Object v) {
        return v == null ? BigDecimal.ZERO : dec(v);
    }
}
