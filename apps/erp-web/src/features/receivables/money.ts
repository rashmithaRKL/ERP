import { centsToDecimal, toCents } from '../accounting/cents';

/**
 * Exact money maths for the receivables dialogs (V26): amounts are compared and summed as whole cents in `bigint`,
 * never as JavaScript floats, so the receipt allocation table agrees with the server's to-the-cent rules. Values sent to
 * the API are plain decimal strings (`"1234.50"`).
 */

/**
 * A server amount (`1593`, `"1593.000000"`, `-12.345`) as cents, rounded half-up on its magnitude like the server's
 * `HALF_UP`. Blank or malformed values count as zero.
 */
export function serverCents(value: unknown): bigint {
  let raw = String(value ?? '').trim();
  if (!raw) return 0n;
  if (/e/i.test(raw)) {
    const n = Number(raw);
    if (!Number.isFinite(n)) return 0n;
    raw = n.toFixed(6);
  }
  const match = /^([-+]?)(\d*)(?:\.(\d*))?$/.exec(raw);
  if (!match || (!match[2] && !match[3])) return 0n;
  const fraction = (match[3] ?? '').padEnd(3, '0');
  let cents = BigInt(match[2] || '0') * 100n + BigInt(fraction.slice(0, 2));
  if (Number(fraction[2]) >= 5) cents += 1n;
  return match[1] === '-' ? -cents : cents;
}

/** Cents as the editable / API decimal string (`"1234.50"`). */
export const decimal = (cents: bigint) => centsToDecimal(cents);

/** An entered amount (`"1,234.5"`) as cents, or null when blank or malformed (more than two decimals). */
export const entered = (value: string) => toCents(value);

export type OpenInvoice = { id: string; open: bigint };

/**
 * The default allocation of a receipt: `amount` applied to `invoices` in the given order (the server lists them
 * oldest due first), each up to its open amount. Returns the entered amount per invoice id (blank when nothing is
 * applied).
 */
export function fillOldestFirst(amount: bigint, invoices: OpenInvoice[]): Record<string, string> {
  const out: Record<string, string> = {};
  let left = amount > 0n ? amount : 0n;
  for (const inv of invoices) {
    const take = left < inv.open ? left : inv.open;
    out[inv.id] = take > 0n ? decimal(take) : '';
    left -= take > 0n ? take : 0n;
  }
  return out;
}

export type AllocationCheck = {
  /** Sum of the valid entered allocations. */
  allocated: bigint;
  /** What the receipt (or advance) keeps unallocated: an advance on a new receipt. Negative when over-allocated. */
  remainder: bigint;
  /** Invoice ids whose entry is malformed or more than the invoice's open amount. */
  invalid: string[];
  /** First problem in words, or '' when the allocation can be sent. */
  problem: string;
};

/** Validates an allocation table against the available amount and each invoice's open amount. */
export function checkAllocations(
  available: bigint,
  invoices: (OpenInvoice & { number: string })[],
  entries: Record<string, string>,
): AllocationCheck {
  let allocated = 0n;
  const invalid: string[] = [];
  let problem = '';
  for (const inv of invoices) {
    const value = (entries[inv.id] ?? '').trim();
    if (!value) continue;
    const cents = entered(value);
    if (cents === null) {
      invalid.push(inv.id);
      problem ||= `${inv.number}: enter an amount with at most two decimals.`;
      continue;
    }
    if (cents > inv.open) {
      invalid.push(inv.id);
      problem ||= `${inv.number}: the allocation is more than its open amount.`;
    }
    allocated += cents;
  }
  const remainder = available - allocated;
  if (!problem && remainder < 0n) problem = 'The allocations are more than the amount available.';
  return { allocated, remainder, invalid, problem };
}

/**
 * The `{ invoiceId, amount }` list the API takes, without blank or zero rows. With `visible`, only those invoices are
 * sent: an amount typed for an invoice that a later receipt date hides (dated after the receipt) is dropped.
 */
export function allocationBody(entries: Record<string, string>, visible?: { id: string }[]) {
  const shown = visible ? new Set(visible.map((v) => v.id)) : null;
  return Object.entries(entries)
    .filter(([invoiceId]) => !shown || shown.has(invoiceId))
    .map(([invoiceId, value]) => ({ invoiceId, cents: entered(value.trim()) }))
    .filter((e): e is { invoiceId: string; cents: bigint } => e.cents !== null && e.cents > 0n)
    .map((e) => ({ invoiceId: e.invoiceId, amount: decimal(e.cents) }));
}

/** Sum of server amounts, in cents. */
export const sumServer = (values: unknown[]) => values.reduce<bigint>((sum, v) => sum + serverCents(v), 0n);
