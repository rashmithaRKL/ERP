import { useState } from 'react';
import { ArrowDownToLine, Printer, TriangleAlert } from 'lucide-react';
import { useUrlParams } from '../../../app/urlState';
import { useWorkspace } from '../../../app/workspace';
import { download } from '../../admin/api';
import { QueryState } from '../../inventory/shared';
import { escapeHtml, printHtml } from '../../receivables/statement';
import { statementDate } from '../StatementTabs';
import { equityRows, statementAmount, statementRows, useAnnualStatements, YEAR_END } from './api';
import type { AnnualStatement, AnnualStatements, FiscalYear } from './api';

const lineClass: Record<string, string> = {
  section: 'ye-line-section',
  subtotal: 'acc-statement-total',
  total: 'acc-statement-total ye-line-total',
  note: 'ye-line-note',
};

/**
 * Annual statements of one fiscal year beside the previous year: profit or loss (without the closing journal),
 * financial position, changes in equity and cash flows (indirect method), their reconciliations and warnings, print
 * and the audited CSV export. A year that is not closed is labelled as a draft.
 */
export function AnnualStatementsView({
  year,
  years,
  onYear,
}: {
  year: FiscalYear;
  years: FiscalYear[];
  onYear: (key: number) => void;
}) {
  const { notify } = useWorkspace();
  const [params, update] = useUrlParams();
  const zero = params.get('zero') === 'true';
  const result = useAnnualStatements(year.key, zero);
  const data = result.data;
  const [downloading, setDownloading] = useState(false);

  async function exportCsv() {
    setDownloading(true);
    try {
      await download(
        `${YEAR_END}/years/${year.key}/statements/export?zero=${zero}`,
        `annual-statements-${year.label.replace('/', '-')}.csv`,
      );
      notify('Annual statements downloaded.');
    } catch (error) {
      notify((error as Error).message);
    } finally {
      setDownloading(false);
    }
  }

  function print() {
    if (!data) return;
    const head = (statement: AnnualStatement) =>
      `<h2>${escapeHtml(statement.title)}</h2><table><thead><tr><th></th><th>${escapeHtml(data.year.label)}</th><th>${escapeHtml(data.previous.label)}</th></tr></thead><tbody>${statementRows(
        statement,
      )
        .map((row) => `<tr>${row.map((cell) => `<td>${escapeHtml(cell)}</td>`).join('')}</tr>`)
        .join('')}</tbody></table>`;
    const equity = data.changesInEquity;
    const equityTable = `<h2>${escapeHtml(equity.title)}</h2><table><thead><tr><th></th>${equity.columns
      .map((c) => `<th>${escapeHtml(c.label)}</th>`)
      .join('')}<th>Total</th></tr></thead><tbody>${equityRows(equity)
      .map((row) => `<tr>${row.map((cell) => `<td>${escapeHtml(cell)}</td>`).join('')}</tr>`)
      .join('')}</tbody></table>`;
    const [pl, position, cash] = data.statements;
    const label = data.draftLabel ? `<p class="draft">${escapeHtml(data.draftLabel)}</p>` : '';
    printHtml(`<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Annual statements ${escapeHtml(
      data.year.label,
    )}</title>
      <style>body{font:12px system-ui;color:#20262e;margin:24px}h1{font-size:20px}h2{font-size:15px;margin-top:24px}
      table{border-collapse:collapse;width:100%}th,td{padding:4px 8px;border-bottom:1px solid #ccd0d5;text-align:right}
      th:first-child,td:first-child{text-align:left;white-space:pre-wrap}tr{break-inside:avoid}
      .draft{font-weight:700;color:#b23a48}</style></head><body>
      <h1>${escapeHtml(data.company.name)} · Annual statements ${escapeHtml(data.year.label)}</h1>
      <p>${escapeHtml(statementDate(data.year.start))} – ${escapeHtml(statementDate(data.year.end))} · ${escapeHtml(
        data.basis,
      )}</p>${label}
      ${head(pl)}${head(position)}${equityTable}${head(cash)}
      ${data.warnings.length ? `<h2>Warnings</h2><ul>${data.warnings.map((w) => `<li>${escapeHtml(w)}</li>`).join('')}</ul>` : ''}
      </body></html>`);
  }

  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <label className="inv-date">
            Fiscal year
            <select value={year.key} onChange={(e) => onYear(Number(e.target.value))}>
              {years.map((y) => (
                <option key={y.key} value={y.key}>
                  {y.label}
                </option>
              ))}
            </select>
          </label>
          <label className="inv-check">
            <input
              type="checkbox"
              checked={zero}
              onChange={(e) => update({ zero: e.target.checked ? 'true' : null })}
            />
            Show zero balances
          </label>
        </div>
        <div className="inv-actions">
          <button type="button" className="button secondary small" disabled={!data} onClick={print}>
            <Printer size={14} /> Print
          </button>
          <button
            type="button"
            className="button secondary small"
            disabled={!data || downloading}
            onClick={exportCsv}
          >
            <ArrowDownToLine size={14} /> CSV
          </button>
        </div>
      </div>
      <QueryState pending={result.isPending} error={result.error} retry={() => result.refetch()}>
        {data && <Statements data={data} />}
      </QueryState>
    </>
  );
}

function Statements({ data }: { data: AnnualStatements }) {
  const headings = [data.year.label, data.previous.label];
  return (
    <div className="acc-close-content ye-statements">
      <div className="ye-statement-head">
        <h3>
          {data.company.name} · {statementDate(data.year.start)} – {statementDate(data.year.end)}
        </h3>
        <p className="muted">
          {data.basis}. Comparative: fiscal year {data.previous.label}
          {data.previousDraft ? ' (not closed)' : ''}.
        </p>
        {data.draftLabel && (
          <span className="badge amber ye-draft" role="note">
            {data.draftLabel}
          </span>
        )}
      </div>
      {data.warnings.length > 0 && (
        <div className="ye-warning" role="alert">
          <TriangleAlert size={16} aria-hidden />
          <ul>
            {data.warnings.map((warning) => (
              <li key={warning}>{warning}</li>
            ))}
          </ul>
        </div>
      )}
      {data.statements.map((statement, index) => (
        <div key={statement.key} className="ye-statement-block">
          <StatementTable statement={statement} headings={headings} />
          {index === 1 && <EquityTable data={data} />}
        </div>
      ))}
      <section>
        <h3>Reconciliations</h3>
        <ul className="acc-close-list">
          {data.reconciliations.map((r) => (
            <li key={r.code}>
              <div>
                <strong>{r.title}</strong>
                <p className="muted">{r.detail}</p>
              </div>
              <div>
                <span className={`badge ${r.status === 'OK' ? 'green' : 'amber'}`}>
                  {r.status === 'OK' ? 'Agrees' : 'Difference'}
                </span>
                <span className="muted">
                  {headings[0]}: {statementAmount(r.amount)} · {headings[1]}: {statementAmount(r.compare)}
                </span>
              </div>
            </li>
          ))}
        </ul>
      </section>
    </div>
  );
}

function StatementTable({ statement, headings }: { statement: AnnualStatement; headings: string[] }) {
  return (
    <section aria-label={statement.title}>
      <h3>{statement.title}</h3>
      <div className="acc-statement-scroll" tabIndex={0} aria-label={statement.title}>
        <table className="acc-statement-table ye-table">
          <thead>
            <tr>
              <th scope="col">Line</th>
              <th scope="col">{headings[0]}</th>
              <th scope="col">{headings[1]}</th>
            </tr>
          </thead>
          <tbody>
            {statement.lines.map((line, index) => (
              <StatementRow key={`${line.label}-${index}`} line={line} />
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}

function StatementRow({ line }: { line: AnnualStatement['lines'][number] }) {
  const [open, setOpen] = useState(false);
  const members = line.accounts ?? [];
  const indent = { paddingInlineStart: `${14 + Math.max(line.depth, 0) * 14}px` };
  return (
    <>
      <tr className={lineClass[line.kind]}>
        <th scope="row" style={indent}>
          {members.length > 0 ? (
            <button
              type="button"
              className="acc-statement-link"
              aria-expanded={open}
              onClick={() => setOpen(!open)}
            >
              {line.label}
            </button>
          ) : (
            <>
              {line.code && <span className="muted">{line.code} · </span>}
              {line.label}
            </>
          )}
        </th>
        <td>{statementAmount(line.amount, line.kind)}</td>
        <td>{statementAmount(line.compare, line.kind)}</td>
      </tr>
      {open &&
        members.map((account) => (
          <tr key={account.code} className="ye-line-member">
            <th scope="row" style={{ paddingInlineStart: `${28 + Math.max(line.depth, 0) * 14}px` }}>
              <span className="muted">{account.code} · </span>
              {account.name}
            </th>
            <td>{statementAmount(account.amount)}</td>
            <td>{statementAmount(account.compare)}</td>
          </tr>
        ))}
    </>
  );
}

function EquityTable({ data }: { data: AnnualStatements }) {
  const equity = data.changesInEquity;
  return (
    <section aria-label={equity.title}>
      <h3>{equity.title}</h3>
      <div className="acc-statement-scroll" tabIndex={0} aria-label={equity.title}>
        <table className="acc-statement-table ye-table">
          <thead>
            <tr>
              <th scope="col">Movement</th>
              {equity.columns.map((c) => (
                <th key={c.key} scope="col">
                  {c.label}
                </th>
              ))}
              <th scope="col">Total</th>
            </tr>
          </thead>
          {equity.years.map((y) => (
            <tbody key={y.key}>
              <tr className="ye-line-section">
                <th scope="rowgroup" colSpan={equity.columns.length + 2}>
                  Fiscal year {y.label}
                </th>
              </tr>
              {y.rows.map((row) => (
                <tr key={row.key} className={row.key === 'closing' ? 'acc-statement-total' : undefined}>
                  <th scope="row" style={{ paddingInlineStart: '28px' }}>
                    {row.label}
                  </th>
                  {row.values.map((value, index) => (
                    <td key={equity.columns[index]?.key ?? index}>{statementAmount(value)}</td>
                  ))}
                  <td>{statementAmount(row.total)}</td>
                </tr>
              ))}
            </tbody>
          ))}
        </table>
      </div>
    </section>
  );
}
