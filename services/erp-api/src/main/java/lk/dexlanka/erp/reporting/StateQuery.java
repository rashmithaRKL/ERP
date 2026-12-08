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
            if (!keys.add(section.key()))
                throw new IllegalStateException("Duplicate /api/state section key: " + section.key());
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
        for (var section : sections) {
            // EP-1a: the central read table decides first; a section without a rule is omitted for every role.
            if (!ReadAccess.stateAllows(a.role(), section.key())) {
                if (ReadAccess.STATE_PLACEHOLDERS.contains(section.key())) data.put(section.key(), List.of());
                continue;
            }
            if (!section.isVisibleTo(a)) continue;
            String module = modules.stateModule(section.key());
            if (module == null || entitlement.includes(module)) {
                data.put(section.key(), section.loader().apply(request));
            } else if ("sales".equals(section.key()) || "purchases".equals(section.key())) {
                // Shared pages expect these two arrays even when the workspace has no sales or procurement data.
                data.put(section.key(), List.of());
            }
        }
        return data;
    }
}
