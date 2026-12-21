import {
  CalendarClock,
  ChartColumn,
  ChevronRight,
  ClipboardCheck,
  CreditCard,
  KeyRound,
  LayoutGrid,
  Monitor,
  PackageCheck,
  Receipt,
  ShoppingCart,
  Tags,
} from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { Link } from 'react-router-dom';
import { useWorkspace } from '../../app/workspace';
import { fmt } from '../../lib/format';
import { usePosSessionAlerts } from './api';

type PosAdminTask = { title: string; description: string; to: string; icon: LucideIcon };

const OPERATIONS: PosAdminTask[] = [
  {
    title: 'Orders & pickups',
    description: 'Find cake orders, reservations and upcoming collections.',
    to: '/pos?tab=pickup-monitor',
    icon: PackageCheck,
  },
  {
    title: 'Find a receipt',
    description: 'Look up a sale, reprint its receipt or check a return.',
    to: '/pos?tab=receipts',
    icon: Receipt,
  },
  {
    title: 'Sales reports',
    description: 'See sales, refunds and payments by date, register and cashier.',
    to: '/pos?tab=reports',
    icon: ChartColumn,
  },
];

const SETTINGS: PosAdminTask[] = [
  {
    title: 'Registers & cashiers',
    description: 'Add a counter, assign cashiers or set up its receipt printer.',
    to: '/pos?tab=setup',
    icon: Monitor,
  },
  {
    title: 'Payment methods',
    description: 'Choose the payment options cashiers see at checkout.',
    to: '/pos?tab=setup&section=payments',
    icon: CreditCard,
  },
  {
    title: 'Selling prices',
    description: 'Set what the till charges for products, packs and services.',
    to: '/pos?tab=prices',
    icon: Tags,
  },
  {
    title: 'Checkout shortcuts',
    description: 'Pin frequently used products or charges to the till.',
    to: '/pos?tab=prices&section=shortcuts',
    icon: LayoutGrid,
  },
  {
    title: 'Supervisor approvals',
    description: 'Set the PIN used to approve point-of-sale exceptions.',
    to: '/pos?tab=setup&section=approvals',
    icon: KeyRound,
  },
];

export function PosAdminOverview() {
  const { data } = useWorkspace();
  const alertQuery = usePosSessionAlerts(!!data);
  const counts = alertQuery.data?.counts;
  const summary = data?.pos;
  const queues = [
    {
      label: 'Cash counts to review',
      count: counts?.review ?? summary?.review_sessions,
      to: '/pos?tab=sessions&shiftFilter=review',
      icon: ClipboardCheck,
      needsAttention: true,
    },
    {
      label: 'Earlier shifts still open',
      count: counts?.stale ?? summary?.stale_sessions,
      to: '/pos?tab=sessions&shiftFilter=stale',
      icon: CalendarClock,
      needsAttention: true,
    },
    {
      label: 'Open shifts',
      count: counts?.open ?? summary?.open_sessions,
      to: '/pos?tab=sessions&shiftFilter=open',
      icon: Monitor,
      needsAttention: false,
    },
  ];

  return (
    <div className="pos-admin-home">
      <header className="pos-admin-header">
        <h1>Manage point of sale</h1>
        <Link className="button primary" to="/pos?tab=till">
          <ShoppingCart size={17} aria-hidden="true" /> Open checkout
        </Link>
      </header>

      <section aria-labelledby="pos-admin-shifts" className="pos-admin-section">
        <h2 id="pos-admin-shifts">Cashier shifts</h2>
        <ul className="pos-admin-queues">
          {queues.map(({ label, count, to, icon: Icon, needsAttention }) => (
            <li key={to}>
              <Link
                className={`pos-admin-queue${needsAttention && (count ?? 0) > 0 ? ' pos-admin-queue-alert' : ''}`}
                to={to}
              >
                <Icon size={18} aria-hidden="true" />
                <span>{label}</span>
                <strong>
                  {count === undefined ? (
                    <>
                      <span aria-hidden="true">—</span>
                      <span className="sr-only">Count unavailable</span>
                    </>
                  ) : (
                    fmt(count)
                  )}
                </strong>
                <ChevronRight size={16} aria-hidden="true" />
              </Link>
            </li>
          ))}
        </ul>
      </section>

      <PosAdminTaskGroup title="Daily operations" id="pos-admin-operations" tasks={OPERATIONS} />
      <PosAdminTaskGroup title="Shop setup" id="pos-admin-settings" tasks={SETTINGS} />
    </div>
  );
}

function PosAdminTaskGroup({ title, id, tasks }: { title: string; id: string; tasks: PosAdminTask[] }) {
  return (
    <section aria-labelledby={id} className="pos-admin-section">
      <h2 id={id}>{title}</h2>
      <ul className="pos-admin-task-list">
        {tasks.map(({ to, title, description, icon: Icon }) => (
          <li key={to}>
            <Link className="pos-admin-task" to={to}>
              <span className="pos-admin-task-icon">
                <Icon size={19} aria-hidden="true" />
              </span>
              <span className="pos-admin-task-text">
                <strong>{title}</strong>
                <span>{description}</span>
              </span>
              <ChevronRight size={16} aria-hidden="true" />
            </Link>
          </li>
        ))}
      </ul>
    </section>
  );
}
