-- V102 (MB-27h): backdating approval window.
--
-- A posting dated before the workspace's window start (today in Asia/Colombo minus window_days) needs an approval by a
-- FINANCE user or an administrator other than the person asking for the posting. The period and fiscal-year locks keep
-- refusing closed dates first. A workspace without a settings row, or with enabled = false, behaves as before V102.
--
-- 1. backdating_settings: one row per workspace (no row = off).
-- 2. backdating_approvals: requests (REQUESTED -> APPROVED/REJECTED/CANCELLED, APPROVED -> USED/CANCELLED) and the
--    record of a backdated posting covered by its document's own independent approval (inserted USED). Never deleted,
--    never edited; a USED row is stamped with the transaction that used it (used_txid, set by the database).
-- 3. journal_entries_window_approval: the database refuses an entry dated before the window start unless the same
--    transaction marked a matching approval USED and authorized that journal reference. Closing entries (V79)
--    and their reversals are exempt.
-- Additive: older code never reads these tables.

-- ------------------------------------------------------------------ settings
CREATE TABLE backdating_settings (
  tenant_id text PRIMARY KEY REFERENCES tenants(id),
  enabled boolean NOT NULL,
  window_days integer NOT NULL CHECK (window_days BETWEEN 0 AND 366),
  updated_by text,
  updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);

-- ------------------------------------------------------------------ requests and approvals
CREATE TABLE backdating_approvals (
  id text PRIMARY KEY,
  tenant_id text NOT NULL REFERENCES tenants(id),
  document_type text NOT NULL CHECK (document_type IN (
    'MANUAL_JOURNAL', 'JOURNAL_REVERSAL', 'CUSTOMER_INVOICE', 'CUSTOMER_CREDIT_NOTE', 'CUSTOMER_RECEIPT',
    'RECEIPT_ALLOCATION', 'RECEIPT_REVERSAL', 'CUSTOMER_REFUND', 'REFUND_REVERSAL', 'CUSTOMER_WRITE_OFF',
    'CUSTOMER_WRITE_OFF_BATCH', 'SUPPLIER_WRITE_OFF_BATCH', 'WRITE_OFF_REVERSAL', 'SUPPLIER_PAYMENT', 'SUPPLIER_WRITE_OFF', 'SUPPLIER_REFUND', 'POS_SESSION_CLOSE')),
  subject_id text CHECK (subject_id IS NULL OR length(subject_id) BETWEEN 1 AND 80),
  subject_label text CHECK (subject_label IS NULL OR length(subject_label) <= 200),
  posting_date date NOT NULL,
  window_start date NOT NULL,
  window_days integer NOT NULL CHECK (window_days BETWEEN 0 AND 366),
  reason text NOT NULL CHECK (length(btrim(reason)) BETWEEN 5 AND 400),
  source text NOT NULL CHECK (source IN ('REQUEST', 'DOCUMENT_APPROVAL')),
  status text NOT NULL CHECK (status IN ('REQUESTED', 'APPROVED', 'REJECTED', 'USED', 'CANCELLED')),
  requested_by text NOT NULL,
  requested_at timestamptz NOT NULL DEFAULT now(),
  approved_by text,
  approved_at timestamptz,
  rejected_by text,
  rejected_at timestamptz,
  rejected_reason text CHECK (rejected_reason IS NULL OR length(btrim(rejected_reason)) BETWEEN 5 AND 400),
  used_by text,
  used_at timestamptz,
  used_reference text CHECK (used_reference IS NULL OR length(used_reference) BETWEEN 1 AND 200),
  used_txid bigint,
  cancelled_at timestamptz,
  UNIQUE (tenant_id, id),
  FOREIGN KEY (tenant_id, requested_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, approved_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, rejected_by) REFERENCES users(tenant_id, id),
  FOREIGN KEY (tenant_id, used_by) REFERENCES users(tenant_id, id),
  CHECK (posting_date < window_start),
  CHECK (document_type NOT IN ('CUSTOMER_WRITE_OFF_BATCH','SUPPLIER_WRITE_OFF_BATCH') OR subject_id IS NULL),
  -- Independent approval: never by the requester, an administrator included.
  CHECK (approved_by IS NULL OR approved_by <> requested_by),
  CHECK (rejected_by IS NULL OR rejected_by <> requested_by),
  CHECK ((approved_by IS NULL) = (approved_at IS NULL)),
  CHECK ((rejected_by IS NULL) = (rejected_at IS NULL)),
  CHECK (status <> 'REQUESTED' OR (approved_by IS NULL AND rejected_by IS NULL AND used_by IS NULL)),
  CHECK (status NOT IN ('APPROVED', 'USED') OR approved_by IS NOT NULL),
  CHECK ((status = 'REJECTED') = (rejected_by IS NOT NULL AND rejected_reason IS NOT NULL)),
  CHECK ((status = 'USED') = (used_by IS NOT NULL AND used_at IS NOT NULL AND used_reference IS NOT NULL
                              AND used_txid IS NOT NULL)),
  CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL)),
  CHECK (status = 'USED' OR (used_by IS NULL AND used_at IS NULL AND used_reference IS NULL AND used_txid IS NULL)),
  CHECK (status = 'REJECTED' OR (rejected_by IS NULL AND rejected_reason IS NULL)),
  CHECK (status <> 'REJECTED' OR approved_by IS NULL),
  CHECK (source <> 'REQUEST' OR used_by IS NULL OR used_by = requested_by),
  CHECK (source = 'REQUEST' OR (status = 'USED' AND used_by = approved_by AND subject_id IS NOT NULL
      AND document_type IN ('MANUAL_JOURNAL','CUSTOMER_WRITE_OFF','SUPPLIER_PAYMENT','SUPPLIER_WRITE_OFF')))
);
-- One open request per requester, document type, subject and date.
CREATE UNIQUE INDEX backdating_approvals_open ON backdating_approvals
  (tenant_id, requested_by, document_type, COALESCE(subject_id, ''), posting_date)
  WHERE source = 'REQUEST' AND status IN ('REQUESTED', 'APPROVED');
CREATE INDEX backdating_approvals_tenant_requested ON backdating_approvals(tenant_id, requested_at DESC, id DESC);
CREATE INDEX backdating_approvals_tenant_status ON backdating_approvals(tenant_id, status, requested_at);
CREATE INDEX backdating_approvals_used_tx ON backdating_approvals(tenant_id, posting_date, used_txid)
  WHERE status = 'USED';

-- Inserted either as a REQUEST (REQUESTED) or as the USED record of a document's own independent approval; a row is
-- stamped with the transaction that uses it.
CREATE FUNCTION backdating_approval_insert() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.source = 'REQUEST' AND NEW.status <> 'REQUESTED' THEN
    RAISE EXCEPTION 'A backdating request starts as requested';
  END IF;
  IF NEW.status = 'USED' THEN
    IF NOT EXISTS (SELECT 1 FROM users WHERE tenant_id=NEW.tenant_id AND id=NEW.approved_by
                   AND active AND role IN ('ADMIN','FINANCE')) THEN
      RAISE EXCEPTION 'Backdating needs an independent finance or administrator approval';
    END IF;
    NEW.used_txid := txid_current();
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER backdating_approval_insert BEFORE INSERT ON backdating_approvals
  FOR EACH ROW EXECUTE FUNCTION backdating_approval_insert();

-- Never deleted. REQUESTED -> APPROVED, REJECTED or CANCELLED; APPROVED -> USED or CANCELLED; USED, REJECTED and
-- CANCELLED are final; what was requested and who approved it never change.
CREATE FUNCTION protect_backdating_approval() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Backdating requests are permanent and cannot be deleted';
  END IF;
  IF OLD.status IN ('USED', 'REJECTED', 'CANCELLED') THEN
    RAISE EXCEPTION 'This backdating request is final; its history is immutable';
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.document_type, NEW.subject_id, NEW.subject_label, NEW.posting_date, NEW.window_start,
      NEW.window_days, NEW.reason, NEW.source, NEW.requested_by, NEW.requested_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.document_type, OLD.subject_id, OLD.subject_label, OLD.posting_date, OLD.window_start,
      OLD.window_days, OLD.reason, OLD.source, OLD.requested_by, OLD.requested_at) THEN
    RAISE EXCEPTION 'A backdating request cannot be edited';
  END IF;
  IF NOT ((OLD.status = 'REQUESTED' AND NEW.status IN ('APPROVED', 'REJECTED', 'CANCELLED'))
          OR (OLD.status = 'APPROVED' AND NEW.status IN ('USED', 'CANCELLED'))) THEN
    RAISE EXCEPTION 'A backdating request cannot move from % to %', OLD.status, NEW.status;
  END IF;
  IF NEW.status IN ('APPROVED','REJECTED') AND NOT EXISTS (
      SELECT 1 FROM users WHERE tenant_id=NEW.tenant_id AND id=COALESCE(NEW.approved_by,NEW.rejected_by)
        AND active AND role IN ('ADMIN','FINANCE')) THEN
    RAISE EXCEPTION 'Backdating needs an independent finance or administrator approval';
  END IF;
  IF NEW.status <> 'APPROVED' AND (NEW.approved_by, NEW.approved_at) IS DISTINCT FROM (OLD.approved_by, OLD.approved_at) THEN
    RAISE EXCEPTION 'The approval of a backdating request cannot change';
  END IF;
  IF NEW.status = 'USED' THEN
    NEW.used_txid := txid_current();
  ELSE
    NEW.used_txid := NULL;
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER backdating_approval_guard BEFORE UPDATE OR DELETE ON backdating_approvals
  FOR EACH ROW EXECUTE FUNCTION protect_backdating_approval();

CREATE TRIGGER backdating_approvals_truncate_guard BEFORE TRUNCATE ON backdating_approvals
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER backdating_settings_truncate_guard BEFORE TRUNCATE ON backdating_settings
  FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ the database last line on journal entries
-- Named to fire after journal_entries_open_period (BEFORE triggers fire in name order), so a closed period keeps its
-- own message. now() is the transaction start, never later than the application's clock: the database is at most as
-- strict as the application's own check and never refuses what the application allowed.
CREATE FUNCTION journal_entry_backdating_window() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_days integer;
  v_start date;
BEGIN
  SELECT window_days INTO v_days FROM backdating_settings WHERE tenant_id = NEW.tenant_id AND enabled;
  IF NOT FOUND OR NEW.source = 'CLOSING' THEN
    RETURN NEW;
  END IF;
  v_start := (now() AT TIME ZONE 'Asia/Colombo')::date - v_days;
  IF NEW.posting_date >= v_start THEN
    RETURN NEW;
  END IF;
  IF NEW.source = 'REVERSAL' AND EXISTS (
       SELECT 1 FROM journal_entries e
       WHERE e.tenant_id = NEW.tenant_id AND e.id = NEW.reverses_entry_id AND e.source = 'CLOSING') THEN
    RETURN NEW;
  END IF;
  -- A transaction can contain several commands. A USED row alone must never authorize the rest of them.
  -- A bulk command names each of its submitted write-offs before inserting the corresponding journal.
  IF NEW.reference = current_setting('erp.backdating_reference', true) AND EXISTS (
      SELECT 1 FROM backdating_approvals b JOIN users u ON u.tenant_id=b.tenant_id AND u.id=b.used_by
      WHERE b.tenant_id=NEW.tenant_id AND b.id=current_setting('erp.backdating_id', true)
        AND b.status='USED' AND b.posting_date=NEW.posting_date AND b.used_txid=txid_current()
        AND u.name=NEW.actor
        AND NEW.source=CASE b.document_type WHEN 'MANUAL_JOURNAL' THEN 'MANUAL'
                          WHEN 'JOURNAL_REVERSAL' THEN 'REVERSAL' ELSE 'SYSTEM' END
        AND (b.document_type<>'JOURNAL_REVERSAL' OR b.subject_id IS NULL OR b.subject_id=NEW.reverses_entry_id)
        AND ((b.document_type NOT IN ('CUSTOMER_WRITE_OFF_BATCH','SUPPLIER_WRITE_OFF_BATCH') AND b.used_reference=NEW.reference)
          OR (b.document_type='CUSTOMER_WRITE_OFF_BATCH' AND b.subject_id IS NULL AND EXISTS (
              SELECT 1 FROM customer_write_offs w WHERE w.tenant_id=b.tenant_id AND w.number=NEW.reference
                AND w.batch_id=b.used_reference AND w.write_off_date=b.posting_date
                AND w.status='SUBMITTED' AND w.submitted_by=b.used_by AND NOT w.approval_required))
          OR (b.document_type='SUPPLIER_WRITE_OFF_BATCH' AND b.subject_id IS NULL AND b.used_reference='SWO-BULK'
              AND EXISTS (SELECT 1 FROM supplier_write_offs w WHERE w.tenant_id=b.tenant_id AND w.number=NEW.reference
                AND w.bulk_limit IS NOT NULL AND w.write_off_date=b.posting_date
                AND w.status='SUBMITTED' AND w.submitted_by=b.used_by AND NOT w.approval_required)))) THEN
    PERFORM set_config('erp.backdating_id', '', true);
    PERFORM set_config('erp.backdating_reference', '', true);
    RETURN NEW;
  END IF;
  RAISE EXCEPTION 'A posting dated % is before the backdating window that starts on %; it needs an approved backdating request',
    NEW.posting_date, v_start;
END $$;
CREATE TRIGGER journal_entries_window_approval BEFORE INSERT ON journal_entries
  FOR EACH ROW EXECUTE FUNCTION journal_entry_backdating_window();
