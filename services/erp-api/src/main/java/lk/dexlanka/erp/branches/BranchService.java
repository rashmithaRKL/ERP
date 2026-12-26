package lk.dexlanka.erp.branches;

import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.PosCommands;
import lk.dexlanka.erp.pos.PosSetupService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V132 branches (MB-28b), administrators only: a new branch is a new site of the workspace with its own stock
 * warehouse, owned by the session company; edits change its name, kind, address, opening hours, receipt prefix,
 * supplying central bakery and stock warehouse. Departments and cost centres are kept by administrators and finance.
 * Branch price overrides go into the till's price book (one branch, from a date) and are set by the shop managers.
 */
@Service
public class BranchService {
    private final Store s;
    private final BranchDirectory directory;
    private final PosSetupService pos;
    private final ObjectMapper json;

    BranchService(Store s, BranchDirectory directory, PosSetupService pos, ObjectMapper json) {
        this.s = s;
        this.directory = directory;
        this.pos = pos;
        this.json = json;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    private static String text(String v) {
        return blank(v) ? null : v.strip();
    }

    // ------------------------------------------------------------------ branches

    @Transactional
    public Map<String, Object> create(Actor a, BranchCommands.Branch c, String key) {
        a.allow();
        return s.once(a, key, "branch-create", c, () -> {
            requireFreeCode(a, c.code(), null);
            requireFreePrefix(a, c.receiptPrefix(), null);
            String supplier = supplier(a, c.suppliedBy(), null);
            // New ids sort after the first site and the production output warehouse, so neither changes.
            var first = s.list("SELECT id FROM factories WHERE tenant_id=? ORDER BY id LIMIT 1", a.tenant());
            String site =
                    (first.isEmpty() ? a.tenant() + "-site" : str(first.getFirst(), "id")) + "-" + id().substring(0, 8);
            s.db().update(
                            "INSERT INTO factories(id,tenant_id,name,location) VALUES(?,?,?,?)",
                            site,
                            a.tenant(),
                            c.name().strip(),
                            blank(c.address()) ? c.name().strip() : c.address().strip());
            var production = s.list(
                    "SELECT id FROM warehouses WHERE tenant_id=? AND kind='FINISHED' ORDER BY id LIMIT 1", a.tenant());
            String warehouse =
                    (production.isEmpty() ? site : str(production.getFirst(), "id")) + "-" + id().substring(0, 8);
            s.db().update(
                            "INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES(?,?,?,?,'FINISHED')",
                            warehouse,
                            a.tenant(),
                            site,
                            left(c.name().strip() + " shop counter", 120));
            // The site trigger made the branch row (company of the session); name it.
            String branch = str(
                    s.one(
                            "SELECT b.id FROM branches b WHERE b.tenant_id=? AND in_company(b.company_id) AND b.site_id=?",
                            a.tenant(),
                            site),
                    "id");
            s.db().update(
                            """
                            UPDATE branches SET code=?,name=?,kind=?,address=?,phone=?,opening_hours=?::jsonb,receipt_prefix=?,
                                   stock_warehouse_id=?,supplied_by=?,created_by=?,updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND in_company(branches.company_id) AND id=?""",
                            c.code(),
                            c.name().strip(),
                            c.kind(),
                            text(c.address()),
                            text(c.phone()),
                            hours(c.openingHours()),
                            text(c.receiptPrefix()),
                            warehouse,
                            supplier,
                            a.id(),
                            a.id(),
                            a.tenant(),
                            branch);
            s.audit(
                    a,
                    "BRANCH_CREATED",
                    c.code(),
                    c.name().strip() + " · " + label(c.kind())
                            + (supplier == null
                                    ? ""
                                    : " · supplied by "
                                            + directory
                                                    .byId(a.tenant(), supplier)
                                                    .get("name")),
                    "BRANCH",
                    branch);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", branch);
            out.put("siteId", site);
            out.put("code", c.code());
            out.put("stockWarehouseId", warehouse);
            return out;
        });
    }

    @Transactional
    public Map<String, Object> update(Actor a, String id, BranchCommands.BranchUpdate c, String key) {
        a.allow();
        return s.once(a, key, "branch-update:" + id, c, () -> {
            var b = s.one(
                    "SELECT * FROM branches WHERE tenant_id=? AND in_company(branches.company_id) AND id=? FOR UPDATE",
                    a.tenant(),
                    id);
            requireFreeCode(a, c.code(), id);
            requireFreePrefix(a, c.receiptPrefix(), id);
            String supplier = supplier(a, c.suppliedBy(), id);
            if (!blank(c.stockWarehouseId()))
                require(
                        !s.list(
                                        "SELECT 1 FROM warehouses WHERE tenant_id=? AND id=? AND factory_id=? AND active",
                                        a.tenant(),
                                        c.stockWarehouseId(),
                                        b.get("site_id"))
                                .isEmpty(),
                        "The stock warehouse must be an active warehouse at the branch's site");
            boolean deactivating = Boolean.TRUE.equals(b.get("active")) && !c.active();
            if (deactivating) {
                require(!Boolean.TRUE.equals(b.get("is_default")), "The default branch cannot be deactivated");
                require(
                        s.list(
                                        "SELECT 1 FROM branches x WHERE x.tenant_id=? AND in_company(x.company_id) AND x.supplied_by=? AND x.active",
                                        a.tenant(),
                                        id)
                                .isEmpty(),
                        "Other branches are supplied by " + b.get("name") + "; choose another supplier for them first");
            }
            if (!"CENTRAL".equals(c.kind()) && "CENTRAL".equals(b.get("kind")))
                require(
                        s.list(
                                        "SELECT 1 FROM branches x WHERE x.tenant_id=? AND in_company(x.company_id) AND x.supplied_by=?",
                                        a.tenant(),
                                        id)
                                .isEmpty(),
                        b.get("name") + " supplies other branches; it stays a central bakery");
            s.db().update(
                            """
                            UPDATE branches SET code=?,name=?,kind=?,address=?,phone=?,opening_hours=?::jsonb,receipt_prefix=?,
                                   stock_warehouse_id=?,supplied_by=?,active=?,updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND id=?""",
                            c.code(),
                            c.name().strip(),
                            c.kind(),
                            text(c.address()),
                            text(c.phone()),
                            hours(c.openingHours()),
                            text(c.receiptPrefix()),
                            text(c.stockWarehouseId()),
                            supplier,
                            c.active(),
                            a.id(),
                            a.tenant(),
                            id);
            var before = Store.values(
                    "code", b.get("code"),
                    "name", b.get("name"),
                    "kind", b.get("kind"),
                    "receipt_prefix", b.get("receipt_prefix"),
                    "supplied_by", b.get("supplied_by"),
                    "stock_warehouse_id", b.get("stock_warehouse_id"),
                    "active", b.get("active"));
            var after = Store.values(
                    "code", c.code(),
                    "name", c.name().strip(),
                    "kind", c.kind(),
                    "receipt_prefix", text(c.receiptPrefix()),
                    "supplied_by", supplier,
                    "stock_warehouse_id", text(c.stockWarehouseId()),
                    "active", c.active());
            s.audit(
                    a,
                    "BRANCH_UPDATED",
                    c.code(),
                    c.name().strip() + " · " + label(c.kind()) + (c.active() ? "" : " · inactive"),
                    "BRANCH",
                    id,
                    before,
                    after);
            return Map.of("id", id, "code", c.code());
        });
    }

    /** The branch's own price for one item at every till of the branch (the price book; a register's entry wins). */
    @Transactional
    public Map<String, Object> price(Actor a, String branchId, BranchCommands.Price c, String key) {
        a.allow("SALES");
        return s.once(a, key, "branch-price:" + branchId, c, () -> {
            var b = directory.byId(a.tenant(), branchId);
            require(b != null, "Branch not found");
            require(Boolean.TRUE.equals(b.get("active")), b.get("name") + " is inactive");
            var result = pos.createPrice(
                    a,
                    new PosCommands.PriceEntry(
                            "ITEM",
                            c.itemId(),
                            c.unit(),
                            null,
                            null,
                            null,
                            c.price(),
                            false,
                            null,
                            null,
                            null,
                            null,
                            c.effectiveFrom(),
                            c.effectiveTo(),
                            branchId),
                    key + "-entry");
            s.audit(
                    a,
                    "BRANCH_PRICE_SAVED",
                    str(b, "code"),
                    "Branch price " + c.price().toPlainString(),
                    "BRANCH",
                    branchId);
            return result;
        });
    }

    // ------------------------------------------------------------------ departments and cost centres

    @Transactional
    public Map<String, Object> createDimension(Actor a, String table, BranchCommands.Dimension c, String key) {
        a.allow("FINANCE");
        boolean department = table.equals("departments");
        return s.once(a, key, "dimension-create:" + table, c, () -> {
            check(a, table, c, null);
            String id = id();
            if (department)
                s.db().update(
                                "INSERT INTO departments(id,tenant_id,code,name,branch_id,active,created_by,updated_by) VALUES(?,?,?,?,?,?,?,?)",
                                id,
                                a.tenant(),
                                c.code(),
                                c.name().strip(),
                                text(c.branchId()),
                                !Boolean.FALSE.equals(c.active()),
                                a.id(),
                                a.id());
            else
                s.db().update(
                                "INSERT INTO cost_centres(id,tenant_id,code,name,branch_id,department_id,active,created_by,updated_by) VALUES(?,?,?,?,?,?,?,?,?)",
                                id,
                                a.tenant(),
                                c.code(),
                                c.name().strip(),
                                text(c.branchId()),
                                text(c.departmentId()),
                                !Boolean.FALSE.equals(c.active()),
                                a.id(),
                                a.id());
            if (department) s.audit(a, "DEPARTMENT_CREATED", c.code(), c.name().strip(), "DEPARTMENT", id);
            else s.audit(a, "COST_CENTRE_CREATED", c.code(), c.name().strip(), "COST_CENTRE", id);
            return Map.of("id", id, "code", c.code());
        });
    }

    @Transactional
    public Map<String, Object> updateDimension(
            Actor a, String table, String id, BranchCommands.Dimension c, String key) {
        a.allow("FINANCE");
        boolean department = table.equals("departments");
        return s.once(a, key, "dimension-update:" + table + ":" + id, c, () -> {
            if (department)
                s.one(
                        "SELECT id FROM departments d WHERE d.tenant_id=? AND in_company(d.company_id) AND d.id=? FOR UPDATE",
                        a.tenant(),
                        id);
            else
                s.one(
                        "SELECT id FROM cost_centres x WHERE x.tenant_id=? AND in_company(x.company_id) AND x.id=? FOR UPDATE",
                        a.tenant(),
                        id);
            check(a, table, c, id);
            if (department)
                s.db().update(
                                "UPDATE departments SET code=?,name=?,branch_id=?,active=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                                c.code(),
                                c.name().strip(),
                                text(c.branchId()),
                                !Boolean.FALSE.equals(c.active()),
                                a.id(),
                                a.tenant(),
                                id);
            else
                s.db().update(
                                "UPDATE cost_centres SET code=?,name=?,branch_id=?,department_id=?,active=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                                c.code(),
                                c.name().strip(),
                                text(c.branchId()),
                                text(c.departmentId()),
                                !Boolean.FALSE.equals(c.active()),
                                a.id(),
                                a.tenant(),
                                id);
            String detail = c.name().strip() + (Boolean.FALSE.equals(c.active()) ? " · inactive" : "");
            if (department) s.audit(a, "DEPARTMENT_UPDATED", c.code(), detail, "DEPARTMENT", id);
            else s.audit(a, "COST_CENTRE_UPDATED", c.code(), detail, "COST_CENTRE", id);
            return Map.of("id", id, "code", c.code());
        });
    }

    private void check(Actor a, String table, BranchCommands.Dimension c, String id) {
        boolean department = table.equals("departments");
        var taken = department
                ? s.list(
                        "SELECT id FROM departments d WHERE d.tenant_id=? AND in_company(d.company_id) AND d.code=?",
                        a.tenant(),
                        c.code())
                : s.list(
                        "SELECT id FROM cost_centres x WHERE x.tenant_id=? AND in_company(x.company_id) AND x.code=?",
                        a.tenant(),
                        c.code());
        require(
                taken.isEmpty() || str(taken.getFirst(), "id").equals(id),
                (department ? "A department" : "A cost centre") + " with code " + c.code() + " already exists");
        if (!blank(c.branchId())) require(directory.byId(a.tenant(), c.branchId()) != null, "Branch not found");
        if (department) require(blank(c.departmentId()), "A department belongs to no other department");
        else if (!blank(c.departmentId()))
            require(
                    !s.list(
                                    "SELECT 1 FROM departments d WHERE d.tenant_id=? AND in_company(d.company_id) AND d.id=? AND d.active",
                                    a.tenant(),
                                    c.departmentId())
                            .isEmpty(),
                    "Choose an active department");
    }

    // ------------------------------------------------------------------ helpers

    private void requireFreeCode(Actor a, String code, String id) {
        // Codes are unique in the workspace (the database's constraint), whichever company the branch belongs to.
        var rows = s.list("SELECT id FROM branches WHERE tenant_id=? AND code=?", a.tenant(), code);
        Object found = rows.isEmpty() ? null : rows.getFirst().get("id");
        require(found == null || found.equals(id), "A branch with code " + code + " already exists");
    }

    private void requireFreePrefix(Actor a, String prefix, String id) {
        if (blank(prefix)) return;
        // Like the codes, receipt prefixes are unique in the workspace.
        var rows = s.list("SELECT id FROM branches WHERE tenant_id=? AND receipt_prefix=?", a.tenant(), prefix);
        Object found = rows.isEmpty() ? null : rows.getFirst().get("id");
        require(found == null || found.equals(id), "Receipt prefix " + prefix + " is already used by another branch");
    }

    /** The supplying central bakery: an active CENTRAL branch of the session company, not the branch itself. */
    private String supplier(Actor a, String suppliedBy, String id) {
        if (blank(suppliedBy)) return null;
        require(!suppliedBy.equals(id), "A branch cannot supply itself");
        var b = directory.byId(a.tenant(), suppliedBy);
        require(b != null, "Choose the central bakery that supplies the branch");
        require("CENTRAL".equals(b.get("kind")), b.get("name") + " is not a central bakery");
        require(Boolean.TRUE.equals(b.get("active")), b.get("name") + " is inactive");
        require(id == null || !id.equals(b.get("supplied_by")), b.get("name") + " is supplied by this branch");
        return suppliedBy;
    }

    private String hours(Map<String, BranchCommands.Hours> hours) {
        var out = new TreeMap<String, Object>();
        if (hours != null)
            hours.forEach((day, h) -> {
                require(h.open().compareTo(h.close()) < 0, "Closing time must be after opening time on " + day);
                out.put(day, Map.of("open", h.open(), "close", h.close()));
            });
        try {
            return json.writeValueAsString(out);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String label(Object kind) {
        return switch (String.valueOf(kind)) {
            case "SHOP" -> "shop";
            case "CENTRAL" -> "central bakery";
            default -> "site";
        };
    }

    private static String left(String v, int n) {
        return v.length() <= n ? v : v.substring(0, n);
    }

    static List<String> kinds() {
        return List.of("SHOP", "CENTRAL", "SITE");
    }
}
