-- V98 (MB-27a, MB-27c): TRUNCATE guards on posted financial and stock tables, and unique external references.

-- ------------------------------------------------------------------ MB-27a TRUNCATE guards
-- Row triggers (V1 reject_history_mutation() and the per-table posted-state guards) refuse UPDATE and DELETE of posted
-- rows, but TRUNCATE fires no row trigger. Same statement trigger and function as V85 (audit and sign-in events), so a
-- TRUNCATE fails with "Posted history is immutable; use a compensating transaction". With CASCADE PostgreSQL fires the
-- trigger of every table it would empty, so truncating a parent (tenants, lots, partners...) is refused as well.
-- Test cleanup deletes rows under session_replication_role = replica and never truncates; replica mode skips these
-- triggers exactly as it skips the row guards.

-- General ledger
CREATE TRIGGER journal_entries_truncate_guard BEFORE TRUNCATE ON journal_entries
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER journal_lines_truncate_guard BEFORE TRUNCATE ON journal_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER manual_journals_truncate_guard BEFORE TRUNCATE ON manual_journals
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER manual_journal_lines_truncate_guard BEFORE TRUNCATE ON manual_journal_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- Period close and year end: emptying these would reopen closed periods and years.
CREATE TRIGGER financial_periods_truncate_guard BEFORE TRUNCATE ON financial_periods
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER period_closings_truncate_guard BEFORE TRUNCATE ON period_closings
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER period_close_signoffs_truncate_guard BEFORE TRUNCATE ON period_close_signoffs
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER period_close_overrides_truncate_guard BEFORE TRUNCATE ON period_close_overrides
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER fiscal_years_truncate_guard BEFORE TRUNCATE ON fiscal_years
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER fiscal_year_closings_truncate_guard BEFORE TRUNCATE ON fiscal_year_closings
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER fiscal_year_closing_lines_truncate_guard BEFORE TRUNCATE ON fiscal_year_closing_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- Tax register and withholding certificates
CREATE TRIGGER tax_lines_truncate_guard BEFORE TRUNCATE ON tax_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER wht_certificates_truncate_guard BEFORE TRUNCATE ON wht_certificates
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- Stock ledger, the balances its trigger maintains, and the documents that post stock movements
CREATE TRIGGER stock_ledger_truncate_guard BEFORE TRUNCATE ON stock_ledger
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER stock_balances_truncate_guard BEFORE TRUNCATE ON stock_balances
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER stock_adjustments_truncate_guard BEFORE TRUNCATE ON stock_adjustments
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER stock_adjustment_lines_truncate_guard BEFORE TRUNCATE ON stock_adjustment_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER stock_transfers_truncate_guard BEFORE TRUNCATE ON stock_transfers
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER stock_transfer_lines_truncate_guard BEFORE TRUNCATE ON stock_transfer_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER stock_counts_truncate_guard BEFORE TRUNCATE ON stock_counts
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER stock_count_lines_truncate_guard BEFORE TRUNCATE ON stock_count_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER maintenance_part_movements_truncate_guard BEFORE TRUNCATE ON maintenance_part_movements
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER rework_materials_truncate_guard BEFORE TRUNCATE ON rework_materials
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- Receivables
CREATE TRIGGER customer_returns_truncate_guard BEFORE TRUNCATE ON customer_returns
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER customer_invoices_truncate_guard BEFORE TRUNCATE ON customer_invoices
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER customer_invoice_lines_truncate_guard BEFORE TRUNCATE ON customer_invoice_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER customer_credit_notes_truncate_guard BEFORE TRUNCATE ON customer_credit_notes
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER customer_credit_note_lines_truncate_guard BEFORE TRUNCATE ON customer_credit_note_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER customer_receipts_truncate_guard BEFORE TRUNCATE ON customer_receipts
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER customer_receipt_allocations_truncate_guard BEFORE TRUNCATE ON customer_receipt_allocations
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER customer_refunds_truncate_guard BEFORE TRUNCATE ON customer_refunds
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER customer_write_offs_truncate_guard BEFORE TRUNCATE ON customer_write_offs
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- Payables
CREATE TRIGGER supplier_returns_truncate_guard BEFORE TRUNCATE ON supplier_returns
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER supplier_invoices_truncate_guard BEFORE TRUNCATE ON supplier_invoices
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER supplier_invoice_lines_truncate_guard BEFORE TRUNCATE ON supplier_invoice_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER supplier_invoice_expense_lines_truncate_guard BEFORE TRUNCATE ON supplier_invoice_expense_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER supplier_debit_notes_truncate_guard BEFORE TRUNCATE ON supplier_debit_notes
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER supplier_payments_truncate_guard BEFORE TRUNCATE ON supplier_payments
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER supplier_payment_lines_truncate_guard BEFORE TRUNCATE ON supplier_payment_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER payable_allocations_truncate_guard BEFORE TRUNCATE ON payable_allocations
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER payment_runs_truncate_guard BEFORE TRUNCATE ON payment_runs
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER supplier_refunds_truncate_guard BEFORE TRUNCATE ON supplier_refunds
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER supplier_write_offs_truncate_guard BEFORE TRUNCATE ON supplier_write_offs
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- Bank reconciliation
CREATE TRIGGER bank_statement_lines_truncate_guard BEFORE TRUNCATE ON bank_statement_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER bank_matches_truncate_guard BEFORE TRUNCATE ON bank_matches
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER bank_match_ledger_lines_truncate_guard BEFORE TRUNCATE ON bank_match_ledger_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER bank_reconciliations_truncate_guard BEFORE TRUNCATE ON bank_reconciliations
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER bank_reconciliation_items_truncate_guard BEFORE TRUNCATE ON bank_reconciliation_items
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- Point of sale: sessions and cash, sales and tenders, returns and refunds, and the void and override evidence
CREATE TRIGGER pos_sessions_truncate_guard BEFORE TRUNCATE ON pos_sessions
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_session_counts_truncate_guard BEFORE TRUNCATE ON pos_session_counts
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_cash_movements_truncate_guard BEFORE TRUNCATE ON pos_cash_movements
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_sales_truncate_guard BEFORE TRUNCATE ON pos_sales
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_sale_lines_truncate_guard BEFORE TRUNCATE ON pos_sale_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_sale_line_lots_truncate_guard BEFORE TRUNCATE ON pos_sale_line_lots
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_sale_tenders_truncate_guard BEFORE TRUNCATE ON pos_sale_tenders
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_returns_truncate_guard BEFORE TRUNCATE ON pos_returns
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_return_lines_truncate_guard BEFORE TRUNCATE ON pos_return_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_return_lots_truncate_guard BEFORE TRUNCATE ON pos_return_lots
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_refunds_truncate_guard BEFORE TRUNCATE ON pos_refunds
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_void_events_truncate_guard BEFORE TRUNCATE ON pos_void_events
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();
CREATE TRIGGER pos_overrides_truncate_guard BEFORE TRUNCATE ON pos_overrides
    FOR EACH STATEMENT EXECUTE FUNCTION reject_history_mutation();

-- ------------------------------------------------------------------ MB-27c unique external references
-- A reference that identifies money moving through a bank must not be recorded twice in a workspace. The key is the
-- trimmed, upper-cased reference; blank and NULL references are not indexed. Scope per document:
--   * a bank transfer reference is unique per receiving or paying account (settlement account / POS tender account);
--   * a cheque we receive is unique per drawer (the customer or the supplier refunding us); a cheque we write is
--     unique per paying account, like our transfers;
--   * reversed and cancelled documents leave the index, so a bounced cheque can be presented again and a reversed
--     payment issued again; a POS bank tender leaves it once fully refunded (a post-void refunds every tender);
--   * CASH, CARD and OTHER are not indexed: card slip references are terminal and batch numbers and approval codes are
--     issuer codes, neither unique; cash and other references are receipt-book numbers or free text (the POS writes
--     pickup and return numbers there). Supplier payments created by a payment run share the run number as their
--     default reference and are not indexed either.
-- Existing data is never changed. An index whose key already repeats in this database is not created; the migration
-- logs a WARNING naming it and the services keep running without it (follow-up in docs/database/MODEL.md, V98).
DO $$
DECLARE
    spec record;
    repeats bigint;
BEGIN
    FOR spec IN
        SELECT * FROM (VALUES
            ('customer_receipts_transfer_reference_once', 'customer_receipts',
             'tenant_id, settlement_account, upper(btrim(reference))',
             $p$status = 'POSTED' AND method = 'BANK_TRANSFER' AND btrim(reference) <> ''$p$),
            ('customer_receipts_cheque_once', 'customer_receipts',
             'tenant_id, customer_id, upper(btrim(reference))',
             $p$status = 'POSTED' AND method = 'CHEQUE' AND btrim(reference) <> ''$p$),
            ('customer_refunds_reference_once', 'customer_refunds',
             'tenant_id, settlement_account, method, upper(btrim(reference))',
             $p$status = 'POSTED' AND method IN ('BANK_TRANSFER', 'CHEQUE') AND btrim(reference) <> ''$p$),
            ('supplier_payments_reference_once', 'supplier_payments',
             'tenant_id, settlement_account, method, upper(btrim(reference))',
             $p$status IN ('DRAFT', 'SUBMITTED', 'POSTED') AND run_id IS NULL AND method IN ('BANK_TRANSFER', 'CHEQUE')
                AND btrim(reference) <> ''$p$),
            ('supplier_refunds_transfer_reference_once', 'supplier_refunds',
             'tenant_id, settlement_account, upper(btrim(reference))',
             $p$status = 'POSTED' AND method = 'BANK_TRANSFER' AND btrim(reference) <> ''$p$),
            ('supplier_refunds_cheque_once', 'supplier_refunds',
             'tenant_id, supplier_id, upper(btrim(reference))',
             $p$status = 'POSTED' AND method = 'CHEQUE' AND btrim(reference) <> ''$p$),
            ('pos_sale_tenders_bank_reference_once', 'pos_sale_tenders',
             'tenant_id, account, upper(btrim(reference))',
             $p$type = 'BANK' AND refunded_amount < amount AND btrim(reference) <> ''$p$)
        ) AS v(index_name, table_name, key_columns, predicate)
    LOOP
        EXECUTE format('SELECT count(*) FROM (SELECT 1 FROM %I WHERE %s GROUP BY %s HAVING count(*) > 1) repeated',
                       spec.table_name, spec.predicate, spec.key_columns)
            INTO repeats;
        IF repeats = 0 THEN
            EXECUTE format('CREATE UNIQUE INDEX %I ON %I (%s) WHERE %s',
                           spec.index_name, spec.table_name, spec.key_columns, spec.predicate);
        ELSE
            RAISE WARNING 'V98: unique index % on % was not created: % reference value(s) already repeat. Existing rows were left unchanged; see docs/database/MODEL.md (V98) for the follow-up.',
                spec.index_name, spec.table_name, repeats;
        END IF;
    END LOOP;
END $$;
