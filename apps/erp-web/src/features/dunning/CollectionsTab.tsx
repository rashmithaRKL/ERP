import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { ListOrdered } from 'lucide-react';
import { useUrlParams } from '../../app/urlState';
import { useStateData, useWorkspace } from '../../app/workspace';
import { date, fmt, money, num, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { DUNNERS } from './api';
import { CustomerDunningDrawer } from './CustomerDunningDrawer';
import { ExclusionsView } from './ExclusionsView';
import { HoldsView } from './HoldsView';
import { LevelsDialog } from './LevelsDialog';
import { PreviewView } from './PreviewView';
import { RunDrawer } from './RunDrawer';
import { RunsView } from './RunsView';
import './dunning.css';

const VIEWS = [
  { value: 'due', label: 'Due now' },
  { value: 'runs', label: 'Runs' },
  { value: 'holds', label: 'Credit holds' },
  { value: 'exclusions', label: 'Blocks & disputes' },
];

/**
 * The Collections tab of Receivables (V47, `?tab=collections`): who is due for a dunning letter now (finance and
 * administrators preview and issue), issued runs with their letters (print, CSV, email drafts), credit holds, dunning
 * blocks and invoice disputes, and the dunning levels. Sales reads runs, holds, blocks and disputes. `?view=` picks the
 * view, `?run=` opens a run and `?history=` a customer's dunning history.
 */
export function CollectionsTab() {
  const { can } = useWorkspace();
  const data = useStateData();
  const [params, update] = useUrlParams();
  const [levels, setLevels] = useState(false);
  const actor = can(...DUNNERS);
  const views = actor ? VIEWS : VIEWS.filter((v) => v.value !== 'due');
  const raw = params.get('view') ?? '';
  const view = views.some((v) => v.value === raw) ? raw : views[0].value;
  const runId = params.get('run');
  const historyId = params.get('history');
  const openRun = (id: string) => update({ run: id, history: null });
  const openHistory = (id: string) => update({ history: id, run: null });
  const d = data.dunning;
  const last = d?.last_run;
  return (
    <>
      {d && (
        <div className="dun-summary" aria-label="Collections summary">
          <div>
            <span>Due for a letter today</span>
            <strong className={num(d.due_customers) ? 'dun-due' : undefined}>{money(d.due_amount)}</strong>
            <small>
              {fmt(d.due_customers)} {num(d.due_customers) === 1 ? 'customer' : 'customers'}
            </small>
          </div>
          <div>
            <span>Credit holds</span>
            <strong>{fmt(d.active_holds)}</strong>
            <small>
              {num(d.holds_clearable)
                ? `${fmt(d.holds_clearable)} with nothing overdue`
                : 'Lifted by finance with a reason'}
            </small>
          </div>
          <div>
            <span>Blocks · open disputes</span>
            <strong>
              {fmt(d.active_blocks)} · {fmt(d.open_disputes)}
            </strong>
            <small>Left out of dunning runs</small>
          </div>
          <div>
            <span>Last run</span>
            <strong>{last ? text(last.number) : 'None yet'}</strong>
            <small>
              {last
                ? `As of ${date(last.as_of)} · ${fmt(last.letter_count)} ${num(last.letter_count) === 1 ? 'letter' : 'letters'}`
                : 'Issue the first run from Due now'}
            </small>
          </div>
        </div>
      )}
      <div className="inv-toolbar dun-bar">
        <p>
          Letters follow the dunning levels. No interest or fees are charged and nothing is emailed: print the
          letters or open an email draft in your own mail program. A credit hold is a warning on sales orders,
          never a block.
        </p>
        <button className="button secondary small" onClick={() => setLevels(true)}>
          <ListOrdered size={14} />
          Dunning levels
        </button>
      </div>
      <Tabs
        compact
        label="Collections views"
        items={views.map((v) => ({
          ...v,
          count:
            v.value === 'due' && num(d?.due_customers)
              ? num(d?.due_customers)
              : v.value === 'holds' && num(d?.active_holds)
                ? num(d?.active_holds)
                : v.value === 'exclusions' && num(d?.active_blocks) + num(d?.open_disputes)
                  ? num(d?.active_blocks) + num(d?.open_disputes)
                  : undefined,
        }))}
        value={view}
        onChange={(next) => update({ view: next === views[0].value ? null : next })}
      />
      {view === 'due' && <PreviewView onRun={openRun} onHistory={openHistory} />}
      {view === 'runs' && <RunsView onRun={openRun} />}
      {view === 'holds' && <HoldsView onHistory={openHistory} />}
      {view === 'exclusions' && <ExclusionsView onHistory={openHistory} />}
      <AnimatePresence>
        {runId && (
          <RunDrawer
            key={`dunning-run-${runId}`}
            id={runId}
            onClose={() => update({ run: null })}
            onHistory={openHistory}
          />
        )}
        {historyId && (
          <CustomerDunningDrawer
            key={`dunning-history-${historyId}`}
            customerId={historyId}
            onClose={() => update({ history: null })}
            onRun={openRun}
            onInvoice={(id) => update({ history: null, invoice: id })}
            onStatement={(id) => update({ history: null, customer: id })}
          />
        )}
        {levels && <LevelsDialog key="dunning-levels" onClose={() => setLevels(false)} />}
      </AnimatePresence>
    </>
  );
}
