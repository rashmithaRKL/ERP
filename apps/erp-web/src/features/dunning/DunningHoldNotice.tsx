import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router-dom';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import { date, text } from '../../lib/format';
import { hasModule } from '../subscription/modules';
import { DUNNING, DUNNING_READERS } from './api';
import type { HoldStatus } from './api';
import './dunning.css';

/**
 * A warning in the sales order drawer when the customer is on dunning credit hold (V47,
 * `GET /dunning/customers/{id}/hold`). Under the default WARN credit policy it never blocks; EP-1c: with `blocks` (a
 * blocking policy checks the order's next step) it says the step is refused until an override. Shown to the roles that
 * read receivables, when the tenant has the finance module.
 */
export function DunningHoldNotice({ customerId, blocks = false }: { customerId: string; blocks?: boolean }) {
  const { can, user } = useWorkspace();
  const enabled = !!customerId && can(...DUNNING_READERS) && hasModule(user, 'FINANCE');
  const status = useQuery({
    queryKey: [...DUNNING, 'hold', customerId],
    queryFn: () => request<HoldStatus>(`/dunning/customers/${encodeURIComponent(customerId)}/hold`),
    enabled,
    retry: false,
  });
  const hold = status.data?.hold;
  if (!enabled || !status.data?.dunning_hold || !hold) return null;
  return (
    <div className="sales-notice warn" role="note">
      <strong>Credit hold (dunning):</strong> {text(status.data.customer)} was placed on hold by the{' '}
      {text(hold.level_name)} letter in {text(hold.run_number)} on {date(hold.placed_at)}. Review the overdue
      balance before accepting more on credit;{' '}
      {blocks
        ? 'the credit policy refuses the next step until finance or an administrator approves an override.'
        : 'this is a warning only.'}{' '}
      <Link
        className="dun-link"
        to={`/receivables?tab=collections&history=${encodeURIComponent(customerId)}`}
      >
        Dunning history
      </Link>
    </div>
  );
}
