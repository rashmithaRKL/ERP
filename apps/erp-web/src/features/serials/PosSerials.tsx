import { useEffect, useRef, useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { ScanBarcode } from 'lucide-react';
import { checkUnit, serialTracking } from './api';
import type { SerialTracking } from './api';
import { SerialEntryDialog } from './SerialEntryDialog';
import { expectedCount, serialListProblem, splitSerials } from './serials';
export { lineSerialProblem } from './serials';
import type { SerialFormat } from './serials';
import './serials.css';

/**
 * V112 (MB-6b) serial entry at the till and on returns. Kept out of the POS files so the till only renders these
 * components: the cart line carries `serials` (sent with `POST /pos/sales`), `serialTracked` and `serialFormat` (set
 * here once the item is known to be tracked; `cartProblem` then asks for one serial per unit before checkout).
 */

type SerialLine = {
  key: string;
  itemId: string | null;
  description: string;
  sku: string;
  quantity: string;
  serials?: string[];
  serialTracked?: boolean;
  serialFormat?: SerialFormat;
};

/** The cart's lines with their serial tracking applied; the same array when nothing changes. */
export function withTracking<L extends SerialLine>(lines: L[], tracking: Map<string, SerialTracking>): L[] {
  let changed = false;
  const next = lines.map((line) => {
    const t = line.itemId ? tracking.get(line.itemId) : undefined;
    if (!t || (line.serialTracked === t.tracked && (line.serialFormat ?? 'ANY') === t.format)) return line;
    changed = true;
    return { ...line, serialTracked: t.tracked, serialFormat: t.format };
  });
  return changed ? next : lines;
}

/**
 * Looks up whether each item in the cart is serial-tracked and marks its lines, in one cart change (so lines added
 * together are never lost to each other). Renders nothing.
 */
export function CartSerialTracking<L extends SerialLine, C extends { lines: L[] }>({
  cart,
  onChange,
}: {
  cart: C;
  onChange: (cart: C) => void;
}) {
  const latest = useRef(cart);
  latest.current = cart;
  const ids = [...new Set(cart.lines.map((l) => l.itemId).filter((id): id is string => !!id))]
    .sort()
    .join(',');
  useEffect(() => {
    if (!ids) return;
    let live = true;
    void Promise.allSettled(
      ids.split(',').map((id) => serialTracking(id).then((t) => [id, t] as const)),
    ).then((results) => {
      if (!live) return;
      const tracking = new Map(results.flatMap((r) => (r.status === 'fulfilled' ? [r.value] : [])));
      const current = latest.current;
      const lines = withTracking(current.lines, tracking);
      if (lines !== current.lines) onChange({ ...current, lines });
    });
    return () => {
      live = false;
    };
    // Keyed on the item set only: onChange is a new closure every render and the latest cart is read from the ref.
  }, [ids]);
  return null;
}

/** Count and "Scan serials" button under a tracked cart line. */
export function CartLineSerials({
  line,
  disabled,
  onChange,
}: {
  line: SerialLine;
  disabled?: boolean;
  onChange: (serials: string[]) => void;
}) {
  const [open, setOpen] = useState(false);
  if (!line.serialTracked) return null;
  const serials = line.serials ?? [];
  const expected = expectedCount(line.quantity);
  const done = expected !== null && serials.length === expected;
  return (
    <div className="serial-line">
      <span className={`serial-count ${done ? 'complete' : serials.length > (expected ?? 0) ? 'over' : ''}`}>
        {serials.length} of {expected ?? '?'} serial{expected === 1 ? '' : 's'}
      </span>
      <button
        type="button"
        className="button secondary small"
        disabled={disabled}
        aria-label={`Scan serials for ${line.description}`}
        onClick={() => setOpen(true)}
      >
        <ScanBarcode size={13} aria-hidden="true" />
        {serials.length ? 'Serials' : 'Scan serials'}
      </button>
      <AnimatePresence>
        {open && (
          <SerialEntryDialog
            item={`${line.sku} · ${line.description}`}
            quantity={line.quantity}
            initial={serials}
            format={line.serialFormat}
            check={(serial) =>
              checkUnit(serial, { itemId: line.itemId ?? undefined, statuses: ['IN_STOCK'] })
            }
            onConfirm={(next) => {
              onChange(next);
              setOpen(false);
            }}
            onClose={() => setOpen(false)}
          />
        )}
      </AnimatePresence>
    </div>
  );
}

/** Whether an item is serial-tracked, looked up after mount (renders as untracked until known). */
function useTracking(itemId: string | null | undefined) {
  const [tracking, setTracking] = useState<SerialTracking | null>(null);
  useEffect(() => {
    if (!itemId) return;
    let live = true;
    serialTracking(itemId)
      .then((t) => live && setTracking(t))
      .catch(() => {});
    return () => {
      live = false;
    };
  }, [itemId]);
  return tracking;
}

/**
 * Serial entry of one return line, inside the (uncontrolled) return form: the serials travel in a hidden input
 * `name`, read back with `returnSerials`. The quantity is read from the form's `quantityName` input when opened.
 */
export function ReturnLineSerials({
  name,
  quantityName,
  itemId,
  description,
}: {
  name: string;
  quantityName: string;
  itemId: string | null | undefined;
  description: string;
}) {
  const tracking = useTracking(itemId);
  const [serials, setSerials] = useState<string[]>([]);
  const [quantity, setQuantity] = useState<string | null>(null);
  if (!tracking?.tracked) return null;
  return (
    <span className="serial-line">
      <input type="hidden" name={name} value={serials.join('\n')} />
      <button
        type="button"
        className="button secondary small"
        aria-label={`Returned serials for ${description}`}
        onClick={(event) => {
          const field = event.currentTarget.form?.elements.namedItem(quantityName);
          setQuantity(field instanceof HTMLInputElement ? field.value || '0' : '0');
        }}
      >
        <ScanBarcode size={13} aria-hidden="true" />
        {serials.length ? `${serials.length} serial${serials.length === 1 ? '' : 's'}` : 'Scan serials'}
      </button>
      <AnimatePresence>
        {quantity !== null && (
          <SerialEntryDialog
            title="Returned serial numbers"
            item={description}
            quantity={quantity}
            initial={serials}
            format={tracking.format}
            check={(serial) => checkUnit(serial, { itemId: itemId ?? undefined, statuses: ['SOLD'] })}
            onConfirm={(next) => {
              setSerials(next);
              setQuantity(null);
            }}
            onClose={() => setQuantity(null)}
          />
        )}
      </AnimatePresence>
    </span>
  );
}

/**
 * The `serials` of a return line from the form (`{}` for an untracked item, whose form has no serial input); throws when
 * a tracked line's serial count does not match its quantity.
 */
export function returnSerials(form: FormData, name: string, quantity: string, description: string) {
  const value = form.get(name);
  if (value === null) return {};
  const serials = splitSerials(String(value));
  const problem = serialListProblem(serials, quantity);
  if (problem) throw new Error(`${description}: ${problem}`);
  return { serials };
}
