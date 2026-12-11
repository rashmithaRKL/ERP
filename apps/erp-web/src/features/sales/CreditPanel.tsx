import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Badge, Table } from '../../components';
import { request } from '../../lib/api';
import { date, money, text } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { approveCreditOverride, changeCreditLimit, creditKeys, creditPolicyLabel } from './credit';
import type { CustomerCredit } from './credit';

/**
 * EP-1c credit control of one customer (`GET /sales/credit/customers/{id}`), shown in the customer statement: the credit
 * policy, exposure (open receivables plus open orders) against the limit, the dunning hold, and the open orders with the
 * next step the policy checks. Finance and administrators change the limit and approve an override for a blocked order.
 */
export function CreditPanel({ customerId }: { customerId: string }) {
  const workspace = useWorkspace();
  const qc = useQueryClient();
  const finance = workspace.can('FINANCE');
  const credit = useQuery({
    queryKey: creditKeys.customer(customerId),
    queryFn: () => request<CustomerCredit>(`/sales/credit/customers/${encodeURIComponent(customerId)}`),
    enabled: workspace.can('FINANCE', 'SALES', 'PLANNER', 'WAREHOUSE'),
    retry: false,
  });
  const c = credit.data;
  return (
    <section className="sales-credit" aria-label="Credit control">
      <div className="acc-close-heading">
        <h3>Credit control</h3>
        {c && <span className="badge gray">{creditPolicyLabel(c.policy)}</span>}
        <span className="grow" />
        {c && finance && (
          <button
            type="button"
            className="button secondary small"
            onClick={() =>
              changeCreditLimit(workspace, qc, { id: c.customer.id, name: c.customer.name, limit: c.limit })
            }
          >
            Change credit limit
          </button>
        )}
      </div>
      <QueryState pending={credit.isPending} error={credit.error} retry={() => credit.refetch()}>
        {c && (
          <>
            <p className={c.over_limit || c.on_hold ? 'sales-notice warn' : 'muted'}>
              Exposure {money(c.exposure)} = open receivables {money(c.receivables)} + open orders{' '}
              {money(c.open_orders)}
              {c.limit != null ? ` · limit ${money(c.limit)}` : ' · no credit limit'}
              {c.over_limit && ' · over the limit'}
              {c.on_hold && ` · on dunning credit hold${c.hold_level ? ` (${text(c.hold_level)})` : ''}`}
            </p>
            {c.orders.length > 0 && (
              <Table
                rows={c.orders}
                compact
                label="Open sales orders"
                pageSize={Math.max(c.orders.length, 1)}
                columns={[
                  {
                    label: 'Order',
                    render: (o) => (
                      <div className="cell-stack">
                        <strong>{text(o.number)}</strong>
                        <span>Due {date(o.due_date)}</span>
                      </div>
                    ),
                  },
                  { label: 'Status', render: (o) => <Badge value={o.status} /> },
                  {
                    label: 'Open value',
                    render: (o) => money(o.status === 'DRAFT' ? o.total : o.open_value),
                  },
                  {
                    label: 'Credit',
                    render: (o) =>
                      o.blocked ? (
                        <span className="badge red">
                          {o.next_stage === 'DISPATCH' ? 'Dispatch blocked' : 'Confirmation blocked'}
                        </span>
                      ) : o.overridden ? (
                        <span className="badge green">Override approved</span>
                      ) : (
                        <span className="muted">—</span>
                      ),
                  },
                  {
                    label: '',
                    render: (o) =>
                      finance && o.blocked ? (
                        <button
                          type="button"
                          className="button secondary small"
                          onClick={() => approveCreditOverride(workspace, qc, o, o.next_stage, c)}
                        >
                          Approve override
                        </button>
                      ) : null,
                  },
                ]}
              />
            )}
          </>
        )}
      </QueryState>
    </section>
  );
}
