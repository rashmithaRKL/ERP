import { Fragment } from 'react';
import { useUrlParams } from '../../app/urlState';
import { useWorkspace } from '../../app/workspace';
import { num } from '../../lib/format';
import { posViews, usePosSessionAlerts } from './api';
import { activeNavKey, navChange, posNavItems, posPanel, posView } from './shellNav';
import type { PosNavItem } from './shellNav';
import './pos-navigation.css';

export function PosNavigation({ compact = false }: { compact?: boolean }) {
  const { can, data } = useWorkspace();
  const views = posViews(can);
  const fallback = views[0] ?? 'till';
  const [params, update] = useUrlParams();
  const alerts = usePosSessionAlerts(!compact && !!data && views.includes('sessions'));
  if (!views.length) return null;

  const view = posView(views, params.get('tab'), params.get('panel'));
  const items = posNavItems(views);
  const groups = views.includes('overview')
    ? [
        { label: 'Manage POS', items: items.filter((item) => item.tab !== 'till') },
        {
          label: 'Checkout',
          items: items.filter((item) => item.tab === 'till' && (view === 'till' || item.key === 'sale')),
        },
      ]
    : null;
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
      shift: null,
      shiftFilter: key === 'sessions' ? (reviews ? 'review' : stale ? 'stale' : null) : null,
      shiftRegister: null,
      section: null,
    });
  }

  const option = ({ key, label }: PosNavItem) => (
    <option value={key} key={key}>
      {label}
      {key === 'sessions' && exceptions > 0 ? ` (${exceptions})` : ''}
    </option>
  );

  const sidebarItem = ({ key, label }: PosNavItem) => (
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
  );

  if (compact) {
    return (
      <label className="pos-section-picker">
        POS section
        <select value={active} onChange={(event) => select(event.target.value)}>
          {groups
            ? groups.map((group) => (
                <optgroup key={group.label} label={group.label}>
                  {group.items.map(option)}
                </optgroup>
              ))
            : items.map(option)}
        </select>
      </label>
    );
  }

  return (
    <ul className="pos-sidebar-sections" aria-label="Point of sale sections">
      {groups
        ? groups.map((group) => (
            <Fragment key={group.label}>
              <li className="pos-sidebar-group" aria-hidden="true">
                {group.label}
              </li>
              {group.items.map(sidebarItem)}
            </Fragment>
          ))
        : items.map(sidebarItem)}
    </ul>
  );
}
