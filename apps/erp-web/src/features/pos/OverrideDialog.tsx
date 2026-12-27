import { useState } from 'react';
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
import type { Ask } from './controls';
import { PosDialog, str } from './shared';
import { useLocale } from '../i18n/LocaleProvider';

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
  const { known, t } = useLocale();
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
      title={t('Manager approval')}
      subtitle={
        OVERRIDE_LABELS[requirement.action] ? t(OVERRIDE_LABELS[requirement.action]) : requirement.action
      }
      submit={t('Approve')}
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
          <strong>
            {(requirement.reason && (known(text(requirement.reason)) ?? text(requirement.reason))) ||
              t('This action needs a manager')}
          </strong>
          <p>
            {t('Amount {amount}. The approval is used once, for exactly this.', { amount: posMoney(amount) })}
          </p>
        </div>
      </div>
      {approvers.isError && <div className="form-error">{(approvers.error as Error).message}</div>}
      {approvers.data && !items.length && (
        <div className="form-error">
          {approvers.data.secondPerson
            ? t('No manager has a supervisor PIN besides you.')
            : t('No manager has a supervisor PIN.')}{' '}
          {t('A manager sets one under Point of sale → Registers & payment methods.')}
        </div>
      )}
      <label>
        {t('Approved by')}
        <select name="approverId" required defaultValue="">
          <option value="" disabled>
            {t('Select a manager')}
          </option>
          {items.map((u) => (
            <option key={u.id} value={u.id}>
              {text(u.name)}
            </option>
          ))}
        </select>
      </label>
      <label>
        {t('Manager PIN')}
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

/** Shows an OverrideDialog for each `ask` and resolves it with the approval, or null when the cashier cancels. */
export function useAsk(registerId: string) {
  const [asking, setAsking] = useState<{
    requirement: Requirement;
    resolve: (approval: Approval | null) => void;
  } | null>(null);
  const ask: Ask = (requirement) => new Promise((resolve) => setAsking({ requirement, resolve }));
  const dialog = asking && (
    <OverrideDialog
      registerId={registerId}
      requirement={asking.requirement}
      onGranted={(approval) => {
        asking.resolve(approval);
        setAsking(null);
      }}
      onClose={() => {
        asking.resolve(null);
        setAsking(null);
      }}
    />
  );
  return { ask, dialog };
}
