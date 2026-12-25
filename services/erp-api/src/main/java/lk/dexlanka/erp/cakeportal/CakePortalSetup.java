package lk.dexlanka.erp.cakeportal;

import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.payments.PaymentIntents;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.OnlineCakeOrders;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * V131 Point of sale → Online cakes → Settings: the order page on or off, its address and share link (with a printable
 * QR code on the page), the register that bakes the cakes, pickup rules, the deposit and payment options, and the cakes
 * with their price list. The shop manager (SALES) and the owner (ADMIN) change it; Finance reads it.
 */
@Service
public class CakePortalSetup {
    static final String[] EDITORS = {"SALES"};
    static final String[] READERS = {"SALES", "FINANCE"};

    private final Store s;
    private final CakePortalLinks links;
    private final OnlineCakeOrders orders;
    private final PaymentIntents intents;
    private final ObjectMapper json;

    CakePortalSetup(
            Store s, CakePortalLinks links, OnlineCakeOrders orders, PaymentIntents intents, ObjectMapper json) {
        this.s = s;
        this.links = links;
        this.orders = orders;
        this.intents = intents;
        this.json = json;
    }

    /** The settings row, or null before the first save. */
    Map<String, Object> row(String tenant) {
        var rows = s.list("SELECT * FROM cake_portal_settings WHERE tenant_id=?", tenant);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> view(Actor a) {
        a.allow(READERS);
        var row = row(a.tenant());
        var out = new LinkedHashMap<String, Object>();
        out.put("configured", row != null);
        out.put("settings", row == null ? defaults() : settings(row));
        out.put("slug_url", row == null ? null : links.slugUrl(str(row, "slug")));
        out.put(
                "share_url",
                row == null ? null : links.shareUrl(a.tenant(), ((Number) row.get("share_version")).intValue()));
        out.put("online_payments_ready", intents.onlineReady(a));
        out.put("registers", s.list("""
                        SELECT r.id,r.code,r.name,r.active,r.prices_include_tax,w.name AS warehouse_name
                        FROM pos_registers r JOIN warehouses w ON w.tenant_id=r.tenant_id AND w.id=r.warehouse_id
                        WHERE r.tenant_id=? ORDER BY r.active DESC,r.code""", a.tenant()));
        out.put("transfer_methods", s.list("""
                        SELECT m.id,m.name,t.enabled,b.bank_name,b.account_last4
                        FROM pos_transfer_settings t
                        JOIN pos_payment_methods m ON m.tenant_id=t.tenant_id AND m.id=t.method_id
                        JOIN bank_accounts b ON b.tenant_id=t.tenant_id AND b.id=t.bank_account_id
                        WHERE t.tenant_id=? ORDER BY m.name""", a.tenant()));
        out.put("products", products(a.tenant(), false));
        return out;
    }

    @Transactional
    public Map<String, Object> save(Actor a, CakePortalCommands.Settings c, String key) {
        a.allow(EDITORS);
        return s.once(a, key, "cake-portal-settings", c, () -> {
            var before = row(a.tenant());
            String slug = blank(c.slug()) ? null : c.slug().strip().toLowerCase(Locale.ROOT);
            String register = blank(c.registerId()) ? null : c.registerId().strip();
            if (register != null) {
                var r = s.one(
                        "SELECT active,prices_include_tax FROM pos_registers WHERE tenant_id=? AND id=?",
                        a.tenant(),
                        register);
                require(Boolean.TRUE.equals(r.get("active")), "Choose an active register");
            }
            String method =
                    blank(c.transferMethodId()) ? null : c.transferMethodId().strip();
            if (method != null) {
                var t = s.one(
                        "SELECT enabled FROM pos_transfer_settings WHERE tenant_id=? AND method_id=?",
                        a.tenant(),
                        method);
                require(
                        Boolean.TRUE.equals(t.get("enabled")),
                        "Turn on bank-transfer verification for that method first (Point of sale → Setup)");
            }
            require(
                    LocalTime.parse(c.closesAt()).isAfter(LocalTime.parse(c.opensAt())),
                    "The closing time must be after the opening time");
            require(List.of(15, 30, 60).contains(c.slotMinutes()), "Choose pickup times every 15, 30 or 60 minutes");
            require(!"FIXED".equals(c.depositKind()) || c.depositFixed() != null, "Enter the fixed deposit amount");
            if (Boolean.TRUE.equals(c.enabled())) {
                require(register != null, "Choose the register whose shop bakes the online cakes");
                require(
                        Boolean.TRUE.equals(c.payhere()) || method != null,
                        "Choose how customers pay the deposit: a PayHere link, a bank transfer or both");
                require(
                        !Boolean.TRUE.equals(c.payhere()) || intents.onlineReady(a) || method != null,
                        "Online payment links are off (Administration → Payments); turn them on or choose bank"
                                + " transfer");
                require(
                        !s.list("SELECT 1 FROM cake_portal_products WHERE tenant_id=? AND active", a.tenant())
                                .isEmpty(),
                        "Add at least one cake before turning the order page on");
                orders.ensureCharge(a);
            }
            String openDays = sortedDays(c.openDays());
            String shopName = blank(c.shopName()) ? null : c.shopName().strip();
            String intro = c.intro() == null ? "" : c.intro().strip();
            String instructions =
                    c.bankInstructions() == null ? "" : c.bankInstructions().strip();
            BigDecimal fixed = "FIXED".equals(c.depositKind()) ? c.depositFixed() : null;
            try {
                write(a, c, before == null, slug, shopName, intro, register, openDays, fixed, method, instructions);
            } catch (DuplicateKeyException e) {
                // Slugs are unique across shops (another workspace's row is not visible to look it up first).
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Another shop already uses this order page address. Choose another");
            }
            var after = row(a.tenant());
            s.audit(
                    a,
                    "CAKE_PORTAL_SETTINGS_SAVED",
                    slug == null ? "Online cake orders" : "/order/" + slug,
                    (Boolean.TRUE.equals(c.enabled()) ? "Order page on" : "Order page off") + " · deposit "
                            + ("FIXED".equals(c.depositKind())
                                    ? "Rs. " + fixed.toPlainString()
                                    : c.depositPercent().stripTrailingZeros().toPlainString() + " %"),
                    "CAKE_PORTAL",
                    a.tenant(),
                    before == null ? null : audited(before),
                    audited(after));
            return Map.of("enabled", c.enabled(), "version", after.get("version"));
        });
    }

    private void write(
            Actor a,
            CakePortalCommands.Settings c,
            boolean insert,
            String slug,
            String shopName,
            String intro,
            String register,
            String openDays,
            BigDecimal fixed,
            String method,
            String instructions) {
        if (insert) {
            s.db().update(
                            """
                            INSERT INTO cake_portal_settings(tenant_id,enabled,slug,share_token_hash,shop_name,intro,register_id,
                                lead_days,max_days_ahead,open_days,opens_at,closes_at,slot_minutes,daily_limit,hourly_limit,
                                deposit_kind,deposit_percent,deposit_fixed,message_max,message_price,payhere,transfer_method_id,
                                bank_instructions,created_by,updated_by)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?::time,?::time,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            a.tenant(),
                            c.enabled(),
                            slug,
                            CakePortalLinks.hash(links.shareToken(a.tenant(), 1)),
                            shopName,
                            intro,
                            register,
                            c.leadDays(),
                            c.maxDaysAhead(),
                            openDays,
                            c.opensAt(),
                            c.closesAt(),
                            c.slotMinutes(),
                            c.dailyLimit(),
                            c.hourlyLimit(),
                            c.depositKind(),
                            c.depositPercent(),
                            fixed,
                            c.messageMax(),
                            c.messagePrice(),
                            c.payhere(),
                            method,
                            instructions,
                            a.id(),
                            a.id());
        } else {
            s.db().update(
                            """
                            UPDATE cake_portal_settings SET enabled=?,slug=?,shop_name=?,intro=?,register_id=?,lead_days=?,
                                max_days_ahead=?,open_days=?,opens_at=?::time,closes_at=?::time,slot_minutes=?,daily_limit=?,
                                hourly_limit=?,deposit_kind=?,deposit_percent=?,deposit_fixed=?,message_max=?,message_price=?,
                                payhere=?,transfer_method_id=?,bank_instructions=?,version=version+1,updated_by=?,updated_at=now()
                            WHERE tenant_id=?""",
                            c.enabled(),
                            slug,
                            shopName,
                            intro,
                            register,
                            c.leadDays(),
                            c.maxDaysAhead(),
                            openDays,
                            c.opensAt(),
                            c.closesAt(),
                            c.slotMinutes(),
                            c.dailyLimit(),
                            c.hourlyLimit(),
                            c.depositKind(),
                            c.depositPercent(),
                            fixed,
                            c.messageMax(),
                            c.messagePrice(),
                            c.payhere(),
                            method,
                            instructions,
                            a.id(),
                            a.tenant());
        }
    }

    /** A new share link; the old one stops working at once. */
    @Transactional
    public Map<String, Object> rotate(Actor a, String key) {
        a.allow(EDITORS);
        return s.once(a, key, "cake-portal-rotate", Map.of(), () -> {
            var row = row(a.tenant());
            require(row != null, "Save the online order settings first");
            int version = ((Number) row.get("share_version")).intValue() + 1;
            s.db().update(
                            "UPDATE cake_portal_settings SET share_version=?,share_token_hash=?,version=version+1,updated_by=?,updated_at=now() WHERE tenant_id=?",
                            version,
                            CakePortalLinks.hash(links.shareToken(a.tenant(), version)),
                            a.id(),
                            a.tenant());
            s.audit(
                    a,
                    "CAKE_PORTAL_LINK_ROTATED",
                    "Online cake orders",
                    "New share link (version " + version + "); the previous link no longer opens the page",
                    "CAKE_PORTAL",
                    a.tenant());
            return Map.of("share_version", version);
        });
    }

    // ------------------------------------------------------------------ products

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> productList(Actor a) {
        a.allow(READERS);
        return Map.of("items", products(a.tenant(), false));
    }

    @Transactional
    public Map<String, Object> createProduct(Actor a, CakePortalCommands.Product c, String key) {
        a.allow(EDITORS);
        return s.once(a, key, "cake-portal-product", c, () -> {
            String code = c.code().strip().toUpperCase(Locale.ROOT);
            require(
                    s.list("SELECT 1 FROM cake_portal_products WHERE tenant_id=? AND code=?", a.tenant(), code)
                            .isEmpty(),
                    "A cake with the code " + code + " already exists");
            String item = item(a, c.itemId());
            String options = CakePricing.normalize(c.options()).toString();
            String id = id();
            s.db().update(
                            """
                            INSERT INTO cake_portal_products(id,tenant_id,code,name,description,item_id,lead_days,options,active,
                                sort_order,created_by,updated_by)
                            VALUES(?,?,?,?,?,?,?,?::jsonb,?,?,?,?)""",
                            id,
                            a.tenant(),
                            code,
                            c.name().strip(),
                            c.description() == null ? "" : c.description().strip(),
                            item,
                            c.leadDays(),
                            options,
                            c.active(),
                            c.sortOrder() == null ? 0 : c.sortOrder(),
                            a.id(),
                            a.id());
            s.audit(
                    a,
                    "CAKE_PORTAL_PRODUCT_SAVED",
                    code,
                    c.name().strip() + " added" + (Boolean.TRUE.equals(c.active()) ? "" : " (off)"),
                    "CAKE_PORTAL_PRODUCT",
                    id);
            return Map.of("id", id, "code", code);
        });
    }

    @Transactional
    public Map<String, Object> updateProduct(Actor a, String id, CakePortalCommands.Product c, String key) {
        a.allow(EDITORS);
        return s.once(a, key, "cake-portal-product:" + id, c, () -> {
            var before =
                    s.one("SELECT * FROM cake_portal_products WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            String code = c.code().strip().toUpperCase(Locale.ROOT);
            require(
                    s.list(
                                    "SELECT 1 FROM cake_portal_products WHERE tenant_id=? AND code=? AND id<>?",
                                    a.tenant(),
                                    code,
                                    id)
                            .isEmpty(),
                    "A cake with the code " + code + " already exists");
            String item = item(a, c.itemId());
            String options = CakePricing.normalize(c.options()).toString();
            if (!Boolean.TRUE.equals(c.active())) {
                var settings = row(a.tenant());
                boolean last = s.list(
                                "SELECT 1 FROM cake_portal_products WHERE tenant_id=? AND active AND id<>?",
                                a.tenant(),
                                id)
                        .isEmpty();
                require(
                        settings == null || !Boolean.TRUE.equals(settings.get("enabled")) || !last,
                        "Turn the order page off before switching off its last cake");
            }
            s.db().update(
                            """
                            UPDATE cake_portal_products SET code=?,name=?,description=?,item_id=?,lead_days=?,options=?::jsonb,
                                active=?,sort_order=?,version=version+1,updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND id=?""",
                            code,
                            c.name().strip(),
                            c.description() == null ? "" : c.description().strip(),
                            item,
                            c.leadDays(),
                            options,
                            c.active(),
                            c.sortOrder() == null ? 0 : c.sortOrder(),
                            a.id(),
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "CAKE_PORTAL_PRODUCT_SAVED",
                    code,
                    c.name().strip() + (Boolean.TRUE.equals(c.active()) ? " saved" : " switched off"),
                    "CAKE_PORTAL_PRODUCT",
                    id,
                    Store.values(
                            "name",
                            before.get("name"),
                            "active",
                            before.get("active"),
                            "options",
                            before.get("options").toString()),
                    Store.values("name", c.name().strip(), "active", c.active(), "options", options));
            return Map.of("id", id, "code", code);
        });
    }

    /** The products with their options as JSON ({@code onlyActive}: the order page's). */
    List<Map<String, Object>> products(String tenant, boolean onlyActive) {
        var out = new ArrayList<Map<String, Object>>();
        for (var r : s.list("""
                SELECT p.id,p.code,p.name,p.description,p.item_id,p.lead_days,p.options::text AS options,p.active,p.sort_order,
                       p.version,i.sku AS item_sku,i.name AS item_name,
                       (img.image IS NOT NULL) AS has_image,img.version AS image_version
                FROM cake_portal_products p
                LEFT JOIN items i ON i.tenant_id=p.tenant_id AND i.id=p.item_id
                LEFT JOIN item_images img ON img.tenant_id=p.tenant_id AND img.item_id=p.item_id
                WHERE p.tenant_id=?""" + (onlyActive ? " AND p.active" : "") + " ORDER BY p.sort_order,p.name,p.id", tenant)) {
            var m = new LinkedHashMap<String, Object>(r);
            m.put("options", parse(str(r, "options")));
            m.put("has_image", Boolean.TRUE.equals(r.get("has_image")));
            out.add(m);
        }
        return out;
    }

    JsonNode parse(String text) {
        try {
            return json.readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String item(Actor a, String itemId) {
        if (blank(itemId)) return null;
        s.one("SELECT id FROM items WHERE tenant_id=? AND id=?", a.tenant(), itemId.strip());
        return itemId.strip();
    }

    private static Map<String, Object> settings(Map<String, Object> row) {
        var m = new LinkedHashMap<String, Object>();
        for (String k : List.of(
                "enabled",
                "slug",
                "shop_name",
                "intro",
                "register_id",
                "lead_days",
                "max_days_ahead",
                "open_days",
                "slot_minutes",
                "daily_limit",
                "hourly_limit",
                "deposit_kind",
                "deposit_percent",
                "deposit_fixed",
                "message_max",
                "message_price",
                "payhere",
                "transfer_method_id",
                "bank_instructions",
                "version")) m.put(k, row.get(k));
        m.put("opens_at", hhmm(row.get("opens_at")));
        m.put("closes_at", hhmm(row.get("closes_at")));
        return m;
    }

    private static Map<String, Object> defaults() {
        var m = new LinkedHashMap<String, Object>();
        m.put("enabled", false);
        m.put("slug", null);
        m.put("shop_name", null);
        m.put("intro", "");
        m.put("register_id", null);
        m.put("lead_days", 2);
        m.put("max_days_ahead", 60);
        m.put("open_days", "1234567");
        m.put("slot_minutes", 30);
        m.put("daily_limit", null);
        m.put("hourly_limit", 20);
        m.put("deposit_kind", "PERCENT");
        m.put("deposit_percent", new BigDecimal("50.00"));
        m.put("deposit_fixed", null);
        m.put("message_max", 40);
        m.put("message_price", new BigDecimal("0.00"));
        m.put("payhere", true);
        m.put("transfer_method_id", null);
        m.put("bank_instructions", "");
        m.put("version", 0);
        m.put("opens_at", "09:00");
        m.put("closes_at", "19:00");
        return m;
    }

    private static Map<String, Object> audited(Map<String, Object> row) {
        var m = settings(row);
        m.remove("version");
        return m;
    }

    static String hhmm(Object time) {
        String t = time.toString();
        return t.length() >= 5 ? t.substring(0, 5) : t;
    }

    private static String sortedDays(String days) {
        var sb = new StringBuilder();
        for (char d = '1'; d <= '7'; d++) if (days.indexOf(d) >= 0) sb.append(d);
        return sb.toString();
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }
}
