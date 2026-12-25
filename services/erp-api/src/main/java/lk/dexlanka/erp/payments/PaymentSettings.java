package lk.dexlanka.erp.payments;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V127 Settings → Payments (ADMIN; FINANCE reads): whether payment links are on and the online provider's status (from
 * the environment; never a secret), LankaQR merchant data, the cake-order deposit percentage, how long a link stays open,
 * and the tenders each register takes.
 */
@Service
public class PaymentSettings {
    static final BigDecimal DEFAULT_DEPOSIT = new BigDecimal("50");
    static final int DEFAULT_LINK_HOURS = 72;

    private final Store s;
    private final PayHere payhere;

    PaymentSettings(Store s, PayHere payhere) {
        this.s = s;
        this.payhere = payhere;
    }

    /** The workspace's settings row, or the defaults when nothing was saved yet. */
    Map<String, Object> row(Actor a) {
        var rows = s.list("SELECT * FROM payment_settings WHERE tenant_id=?", a.tenant());
        if (!rows.isEmpty()) return rows.getFirst();
        var d = new LinkedHashMap<String, Object>();
        d.put("lankaqr_enabled", false);
        d.put("lankaqr_method_id", null);
        d.put("lankaqr_account_tag", "26");
        d.put("lankaqr_gui", null);
        d.put("lankaqr_merchant_id", null);
        d.put("lankaqr_merchant_name", null);
        d.put("lankaqr_merchant_city", null);
        d.put("lankaqr_mcc", "5462");
        d.put("lankaqr_static_only", false);
        d.put("online_enabled", false);
        d.put("deposit_percent", DEFAULT_DEPOSIT);
        d.put("link_valid_hours", DEFAULT_LINK_HOURS);
        return d;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> view(Actor a) {
        a.allow("FINANCE");
        var row = row(a);
        var out = new LinkedHashMap<String, Object>();
        var settings = new LinkedHashMap<String, Object>();
        for (String k : List.of(
                "lankaqr_enabled",
                "lankaqr_method_id",
                "lankaqr_account_tag",
                "lankaqr_gui",
                "lankaqr_merchant_id",
                "lankaqr_merchant_name",
                "lankaqr_merchant_city",
                "lankaqr_mcc",
                "lankaqr_static_only",
                "online_enabled",
                "deposit_percent",
                "link_valid_hours")) settings.put(k, row.get(k));
        out.put("settings", settings);
        out.put(
                "currency",
                s.one("SELECT currency FROM tenants WHERE id=?", a.tenant()).get("currency"));
        out.put("providers", List.of(payhere.status()));
        // BANK methods whose transfers are verified (V118) can carry LankaQR.
        out.put("lankaqr_methods", s.list("""
                SELECT m.id,m.code,m.name,b.bank_name,b.account_last4
                FROM pos_payment_methods m
                JOIN pos_transfer_settings x ON x.tenant_id=m.tenant_id AND x.method_id=m.id AND x.enabled
                JOIN bank_accounts b ON b.tenant_id=x.tenant_id AND b.id=x.bank_account_id
                WHERE m.tenant_id=? AND m.type='BANK' AND m.active ORDER BY m.sort_order,m.code""", a.tenant()));
        out.put("methods", s.list("""
                SELECT id,code,name,type,active FROM pos_payment_methods
                WHERE tenant_id=? AND type<>'COD' ORDER BY sort_order,code""", a.tenant()));
        var registers = new ArrayList<Map<String, Object>>();
        for (var r :
                s.list("SELECT id,code,name,active FROM pos_registers WHERE tenant_id=? ORDER BY code", a.tenant())) {
            var reg = new LinkedHashMap<String, Object>(r);
            reg.put(
                    "method_ids",
                    s.db().queryForList(
                                    "SELECT method_id FROM pos_register_methods WHERE tenant_id=? AND register_id=? ORDER BY method_id",
                                    String.class,
                                    a.tenant(),
                                    r.get("id")));
            registers.add(reg);
        }
        out.put("registers", registers);
        return out;
    }

    @Transactional
    public Map<String, Object> save(Actor a, PaymentsCommands.Settings c, String key) {
        a.allow();
        return s.once(a, key, "payment-settings", c, () -> {
            var before = s.list("SELECT * FROM payment_settings WHERE tenant_id=?", a.tenant());
            String method =
                    blank(c.lankaqrMethodId()) ? null : c.lankaqrMethodId().strip();
            if (method != null)
                require(
                        !s.list("""
                                SELECT 1 FROM pos_payment_methods m
                                JOIN pos_transfer_settings x ON x.tenant_id=m.tenant_id AND x.method_id=m.id AND x.enabled
                                WHERE m.tenant_id=? AND m.id=? AND m.type='BANK'""", a.tenant(), method).isEmpty(),
                        "LankaQR needs a bank transfer method with transfer verification turned on (Accounting →"
                                + " Banking)");
            if (Boolean.TRUE.equals(c.lankaqrEnabled()))
                require(
                        method != null
                                && !blank(c.lankaqrGui())
                                && !blank(c.lankaqrMerchantId())
                                && !blank(c.lankaqrMerchantName())
                                && !blank(c.lankaqrMerchantCity()),
                        "Enter the LankaQR method and the merchant data from your bank before turning LankaQR on");
            var after = new LinkedHashMap<String, Object>();
            after.put("lankaqr_enabled", c.lankaqrEnabled());
            after.put("lankaqr_method_id", method);
            after.put("lankaqr_account_tag", blank(c.lankaqrAccountTag()) ? "26" : c.lankaqrAccountTag());
            after.put("lankaqr_gui", trim(c.lankaqrGui()));
            after.put("lankaqr_merchant_id", trim(c.lankaqrMerchantId()));
            after.put("lankaqr_merchant_name", trim(c.lankaqrMerchantName()));
            after.put("lankaqr_merchant_city", trim(c.lankaqrMerchantCity()));
            after.put("lankaqr_mcc", blank(c.lankaqrMcc()) ? "5462" : c.lankaqrMcc());
            after.put("lankaqr_static_only", Boolean.TRUE.equals(c.lankaqrStaticOnly()));
            after.put("online_enabled", c.onlineEnabled());
            after.put("deposit_percent", c.depositPercent());
            after.put("link_valid_hours", c.linkValidHours());
            if (before.isEmpty())
                s.db().update(
                                """
                                INSERT INTO payment_settings(id,tenant_id,lankaqr_enabled,lankaqr_method_id,lankaqr_account_tag,
                                    lankaqr_gui,lankaqr_merchant_id,lankaqr_merchant_name,lankaqr_merchant_city,lankaqr_mcc,
                                    lankaqr_static_only,online_enabled,deposit_percent,link_valid_hours,created_by,updated_by)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                                Store.id(),
                                a.tenant(),
                                after.get("lankaqr_enabled"),
                                after.get("lankaqr_method_id"),
                                after.get("lankaqr_account_tag"),
                                after.get("lankaqr_gui"),
                                after.get("lankaqr_merchant_id"),
                                after.get("lankaqr_merchant_name"),
                                after.get("lankaqr_merchant_city"),
                                after.get("lankaqr_mcc"),
                                after.get("lankaqr_static_only"),
                                after.get("online_enabled"),
                                after.get("deposit_percent"),
                                after.get("link_valid_hours"),
                                a.id(),
                                a.id());
            else
                s.db().update(
                                """
                                UPDATE payment_settings SET lankaqr_enabled=?,lankaqr_method_id=?,lankaqr_account_tag=?,lankaqr_gui=?,
                                    lankaqr_merchant_id=?,lankaqr_merchant_name=?,lankaqr_merchant_city=?,lankaqr_mcc=?,
                                    lankaqr_static_only=?,online_enabled=?,deposit_percent=?,link_valid_hours=?,updated_by=?,
                                    updated_at=now()
                                WHERE tenant_id=?""",
                                after.get("lankaqr_enabled"),
                                after.get("lankaqr_method_id"),
                                after.get("lankaqr_account_tag"),
                                after.get("lankaqr_gui"),
                                after.get("lankaqr_merchant_id"),
                                after.get("lankaqr_merchant_name"),
                                after.get("lankaqr_merchant_city"),
                                after.get("lankaqr_mcc"),
                                after.get("lankaqr_static_only"),
                                after.get("online_enabled"),
                                after.get("deposit_percent"),
                                after.get("link_valid_hours"),
                                a.id(),
                                a.tenant());
            var old = before.isEmpty() ? null : new LinkedHashMap<String, Object>();
            if (old != null)
                for (String k : after.keySet()) old.put(k, before.getFirst().get(k));
            s.audit(
                    a,
                    "PAYMENT_SETTINGS_SAVED",
                    "Payments",
                    "Online payment links " + (Boolean.TRUE.equals(c.onlineEnabled()) ? "on" : "off") + ", LankaQR "
                            + (Boolean.TRUE.equals(c.lankaqrEnabled()) ? "on" : "off") + ", deposit "
                            + c.depositPercent().stripTrailingZeros().toPlainString() + "%",
                    "PAYMENT_SETTINGS",
                    a.tenant(),
                    old,
                    after);
            return Map.of("saved", true);
        });
    }

    /** The register's tender list; an empty list takes every active method again. */
    @Transactional
    public Map<String, Object> registerMethods(
            Actor a, String registerId, PaymentsCommands.RegisterMethods c, String key) {
        a.allow();
        return s.once(a, key, "pos-register-methods:" + registerId, c, () -> {
            var register =
                    s.one("SELECT id,code FROM pos_registers WHERE tenant_id=? AND id=?", a.tenant(), registerId);
            var ids = new LinkedHashSet<>(c.methodIds());
            var names = new ArrayList<String>();
            for (String id : ids) {
                var m = s.one("SELECT code,type FROM pos_payment_methods WHERE tenant_id=? AND id=?", a.tenant(), id);
                require(!"COD".equals(m.get("type")), "Cash on delivery is never offered at a till");
                names.add(str(m, "code"));
            }
            require(
                    ids.isEmpty()
                            || ids.stream()
                                    .anyMatch(id -> "CASH"
                                            .equals(s.one(
                                                            "SELECT type FROM pos_payment_methods WHERE tenant_id=? AND id=?",
                                                            a.tenant(),
                                                            id)
                                                    .get("type"))),
                    "A register must take cash");
            var before = s.db().queryForList(
                            "SELECT method_id FROM pos_register_methods WHERE tenant_id=? AND register_id=? ORDER BY method_id",
                            String.class,
                            a.tenant(),
                            registerId);
            s.db().update(
                            "DELETE FROM pos_register_methods WHERE tenant_id=? AND register_id=?",
                            a.tenant(),
                            registerId);
            for (String id : ids)
                s.db().update(
                                "INSERT INTO pos_register_methods(id,tenant_id,register_id,method_id,created_by) VALUES(?,?,?,?,?)",
                                Store.id(),
                                a.tenant(),
                                registerId,
                                id,
                                a.id());
            s.audit(
                    a,
                    "POS_REGISTER_TENDERS_SAVED",
                    str(register, "code"),
                    ids.isEmpty() ? "Every active payment method" : String.join(", ", names),
                    "POS_REGISTER",
                    registerId,
                    Map.of("methods", String.join(",", before)),
                    Map.of("methods", String.join(",", ids.stream().sorted().toList())));
            return Map.of("register_id", registerId, "method_ids", List.copyOf(ids));
        });
    }

    static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    private static String trim(String v) {
        return blank(v) ? null : v.strip();
    }
}
