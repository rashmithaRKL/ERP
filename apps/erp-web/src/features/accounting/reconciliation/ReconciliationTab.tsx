import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { ArrowDownToLine, CheckCircle2, Info, Printer, TriangleAlert } from 'lucide-react';
import { useUrlParams } from '../../../app/urlState';
import { useWorkspace } from '../../../app/workspace';
import { Empty, Table } from '../../../components';
import type { Row } from '../../../lib/api';
import { date, fmt, num, text, today } from '../../../lib/format';
import { download } from '../../admin/api';
import { QueryState } from '../../inventory/shared';
import { EntryDialog } from '../EntryDialog';
import { DateField, printStatement } from '../StatementTabs';
import {
  RECONCILIATION,
  basisLabel,
  canReconcile,
  coverageNotes,
  figure,
  scopeLabel,
  signedFigure,
  useDailyReconciliation,
} from './api';
import type { DailyReconciliation, ReconLine } from './api';
import { ReconciliationDrawer } from './ReconciliationDrawer';
import { ReconStatus } from './ReconStatus';
import './reconciliation.css';

/**
 * MB-27f (`/accounting?tab=reconciliation&day=YYYY-MM-DD`, FINANCE and ADMIN, Finance and accounting module): every
 * subledger against its general-ledger control for one day, with the documents behind each difference.
 */
export default function ReconciliationTab({ onOpenJournal }: { onOpenJournal: (id: string) => void }) {
  const { user, can } = useWorkspace();
  const allowed = canReconcile(user, can);
  const [params, update] = useUrlParams();
  const day = params.get('day') ?? '';
  const report = useDailyReconciliation(day, allowed);
  if (!allowed)
    return (
      <Empty
        title="Reconciliation requires finance access"
        body="The daily reconciliation is for finance users on a plan with Finance and accounting."
      />
    );
  const data = report.data;
  const shown = data?.date ?? (day || today());
  const max = data?.today ?? today();
  return (
    <>
      <div className="inv-toolbar recon-toolbar">
        <div className="inv-filters">
          <DateField
            label="Day"
            value={shown}
            max={max}
            onChange={(value) => update({ day: value || null })}
          />
          {day && day !== max && (
            <button type="button" className="button secondary small" onClick={() => update({ day: null })}>
              Today
            </button>
          )}
        </div>
        <ReconActions report={data} disabled={!data || report.isFetching} />
      </div>
      <QueryState pending={report.isPending} error={report.error} retry={() => report.refetch()}>
        {data && <ReconciliationReport report={data} onOpenJournal={onOpenJournal} />}
      </QueryState>
    </>
  );
}

function ReconActions({ report, disabled }: { report?: DailyReconciliation; disabled: boolean }) {
  const { notify } = useWorkspace();
  const [downloading, setDownloading] = useState(false);
  async function exportCsv() {
    if (!report) return;
    setDownloading(true);
    try {
      await download(
        `${RECONCILIATION}/export?date=${report.date}`,
        `daily-reconciliation-${report.date}.csv`,
      );
      notify('Reconciliation downloaded.');
    } catch (error) {
      notify((error as Error).message);
    } finally {
      setDownloading(false);
    }
  }
  function print() {
    if (!report) return;
    printStatement(
      'Daily reconciliation',
      `${report.workspace.name} · ${date(report.date)} · ${fmt(report.summary.flagged)} of ${fmt(report.summary.lines)} checks with a difference`,
      ['Section', 'Check', 'Scope', 'Subledger', 'General ledger', 'Difference', 'Status'],
      report.sections.flatMap((section) =>
        section.lines.map((line) => [
          section.title,
          line.title,
          scopeLabel(line.scope),
          figure(line, line.source),
          figure(line, line.ledger),
          signedFigure(line, line.difference),
          line.flagged ? 'Difference' : 'Balanced',
        ]),
      ),
    );
  }
  return (
    <div className="inv-actions">
      <button type="button" className="button secondary small" disabled={disabled} onClick={print}>
        <Printer size={14} /> Print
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

/** The summary, coverage notes and one table of checks per section (rendered without the toolbar for tests). */
export function ReconciliationReport({
  report,
  onOpenJournal,
}: {
  report: DailyReconciliation;
  onOpenJournal: (id: string) => void;
}) {
  const [open, setOpen] = useState<ReconLine>();
  const [entry, setEntry] = useState<{ id: string; from: ReconLine }>();
  const { lines, flagged } = report.summary;
  const notes = coverageNotes(report);
  const sections = report.sections.filter((section) => section.lines.length > 0);
  return (
    <div className="recon">
      <div className="acc-tb-totals recon-summary" aria-label="Reconciliation summary">
        <div>
          <span>Checks</span>
          <strong>{fmt(lines)}</strong>
        </div>
        <div>
          <span>Balanced</span>
          <strong className="recon-ok">{fmt(num(lines) - num(flagged))}</strong>
        </div>
        <div>
          <span>With a difference</span>
          <strong className={flagged ? 'recon-off' : undefined}>{fmt(flagged)}</strong>
        </div>
        <div>
          <span>Result</span>
          <strong className={`recon-result ${flagged ? 'recon-off' : 'recon-ok'}`} role="status">
            {flagged ? <TriangleAlert size={15} /> : <CheckCircle2 size={15} />}
            {lines === 0 ? 'Nothing to check' : flagged ? 'Needs review' : 'All balanced'}
          </strong>
        </div>
      </div>
      {notes.length > 0 && (
        <ul className="recon-notes" aria-label="Coverage">
          {notes.map((note) => (
            <li key={note}>
              <Info size={14} />
              <span>{note}</span>
            </li>
          ))}
        </ul>
      )}
      {sections.length === 0 ? (
        <Empty
          title={`Nothing to reconcile on ${date(report.date)}`}
          body="No point-of-sale, cash, receivable, payable, stock or tax activity was found for this day."
        />
      ) : (
        sections.map((section) => {
          const byId = new Map(section.lines.map((line, index) => [`${section.code}-${index}`, line]));
          const lineOf = (row: Row) => byId.get(row.id) as ReconLine;
          return (
            <section key={section.code} className="recon-section" aria-labelledby={`recon-${section.code}`}>
              <header>
                <h3 id={`recon-${section.code}`}>{section.title}</h3>
                <span className={`recon-count ${section.flagged ? 'recon-off' : 'muted'}`}>
                  {section.flagged
                    ? `${fmt(section.flagged)} of ${fmt(section.lines.length)} with a difference`
                    : `${fmt(section.lines.length)} balanced`}
                </span>
              </header>
              <Table
                compact
                label={`${section.title} checks`}
                pageSize={100}
                rows={[...byId.keys()].map((id) => ({ id }))}
                onRow={(row) => setOpen(lineOf(row))}
                columns={[
                  {
                    label: 'Check',
                    render: (row) => {
                      const line = lineOf(row);
                      return (
                        <div className="cell-stack">
                          <strong>{line.title}</strong>
                          <span>
                            {[scopeLabel(line.scope), basisLabel(line.basis)].filter(Boolean).join(' · ')}
                          </span>
                        </div>
                      );
                    },
                  },
                  {
                    label: 'Subledger',
                    render: (row) => (
                      <span className="acc-amount">{figure(lineOf(row), lineOf(row).source)}</span>
                    ),
                  },
                  {
                    label: 'General ledger',
                    render: (row) => (
                      <span className="acc-amount">{figure(lineOf(row), lineOf(row).ledger)}</span>
                    ),
                  },
                  {
                    label: 'Difference',
                    render: (row) => {
                      const line = lineOf(row);
                      return (
                        <span className={`acc-amount ${line.flagged ? 'recon-off' : 'muted'}`}>
                          {signedFigure(line, line.difference)}
                        </span>
                      );
                    },
                  },
                  {
                    label: 'Status',
                    render: (row) => {
                      const line = lineOf(row);
                      return (
                        <span className="recon-status">
                          <ReconStatus flagged={line.flagged} />
                          {line.reference_count > 0 && (
                            <span className="muted">
                              {`${fmt(line.reference_count)} ${line.reference_count === 1 ? 'document' : 'documents'}`}
                            </span>
                          )}
                        </span>
                      );
                    },
                  },
                ]}
              />
            </section>
          );
        })
      )}
      <AnimatePresence>
        {open && (
          <ReconciliationDrawer
            key={`${open.code}-${text(open.scope?.id ?? open.scope?.code)}`}
            line={open}
            day={report.date}
            onClose={() => setOpen(undefined)}
            onOpenEntry={(id) => {
              setEntry({ id, from: open });
              setOpen(undefined);
            }}
          />
        )}
        {entry && (
          <EntryDialog
            key={entry.id}
            id={entry.id}
            onClose={() => {
              setOpen(entry.from);
              setEntry(undefined);
            }}
            onOpenJournal={(id) => {
              setEntry(undefined);
              onOpenJournal(id);
            }}
          />
        )}
      </AnimatePresence>
    </div>
  );
}
