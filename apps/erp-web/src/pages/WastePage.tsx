import { useTabParam } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { today } from '../lib/format';
import { Tabs } from '../motion/motion';
import { SHOP, WASTE_READERS } from '../features/waste/api';
import { ExpiringTab } from '../features/waste/ExpiringTab';
import { LeftoversTab } from '../features/waste/LeftoversTab';
import { MarkdownsTab } from '../features/waste/MarkdownsTab';
import { ReportTab } from '../features/waste/ReportTab';
import { SettingsTab } from '../features/waste/SettingsTab';
import '../features/bakery/bakery.css';
import '../features/waste/waste.css';
import { useLocale } from '../features/i18n/LocaleProvider';
import type { ShopText } from '../features/i18n/shop/keys';

const TABS: { value: string; label: ShopText }[] = [
  { value: 'leftovers', label: 'Leftovers' },
  { value: 'markdowns', label: 'Markdowns' },
  { value: 'expiring', label: 'Expiring' },
  { value: 'report', label: 'Waste report' },
  { value: 'settings', label: 'Settings' },
];

/**
 * Route `/waste` (V128; ADMIN, SALES, PLANNER and FINANCE): the end-of-day leftovers (SALES and ADMIN), the markdown
 * rules the till applies with the evening hints, stock near its expiry date, the waste report and the settings.
 */
export default function WastePage() {
  const { t } = useLocale();
  const { can } = useWorkspace();
  const shop = can(...SHOP);
  const items = shop ? TABS : TABS.filter((item) => item.value !== 'leftovers');
  const [tab, setTab] = useTabParam(
    items.map((item) => item.value),
    shop ? 'leftovers' : 'report',
  );
  if (!can(...WASTE_READERS))
    return (
      <Panel>
        <Empty
          title={t('Waste and expiry are for the shop, planners and finance')}
          body={t('Ask your administrator for access.')}
        />
      </Panel>
    );
  return (
    <Panel className="inventory-panel bake-panel">
      <Tabs
        label={t('Waste and expiry views')}
        items={items.map((item) => ({ ...item, label: t(item.label) }))}
        value={tab}
        onChange={setTab}
      />
      {tab === 'leftovers' && <LeftoversTab today={today()} />}
      {tab === 'markdowns' && <MarkdownsTab />}
      {tab === 'expiring' && <ExpiringTab />}
      {tab === 'report' && <ReportTab />}
      {tab === 'settings' && <SettingsTab />}
    </Panel>
  );
}
