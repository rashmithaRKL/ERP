import { centsToDecimal } from '../accounting/cents';
import { serverCents } from '../receivables/money';
import type { RequestError } from '../../lib/api';
import { fromMicros, missingApprovals, toMicros, validQuantity } from './cart';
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

/** The `lineKey` of a CART void (the whole cart is one running total). */
export const CART_LINE_KEY = '*';

/** The `POST /pos/voids` body (without the approval) for a draft whose value is `amount`. */
export function voidBody(
  sessionId: string,
  cartId: string,
  draft: VoidDraft,
  amount: string,
  reason: string,
) {
  if (draft.kind === 'CART')
    return {
      sessionId,
      cartId,
      lineKey: CART_LINE_KEY,
      kind: 'CART',
      description: 'Current sale',
      quantity: null,
      amount,
      reason,
    };
  const removed =
    draft.kind === 'QUANTITY'
      ? (quantityReduction(draft.line.quantity, draft.quantity, 0n)?.removed ?? null)
      : fromMicros(validQuantity(draft.line.quantity) ?? 0n);
  return {
    sessionId,
    cartId,
    lineKey: draft.line.key,
    kind: draft.kind,
    description: draft.line.description.slice(0, 200),
    quantity: removed,
    amount,
    reason,
  };
}

/**
 * The approval a void needs, as a fallback for when the server's 409 carries none: subject
 * `<sessionId>:<cartId>:<lineKey>`. The server's own subject and amount win (see {@link withApproval}).
 */
export const voidRequirement = (
  sessionId: string,
  cartId: string,
  lineKey: string,
  amount: string,
): Requirement => ({
  action: 'VOID_LINE',
  subject: `${sessionId}:${cartId}:${lineKey}`,
  amount,
  reason: 'Voids of this value need a supervisor',
});

/** The approval a no-sale needs when the register's `no_sale_requires_approval` is on. */
export const noSaleRequirement = (sessionId: string): Requirement => ({
  action: 'NO_SALE',
  subject: `${sessionId}:NO_SALE`,
  amount: '0',
  reason: 'Opening the drawer without a sale needs a supervisor',
});

/** True for the server's 409 `OVERRIDE_REQUIRED` (an approval is missing). */
export const overrideRequired = (error: unknown) =>
  (error as RequestError | null)?.code === 'OVERRIDE_REQUIRED';

/** The requirement of a 409 `OVERRIDE_REQUIRED`: the server's `action`, `subject` and `amount` replace the guess. */
export function serverRequirement(error: unknown, fallback: Requirement): Requirement {
  const problem = (error as RequestError | null)?.problem;
  const subject = problem?.subject;
  const amount = problem?.amount;
  const action = problem?.action;
  return {
    ...fallback,
    action: typeof action === 'string' && action ? action : fallback.action,
    subject: typeof subject === 'string' && subject ? subject : fallback.subject,
    amount: typeof amount === 'string' || typeof amount === 'number' ? amount : fallback.amount,
  };
}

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
  let required = requirement;
  if (!upfront) {
    try {
      return { result: await send() };
    } catch (error) {
      if (!overrideRequired(error)) throw error;
      required = serverRequirement(error, requirement);
    }
  }
  const approval = await ask(required);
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

/** A return before its refunds: what `POST /pos/returns/quote` prices and `POST /pos/returns` posts. */
export type ReturnDraftBody = { sessionId: string; saleId?: string; lines: unknown[] };

/** A refund line of `POST /pos/returns` (also accepted by the quote). */
export type RefundLine = { methodId: string; amount: string; reference?: string | null };

/**
 * The `POST /pos/returns/quote` body. With `refunds` (V99 as built) the server sizes `tender_approval` from the cash
 * among them; without, it assumes the whole total goes back in cash.
 */
export function quoteBody(draft: ReturnDraftBody, refunds?: RefundLine[]) {
  const body = { sessionId: draft.sessionId, saleId: draft.saleId, lines: draft.lines };
  return refunds ? { ...body, refunds } : body;
}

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
 * The refund approval (`approval` → `overrideId`) the return needs before the refund is chosen, or null. The cash
 * above the cash taken is approved later, by {@link submitReturn}: it depends on the refund methods chosen.
 */
export const pendingReturnApproval = (quote: ReturnQuote, approval: Approval | null) =>
  quote.approval && !approval ? quote.approval : null;

/** The `POST /pos/returns` body: the draft, the refunds and whichever approvals were granted. */
export function returnBody<T extends object>(
  draft: T,
  refunds: unknown[],
  approval: Approval | null,
  tenderApproval: Approval | null,
) {
  return { ...draft, overrideId: approval?.id, tenderOverrideId: tenderApproval?.id, refunds };
}

/**
 * Posts a return with its refunds. Against a receipt the return is first quoted again with the chosen `refunds`, so
 * the server sizes `tender_approval` from the cash actually refunded (card, bank and on-account refunds need none). A
 * granted `tenderApproval` is reused when it still matches exactly; otherwise a supervisor is asked, and the return is
 * posted with `tenderOverrideId`. Resolves to null when the cashier cancels that approval (nothing was posted).
 */
export async function submitReturn<T>({
  draft,
  refunds,
  approval,
  tenderApproval,
  quote,
  post,
  ask,
}: {
  draft: ReturnDraftBody;
  refunds: RefundLine[];
  approval: Approval | null;
  tenderApproval: Approval | null;
  quote: (body: ReturnType<typeof quoteBody>) => Promise<ReturnQuote>;
  post: (body: ReturnType<typeof returnBody>) => Promise<T>;
  ask: Ask;
}): Promise<{ result: T } | null> {
  let tender: Approval | null = null;
  if (draft.saleId) {
    const required = tenderRequirement(await quote(quoteBody(draft, refunds)), draft.saleId);
    if (required) {
      const reusable = tenderApproval && !missingApprovals([required], [tenderApproval]).length;
      tender = reusable ? tenderApproval : await ask(required);
      if (!tender) return null;
    }
  }
  return { result: await post(returnBody(draft, refunds, approval, tender)) };
}

/** The register control settings of the register form (`voidApprovalAmount` empty = never). */
export function registerControls(form: FormData) {
  const amount = String(form.get('voidApproval') ?? '').trim();
  return {
    voidApprovalAmount: amount || null,
    noSaleRequiresApproval: form.get('noSaleApproval') === 'on',
  };
}
