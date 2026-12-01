import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ArrowDownToLine, ChevronDown, ChevronRight, Printer } from 'lucide-react';
import { useUrlParams } from '../../app/urlState';
import { useWorkspace } from '../../app/workspace';
import { Empty } from '../../components';
import { request } from '../../lib/api';
import type { Value } from '../../lib/api';
import { money, today } from '../../lib/format';
import { download } from '../admin/api';
import { QueryState } from '../inventory/shared';
import { escapeHtml, printHtml } from '../receivables/statement';
import { ACCOUNTING } from './api';
import './statements.css';

export const STATEMENTS = '/accounting/statements';
export type OpenLedger = (id: string, from: string, to: string) => void;
type Figure = { amount: Value; compare?: Value; difference?: Value };
type StatementRow = Figure & {
  id: string;
  code: string;
  name: string;
  depth: number;
  parent_id: string | null;
  children: number;
  synthetic: boolean;
  contra: boolean;
};
type Section = {
  key: string;
  title: string;
  rows: StatementRow[];
  total: Value;
  total_compare?: Value;
  total_difference?: Value;
};
type Statement = {
  from?: string;
  to?: string;
  asOf?: string;
  compareAsOf?: string;
  comparison?: { from: string; to: string };
  sections: Section[];
  totals: Record<string, Figure>;
  balanced?: boolean;
  company: { name: string };
};
const views = {
  'profit-and-loss': 'Profit & loss',
  'balance-sheet': 'Balance sheet',
};
const summaries = {
  'profit-and-loss': [
    ['gross_profit', 'Gross profit'],
    ['net_profit', 'Net profit'],
  ],
  'balance-sheet': [
    ['liabilities_and_equity', 'Total liabilities and equity'],
    ['difference', 'Assets less liabilities and equity'],
  ],
};
type View = keyof typeof views;

const statementDateFormat = new Intl.DateTimeFormat('en-GB', {
  day: 'numeric',
  month: 'short',
  year: 'numeric',
  timeZone: 'UTC',
});

export function statementDate(value?: string) {
  return value ? statementDateFormat.format(new Date(value)) : '—';
}

export function DateField({
  label,
  value,
  onChange,
  min,
  max,
}: {
  label: string;
  value: string;
  onChange: (value: string) => void;
  min?: string;
  max?: string;
}) {
  return (
    <label className="inv-date">
      {label}
      <input type="date" value={value} min={min} max={max} onChange={(e) => onChange(e.target.value)} />
    </label>
  );
}

export function useStatementRange() {
  const [params, update] = useUrlParams();
  const to = params.get('to') || today();
  const from = params.get('from') || `${to.slice(0, 7)}-01`;
  return { from, to, params, update };
}

export function StatementActions({
  path,
  query,
  disabled,
  onPrint,
  printLabel = 'Print',
}: {
  path: string;
  query: URLSearchParams;
  disabled: boolean;
  onPrint: () => void;
  printLabel?: string;
}) {
  const { notify } = useWorkspace();
  const [downloading, setDownloading] = useState(false);
  async function exportCsv() {
    setDownloading(true);
    try {
      await download(`${path}/export?${query}`, `${path.split('/').at(-1)}.csv`);
      notify('Statement downloaded.');
    } catch (error) {
      notify((error as Error).message);
    } finally {
      setDownloading(false);
    }
  }
  return (
    <div className="inv-actions">
      <button type="button" className="button secondary small" disabled={disabled} onClick={onPrint}>
        <Printer size={14} /> {printLabel}
      </button>
      <button
        type="button"
        className="button secondary small"
        disabled={disabled || downloading}
        onClick={exportCsv}
      >
        <ArrowDownToLine size={14} /> CSV
      </button>
    </div>
  );
}

export function printStatement(title: string, subtitle: string, headers: string[], rows: string[][]) {
  const cells = (tag: 'th' | 'td', values: string[]) =>
    values.map((value) => `<${tag}>${escapeHtml(value)}</${tag}>`).join('');
  printHtml(`<!doctype html><html lang="en"><head><meta charset="utf-8"><title>${escapeHtml(title)}</title>
    <style>body{font:12px system-ui;color:#20262e;margin:24px}h1{font-size:20px}table{border-collapse:collapse;width:100%}
    th,td{padding:5px 8px;border-bottom:1px solid #ccd0d5;text-align:left}tr{break-inside:avoid}
    th{font-weight:700}td{white-space:pre-wrap}</style></head><body>
    <h1>${escapeHtml(title)}</h1><p>${escapeHtml(subtitle)}</p>
    <table><thead><tr>${cells('th', headers)}</tr></thead><tbody>
    ${rows.map((row) => `<tr>${cells('td', row)}</tr>`).join('')}</tbody></table></body></html>`);
}

function figureValues(figure: Figure, comparison: boolean) {
  return comparison
    ? [money(figure.amount), money(figure.compare), money(figure.difference)]
    : [money(figure.amount)];
}
function sectionFigure(section: Section): Figure {
  return { amount: section.total, compare: section.total_compare, difference: section.total_difference };
}

export function StatementTab({ view, onOpenAccount }: { view: View; onOpenAccount: OpenLedger }) {
  const { from, to, params, update } = useStatementRange();
  const balance = view === 'balance-sheet';
  const asOf = params.get('asOf') || today();
  const comparison = params.get('compare') || 'none';
  const compareFrom = params.get('compareFrom') || '';
  const compareTo = params.get('compareTo') || '';
  const compareAsOf = params.get('compareAsOf') || '';
  const zero = params.get('zero') === 'true';
  const query = new URLSearchParams({ zero: String(zero) });
  if (balance) {
    query.set('asOf', asOf);
    if (compareAsOf) query.set('compareAsOf', compareAsOf);
  } else {
    query.set('from', from);
    query.set('to', to);
    query.set('compare', comparison);
    if (comparison === 'range') {
      query.set('compareFrom', compareFrom);
      query.set('compareTo', compareTo);
    }
  }
  const valid =
    balance ||
    (from <= to && (comparison !== 'range' || (!!compareFrom && !!compareTo && compareFrom <= compareTo)));
  const path = `${STATEMENTS}/${view}`;
  const result = useQuery({
    queryKey: [ACCOUNTING, view, query.toString()],
    queryFn: () => request<Statement>(`${path}?${query}`),
    enabled: valid,
  });
  const [collapsed, setCollapsed] = useState<string[]>([]);
  const statement = result.data;
  const primaryLabel = balance
    ? statementDate(statement?.asOf)
    : `${statementDate(statement?.from)} – ${statementDate(statement?.to)}`;
  const comparedLabel = statement?.comparison
    ? `${statementDate(statement.comparison.from)} – ${statementDate(statement.comparison.to)}`
    : statement?.compareAsOf
      ? statementDate(statement.compareAsOf)
      : '';
  const compare = !!comparedLabel;
  const headings = ['Account', primaryLabel, ...(compare ? [comparedLabel, 'Difference'] : [])];

  function print() {
    if (!statement) return;
    const rows = statement.sections.flatMap((section) => [
      [section.title, ...figureValues(sectionFigure(section), compare)],
      ...section.rows.map((row) => [
        `${'  '.repeat(row.depth + 1)}${row.code ? `${row.code} · ` : ''}${row.name}`,
        ...figureValues(row, compare),
      ]),
    ]);
    for (const [key, label] of summaries[view])
      rows.push([label, ...figureValues(statement.totals[key], compare)]);
    printStatement(views[view], statement.company.name, headings, rows);
  }

  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          {balance ? (
            <>
              <DateField label="As of" value={asOf} onChange={(value) => update({ asOf: value })} />
              <DateField
                label="Compare as of"
                value={compareAsOf}
                onChange={(value) => update({ compareAsOf: value })}
              />
            </>
          ) : (
            <>
              <DateField label="From" value={from} max={to} onChange={(value) => update({ from: value })} />
              <DateField label="To" value={to} min={from} onChange={(value) => update({ to: value })} />
              <label className="inv-date">
                Compare
                <select value={comparison} onChange={(e) => update({ compare: e.target.value })}>
                  <option value="none">None</option>
                  <option value="previous">Previous period</option>
                  <option value="year">Previous year</option>
                  <option value="range">Custom range</option>
                </select>
              </label>
              {comparison === 'range' && (
                <>
                  <DateField
                    label="Compare from"
                    value={compareFrom}
                    max={compareTo}
                    onChange={(value) => update({ compareFrom: value })}
                  />
                  <DateField
                    label="Compare to"
                    value={compareTo}
                    min={compareFrom}
                    onChange={(value) => update({ compareTo: value })}
                  />
                </>
              )}
            </>
          )}
          <label className="inv-check">
            <input
              type="checkbox"
              checked={zero}
              onChange={(e) => update({ zero: e.target.checked ? 'true' : null })}
            />
            Show zero balances
          </label>
        </div>
        <StatementActions path={path} query={query} disabled={!valid || !statement} onPrint={print} />
      </div>
      {!valid ? (
        <Empty title="Choose a valid date range" />
      ) : (
        <QueryState pending={result.isPending} error={result.error} retry={() => result.refetch()}>
          {statement && (
            <div className="acc-statement-scroll" tabIndex={0} aria-label={views[view]}>
              <table className="acc-statement-table" aria-label={views[view]}>
                <thead>
                  <tr>
                    {headings.map((heading, index) => (
                      <th key={index} scope="col">
                        {heading}
                      </th>
                    ))}
                  </tr>
                </thead>
                {statement.sections.map((section) => {
                  const hidden = new Set<string>();
                  return (
                    <tbody key={section.key}>
                      <tr className="acc-statement-total">
                        <th scope="row">{section.title}</th>
                        {figureValues(sectionFigure(section), compare).map((value, index) => (
                          <td key={index}>{value}</td>
                        ))}
                      </tr>
                      {section.rows.map((row) => {
                        const rowKey = `${section.key}:${row.id}`;
                        const isCollapsed = collapsed.includes(rowKey);
                        if (row.parent_id && hidden.has(row.parent_id)) {
                          hidden.add(row.id);
                          return null;
                        }
                        if (isCollapsed) hidden.add(row.id);
                        const Icon = isCollapsed ? ChevronRight : ChevronDown;
                        return (
                          <tr key={row.id}>
                            <th scope="row">
                              <div
                                className="acc-statement-account"
                                style={{ paddingInlineStart: `${Math.min(row.depth, 8) * 12}px` }}
                              >
                                {row.children > 0 && (
                                  <button
                                    type="button"
                                    className="button secondary small"
                                    aria-label={`${isCollapsed ? 'Expand' : 'Collapse'} ${row.name}`}
                                    aria-expanded={!isCollapsed}
                                    onClick={() =>
                                      setCollapsed((prev) =>
                                        isCollapsed
                                          ? prev.filter((key) => key !== rowKey)
                                          : [...prev, rowKey],
                                      )
                                    }
                                  >
                                    <Icon size={14} />
                                  </button>
                                )}
                                {row.synthetic ? (
                                  row.name
                                ) : (
                                  <button
                                    type="button"
                                    className="acc-statement-link"
                                    onClick={() =>
                                      onOpenAccount(row.id, statement.from ?? '', statement.to ?? asOf)
                                    }
                                  >
                                    {row.code} · {row.name}
                                  </button>
                                )}
                                {row.contra && <span className="acc-tag">Contra</span>}
                              </div>
                            </th>
                            {figureValues(row, compare).map((value, index) => (
                              <td key={index}>{value}</td>
                            ))}
                          </tr>
                        );
                      })}
                    </tbody>
                  );
                })}
                <tfoot>
                  {summaries[view].map(([key, label]) => (
                    <tr key={key} className="acc-statement-total">
                      <th scope="row">{label}</th>
                      {figureValues(statement.totals[key], compare).map((value, index) => (
                        <td key={index}>{value}</td>
                      ))}
                    </tr>
                  ))}
                </tfoot>
              </table>
              {statement.balanced === false && (
                <p className="form-error" role="alert">
                  Assets and liabilities plus equity differ.
                </p>
              )}
            </div>
          )}
        </QueryState>
      )}
    </>
  );
}
