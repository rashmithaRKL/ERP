import { useTabParam, useUrlParams } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { BAKERS } from '../features/bakery/api';
import { PlanTab } from '../features/bakery/PlanTab';
import { RecipesTab } from '../features/bakery/RecipesTab';
import { ResultsTab } from '../features/bakery/ResultsTab';
import { SettingsTab } from '../features/bakery/SettingsTab';
import { today } from '../lib/format';
import { Tabs } from '../motion/motion';
import '../features/bakery/bakery.css';
import type { ShopText } from '../features/i18n/shop/keys';
import { useLocale } from '../features/i18n/LocaleProvider';

const TABS: { value: string; label: ShopText }[] = [
  { value: 'plan', label: 'Plan' },
  { value: 'results', label: 'Plan vs sold' },
  { value: 'recipes', label: 'Recipes' },
  { value: 'calendar', label: 'Calendar & settings' },
];

const tomorrow = (day: string) => {
  const d = new Date(`${day}T12:00:00Z`);
  d.setUTCDate(d.getUTCDate() + 1);
  return d.toISOString().substring(0, 10);
};

/**
 * Route `/bake-plan` (V125; ADMIN, PLANNER and SALES): the day's bake suggested from the sales of the same weekday,
 * cake orders due and the stock still good that day (`?date=`, default tomorrow), confirmed, printed as the baker's
 * sheet and recorded; plan against sold, the recipes and the day calendar.
 */
export default function BakePlanPage() {
  const { t } = useLocale();
  const { can } = useWorkspace();
  const [tab, setTab] = useTabParam(
    TABS.map((item) => item.value),
    'plan',
  );
  const [params, update] = useUrlParams();
  const now = today();
  const raw = params.get('date') ?? '';
  const date = /^\d{4}-\d{2}-\d{2}$/.test(raw) ? raw : tomorrow(now);
  if (!can(...BAKERS))
    return (
      <Panel>
        <Empty
          title={t('The bake plan is for planners and shop managers')}
          body={t('Ask your administrator for access.')}
        />
      </Panel>
    );
  return (
    <Panel className="inventory-panel bake-panel">
      <Tabs
        label={t('Bake plan views')}
        items={TABS.map((item) => ({ ...item, label: t(item.label) }))}
        value={tab}
        onChange={setTab}
      />
      {tab === 'plan' && (
        <PlanTab date={date} today={now} setDate={(d) => update({ date: d === tomorrow(now) ? null : d })} />
      )}
      {tab === 'results' && <ResultsTab />}
      {tab === 'recipes' && <RecipesTab />}
      {tab === 'calendar' && <SettingsTab />}
    </Panel>
  );
}
