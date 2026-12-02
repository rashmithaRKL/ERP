import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { useTabParam, useUrlParams } from '../app/urlState';
import { useStateData, useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import '../features/accounting/accounting.css';
import '../features/inventory/inventory.css';
import '../features/quality/quality.css';
import '../features/receivables/receivables.css';
import { READERS } from '../features/receivables/api';
import { BalancesTab } from '../features/receivables/BalancesTab';
import { CreditNoteDrawer } from '../features/receivables/CreditNoteDrawer';
import { CreditNotesTab } from '../features/receivables/CreditNotesTab';
import { InvoiceDrawer } from '../features/receivables/InvoiceDrawer';
import { InvoiceEditor } from '../features/receivables/InvoiceEditor';
import { INVOICE_TABS, InvoicesTab } from '../features/receivables/InvoicesTab';
import { ReceiptDialog } from '../features/receivables/ReceiptDialog';
import { ReceiptDrawer } from '../features/receivables/ReceiptDrawer';
import { ReceiptsTab } from '../features/receivables/ReceiptsTab';
import { StatementDrawer } from '../features/receivables/StatementDrawer';
import { fmt, money, num, text } from '../lib/format';
import { Tabs } from '../motion/motion';

const TABS = [
  { value: 'invoices', label: 'Invoices' },
  { value: 'credit-notes', label: 'Credit notes' },
  { value: 'receipts', label: 'Receipts' },
  { value: 'balances', label: 'Customer balances' },
];

/** The URL parameter of each document drawer; one drawer is open at a time. */
const DRAWERS = { invoice: 'invoice', credit: 'credit', receipt: 'receipt', customer: 'customer' } as const;
type Drawer = keyof typeof DRAWERS;

/**
 * Route `/receivables` (V26; FINANCE and ADMIN act, SALES prepares draft invoices and reads): customer invoices from
 * deliveries, credit notes, cash receipts with allocation, and customer balances with ageing and statements
 * (`?tab=credit-notes|receipts|balances`; `?status=` picks the invoice list, `?invoice=`, `?credit=`, `?receipt=` open a
 * document and `?customer=` a customer's statement).
 */
export default function ReceivablesPage() {
  const { can, notify } = useWorkspace();
  const data = useStateData();
  const [tab, setTab] = useTabParam(
    TABS.map((t) => t.value),
    'invoices',
  );
  const [params, update] = useUrlParams();
  const [creating, setCreating] = useState(false);
  const [receiving, setReceiving] = useState(false);
  const rawStatus = params.get('status') ?? '';
  const status = INVOICE_TABS.some((t) => t.value === rawStatus) ? rawStatus : 'open';
  const ids = {
    invoice: params.get('invoice'),
    credit: params.get('credit'),
    receipt: params.get('receipt'),
    customer: params.get('customer'),
  };
  const open = (drawer: Drawer, id: string) =>
    update({ invoice: null, credit: null, receipt: null, customer: null, [DRAWERS[drawer]]: id });
  const close = (drawer: Drawer) => update({ [DRAWERS[drawer]]: null });

  if (!can(...READERS))
    return (
      <Empty
        title="Receivables require a finance or sales role"
        body="Ask your administrator for finance access to customer invoices, receipts and statements."
      />
    );
  const r = data.receivables;
  const overdue = num(r?.overdue_invoices);
  const unapplied = num(r?.unapplied_receipts);
  return (
    <>
      <div className="summary-strip">
        <div>
          <span>Overdue ({fmt(overdue)} invoices)</span>
          <strong className={overdue ? 'acc-attention' : undefined}>{money(r?.overdue_amount)}</strong>
        </div>
        <div>
          <span>Open ({fmt(r?.open_invoices)} invoices)</span>
          <strong>{money(r?.open_amount)}</strong>
        </div>
        <div>
          <span>Deliveries to invoice</span>
          <strong>{fmt(r?.ready_to_invoice)}</strong>
        </div>
        <div>
          <span>Unapplied advances ({fmt(unapplied)})</span>
          <strong>{money(r?.unapplied_amount)}</strong>
        </div>
      </div>
      <Panel className="inventory-panel acc-panel rcv-panel">
        <Tabs
          label="Receivables views"
          items={TABS.map((t) => ({
            ...t,
            count:
              t.value === 'invoices' && overdue
                ? overdue
                : t.value === 'receipts' && unapplied
                  ? unapplied
                  : undefined,
          }))}
          value={tab}
          onChange={setTab}
        />
        {tab === 'invoices' && (
          <InvoicesTab
            status={status}
            onStatus={(next) => update({ status: next === 'open' ? null : next })}
            onOpen={(id) => open('invoice', id)}
            onNew={() => setCreating(true)}
          />
        )}
        {tab === 'credit-notes' && <CreditNotesTab onOpen={(id) => open('credit', id)} />}
        {tab === 'receipts' && (
          <ReceiptsTab onOpen={(id) => open('receipt', id)} onNew={() => setReceiving(true)} />
        )}
        {tab === 'balances' && <BalancesTab onOpen={(id) => open('customer', id)} />}
      </Panel>
      <AnimatePresence>
        {ids.invoice && (
          <InvoiceDrawer
            key={`invoice-${ids.invoice}`}
            id={ids.invoice}
            onClose={() => close('invoice')}
            onOpenCredit={(id) => open('credit', id)}
            onOpenReceipt={(id) => open('receipt', id)}
          />
        )}
        {ids.credit && (
          <CreditNoteDrawer
            key={`credit-${ids.credit}`}
            id={ids.credit}
            onClose={() => close('credit')}
            onOpenInvoice={(id) => open('invoice', id)}
          />
        )}
        {ids.receipt && (
          <ReceiptDrawer
            key={`receipt-${ids.receipt}`}
            id={ids.receipt}
            onClose={() => close('receipt')}
            onOpenInvoice={(id) => open('invoice', id)}
          />
        )}
        {ids.customer && (
          <StatementDrawer
            key={`customer-${ids.customer}`}
            customerId={ids.customer}
            onClose={() => close('customer')}
            onOpen={(kind, id) => open(kind, id)}
          />
        )}
        {creating && (
          <InvoiceEditor
            key="new-invoice"
            onClose={() => setCreating(false)}
            onSaved={(id) => open('invoice', id)}
          />
        )}
        {receiving && (
          <ReceiptDialog
            key="new-receipt"
            onClose={() => setReceiving(false)}
            onSaved={(receipt) => {
              notify(`${text(receipt.number)} recorded successfully.`);
              open('receipt', receipt.id);
            }}
          />
        )}
      </AnimatePresence>
    </>
  );
}
