import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Plus, Trash2 } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { num, text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { QueryState } from '../inventory/shared';
import { useItemCategories, useWasteCommand, useWasteSettings } from './api';
import type { WasteSettings } from './api';
import { useLocale } from '../i18n/LocaleProvider';

/**
 * The Settings tab of `/waste`: the shop whose leftovers are recorded, how many days ahead stock is flagged before it
 * expires (per category where it differs), when a day's waste is too heavy to count as a sell-out for the bake plan,
 * and when the evening markdown hints start. ADMIN changes them; everyone else reads them.
 */
export function SettingsTab() {
  const settings = useWasteSettings();
  return (
    <div className="waste-tab">
      <QueryState pending={settings.isPending} error={settings.error} retry={() => void settings.refetch()}>
        {settings.data && <SettingsForm key={JSON.stringify(settings.data)} settings={settings.data} />}
      </QueryState>
    </div>
  );
}

function SettingsForm({ settings }: { settings: WasteSettings }) {
  const { t } = useLocale();
  const { user } = useWorkspace();
  const data = useStateData();
  const categories = useItemCategories();
  const { run, busy } = useWasteCommand();
  const key = useRef(newRequestKey());
  const [windows, setWindows] = useState(
    settings.categories.map((c) => ({ categoryId: c.category_id, days: String(c.days) })),
  );
  const [error, setError] = useState('');
  const editable = user.role === 'ADMIN';
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const v = (name: string) => text(form.get(name)).trim();
    try {
      await run(
        '/waste/settings',
        {
          warehouseId: v('warehouseId') || null,
          expiryDays: Number(v('expiryDays')),
          heavyWastePct: v('heavyWastePct'),
          suggestAt: v('suggestAt'),
          suggestMarginPct: v('suggestMarginPct'),
          categories: windows
            .filter((w) => w.categoryId)
            .map((w) => ({ categoryId: w.categoryId, days: Number(w.days) })),
        },
        t('Waste settings saved.'),
        key.current,
      );
      key.current = newRequestKey();
      setError('');
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <form onSubmit={submit}>
      <fieldset className="bake-settings-grid" disabled={!editable || busy}>
        <label className="field">
          <span>{t('Shop (leftovers)')}</span>
          <select name="warehouseId" defaultValue={settings.warehouse_id ?? ''}>
            <option value="">{settings.shop_warehouse_id ? t('The bake or till shop') : t('Choose…')}</option>
            {(data.warehouses ?? []).map((w) => (
              <option key={w.id} value={w.id}>
                {text(w.name)}
              </option>
            ))}
          </select>
        </label>
        <label className="field">
          <span>{t('Flag stock this many days before expiry')}</span>
          <input
            name="expiryDays"
            type="number"
            min={0}
            max={365}
            required
            defaultValue={settings.expiry_days}
          />
        </label>
        <label className="field">
          <span>{t('Heavy-waste day from %')}</span>
          <input
            name="heavyWastePct"
            inputMode="decimal"
            required
            defaultValue={text(num(settings.heavy_waste_pct))}
          />
        </label>
        <label className="field">
          <span>{t('Markdown hints from')}</span>
          <input name="suggestAt" type="time" required defaultValue={settings.suggest_at} />
        </label>
        <label className="field">
          <span>{t('Hint when stock is above usual sales by %')}</span>
          <input
            name="suggestMarginPct"
            inputMode="decimal"
            required
            defaultValue={text(num(settings.suggest_margin_pct))}
          />
        </label>
      </fieldset>
      <section className="bake-section">
        <h3>
          {t('Expiry window by category')}
          <small>{t('Dairy might need 2 days, dry goods 30; sub-categories follow their parent.')}</small>
        </h3>
        <ul className="waste-windows">
          {windows.map((w, index) => (
            <li key={index}>
              <select
                aria-label={t('Category')}
                value={w.categoryId}
                disabled={!editable || busy}
                onChange={(e) =>
                  setWindows(windows.map((x, i) => (i === index ? { ...x, categoryId: e.target.value } : x)))
                }
              >
                <option value="">{t('Choose…')}</option>
                {(categories.data?.items ?? []).map((c) => (
                  <option key={c.id} value={c.id}>
                    {text(c.name)}
                  </option>
                ))}
              </select>
              <input
                aria-label={t('Days before expiry')}
                type="number"
                min={0}
                max={365}
                value={w.days}
                disabled={!editable || busy}
                onChange={(e) =>
                  setWindows(windows.map((x, i) => (i === index ? { ...x, days: e.target.value } : x)))
                }
              />
              {editable && (
                <button
                  type="button"
                  className="icon-button"
                  aria-label={t('Remove this category window')}
                  disabled={busy}
                  onClick={() => setWindows(windows.filter((_, i) => i !== index))}
                >
                  <Trash2 size={14} />
                </button>
              )}
            </li>
          ))}
        </ul>
        {editable && (
          <button
            type="button"
            className="button secondary small"
            disabled={busy}
            onClick={() => setWindows([...windows, { categoryId: '', days: String(settings.expiry_days) }])}
          >
            <Plus size={14} />
            {t('Add a category')}
          </button>
        )}
      </section>
      <p className="bake-note">
        {t(
          "A day whose waste reached the heavy-waste share of what was made is never counted as a sell-out by the bake plan, so a bad day does not lift tomorrow's bake.",
        )}
      </p>
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      {editable && (
        <button className="button primary" disabled={busy}>
          {t('Save settings')}
        </button>
      )}
    </form>
  );
}
