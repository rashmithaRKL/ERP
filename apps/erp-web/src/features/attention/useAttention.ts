import { findRoute } from '../../app/routes';
import { useWorkspace } from '../../app/workspace';
import { canNavigate } from '../subscription/modules';
import { today } from '../../lib/format';
import { useApprovalPolicy } from '../approvals/policies';
import { buildAttention } from './attention';
import type { Attention } from './attention';

/** The signed-in user's attention model (overview panel, attention center, header bell). */
export function useAttention(): Attention {
  const { data, user } = useWorkspace();
  const { approverRoles } = useApprovalPolicy('PURCHASE_ORDER');
  if (!data) return { groups: [], total: 0, caughtUp: true };
  return buildAttention({
    data,
    user,
    today: today(),
    purchaseApprovers: approverRoles,
    canOpen: (path) => {
      const route = findRoute(path);
      return !route || canNavigate(user, route);
    },
  });
}
