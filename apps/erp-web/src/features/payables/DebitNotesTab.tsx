import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, money, num, text } from '../../lib/format';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { SearchBox } from '../inventory/shared';
import { useDebounced } from '../quality/shared';
import { DEBIT_NOTE_KIND_LABELS, PAYABLES, POST_ROLES, suppliersOf } from './api';
import { ApplyCreditDialog } from './ApplyCreditDialog';
import { SupplierFilter } from './shared';

/**
 * Supplier debit notes (`GET /payables/debit-notes`): price allowances posted against an invoice and goods returned to
 * the supplier (from purchasing). Rows open the invoice; finance users apply a note's open rest to other invoices.
 * New allowances are posted from the invoice drawer.
 */
export function DebitNotesTab({ onOpenInvoice }: { onOpenInvoice: (id: string) => void }) {
  const { can } = useWorkspace();
  const data = useStateData();
  const [search, setSearch] = useState('');
  const [supplierId, setSupplierId] = useState('');
  const [applying, setApplying] = useState<Row>();
  const q = useDebounced(search);
  const paged = useCursorPage([PAYABLES, 'debit-notes'], '/payables/debit-notes', { q, supplierId }, 25);
  const finance = can(...POST_ROLES);
  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search note, invoice or reason…" />
          <SupplierFilter
            suppliers={suppliersOf(data.partners, true)}
            value={supplierId}
            onChange={setSupplierId}
          />
        </div>
      </div>
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Supplier debit notes"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => {
              if (r.invoice_id) onOpenInvoice(text(r.invoice_id));
              else if (finance && num(r.open_amount) > 0) setApplying(r);
            }}
            columns={[
              {
                label: 'Debit note',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>{DEBIT_NOTE_KIND_LABELS[text(r.kind)] ?? text(r.kind)}</span>
                  </div>
                ),
              },
              {
                label: 'Supplier',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{text(r.supplier)}</span>
                    <span>
                      {r.invoice_number ? `Against ${text(r.invoice_number)}` : 'Not tied to an invoice'}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Reason',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{text(r.reason)}</span>
                    <span>
                      {date(r.note_date)}
                      {r.supplier_reference ? ` · supplier no. ${text(r.supplier_reference)}` : ''}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Total / open',
                render: (r) => (
                  <div className="cell-stack pay-right">
                    <span className="acc-amount">{money(r.total_amount)}</span>
                    <span className="acc-amount">
                      {num(r.open_amount) > 0 ? `${money(r.open_amount)} to apply` : 'applied'}
                    </span>
                  </div>
                ),
              },
              {
                label: '',
                render: (r) =>
                  finance && num(r.open_amount) > 0 ? (
                    <button
                      className="button secondary small"
                      onClick={(e) => {
                        e.stopPropagation();
                        setApplying(r);
                      }}
                    >
                      Apply
                    </button>
                  ) : null,
              },
            ]}
          />
        ) : (
          <Empty
            title={q || supplierId ? 'No debit note matches these filters' : 'No debit notes yet'}
            body="Post a price allowance from an invoice, or return released goods to the supplier in Purchasing."
          />
        )}
        <PageFooter paged={paged} label="debit notes" />
      </PageState>
      <AnimatePresence>
        {applying && (
          <ApplyCreditDialog
            key="apply"
            credit={{
              kind: 'note',
              id: applying.id,
              number: text(applying.number),
              supplierId: text(applying.supplier_id),
              supplier: text(applying.supplier),
              open: applying.open_amount,
            }}
            onClose={() => setApplying(undefined)}
          />
        )}
      </AnimatePresence>
    </>
  );
}
