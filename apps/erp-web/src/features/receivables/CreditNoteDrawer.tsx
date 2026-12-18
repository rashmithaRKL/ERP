import { useQuery } from '@tanstack/react-query';
import { Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import { date, fmt, money, num, text } from '../../lib/format';
import { dateTime, QueryState } from '../inventory/shared';
import { Facts } from '../quality/shared';
import { SnapshotNote } from '../documents/SnapshotNote';
import { withSnapshotLines, withSnapshotParty } from '../documents/snapshot';
import { RECEIVABLES } from './api';
import type { CreditNoteDetail } from './api';
import { Amount, CreditKindBadge, JournalLines, Stats, TaxTable } from './shared';

/**
 * One credit note (`GET /receivables/credit-notes/{id}`): the credited invoice, kind and reason, lines with their tax,
 * the recorded (negative) tax and the posted entry. Credit notes are posted history.
 */
export function CreditNoteDrawer({
  id,
  onClose,
  onOpenInvoice,
}: {
  id: string;
  onClose: () => void;
  onOpenInvoice: (id: string) => void;
}) {
  const detail = useQuery({
    queryKey: [RECEIVABLES, 'credit-note', id],
    queryFn: () => request<CreditNoteDetail>(`/receivables/credit-notes/${id}`),
  });
  const d = detail.data;
  // V100: the customer and tax codes as recorded.
  const c = d && withSnapshotParty(d.creditNote, d.snapshot, { name: 'customer' });
  return (
    <Overlay
      title={text(c?.number) || 'Credit note'}
      subtitle="Reduces the invoice's open amount; posted when issued"
      onClose={onClose}
      drawer
      wide
    >
      <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
        {d && c && (
          <div className="drawer-body">
            <div className="detail-product">
              <div>
                <h2>{text(c.customer)}</h2>
                <p>
                  Issued by {text(c.created_by_name)} · {dateTime(c.created_at)}
                </p>
              </div>
              <CreditKindBadge kind={c.kind} />
            </div>
            <SnapshotNote snapshot={d.snapshot} party="Customer" />
            <Stats
              items={[
                ['Date', date(c.credit_date)],
                ['Net', money(c.net_amount)],
                ['Tax', money(c.tax_amount)],
                ['Total', money(c.gross_amount)],
              ]}
            />
            <Facts
              items={[
                [
                  'Invoice',
                  <button key="inv" className="text-button" onClick={() => onOpenInvoice(text(c.invoice_id))}>
                    {text(c.invoice_number)} · open {money(c.invoice_open_amount)}
                  </button>,
                ],
                [
                  'Customer return',
                  c.return_number
                    ? `${text(c.return_number)} · ${fmt(c.return_quantity, 3)} returned, net ${money(c.return_credit)} reversed by the return`
                    : '',
                ],
                ['Reason', text(c.reason)],
                ['Credited to receivables', money(c.ar_amount)],
                [
                  'Revenue',
                  num(c.revenue_amount)
                    ? `${money(c.revenue_amount)} ${c.kind === 'RETURN' ? 'price difference to sales revenue' : 'to sales returns'}`
                    : '',
                ],
              ]}
            />
            <h3>Lines</h3>
            <Table
              rows={withSnapshotLines(d.lines, d.snapshot, d.creditNote.id)}
              compact
              label="Credit note lines"
              pageSize={Math.max(d.lines.length, 1)}
              columns={[
                {
                  label: 'Line',
                  render: (l) => (
                    <div className="cell-stack">
                      <strong>{text(l.description)}</strong>
                      <span>
                        Invoice line {text(l.invoice_line_no)} · {text(l.account)}
                      </span>
                    </div>
                  ),
                },
                { label: 'Net', render: (l) => <Amount value={l.net_amount} dash={false} /> },
                {
                  label: 'Tax',
                  render: (l) => (
                    <div className="cell-stack rcv-right">
                      <Amount value={l.tax_amount} />
                      <span>{text(l.tax_code) || 'untaxed'}</span>
                    </div>
                  ),
                },
                { label: 'Total', render: (l) => <Amount value={l.gross_amount} dash={false} strong /> },
              ]}
            />
            <h3>Tax recorded</h3>
            <TaxTable rows={d.taxes} label="Tax by code" />
            <h3>Posted entry</h3>
            <JournalLines rows={d.journal} label="Credit note entry" />
          </div>
        )}
      </QueryState>
    </Overlay>
  );
}
