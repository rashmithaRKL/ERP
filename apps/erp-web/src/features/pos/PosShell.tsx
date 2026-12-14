import { useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  Bell,
  CakeSlice,
  CalendarClock,
  ChartColumn,
  ClipboardList,
  FileText,
  Layers,
  LoaderCircle,
  Lock,
  Maximize,
  Minimize,
  Monitor,
  ReceiptText,
  RotateCcw,
  Settings2,
  ShieldCheck,
  ShoppingCart,
  Store,
  Tags,
  UserRound,
} from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import { num } from '../../lib/format';
import { OFFLINE_QUEUE_SESSION_ENDING, OFFLINE_QUEUE_SESSION_RESUMED } from '../offline/OfflineQueueProvider';
import { version } from '../../../package.json';
import { POS, SESSION_POLL_MS } from './api';
import type { PosView, SessionCounts } from './api';
import { activeNavKey, posNavItems } from './shellNav';
import type { PosNavItem, PosNavKey, PosPanel, SessionFilter } from './shellNav';
import { usePosTerminalStatus } from './terminalStatus';
import './pos-shell.css';

const ICONS: Record<PosNavKey, LucideIcon> = {
  sale: ShoppingCart,
  parked: Layers,
  pickups: CakeSlice,
  reservations: CalendarClock,
  receipts: ReceiptText,
  return: RotateCcw,
  shift: ChartColumn,
  sessions: ClipboardList,
  prices: Tags,
  setup: Settings2,
  reports: FileText,
};

const ROLE_LABELS: Record<string, string> = {
  CASHIER: 'Cashier',
  SALES: 'Sales',
  FINANCE: 'Finance',
  ADMIN: 'Administrator',
};

/**
 * V90 point-of-sale terminal: a dark terminal navigation on the left, the terminal top bar (counter, cashier,
 * connection, supervisor approval, exceptions, full screen) and the chosen terminal section.
 */
export function PosShell({
  views,
  tab,
  panel,
  onNavigate,
  onRegisterChange,
  children,
}: {
  views: PosView[];
  tab: PosView;
  panel: PosPanel | null;
  onNavigate: (item: PosNavItem, shiftFilter?: SessionFilter) => void;
  /** Called after the counter selector chose another register. */
  onRegisterChange: () => void;
  children: ReactNode;
}) {
  const { user, data, toast } = useWorkspace();
  const root = useRef<HTMLDivElement>(null);
  const [fullscreen, setFullscreen] = useState(false);
  const [locking, setLocking] = useState(false);
  const items = posNavItems(views);
  const active = activeNavKey(tab, panel);
  const till = views.includes('till');
  const sessions = items.find((item) => item.key === 'sessions');
  const shiftAlerts = useQuery({
    queryKey: [POS, 'session-alerts'],
    queryFn: ({ signal }) =>
      request<{ counts: SessionCounts }>('/pos/sessions?limit=1', undefined, undefined, { signal }),
    enabled: !!sessions,
    refetchInterval: SESSION_POLL_MS,
  });
  const reviews = shiftAlerts.data?.counts.review ?? num(data?.pos?.review_sessions);
  const stale = shiftAlerts.data?.counts.stale ?? num(data?.pos?.stale_sessions);
  const exceptions = reviews + stale;
  const canFullscreen = typeof document !== 'undefined' && document.fullscreenEnabled === true;

  useEffect(() => {
    const element = root.current;
    const sync = () => setFullscreen(!!element && document.fullscreenElement === element);
    document.addEventListener('fullscreenchange', sync);
    return () => {
      document.removeEventListener('fullscreenchange', sync);
      if (element && document.fullscreenElement === element) void document.exitFullscreen().catch(() => {});
    };
  }, []);

  function toggleFullscreen() {
    if (document.fullscreenElement) void document.exitFullscreen().catch(() => {});
    else void root.current?.requestFullscreen().catch(() => {});
  }

  const navButton = (item: PosNavItem) => {
    const Icon = ICONS[item.key];
    const current = item.key === active;
    return (
      <li key={item.key}>
        <button
          type="button"
          className={`pos-term-item ${current ? 'is-active' : ''}`}
          aria-current={current ? 'page' : undefined}
          title={item.label}
          onClick={() => onNavigate(item)}
        >
          <Icon size={17} strokeWidth={1.8} aria-hidden="true" />
          <span className="pos-term-label">{item.label}</span>
        </button>
      </li>
    );
  };

  return (
    <div className="pos-shell" ref={root} data-fullscreen={fullscreen || undefined}>
      <div className="pos-frame">
        <nav className="pos-term-nav" aria-label="Point of sale terminal">
          <div className="pos-term-card">
            <span className="pos-term-card-icon" aria-hidden="true">
              <Monitor size={17} />
            </span>
            <span className="pos-term-label">
              <strong>{ROLE_LABELS[user.role] ?? user.role}</strong>
              <small>POS terminal</small>
            </span>
          </div>
          <ul className="pos-term-list">
            {items.filter((item) => item.group === 'terminal').map(navButton)}
          </ul>
          {items.some((item) => item.group === 'office') && (
            <>
              <div className="pos-term-group" aria-hidden="true">
                <span className="pos-term-label">Back office</span>
              </div>
              <ul className="pos-term-list" aria-label="Back office">
                {items.filter((item) => item.group === 'office').map(navButton)}
              </ul>
            </>
          )}
          <ul className="pos-term-list">
            <li>
              <button
                type="button"
                className="pos-term-item"
                title="Lock terminal"
                onClick={() => setLocking(true)}
              >
                <Lock size={17} strokeWidth={1.8} aria-hidden="true" />
                <span className="pos-term-label">Lock terminal</span>
              </button>
            </li>
          </ul>
          <div className="pos-term-foot">
            <Store size={18} aria-hidden="true" />
            <span className="pos-term-label">
              <strong>DexLanka PRO ERP</strong>
              <small>v{version}</small>
            </span>
          </div>
        </nav>
        <header className="pos-term-top">
          <div className="pos-term-title">
            <span className="pos-term-cart" aria-hidden="true">
              <ShoppingCart size={17} />
            </span>
            <h2>Retail POS</h2>
          </div>
          {till && <TerminalStatus onRegisterChange={onRegisterChange} />}
          <span className="pos-term-spacer" />
          {sessions && (
            <button
              type="button"
              className="pos-term-icon"
              aria-label={
                exceptions
                  ? `${exceptions} till session${exceptions === 1 ? '' : 's'} to review or close`
                  : 'No till sessions to review'
              }
              title="Till sessions to review or close"
              onClick={() => onNavigate(sessions, reviews ? 'review' : stale ? 'stale' : 'open')}
            >
              <Bell size={17} aria-hidden="true" />
              {exceptions > 0 && (
                <span className="pos-term-count" aria-hidden="true">
                  {exceptions > 99 ? '99+' : exceptions}
                </span>
              )}
            </button>
          )}
          {canFullscreen && (
            <button
              type="button"
              className="pos-term-icon"
              aria-label={fullscreen ? 'Exit full screen' : 'Full screen terminal'}
              aria-pressed={fullscreen}
              title={fullscreen ? 'Exit full screen' : 'Full screen terminal'}
              onClick={toggleFullscreen}
            >
              {fullscreen ? (
                <Minimize size={17} aria-hidden="true" />
              ) : (
                <Maximize size={17} aria-hidden="true" />
              )}
            </button>
          )}
        </header>
        <div className="pos-term-main">{children}</div>
      </div>
      {fullscreen && toast && (
        // The workspace toast sits outside the full-screen element, so it is mirrored here while full screen.
        <div className={`toast ${/success|downloaded/.test(toast) ? 'success' : ''}`} aria-hidden="true">
          <span>{toast}</span>
        </div>
      )}
      {locking && <LockTerminal demo={user.tenant.demo === true} onClose={() => setLocking(false)} />}
    </div>
  );
}

const VIEW_COPY: Record<Exclude<PosView, 'till'> | PosPanel, [title: string, lead: string]> = {
  parked: ['Parked bills', 'Open a saved bill or park the current sale.'],
  pickups: ['Cake orders', 'Custom cakes booked for pickup at this register.'],
  reservations: ['Reservations', 'Stock held for customers until pickup or cancellation.'],
  return: ['Returns', 'Find a receipt to request a refund or void.'],
  shift: ['My shift', 'Current drawer, cash movements and read-only shift history.'],
  receipts: ['Receipts', 'Sale and return receipts. Open a record to view its details or print a copy.'],
  sessions: ['Sessions', 'Monitor open registers, review cash counts and view X and Z reports.'],
  prices: [
    'Price book & quick keys',
    'The prices the till charges per register and the quick keys it shows.',
  ],
  setup: [
    'Registers & payment methods',
    'Registers with their cashiers, the payment methods they take and PINs.',
  ],
  reports: ['Reports', 'Sales, returns, tax and tenders per business day, by register and cashier.'],
};

/** A full-page terminal view (everything but New sale): a titled card that scrolls inside the terminal. */
export function PosViewFrame({
  view,
  children,
}: {
  view: Exclude<PosView, 'till'> | PosPanel;
  children: ReactNode;
}) {
  const [title, lead] = VIEW_COPY[view];
  const id = `pos-view-${view}`;
  return (
    <section className="pos-view" aria-labelledby={id}>
      <header className="pos-view-head">
        <h3 id={id}>{title}</h3>
        <p>{lead}</p>
      </header>
      <div className="pos-view-body">{children}</div>
    </section>
  );
}

/** Counter (register), cashier, connection and supervisor approval of the till, for the roles that sell. */
function TerminalStatus({ onRegisterChange }: { onRegisterChange: () => void }) {
  const status = usePosTerminalStatus();
  const current = status.registers.some((register) => register.id === status.registerId)
    ? status.registerId
    : '';
  return (
    <div className="pos-term-status">
      <label className="pos-term-counter">
        <Store size={18} aria-hidden="true" />
        <span className="sr-only">Counter</span>
        <select
          value={current}
          disabled={!status.online || status.registerLocked || !status.registers.length}
          title={
            status.registerLocked ? 'Finish the payment in progress before switching counters' : undefined
          }
          onChange={(event) => {
            status.selectRegister(event.target.value);
            onRegisterChange();
          }}
        >
          {!current && <option value="">{status.loading ? 'Loading…' : 'No register'}</option>}
          {status.registers.map((register) => (
            <option key={register.id} value={register.id}>
              {register.name}
            </option>
          ))}
        </select>
      </label>
      <span className="pos-term-cashier">
        <UserRound size={18} aria-hidden="true" />
        <span title={`Cashier: ${status.cashierName}`}>
          <span className="pos-term-cashier-caption">Cashier: </span>
          <strong>{status.cashierName}</strong>
        </span>
      </span>
      <span className={`pos-term-pill ${status.online ? 'is-online' : 'is-offline'}`} role="status">
        <i aria-hidden="true" />
        {status.online ? 'Online' : 'Offline'}
      </span>
      <span
        className="pos-term-approval"
        title={
          status.supervisorApproval
            ? 'Second-person rule on: overrides on this register need a manager PIN from someone other than the requester.'
            : 'Second-person rule off: overrides still need a manager PIN, and a manager may approve their own.'
        }
      >
        <ShieldCheck size={18} aria-hidden="true" />
        <span className="pos-term-approval-label">Supervisor approval:</span>
        <b className={status.supervisorApproval ? 'is-on' : 'is-off'}>
          {status.supervisorApproval ? 'ON' : 'OFF'}
        </b>
      </span>
    </div>
  );
}

/** Lock terminal: signs the user out (the cart and any payment awaiting confirmation stay on this device). */
function LockTerminal({ demo, onClose }: { demo: boolean; onClose: () => void }) {
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  async function lock() {
    if (pending) return;
    setPending(true);
    setError('');
    window.dispatchEvent(new Event(OFFLINE_QUEUE_SESSION_ENDING));
    try {
      await request('/auth/logout', {});
      window.location.replace(window.location.href);
    } catch (e) {
      window.dispatchEvent(new Event(OFFLINE_QUEUE_SESSION_RESUMED));
      setError((e as Error).message);
      setPending(false);
    }
  }
  return (
    <Overlay title="Lock terminal" onClose={() => !pending && onClose()}>
      <div className="pos-form">
        <p>
          {demo
            ? 'This signs you out and restarts the demo session.'
            : 'This signs you out. You or the next cashier signs in again to continue.'}{' '}
          The current cart and any payment awaiting confirmation stay saved on this device for your next
          sign-in. Your register session stays open.
        </p>
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
          Cancel
        </button>
        <button type="button" className="button primary" disabled={pending} onClick={() => void lock()}>
          {pending ? <LoaderCircle className="spin" size={15} /> : <Lock size={15} />}
          Lock terminal
        </button>
      </div>
    </Overlay>
  );
}
