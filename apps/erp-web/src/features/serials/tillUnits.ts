import { addToCart } from '../pos/cart';
import type { Cart, Entry } from '../pos/cart';
import { baseQuantity, expectedCount, normalizeSerial } from './serials';

/**
 * V122: the till adds the exact unit of a scanned unit code. Each code sells once, so a code already in the cart is
 * refused; a line of the same product still waiting for its serials (added by the product's own barcode or a tile)
 * takes the code first; otherwise the code joins the product's line (quantity + 1) or starts one.
 */
export function addUnitToCart(cart: Cart, entry: Entry, code: string): { cart: Cart; problem: string } {
  const serial = normalizeSerial(code);
  const holder = cart.lines.find((l) => (l.serials ?? []).includes(serial));
  if (holder) return { cart, problem: `Already in this sale: ${holder.description} (code ${serial}).` };
  const same = (i: number) => {
    const l = cart.lines[i];
    return (
      l.itemId === entry.itemId &&
      l.chargeCode === entry.chargeCode &&
      l.unit === entry.unit &&
      l.unitPrice === null &&
      !l.discountPct &&
      !l.discountAmount
    );
  };
  const waiting = cart.lines.findIndex((l, i) => {
    if (!same(i)) return false;
    const expected = expectedCount(baseQuantity(l.quantity, l.serialFactor ?? 1));
    return expected !== null && (l.serials ?? []).length < expected;
  });
  if (waiting >= 0) {
    const lines = cart.lines.slice();
    lines[waiting] = { ...lines[waiting], serials: [...(lines[waiting].serials ?? []), serial] };
    return { cart: { ...cart, lines }, problem: '' };
  }
  const tracked = { ...entry, serialTracked: true, serialFormat: entry.serialFormat ?? 'ANY' };
  const next = addToCart(cart, tracked, '1');
  const index = next.lines.findIndex((line, i) => i >= cart.lines.length || line !== cart.lines[i]);
  if (index < 0) return { cart: next, problem: '' };
  const lines = next.lines.slice();
  lines[index] = { ...lines[index], serials: [...(lines[index].serials ?? []), serial] };
  return { cart: { ...next, lines }, problem: '' };
}
