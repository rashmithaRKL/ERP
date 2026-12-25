package lk.dexlanka.erp.accounting;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@code /api/state} key {@code reconciliation} (MB-27f, order 12100; ADMIN and FINANCE, FINANCE module): the daily
 * reconciliation of the latest closed day (yesterday's business date) as {@code {date, lines, flagged, balanced,
 * flagged_sections}}, or null before the workspace's first posting up to that day.
 *
 * <p>The full report is too heavy for every page load, so each workspace and company (V130: the figures are the
 * company's, so the cache is too) keeps its last result until an entry dated
 * on or before that day is posted (one indexed query tells) or {@value #MAX_AGE_MINUTES} minutes pass. The report runs
 * in its own read-only transaction: a failure leaves the key null and never the rest of the snapshot.
 */
@Component
class ReconciliationStateSections implements StateContributor {
    private static final Logger log = LoggerFactory.getLogger(ReconciliationStateSections.class);
    static final int MAX_AGE_MINUTES = 10;
    private static final int MAX_WORKSPACES = 500;

    private record Cached(LocalDate date, String fingerprint, Instant at, Map<String, Object> value) {}

    private final Store s;
    private final DailyReconciliationQuery query;
    private final TransactionTemplate own;
    private final Map<String, Cached> cache = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Cached> eldest) {
            return size() > MAX_WORKSPACES;
        }
    });

    ReconciliationStateSections(Store s, DailyReconciliationQuery query, PlatformTransactionManager transactions) {
        this.s = s;
        this.query = query;
        this.own = new TransactionTemplate(transactions);
        own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        own.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        own.setReadOnly(true);
    }

    @Override
    public List<StateSection> sections() {
        return List.of(
                StateSection.of("reconciliation", 12100, this::reconciliation).visibleToRoles("ADMIN", "FINANCE"));
    }

    private Map<String, Object> reconciliation(StateRequest r) {
        String tenant = r.actor().tenant();
        LocalDate today = Store.today();
        LocalDate day = today.minusDays(1);
        var latest = s.list(
                "SELECT created_at,id FROM journal_entries WHERE tenant_id=? AND in_company(journal_entries.company_id) AND posting_date<=?"
                        + " ORDER BY created_at DESC,id DESC LIMIT 1",
                tenant,
                day);
        if (latest.isEmpty()) return null;
        String fingerprint =
                latest.getFirst().get("created_at") + "/" + latest.getFirst().get("id");
        String key = tenant + "/" + r.actor().company();
        var cached = cache.get(key);
        if (cached != null
                && cached.date().equals(day)
                && cached.fingerprint().equals(fingerprint)
                && cached.at().isAfter(Instant.now().minus(Duration.ofMinutes(MAX_AGE_MINUTES)))) return cached.value();
        try {
            var value = own.execute(status -> query.summary(r.actor(), day, today));
            cache.put(key, new Cached(day, fingerprint, Instant.now(), value));
            return value;
        } catch (RuntimeException e) {
            log.warn("Daily reconciliation of {} for the state snapshot failed: {}", day, e.toString());
            return null;
        }
    }

    /** Forgets every cached result (tests). */
    void clear() {
        cache.clear();
    }
}
