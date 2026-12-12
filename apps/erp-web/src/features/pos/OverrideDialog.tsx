import { useQuery } from '@tanstack/react-query';
import { ShieldCheck } from 'lucide-react';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { centsToDecimal } from '../accounting/cents';
import { serverCents } from '../receivables/money';
import { text } from '../../lib/format';
import { posMoney } from './money';
import { OVERRIDE_LABELS, POS } from './api';
import type { Approval, Requirement } from './cart';
import { PosDialog, str } from './shared';

/**
 * A supervisor approval at the till (V84): a manager (ADMIN or SALES with a PIN) enters their PIN on the cashier's
 * screen. The approval is single use, bound to this action, subject and amount, and expires after a few minutes; when
 * the register needs a second person, the signed-in user is not offered as approver. The PIN is sent once and never
 * kept by the page.
 */
export function OverrideDialog({
  registerId,
  requirement,
  closeOnGrant = true,
  onClose,
  onGranted,
}: {
  registerId: string;
  requirement: Requirement;
  closeOnGrant?: boolean;
  onClose: () => void;
  onGranted: (approval: Approval) => void;
}) {
  const approvers = useQuery({
    queryKey: [POS, 'approvers', registerId],
    queryFn: () =>
      request<{ items: Row[]; secondPerson: boolean }>(
        `/pos/approvers?registerId=${encodeURIComponent(registerId)}`,
      ),
  });
  const items = approvers.data?.items ?? [];
  const amount = centsToDecimal(serverCents(requirement.amount));
  return (
    <PosDialog
      title="Manager approval"
      subtitle={OVERRIDE_LABELS[requirement.action] ?? requirement.action}
      submit="Approve"
      disabled={!items.length}
      closeOnSuccess={closeOnGrant}
      onClose={onClose}
      run={async (form, key) => {
        const granted = await request<{ id: string }>(
          '/pos/overrides',
          {
            registerId,
            action: requirement.action,
            subject: requirement.subject,
            amount,
            approverId: str(form, 'approverId'),
            pin: str(form, 'pin'),
          },
          key,
        );
        onGranted({ id: granted.id, action: requirement.action, subject: requirement.subject, amount });
      }}
    >
      <div className="info-banner">
        <ShieldCheck size={20} />
        <div>
          <strong>{text(requirement.reason) || 'This action needs a manager'}</strong>
          <p>Amount {posMoney(amount)}. The approval is used once, for exactly this.</p>
        </div>
      </div>
      {approvers.isError && <div className="form-error">{(approvers.error as Error).message}</div>}
      {approvers.data && !items.length && (
        <div className="form-error">
          No manager has a supervisor PIN{approvers.data.secondPerson ? ' besides you' : ''}. A manager sets
          one under Point of sale → Registers &amp; payment methods.
        </div>
      )}
      <label>
        Approved by
        <select name="approverId" required defaultValue="">
          <option value="" disabled>
            Select a manager
          </option>
          {items.map((u) => (
            <option key={u.id} value={u.id}>
              {text(u.name)}
            </option>
          ))}
        </select>
      </label>
      <label>
        Manager PIN
        <input
          name="pin"
          className="pos-pin"
          type="password"
          inputMode="numeric"
          autoComplete="off"
          pattern="[0-9]{6,12}"
          minLength={6}
          maxLength={12}
          required
        />
      </label>
    </PosDialog>
  );
}
