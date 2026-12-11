import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { useTabParam, useUrlParams } from '../app/urlState';
import { useStateData, useWorkspace } from '../app/workspace';
import { Panel } from '../components';
import { useCursorPage } from '../features/lists/cursorPage';
import { useQualityQuery, usePeople } from '../features/quality/api';
import type { QualityAlerts, QualitySummary } from '../features/quality/api';
import { CapaDrawer } from '../features/quality/CapaDrawer';
import { CapaTab } from '../features/quality/CapaTab';
import { InspectionsTab } from '../features/quality/InspectionsTab';
import { NcrDrawer } from '../features/quality/NcrDrawer';
import { NcrTab } from '../features/quality/NcrTab';
import { PlansTab } from '../features/quality/PlansTab';
import { ReworkDrawer } from '../features/quality/ReworkDrawer';
import { ReworkTab } from '../features/quality/ReworkTab';
import { useDebounced } from '../features/quality/shared';
import '../features/quality/quality.css';
import { hasModule } from '../features/subscription/modules';
import { NotIncluded } from '../features/subscription/SubscriptionNotices';
import { fmt, money, num, text } from '../lib/format';
import { shows } from '../lib/rows';
import { Tabs } from '../motion/motion';

const PAGE = 25;
const VIEWS = ['inspections', 'ncrs', 'rework', 'capa', 'plans'];

/**
 * Route `/quality`: inspection queue with plan-driven measurements (V9 paged list), nonconformances with
 * dispositions, rework orders, CAPA and inspection plans (V12). `?tab=` and `?ncr=` / `?rework=` / `?capa=` deep-link (V16: the
 * URL follows the tab and the open drawer).
 */
export default function QualityPage() {
  const data = useStateData();
  const { user } = useWorkspace();
  const quality = hasModule(user, 'QUALITY');
  // Tab and open drawer live in the URL (`?tab=ncrs&ncr=…`), so links work while the page is open and can be shared.
  const [view, setView] = useTabParam(VIEWS, 'inspections');
  const [params, update] = useUrlParams();
  const ncr = params.get('ncr') || undefined;
  const rework = params.get('rework') || undefined;
  const capa = params.get('capa') || undefined;
  // The inspection queue's filters live here: the summary strip reads its tenant-wide counts.
  const [tab, setTab] = useState('all');
  const [type, setType] = useState('');
  const [input, setInput] = useState('');
  const q = useDebounced(input);
  const inspections = useCursorPage(
    ['quality', 'inspections'],
    '/quality/inspections',
    { status: tab, type, q },
    PAGE,
  );
  const summary = useQualityQuery<QualitySummary>('summary', quality ? '/quality/summary' : undefined);
  const people = usePeople(quality).data?.items ?? [];
  const alerts = data.qualityAlerts as QualityAlerts | undefined;
  const counts = inspections.query.data?.counts || {};
  const s = summary.data;
  const views = [
    { value: 'inspections', label: 'Inspections', count: num(counts.PENDING) || undefined },
    { value: 'ncrs', label: 'Nonconformances', count: num(alerts?.open_ncrs) || undefined },
    { value: 'rework', label: 'Rework', count: num(alerts?.open_rework) || undefined },
    { value: 'capa', label: 'CAPA', count: num(alerts?.overdue_capa_actions) || undefined },
    { value: 'plans', label: 'Inspection plans' },
  ];
  const blocked = !quality && (view !== 'inspections' || !!(ncr || rework || capa));
  const open = (kind: 'ncr' | 'rework' | 'capa', id: string) =>
    update({
      ncr: kind === 'ncr' ? id : null,
      rework: kind === 'rework' ? id : null,
      capa: kind === 'capa' ? id : null,
    });
  return (
    <>
      <div className="summary-strip">
        <div>
          <span>Awaiting inspection</span>
          <strong>{inspections.query.data ? fmt(counts.PENDING) : '—'}</strong>
        </div>
        {quality && (
          <>
            <div>
              <span>Open nonconformances</span>
              <strong className={num(alerts?.open_critical_ncrs) ? 'negative' : undefined}>
                {alerts ? fmt(alerts.open_ncrs) : '—'}
                {num(alerts?.open_critical_ncrs) > 0 && (
                  <small> · {fmt(alerts?.open_critical_ncrs)} critical</small>
                )}
              </strong>
            </div>
            {shows(s, 'scrapValue') && (
              <div>
                <span>Quality cost, 30 days</span>
                <strong
                  title={s ? `Scrap ${money(s.scrapValue)} · rework ${money(s.reworkCost)}` : undefined}
                >
                  {s ? money(num(s.scrapValue) + num(s.reworkCost)) : '—'}
                </strong>
              </div>
            )}
            <div>
              <span>Overdue CAPA actions</span>
              <strong className={num(alerts?.overdue_capa_actions) ? 'inv-attention' : undefined}>
                {alerts ? fmt(alerts.overdue_capa_actions) : '—'}
              </strong>
            </div>
          </>
        )}
      </div>
      <Panel className="server-table quality-panel">
        <Tabs
          label="Quality views"
          items={quality ? views : views.slice(0, 1)}
          value={view}
          onChange={(next) => {
            if (quality) setView(next);
            else update({ tab: null, ncr: null, rework: null, capa: null });
          }}
        />
        {blocked && <NotIncluded module="QUALITY" />}
        {!blocked && view === 'inspections' && (
          <InspectionsTab
            paged={inspections}
            tab={tab}
            setTab={setTab}
            type={type}
            setType={setType}
            input={input}
            setInput={setInput}
            onOpenNcr={quality ? (id) => open('ncr', id) : undefined}
          />
        )}
        {quality && view === 'ncrs' && (
          <>
            {s && s.topDefects.length > 0 && (
              <div className="qa-defect-strip" aria-label="Top defect codes, last 30 days">
                <span>Top defects, 30 days</span>
                {s.topDefects.map((d) => (
                  <span key={text(d.code)} className="inv-chip">
                    <strong>{text(d.code)}</strong> {text(d.name)} · {fmt(d.ncrs)}
                  </span>
                ))}
                {num(alerts?.pending_concessions) + num(alerts?.awaiting_returns) > 0 && (
                  <span className="qa-pending">
                    {fmt(alerts?.pending_concessions)} concession approvals · {fmt(alerts?.awaiting_returns)}{' '}
                    supplier returns to post
                  </span>
                )}
              </div>
            )}
            <NcrTab onOpen={(id) => open('ncr', id)} />
          </>
        )}
        {quality && view === 'rework' && <ReworkTab onOpen={(id) => open('rework', id)} />}
        {quality && view === 'capa' && <CapaTab people={people} onOpen={(id) => open('capa', id)} />}
        {quality && view === 'plans' && <PlansTab />}
      </Panel>
      <AnimatePresence>
        {quality && ncr && (
          <NcrDrawer
            key={`ncr-${ncr}`}
            id={ncr}
            people={people}
            onClose={() => update({ ncr: null })}
            onOpenRework={(id) => open('rework', id)}
            onOpenCapa={(id) => open('capa', id)}
          />
        )}
        {quality && rework && (
          <ReworkDrawer
            key={`rework-${rework}`}
            id={rework}
            onClose={() => update({ rework: null })}
            onOpenNcr={(id) => open('ncr', id)}
          />
        )}
        {quality && capa && (
          <CapaDrawer
            key={`capa-${capa}`}
            id={capa}
            people={people}
            onClose={() => update({ capa: null })}
            onOpenNcr={(id) => open('ncr', id)}
          />
        )}
      </AnimatePresence>
    </>
  );
}
