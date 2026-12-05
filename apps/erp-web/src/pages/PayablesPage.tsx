import { AnimatePresence } from 'motion/react';
import { useTabParam, useUrlParams } from '../app/urlState';
import { useStateData, useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import '../features/accounting/accounting.css';
import '../features/inventory/inventory.css';
import '../features/quality/quality.css';
import '../features/payables/payables.css';
import { READ_ROLES } from '../features/payables/api';
import { BalancesTab } from '../features/payables/BalancesTab';
import { DebitNotesTab } from '../features/payables/DebitNotesTab';
import { InvoiceDrawer } from '../features/payables/InvoiceDrawer';
import { InvoicesTab } from '../features/payables/InvoicesTab';
import { PaymentDrawer } from '../features/payables/PaymentDrawer';
import { PaymentRunDrawer } from '../features/payables/PaymentRunDrawer';
import { PaymentRunsTab } from '../features/payables/PaymentRunsTab';
import { PaymentsTab } from '../features/payables/PaymentsTab';
import { RefundDrawer } from '../features/payables/RefundDrawer';
import { RefundsTab } from '../features/payables/RefundsTab';
import { SupplierDrawer } from '../features/payables/SupplierDrawer';
import { WriteOffDrawer } from '../features/payables/WriteOffDrawer';
import { WriteOffsTab } from '../features/payables/WriteOffsTab';
import { fmt, money, num } from '../lib/format';
import { Tabs } from '../motion/motion';

const TABS = [
  { value: 'invoices', label: 'Supplier invoices' },
  { value: 'debit-notes', label: 'Debit notes' },
  { value: 'payments', label: 'Payments' },
  { value: 'runs', label: 'Payment runs' },
  { value: 'refunds', label: 'Refunds' },
  { value: 'write-offs', label: 'Write-offs' },
  { value: 'balances', label: 'Balances & ageing' },
];

/**
 * Route `/payables` (V27; FINANCE and ADMIN post, PLANNER and WAREHOUSE read): supplier invoices (matched to purchase
 * orders in purchase units, or expenses without an order) with tax and due dates, debit notes, supplier payments with
 * approval and allocation, payment runs, supplier refunds received and write-offs (V48), and supplier balances,
 * ageing, open items and statements (`?tab=debit-notes|payments|runs|refunds|write-offs|balances`; `?invoice=`,
 * `?payment=`, `?run=`, `?refund=`, `?writeOff=` and `?supplier=` open a drawer).
 */
export default function PayablesPage() {
  const { can } = useWorkspace();
  const data = useStateData();
  const [tab, setTab] = useTabParam(
    TABS.map((t) => t.value),
    'invoices',
  );
  const [params, update] = useUrlParams();
  const invoice = params.get('invoice');
  const payment = params.get('payment');
  const run = params.get('run');
  const supplier = params.get('supplier');
  const refund = params.get('refund');
  const writeOff = params.get('writeOff');
  if (!can(...READ_ROLES))
    return (
      <Empty
        title="Payables require a finance, planning or warehouse role"
        body="Ask your administrator for access to supplier invoices and payments."
      />
    );
  const p = data.payables;
  const mine = num(p?.awaiting_my_approval);
  const overdue = num(p?.overdue);
  const myWriteOffs = num(data.payables_settlement?.awaiting_my_approval);
  const none = { invoice: null, payment: null, run: null, supplier: null, refund: null, writeOff: null };
  const open = {
    invoice: (id: string) => update({ ...none, invoice: id }),
    payment: (id: string) => update({ ...none, payment: id }),
    run: (id: string) => update({ ...none, run: id }),
    supplier: (id: string) => update({ ...none, supplier: id }),
    refund: (id: string) => update({ ...none, refund: id }),
    writeOff: (id: string) => update({ ...none, writeOff: id }),
  };
  return (
    <>
      {p && (
        <div className="summary-strip">
          <div>
            <span>Payments awaiting your approval</span>
            <strong className={mine ? 'acc-attention' : undefined}>{fmt(mine)}</strong>
          </div>
          <div>
            <span>Awaiting approval (all)</span>
            <strong>{fmt(p.awaiting_approval)}</strong>
          </div>
          <div>
            <span>Due in the next 7 days</span>
            <strong>{money(p.due_soon_amount)}</strong>
          </div>
          <div>
            <span>Overdue ({fmt(overdue)})</span>
            <strong className={overdue ? 'pay-overdue' : undefined}>{money(p.overdue_amount)}</strong>
          </div>
        </div>
      )}
      <Panel className="inventory-panel acc-panel">
        <Tabs
          label="Payables views"
          items={TABS.map((t) => ({
            ...t,
            count:
              t.value === 'payments' && mine
                ? mine
                : t.value === 'invoices' && overdue
                  ? overdue
                  : t.value === 'write-offs' && myWriteOffs
                    ? myWriteOffs
                    : undefined,
          }))}
          value={tab}
          onChange={setTab}
        />
        {tab === 'invoices' && <InvoicesTab onOpen={open.invoice} />}
        {tab === 'debit-notes' && <DebitNotesTab onOpenInvoice={open.invoice} />}
        {tab === 'payments' && <PaymentsTab onOpen={open.payment} />}
        {tab === 'runs' && <PaymentRunsTab onOpen={open.run} />}
        {tab === 'refunds' && <RefundsTab onOpen={open.refund} />}
        {tab === 'write-offs' && <WriteOffsTab onOpen={open.writeOff} />}
        {tab === 'balances' && <BalancesTab onOpenSupplier={open.supplier} />}
      </Panel>
      <AnimatePresence>
        {invoice && (
          <InvoiceDrawer
            key={`invoice-${invoice}`}
            id={invoice}
            onClose={() => update({ invoice: null })}
            onOpenPayment={open.payment}
            onOpenSupplier={open.supplier}
            onOpenWriteOff={open.writeOff}
          />
        )}
        {payment && (
          <PaymentDrawer
            key={`payment-${payment}`}
            id={payment}
            onClose={() => update({ payment: null })}
            onOpenInvoice={open.invoice}
            onOpenRefund={open.refund}
            onOpenWriteOff={open.writeOff}
          />
        )}
        {refund && (
          <RefundDrawer
            key={`refund-${refund}`}
            id={refund}
            onClose={() => update({ refund: null })}
            onOpenPayment={open.payment}
            onOpenSupplier={open.supplier}
          />
        )}
        {writeOff && (
          <WriteOffDrawer
            key={`write-off-${writeOff}`}
            id={writeOff}
            onClose={() => update({ writeOff: null })}
            onOpenInvoice={open.invoice}
            onOpenPayment={open.payment}
          />
        )}
        {run && (
          <PaymentRunDrawer
            key={`run-${run}`}
            id={run}
            onClose={() => update({ run: null })}
            onOpenPayment={open.payment}
          />
        )}
        {supplier && (
          <SupplierDrawer
            key={`supplier-${supplier}`}
            id={supplier}
            onClose={() => update({ supplier: null })}
            onOpenInvoice={open.invoice}
            onOpenPayment={open.payment}
            onOpenRefund={open.refund}
            onOpenWriteOff={open.writeOff}
          />
        )}
      </AnimatePresence>
    </>
  );
}
