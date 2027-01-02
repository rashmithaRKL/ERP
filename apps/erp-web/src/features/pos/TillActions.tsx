import type { ReactNode } from 'react';
import { useRef, useState } from 'react';
import { Banknote, ChartColumn, Layers, LogOut, CirclePause } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { serverCents } from '../receivables/money';
import { printHtml } from '../receivables/statement';
import { MANAGERS, usePosRefresh } from './api';
import type { Till } from './api';
import { cartBody, cartFromBody, cartProblem, emptyCart } from './cart';
import type { Approval, Cart } from './cart';
import { noSaleRequirement, withApproval } from './controls';
import { OverrideDialog, useAsk } from './OverrideDialog';
import { drawerTicketHtml } from './receipt';
import { Money, PosDialog, str } from './shared';
import { RECOVERY_REASON_MAX, recoveryReasonProblem, shiftBlock } from './shiftRecovery';
import { useLocale } from '../i18n/LocaleProvider';

export function CloseSession({
  sessionId,
  methods,
  recovery = false,
  onClose,
  onDone,
}: {
  sessionId: string;
  methods: Row[];
  recovery?: boolean;
  onClose: () => void;
  onDone: () => void;
}) {
  const { t } = useLocale();
  const counted = methods.filter((method) => ['CASH', 'CARD', 'BANK'].includes(text(method.type)));
  return (
    <PosDialog
      title={recovery ? t('Recover earlier-day shift') : t('Close register session')}
      subtitle={
        recovery
          ? t(
              'Enter the counted amounts and why the shift remained open. The recovery posts on the current open accounting date once complete.',
            )
          : t('Enter the amounts you counted. The expected cash appears after you submit.')
      }
      submit={t('Submit count')}
      onClose={onClose}
      disabled={!counted.some((method) => method.type === 'CASH')}
      run={async (form, key) => {
        const problem = recovery ? recoveryReasonProblem(str(form, 'note'), t) : null;
        if (problem) throw new Error(problem);
        const counts = counted
          .filter((method) => str(form, method.id))
          .map((method) => ({
            methodId: method.id,
            counted: str(form, method.id),
          }));
        await request(
          `/pos/sessions/${encodeURIComponent(sessionId)}/${recovery ? 'recover' : 'close'}`,
          { counts, note: str(form, 'note') || null },
          key,
        );
        onDone();
      }}
    >
      {counted.map((method) => (
        <label key={method.id}>
          {text(method.name)}
          <input name={method.id} type="number" min="0" step="0.01" required={method.type === 'CASH'} />
        </label>
      ))}
      <label>
        {recovery ? t('Recovery reason') : t('Note')}
        <textarea name="note" required={recovery} maxLength={RECOVERY_REASON_MAX} />
      </label>
    </PosDialog>
  );
}

type ParkBody = Parameters<typeof cartFromBody>[0];

export function ParkedSales({
  parkNow = false,
  embedded,
  till,
  sessionId,
  registerId,
  cart,
  onChange,
  onClose,
  onResume,
}: {
  /** F8: go straight to parking the current sale. */
  parkNow?: boolean;
  embedded?: boolean;
  till: Till;
  sessionId: string;
  registerId: string;
  cart: Cart;
  onChange: (cart: Cart) => void;
  onClose: () => void;
  onResume?: () => void;
}) {
  const { t } = useLocale();
  const [resumeId, setResumeId] = useState('');
  const [park, setPark] = useState(parkNow);
  const refresh = usePosRefresh();
  if (park)
    return (
      <PosDialog
        title={t('Park current sale')}
        submit={t('Park sale')}
        onClose={() => (embedded ? setPark(false) : onClose())}
        run={async (form, key) => {
          await request(
            '/pos/parked',
            { sessionId, note: str(form, 'note') || null, cart: cartBody(cart) },
            key,
          );
          onChange(emptyCart());
          void refresh();
        }}
      >
        <label>
          {t('Reference or note')} <input name="note" maxLength={120} />
        </label>
      </PosDialog>
    );

  if (resumeId)
    return (
      <PosDialog
        title={t('Resume parked sale')}
        submit={t('Resume sale')}
        onClose={() => (embedded ? setResumeId('') : onClose())}
        run={async (_form, key) => {
          const result = await request<{ id: string; cart: ParkBody }>(
            `/pos/parked/${encodeURIComponent(resumeId)}/resume`,
            {},
            key,
          );
          const restored = cartFromBody(result.cart, (line) => ({
            description: text(line.chargeCode || line.itemId),
            sku: '',
            listPrice: line.unitPrice,
            openPrice: false,
          }));
          // Save the cart before asking for display names. Resuming changes the parked row on the server.
          onChange({ ...restored, parkedId: result.id });
          try {
            const quote = await request<{ lines: Row[]; customer: Row | null }>(
              `/pos/registers/${encodeURIComponent(registerId)}/quote`,
              cartBody(restored),
            );
            const lines = restored.lines.map((line, index) => ({
              ...line,
              description: text(quote.lines[index]?.description) || line.description,
              listPrice: text(quote.lines[index]?.list_price) || line.listPrice,
            }));
            onChange({ ...restored, lines, customerName: text(quote.customer?.name), parkedId: result.id });
          } catch {
            // The cashier can update a restored cart whose items need attention.
          }
          void refresh();
          onResume?.();
        }}
      >
        <p>{t('The parked items will become the current sale.')}</p>
      </PosDialog>
    );

  const content = (
    <div className="pos-form">
      {cart.lines.length > 0 && (
        <p className="pos-muted">{t('Park or finish the current sale before resuming another.')}</p>
      )}
      {till.parked.length === 0 && (
        <p className="pos-muted">{t('There are no parked bills on this register.')}</p>
      )}
      {till.parked.length > 0 && (
        <ul className="pos-tiles">
          {till.parked.map((row) => (
            <li key={row.id}>
              <button
                type="button"
                className="pos-tile"
                disabled={cart.lines.length > 0}
                onClick={() => setResumeId(row.id)}
              >
                <span className="pos-tile-icon" aria-hidden="true">
                  <Layers size={18} />
                </span>
                <span>
                  <strong>{text(row.note) || t('Parked sale')}</strong>
                  <small>
                    {text(row.parked_by_name)} · {t('{count} items', { count: text(row.line_count) })}
                    {row.parked_at ? ` · ${text(row.parked_at).replace('T', ' ').slice(0, 16)}` : ''}
                  </small>
                </span>
                <Money value={row.total_amount} />
              </button>
            </li>
          ))}
        </ul>
      )}
      {cart.lines.length > 0 && (
        <button
          className="button primary"
          disabled={!!cartProblem(cart) || !!cart.parkedId}
          onClick={() => setPark(true)}
        >
          <CirclePause size={16} aria-hidden="true" />
          {t('Park current sale')}
        </button>
      )}
    </div>
  );
  if (embedded) return content;
  return (
    <Overlay title={t('Parked bills')} onClose={onClose}>
      {content}
    </Overlay>
  );
}

/**
 * V90 My shift: the cashier's open session at a glance with its drawer activity, X report and close-session actions
 * (the till opens the existing dialogs for each).
 */
export function MyShift({
  till,
  online,
  canClose,
  onCashMovement,
  onXReport,
  onCloseSession,
  onOpenSession,
  otherShift,
}: {
  till: Till;
  online: boolean;
  /** Closing needs an empty cart and no payment awaiting confirmation. */
  canClose: boolean;
  onCashMovement: () => void;
  onXReport: () => void;
  onCloseSession: () => void;
  onOpenSession: () => void;
  otherShift?: ReactNode;
}) {
  const { t } = useLocale();
  const { can } = useWorkspace();
  const session = till.session;
  const mine = !!session && till.session_is_mine === true;
  const block = shiftBlock(till, can(...MANAGERS), t);
  return (
    <div className="pos-form">
      {!session && !till.register_recovery_pending && (
        <div className="pos-shift-actions">
          {otherShift || (
            <>
              <p>{t('No session is open on this register.')}</p>
              <button type="button" className="button primary" disabled={!online} onClick={onOpenSession}>
                {t('Open session')}
              </button>
            </>
          )}
        </div>
      )}
      {block && <p>{block.body}</p>}
      {session && !mine && !block && (
        <p>
          {t("This register's session belongs to {cashier}.", {
            cashier: text(session.cashier) || t('another cashier'),
          })}
        </p>
      )}
      {session && (
        <dl className="pos-shift-facts">
          <div>
            <dt>{t('Session')}</dt>
            <dd>{text(session.number)}</dd>
          </div>
          <div>
            <dt>{t('Business date')}</dt>
            <dd>{text(session.business_date)}</dd>
          </div>
          <div>
            <dt>{t('Cashier')}</dt>
            <dd>{text(session.cashier)}</dd>
          </div>
          <div>
            <dt>{t('Opened')}</dt>
            <dd>{text(session.opened_at).replace('T', ' ').slice(0, 16)}</dd>
          </div>
          <div>
            <dt>{t('Opening cash')}</dt>
            <dd>
              <Money value={session.opening_float} />
            </dd>
          </div>
          <div>
            <dt>{t('Parked bills')}</dt>
            <dd>{till.parked.length}</dd>
          </div>
        </dl>
      )}
      {mine && (
        <div className="pos-shift-actions">
          <button
            className="button secondary"
            disabled={!online || till.session_stale}
            onClick={onCashMovement}
          >
            <Banknote size={18} aria-hidden="true" />
            {t('Drawer activity')}
          </button>
          <button className="button secondary" disabled={!online} onClick={onXReport}>
            <ChartColumn size={18} aria-hidden="true" />
            {t('X report')}
          </button>
          <button
            className="button secondary"
            disabled={!online || !canClose || till.session_stale}
            title={canClose ? undefined : t('Finish or park the current sale first')}
            onClick={onCloseSession}
          >
            <LogOut size={18} aria-hidden="true" />
            {t('Close session')}
          </button>
        </div>
      )}
      {mine && !canClose && (
        <p className="pos-muted">{t('Finish or park the current sale before closing the session.')}</p>
      )}
      {!online && <p role="status">{t('Reconnect to record drawer activity or close the session.')}</p>}
    </div>
  );
}

export function CashMovement({
  sessionId,
  registerId,
  registerName,
  receiptWidth,
  receiptLanguage,
  limit,
  noSaleApproval,
  onClose,
  onDone,
}: {
  sessionId: string;
  registerId: string;
  registerName: unknown;
  receiptWidth: unknown;
  /** V135: the register's receipt language, for the drawer slip. */
  receiptLanguage?: unknown;
  limit: unknown;
  /** V99: the register's `no_sale_requires_approval`. */
  noSaleApproval: boolean;
  onClose: () => void;
  onDone: () => void;
}) {
  const { t } = useLocale();
  const { user } = useWorkspace();
  const retryKey = useRef(newRequestKey());
  const noSale = useAsk(registerId);
  const [kind, setKind] = useState('IN');
  const [amount, setAmount] = useState('');
  const [reason, setReason] = useState('');
  const [asking, setAsking] = useState(false);
  const [approval, setApproval] = useState<Approval | null>(null);
  const [drawerRecord, setDrawerRecord] = useState('');
  const [simulated, setSimulated] = useState(false);
  if (drawerRecord) {
    return (
      <Overlay title={t('Drawer activity recorded')} subtitle={drawerRecord} onClose={onClose}>
        <div className="pos-form">
          <p>
            {t(
              'To open a printer-connected drawer, print the slip using your drawer-enabled printer profile.',
            )}
          </p>
          {simulated && <p role="status">{t('Simulated drawer opening')}</p>}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" onClick={onClose}>
            {t('Done')}
          </button>
          {user.tenant.demo && (
            <button
              type="button"
              className="button secondary"
              disabled={simulated}
              onClick={() => setSimulated(true)}
            >
              {t('Open demo drawer')}
            </button>
          )}
          <button
            type="button"
            className="button primary"
            onClick={() =>
              printHtml(drawerTicketHtml(registerName, receiptWidth, drawerRecord, receiptLanguage))
            }
          >
            {t('Print drawer slip')}
          </button>
        </div>
      </Overlay>
    );
  }
  if (asking)
    return (
      <OverrideDialog
        registerId={registerId}
        requirement={{
          action: 'CASH_OUT',
          subject: 'CASH_OUT',
          amount,
          reason: t('Cash out above the register limit'),
        }}
        onGranted={setApproval}
        onClose={() => setAsking(false)}
      />
    );
  async function record(key: string) {
    const path = `/pos/sessions/${encodeURIComponent(sessionId)}/cash`;
    if (kind !== 'NO_SALE')
      return request<{ number: string }>(path, { kind, amount, reason, overrideId: approval?.id }, key);
    const sent = await withApproval(
      (overrideId) =>
        request<{ number: string }>(
          path,
          { kind, amount: '0', reason, overrideId },
          overrideId ? retryKey.current : key,
        ),
      noSaleRequirement(sessionId),
      noSale.ask,
      noSaleApproval,
    );
    return sent?.result ?? null;
  }
  return (
    <>
      <PosDialog
        title={t('Drawer activity')}
        submit={kind === 'NO_SALE' && noSaleApproval ? t('Ask a supervisor') : t('Record activity')}
        onClose={onClose}
        closeOnSuccess={false}
        run={async (_form, key) => {
          if (kind === 'OUT' && serverCents(amount) > serverCents(limit) && !approval) {
            setAsking(true);
            return;
          }
          const recorded = await record(key);
          if (!recorded) return;
          onDone();
          if (kind === 'NO_SALE') setDrawerRecord(recorded.number);
          else onClose();
        }}
      >
        <label>
          {t('Activity')}{' '}
          <select
            value={kind}
            onChange={(event) => {
              setKind(event.target.value);
              setApproval(null);
            }}
          >
            <option value="IN">{t('Cash in')}</option>
            <option value="OUT">{t('Cash out')}</option>
            <option value="NO_SALE">{t('Open drawer without a sale')}</option>
          </select>
        </label>
        {kind !== 'NO_SALE' && (
          <label>
            {t('Amount')}{' '}
            <input
              type="number"
              min="0.01"
              step="0.01"
              value={amount}
              onChange={(event) => {
                setAmount(event.target.value);
                setApproval(null);
              }}
              required
            />
          </label>
        )}
        <label>
          {t('Reason')}{' '}
          <input
            minLength={3}
            maxLength={200}
            value={reason}
            onChange={(event) => setReason(event.target.value)}
            required
          />
        </label>
        {kind === 'NO_SALE' && noSaleApproval && (
          <p className="pos-muted">
            {t("This register needs a supervisor's approval to open the drawer without a sale.")}
          </p>
        )}
        {approval && <p>{t('Manager approval recorded. Confirm to post the cash movement.')}</p>}
      </PosDialog>
      {noSale.dialog}
    </>
  );
}
