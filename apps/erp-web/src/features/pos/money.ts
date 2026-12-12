import { centsToDecimal } from '../accounting/cents';

const TWO = { minimumFractionDigits: 2, maximumFractionDigits: 2 };

/** A till amount without the currency, always with two decimals (`1,234.50`). */
export function posAmount(value: unknown): string {
  const n = Number(value ?? 0);
  return (Number.isFinite(n) ? n : 0).toLocaleString('en-LK', TWO);
}

/**
 * Point-of-sale money, always with two decimals like a till receipt (`Rs. 71.50`, `−Rs. 20.00`). The app-wide
 * `money()` drops trailing zeros (`Rs. 71.5`), which reads wrongly at a counter.
 */
export function posMoney(value: unknown): string {
  const n = Number(value ?? 0);
  return n < 0 ? `−Rs. ${posAmount(-n)}` : `Rs. ${posAmount(n)}`;
}

/** {@link posMoney} of an exact cent amount. */
export function posCents(cents: bigint): string {
  return posMoney(centsToDecimal(cents));
}
