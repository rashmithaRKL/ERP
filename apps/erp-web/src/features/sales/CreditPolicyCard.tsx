import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Panel } from '../../components';
import { request } from '../../lib/api';
import type { Value } from '../../lib/api';
import { date, text } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { creditKeys, creditPolicyLabel, setCreditPolicy } from './credit';

const EXPLAIN: Record<string, string> = {
  WARN: 'Confirming an order over the credit limit records a warning; nothing is blocked.',
  BLOCK_CONFIRM:
    'Orders of a customer over the limit or on dunning credit hold cannot be confirmed without a credit override.',
  BLOCK_DISPATCH:
    'Orders of a customer over the limit or on dunning credit hold can be neither confirmed nor dispatched without a credit override.',
};

/** EP-1c: the tenant credit policy in Administration → Approval policies (ADMIN changes it). */
export function CreditPolicyCard() {
  const workspace = useWorkspace();
  const qc = useQueryClient();
  const policy = useQuery({
    queryKey: creditKeys.policy,
    queryFn: () =>
      request<{ policy: string; customized: boolean; updatedAt: Value; updatedBy: Value }>(
        '/sales/credit-policy',
      ),
  });
  const p = policy.data;
  return (
    <Panel
      title="Customer credit"
      subtitle="Exposure is open receivables plus confirmed orders not yet delivered. Finance or an administrator approves an override for one order, with a reason."
      className="adm-policy"
      action={
        p && workspace.can() ? (
          <button
            type="button"
            className="button secondary small"
            onClick={() => setCreditPolicy(workspace, qc, p.policy)}
          >
            Change
          </button>
        ) : undefined
      }
    >
      <QueryState pending={policy.isPending} error={policy.error} retry={() => policy.refetch()}>
        {p && (
          <div className="adm-policy-body">
            <strong>{creditPolicyLabel(p.policy)}</strong>
            <p className="muted">{EXPLAIN[text(p.policy)] ?? EXPLAIN.WARN}</p>
            <p className="muted">
              {p.customized ? `Set by ${text(p.updatedBy)} on ${date(p.updatedAt)}` : 'Default policy'}. Only
              finance and administrators change customer credit limits.
            </p>
          </div>
        )}
      </QueryState>
    </Panel>
  );
}
