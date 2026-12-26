import { useDeferredValue, useState } from 'react';
import type { FormEvent } from 'react';
import { Copy, LoaderCircle, Plus, Printer, RefreshCw, Search } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import type { Column } from '../../components';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { qrEncode, qrPath } from '../../lib/qr';
import { Tabs } from '../../motion/motion';
import { QrCode } from '../payments/QrCode';
import { escapeHtml, printHtml } from '../receivables/statement';
import { Money, PosDialog, ReasonDialog, str } from '../pos/shared';
import {
  acceptRequest,
  cancelRequest,
  declineRequest,
  EDITOR_ROLES,
  proposeChange,
  REVIEWER_ROLES,
  rotateLink,
  saveProduct,
  saveSettings,
  STATUS_LABEL,
  useOnlineCakesRefresh,
  useRequest,
  useRequests,
  useSetup,
  useStatementLines,
  verifyTransfer,
} from './api';
import type { RequestDetail, RequestStatus, SetupView, StaffProduct } from './api';
import { GROUPS } from './price';
import type { Group, Options, OptionRow } from './price';
import './cakePortal.css';

const when = (iso: unknown) => text(iso).replace('T', ' ').slice(0, 16);

export function StatusBadge({ status }: { status: RequestStatus }) {
  const s = STATUS_LABEL[status] ?? { label: status, tone: 'gray' };
  return (
    <span className={`badge ${s.tone}`}>
      <i />
      {s.label}
    </span>
  );
}

const FILTERS: { value: string; label: string; statuses?: RequestStatus[] }[] = [
  { value: 'REQUESTED', label: 'New' },
  { value: 'CHANGE_PROPOSED', label: 'Change proposed' },
  { value: 'AWAITING_DEPOSIT', label: 'Awaiting deposit' },
  { value: 'CONFIRMED', label: 'Cake orders' },
  { value: '', label: 'All' },
];

/**
 * V131 Online cakes: requests from the shop's online order page (accept, decline, propose a change, verify a bank
 * transfer deposit) and the order page itself (on or off, link and QR code, rules, deposit and the cakes offered).
 */
export function PosOnlineCakes() {
  const [tab, setTab] = useState('requests');
  return (
    <>
      <Tabs
        label="Online cakes"
        items={[
          { value: 'requests', label: 'Requests' },
          { value: 'page', label: 'Order page' },
        ]}
        value={tab}
        onChange={setTab}
      />
      {tab === 'requests' ? <RequestsPane /> : <OrderPagePane />}
    </>
  );
}

function RequestsPane() {
  const [status, setStatus] = useState('REQUESTED');
  const [query, setQuery] = useState('');
  const [open, setOpen] = useState<string | null>(null);
  const q = useDeferredValue(query.trim());
  const list = useRequests(status, q);
  const counts = list.data?.counts ?? {};
  const columns: Column[] = [
    { label: 'Request', key: 'number' },
    {
      label: 'Customer',
      render: (r) => (
        <>
          {text(r.customer_name)}
          <br />
          <span className="pos-muted">{text(r.customer_phone)}</span>
        </>
      ),
    },
    {
      label: 'Cake',
      render: (r) => (
        <>
          {text(r.product_name)}
          {Number(r.photos) > 0 && <span className="pos-muted"> · {text(r.photos)} photo(s)</span>}
        </>
      ),
    },
    {
      label: 'Pickup',
      key: 'pickup_at',
      render: (r) => (
        <>
          {when(r.pickup_at)}
          {r.proposed_pickup_at && (
            <>
              <br />
              <span className="pos-muted">proposed {when(r.proposed_pickup_at)}</span>
            </>
          )}
        </>
      ),
    },
    { label: 'Price', render: (r) => <Money value={r.proposed_price ?? r.price} /> },
    { label: 'Deposit', render: (r) => <Money value={r.deposit_amount} /> },
    {
      label: 'Status',
      render: (r) => (
        <>
          <StatusBadge status={r.status as RequestStatus} />
          {r.transfer_reported_at && r.status === 'AWAITING_DEPOSIT' && (
            <>
              <br />
              <span className="pos-muted">transfer reported</span>
            </>
          )}
          {r.order_number && (
            <>
              <br />
              <span className="pos-muted">{text(r.order_number)}</span>
            </>
          )}
        </>
      ),
    },
  ];
  return (
    <>
      <Tabs
        label="Request status"
        compact
        items={FILTERS.map((f) => ({ ...f, count: f.value ? counts[f.value as RequestStatus] : undefined }))}
        value={status}
        onChange={setStatus}
      />
      <section className="pos-pane-body" aria-label="Online cake requests">
        <div className="pos-toolbar">
          <label className="search-input pos-receipt-search">
            <Search size={16} aria-hidden="true" />
            <input
              type="search"
              aria-label="Search request, customer or phone"
              placeholder="Search request, customer or phone"
              maxLength={100}
              value={query}
              onChange={(e) => setQuery(e.target.value)}
            />
          </label>
          <span className="pos-spacer" />
          <button
            type="button"
            className="button secondary small"
            disabled={list.isFetching}
            onClick={() => void list.refetch()}
          >
            <RefreshCw size={14} aria-hidden="true" /> Refresh
          </button>
        </div>
        {list.isPending && <p role="status">Loading requests…</p>}
        {list.isError && (
          <p role="alert" className="form-error">
            Requests could not be loaded: {list.error.message}
          </p>
        )}
        {list.data && !list.data.items.length && (
          <p className="pos-muted">No online requests {status ? 'with this status' : 'yet'}.</p>
        )}
        {list.data && list.data.items.length > 0 && (
          <Table
            label="Online cake requests"
            rows={list.data.items as unknown as Row[]}
            columns={columns}
            onRow={(r) => setOpen(r.id)}
            pageSize={20}
          />
        )}
        {list.data?.next && (
          <p className="pos-muted">Showing the latest 100. Search to find older requests.</p>
        )}
      </section>
      {open && <RequestDrawer id={open} onClose={() => setOpen(null)} />}
    </>
  );
}

type Prompt = 'accept' | 'decline' | 'propose' | 'cancel' | 'verify' | null;

function RequestDrawer({ id, onClose }: { id: string; onClose: () => void }) {
  const { can, notify } = useWorkspace();
  const detail = useRequest(id);
  const refresh = useOnlineCakesRefresh();
  const [prompt, setPrompt] = useState<Prompt>(null);
  const [copied, setCopied] = useState(false);
  const d = detail.data;
  const editor = can(...EDITOR_ROLES);
  const reviewer = can(...REVIEWER_ROLES);
  const done = async (message: string) => {
    await refresh();
    notify(message);
  };
  return (
    <Overlay title={d ? `Online request ${d.number}` : 'Online request'} onClose={onClose} wide drawer>
      {detail.isPending && <p role="status">Loading…</p>}
      {detail.isError && <p className="form-error">{detail.error.message}</p>}
      {d && (
        <div className="pos-form">
          <dl className="pay-facts">
            <dt>Status</dt>
            <dd>
              <StatusBadge status={d.status} />
              {d.order &&
                ` Cake order ${d.order.number} (${text(d.order.cake_stage).toLowerCase().replaceAll('_', ' ')})`}
            </dd>
            <dt>Customer</dt>
            <dd>
              {d.customer_name} · {d.customer_phone}
              {d.customer_email ? ` · ${d.customer_email}` : ''} · {d.language.toUpperCase()}
            </dd>
            <dt>Cake</dt>
            <dd>
              {d.product_name}
              {(d.selection.parts ?? []).map((p) => (
                <span key={p.group} className="pos-muted">
                  {' '}
                  · {p.label}
                </span>
              ))}
            </dd>
            {d.message && (
              <>
                <dt>Message</dt>
                <dd>“{d.message}”</dd>
              </>
            )}
            {d.notes && (
              <>
                <dt>Notes</dt>
                <dd>{d.notes}</dd>
              </>
            )}
            <dt>Pickup</dt>
            <dd>{when(d.pickup_at)}</dd>
            <dt>Price</dt>
            <dd>
              <Money value={d.price} /> (deposit <Money value={d.deposit_amount} />)
            </dd>
            {d.status === 'CHANGE_PROPOSED' && (
              <>
                <dt>Proposed</dt>
                <dd>
                  {d.proposed_price != null && <Money value={d.proposed_price} />}{' '}
                  {d.proposed_pickup_at && when(d.proposed_pickup_at)} · {d.proposal_note}
                  <br />
                  <span className="pos-muted">Waiting for the customer to accept on the status page.</span>
                </dd>
              </>
            )}
            {d.decision_note && (
              <>
                <dt>Reason</dt>
                <dd>{d.decision_note}</dd>
              </>
            )}
            {d.transfer_reported_at && (
              <>
                <dt>Transfer</dt>
                <dd>
                  Reported {when(d.transfer_reported_at)}
                  {d.transfer_reference ? ` · reference ${d.transfer_reference}` : ''} · bank reference{' '}
                  {d.bank_reference}
                </dd>
              </>
            )}
            {d.paid_via && (
              <>
                <dt>Deposit paid</dt>
                <dd>{d.paid_via === 'PAYHERE' ? 'Online (PayHere)' : 'Bank transfer'}</dd>
              </>
            )}
          </dl>
          {d.photos.length > 0 && (
            <div className="online-cakes-photos" aria-label="Reference photos">
              {d.photos.map((p) => (
                <a key={p.position} href={p.data_url} target="_blank" rel="noreferrer">
                  <img src={p.data_url} alt={`Reference photo ${p.position}`} />
                </a>
              ))}
            </div>
          )}
          <div className="pos-toolbar">
            {editor && d.status === 'REQUESTED' && (
              <button type="button" className="button primary" onClick={() => setPrompt('accept')}>
                Accept
              </button>
            )}
            {editor && ['REQUESTED', 'CHANGE_PROPOSED'].includes(d.status) && (
              <>
                <button type="button" className="button secondary" onClick={() => setPrompt('propose')}>
                  Propose a change
                </button>
                <button type="button" className="button secondary" onClick={() => setPrompt('decline')}>
                  Decline
                </button>
              </>
            )}
            {reviewer && d.status === 'AWAITING_DEPOSIT' && d.transfer_method_id && (
              <button type="button" className="button primary" onClick={() => setPrompt('verify')}>
                Verify bank transfer
              </button>
            )}
            {editor && d.status === 'AWAITING_DEPOSIT' && (
              <button type="button" className="button secondary" onClick={() => setPrompt('cancel')}>
                Cancel request
              </button>
            )}
            <button
              type="button"
              className="button secondary small"
              onClick={() =>
                void navigator.clipboard?.writeText(d.status_url).then(
                  () => setCopied(true),
                  () => setCopied(false),
                )
              }
            >
              <Copy size={14} aria-hidden="true" />{' '}
              {copied ? 'Status link copied' : 'Copy customer status link'}
            </button>
          </div>
          {d.payments.length > 0 && (
            <p className="pos-muted">
              Online payments: {d.payments.map((p) => `${p.number} ${p.status.toLowerCase()}`).join(', ')}
            </p>
          )}
          <ol className="cake-timeline" aria-label="History">
            {d.events.map((e, i) => (
              <li key={i}>
                <span>
                  {text(e.kind).toLowerCase().replaceAll('_', ' ')}
                  {e.note ? `: ${e.note}` : ''}
                  {e.actor ? ` · ${e.actor}` : ''}
                </span>
                <time dateTime={e.created_at}>{when(e.created_at)}</time>
              </li>
            ))}
          </ol>
        </div>
      )}
      {d && prompt === 'accept' && (
        <PosDialog
          title={`Accept ${d.number}`}
          subtitle="The customer is asked to pay the deposit."
          submit="Accept"
          onClose={() => setPrompt(null)}
          run={async (f, key) => {
            await acceptRequest(d.id, str(f, 'note'), key);
            await done(`${d.number} accepted. The customer can now pay the deposit.`);
          }}
        >
          <label>
            Note for the customer (optional)
            <input name="note" maxLength={400} autoComplete="off" />
          </label>
        </PosDialog>
      )}
      {d && prompt === 'decline' && (
        <ReasonDialog
          title={`Decline ${d.number}`}
          submit="Decline"
          label="Reason (sent to the customer)"
          onClose={() => setPrompt(null)}
          run={async (reason, key) => {
            await declineRequest(d.id, reason, key);
            await done(`${d.number} declined.`);
          }}
        />
      )}
      {d && prompt === 'cancel' && (
        <ReasonDialog
          title={`Cancel ${d.number}`}
          submit="Cancel request"
          onClose={() => setPrompt(null)}
          run={async (reason, key) => {
            await cancelRequest(d.id, reason, key);
            await done(`${d.number} cancelled.`);
          }}
        />
      )}
      {d && prompt === 'propose' && <ProposeDialog request={d} onClose={() => setPrompt(null)} done={done} />}
      {d && prompt === 'verify' && <VerifyDialog request={d} onClose={() => setPrompt(null)} done={done} />}
    </Overlay>
  );
}

function ProposeDialog({
  request,
  onClose,
  done,
}: {
  request: RequestDetail;
  onClose: () => void;
  done: (message: string) => Promise<void>;
}) {
  return (
    <PosDialog
      title={`Propose a change to ${request.number}`}
      subtitle="The customer accepts it on the status page, or cancels the request."
      submit="Send proposal"
      onClose={onClose}
      run={async (f, key) => {
        const price = str(f, 'price');
        const date = str(f, 'date');
        const time = str(f, 'time');
        await proposeChange(
          request.id,
          {
            price: price ? Number(price) : null,
            pickupDate: date || null,
            pickupTime: time || null,
            note: str(f, 'note'),
          },
          key,
        );
        await done(`Proposal sent for ${request.number}.`);
      }}
    >
      <label>
        New price (leave empty to keep {text(request.price)})
        <input name="price" type="number" min="0.01" step="0.01" inputMode="decimal" />
      </label>
      <label>
        New pickup date (optional)
        <input name="date" type="date" />
      </label>
      <label>
        New pickup time (optional)
        <input name="time" type="time" step={900} />
      </label>
      <label>
        Why (sent to the customer)
        <input name="note" required minLength={3} maxLength={400} autoComplete="off" />
      </label>
    </PosDialog>
  );
}

function VerifyDialog({
  request,
  onClose,
  done,
}: {
  request: RequestDetail;
  onClose: () => void;
  done: (message: string) => Promise<void>;
}) {
  const lines = useStatementLines(request.id, true);
  const items = lines.data?.items ?? [];
  return (
    <PosDialog
      title={`Verify the deposit for ${request.number}`}
      subtitle={`Pick the bank statement credit for the deposit of ${text(request.deposit_amount)} (reference ${request.bank_reference}).`}
      submit="Verify and book the cake"
      wide
      disabled={!items.length}
      onClose={onClose}
      run={async (f, key) => {
        await verifyTransfer(request.id, str(f, 'line'), str(f, 'note'), key);
        await done(`Deposit verified: ${request.number} is now a cake order.`);
      }}
    >
      {lines.isPending && <p role="status">Loading statement lines…</p>}
      {lines.isError && <p className="form-error">{lines.error.message}</p>}
      {lines.data && !items.length && (
        <p className="pos-muted">
          No unmatched credit on the transfer account fits. Import the latest bank statement.
        </p>
      )}
      {items.map((l, i) => (
        <label key={l.id} className="pay-check">
          <input type="radio" name="line" value={l.id} defaultChecked={i === 0} required />
          {l.date} · <Money value={l.amount} /> · {l.description}
          {l.reference ? ` · ${l.reference}` : ''}
          {l.reference_matched ? ' · reference matches' : ''}
          {!l.within_tolerance ? ' · amount differs' : ''}
        </label>
      ))}
      <label>
        Note (optional)
        <input name="note" maxLength={400} autoComplete="off" />
      </label>
    </PosDialog>
  );
}

// ------------------------------------------------------------------ the order page

const DAYS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];

/** The QR poster for the counter: the shop's name, the order page's QR code and the words in three languages. */
export function posterHtml(shopName: string, url: string) {
  const matrix = qrEncode(url);
  const box = matrix.size + 8;
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><title>${escapeHtml(shopName)}</title>
<style>body{font-family:system-ui,sans-serif;text-align:center;margin:40px}h1{font-size:28px;margin:0 0 8px}
p{font-size:18px;margin:6px 0}svg{width:320px;height:320px;margin:24px auto;display:block}.url{font-family:monospace;font-size:14px;word-break:break-all}</style>
</head><body><h1>${escapeHtml(shopName)}</h1><p>Order your cake online</p><p lang="si">ඔබේ කේක් එක ඔන්ලයින් ඇණවුම් කරන්න</p>
<p lang="ta">உங்கள் கேக்கை ஆன்லைனில் ஆர்டர் செய்யுங்கள்</p>
<svg viewBox="0 0 ${box} ${box}" shape-rendering="crispEdges"><rect width="${box}" height="${box}" fill="#fff"/><path d="${qrPath(matrix)}" fill="#000"/></svg>
<p class="url">${escapeHtml(url)}</p></body></html>`;
}

function OrderPagePane() {
  const { can } = useWorkspace();
  const setup = useSetup();
  const editor = can(...EDITOR_ROLES);
  if (setup.isPending) return <p role="status">Loading the order page…</p>;
  if (setup.isError)
    return (
      <p role="alert" className="form-error">
        The order page could not be loaded: {setup.error.message}
      </p>
    );
  return (
    <section className="pos-pane-body" aria-label="Online order page">
      <LinkPanel view={setup.data} editor={editor} />
      <SettingsForm view={setup.data} editor={editor} />
      <ProductsPanel view={setup.data} editor={editor} />
    </section>
  );
}

function LinkPanel({ view, editor }: { view: SetupView; editor: boolean }) {
  const { notify } = useWorkspace();
  const refresh = useOnlineCakesRefresh();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const url = view.slug_url ?? view.share_url;
  const name = view.settings.shop_name || 'Our cakes';
  if (!view.configured)
    return <p className="pos-muted">Save the settings below to create the order page and its link.</p>;
  async function rotate() {
    setBusy(true);
    setError('');
    try {
      await rotateLink(newRequestKey());
      await refresh();
      notify('A new share link was made; the previous one no longer opens the page.');
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <div className="online-cakes-link">
      {url && <QrCode value={url} size={160} label={`QR code for ${url}`} />}
      <div className="online-cakes-link-text">
        <strong>{view.settings.enabled ? 'The order page is on' : 'The order page is off'}</strong>
        {view.slug_url && (
          <label>
            Page address
            <input readOnly value={view.slug_url} onFocus={(e) => e.target.select()} />
          </label>
        )}
        {view.share_url && (
          <label>
            Share link
            <input readOnly value={view.share_url} onFocus={(e) => e.target.select()} />
          </label>
        )}
        <div className="pos-toolbar">
          {url && (
            <button
              type="button"
              className="button secondary small"
              onClick={() => void navigator.clipboard?.writeText(url)}
            >
              <Copy size={14} aria-hidden="true" /> Copy link
            </button>
          )}
          {url && (
            <button
              type="button"
              className="button secondary small"
              onClick={() => printHtml(posterHtml(name, url))}
            >
              <Printer size={14} aria-hidden="true" /> Print QR poster
            </button>
          )}
          {editor && (
            <button
              type="button"
              className="button secondary small"
              disabled={busy}
              onClick={() => void rotate()}
            >
              {busy && <LoaderCircle className="spin" size={14} />} New share link
            </button>
          )}
        </div>
        {error && <p className="form-error">{error}</p>}
        {!view.online_payments_ready && (
          <p className="pos-muted">
            Online deposits need PayHere set up under Online payments. Until then customers pay by bank
            transfer.
          </p>
        )}
      </div>
    </div>
  );
}

function SettingsForm({ view, editor }: { view: SetupView; editor: boolean }) {
  const { notify } = useWorkspace();
  const refresh = useOnlineCakesRefresh();
  const s = view.settings;
  const [kind, setKind] = useState(s.deposit_kind);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const f = new FormData(e.currentTarget);
    const n = (name: string) => Number(str(f, name));
    const optional = (name: string) => (str(f, name) ? n(name) : null);
    setPending(true);
    setError('');
    try {
      await saveSettings(
        {
          enabled: f.get('enabled') === 'on',
          slug: str(f, 'slug').toLowerCase(),
          shopName: str(f, 'shopName'),
          intro: str(f, 'intro'),
          registerId: str(f, 'registerId'),
          leadDays: n('leadDays'),
          maxDaysAhead: n('maxDaysAhead'),
          openDays: DAYS.map((_, i) => (f.get(`day${i + 1}`) === 'on' ? String(i + 1) : '')).join(''),
          opensAt: str(f, 'opensAt'),
          closesAt: str(f, 'closesAt'),
          slotMinutes: n('slotMinutes'),
          dailyLimit: optional('dailyLimit'),
          hourlyLimit: n('hourlyLimit'),
          depositKind: kind,
          depositPercent: kind === 'PERCENT' ? n('depositPercent') : Number(s.deposit_percent ?? 50),
          depositFixed: kind === 'FIXED' ? optional('depositFixed') : null,
          messageMax: n('messageMax'),
          messagePrice: n('messagePrice'),
          payhere: f.get('payhere') === 'on',
          transferMethodId: str(f, 'transferMethodId'),
          bankInstructions: str(f, 'bankInstructions'),
        },
        newRequestKey(),
      );
      await refresh();
      notify('Online order settings saved.');
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setPending(false);
    }
  }
  return (
    <form onSubmit={(e) => void submit(e)} aria-label="Order page settings">
      <fieldset className="pos-form" disabled={!editor || pending}>
        <legend>Settings</legend>
        <label className="pay-check">
          <input type="checkbox" name="enabled" defaultChecked={s.enabled} /> Take cake orders online
        </label>
        <label>
          Page address /order/…
          <input
            name="slug"
            defaultValue={s.slug ?? ''}
            pattern="[a-z0-9][a-z0-9\-]{1,38}[a-z0-9]"
            maxLength={40}
            placeholder="your-shop"
          />
        </label>
        <label>
          Shop name on the page
          <input name="shopName" defaultValue={s.shop_name ?? ''} maxLength={80} />
        </label>
        <label>
          Welcome text
          <textarea name="intro" defaultValue={s.intro ?? ''} maxLength={400} rows={2} />
        </label>
        <label>
          Shop (register) whose cake orders these become
          <select name="registerId" defaultValue={s.register_id ?? ''}>
            <option value="">Choose a register</option>
            {view.registers
              .filter((r) => r.active || r.id === s.register_id)
              .map((r) => (
                <option key={r.id} value={r.id}>
                  {r.code} {r.name} ({r.warehouse_name})
                </option>
              ))}
          </select>
        </label>
        <fieldset>
          <legend>Open days</legend>
          {DAYS.map((day, i) => (
            <label key={day} className="pay-check">
              <input
                type="checkbox"
                name={`day${i + 1}`}
                defaultChecked={s.open_days.includes(String(i + 1))}
              />{' '}
              {day}
            </label>
          ))}
        </fieldset>
        <label>
          Pickups from
          <input name="opensAt" type="time" defaultValue={s.opens_at} required />
        </label>
        <label>
          Pickups until
          <input name="closesAt" type="time" defaultValue={s.closes_at} required />
        </label>
        <label>
          Pickup slot (minutes)
          <select name="slotMinutes" defaultValue={String(s.slot_minutes)}>
            {[15, 30, 60].map((m) => (
              <option key={m} value={m}>
                {m}
              </option>
            ))}
          </select>
        </label>
        <label>
          Notice (days, unless a cake sets its own)
          <input name="leadDays" type="number" min={0} max={60} defaultValue={s.lead_days} required />
        </label>
        <label>
          Orders taken up to (days ahead)
          <input
            name="maxDaysAhead"
            type="number"
            min={1}
            max={365}
            defaultValue={s.max_days_ahead}
            required
          />
        </label>
        <label>
          Cakes per day at most (empty: no limit)
          <input name="dailyLimit" type="number" min={1} max={500} defaultValue={s.daily_limit ?? ''} />
        </label>
        <label>
          Requests per hour at most (spam guard)
          <input name="hourlyLimit" type="number" min={1} max={500} defaultValue={s.hourly_limit} required />
        </label>
        <fieldset>
          <legend>Deposit</legend>
          <label className="pay-check">
            <input type="radio" checked={kind === 'PERCENT'} onChange={() => setKind('PERCENT')} /> A
            percentage
          </label>
          <label className="pay-check">
            <input type="radio" checked={kind === 'FIXED'} onChange={() => setKind('FIXED')} /> A fixed amount
          </label>
          {kind === 'PERCENT' ? (
            <label>
              Percent of the price
              <input
                name="depositPercent"
                type="number"
                min={1}
                max={100}
                step="0.01"
                defaultValue={text(s.deposit_percent)}
                required
              />
            </label>
          ) : (
            <label>
              Amount (Rs.)
              <input
                name="depositFixed"
                type="number"
                min="0.01"
                step="0.01"
                defaultValue={text(s.deposit_fixed)}
                required
              />
            </label>
          )}
        </fieldset>
        <label>
          Message on the cake: characters at most (0: no messages)
          <input name="messageMax" type="number" min={0} max={120} defaultValue={s.message_max} required />
        </label>
        <label>
          Message price (Rs.)
          <input
            name="messagePrice"
            type="number"
            min={0}
            step="0.01"
            defaultValue={text(s.message_price)}
            required
          />
        </label>
        <label className="pay-check">
          <input
            type="checkbox"
            name="payhere"
            defaultChecked={s.payhere}
            disabled={!view.online_payments_ready}
          />{' '}
          Deposit online with PayHere
        </label>
        <label>
          Bank transfer deposits to
          <select name="transferMethodId" defaultValue={s.transfer_method_id ?? ''}>
            <option value="">No bank transfers</option>
            {view.transfer_methods
              .filter((m) => m.enabled || m.id === s.transfer_method_id)
              .map((m) => (
                <option key={m.id} value={m.id}>
                  {m.name} ({m.bank_name} ··{m.account_last4})
                </option>
              ))}
          </select>
        </label>
        <label>
          Bank transfer instructions for the customer
          <textarea
            name="bankInstructions"
            defaultValue={s.bank_instructions ?? ''}
            maxLength={400}
            rows={2}
          />
        </label>
        {error && (
          <p role="alert" className="form-error">
            {error}
          </p>
        )}
        {editor && (
          <div className="pos-toolbar">
            <button className="button primary">
              {pending && <LoaderCircle className="spin" size={15} />} Save settings
            </button>
          </div>
        )}
      </fieldset>
    </form>
  );
}

function ProductsPanel({ view, editor }: { view: SetupView; editor: boolean }) {
  const [open, setOpen] = useState<StaffProduct | 'new' | null>(null);
  const columns: Column[] = [
    { label: 'Code', key: 'code' },
    { label: 'Cake', key: 'name' },
    {
      label: 'Sizes',
      render: (r) =>
        ((r.options as unknown as Options).sizes ?? []).map((s) => `${s.label} ${text(s.price)}`).join(', '),
    },
    { label: 'Notice', render: (r) => (r.lead_days == null ? 'shop default' : `${text(r.lead_days)} days`) },
    { label: 'Item', render: (r) => text(r.item_sku) },
    { label: 'On the page', render: (r) => (r.active ? 'Yes' : 'No') },
  ];
  return (
    <div>
      <div className="pos-toolbar">
        <strong>Cakes on the page</strong>
        <span className="pos-spacer" />
        {editor && (
          <button type="button" className="button secondary small" onClick={() => setOpen('new')}>
            <Plus size={14} aria-hidden="true" /> Add a cake
          </button>
        )}
      </div>
      {!view.products.length ? (
        <p className="pos-muted">
          No cakes yet. Add the cakes customers can order, with their sizes and prices.
        </p>
      ) : (
        <Table
          label="Cakes on the order page"
          rows={view.products as unknown as Row[]}
          columns={columns}
          onRow={editor ? (r) => setOpen(view.products.find((p) => p.id === r.id) ?? null) : undefined}
        />
      )}
      {open && <ProductDialog product={open === 'new' ? null : open} onClose={() => setOpen(null)} />}
    </div>
  );
}

const GROUP_LABEL: Record<Group, string> = {
  sizes: 'Sizes (price, quantity of the linked item)',
  shapes: 'Shapes (extra)',
  flavours: 'Flavours (extra)',
  fillings: 'Fillings (extra)',
  icings: 'Icing colours (extra, colour)',
};

/** One option per line: `CODE | Label | amount` (sizes also `| quantity`, icings `| #rrggbb`). */
export function optionsText(options: Options, group: Group) {
  return (options[group] ?? [])
    .map((o) =>
      [
        o.code,
        o.label,
        text(group === 'sizes' ? o.price : o.extra),
        ...(o.colour ? [o.colour] : []),
        ...(group === 'sizes' && o.quantity != null && o.quantity !== '' ? [text(o.quantity)] : []),
      ].join(' | '),
    )
    .join('\n');
}

export function parseOptions(lines: string, group: Group): OptionRow[] {
  return lines
    .split('\n')
    .map((line) => line.split('|').map((part) => part.trim()))
    .filter((parts) => parts.some(Boolean))
    .map(([code = '', label = '', amount = '', fourth]) => ({
      code: code.toUpperCase(),
      label,
      ...(group === 'sizes' ? { price: amount } : { extra: amount || '0' }),
      ...(group === 'icings' && fourth ? { colour: fourth } : {}),
      ...(group === 'sizes' && fourth ? { quantity: fourth } : {}),
    }));
}

function ProductDialog({ product, onClose }: { product: StaffProduct | null; onClose: () => void }) {
  const { notify } = useWorkspace();
  const refresh = useOnlineCakesRefresh();
  const options = product?.options ?? { sizes: [{ code: '1KG', label: '1 kg', price: '' }] };
  return (
    <PosDialog
      title={product ? `Edit ${product.name}` : 'Add a cake'}
      subtitle="One option per line: CODE | Name | amount. A size can add | quantity (how many of the linked item the bake plan counts, e.g. 2 for a 2 kg cake of a 1 kg item); an icing colour | #rrggbb."
      submit="Save cake"
      wide
      onClose={onClose}
      run={async (f, key) => {
        const parsed: Options = {};
        for (const group of GROUPS) parsed[group] = parseOptions(str(f, group), group);
        const lead = str(f, 'leadDays');
        await saveProduct(
          product?.id ?? null,
          {
            code: str(f, 'code').toUpperCase(),
            name: str(f, 'name'),
            description: str(f, 'description'),
            itemId: product?.item_id ?? '',
            leadDays: lead ? Number(lead) : null,
            options: parsed,
            active: f.get('active') === 'on',
            sortOrder: Number(str(f, 'sortOrder') || 0),
          },
          key,
        );
        await refresh();
        notify(`${str(f, 'name')} saved.`);
      }}
    >
      <label>
        Code
        <input
          name="code"
          defaultValue={product?.code ?? ''}
          required
          pattern="[A-Za-z0-9][A-Za-z0-9\-]{1,19}"
          maxLength={20}
        />
      </label>
      <label>
        Name
        <input name="name" defaultValue={product?.name ?? ''} required minLength={2} maxLength={80} />
      </label>
      <label>
        Description
        <input name="description" defaultValue={product?.description ?? ''} maxLength={400} />
      </label>
      <label>
        Notice in days (empty: the shop's default)
        <input name="leadDays" type="number" min={0} max={60} defaultValue={product?.lead_days ?? ''} />
      </label>
      <label>
        Order on the page
        <input name="sortOrder" type="number" min={0} max={9999} defaultValue={product?.sort_order ?? 0} />
      </label>
      <label className="pay-check">
        <input type="checkbox" name="active" defaultChecked={product?.active ?? true} /> Show on the order
        page
      </label>
      <div className="online-cakes-options">
        {GROUPS.map((group) => (
          <label key={group}>
            {GROUP_LABEL[group]}
            <textarea
              name={group}
              defaultValue={optionsText(options, group)}
              required={group === 'sizes'}
              rows={group === 'sizes' ? 4 : 3}
            />
          </label>
        ))}
      </div>
      {product?.item_sku && (
        <p className="pos-muted">Linked to item {product.item_sku} (its photo shows on the page).</p>
      )}
    </PosDialog>
  );
}
