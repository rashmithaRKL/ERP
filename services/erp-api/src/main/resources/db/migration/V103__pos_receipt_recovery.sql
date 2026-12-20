-- MB-10e (V103): POS receipt recovery. The print status of a sale's original receipt, so a printer failure (an offline
-- printer, a cancelled browser print dialog, a tab closed after the sale posted) leaves the sale posted exactly once
-- and the till recovers the unprinted receipt after a reload or on another device. Printing never changes the sale.
--
-- receipt_status: PENDING (posted, the original not confirmed yet), PRINTED (the cashier confirmed it printed) or
-- NOT_PRINTED (closed without a receipt). NULL for sales posted before V103: not tracked, they print copies only. New
-- sales start PENDING (column default).
-- print_attempts: how many times the original was sent to the printer; from the second attempt the receipt prints
-- REPRINT, so a first attempt that printed after all and its retry never look like two sales.
-- receipt_resolved_at / receipt_resolved_by: when and by whom it became PRINTED or NOT_PRINTED.
ALTER TABLE pos_sales
    ADD COLUMN receipt_status text
        CONSTRAINT pos_sales_receipt_status_check CHECK (receipt_status IN ('PENDING', 'PRINTED', 'NOT_PRINTED')),
    ADD COLUMN print_attempts integer NOT NULL DEFAULT 0
        CONSTRAINT pos_sales_print_attempts_check CHECK (print_attempts >= 0),
    ADD COLUMN receipt_resolved_at timestamptz,
    ADD COLUMN receipt_resolved_by text,
    ADD CONSTRAINT pos_sales_receipt_resolver_fk
        FOREIGN KEY (tenant_id, receipt_resolved_by) REFERENCES users(tenant_id, id),
    ADD CONSTRAINT pos_sales_receipt_resolved_check
        CHECK ((COALESCE(receipt_status, 'UNTRACKED') IN ('PRINTED', 'NOT_PRINTED')) = (receipt_resolved_at IS NOT NULL)),
    ADD CONSTRAINT pos_sales_receipt_resolved_by_check
        CHECK ((receipt_resolved_at IS NULL) = (receipt_resolved_by IS NULL)),
    ADD CONSTRAINT pos_sales_receipt_printed_check
        CHECK (COALESCE(receipt_status, 'UNTRACKED') <> 'PRINTED' OR print_attempts >= 1),
    ADD CONSTRAINT pos_sales_receipt_untracked_check
        CHECK (receipt_status IS NOT NULL OR print_attempts = 0);
-- Existing sales stay NULL (added without a default); every sale posted from now on starts PENDING.
ALTER TABLE pos_sales ALTER COLUMN receipt_status SET DEFAULT 'PENDING';

-- The till's recovery: the latest unprinted receipt of a session.
CREATE INDEX pos_sales_unprinted ON pos_sales(tenant_id, session_id, receipt_no) WHERE receipt_status = 'PENDING';

-- A completed sale changes only by becoming VOIDED (a post-void), by counting a reprint (V84) or, from V103, by its
-- original receipt's print status: PENDING to PRINTED or NOT_PRINTED once, attempts counted upward while PENDING.
CREATE OR REPLACE FUNCTION protect_pos_sale() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'INSERT' THEN
    IF NEW.receipt_status IS DISTINCT FROM 'PENDING' OR NEW.print_attempts <> 0 THEN
      RAISE EXCEPTION 'Receipt % must start pending with no print attempts', NEW.number;
    END IF;
    RETURN NEW;
  END IF;
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'Receipt % is a permanent record; return or post-void it instead', OLD.number;
  END IF;
  IF OLD.status = 'VOIDED' AND NEW.status <> 'VOIDED' THEN
    RAISE EXCEPTION 'Receipt % is voided', OLD.number;
  END IF;
  IF (NEW.id, NEW.tenant_id, NEW.register_id, NEW.session_id, NEW.receipt_no, NEW.number, NEW.business_date,
      NEW.customer_id, NEW.customer_name, NEW.prices_include_tax, NEW.line_count, NEW.subtotal, NEW.discount_total,
      NEW.net_amount, NEW.tax_amount, NEW.total_amount, NEW.tendered_amount, NEW.change_amount, NEW.cost_amount,
      NEW.entry_id, NEW.invoice_id, NEW.parked_id, NEW.exchange_return_id, NEW.cashier_id, NEW.completed_at)
     IS DISTINCT FROM
     (OLD.id, OLD.tenant_id, OLD.register_id, OLD.session_id, OLD.receipt_no, OLD.number, OLD.business_date,
      OLD.customer_id, OLD.customer_name, OLD.prices_include_tax, OLD.line_count, OLD.subtotal, OLD.discount_total,
      OLD.net_amount, OLD.tax_amount, OLD.total_amount, OLD.tendered_amount, OLD.change_amount, OLD.cost_amount,
      OLD.entry_id, OLD.invoice_id, OLD.parked_id, OLD.exchange_return_id, OLD.cashier_id, OLD.completed_at)
     OR NEW.print_count < OLD.print_count THEN
    RAISE EXCEPTION 'Receipt % is completed; return or post-void it instead of changing it', OLD.number;
  END IF;
  IF NEW.status = OLD.status AND (NEW.voided_by, NEW.voided_at, NEW.void_reason, NEW.void_return_id)
     IS DISTINCT FROM (OLD.voided_by, OLD.voided_at, OLD.void_reason, OLD.void_return_id) THEN
    RAISE EXCEPTION 'Receipt % only records void details when voided', OLD.number;
  END IF;
  IF NEW.status = 'VOIDED' AND (NEW.receipt_status, NEW.print_attempts)
     IS DISTINCT FROM (OLD.receipt_status, OLD.print_attempts) THEN
    RAISE EXCEPTION 'Receipt % is voided; only copies may be printed', OLD.number;
  END IF;
  IF NEW.receipt_status IS DISTINCT FROM OLD.receipt_status
     AND NOT (OLD.receipt_status IS NOT DISTINCT FROM 'PENDING' AND NEW.receipt_status IS NOT NULL
              AND NEW.receipt_status IN ('PRINTED', 'NOT_PRINTED')) THEN
    RAISE EXCEPTION 'Receipt % keeps its print status: an original receipt is printed or closed once', OLD.number;
  END IF;
  IF NEW.print_attempts <> OLD.print_attempts AND
     (NEW.print_attempts <> OLD.print_attempts + 1 OR OLD.receipt_status IS DISTINCT FROM 'PENDING'
      OR NEW.receipt_status IS DISTINCT FROM 'PENDING') THEN
    RAISE EXCEPTION 'Receipt % counts print attempts upward, and only until its original is printed or closed',
      OLD.number;
  END IF;
  IF OLD.receipt_resolved_at IS NOT NULL
     AND (NEW.receipt_resolved_at, NEW.receipt_resolved_by)
         IS DISTINCT FROM (OLD.receipt_resolved_at, OLD.receipt_resolved_by) THEN
    RAISE EXCEPTION 'Receipt % keeps when and by whom its original was printed or closed', OLD.number;
  END IF;
  RETURN NEW;
END $$;

-- V84's pos_sale_guard already covers updates and deletes. Only pre-upgrade rows may have a NULL print status.
CREATE TRIGGER pos_sale_receipt_start BEFORE INSERT ON pos_sales
  FOR EACH ROW EXECUTE FUNCTION protect_pos_sale();
