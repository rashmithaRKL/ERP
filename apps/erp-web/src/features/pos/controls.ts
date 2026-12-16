import { centsToDecimal } from '../accounting/cents';
import { serverCents } from '../receivables/money';
import type { RequestError } from '../../lib/api';
import { fromMicros, toMicros, validQuantity } from './cart';
import type { Approval, CartLine, Requirement } from './cart';

/**
 * V99 POS control fixes: the pure rules behind quantity voids, void and no-sale approvals, the second approval of a
 * cash refund above the cash the sale kept, and the register's control settings. The dialogs call these so the rules
 * are tested without a browser.
 */

/** Quick-pick reasons of the void dialog (one tap logs the void; "Other" types a reason). */
export const VOID_REASONS = {
  QUANTITY: ['Scanned too many', 'Customer changed mind', 'Damaged item', 'Not enough stock'],
  LINE: ['Scanned in error', 'Customer changed mind', 'Damaged item', 'Price query'],
  CART: ['Customer left', 'Customer changed mind', 'Payment declined', 'Training sale'],
} as const;

export type VoidKind = keyof typeof VOID_REASONS;

/** What the void dialog is about to log: a quantity reduction, a removed line or the abandoned cart. */
export type VoidDraft =
  | { kind: 'QUANTITY'; line: CartLine; quantity: string }
  | { kind: 'LINE'; line: CartLine }
  | { kind: 'CART' };

/**
 * A quantity reduction on a cart line, or null when nothing needs logging.
 *
 * The rule: a line's committed quantity is the highest it has held since its last logged void (every reduction is
 * logged, so it can never drop without one). Committing a smaller quantity logs a `QUANTITY` void for the units
 * removed; committing the same or a larger quantity is free. Zero is not a reduction: it removes the line (`LINE`).
 * `lineCents` is the line's value now (the server quote's `gross_amount`, or the estimate offline); the value removed
 * is its share for the units removed, rounded half up to the cent.
 */
export function quantityReduction(
  current: string,
  next: string,
  lineCents: bigint,
): { removed: string; amount: string } | null {
  const before = validQuantity(current);
  const after = validQuantity(next);
  if (before === null || after === null || after >= before) return null;
  const removed = before - after;
  const value = lineCents < 0n ? 0n : lineCents;
  return {
    removed: fromMicros(removed),
    amount: centsToDecimal((value * removed * 2n + before) / (before * 2n)),
  };
}

/**
 * What committing a typed quantity does: a larger one is applied at once, a smaller one is a reduction to log first,
 * zero removes the line (a `LINE` void), and a blank or malformed one (or the same quantity) changes nothing.
 */
export function quantityCommit(
  current: string,
  typed: string,
):
  | { kind: 'NONE' }
  | { kind: 'INCREASE'; quantity: string }
  | { kind: 'REDUCE'; quantity: string }
  | { kind: 'REMOVE' } {
  const micros = toMicros(typed);
  if (micros === 0n) return { kind: 'REMOVE' };
  if (micros === null) return { kind: 'NONE' };
  const before = validQuantity(current);
  const quantity = fromMicros(micros);
  if (before === null || micros > before) return { kind: 'INCREASE', quantity };
  return micros < before ? { kind: 'REDUCE', quantity } : { kind: 'NONE' };
}

/** The `POST /pos/voids` body (without the approval) for a draft whose value is `amount`. */
export function voidBody(sessionId: string, draft: VoidDraft, amount: string, reason: string) {
  if (draft.kind === 'CART')
    return { sessionId, kind: 'CART', description: 'Current sale', quantity: null, amount, reason };
  const removed =
    draft.kind === 'QUANTITY'
      ? (quantityReduction(draft.line.quantity, draft.quantity, 0n)?.removed ?? null)
      : fromMicros(validQuantity(draft.line.quantity) ?? 0n);
  return {
    sessionId,
    kind: draft.kind,
    description: draft.line.description.slice(0, 200),
    quantity: removed,
    amount,
    reason,
  };
}

/** The approval a void at or above the register's `void_approval_amount` needs (subject `VOID`, amount as sent). */
export const voidRequirement = (amount: string): Requirement => ({
  action: 'VOID_LINE',
  subject: 'VOID',
  amount,
  reason: 'Voids of this value need a supervisor',
});

/** The approval a no-sale needs when the register's `no_sale_requires_approval` is on. */
export const NO_SALE_REQUIREMENT: Requirement = {
  action: 'NO_SALE',
  subject: 'NO_SALE',
  amount: '0',
  reason: 'Opening the drawer without a sale needs a supervisor',
};

/** True for the server's 409 `OVERRIDE_REQUIRED` (an approval is missing). */
export const overrideRequired = (error: unknown) =>
  (error as RequestError | null)?.code === 'OVERRIDE_REQUIRED';

/** Asks a supervisor for an approval; resolves to null when the cashier cancels. */
export type Ask = (requirement: Requirement) => Promise<Approval | null>;

/**
 * Sends a write that may need a supervisor approval. With `upfront`, the approval is asked before the first attempt
 * (the till already knows it is needed); otherwise the write is sent once and a 409 `OVERRIDE_REQUIRED` asks for the
 * approval and sends it again with `overrideId`. Resolves to null when the cashier cancels the approval: nothing was
 * recorded, so the caller changes nothing.
 */
export async function withApproval<T>(
  send: (overrideId?: string) => Promise<T>,
  requirement: Requirement,
  ask: Ask,
  upfront = false,
): Promise<{ result: T } | null> {
  if (!upfront) {
    try {
      return { result: await send() };
    } catch (error) {
      if (!overrideRequired(error)) throw error;
    }
  }
  const approval = await ask(requirement);
  if (!approval) return null;
  return { result: await send(approval.id) };
}

/** Whether the register asks a supervisor before a no-sale (on unless the register turned it off). */
export const noSaleNeedsApproval = (register: Record<string, unknown> | null | undefined) =>
  register?.no_sale_requires_approval !== false;

/** The register's void approval amount in words, for hints ('' = voids never need a supervisor). */
export function voidLimit(register: Record<string, unknown> | null | undefined): string {
  const limit = register?.void_approval_amount;
  return limit === null || limit === undefined || limit === '' ? '' : centsToDecimal(serverCents(limit));
}

/** `POST /pos/returns/quote` (V99 adds `cash_refundable` and `tender_approval`). */
export type ReturnQuote = {
  total_amount: string | number;
  approval?: Requirement | null;
  cash_refundable?: string | number | null;
  tender_approval?: Requirement | null;
};

/** The quote's second requirement, completed with the contract's action and subject when the server leaves them out. */
export function tenderRequirement(quote: ReturnQuote, saleId: string | undefined): Requirement | null {
  const required = quote.tender_approval;
  if (!required) return null;
  return {
    ...required,
    action: required.action || 'REFUND_TENDER_CHANGE',
    subject: required.subject || saleId || '',
    reason: required.reason || 'Cash refund above the cash the sale kept',
  };
}

/**
 * The approval the return still needs, in order: the refund approval (`approval` → `overrideId`), then the cash above
 * the cash taken (`tender_approval` → `tenderOverrideId`). Null when both are covered.
 */
export function nextReturnApproval(
  quote: ReturnQuote,
  saleId: string | undefined,
  approval: Approval | null,
  tenderApproval: Approval | null,
): { requirement: Requirement; slot: 'approval' | 'tender' } | null {
  if (quote.approval && !approval) return { requirement: quote.approval, slot: 'approval' };
  const tender = tenderRequirement(quote, saleId);
  if (tender && !tenderApproval) return { requirement: tender, slot: 'tender' };
  return null;
}

/** The `POST /pos/returns` body: the draft, the refunds and whichever approvals were granted. */
export function returnBody<T extends object>(
  draft: T,
  refunds: unknown[],
  approval: Approval | null,
  tenderApproval: Approval | null,
) {
  return { ...draft, overrideId: approval?.id, tenderOverrideId: tenderApproval?.id, refunds };
}

/** The register control settings of the register form (`voidApprovalAmount` empty = never). */
export function registerControls(form: FormData) {
  const amount = String(form.get('voidApproval') ?? '').trim();
  return {
    voidApprovalAmount: amount || null,
    noSaleRequiresApproval: form.get('noSaleApproval') === 'on',
  };
}
