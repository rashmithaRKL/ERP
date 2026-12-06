import { useState } from 'react';
import { Empty, FormDialog } from '../../../components';
import type { FormSpec } from '../../../components';
import { QueryState } from '../../inventory/shared';
import { TYPE_LABELS, useAccountingCommand } from '../api';
import { useCashFlowCategories, YEAR_END } from './api';
import type { CashFlowAccount } from './api';

/**
 * The cash-flow category of each balance-sheet account (V49): automatic unless set. The statement of cash flows uses
 * the effective category: cash and cash equivalents, operating (working capital), non-cash adjustments, investing or
 * financing. A category set on a header account applies to the accounts below it.
 */
export function CashFlowCategoriesView({ blocked }: { blocked?: string }) {
  const query = useCashFlowCategories();
  const { run } = useAccountingCommand();
  const [form, setForm] = useState<FormSpec>();
  const data = query.data;
  const names = data?.categories ?? {};

  function edit(account: CashFlowAccount) {
    setForm({
      title: 'Set cash-flow category',
      description: `${account.code} · ${account.name}. Automatic uses the account's place in the chart (now: ${
        names[account.effective] ?? account.effective
      }).`,
      submit: 'Save category',
      fields: [
        {
          name: 'category',
          label: 'Category',
          options: [
            { value: 'AUTO', label: 'Automatic' },
            ...Object.entries(names).map(([value, label]) => ({ value, label })),
          ],
          defaultValue: account.category ?? 'AUTO',
        },
      ],
      run: (values, key) =>
        run(
          `${YEAR_END}/accounts/${account.id}/cash-flow`,
          { category: values.category },
          key,
          'Cash-flow category saved.',
        ),
    });
  }

  return (
    <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
      <div className="acc-close-content">
        <p className="muted">
          Balance-sheet accounts only: income and expenses reach the cash flow through the profit for the
          year. Bank and cash accounts are cash and cash equivalents; contra assets such as accumulated
          depreciation are non-cash adjustments.
        </p>
        {!data?.items.length ? (
          <Empty title="No balance-sheet accounts" />
        ) : (
          <ul className="acc-close-list" aria-label="Cash-flow categories">
            {data.items.map((account) => (
              <li key={account.id}>
                <div>
                  <strong>
                    {account.code} · {account.name}
                  </strong>
                  <p className="muted">
                    {TYPE_LABELS[account.type] ?? account.type}
                    {account.postable ? '' : ' · header'}
                    {account.active ? '' : ' · inactive'}
                  </p>
                </div>
                <div>
                  <span className={`badge ${account.automatic ? 'gray' : 'blue'}`}>
                    {names[account.effective] ?? account.effective}
                  </span>
                  <span className="muted">{account.automatic ? 'Automatic' : 'Set by finance'}</span>
                  <button
                    type="button"
                    className="button secondary small"
                    disabled={!!blocked}
                    title={blocked}
                    aria-label={`Change cash-flow category of ${account.code}`}
                    onClick={() => edit(account)}
                  >
                    Change
                  </button>
                </div>
              </li>
            ))}
          </ul>
        )}
      </div>
      {form && (
        <FormDialog spec={form} blocked={blocked} onClose={() => setForm(undefined)} onSuccess={() => {}} />
      )}
    </QueryState>
  );
}
