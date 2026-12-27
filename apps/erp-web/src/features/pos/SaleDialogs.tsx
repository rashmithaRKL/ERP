import { useDeferredValue, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ScanBarcode, Scale } from 'lucide-react';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { POS, qs } from './api';
import { validQuantity } from './cart';
import type { Entry } from './cart';
import { posMoney } from './money';
import { toEntry } from './sale';
import { Money } from './shared';
import { useLocale } from '../i18n/LocaleProvider';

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
  const { t } = useLocale();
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
      title={t('Weight-based sale')}
      subtitle={t('Scan the scale label, or enter the weight by hand')}
      onClose={onClose}
    >
      <form className="pos-form" onSubmit={scanLabel}>
        <label>
          {t('Scale label barcode')}
          <span className="pos-sale-inline">
            <input
              value={label}
              onChange={(event) => setLabel(event.target.value)}
              inputMode="numeric"
              autoComplete="off"
              data-pos-scan="accept"
              maxLength={40}
              disabled={busy || !online}
            />
            <button type="submit" className="button primary" disabled={busy || !online || !label.trim()}>
              <ScanBarcode size={16} aria-hidden="true" /> {t('Add')}
            </button>
          </span>
        </label>
      </form>
      <div className="pos-form pos-sale-divider">
        {!picked && (
          <label>
            {t('Item sold by weight')}
            <input
              type="search"
              placeholder={t('Search by name or SKU')}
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
                    {text(row.sku)} · {t('per {unit}', { unit: text(row.unit) })}
                  </small>
                  <span className="pos-price">
                    <Money value={row.unit_price} />
                  </span>
                </button>
              ))}
            {catalog.isSuccess && !catalog.data.items.length && (
              <p className="pos-muted">{t('No matching items.')}</p>
            )}
          </div>
        )}
        {picked && (
          <>
            <p>
              <strong>{text(picked.name)}</strong> · {posMoney(picked.unit_price)}{' '}
              {t('per {unit}', { unit: text(picked.unit) })}{' '}
              <button type="button" className="button secondary" onClick={() => setPicked(null)}>
                {t('Change item')}
              </button>
            </p>
            <label>
              {t('Weight ({unit})', { unit: text(picked.unit) })}
              <input
                inputMode="decimal"
                autoComplete="off"
                value={weight}
                onChange={(event) => setWeight(event.target.value)}
                aria-describedby="pos-weight-hint"
              />
            </label>
            <p id="pos-weight-hint" className="pos-muted">
              {t('Up to six decimals, as shown on the scale.')}
            </p>
          </>
        )}
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        {!online && <p role="status">{t('Reconnect to look up items.')}</p>}
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" onClick={onClose}>
          {t('Cancel')}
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
          <Scale size={16} aria-hidden="true" /> {t('Add to sale')}
        </button>
      </div>
    </Overlay>
  );
}
