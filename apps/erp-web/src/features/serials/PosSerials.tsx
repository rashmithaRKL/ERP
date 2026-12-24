import { useEffect, useRef, useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { ScanBarcode } from 'lucide-react';
import type { Details } from '../pos/catalogBrowse';
import { checkReturnWithoutReceipt, checkUnit } from './api';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { SerialEntryDialog } from './SerialEntryDialog';
import { unitCodeQuery, unitCodesPath } from './unitCodes';
import { baseQuantity, expectedCount, normalizeSerial, serialListProblem, splitSerials } from './serials';
import type { SerialFormat } from './serials';
import './serials.css';
export { lineSerialProblem, serialEntryFields } from './serials';

/**
 * V112 (MB-6b) serial entry at the till and on returns. Kept out of the POS files so the till only renders these
 * components. A cart line gets `serialTracked`/`serialFormat` from the catalog row, scan or quick key it was added from;
 * it carries `serials` (sent with `POST /pos/sales`) and `serialFactor` (base units per entered unit, from the item's
 * selling units), and `cartProblem` asks for one serial per base unit before checkout.
 */

type SerialLine = {
  key: string;
  itemId: string | null;
  unit: string | null;
  description: string;
  sku: string;
  quantity: string;
  serials?: string[];
  serialTracked?: boolean;
  serialFormat?: SerialFormat;
  serialFactor?: number;
};

/** Base units per entered unit of a line, from the item's selling units; undefined while unknown. */
export function lineFactor(line: { itemId: string | null; unit: string | null }, details: Details) {
  const detail = line.itemId ? details.get(line.itemId) : undefined;
  if (!detail) return undefined;
  if (!line.unit || line.unit === String(detail.uom ?? '')) return 1;
  const factor = Number(detail.units?.[line.unit]);
  return Number.isFinite(factor) && factor > 0 ? factor : undefined;
}

/** The lines with the factor of each tracked line applied; the same array when nothing changes. */
export function withFactors<L extends SerialLine>(lines: L[], details: Details): L[] {
  let changed = false;
  const next = lines.map((line) => {
    if (!line.serialTracked) return line;
    const factor = lineFactor(line, details);
    if (factor === undefined || factor === (line.serialFactor ?? 1)) return line;
    changed = true;
    return { ...line, serialFactor: factor };
  });
  return changed ? next : lines;
}

/**
 * Applies the selling-unit factor to tracked lines once the item details are known (2 boxes of 5 need 10 serials), in
 * one cart change. Renders nothing.
 */
export function CartSerialFactors<L extends SerialLine, C extends { lines: L[] }>({
  cart,
  details,
  onChange,
}: {
  cart: C;
  details: Details;
  onChange: (cart: C) => void;
}) {
  const latest = useRef(cart);
  latest.current = cart;
  const shape = cart.lines
    .filter((l) => l.serialTracked)
    .map((l) => `${l.itemId}:${l.unit}:${l.serialFactor ?? 1}`)
    .join(',');
  useEffect(() => {
    if (!shape) return;
    const current = latest.current;
    const lines = withFactors(current.lines, details);
    if (lines !== current.lines) onChange({ ...current, lines });
    // Keyed on the tracked lines and the details: onChange is a new closure every render.
  }, [shape, details]);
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
  const [inStock, setInStock] = useState<string[]>([]);
  // V122: the product's units in stock (by their own codes) to pick with a tap when its plain barcode was scanned.
  useEffect(() => {
    if (!open || !line.itemId) return;
    let live = true;
    void request<{ items: Row[] }>(
      `${unitCodesPath(line.itemId)}${unitCodeQuery({ status: 'IN_STOCK', limit: 24 })}`,
    )
      .then((page) => {
        if (live) setInStock(page.items.map((r) => String(r.code)));
      })
      .catch(() => undefined);
    return () => {
      live = false;
    };
  }, [open, line.itemId]);
  if (!line.serialTracked) return null;
  const serials = line.serials ?? [];
  const factor = line.serialFactor ?? 1;
  const expected = expectedCount(baseQuantity(line.quantity, factor));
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
            factor={factor}
            unit={line.unit ?? undefined}
            initial={serials}
            format={line.serialFormat}
            suggestions={inStock}
            suggestionLabel="In stock, tap to add:"
            check={(serial) =>
              checkUnit(serial, { itemId: line.itemId ?? undefined, statuses: ['IN_STOCK'], sellable: true })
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

/**
 * The serial props of a return line from a receipt line (`serial_tracked`, `serial_format`, `factor`, `unit`,
 * `returnable_serials`) or, with `receipted` false, a catalog row (no factor or sold serials: counted in its unit).
 */
export function lineSerialProps(
  row: Record<string, unknown>,
  receipted = true,
): { tracked: boolean; format: SerialFormat; factor: number; unit?: string; returnable?: string[] } {
  const factor = Number(row.factor);
  // A receipt line sold before the item was tracked recorded no serials: it is returned without them.
  const soldWithout = receipted && Array.isArray(row.serials) && row.serials.length === 0;
  return {
    tracked: row.serial_tracked === true && !soldWithout,
    format: row.serial_format === 'IMEI' ? 'IMEI' : 'ANY',
    factor: receipted && Number.isFinite(factor) && factor > 0 ? factor : 1,
    unit: row.unit ? String(row.unit) : undefined,
    ...(receipted
      ? { returnable: Array.isArray(row.returnable_serials) ? row.returnable_serials.map(String) : [] }
      : {}),
  };
}

/** The serials a return line starts with: every returnable serial when exactly that many units are returned. */
export function prefillReturn(returnable: string[], quantity: string, factor = 1): string[] {
  const expected = expectedCount(baseQuantity(quantity, factor));
  return expected !== null && expected === returnable.length ? returnable.map(normalizeSerial) : [];
}

/**
 * Serial entry of one return line, inside the (uncontrolled) return form: the serials travel in a hidden input
 * `name`, read back with `returnSerials`. The quantity is read from the form's `quantityName` input when opened. With
 * a receipt, `returnable` are the line's serials still sold: they are offered with a tap, prefilled when every one of
 * them comes back, and the only ones accepted.
 */
export function ReturnLineSerials({
  name,
  quantityName,
  itemId,
  description,
  tracked,
  format,
  factor = 1,
  unit,
  returnable,
}: {
  name: string;
  quantityName: string;
  itemId: string | null | undefined;
  description: string;
  tracked: boolean;
  format?: SerialFormat;
  factor?: number;
  unit?: string;
  /** Receipted return: the line's `returnable_serials`. */
  returnable?: string[];
}) {
  const [serials, setSerials] = useState<string[]>([]);
  const [quantity, setQuantity] = useState<string | null>(null);
  if (!tracked) return null;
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
            factor={factor}
            unit={unit}
            initial={serials.length ? serials : prefillReturn(returnable ?? [], quantity, factor)}
            format={format}
            suggestions={returnable}
            onlySuggestions={!!returnable}
            check={
              returnable ? undefined : (serial) => checkReturnWithoutReceipt(serial, itemId ?? undefined)
            }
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
 * a tracked line's serial count does not match its base quantity (`quantity` × `factor`).
 */
export function returnSerials(
  form: FormData,
  name: string,
  quantity: string,
  description: string,
  factor = 1,
) {
  const value = form.get(name);
  if (value === null) return {};
  const serials = splitSerials(String(value));
  const problem = serialListProblem(serials, baseQuantity(quantity, factor));
  if (problem) throw new Error(`${description}: ${problem}`);
  return { serials };
}
