import { useState } from 'react';
import { useWorkspace } from '../../app/workspace';
import { text } from '../../lib/format';
import { usePosRefresh } from './api';
import {
  BANK_SETTINGS_EDITORS,
  DEFAULT_REFERENCE_FORMAT,
  referenceFormatProblem,
  saveBankSetting,
  toleranceProblem,
  transferReference,
  useBankSettings,
} from './bankTransfer';
import type { BankAccountOption, BankSetting } from './bankTransfer';
import { Money, PosDialog } from './shared';
import './pos-bank.css';

const sample = (format: string) =>
  transferReference(format, { register: 'FC1', date: '2026-12-23', code: 'K7Q2MX' });

/** V118 Bank payments card in Registers & payments: each bank method's account, reference format and tolerance. */
export function BankPaymentSettings() {
  const { can } = useWorkspace();
  const edit = can(...BANK_SETTINGS_EDITORS);
  const settings = useBankSettings();
  const [open, setOpen] = useState<BankSetting | null>(null);
  return (
    <div className="panel pos-config-card">
      <header className="panel-heading pos-config-head">
        <h3>Bank transfer verification</h3>
        <span className="pos-spacer" />
        <p>
          Bank methods that verify transfers show the shop&apos;s account and a reference at checkout. The
          payment stays pending until Finance matches the bank credit.
        </p>
      </header>
      {settings.isPending && <p role="status">Loading bank payment settings…</p>}
      {settings.isError && (
        <p role="alert" className="form-error">
          Bank payment settings could not be loaded: {settings.error.message}
        </p>
      )}
      {settings.data && (
        <BankSettingsList items={settings.data.items} canEdit={edit} onEdit={(row) => setOpen(row)} />
      )}
      {open && settings.data && edit && (
        <BankSettingDialog setting={open} accounts={settings.data.accounts} onClose={() => setOpen(null)} />
      )}
    </div>
  );
}

export function BankSettingsList({
  items,
  canEdit,
  onEdit,
}: {
  items: BankSetting[];
  canEdit: boolean;
  onEdit: (row: BankSetting) => void;
}) {
  if (!items.length)
    return (
      <p className="pos-muted pos-bank-empty">
        No bank transfer or QR payment method yet. Add one under Payment methods, then set its account here.
      </p>
    );
  return (
    <ul className="pos-bank-settings">
      {items.map((row) => (
        <li key={row.method_id}>
          <div>
            <strong>{row.method_name}</strong>{' '}
            <span className={`badge ${row.required ? 'teal' : 'gray'}`}>
              <i />
              {row.required ? 'verification on' : 'verification off'}
            </span>
            {row.active === false && (
              <span className="badge gray">
                <i />
                inactive
              </span>
            )}
          </div>
          <dl>
            <dt>Account</dt>
            <dd>
              {row.bank_account_id
                ? [row.bank_account_name, row.bank_name, row.account_number].filter(Boolean).join(' · ')
                : 'Not set'}
            </dd>
            <dt>Reference</dt>
            <dd>
              <span className="pos-bank-mono">{row.reference_format || DEFAULT_REFERENCE_FORMAT}</span>{' '}
              <span className="pos-muted">
                e.g. {sample(row.reference_format || DEFAULT_REFERENCE_FORMAT)}
              </span>
            </dd>
            <dt>Tolerance</dt>
            <dd>
              <Money value={row.tolerance ?? 0} dash={false} />
            </dd>
          </dl>
          {canEdit && (
            <button
              type="button"
              className="button secondary small"
              aria-label={`Edit bank settings for ${row.method_name}`}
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

function BankSettingDialog({
  setting,
  accounts,
  onClose,
}: {
  setting: BankSetting;
  accounts: BankAccountOption[];
  onClose: () => void;
}) {
  const refresh = usePosRefresh();
  const [required, setRequired] = useState(setting.required);
  const [account, setAccount] = useState(setting.bank_account_id ?? '');
  const [format, setFormat] = useState(setting.reference_format || DEFAULT_REFERENCE_FORMAT);
  const [tolerance, setTolerance] = useState(text(setting.tolerance) || '0');
  const problem = bankSettingProblem({ required, account, format, tolerance });
  return (
    <PosDialog
      title={`Bank settings: ${setting.method_name}`}
      subtitle="Checkout shows this account and reference. Finance verifies credits within the tolerance."
      submit="Save bank settings"
      disabled={!!problem}
      onClose={onClose}
      run={async (_form, key) => {
        await saveBankSetting(
          setting.method_id,
          {
            required,
            bankAccountId: account || null,
            referenceFormat: format.trim(),
            tolerance: tolerance.trim(),
          },
          key,
        );
        await refresh();
      }}
    >
      <label className="pos-check">
        <input type="checkbox" checked={required} onChange={(event) => setRequired(event.target.checked)} />
        Verify transfers before they count as paid
      </label>
      <label>
        Bank account
        <select value={account} onChange={(event) => setAccount(event.target.value)}>
          <option value="">Choose the account customers pay into</option>
          {accounts.map((option) => (
            <option key={option.id} value={option.id}>
              {[option.name, option.bank_name, option.account_number].filter(Boolean).join(' · ')}
            </option>
          ))}
        </select>
      </label>
      {!accounts.length && (
        <p className="pos-muted">Add the shop&apos;s bank account in Accounting, Banking first.</p>
      )}
      <label>
        Reference format
        <input
          value={format}
          maxLength={40}
          autoComplete="off"
          spellCheck={false}
          aria-describedby="bank-format-help"
          onChange={(event) => setFormat(event.target.value)}
        />
        <small id="bank-format-help" className="pos-muted">
          Parts: {'{REGISTER}'} register code, {'{DATE}'} business date (YYMMDD), {'{CODE}'} a code for each
          payment. Example: <span className="pos-bank-mono">{sample(format)}</span>
        </small>
      </label>
      <label>
        Amount tolerance (Rs.)
        <input
          inputMode="decimal"
          value={tolerance}
          aria-describedby="bank-tolerance-help"
          onChange={(event) => setTolerance(event.target.value)}
        />
        <small id="bank-tolerance-help" className="pos-muted">
          A bank credit within this amount of the sale is suggested for verification. Use 0 for exact amounts
          only.
        </small>
      </label>
      {problem && (
        <p className="form-error" role="status">
          {problem}
        </p>
      )}
    </PosDialog>
  );
}

/** The first problem with the settings form, or ''. Verification needs an account. */
export function bankSettingProblem(values: {
  required: boolean;
  account: string;
  format: string;
  tolerance: string;
}) {
  if (values.required && !values.account) return 'Choose the bank account before turning verification on.';
  return referenceFormatProblem(values.format) || toleranceProblem(values.tolerance);
}
