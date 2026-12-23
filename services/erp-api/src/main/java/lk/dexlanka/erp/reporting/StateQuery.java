package lk.dexlanka.erp.reporting;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.ModuleCatalog;
import lk.dexlanka.erp.platform.ReadAccess;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The {@code GET /api/state} workspace snapshot: every {@link StateSection} of every {@link StateContributor}, in
 * ascending {@link StateSection#order()}, read from one repeatable-read snapshot. EP-1a: a section reaches a role only
 * when {@link ReadAccess#STATE} lists it for that role (and the section's own {@code visibleToRoles} allows it);
 * cost, value and price fields are then removed per role by {@code FieldAccessAdvice}.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class StateQuery {
    /**
     * EP-1e: the key of the map, after every section, that tells for each capped list section the caller received
     * whether it was cut at its cap ({@link StateSection#cap()}).
     */
    public static final String TRUNCATED = "truncated";

    /**
     * Sections of optional modules that the web app types as required arrays (V42: sales and purchases; V113 adds the
     * sections of Inventory and Manufacturing): omitted modules answer an empty array instead of no key.
     */
    static final Set<String> MODULE_PLACEHOLDERS = Set.of(
            "sales", "purchases", "orders", "machines", "boms", "bomLines", "mrp", "trend", "lots", "inspections");

    private final List<StateSection> sections;

    private final ModuleCatalog modules;
    private final Entitlements entitlements;

    StateQuery(List<StateContributor> contributors, ModuleCatalog modules, Entitlements entitlements) {
        this.modules = modules;
        this.entitlements = entitlements;
        var all = new ArrayList<StateSection>();
        for (var contributor : contributors) all.addAll(contributor.sections());
        all.sort(Comparator.comparingInt(StateSection::order).thenComparing(StateSection::key));
        var keys = new HashSet<String>();
        for (var section : all) {
            if (!keys.add(section.key()) || TRUNCATED.equals(section.key()))
                throw new IllegalStateException("Duplicate or reserved /api/state section key: " + section.key());
        }
        this.sections = List.copyOf(all);
    }

    /** Every section key, in snapshot order (the EP-1a deny-by-default test checks each has a read rule). */
    public List<String> keys() {
        return sections.stream().map(StateSection::key).toList();
    }

    public Map<String, Object> state(Actor a, int days) {
        Store.require(Set.of(7, 14, 30, 90).contains(days), "Choose a supported reporting period");
        var request = new StateRequest(a, days);
        var data = new LinkedHashMap<String, Object>();
        var entitlement = entitlements.of(a.tenant());
        var truncated = new LinkedHashMap<String, Boolean>();
        for (var section : sections) {
            // EP-1a: the central read table decides first; a section without a rule is omitted for every role.
            if (!ReadAccess.stateAllows(a.role(), section.key())) {
                if (ReadAccess.STATE_PLACEHOLDERS.contains(section.key())) data.put(section.key(), List.of());
                continue;
            }
            if (!section.isVisibleTo(a)) continue;
            String module = modules.stateModule(section.key());
            if (module == null || entitlement.includes(module)) {
                Object value = section.loader().apply(request);
                if (section.cap() > 0 && value instanceof List<?> rows) {
                    boolean cut = rows.size() > section.cap();
                    truncated.put(section.key(), cut);
                    if (cut) value = List.copyOf(rows.subList(0, section.cap()));
                }
                data.put(section.key(), value);
            } else if (MODULE_PLACEHOLDERS.contains(section.key())) {
                // Shared pages type these as required arrays: a workspace without the module gets an empty one.
                data.put(section.key(), List.of());
            }
        }
        // EP-1e: one flag per capped list section the caller received (true = more rows exist than the list holds).
        data.put(TRUNCATED, truncated);
        return data;
    }
}
