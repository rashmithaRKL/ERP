import { useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { Banknote, Download, Printer, Wallet } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty, Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, money, num, text, today } from '../../lib/format';
import { download } from '../admin/api';
import { QueryState } from '../inventory/shared';
import { Facts } from '../quality/shared';
import { POSTERS, RECEIVABLES, STATEMENT_TYPES, qs } from './api';
import type { Statement } from './api';
import { CreditPanel } from '../sales/CreditPanel';
import { ReceiptDialog } from './ReceiptDialog';
import { RefundDialog } from './RefundDialog';
import { Amount, Stats } from './shared';
import { BUCKETS, printHtml, shiftDate, statementHtml, statementTarget } from './statement';
import type { StatementTarget } from './statement';

/**
 * A customer's statement (`GET /receivables/customers/{id}/statement`): opening balance, every posted invoice, credit
 * note, receipt and receipt reversal in the period with the running balance, the closing balance, the ageing at the end
 * date and how the statement balance reconciles to the ledger (deliveries not yet invoiced, returns awaiting a credit
 * note). Prints, downloads as CSV and records a receipt (finance). Lines open their document.
 */
export function StatementDrawer({
  customerId,
  onClose,
  onOpen,
}: {
  customerId: string;
  onClose: () => void;
  onOpen: (kind: StatementTarget, id: string) => void;
}) {
  const data = useStateData();
  const { can, notify } = useWorkspace();
  const [to, setTo] = useState(today());
  const [from, setFrom] = useState(shiftDate(today(), -90));
  const [receiving, setReceiving] = useState(false);
  const [refunding, setRefunding] = useState(false);
  const [downloading, setDownloading] = useState(false);
  const valid = !!from && !!to && from <= to;
  const statement = useQuery({
    queryKey: [RECEIVABLES, 'statement', customerId, from, to],
    queryFn: () => request<Statement>(`/receivables/customers/${customerId}/statement${qs({ from, to })}`),
    enabled: valid,
    placeholderData: keepPreviousData,
  });
  const st = statement.data;
  const c = st?.customer;
  // A receipt and its reversal share the document id; the row id adds the type and position.
  const lines: Row[] = (st?.lines ?? []).map((l, i) => ({
    ...l,
    document_id: l.id,
    id: `${text(l.type)}:${text(l.id)}:${i}`,
  }));

  async function exportCsv() {
    setDownloading(true);
    try {
      await download(
        `/receivables/customers/${customerId}/statement/export${qs({ from, to })}`,
        `customer-statement-${to}.csv`,
      );
      notify('Customer statement downloaded.');
    } catch (e) {
      notify((e as Error).message);
    } finally {
      setDownloading(false);
    }
  }

  return (
    <Overlay
      title={c ? `Statement · ${text(c.name)}` : 'Customer statement'}
      subtitle="Posted invoices, credit notes and payments with the running balance"
      onClose={onClose}
      drawer
      wide
    >
      <div className="drawer-body">
        {c && (
          <div className="detail-product">
            <div>
              <h2>{text(c.name)}</h2>
              <p>
                Net {text(c.payment_days)} days
                {c.credit_limit != null ? ` · credit limit ${money(c.credit_limit)}` : ''}
                {c.tax_id ? ` · tax ID ${text(c.tax_id)}` : ''}
                {c.active === false ? ' · inactive' : ''}
              </p>
            </div>
          </div>
        )}
        {c && <CreditPanel customerId={customerId} />}
        <div className="inv-filters rcv-period">
          <label className="inv-date">
            From
            <input
              type="date"
              required
              value={from}
              max={to || undefined}
              onChange={(e) => setFrom(e.target.value)}
            />
          </label>
          <label className="inv-date">
            To
            <input
              type="date"
              required
              value={to}
              min={from || undefined}
              max={today()}
              onChange={(e) => setTo(e.target.value)}
            />
          </label>
          {!valid && (
            <span className="rcv-overdue inv-small" role="alert">
              Choose a start date on or before the end date.
            </span>
          )}
        </div>
        <QueryState pending={statement.isPending} error={statement.error} retry={() => statement.refetch()}>
          {st && (
            <>
              <Stats
                items={[
                  ['Opening balance', money(st.opening)],
                  ['Invoiced', money(st.debits)],
                  ['Paid and credited', money(st.credits)],
                  ['Closing balance', money(st.closing), num(st.closing) < 0 ? 'rcv-advance' : undefined],
                ]}
              />
              {lines.length ? (
                <Table
                  rows={lines}
                  compact
                  label={`Statement from ${date(st.from)} to ${date(st.to)}`}
                  pageSize={lines.length}
                  onRow={(l) => onOpen(statementTarget(l.type), text(l.document_id))}
                  columns={[
                    {
                      label: 'Document',
                      render: (l) => (
                        <div className="cell-stack">
                          <strong>{text(l.number)}</strong>
                          <span>
                            {date(l.date)} · {STATEMENT_TYPES[text(l.type)] ?? text(l.type)}
                          </span>
                        </div>
                      ),
                    },
                    {
                      label: 'Description',
                      render: (l) => (
                        <div className="cell-stack">
                          <span>{text(l.description)}</span>
                          {l.reference ? <span>{text(l.reference)}</span> : null}
                        </div>
                      ),
                    },
                    { label: 'Debit', render: (l) => <Amount value={l.debit} /> },
                    { label: 'Credit', render: (l) => <Amount value={l.credit} /> },
                    { label: 'Balance', render: (l) => <Amount value={l.balance} dash={false} strong /> },
                  ]}
                />
              ) : (
                <Empty
                  title="Nothing in this period"
                  body={`No invoice, credit note or payment between ${date(st.from)} and ${date(st.to)}.`}
                />
              )}
              {st.ageing && (
                <>
                  <h3>Ageing at {date(st.to)}</h3>
                  <div className="acc-tb-totals rcv-ageing-totals rcv-boxed" aria-label="Ageing">
                    {BUCKETS.map(([key, label]) => (
                      <div key={key}>
                        <span>{label}</span>
                        <strong
                          className={
                            key !== 'not_due' && num(st.ageing?.[key]) > 0 ? 'rcv-overdue' : undefined
                          }
                        >
                          {money(st.ageing?.[key])}
                        </strong>
                      </div>
                    ))}
                    <div>
                      <span>Unapplied payments</span>
                      <strong>{money(st.ageing.unapplied)}</strong>
                    </div>
                  </div>
                </>
              )}
              <h3>Reconciliation to the ledger</h3>
              <Facts
                items={[
                  ['Statement balance', money(st.reconciliation.statement_balance)],
                  ['Delivered, not yet invoiced', money(st.reconciliation.uninvoiced)],
                  ['Returns awaiting a credit note', money(st.reconciliation.returns_awaiting_credit)],
                  ['Receivables less advances (ledger)', money(st.reconciliation.ledger_balance)],
                ]}
              />
              <p className="muted inv-small">
                Dispatch puts each delivery&apos;s net into receivables before it is invoiced, so the ledger
                balance includes deliveries that are not on an invoice yet.
              </p>
            </>
          )}
        </QueryState>
      </div>
      {st && (
        <div className="dialog-footer detail-footer">
          <button
            className="button secondary"
            disabled={!valid}
            onClick={() => printHtml(statementHtml(st, text(data.company.name)))}
          >
            <Printer size={15} />
            Print
          </button>
          <button className="button secondary" disabled={!valid || downloading} onClick={exportCsv}>
            <Download size={15} />
            CSV
          </button>
          <span className="grow" />
          {can(...POSTERS) && num(st.ageing?.unapplied) > 0 && (
            <button className="button secondary" onClick={() => setRefunding(true)}>
              <Wallet size={15} />
              Refund advance
            </button>
          )}
          {can(...POSTERS) && (
            <button className="button primary" onClick={() => setReceiving(true)}>
              <Banknote size={15} />
              Record receipt
            </button>
          )}
        </div>
      )}
      <AnimatePresence>
        {receiving && (
          <ReceiptDialog
            key="receipt"
            customerId={customerId}
            onClose={() => setReceiving(false)}
            onSaved={(receipt) => notify(`${text(receipt.number)} recorded successfully.`)}
          />
        )}
        {refunding && (
          <RefundDialog
            key="refund"
            customerId={customerId}
            onClose={() => setRefunding(false)}
            onSaved={(refund) => onOpen('refund', text(refund.id))}
          />
        )}
      </AnimatePresence>
    </Overlay>
  );
}
