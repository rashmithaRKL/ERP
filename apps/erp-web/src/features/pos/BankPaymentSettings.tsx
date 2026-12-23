import { useState } from 'react';
import { useWorkspace } from '../../app/workspace';
import { text } from '../../lib/format';
import { hasModule } from '../subscription/modules';
import { usePosRefresh } from './api';
import {
  accountLabel,
  daysProblem,
  DEFAULT_REFERENCE_FORMAT,
  referenceExample,
  referenceFormatProblem,
  saveTransferSetting,
  toleranceProblem,
  TRANSFER_DECIDERS,
  useTransferSettings,
} from './bankTransfer';
import type { TransferSetting, TransferSettings } from './bankTransfer';
import { Money, PosDialog } from './shared';
import './pos-bank.css';

/**
 * V118 Bank transfer verification card in Registers & payments: per BANK method, the receiving account, reference
 * format and hint, amount tolerance, match window, expiry and loss account. Finance and administrators only.
 */
export function BankPaymentSettings() {
  const { can, user, notify } = useWorkspace();
  const allowed = can(...TRANSFER_DECIDERS) && hasModule(user, 'FINANCE');
  const settings = useTransferSettings(allowed);
  const [open, setOpen] = useState<TransferSetting | null>(null);
  if (!allowed) return null;
  return (
    <div className="panel pos-config-card">
      <header className="panel-heading pos-config-head">
        <h3>Bank transfer verification</h3>
        <span className="pos-spacer" />
        <p>
          A verifying bank method shows its account and a suggested reference at checkout. The payment stays
          pending until Finance matches the imported bank credit.
        </p>
      </header>
      {settings.isPending && <p role="status">Loading bank transfer settings…</p>}
      {settings.isError && (
        <p role="alert" className="form-error pos-bank-empty">
          Bank transfer settings could not be loaded: {settings.error.message}
        </p>
      )}
      {settings.data && <BankSettingsList items={settings.data.items} canEdit onEdit={setOpen} />}
      {open && settings.data && (
        <BankSettingDialog
          setting={open}
          options={settings.data}
          onSaved={(row) => notify(`Bank transfer settings for ${row.name} saved.`)}
          onClose={() => setOpen(null)}
        />
      )}
    </div>
  );
}

export function BankSettingsList({
  items,
  canEdit,
  onEdit,
}: {
  items: TransferSetting[];
  canEdit: boolean;
  onEdit: (row: TransferSetting) => void;
}) {
  if (!items.length)
    return (
      <p className="pos-muted pos-bank-empty">
        No bank transfer or QR payment method yet. Add one under Payment methods, then turn verification on
        here.
      </p>
    );
  return (
    <ul className="pos-bank-settings">
      {items.map((row) => (
        <li key={row.method_id}>
          <div>
            <strong>{row.name}</strong>{' '}
            <span className={`badge ${row.enabled ? 'teal' : 'gray'}`}>
              <i />
              {row.enabled ? 'verification on' : 'verification off'}
            </span>
            {!row.active && (
              <span className="badge gray">
                <i />
                inactive
              </span>
            )}
            {row.pending > 0 && (
              <span className="badge amber">
                <i />
                {row.pending} pending
              </span>
            )}
          </div>
          <dl>
            <dt>Account</dt>
            <dd>{row.bank_account_id ? accountLabel(row.bank_name, row.account_last4) : 'Not set'}</dd>
            <dt>Reference</dt>
            <dd>
              <span className="pos-bank-mono">{row.reference_format || 'no suggestion'}</span>
              {row.reference_format && (
                <span className="pos-muted"> e.g. {referenceExample(row.reference_format)}</span>
              )}
            </dd>
            <dt>Tolerance</dt>
            <dd>
              <Money value={row.amount_tolerance ?? 0} dash={false} />
            </dd>
            <dt>Match window</dt>
            <dd>
              ± {row.match_window_days} days · expires after {row.expiry_days} days · loss to{' '}
              {row.loss_account}
            </dd>
          </dl>
          {canEdit && (
            <button
              type="button"
              className="button secondary small"
              aria-label={`Edit bank transfer settings for ${row.name}`}
              onClick={() => onEdit(row)}
            >
              Edit
            </button>
          )}
        </li>
      ))}
    </ul>
  );
}

type FormValues = {
  enabled: boolean;
  account: string;
  format: string;
  hint: string;
  tolerance: string;
  window: string;
  expiry: string;
  loss: string;
};

/** The first problem with the settings form, or '' (the server checks the same). */
export function bankSettingProblem(values: FormValues): string {
  if (values.enabled && !values.account) return 'Choose the bank account before turning verification on.';
  if (values.hint.length > 200) return 'Keep the customer instructions to 200 characters.';
  return (
    referenceFormatProblem(values.format) ||
    toleranceProblem(values.tolerance) ||
    daysProblem('The match window', values.window, 0, 31) ||
    daysProblem('The expiry', values.expiry, 1, 90) ||
    (values.loss ? '' : 'Choose the loss account.')
  );
}

function BankSettingDialog({
  setting,
  options,
  onSaved,
  onClose,
}: {
  setting: TransferSetting;
  options: TransferSettings;
  onSaved: (row: TransferSetting) => void;
  onClose: () => void;
}) {
  const refresh = usePosRefresh();
  const [values, setValues] = useState<FormValues>({
    enabled: setting.enabled,
    account: setting.bank_account_id ?? '',
    format: setting.updated_at || setting.enabled ? setting.reference_format : DEFAULT_REFERENCE_FORMAT,
    hint: setting.reference_hint ?? '',
    tolerance: text(setting.amount_tolerance) || '0',
    window: String(setting.match_window_days ?? 3),
    expiry: String(setting.expiry_days ?? 7),
    loss: setting.loss_account || 'CASH_OVER_SHORT',
  });
  const set = (changes: Partial<FormValues>) => setValues((all) => ({ ...all, ...changes }));
  const problem = bankSettingProblem(values);
  return (
    <PosDialog
      wide
      title={`Bank transfer settings: ${setting.name}`}
      subtitle="Turning verification on posts this method's tenders to the transfer clearing account until Finance verifies them."
      submit="Save settings"
      disabled={!!problem}
      onClose={onClose}
      run={async (_form, key) => {
        const row = await saveTransferSetting(
          setting.method_id,
          {
            enabled: values.enabled,
            bankAccountId: values.account || null,
            referenceFormat: values.format.trim(),
            referenceHint: values.hint.trim(),
            amountTolerance: values.tolerance.trim(),
            matchWindowDays: Number(values.window),
            expiryDays: Number(values.expiry),
            lossAccount: values.loss,
          },
          key,
        );
        await refresh();
        onSaved(row ?? setting);
      }}
    >
      <label className="pos-check">
        <input
          type="checkbox"
          checked={values.enabled}
          onChange={(event) => set({ enabled: event.target.checked })}
        />
        Verify transfers before they count as received
      </label>
      {!values.enabled && setting.enabled && setting.pending > 0 && (
        <p className="pos-bank-warning" role="status">
          {setting.pending} pending {setting.pending === 1 ? 'transfer stays' : 'transfers stay'} to be
          decided after verification is turned off.
        </p>
      )}
      <label>
        Receiving bank account
        <select value={values.account} onChange={(event) => set({ account: event.target.value })}>
          <option value="">Choose the account customers pay into</option>
          {options.bank_accounts.map((account) => (
            <option key={account.id} value={account.id}>
              {accountLabel(account.bank_name, account.account_last4)} ({account.account_code})
            </option>
          ))}
        </select>
      </label>
      {!options.bank_accounts.length && (
        <p className="pos-muted">Register the shop&apos;s bank account in Accounting, Banking first.</p>
      )}
      <label>
        Reference format
        <input
          value={values.format}
          maxLength={40}
          autoComplete="off"
          spellCheck={false}
          aria-describedby="bank-format-help"
          onChange={(event) => set({ format: event.target.value.toUpperCase() })}
        />
        <small id="bank-format-help" className="pos-muted">
          {'{REGISTER}'} register code, {'{DATE}'} business date (YYMMDD), {'{SEQ}'} the register&apos;s
          transfer number. Leave empty for no suggestion. Example: {referenceExample(values.format)}
        </small>
      </label>
      <label>
        Instructions for the customer
        <input
          value={values.hint}
          maxLength={200}
          autoComplete="off"
          placeholder="Quote the reference in the transfer description"
          onChange={(event) => set({ hint: event.target.value })}
        />
      </label>
      <div className="pos-bank-grid">
        <label>
          Amount tolerance (Rs.)
          <input
            inputMode="decimal"
            value={values.tolerance}
            onChange={(event) => set({ tolerance: event.target.value })}
          />
        </label>
        <label>
          Match window (days)
          <input
            inputMode="numeric"
            value={values.window}
            onChange={(event) => set({ window: event.target.value })}
          />
        </label>
        <label>
          Expires after (days)
          <input
            inputMode="numeric"
            value={values.expiry}
            onChange={(event) => set({ expiry: event.target.value })}
          />
        </label>
      </div>
      <label>
        Loss account (differences, rejections and expiries)
        <select value={values.loss} onChange={(event) => set({ loss: event.target.value })}>
          {!options.loss_accounts.some((account) => account.code === values.loss) && (
            <option value={values.loss}>{values.loss}</option>
          )}
          {options.loss_accounts.map((account) => (
            <option key={account.code} value={account.code}>
              {account.code} · {account.name}
            </option>
          ))}
        </select>
      </label>
      {problem && (
        <p className="form-error" role="status">
          {problem}
        </p>
      )}
    </PosDialog>
  );
}
