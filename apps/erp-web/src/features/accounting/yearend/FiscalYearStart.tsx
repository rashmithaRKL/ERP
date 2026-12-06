import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { CalendarRange, LoaderCircle, LockKeyhole } from 'lucide-react';
import { useStateData, useWorkspace } from '../../../app/workspace';
import { Panel } from '../../../components';
import { QueryState } from '../../inventory/shared';
import { hasModule } from '../../subscription/modules';
import { writeBlock } from '../../subscription/subscription';
import { useAccountingCommand } from '../api';
import { MONTHS, useYears, YEAR_END } from './api';

/**
 * Administration → Accounting periods (V49): the month fiscal years start in (April by default). It can change only
 * while no fiscal year is closed or being closed. Shown to finance users and administrators whose plan includes the
 * FINANCE module.
 */
export function FiscalYearStart() {
  const { can, user } = useWorkspace();
  if (!can('FINANCE') || !hasModule(user, 'FINANCE')) return null;
  return <StartMonthPanel />;
}

function StartMonthPanel() {
  const { user } = useWorkspace();
  const state = useStateData();
  const blocked = writeBlock(state.licence, user.entitlements);
  const years = useYears();
  const { run, busy } = useAccountingCommand();
  const [month, setMonth] = useState<number>();
  const [error, setError] = useState('');
  const key = useRef(crypto.randomUUID());
  const settings = years.data?.settings;
  const value = month ?? settings?.startMonth ?? 4;

  async function save(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setError('');
    try {
      await run(`${YEAR_END}/settings`, { startMonth: value }, key.current, 'Fiscal-year start month saved.');
      key.current = crypto.randomUUID();
      setMonth(undefined);
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Panel
      title="Fiscal year"
      subtitle="Fiscal years run for twelve months from the start month and are closed under Accounting → Year-end."
    >
      <QueryState pending={years.isPending} error={years.error} retry={() => years.refetch()}>
        {settings && (
          <form className="adm-period-form" onSubmit={save}>
            {!settings.changeable && (
              <div className="adm-note">
                <LockKeyhole size={16} />
                <span>
                  The start month is fixed while fiscal year {settings.lockedBy} is closed or being closed.
                </span>
              </div>
            )}
            <label className="field">
              <span>Fiscal year starts in</span>
              <select
                value={value}
                disabled={!settings.changeable}
                onChange={(e) => setMonth(Number(e.target.value))}
              >
                {MONTHS.map((name, index) => (
                  <option key={name} value={index + 1}>
                    {name}
                    {index + 1 === settings.default ? ' (default)' : ''}
                  </option>
                ))}
              </select>
            </label>
            <button
              className="button primary"
              disabled={busy || !settings.changeable || !!blocked || value === settings.startMonth}
              title={blocked}
            >
              {busy ? <LoaderCircle className="spin" size={15} /> : <CalendarRange size={15} />}
              Save start month
            </button>
            {error && (
              <div className="form-error" role="alert" style={{ flexBasis: '100%' }}>
                {error}
              </div>
            )}
          </form>
        )}
      </QueryState>
    </Panel>
  );
}
