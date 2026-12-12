import { useDeferredValue, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Banknote, FileText, Lock, LogIn, ScanBarcode, Scale } from 'lucide-react';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { POS, qs } from './api';
import type { Till } from './api';
import { validQuantity } from './cart';
import type { Entry } from './cart';
import { posMoney } from './money';
import { toEntry } from './sale';
import { Money } from './shared';

/**
 * Weight-based sale (V88 labels): scan the scale's printed label, which carries the weight, or pick a priced item and
 * key in the weight read from the scale. Both add an exact quantity in the item's selling unit to the cart.
 */
export function WeightSale({
  registerId,
  online,
  onAdd,
  onClose,
}: {
  registerId: string;
  online: boolean;
  onAdd: (entry: Entry, quantity: string) => void;
  onClose: () => void;
}) {
  const [label, setLabel] = useState('');
  const [query, setQuery] = useState('');
  const [picked, setPicked] = useState<Row | null>(null);
  const [weight, setWeight] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const search = useDeferredValue(query.trim());
  const catalog = useQuery({
    queryKey: [POS, 'catalog', registerId, search, 20],
    queryFn: ({ signal }) =>
      request<{ items: Row[] }>(
        '/pos/catalog' + qs({ registerId, q: search, limit: 20 }),
        undefined,
        undefined,
        {
          signal,
        },
      ),
    enabled: online && !!search && !picked,
  });

  async function scanLabel(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const code = label.trim();
    if (!code || busy || !online) return;
    setBusy(true);
    setError('');
    try {
      const found = await request<Row>('/pos/scan' + qs({ registerId, code }));
      onAdd(toEntry(found), text(found.quantity ?? 1));
      onClose();
    } catch (problem) {
      setError((problem as Error).message);
    } finally {
      setBusy(false);
    }
  }

  const quantity = validQuantity(weight);
  return (
    <Overlay
      title="Weight-based sale"
      subtitle="Scan the scale label, or enter the weight by hand"
      onClose={onClose}
    >
      <form className="pos-form" onSubmit={scanLabel}>
        <label>
          Scale label barcode
          <span className="pos-sale-inline">
            <input
              value={label}
              onChange={(event) => setLabel(event.target.value)}
              inputMode="numeric"
              autoComplete="off"
              maxLength={40}
              disabled={busy || !online}
            />
            <button type="submit" className="button primary" disabled={busy || !online || !label.trim()}>
              <ScanBarcode size={16} aria-hidden="true" /> Add
            </button>
          </span>
        </label>
      </form>
      <div className="pos-form pos-sale-divider">
        {!picked && (
          <label>
            Item sold by weight
            <input
              type="search"
              placeholder="Search by name or SKU"
              value={query}
              onChange={(event) => setQuery(event.target.value)}
              disabled={!online}
            />
          </label>
        )}
        {!picked && catalog.isError && <p role="alert">{catalog.error.message}</p>}
        {!picked && (
          <div className="pos-results">
            {(catalog.data?.items ?? [])
              .filter((row) => row.item_id)
              .map((row) => (
                <button
                  key={`${text(row.item_id)}:${text(row.unit)}`}
                  type="button"
                  className="pos-result"
                  onClick={() => {
                    setPicked(row);
                    setWeight('');
                  }}
                >
                  <strong>{text(row.name)}</strong>
                  <small>
                    {text(row.sku)} · per {text(row.unit)}
                  </small>
                  <span className="pos-price">
                    <Money value={row.unit_price} />
                  </span>
                </button>
              ))}
            {catalog.isSuccess && !catalog.data.items.length && (
              <p className="pos-muted">No matching items.</p>
            )}
          </div>
        )}
        {picked && (
          <>
            <p>
              <strong>{text(picked.name)}</strong> · {posMoney(picked.unit_price)} per {text(picked.unit)}{' '}
              <button type="button" className="button secondary" onClick={() => setPicked(null)}>
                Change item
              </button>
            </p>
            <label>
              Weight ({text(picked.unit)})
              <input
                inputMode="decimal"
                autoComplete="off"
                value={weight}
                onChange={(event) => setWeight(event.target.value)}
                aria-describedby="pos-weight-hint"
              />
            </label>
            <p id="pos-weight-hint" className="pos-muted">
              Up to six decimals, as shown on the scale.
            </p>
          </>
        )}
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        {!online && <p role="status">Reconnect to look up items.</p>}
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" onClick={onClose}>
          Cancel
        </button>
        <button
          type="button"
          className="button primary"
          disabled={!picked || !quantity}
          onClick={() => {
            if (!picked || !quantity) return;
            onAdd(toEntry(picked), weight.trim());
            onClose();
          }}
        >
          <Scale size={16} aria-hidden="true" /> Add to sale
        </button>
      </div>
    </Overlay>
  );
}

/**
 * My Shift: the cashier's counter and session in one place (open the session, drawer cash in / out, X report, close
 * and count), each opening the till's existing dialog.
 */
export function MyShift({
  till,
  registerId,
  locked,
  online,
  cartEmpty,
  onRegister,
  onOpenSession,
  onCash,
  onXReport,
  onCloseSession,
  onClose,
}: {
  till: Till;
  registerId: string;
  locked: boolean;
  online: boolean;
  cartEmpty: boolean;
  onRegister: (id: string) => void;
  onOpenSession: () => void;
  onCash: () => void;
  onXReport: () => void;
  onCloseSession: () => void;
  onClose: () => void;
}) {
  const session = till.session;
  const mine = !!session && till.session_is_mine === true;
  return (
    <Overlay title="My shift" subtitle={text(till.register?.name)} onClose={onClose} focusFirstField={false}>
      <div className="pos-form">
        {till.registers.length > 1 && (
          <label>
            Counter
            <select value={registerId} disabled={locked} onChange={(event) => onRegister(event.target.value)}>
              {till.registers.map((register) => (
                <option key={register.id} value={register.id}>
                  {text(register.name)}
                </option>
              ))}
            </select>
          </label>
        )}
        {session ? (
          <dl className="pos-sale-facts">
            <dt>Session</dt>
            <dd>{text(session.number)}</dd>
            <dt>Cashier</dt>
            <dd>{text(session.cashier)}</dd>
            <dt>Business date</dt>
            <dd>{text(session.business_date)}</dd>
            <dt>Opening cash</dt>
            <dd>
              <Money value={session.opening_float} />
            </dd>
            <dt>Parked bills</dt>
            <dd>{till.parked.length}</dd>
          </dl>
        ) : (
          <p className="pos-muted">No session is open on this counter.</p>
        )}
        {session && !mine && (
          <p className="pos-muted">This session belongs to another cashier. Choose another counter.</p>
        )}
        <div className="pos-sale-shift-actions">
          {!session && (
            <button
              type="button"
              className="button primary"
              disabled={locked || !online}
              onClick={onOpenSession}
            >
              <LogIn size={18} aria-hidden="true" /> Open session
            </button>
          )}
          {mine && (
            <>
              <button
                type="button"
                className="button secondary"
                disabled={locked || !online}
                onClick={onCash}
              >
                <Banknote size={18} aria-hidden="true" /> Cash in / out
              </button>
              <button type="button" className="button secondary" disabled={!online} onClick={onXReport}>
                <FileText size={18} aria-hidden="true" /> X report
              </button>
              <button
                type="button"
                className="button secondary"
                disabled={locked || !online || !cartEmpty}
                title={cartEmpty ? undefined : 'Finish, park or cancel the current sale first'}
                onClick={onCloseSession}
              >
                <Lock size={18} aria-hidden="true" /> Close session
              </button>
            </>
          )}
        </div>
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" onClick={onClose}>
          Done
        </button>
      </div>
    </Overlay>
  );
}
