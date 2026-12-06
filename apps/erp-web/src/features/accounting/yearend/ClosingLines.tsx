import type { UseQueryResult } from '@tanstack/react-query';
import { Empty } from '../../../components';
import { QueryState } from '../../inventory/shared';
import { exact } from './api';
import type { ClosingPreview } from './api';

const TYPE_LABELS = { INCOME: 'Income', EXPENSE: 'Expense', EQUITY: 'Equity' };

/**
 * The closing journal's lines: one per income and expense account with a balance for the year (income first, then
 * expenses, each by code), then retained earnings, with exact decimals. Stored lines once prepared.
 */
export function ClosingLines({ query }: { query: UseQueryResult<ClosingPreview> }) {
  const preview = query.data;
  return (
    <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
      {preview && (
        <section className="ye-lines" aria-label="Closing journal lines">
          <p className="muted">
            {preview.prepared
              ? `Closing journal ${preview.number} as prepared.`
              : 'Preview computed from the ledger now; preparing stores these lines.'}
          </p>
          {preview.lines.length === 0 ? (
            <Empty
              title="Nothing to close"
              body="No income or expense account has a balance for this year. Closing posts no journal."
            />
          ) : (
            <div className="acc-statement-scroll" tabIndex={0} aria-label="Closing journal lines">
              <table className="acc-statement-table ye-table">
                <thead>
                  <tr>
                    <th scope="col">Account</th>
                    <th scope="col">Type</th>
                    <th scope="col">Debit</th>
                    <th scope="col">Credit</th>
                  </tr>
                </thead>
                <tbody>
                  {preview.lines.map((line) => (
                    <tr key={line.account}>
                      <th scope="row">
                        {line.account} · {line.name}
                      </th>
                      <td>{TYPE_LABELS[line.account_type]}</td>
                      <td>{Number(line.debit) ? exact(line.debit) : ''}</td>
                      <td>{Number(line.credit) ? exact(line.credit) : ''}</td>
                    </tr>
                  ))}
                  <tr className="acc-statement-total">
                    <th scope="row">Total</th>
                    <td />
                    <td>{exact(preview.totals.debit)}</td>
                    <td>{exact(preview.totals.credit)}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          )}
          <dl className="ye-facts">
            <div>
              <dt>Income</dt>
              <dd>{exact(preview.totals.income)}</dd>
            </div>
            <div>
              <dt>Expenses</dt>
              <dd>{exact(preview.totals.expense)}</dd>
            </div>
            <div>
              <dt>{Number(preview.totals.profit) < 0 ? 'Loss for the year' : 'Profit for the year'}</dt>
              <dd>{exact(Math.abs(Number(preview.totals.profit)))}</dd>
            </div>
          </dl>
        </section>
      )}
    </QueryState>
  );
}
