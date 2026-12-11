import type { QueryClient } from '@tanstack/react-query';
import type { Workspace } from '../../app/workspace';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { money, num, text } from '../../lib/format';
import { invalidateSales } from './api';

/** EP-1c tenant credit policies, loosest first. */
export const CREDIT_POLICIES = ['WARN', 'BLOCK_CONFIRM', 'BLOCK_DISPATCH'] as const;

export const creditPolicyLabel = (policy: unknown) =>
  ({
    WARN: 'Warn only',
    BLOCK_CONFIRM: 'Block confirmation',
    BLOCK_DISPATCH: 'Block confirmation and dispatch',
  })[text(policy)] ?? 'Warn only';

/** `GET /api/sales/credit/customers/{id}`: a customer's credit position and open orders. */
export type CustomerCredit = {
  customer: { id: string; name: string };
  policy: string;
  limit: Value;
  receivables: Value;
  open_orders: Value;
  exposure: Value;
  over_limit: boolean;
  on_hold: boolean;
  hold_level: Value;
  orders: (Row & { next_stage: string | null; blocked: boolean; overridden: boolean; overrides: Row[] })[];
};

/** Every credit query starts with `['credit']`. */
export const creditKeys = {
  all: ['credit'] as const,
  policy: ['credit', 'policy'] as const,
  customer: (id: string) => ['credit', 'customer', id] as const,
};

const stageLabel = (stage: unknown) => (stage === 'DISPATCH' ? 'dispatch' : 'confirmation');

async function refreshCredit(qc: QueryClient) {
  await Promise.all([
    invalidateSales(qc),
    qc.invalidateQueries({ queryKey: creditKeys.all }),
    qc.invalidateQueries({ queryKey: ['receivables'] }),
  ]);
}

/** FINANCE and ADMIN: allow the blocked next step (confirmation or dispatch) of one order, with a reason. */
export function approveCreditOverride(
  { openForm }: Workspace,
  qc: QueryClient,
  order: Row,
  stage: unknown,
  credit?: { exposure?: Value; limit?: Value; on_hold?: boolean },
) {
  const position = credit
    ? ` Exposure ${money(credit.exposure)}${credit.limit != null ? ` against a limit of ${money(credit.limit)}` : ''}${credit.on_hold ? ', customer on dunning credit hold' : ''}.`
    : '';
  openForm({
    title: `Credit override · ${text(order.number)}`,
    description: `Allows the ${stageLabel(stage)} of this order although the credit policy blocks it.${position} The override and its reason are audited.`,
    fields: [{ name: 'reason', label: 'Reason', type: 'textarea', hint: '5–400 characters' }],
    submit: 'Approve override',
    run: async (values, key) => {
      const result = await request(
        `/sales/orders/${order.id}/credit-override`,
        { reason: values.reason },
        key,
      );
      await refreshCredit(qc);
      return result;
    },
  });
}

/** FINANCE and ADMIN: set, change or remove a customer's credit limit, with a reason (audited old → new). */
export function changeCreditLimit({ openForm }: Workspace, qc: QueryClient, customer: Row) {
  const current = customer.credit_limit ?? customer.limit;
  openForm({
    title: `Credit limit · ${text(customer.name)}`,
    description: `Current limit: ${current == null ? 'none' : money(current)}. Leave the amount empty to remove the limit.`,
    fields: [
      {
        name: 'creditLimit',
        label: 'Credit limit (LKR)',
        type: 'number',
        min: '0',
        step: '0.01',
        optional: true,
        defaultValue: current == null ? undefined : String(num(current)),
      },
      { name: 'reason', label: 'Reason', type: 'textarea', hint: '5–400 characters' },
    ],
    submit: 'Save credit limit',
    run: async (values, key) => {
      const result = await request(
        `/partners/${customer.id}/credit-limit`,
        { creditLimit: values.creditLimit.trim() ? values.creditLimit.trim() : null, reason: values.reason },
        key,
      );
      await Promise.all([refreshCredit(qc), qc.invalidateQueries({ queryKey: ['partners'] })]);
      return result;
    },
  });
}

/** ADMIN: the tenant credit policy. */
export function setCreditPolicy({ openForm }: Workspace, qc: QueryClient, current: unknown) {
  openForm({
    title: 'Credit policy',
    description:
      'What happens when a customer is over the credit limit (open receivables plus open orders) or on dunning credit hold. Finance or an administrator can approve an override for one order.',
    fields: [
      {
        name: 'policy',
        label: 'Policy',
        options: CREDIT_POLICIES.map((p) => ({ value: p, label: creditPolicyLabel(p) })),
        defaultValue: text(current) || 'WARN',
      },
    ],
    submit: 'Save policy',
    run: async (values, key) => {
      const result = await request('/sales/credit-policy', { policy: values.policy }, key);
      await refreshCredit(qc);
      return result;
    },
  });
}
