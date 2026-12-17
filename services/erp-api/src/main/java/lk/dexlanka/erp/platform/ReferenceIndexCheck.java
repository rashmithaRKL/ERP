package lk.dexlanka.erp.platform;

import java.util.HashSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * MB-27c (V98): on every start, verifies that each unique reference index of {@link DuplicateReference#INDEXES} exists
 * and is valid, and logs an ERROR for each one that does not. V98 always creates them, but an index can still be lost
 * later (dropped by hand, a restore from an older dump, an interrupted rebuild), and then duplicate bank references
 * would be accepted without any other sign. Never stops the start: the application stays usable, the log says what to
 * recreate.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
class ReferenceIndexCheck implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(ReferenceIndexCheck.class);

    private final Store s;

    ReferenceIndexCheck(Store s) {
        this.s = s;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            report(s.db().queryForObject("SELECT current_schema()", String.class));
        } catch (DataAccessException e) {
            log.error("Could not verify the V98 unique reference indexes: {}", e.getMessage());
        }
    }

    /** Logs an ERROR for each V98 reference index missing in {@code schema}; returns how many are. */
    int report(String schema) {
        var missing = missing(schema);
        for (String index : missing)
            log.error(
                    "Unique reference index {} is missing or invalid in schema {}: duplicate bank transfer"
                            + " references and cheque numbers are not being refused. Recreate it from"
                            + " V98__truncate_guards_unique_references.sql (see docs/database/MODEL.md, V98).",
                    index,
                    schema);
        return missing.size();
    }

    /** The V98 reference indexes that are not a valid unique partial index in {@code schema}, by name. */
    List<String> missing(String schema) {
        var present = new HashSet<>(s.db().queryForList("""
                        SELECT c.relname::text
                        FROM pg_index i
                        JOIN pg_class c ON c.oid = i.indexrelid
                        JOIN pg_namespace n ON n.oid = c.relnamespace
                        WHERE n.nspname = ? AND i.indisunique AND i.indisvalid AND i.indpred IS NOT NULL""", String.class, schema));
        return DuplicateReference.INDEXES.keySet().stream()
                .filter(index -> !present.contains(index))
                .sorted()
                .toList();
    }
}
