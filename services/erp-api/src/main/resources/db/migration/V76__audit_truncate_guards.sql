-- UPDATE and DELETE already use the immutable-history trigger. TRUNCATE needs a statement trigger.
CREATE TRIGGER audit_truncate_guard BEFORE TRUNCATE ON audit_events
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

CREATE TRIGGER security_events_truncate_guard BEFORE TRUNCATE ON security_events
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
