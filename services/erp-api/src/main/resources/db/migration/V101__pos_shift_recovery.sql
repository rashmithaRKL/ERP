ALTER TABLE pos_sessions
    ADD COLUMN recovery_reason text CHECK (length(btrim(recovery_reason)) BETWEEN 5 AND 400),
    ADD COLUMN close_posting_date date,
    ADD COLUMN handover_from_session_id text,
    ADD FOREIGN KEY (tenant_id, handover_from_session_id) REFERENCES pos_sessions(tenant_id, id),
    ADD CHECK (handover_from_session_id IS DISTINCT FROM id),
    ADD CHECK (recovery_reason IS NULL OR status <> 'OPEN'),
    ADD CHECK (close_posting_date IS NULL OR status = 'CLOSED'),
    ADD CHECK (recovery_reason IS NULL OR status <> 'CLOSED' OR (close_posting_date IS NOT NULL AND close_posting_date > business_date));

CREATE INDEX pos_sessions_pending_recovery
    ON pos_sessions (tenant_id, register_id)
    WHERE status = 'REVIEW' AND recovery_reason IS NOT NULL;

CREATE OR REPLACE FUNCTION protect_pos_session() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Session % is a permanent record', OLD.number;
  END IF;
  IF OLD.status = 'CLOSED' THEN
    RAISE EXCEPTION 'Session % is closed; its record is immutable', OLD.number;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.number, NEW.register_id, NEW.cashier_id, NEW.business_date, NEW.opening_float,
      NEW.float_source, NEW.opened_at, NEW.open_entry_id, NEW.handover_from_session_id)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.number, OLD.register_id, OLD.cashier_id, OLD.business_date, OLD.opening_float,
      OLD.float_source, OLD.opened_at, OLD.open_entry_id, OLD.handover_from_session_id) THEN
    RAISE EXCEPTION 'Session % keeps its register, cashier, business date, opening float and handover', OLD.number;
  END IF;
  IF OLD.status = 'REVIEW' AND (NEW.status = 'OPEN' OR NEW.recovery_reason IS DISTINCT FROM OLD.recovery_reason) THEN
    RAISE EXCEPTION 'Session % was counted; it keeps its recovery details and cannot be reopened', OLD.number;
  END IF;
  RETURN NEW;
END $$;

-- A handover names an earlier counted shift of the same register (the foreign key keeps it in the same tenant).
CREATE FUNCTION check_pos_session_handover() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.handover_from_session_id IS NOT NULL AND NOT EXISTS (
       SELECT 1 FROM pos_sessions p
       WHERE p.tenant_id = NEW.tenant_id AND p.id = NEW.handover_from_session_id
         AND p.register_id = NEW.register_id AND p.status <> 'OPEN') THEN
    RAISE EXCEPTION 'Session % can only follow a counted shift of the same register', NEW.number;
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER pos_session_handover BEFORE INSERT OR UPDATE OF handover_from_session_id, register_id ON pos_sessions
    FOR EACH ROW EXECUTE FUNCTION check_pos_session_handover();
