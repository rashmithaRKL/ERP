package lk.dexlanka.erp.catalog;

import static lk.dexlanka.erp.platform.Store.require;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * EP-1e: the server-side search behind the web app's partner and item pickers, so a form can pick any record of a
 * workspace and not only the first 250 rows {@code /api/state} carries. {@code GET /api/lookups/partners} (by name) and
 * {@code GET /api/lookups/items} (by SKU) are keyset-paged and tenant-scoped; their rows have the shape of the
 * {@code partners} and {@code items} state rows, so pickers and editors use either. Who may call them is decided in
 * {@code ReadAccess}; cost and price fields are removed per role by {@code FieldAccessAdvice} like everywhere else.
 *
 * <p>{@code id} (comma-separated, at most {@link #MAX_IDS}) returns those records whatever the other filters say, so a
 * form can show a selected record that is not on the first page, an inactive one included.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class LookupQuery {
    static final int MAX_LIMIT = 100;
    static final int MAX_IDS = 50;
    private static final Set<String> PARTNER_TYPES = Set.of("CUSTOMER", "SUPPLIER");

    private final Store s;

    LookupQuery(Store s) {
        this.s = s;
    }

    /**
     * @param type {@code CUSTOMER} or {@code SUPPLIER}; blank for both
     * @param active {@code true}, {@code false} or blank for both
     * @param after cursor: the {@code next} value of the previous page
     */
    public Map<String, Object> partners(
            Actor a, String q, String type, String active, String id, int limit, String after) {
        require(limit >= 1 && limit <= MAX_LIMIT, "Choose a page size between 1 and " + MAX_LIMIT);
        var where = new StringBuilder("p.tenant_id=?");
        var args = new ArrayList<Object>(List.of(a.tenant()));
        var ids = ids(id);
        if (!ids.isEmpty()) return byIds("SELECT p.* FROM partners p WHERE " + where, "p", ids, args, "p.name,p.id");
        var types = values(type, PARTNER_TYPES, "Unknown partner type");
        if (!types.isEmpty()) in(where, args, "p.type", types);
        active(where, args, "p.active", active);
        String like = like(q);
        if (like != null) {
            where.append(" AND (p.name ILIKE ? OR p.email ILIKE ? OR p.phone ILIKE ? OR p.tax_id ILIKE ?)");
            args.addAll(List.of(like, like, like, like));
        }
        if (after != null && !after.isBlank()) {
            where.append(" AND (p.name,p.id) > (SELECT c.name,c.id FROM partners c WHERE c.tenant_id=? AND c.id=?)");
            args.addAll(List.of(a.tenant(), after));
        }
        return page("SELECT p.* FROM partners p WHERE " + where + " ORDER BY p.name,p.id LIMIT ?", args, limit);
    }

    /**
     * @param type one item type or several, comma-separated ({@code RAW_MATERIAL,PACKAGING}); blank for every type
     * @param active {@code true}, {@code false} or blank for both
     * @param after cursor: the {@code next} value of the previous page
     */
    public Map<String, Object> items(
            Actor a, String q, String type, String active, String id, int limit, String after) {
        require(limit >= 1 && limit <= MAX_LIMIT, "Choose a page size between 1 and " + MAX_LIMIT);
        String select = "SELECT i.*,st.on_hand,st.reserved,st.available,st.stock_value FROM items i " + ItemQuery.STOCK
                + " WHERE ";
        var where = new StringBuilder("i.tenant_id=?");
        var args = new ArrayList<Object>(List.of(a.tenant()));
        var ids = ids(id);
        if (!ids.isEmpty()) return itemRows(byIds(select + where, "i", ids, args, "i.sku,i.id"));
        var types = values(type, ItemQuery.TYPES, "Unknown item type filter");
        if (!types.isEmpty()) in(where, args, "i.type", types);
        active(where, args, "i.active", active);
        String like = like(q);
        if (like != null) {
            where.append(" AND (i.sku ILIKE ? OR i.name ILIKE ? OR i.description ILIKE ? OR EXISTS (SELECT 1 FROM"
                    + " item_barcodes x WHERE x.tenant_id=i.tenant_id AND x.item_id=i.id AND x.barcode=?))");
            args.addAll(List.of(like, like, like, q.strip()));
        }
        if (after != null && !after.isBlank()) {
            where.append(" AND (i.sku,i.id) > (SELECT k.sku,k.id FROM items k WHERE k.tenant_id=? AND k.id=?)");
            args.addAll(List.of(a.tenant(), after));
        }
        return itemRows(page(select + where + " ORDER BY i.sku,i.id LIMIT ?", args, limit));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> itemRows(Map<String, Object> page) {
        ItemQuery.withoutLifecycleDetail((List<Map<String, Object>>) page.get("items"));
        return page;
    }

    private Map<String, Object> page(String sql, List<Object> args, int limit) {
        var all = new ArrayList<>(args);
        all.add(limit + 1);
        var rows = s.list(sql, all.toArray());
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        return out;
    }

    private Map<String, Object> byIds(String sql, String alias, List<String> ids, List<Object> args, String order) {
        var where = new StringBuilder();
        var all = new ArrayList<>(args);
        in(where, all, alias + ".id", ids);
        var out = new LinkedHashMap<String, Object>();
        out.put("items", s.list(sql + where + " ORDER BY " + order, all.toArray()));
        out.put("next", "");
        return out;
    }

    private static List<String> ids(String id) {
        if (id == null || id.isBlank()) return List.of();
        var ids = new LinkedHashSet<String>();
        for (var part : id.split(",")) if (!part.isBlank()) ids.add(part.strip());
        if (ids.size() > MAX_IDS)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ask for at most " + MAX_IDS + " records by id");
        return List.copyOf(ids);
    }

    private static List<String> values(String csv, Set<String> allowed, String message) {
        if (csv == null || csv.isBlank()) return List.of();
        var out = new LinkedHashSet<String>();
        for (var part : csv.split(",")) {
            if (part.isBlank()) continue;
            String value = part.strip().toUpperCase(Locale.ROOT);
            if (!allowed.contains(value)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
            out.add(value);
        }
        return List.copyOf(out);
    }

    private static void in(StringBuilder where, List<Object> args, String column, List<String> values) {
        where.append(" AND ").append(column).append(" IN (");
        where.append(String.join(",", Collections.nCopies(values.size(), "?")));
        where.append(")");
        args.addAll(values);
    }

    private static void active(StringBuilder where, List<Object> args, String column, String active) {
        if (active == null || active.isBlank()) return;
        if (!Set.of("true", "false").contains(active))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use active=true or active=false");
        where.append(" AND ").append(column).append("=?");
        args.add(Boolean.parseBoolean(active));
    }

    private static String like(String q) {
        if (q == null || q.isBlank()) return null;
        return "%" + q.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }
}
