import { useQuery } from '@tanstack/react-query';
import { useTabParam, useUrlParams } from '../../app/urlState';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import { num } from '../../lib/format';
import { BACK_OFFICE, POS, posViews, SESSION_POLL_MS, TILL_ROLES } from './api';
import type { SessionCounts } from './api';
import { useCodEnabled } from './cod';
import { activeNavKey, navChange, posNavItems, posPanel } from './shellNav';
import './pos-navigation.css';

export function PosNavigation({ compact = false }: { compact?: boolean }) {
  const { can, data } = useWorkspace();
  const cod = useCodEnabled(can(...BACK_OFFICE, ...TILL_ROLES));
  const views = posViews(can, cod);
  const fallback = views[0] ?? 'till';
  const [tab] = useTabParam(views, fallback);
  const [params, update] = useUrlParams();
  const alerts = useQuery({
    queryKey: [POS, 'session-alerts'],
    queryFn: ({ signal }) =>
      request<{ counts: SessionCounts }>('/pos/sessions?limit=1', undefined, undefined, { signal }),
    enabled: !compact && !!data && views.includes('sessions'),
    refetchInterval: SESSION_POLL_MS,
  });
  if (!views.length) return null;

  const view = views.find((item) => item === tab) ?? fallback;
  const items = posNavItems(views, cod);
  const active = activeNavKey(view, view === 'till' ? posPanel(params.get('panel')) : null);
  const reviews = alerts.data?.counts.review ?? num(data?.pos?.review_sessions);
  const stale = alerts.data?.counts.stale ?? num(data?.pos?.stale_sessions);
  const exceptions = reviews + stale;
  function select(key: string) {
    if (key === active) return;
    const item = items.find((entry) => entry.key === key);
    if (!item) return;
    update({
      ...navChange(item, fallback),
      receipt: null,
      shiftFilter: key === 'sessions' ? (reviews ? 'review' : stale ? 'stale' : null) : null,
      shiftRegister: null,
    });
  }

  if (compact) {
    return (
      <label className="pos-section-picker">
        POS section
        <select value={active} onChange={(event) => select(event.target.value)}>
          {items.map(({ key, label }) => (
            <option value={key} key={key}>
              {label}
              {key === 'sessions' && exceptions > 0 ? ` (${exceptions})` : ''}
            </option>
          ))}
        </select>
      </label>
    );
  }

  return (
    <ul className="pos-sidebar-sections" aria-label="Point of sale sections">
      {items.map(({ key, label }) => (
        <li key={key}>
          <button
            type="button"
            className={`nav-item ${active === key ? 'selected' : ''}`}
            aria-current={active === key ? 'page' : undefined}
            onClick={() => select(key)}
          >
            <span>{label}</span>
            {key === 'sessions' && exceptions > 0 && <span className="nav-count">{exceptions}</span>}
          </button>
        </li>
      ))}
    </ul>
  );
}
